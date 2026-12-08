/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import io.github.rwml.api.Rwml
import io.github.rwpp.api.extension.*
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure projection from authoritative [DiplomacySnapshot] into the generic [ExtensionSurfaceState].
 * Keeps all diplomacy concepts strictly inside this extension while the client renders Aero UI generically.
 *
 * Precomputes O(1) pact matrices, alliance blocs, chronicle entries, and cached i18n strings in
 * [SharedBuildContext] so building personalized surfaces for 20-32+ players runs in O(N^2) total
 * instead of O(N^4).
 */
internal object DiplomacySurfaceBuilder {
    private const val COLOR_WAR = 0xffff7d8a.toInt()
    private const val COLOR_NAP = 0xffffd76f.toInt()
    private const val COLOR_SHARED = 0xff6ee7ff.toInt()
    private const val COLOR_ALLIANCE = 0xff7de8c4.toInt()
    private const val COLOR_VASSAL = 0xffd5acff.toInt()
    private const val COLOR_ECONOMY = 0xffb9ee78.toInt()
    private const val COLOR_HEGEMON = 0xffffcc57.toInt()
    private const val COLOR_FOCUS = 0xffff965a.toInt()
    private const val COLOR_ACCEPT = 0xff90f0a6.toInt()
    private const val COLOR_REJECT = 0xffffb28a.toInt()
    private const val COLOR_HANDOVER = 0xff8dbbff.toInt()
    private const val MATRIX_FAST = 64

    /** Precomputed match-wide tables shared across all human viewers during one publish pass. */
    internal class SharedBuildContext(
        val baseSnapshot: DiplomacySnapshot,
        val names: Map<Int, String>,
        val colors: Map<Int, Int>,
        val defeatedSet: Set<Int>,
        val aiSet: Set<Int>,
        private val pactFast: ByteArray,
        private val pactOverflow: Map<Long, PactLevel>,
        val blocs: List<List<Int>>,
        val multiBlocs: List<List<Int>>,
        val independents: List<Int>,
        val blocPowerSegments: List<BarSegment>,
        val scoreByTeam: Map<Int, Int>,
        val totalPower: Int,
        val vassalByTeam: Map<Int, Vassalage>,
        val warNoticeByPair: Map<Long, WarNotice>,
        val capHint: String,
        val hegemonNotice: String,
        val powerBarBlock: PanelBlock.SegmentedBarBlock,
        val chronicleBlock: PanelBlock.FeedBlock,
        private val msgCache: HashMap<String, String>,
    ) {
        fun msg(key: String, fallback: String): String = msgCache.getOrPut(key) {
            runCatching { Rwml.get().ui().messages().text(key) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != key } ?: fallback
        }

        fun name(id: Int): String = (names[id]?.takeIf { it.isNotBlank() } ?: "#$id").take(24)

        fun colorOf(id: Int): Int = colors[id] ?: 0xff7eb8ff.toInt()

        fun pactOf(a: Int, b: Int): PactLevel {
            if (a == b) return PactLevel.ALLIANCE
            if (a in 0 until MATRIX_FAST && b in 0 until MATRIX_FAST) {
                return PactLevel.entries[pactFast[a * MATRIX_FAST + b].toInt()]
            }
            return pactOverflow[pairKey(a, b)] ?: PactLevel.WAR
        }

        fun warNoticeBetween(a: Int, b: Int): WarNotice? = warNoticeByPair[pairKey(a, b)]
    }

