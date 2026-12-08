/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Identifies a declarative in-match UI surface owned by an extension. */
data class ExtensionSurfaceKey(val id: String) {
    init {
        require(id.isNotBlank() && id.length <= 80) { "Invalid extension surface id" }
    }
}

/** An interactive button rendered by the host client; clicking invokes the owning extension callback. */
data class SurfaceAction(
    val id: String,
    val label: String,
    val labelKey: String? = null,
    val accentColorArgb: Int? = null,
    val enabled: Boolean = true,
) {
    init {
        require(id.isNotBlank() && id.length <= 96) { "Invalid surface action id" }
        require(label.isNotBlank()) { "Surface action needs a fallback label" }
    }
}

/** A toggle action rendered inside a surface header or bar. */
data class SurfaceToggle(
    val id: String,
    val label: String,
    val labelKey: String? = null,
    val checked: Boolean,
    val accentColorArgb: Int? = null,
) {
    init {
        require(id.isNotBlank() && id.length <= 96) { "Invalid surface toggle id" }
    }
}

/** One proportional slice inside a multi-segment status bar. */
data class BarSegment(
    val label: String,
    val labelKey: String? = null,
    val fraction: Float,
    val colorArgb: Int,
) {
    init {
        require(fraction.isFinite() && fraction >= 0f) { "Bar segment fraction must be non-negative" }
    }
}

/** Compact HUD launcher button with optional unread badge, alert tint, and mini segmented bar. */
data class HudLauncher(
    val title: String,
    val titleKey: String? = null,
    val badgeCount: Int = 0,
    val alertColorArgb: Int? = null,
    val miniBar: List<BarSegment> = emptyList(),
    val hotkeyHint: String? = null,
)

/** Interactive toast/inbox card displayed cleanly on the HUD. */
data class HudNotificationCard(
    val id: String,
    val accentColorArgb: Int,
    val title: String,
    val titleKey: String? = null,
    val subtitle: String = "",
    val subtitleKey: String? = null,
    val progress: Float? = null,
    val actions: List<SurfaceAction> = emptyList(),
)

/** Compact contextual strip displayed when the player selects [unitId] on the map. */
data class HudUnitStrip(
    val unitId: Long,
    val accentColorArgb: Int,
    val title: String,
    val status: String,
    val statusKey: String? = null,
    val actions: List<SurfaceAction> = emptyList(),
    val openPanelLabel: String = "Panel",
    val openPanelLabelKey: String? = null,
)

/** One item row inside a [SectionCardBlock]. */
data class PanelRow(
    val id: String,
    val accentColorArgb: Int? = null,
    val title: String,
    val titleKey: String? = null,
    val badge: String = "",
    val badgeKey: String? = null,
    val badgeColorArgb: Int? = null,
    val subtitle: String = "",
    val subtitleKey: String? = null,
    val actions: List<SurfaceAction> = emptyList(),
    /** When true, clicking the row toggles visibility of [actions]. */
    val collapsibleActions: Boolean = false,
    val initiallyExpanded: Boolean = false,
)

/** One chronological log entry inside a [FeedBlock]. */
data class FeedEntry(
    val id: String,
    val timestamp: String,
    val text: String,
    val colorArgb: Int? = null,
)

/** Generic building blocks rendered inside a [PanelTab]. */
sealed interface PanelBlock {
    val id: String

    data class SegmentedBarBlock(
        override val id: String,
        val title: String,
        val titleKey: String? = null,
        val notice: String = "",
        val noticeKey: String? = null,
        val noticeColorArgb: Int? = null,
        val segments: List<BarSegment>,
    ) : PanelBlock

    data class SectionCardBlock(
        override val id: String,
        val accentColorArgb: Int? = null,
        val title: String,
        val titleKey: String? = null,
        val subtitle: String = "",
        val subtitleKey: String? = null,
        val badge: String = "",
        val badgeKey: String? = null,
        val badgeColorArgb: Int? = null,
        val headerActions: List<SurfaceAction> = emptyList(),
        val rows: List<PanelRow> = emptyList(),
        val footerActions: List<SurfaceAction> = emptyList(),
    ) : PanelBlock

    data class NoticeBlock(
        override val id: String,
        val text: String,
        val textKey: String? = null,
        val accentColorArgb: Int? = null,
    ) : PanelBlock

    data class FeedBlock(
        override val id: String,
        val title: String,
        val titleKey: String? = null,
        val entries: List<FeedEntry>,
    ) : PanelBlock
}

/** One tab page inside a [PanelDialogSpec]. */
data class PanelTab(
    val id: String,
    val title: String,
    val titleKey: String? = null,
    val blocks: List<PanelBlock>,
)