    fun prepareSharedContext(
        snapshot: DiplomacySnapshot,
        names: Map<Int, String>,
        colors: Map<Int, Int>,
        defeated: (Int) -> Boolean,
        isAi: (Int) -> Boolean,
    ): SharedBuildContext {
        val msgCache = HashMap<String, String>(64)
        fun msg(key: String, fallback: String): String = msgCache.getOrPut(key) {
            runCatching { Rwml.get().ui().messages().text(key) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != key } ?: fallback
        }
        fun name(id: Int): String = (names[id]?.takeIf { it.isNotBlank() } ?: "#$id").take(24)
        fun colorOf(id: Int): Int = colors[id] ?: 0xff7eb8ff.toInt()

        // Build O(1) pact matrix once.
        val pactFast = ByteArray(MATRIX_FAST * MATRIX_FAST) // 0 = PactLevel.WAR.ordinal
        var pactOverflow: HashMap<Long, PactLevel>? = null
        for (p in snapshot.pacts) {
            val ord = p.level.ordinal.toByte()
            if (p.left in 0 until MATRIX_FAST && p.right in 0 until MATRIX_FAST) {
                pactFast[p.left * MATRIX_FAST + p.right] = ord
                pactFast[p.right * MATRIX_FAST + p.left] = ord
            } else {
                val map = pactOverflow ?: HashMap<Long, PactLevel>().also { pactOverflow = it }
                map[pairKey(p.left, p.right)] = p.level
            }
        }
        fun pactOf(a: Int, b: Int): PactLevel {
            if (a == b) return PactLevel.ALLIANCE
            if (a in 0 until MATRIX_FAST && b in 0 until MATRIX_FAST) {
                return PactLevel.entries[pactFast[a * MATRIX_FAST + b].toInt()]
            }
            return pactOverflow?.get(pairKey(a, b)) ?: PactLevel.WAR
        }

        val defeatedSet = HashSet<Int>(snapshot.players.size)
        val aiSet = HashSet<Int>(snapshot.players.size)
        for (id in snapshot.players) {
            if (defeated(id)) defeatedSet += id
            if (isAi(id)) aiSet += id
        }

        val scoreByTeam = HashMap<Int, Int>(snapshot.powerScores.size * 2)
        var totalPowerSum = 0
        for (ps in snapshot.powerScores) {
            scoreByTeam[ps.teamId] = ps.score
            totalPowerSum += ps.score
        }
        val totalPower = totalPowerSum.coerceAtLeast(1)

        val blocs = computeAllianceBlocsFast(snapshot.players, ::pactOf)
        val blocLabel = msg("rwpp.diplomacy.bloc.label", "Alliance")
        val blocPowerSegments = blocs.mapIndexed { idx, members ->
            var sum = 0
            for (m in members) sum += scoreByTeam[m] ?: 0
            val pct = (sum * 100.0 / totalPower).roundToInt()
            val label = if (members.size > 1) "$blocLabel ${('A' + (idx % 26))} ($pct%)" else "${name(members.first())} ($pct%)"
            BarSegment(label = label, fraction = max(sum, 1).toFloat(), colorArgb = colorOf(members.first()))
        }.sortedByDescending { it.fraction }

        val multiBlocs = ArrayList<List<Int>>(blocs.size)
        val independents = ArrayList<Int>(blocs.size)
        for (b in blocs) {
            if (b.size > 1) multiBlocs += b else independents += b.first()
        }

        val capHint = when (snapshot.rules.teamCap.mode) {
            TeamCapMode.AVERAGE -> "/${snapshot.rules.teamCap.averageCap(snapshot.players.size)}"
            TeamCapMode.FIXED_PLAYERS -> "/${snapshot.rules.teamCap.teamCount}"
            TeamCapMode.INCOME_SHARE -> " (${snapshot.rules.teamCap.incomeNumerator * 100 / snapshot.rules.teamCap.incomeDenominator}%)"
            TeamCapMode.UNLIMITED -> ""
        }
        val hegemonNotice = if (snapshot.hegemonTeams.isNotEmpty()) {
            val namesText = snapshot.hegemonTeams.joinToString(", ") { name(it) }
            "${msg("rwpp.diplomacy.notice.hegemon", "Dominant bloc detected")}: $namesText"
        } else ""

        val powerBarBlock = PanelBlock.SegmentedBarBlock(
            id = "power_balance",
            title = msg("rwpp.diplomacy.section.powerBalance", "Power Balance"),
            titleKey = "rwpp.diplomacy.section.powerBalance",
            notice = hegemonNotice,
            noticeColorArgb = COLOR_HEGEMON,
            segments = blocPowerSegments,
        )

        val feedEntries = snapshot.chronicle.map { event ->
            val sec = (event.tick / 60L).toInt()
            val timestamp = "${(sec / 60).toString().padStart(2, '0')}:${(sec % 60).toString().padStart(2, '0')}"
            val base = msg(event.key, event.key.substringAfterLast('.'))
            val suffix = if (event.value > 0) " (${event.value})" else ""
            FeedEntry(
                id = "ev_${event.id}",
                timestamp = timestamp,
                text = "${name(event.actor)} · $base · ${name(event.target)}$suffix",
                colorArgb = when (event.key.substringAfterLast('.')) {
                    "war", "warNotice" -> COLOR_WAR
                    "alliance" -> COLOR_ALLIANCE
                    "focus" -> COLOR_FOCUS
                    else -> null
                },
            )
        }
        val chronicleBlock = PanelBlock.FeedBlock(
            id = "chronicle",
            title = msg("rwpp.diplomacy.section.log", "Diplomacy Log"),
            titleKey = "rwpp.diplomacy.section.log",
            entries = feedEntries,
        )

        val vassalByTeam = HashMap<Int, Vassalage>(snapshot.vassalages.size * 2)
        for (v in snapshot.vassalages) vassalByTeam[v.vassal] = v

        val warNoticeByPair = HashMap<Long, WarNotice>(snapshot.warNotices.size * 2)
        for (w in snapshot.warNotices) warNoticeByPair[pairKey(w.left, w.right)] = w

        return SharedBuildContext(
            baseSnapshot = snapshot,
            names = names,
            colors = colors,
            defeatedSet = defeatedSet,
            aiSet = aiSet,
            pactFast = pactFast,
            pactOverflow = pactOverflow ?: emptyMap(),
            blocs = blocs,
            multiBlocs = multiBlocs,
            independents = independents,
            blocPowerSegments = blocPowerSegments,
            scoreByTeam = scoreByTeam,
            totalPower = totalPower,
            vassalByTeam = vassalByTeam,
            warNoticeByPair = warNoticeByPair,
            capHint = capHint,
            hegemonNotice = hegemonNotice,
            powerBarBlock = powerBarBlock,
            chronicleBlock = chronicleBlock,
            msgCache = msgCache,
        )
    }