/** Full tabbed Aero modal dialog driven declaratively by an extension. */
data class PanelDialogSpec(
    val title: String,
    val titleKey: String? = null,
    val subtitle: String = "",
    val headerToggle: SurfaceToggle? = null,
    val tabs: List<PanelTab>,
)

/** Complete declarative UI state published by one extension surface. */
data class ExtensionSurfaceState(
    val hudLabel: String,
    val hudLabelKey: String? = null,
    val launcher: HudLauncher? = null,
    val notifications: List<HudNotificationCard> = emptyList(),
    val unitStrip: HudUnitStrip? = null,
    val dialog: PanelDialogSpec? = null,
) {
    /** Returns true when [actionId] matches an interactive enabled action or toggle in this state. */
    fun allowsAction(actionId: String): Boolean {
        if (notifications.any { card -> card.actions.any { it.id == actionId && it.enabled } }) return true
        if (unitStrip?.actions?.any { it.id == actionId && it.enabled } == true) return true
        val dlg = dialog ?: return false
        if (dlg.headerToggle?.id == actionId) return true
        for (tab in dlg.tabs) {
            for (block in tab.blocks) {
                if (block is PanelBlock.SectionCardBlock) {
                    if (block.headerActions.any { it.id == actionId && it.enabled }) return true
                    if (block.footerActions.any { it.id == actionId && it.enabled }) return true
                    if (block.rows.any { row -> row.actions.any { it.id == actionId && it.enabled } }) return true
                }
            }
        }
        return false
    }
}

/** Handle returned when registering a local extension surface. */
interface ExtensionSurfaceHandle : AutoCloseable {
    fun publish(state: ExtensionSurfaceState?)
}

/**
 * Handle returned when registering a host-authoritative extension surface.
 * Pass a [teamId] to deliver a private per-player view; pass null to publish a shared public view.
 * The core engine replicates published data to connected clients automatically without requiring
 * the extension to be installed on guests.
 */
interface HostedSurfaceHandle : AutoCloseable {
    fun publish(state: ExtensionSurfaceState?, teamId: Int? = null)
}

/**
 * Registry of generic declarative UI surfaces published by extensions without depending on Compose.
 * The client renders every active surface using its standard Aero theme and dispatches clicks back
 * to the local extension or, for remote guests, over the host-authoritative data channel.
 */
object ExtensionSurfaces {
    private class HostEntry(val onAction: (teamId: Int, actionId: String) -> Unit) {
        var publicState: ExtensionSurfaceState? = null
        val privateStates = HashMap<Int, ExtensionSurfaceState>()
        fun effectiveFor(teamId: Int): ExtensionSurfaceState? = privateStates[teamId] ?: publicState
    }

    private val lock = Any()
    private val handlers = HashMap<ExtensionSurfaceKey, (String) -> Unit>()
    private val hosted = LinkedHashMap<ExtensionSurfaceKey, HostEntry>()
    private val state = MutableStateFlow<Map<ExtensionSurfaceKey, ExtensionSurfaceState>>(emptyMap())
    val surfaces: StateFlow<Map<ExtensionSurfaceKey, ExtensionSurfaceState>> = state.asStateFlow()

    private val keysState = MutableStateFlow<Set<ExtensionSurfaceKey>>(emptySet())

    /** Emits ONLY when the set of active surface keys changes (match start/end), never on content refreshes. */
    val surfaceKeys: StateFlow<Set<ExtensionSurfaceKey>> = keysState.asStateFlow()

    /** Internal engine bridge hooks wired by the core runtime. */
    @Volatile
    var localTeamIdProvider: () -> Int = { 0 }

    @Volatile
    var onHostPublish: ((key: ExtensionSurfaceKey, targetTeamId: Int?, resolveForTeam: (Int) -> ExtensionSurfaceState?) -> Unit)? = null

    @Volatile
    var onHostClose: ((key: ExtensionSurfaceKey) -> Unit)? = null

    @Volatile
    var onClientDispatch: ((key: ExtensionSurfaceKey, actionId: String) -> Boolean)? = null

    fun register(key: ExtensionSurfaceKey, onAction: (String) -> Unit): ExtensionSurfaceHandle {
        synchronized(lock) { handlers[key] = onAction }
        return object : ExtensionSurfaceHandle {
            override fun publish(state: ExtensionSurfaceState?) {
                updateLocal(key, state)
            }

            override fun close() {
                synchronized(lock) {
                    if (handlers[key] === onAction) handlers.remove(key)
                }
                updateLocal(key, null)
            }
        }
    }