    fun build(
        snapshot: DiplomacySnapshot,
        viewer: Int,
        names: Map<Int, String>,
        colors: Map<Int, Int>,
        defeated: (Int) -> Boolean,
        isAi: (Int) -> Boolean,
        selectedExternalUnitId: Long?,
        selectedExternalTeam: Int?,
        ownedSelectedCount: Int,
        hasHandoverAi: Boolean,
        mapLensEnabled: Boolean,
    ): ExtensionSurfaceState {
        val ctx = prepareSharedContext(snapshot, names, colors, defeated, isAi)
        return buildWithContext(
            ctx = ctx,
            snapshot = snapshot,
            viewer = viewer,
            selectedExternalUnitId = selectedExternalUnitId,
            selectedExternalTeam = selectedExternalTeam,
            ownedSelectedCount = ownedSelectedCount,
            hasHandoverAi = hasHandoverAi,
            mapLensEnabled = mapLensEnabled,
        )
    }

    fun buildWithContext(
        ctx: SharedBuildContext,
        snapshot: DiplomacySnapshot,
        viewer: Int,
        selectedExternalUnitId: Long?,
        selectedExternalTeam: Int?,
        ownedSelectedCount: Int,
        hasHandoverAi: Boolean,
        mapLensEnabled: Boolean,
    ): ExtensionSurfaceState {
        fun localizedAction(
            id: String,
            key: String,
            fallback: String,
            accentColorArgb: Int? = null,
            enabled: Boolean = true,
        ) = SurfaceAction(
            id = id,
            label = ctx.msg(key, fallback),
            labelKey = key,
            accentColorArgb = accentColorArgb,
            enabled = enabled,
        )

        val incomingOffers = snapshot.offers.filter { it.to == viewer }
        val viewerNotices = snapshot.warNotices.filter { it.left == viewer || it.right == viewer }
        val diplomacyTitle = ctx.msg("rwpp.diplomacy.hud.actions", "Diplomacy")

        val launcher = HudLauncher(
            title = diplomacyTitle,
            titleKey = "rwpp.diplomacy.hud.actions",
            badgeCount = incomingOffers.size + viewerNotices.size,
            alertColorArgb = if (viewerNotices.isNotEmpty()) COLOR_WAR else if (snapshot.hegemonTeams.isNotEmpty()) COLOR_HEGEMON else null,
            miniBar = ctx.blocPowerSegments.take(6),
            hotkeyHint = "F8",
        )

        val notifications = buildList {
            for (notice in viewerNotices.take(2)) {
                val other = if (notice.left == viewer) notice.right else notice.left
                val remainingTicks = (notice.expiresAtTick - snapshot.currentTick).coerceAtLeast(0L)
                val remainingSec = ((remainingTicks + 59L) / 60L).toInt()
                val totalTicks = max(snapshot.rules.warNoticeTicks, 60L)
                add(
                    HudNotificationCard(
                        id = "notice_${notice.left}_${notice.right}",
                        accentColorArgb = COLOR_WAR,
                        title = "${ctx.name(notice.initiator)} → ${ctx.name(other)}",
                        subtitle = "${ctx.msg("rwpp.diplomacy.notice.warCountdown", "War starts in")} ${remainingSec}s",
                        progress = (remainingTicks.toFloat() / totalTicks.toFloat()).coerceIn(0f, 1f),
                    )
                )
            }
            for (offer in incomingOffers.take(3)) {
                val remaining = (offer.expiresAtTick - snapshot.currentTick).coerceAtLeast(0L)
                val span = (offer.expiresAtTick - offer.createdAtTick).coerceAtLeast(1L)
                val subtitle = when (offer.kind) {
                    OfferKind.VASSALAGE, OfferKind.TERRITORY_TRANSFER ->
                        "${ctx.msg(offer.kind.localizationKey(), offer.kind.name)} (${offer.amount}%)"
                    else -> ctx.msg(offer.kind.localizationKey(), offer.kind.name)
                }
                add(
                    HudNotificationCard(
                        id = "offer_${offer.id}",
                        accentColorArgb = ctx.colorOf(offer.from),
                        title = ctx.name(offer.from),
                        subtitle = subtitle,
                        progress = (remaining.toFloat() / span.toFloat()).coerceIn(0f, 1f),
                        actions = listOf(
                            localizedAction("accept_${offer.id}", "rwpp.diplomacy.action.accept", "Accept", COLOR_ACCEPT),
                            localizedAction("reject_${offer.id}", "rwpp.diplomacy.action.reject", "Reject", COLOR_REJECT),
                        ),
                    )
                )
            }
        }

        val viewerFrozen = viewer in snapshot.frozenTeams
        val viewerVassalage = ctx.vassalByTeam[viewer]
        val viewerIsVassal = viewerVassalage != null
        val viewerDefeated = viewer in ctx.defeatedSet
        val focusByViewerGroup = snapshot.focusTargets.firstOrNull()?.targetTeam

        fun actionsForTarget(target: Int, compact: Boolean): List<SurfaceAction> {
            if (target == viewer || viewerFrozen || viewerIsVassal) return emptyList()
            val level = ctx.pactOf(viewer, target)
            val noticeActive = ctx.warNoticeBetween(viewer, target) != null
            val targetVassalage = ctx.vassalByTeam[target]
            val isOwnVassal = targetVassalage != null && targetVassalage.lord == viewer
            val targetIsVassal = targetVassalage != null
            val targetDefeated = target in ctx.defeatedSet
            val list = ArrayList<SurfaceAction>(6)
            if (isOwnVassal && targetVassalage != null) {
                val op = if (targetVassalage.frozen) "unfreeze_$target" else "freeze_$target"
                val key = if (targetVassalage.frozen) "rwpp.diplomacy.action.unfreeze" else "rwpp.diplomacy.action.freeze"
                val fallback = if (targetVassalage.frozen) "Unfreeze" else "Freeze"
                list += localizedAction(op, key, fallback, COLOR_VASSAL)
            }
            when (level) {
                PactLevel.WAR -> {
                    if (!targetIsVassal) {
                        list += localizedAction("na_$target", "rwpp.diplomacy.action.ceasefire", "Non-Aggression", COLOR_NAP)
                        if (snapshot.rules.alliancesEnabled && !targetDefeated) {
                            list += localizedAction("ally_$target", "rwpp.diplomacy.action.alliance", "Propose Alliance", COLOR_ALLIANCE)
                        }
                        if (!compact && snapshot.capabilities.canRequestVassal && !viewerDefeated) {
                            list += localizedAction("vassal_$target", "rwpp.diplomacy.action.vassalage", "Vassalize", COLOR_VASSAL)
                        }
                    }
                    if (snapshot.capabilities.canTransferEconomy) {
                        val isFocused = focusByViewerGroup == target
                        list += localizedAction(
                            if (isFocused) "unfocus_0" else "focus_$target",
                            if (isFocused) "rwpp.diplomacy.action.clearFocus" else "rwpp.diplomacy.action.focusTarget",
                            if (isFocused) "Clear Focus" else "Focus Target",
                            COLOR_FOCUS,
                        )
                    }
                }
                PactLevel.NON_AGGRESSION -> {
                    if (!targetIsVassal && snapshot.rules.alliancesEnabled && !targetDefeated) {
                        list += localizedAction("ally_$target", "rwpp.diplomacy.action.alliance", "Propose Alliance", COLOR_ALLIANCE)
                    }
                    if (snapshot.capabilities.canDeclareWar && !noticeActive) {
                        list += localizedAction("war_$target", "rwpp.diplomacy.action.warNotice", "War Notice", COLOR_WAR)
                    }
                }
                PactLevel.ALLIANCE -> {
                    if (snapshot.capabilities.canTransferEconomy) {
                        list += localizedAction("econ10_$target", "rwpp.diplomacy.action.aid10", "Aid 10%", COLOR_ECONOMY)
                        if (!compact) list += localizedAction("econ25_$target", "rwpp.diplomacy.action.aid25", "Aid 25%", COLOR_ECONOMY)
                    }
                    if (!compact && !isOwnVassal && !targetIsVassal) {
                        list += localizedAction("shared_$target", "rwpp.diplomacy.action.sharedControl", "Share Control", COLOR_SHARED)
                    }
                    if (!compact && snapshot.capabilities.canDeclareWar && snapshot.rules.allianceDissolveEnabled && !isOwnVassal && !noticeActive) {
                        list += localizedAction("war_$target", "rwpp.diplomacy.action.warNotice", "War Notice", COLOR_WAR)
                    }
                }
            }
            return if (compact && list.size > 3) list.subList(0, 3) else list
        }

        val unitStrip = if (selectedExternalUnitId != null && selectedExternalTeam != null &&
            selectedExternalTeam != viewer && selectedExternalTeam in snapshot.players
        ) {
            val level = ctx.pactOf(viewer, selectedExternalTeam)
            val levelKey = level.localizationKey()
            HudUnitStrip(
                unitId = selectedExternalUnitId,
                accentColorArgb = colorForPact(level),
                title = ctx.name(selectedExternalTeam),
                status = ctx.msg(levelKey, level.name),
                statusKey = levelKey,
                actions = actionsForTarget(selectedExternalTeam, compact = true),
                openPanelLabel = ctx.msg("rwpp.diplomacy.action.openPanel", "Diplomacy Panel"),
                openPanelLabelKey = "rwpp.diplomacy.action.openPanel",
            )
        } else null

        // ---- Tab 1: Alliances ----
        val alliancesBlocks = ArrayList<PanelBlock>(ctx.multiBlocs.size + 3)
        if (viewerFrozen) {
            alliancesBlocks += PanelBlock.NoticeBlock(
                id = "frozen_notice",
                text = ctx.msg("rwpp.diplomacy.notice.frozen", "Your lord has frozen your commands."),
                textKey = "rwpp.diplomacy.notice.frozen",
                accentColorArgb = COLOR_VASSAL,
            )
        }
        alliancesBlocks += ctx.powerBarBlock

        val blocWord = ctx.msg("rwpp.diplomacy.bloc.label", "Alliance")
        val powerWord = ctx.msg("rwpp.diplomacy.bloc.power", "Power share")
        ctx.multiBlocs.forEachIndexed { idx, members ->
            var blocPower = 0
            for (m in members) blocPower += ctx.scoreByTeam[m] ?: 0
            val blocPowerPct = (blocPower * 100.0 / ctx.totalPower).roundToInt()
            val viewerInBloc = viewer in members
            val representative = members.firstOrNull { it != viewer && it !in ctx.vassalByTeam && it !in ctx.defeatedSet }
            val headerActions = if (!viewerInBloc && !viewerFrozen && !viewerIsVassal && snapshot.rules.alliancesEnabled && representative != null && !viewerDefeated) {
                listOf(localizedAction("ally_$representative", "rwpp.diplomacy.action.applyJoin", "Apply to Join", COLOR_ALLIANCE))
            } else emptyList()
            val isHegemon = snapshot.hegemonTeams.isNotEmpty() && members.any { it in snapshot.hegemonTeams }
            val blocAccent = ctx.colorOf(members.first())
            val badgeKey = if (viewerInBloc) "rwpp.diplomacy.badge.yourBloc" else if (isHegemon) "rwpp.diplomacy.badge.hegemon" else null
            val badgeFallback = if (viewerInBloc) ctx.msg("rwpp.diplomacy.badge.yourBloc", "Your Bloc")
                else if (isHegemon) ctx.msg("rwpp.diplomacy.badge.hegemon", "Hegemon") else ""
            alliancesBlocks += PanelBlock.SectionCardBlock(
                id = "bloc_$idx",
                accentColorArgb = blocAccent,
                title = "$blocWord ${('A' + (idx % 26))} (${members.size}${ctx.capHint})",
                subtitle = "$powerWord: $blocPowerPct%",
                badge = badgeFallback,
                badgeKey = badgeKey,
                badgeColorArgb = if (viewerInBloc) COLOR_ALLIANCE else COLOR_HEGEMON,
                headerActions = headerActions,
                rows = members.map { member ->
                    buildPlayerRow(
                        ctx, member, viewer, viewerVassalage, snapshot, blocAccent,
                        focusByViewerGroup == member, actionsForTarget(member, compact = false),
                    )
                },
            )
        }

        if (ctx.independents.isNotEmpty()) {
            alliancesBlocks += PanelBlock.SectionCardBlock(
                id = "independents",
                accentColorArgb = 0xff7eb8ff.toInt(),
                title = "${ctx.msg("rwpp.diplomacy.section.independents", "Independent Factions")} (${ctx.independents.size})",
                rows = ctx.independents.map { member ->
                    buildPlayerRow(
                        ctx, member, viewer, viewerVassalage, snapshot, ctx.colorOf(member),
                        focusByViewerGroup == member, actionsForTarget(member, compact = false),
                    )
                },
            )
        }

        // ---- Tab 2: Operations ----
        val operationsBlocks = ArrayList<PanelBlock>(3)
        if (!viewerFrozen && !viewerIsVassal) {
            val defeatedWord = ctx.msg("rwpp.diplomacy.tag.defeated", "Defeated")
            val handoverActions = buildList {
                for (recipient in snapshot.players) {
                    if (recipient == viewer) continue
                    val isDef = recipient in ctx.defeatedSet
                    if (ctx.pactOf(viewer, recipient) == PactLevel.ALLIANCE || isDef) {
                        val tag = if (isDef) " ($defeatedWord)" else ""
                        add(SurfaceAction("transfer_$recipient", "${ctx.name(recipient)}$tag", accentColorArgb = COLOR_HANDOVER, enabled = ownedSelectedCount > 0))
                    }
                }
                add(
                    localizedAction(
                        id = "ai_0",
                        key = if (hasHandoverAi) "rwpp.diplomacy.action.handoverAi" else "rwpp.diplomacy.action.newAi",
                        fallback = if (hasHandoverAi) "Hand over to assigned AI" else "Hand over to new AI",
                        accentColorArgb = COLOR_VASSAL,
                        enabled = ownedSelectedCount > 0,
                    )
                )
            }
            val readyKey = if (ownedSelectedCount > 0) "rwpp.diplomacy.badge.ready" else "rwpp.diplomacy.badge.selectUnits"
            val readyFallback = if (ownedSelectedCount > 0) "Ready" else "Select units"
            operationsBlocks += PanelBlock.SectionCardBlock(
                id = "area_handover",
                accentColorArgb = COLOR_HANDOVER,
                title = ctx.msg("rwpp.diplomacy.action.transferArea", "Area Handover"),
                titleKey = "rwpp.diplomacy.action.transferArea",
                subtitle = "${ctx.msg("rwpp.diplomacy.notice.selectedUnits", "Selected owned units")}: $ownedSelectedCount",
                badge = ctx.msg(readyKey, readyFallback),
                badgeKey = readyKey,
                badgeColorArgb = if (ownedSelectedCount > 0) COLOR_ACCEPT else COLOR_NAP,
                footerActions = handoverActions,
            )
        }

        operationsBlocks += ctx.chronicleBlock

        return ExtensionSurfaceState(
            hudLabel = diplomacyTitle,
            hudLabelKey = "rwpp.diplomacy.hud.actions",
            launcher = launcher,
            notifications = notifications,
            unitStrip = unitStrip,
            dialog = PanelDialogSpec(
                title = diplomacyTitle,
                titleKey = "rwpp.diplomacy.hud.actions",
                headerToggle = SurfaceToggle(
                    id = "toggle_lens",
                    label = ctx.msg("rwpp.diplomacy.action.mapLens", "Map Lens"),
                    labelKey = "rwpp.diplomacy.action.mapLens",
                    checked = mapLensEnabled,
                ),
                tabs = listOf(
                    PanelTab("alliances", ctx.msg("rwpp.diplomacy.tab.alliances", "Alliances"), "rwpp.diplomacy.tab.alliances", alliancesBlocks),
                    PanelTab("operations", ctx.msg("rwpp.diplomacy.tab.operations", "Operations"), "rwpp.diplomacy.tab.operations", operationsBlocks),
                ),
            ),
        )
    }

    private fun buildPlayerRow(
        ctx: SharedBuildContext,
        team: Int,
        viewer: Int,
        viewerVassalage: Vassalage?,
        snapshot: DiplomacySnapshot,
        accentColor: Int,
        isFocused: Boolean,
        actions: List<SurfaceAction>,
    ): PanelRow {
        val level = ctx.pactOf(viewer, team)
        val power = ctx.scoreByTeam[team] ?: 0
        val pct = (power * 100.0 / ctx.totalPower).roundToInt()
        val vassalEntry = ctx.vassalByTeam[team]
        val notice = ctx.warNoticeBetween(viewer, team)
        val sb = StringBuilder(48)
        fun appendTag(tag: String) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append(tag)
        }
        if (team == viewer) appendTag(ctx.msg("rwpp.diplomacy.tag.you", "You"))
        if (team in ctx.aiSet) appendTag("AI")
        if (team in ctx.defeatedSet) appendTag(ctx.msg("rwpp.diplomacy.tag.defeated", "Defeated"))
        if (vassalEntry != null) appendTag("${ctx.msg("rwpp.diplomacy.row.vassal", "Vassal")} (${ctx.name(vassalEntry.lord)})")
        if (team in snapshot.frozenTeams) appendTag(ctx.msg("rwpp.diplomacy.tag.frozen", "Frozen"))
        if (isFocused) appendTag(ctx.msg("rwpp.diplomacy.tag.focus", "FOCUS"))
        if (notice != null) {
            val sec = (((notice.expiresAtTick - snapshot.currentTick).coerceAtLeast(0L) + 59L) / 60L).toInt()
            appendTag("${ctx.msg("rwpp.diplomacy.tag.warIn", "War in")} ${sec}s")
        }
        appendTag("$pct%")