    fun registerHost(key: ExtensionSurfaceKey, onAction: (teamId: Int, actionId: String) -> Unit): HostedSurfaceHandle {
        val entry = HostEntry(onAction)
        synchronized(lock) { hosted[key] = entry }
        return object : HostedSurfaceHandle {
            override fun publish(state: ExtensionSurfaceState?, teamId: Int?) {
                val changed = synchronized(lock) {
                    if (hosted[key] !== entry) return
                    if (teamId == null) {
                        if (entry.publicState == state) return
                        entry.publicState = state
                    } else {
                        val prev = entry.privateStates[teamId]
                        if (prev == state) return
                        if (state == null) entry.privateStates.remove(teamId) else entry.privateStates[teamId] = state
                    }
                    true
                }
                if (!changed) return
                val localTeam = localTeamIdProvider()
                if (teamId == null || teamId == localTeam) {
                    val localEffective = synchronized(lock) {
                        if (hosted[key] === entry) entry.effectiveFor(localTeam) else null
                    }
                    updateLocal(key, localEffective)
                }
                onHostPublish?.invoke(key, teamId) { peerTeam ->
                    synchronized(lock) { if (hosted[key] === entry) entry.effectiveFor(peerTeam) else null }
                }
            }

            override fun close() {
                val removed = synchronized(lock) {
                    if (hosted[key] === entry) {
                        hosted.remove(key)
                        true
                    } else false
                }
                if (removed) {
                    updateLocal(key, null)
                    onHostClose?.invoke(key)
                }
            }
        }
    }

    /** Returns all active hosted surface states visible to [teamId], used for initial peer sync. */
    fun hostedSnapshotFor(teamId: Int): Map<ExtensionSurfaceKey, ExtensionSurfaceState> = synchronized(lock) {
        val result = LinkedHashMap<ExtensionSurfaceKey, ExtensionSurfaceState>()
        for ((key, entry) in hosted) {
            entry.effectiveFor(teamId)?.let { result[key] = it }
        }
        result
    }

    /** Applies a surface state replicated from the authoritative host on a remote guest client. */
    fun applyRemote(key: ExtensionSurfaceKey, surface: ExtensionSurfaceState?) {
        updateLocal(key, surface)
    }

    /** Dispatches a validated action received from a remote guest to the host-registered handler. */
    fun handleRemoteAction(teamId: Int, key: ExtensionSurfaceKey, actionId: String): Boolean {
        val handler = synchronized(lock) {
            val entry = hosted[key] ?: return false
            val current = entry.effectiveFor(teamId) ?: return false
            if (!current.allowsAction(actionId)) return false
            entry.onAction
        }
        handler(teamId, actionId)
        return true
    }

    fun dispatch(key: ExtensionSurfaceKey, actionId: String) {
        val localHandler = synchronized(lock) { handlers[key] }
        if (localHandler != null) {
            localHandler(actionId)
            return
        }
        val localTeam = localTeamIdProvider()
        val hostedHandler = synchronized(lock) {
            val entry = hosted[key] ?: return@synchronized null
            val current = entry.effectiveFor(localTeam) ?: return@synchronized null
            if (!current.allowsAction(actionId)) return@synchronized null
            entry.onAction
        }
        if (hostedHandler != null) {
            hostedHandler(localTeam, actionId)
            return
        }
        onClientDispatch?.invoke(key, actionId)
    }

    fun clearPlayer(teamId: Int) {
        synchronized(lock) {
            for (entry in hosted.values) entry.privateStates.remove(teamId)
        }
    }

    fun clearMatch() {
        synchronized(lock) {
            for (entry in hosted.values) {
                entry.publicState = null
                entry.privateStates.clear()
            }
        }
        state.value = emptyMap()
        if (keysState.value.isNotEmpty()) keysState.value = emptySet()
    }

    fun clear() {
        synchronized(lock) {
            handlers.clear()
            hosted.clear()
        }
        state.value = emptyMap()
        if (keysState.value.isNotEmpty()) keysState.value = emptySet()
    }

    private fun updateLocal(key: ExtensionSurfaceKey, surface: ExtensionSurfaceState?) {
        var nextKeys: Set<ExtensionSurfaceKey>? = null
        state.update { current ->
            val next = LinkedHashMap(current)
            if (surface == null) next.remove(key) else next[key] = surface
            val unmodifiable = Collections.unmodifiableMap(next)
            if (unmodifiable.keys != current.keys) {
                nextKeys = Collections.unmodifiableSet(LinkedHashSet(unmodifiable.keys))
            }
            unmodifiable
        }
        nextKeys?.let { keysState.value = it }
    }
}