        val badgeKey = when {
            team == viewer -> null
            vassalEntry?.lord == viewer -> "rwpp.diplomacy.row.vassal"
            viewerVassalage?.lord == team -> "rwpp.diplomacy.row.lord"
            else -> level.localizationKey()
        }
        val badgeFallback = if (badgeKey == null) "" else ctx.msg(badgeKey, level.name)
        return PanelRow(
            id = "team_$team",
            accentColorArgb = accentColor,
            title = ctx.name(team),
            badge = badgeFallback,
            badgeKey = badgeKey,
            badgeColorArgb = if (team == viewer) null else colorForPact(level),
            subtitle = sb.toString(),
            actions = actions,
            collapsibleActions = true,
            initiallyExpanded = false,
        )
    }

    /** Maps every team id to the canonical representative (min id) of its alliance bloc. */
    fun allianceBlocMap(players: List<Int>, pacts: List<PactChange>): Map<Int, Int> {
        val pactFast = ByteArray(MATRIX_FAST * MATRIX_FAST)
        var pactOverflow: HashMap<Long, PactLevel>? = null
        for (p in pacts) {
            if (p.level != PactLevel.ALLIANCE) continue
            if (p.left in 0 until MATRIX_FAST && p.right in 0 until MATRIX_FAST) {
                pactFast[p.left * MATRIX_FAST + p.right] = PactLevel.ALLIANCE.ordinal.toByte()
                pactFast[p.right * MATRIX_FAST + p.left] = PactLevel.ALLIANCE.ordinal.toByte()
            } else {
                val map = pactOverflow ?: HashMap<Long, PactLevel>().also { pactOverflow = it }
                map[pairKey(p.left, p.right)] = PactLevel.ALLIANCE
            }
        }
        fun pactOf(a: Int, b: Int): PactLevel {
            if (a == b) return PactLevel.ALLIANCE
            if (a in 0 until MATRIX_FAST && b in 0 until MATRIX_FAST) {
                return PactLevel.entries[pactFast[a * MATRIX_FAST + b].toInt()]
            }
            return pactOverflow?.get(pairKey(a, b)) ?: PactLevel.WAR
        }
        val blocs = computeAllianceBlocsFast(players, ::pactOf)
        val result = HashMap<Int, Int>(players.size * 2)
        for (members in blocs) {
            val rep = members.first()
            for (member in members) result[member] = rep
        }
        return result
    }

    private fun computeAllianceBlocsFast(players: List<Int>, pactOf: (Int, Int) -> PactLevel): List<List<Int>> {
        val sorted = players.sorted()
        val visited = HashSet<Int>(sorted.size * 2)
        val result = ArrayList<List<Int>>(sorted.size)
        val queue = ArrayDeque<Int>(8)
        for (player in sorted) {
            if (!visited.add(player)) continue
            val members = ArrayList<Int>(4)
            queue.add(player)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                members += current
                for (other in sorted) {
                    if (other !in visited && pactOf(current, other) == PactLevel.ALLIANCE) {
                        visited += other
                        queue.add(other)
                    }
                }
            }
            members.sort()
            result += members
        }
        return result
    }

    private fun pairKey(a: Int, b: Int): Long {
        val lo = minOf(a, b).toLong() and 0xFFFFFFFFL
        val hi = maxOf(a, b).toLong() and 0xFFFFFFFFL
        return (lo shl 32) or hi
    }

    private fun colorForPact(level: PactLevel): Int = when (level) {
        PactLevel.WAR -> COLOR_WAR
        PactLevel.NON_AGGRESSION -> COLOR_NAP
        PactLevel.ALLIANCE -> COLOR_ALLIANCE
    }
}
