/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.extension.*
import io.github.rwpp.api.game.rules.AreaRestrictions
import io.github.rwpp.api.game.rules.NativeDiplomacyRules
import io.github.rwpp.api.game.rules.ScheduledSimMutation
import io.github.rwpp.api.game.rules.SyncedAreaGrid
import io.github.rwpp.api.game.rules.SyncedRoomRules
import io.github.rwpp.api.game.rules.SyncedRoomRulesState
import io.github.rwpp.api.game.rules.SyncedSimMutation
import io.github.rwpp.api.game.rules.TeamAllianceEntry
import sun.misc.Unsafe
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExtensionDataProtocolTest {
    @AfterTest
    fun cleanup() {
        SyncedRoomRules.clearMatch()
        SyncedRoomRules.localTeamIdProvider = { 0 }
        SyncedRoomRules.onHostPublish = null
        SyncedSimulationExecutor.clearMatchState()
        SyncedSimulationExecutor.onHostBroadcast = null
        SyncedSimulationExecutor.mutationApplierOverride = null
    }

    @Test
    fun surfaceStateCodecRoundTripAllBlocks() {
        val state = ExtensionSurfaceState(
            hudLabel = "外交",
            hudLabelKey = "rwpp.diplomacy.hud.actions",
            launcher = HudLauncher(
                title = "外交",
                titleKey = "rwpp.diplomacy.hud.actions",
                badgeCount = 3,
                alertColorArgb = 0xffff7d8a.toInt(),
                miniBar = listOf(
                    BarSegment("联盟 A (60%)", null, 60f, 0xff00ff88.toInt()),
                    BarSegment("联盟 B (40%)", null, 40f, 0xffff5555.toInt()),
                ),
                hotkeyHint = "F8",
            ),
            notifications = listOf(
                HudNotificationCard(
                    id = "offer_7",
                    accentColorArgb = 0xff7de8c4.toInt(),
                    title = "Alice",
                    subtitle = "互不侵犯条约",
                    progress = 0.75f,
                    actions = listOf(
                        SurfaceAction("accept_7", "接受", "rwpp.diplomacy.action.accept", 0xff90f0a6.toInt(), enabled = true),
                        SurfaceAction("reject_7", "拒绝", "rwpp.diplomacy.action.reject", 0xffffb28a.toInt(), enabled = true),
                    ),
                ),
            ),
            unitStrip = HudUnitStrip(
                unitId = 123456L,
                accentColorArgb = 0xffffd76f.toInt(),
                title = "Bob",
                status = "互不侵犯",
                statusKey = "rwpp.diplomacy.pact.nonAggression",
                actions = listOf(SurfaceAction("ally_2", "提议同盟", "rwpp.diplomacy.action.alliance")),
                openPanelLabel = "外交面板",
                openPanelLabelKey = "rwpp.diplomacy.action.openPanel",
            ),
            dialog = PanelDialogSpec(
                title = "外交",
                titleKey = "rwpp.diplomacy.hud.actions",
                subtitle = "2 联盟",
                headerToggle = SurfaceToggle("toggle_lens", "外交视图", "rwpp.diplomacy.action.mapLens", checked = true),
                tabs = listOf(
                    PanelTab(
                        id = "alliances",
                        title = "联盟",
                        titleKey = "rwpp.diplomacy.tab.alliances",
                        blocks = listOf(
                            PanelBlock.NoticeBlock("n1", "指挥已冻结", "rwpp.diplomacy.notice.frozen", 0xffd5acff.toInt()),
                            PanelBlock.SegmentedBarBlock(
                                id = "bar",
                                title = "战力平衡",
                                titleKey = "rwpp.diplomacy.section.powerBalance",
                                notice = "强势联盟",
                                noticeColorArgb = 0xffffcc57.toInt(),
                                segments = listOf(BarSegment("A", null, 1f, 0xff112233.toInt())),
                            ),
                            PanelBlock.SectionCardBlock(
                                id = "sec1",
                                accentColorArgb = 0xff7de8c4.toInt(),
                                title = "联盟 A",
                                subtitle = "战力占比: 60%",
                                badge = "本方联盟",
                                badgeKey = "rwpp.diplomacy.badge.yourBloc",
                                badgeColorArgb = 0xff7de8c4.toInt(),
                                headerActions = listOf(SurfaceAction("ally_1", "申请加入", "rwpp.diplomacy.action.applyJoin")),
                                rows = listOf(
                                    PanelRow(
                                        id = "team_1",
                                        accentColorArgb = 0xff7de8c4.toInt(),
                                        title = "Alice",
                                        badge = "同盟",
                                        badgeKey = "rwpp.diplomacy.pact.alliance",
                                        badgeColorArgb = 0xff7de8c4.toInt(),
                                        subtitle = "AI · 35%",
                                        actions = listOf(SurfaceAction("econ10_1", "援助10%", "rwpp.diplomacy.action.aid10")),
                                        collapsibleActions = true,
                                        initiallyExpanded = false,
                                    ),
                                ),
                                footerActions = listOf(SurfaceAction("ai_0", "移交新AI", enabled = false)),
                            ),
                            PanelBlock.FeedBlock(
                                id = "log",
                                title = "外交日志",
                                titleKey = "rwpp.diplomacy.section.log",
                                entries = listOf(FeedEntry("ev_1", "03:15", "Alice · 宣战 · Bob", 0xffff7d8a.toInt())),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val update = SurfaceStateUpdate(ExtensionSurfaceKey("rwpp:diplomacy"), state)
        val encoded = SurfaceStateUpdateCodec.encode(update)
        val decoded = SurfaceStateUpdateCodec.decode(encoded)
        assertEquals(update, decoded)

        val clearUpdate = SurfaceStateUpdate(ExtensionSurfaceKey("rwpp:diplomacy"), null)
        assertEquals(clearUpdate, SurfaceStateUpdateCodec.decode(SurfaceStateUpdateCodec.encode(clearUpdate)))
    }

    @Test
    fun surfaceActionAndSelectionCodecsRoundTrip() {
        val action = SurfaceActionMessage(ExtensionSurfaceKey("rwpp:diplomacy"), "toggle_lens")
        assertEquals(action, SurfaceActionCodec.decode(SurfaceActionCodec.encode(action)))

        val sel = LocalSelectionSnapshot(
            primaryExternalUnit = null,
            ownedUnitCount = 12,
            ownedLeft = 100f,
            ownedTop = 200f,
            ownedRight = 450f,
            ownedBottom = 600f,
            primaryExternalUnitId = 987654321L,
        )
        assertEquals(sel, SelectionSnapshotCodec.decode(SelectionSnapshotCodec.encode(sel)))
        assertFailsWith<Exception> { SelectionSnapshotCodec.decode(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun mapOverlayCodecRoundTripAndRleCompressesGrid() {
        val cells = IntArray(64 * 64) { idx ->
            when {
                idx < 1000 -> 0x5800ff00
                idx < 3000 -> 0
                else -> 0x58ff0000
            }
        }
        val layer = MapOverlayLayer(
            areas = listOf(WorldAreaOverlay(0f, 0f, 160f, 160f, 0xffffd400.toInt(), alpha = 0.22f, onlyWhenPlacing = true)),
            borders = listOf(WorldBorderSegment(0f, 160f, 160f, 160f, 0xdd00ff00.toInt(), dashed = false, onlyWhenPlacing = false)),
            minimapGrid = MinimapGridOverlay(40f, 64, 64, cells),
        )
        val update = MapOverlayUpdate("rwpp:diplomacy-territory", layer)
        val encoded = MapOverlayUpdateCodec.encode(update)
        // 4096 ints (16 KB raw) with 3 RLE runs should encode far below 2 KB.
        assertTrue(encoded.size < 512, "Expected compact RLE encoding, got ${encoded.size} bytes")
        assertEquals(update, MapOverlayUpdateCodec.decode(encoded))
    }

    @Test
    fun syncedRoomRulesCodecAndLocalHooksWorkForHostAndGuest() {
        val mask = ByteArray(16)
        mask[5] = 1 // col=1, row=1 (world 40..80, 40..80)
        val grid = SyncedAreaGrid(cellSize = 40f, columns = 4, rows = 4, blockedCells = mask, blocksMovement = true)
        val rulesState = SyncedRoomRulesState(ceasefirePairs = listOf(0 to 1, 2 to 3), areaGrid = grid)
        val encoded = SyncedRulesUpdateCodec.encode(SyncedRulesUpdate(rulesState))
        val decoded = SyncedRulesUpdateCodec.decode(encoded)
        assertEquals(rulesState, decoded.state)

        // Verify SyncedAreaGrid building & movement checks (entering blocked, leaving allowed).
        assertTrue(grid.blocksBuilding(45f, 45f, 75f, 75f))
        assertFalse(grid.blocksBuilding(0f, 0f, 40f, 40f)) // touching edge only
        assertTrue(grid.blocksMovement(20f, 60f, 55f, 60f)) // entering blocked cell
        assertFalse(grid.blocksMovement(55f, 60f, 20f, 60f)) // leaving blocked cell is allowed

        // Guest applies remote rules -> NativeDiplomacyRules & AreaRestrictions activate automatically.
        SyncedRoomRules.localTeamIdProvider = { 1 }
        SyncedRoomRules.applyRemote(decoded.state)
        assertTrue(NativeDiplomacyRules.ceasefire?.invoke(0, 1) == true)
        assertTrue(NativeDiplomacyRules.ceasefire?.invoke(1, 0) == true)
        assertFalse(NativeDiplomacyRules.ceasefire?.invoke(0, 2) == true)
        assertTrue(AreaRestrictions.blocksBuilding(1, 45f, 45f, 75f, 75f))
        assertFalse(AreaRestrictions.blocksBuilding(2, 45f, 45f, 75f, 75f))

        // Clearing match removes both hooks cleanly.
        SyncedRoomRules.clearMatch()
        assertNull(NativeDiplomacyRules.ceasefire)
        assertFalse(AreaRestrictions.blocksBuilding(1, 45f, 45f, 75f, 75f))
    }

    @Test
    fun benchmark24And32PeerCodecThroughput() {
        for (peers in listOf(24, 32)) {
            val rows = List(peers) { i ->
                PanelRow(
                    id = "team_$i",
                    accentColorArgb = 0xff7de8c4.toInt(),
                    title = "Player_$i",
                    badge = "战争",
                    badgeKey = "rwpp.diplomacy.pact.war",
                    badgeColorArgb = 0xffff7d8a.toInt(),
                    subtitle = "3%",
                    actions = listOf(
                        SurfaceAction("na_$i", "互不侵犯", "rwpp.diplomacy.action.ceasefire"),
                        SurfaceAction("def_$i", "防御条约", "rwpp.diplomacy.action.defensivePact"),
                        SurfaceAction("ally_$i", "提议同盟", "rwpp.diplomacy.action.alliance"),
                    ),
                    collapsibleActions = true,
                )
            }
            val surface = ExtensionSurfaceState(
                hudLabel = "外交",
                hudLabelKey = "rwpp.diplomacy.hud.actions",
                launcher = HudLauncher("外交", "rwpp.diplomacy.hud.actions", badgeCount = 2, hotkeyHint = "F8"),
                dialog = PanelDialogSpec(
                    title = "外交",
                    titleKey = "rwpp.diplomacy.hud.actions",
                    headerToggle = SurfaceToggle("toggle_lens", "外交视图", "rwpp.diplomacy.action.mapLens", true),
                    tabs = listOf(
                        PanelTab("alliances", "联盟", "rwpp.diplomacy.tab.alliances", listOf(PanelBlock.SectionCardBlock("s", title = "独立势力", rows = rows))),
                    ),
                ),
            )
            val surfaceUpdate = SurfaceStateUpdate(ExtensionSurfaceKey("rwpp:diplomacy"), surface)

            val gridCells = IntArray(128 * 128) { idx ->
                val band = (idx / 1024) % 5
                if (band == 0) 0 else (0x58000000 or (band * 0x223344))
            }
            val overlayUpdate = MapOverlayUpdate(
                "rwpp:diplomacy-territory",
                MapOverlayLayer(
                    areas = List(160) { i -> WorldAreaOverlay(i * 64f, 0f, (i + 1) * 64f, 64f, 0xff4da6ff.toInt(), 0.08f, false) },
                    borders = List(480) { i -> WorldBorderSegment(i * 16f, 0f, (i + 1) * 16f, 0f, 0xdd4da6ff.toInt(), true, false) },
                    minimapGrid = MinimapGridOverlay(64f, 128, 128, gridCells),
                ),
            )
            val rulesMask = ByteArray(128 * 128) { idx -> if (idx % 128 in 20..40) 1 else 0 }
            val rulesUpdate = SyncedRulesUpdate(
                SyncedRoomRulesState(
                    ceasefirePairs = List(12) { i -> i to (i + 1) },
                    areaGrid = SyncedAreaGrid(64f, 128, 128, rulesMask, blocksMovement = true),
                ),
            )

            // Warmup
            repeat(5) {
                SurfaceStateUpdateCodec.decode(SurfaceStateUpdateCodec.encode(surfaceUpdate))
                MapOverlayUpdateCodec.decode(MapOverlayUpdateCodec.encode(overlayUpdate))
                SyncedRulesUpdateCodec.decode(SyncedRulesUpdateCodec.encode(rulesUpdate))
            }

            var surfBytes = 0
            val surfNs = kotlin.system.measureNanoTime {
                repeat(peers) { surfBytes = SurfaceStateUpdateCodec.encode(surfaceUpdate).size }
            }
            val overlayBytes = MapOverlayUpdateCodec.encode(overlayUpdate).size
            val overlayNs = kotlin.system.measureNanoTime {
                // Shared overlay encoded once + 8 ceasefire overrides
                repeat(9) { MapOverlayUpdateCodec.encode(overlayUpdate) }
            }
            val rulesBytes = SyncedRulesUpdateCodec.encode(rulesUpdate).size
            val rulesNs = kotlin.system.measureNanoTime {
                repeat(peers / 2) { SyncedRulesUpdateCodec.encode(rulesUpdate) }
            }

            println(
                "=== CODEC BENCHMARK (${peers}P) === " +
                    "surface=${"%.2f".format(surfNs / 1e6)}ms (${surfBytes}B/peer), " +
                    "overlay=${"%.2f".format(overlayNs / 1e6)}ms (${overlayBytes}B), " +
                    "rules=${"%.2f".format(rulesNs / 1e6)}ms (${rulesBytes}B)"
            )
            assertTrue(surfNs / 1e6 < 20.0)
            assertTrue(overlayBytes < 32_000)
            assertTrue(rulesBytes < 8_000)
        }
    }

    @Test
    fun scheduledSimMutationCodecRoundTripAndValidation() {
        val samples = listOf(
            ScheduledSimMutation(
                targetTick = 120,
                sequence = 1L,
                mutation = SyncedSimMutation.SetTeamAlliances(
                    listOf(
                        TeamAllianceEntry(0, 0, true),
                        TeamAllianceEntry(1, 0, true),
                    ),
                ),
            ),
            ScheduledSimMutation(
                targetTick = 130,
                sequence = 2L,
                mutation = SyncedSimMutation.TransferCredits(0, 1, 250.5),
            ),
            ScheduledSimMutation(
                targetTick = 140,
                sequence = 3L,
                mutation = SyncedSimMutation.TransferUnitsInArea(0, 1, 10f, 20f, 300f, 400f),
            ),
            ScheduledSimMutation(
                targetTick = -1,
                sequence = 4L,
                mutation = SyncedSimMutation.SetSharedControl(1, true),
            ),
            ScheduledSimMutation(
                targetTick = 150,
                sequence = 5L,
                mutation = SyncedSimMutation.SetTeamFrozen(2, true),
            ),
        )
        for (sample in samples) {
            val encoded = ScheduledSimMutationCodec.encode(sample)
            val decoded = ScheduledSimMutationCodec.decode(encoded)
            assertEquals(sample, decoded)
        }

        // Reject invalid targetTick (< -1), negative credit amounts, or inverted area bounds.
        assertFailsWith<IllegalArgumentException> {
            ScheduledSimMutationCodec.decode(
                ScheduledSimMutationCodec.encode(
                    ScheduledSimMutation(-2, 1L, SyncedSimMutation.SetSharedControl(0, true)),
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ScheduledSimMutationCodec.decode(
                ScheduledSimMutationCodec.encode(
                    ScheduledSimMutation(10, 1L, SyncedSimMutation.TransferCredits(0, 1, -5.0)),
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ScheduledSimMutationCodec.decode(
                ScheduledSimMutationCodec.encode(
                    ScheduledSimMutation(10, 1L, SyncedSimMutation.TransferUnitsInArea(0, 1, 50f, 10f, 20f, 30f)),
                ),
            )
        }
    }

    @Test
    fun lockstepHostSchedulesAtNextBlockingFrameAndGuestExecutesAtExactTick() {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe

        val hostNet = (unsafe.allocateInstance(NetworkEngine::class.java) as NetworkEngine).apply {
            networked = true; isServer = true; gameStarted = true; nextBlockingFrame = 120
        }
        val hostEngine = (unsafe.allocateInstance(RWGameEngine::class.java) as RWGameEngine).apply {
            networkEngine = hostNet; simulationTick = 113
        }

        val broadcasts = ArrayList<ScheduledSimMutation>()
        val hostApplied = ArrayList<Pair<Int, SyncedSimMutation>>()
        SyncedSimulationExecutor.onHostBroadcast = { broadcasts += it }
        SyncedSimulationExecutor.mutationApplierOverride = { eng, mut, _ -> hostApplied += eng.simulationTick to mut }

        val allianceOp = SyncedSimMutation.SetTeamAlliances(
            listOf(TeamAllianceEntry(0, 0, true), TeamAllianceEntry(1, 0, true)),
        )
        val creditOp = SyncedSimMutation.TransferCredits(0, 1, 200.0)
        SyncedSimulationExecutor.enqueueHost(allianceOp)
        SyncedSimulationExecutor.enqueueHost(creditOp)

        // Tick 113: host schedules both at nextBlockingFrame=120 and broadcasts without mutating early.
        SyncedSimulationExecutor.beforeTick(hostEngine)
        assertEquals(2, broadcasts.size)
        assertEquals(120, broadcasts[0].targetTick)
        assertEquals(120, broadcasts[1].targetTick)
        assertTrue(hostApplied.isEmpty(), "Host must not mutate before targetTick 120")

        // Tick 119: still before targetTick.
        hostEngine.simulationTick = 119
        SyncedSimulationExecutor.beforeTick(hostEngine)
        assertTrue(hostApplied.isEmpty())

        // Tick 120: executes deterministically in exact sequence order.
        hostEngine.simulationTick = 120
        SyncedSimulationExecutor.beforeTick(hostEngine)
        assertEquals(listOf(120 to allianceOp, 120 to creditOp), hostApplied)

        // Now simulate a lockstep guest receiving the exact broadcast messages (plus a duplicate).
        SyncedSimulationExecutor.clearMatchState()
        val guestApplied = ArrayList<Pair<Int, SyncedSimMutation>>()
        SyncedSimulationExecutor.mutationApplierOverride = { eng, mut, _ -> guestApplied += eng.simulationTick to mut }
        val guestNet = (unsafe.allocateInstance(NetworkEngine::class.java) as NetworkEngine).apply {
            networked = true; isServer = false; gameStarted = true; nextBlockingFrame = 120; resyncCount = 0
        }
        val guestEngine = (unsafe.allocateInstance(RWGameEngine::class.java) as RWGameEngine).apply {
            networkEngine = guestNet; simulationTick = 115
        }

        broadcasts.forEach(SyncedSimulationExecutor::receiveRemote)
        broadcasts.forEach(SyncedSimulationExecutor::receiveRemote) // duplicate delivery must be ignored

        SyncedSimulationExecutor.beforeTick(guestEngine)
        assertTrue(guestApplied.isEmpty(), "Guest must wait until targetTick 120")

        guestEngine.simulationTick = 120
        SyncedSimulationExecutor.beforeTick(guestEngine)
        assertEquals(listOf(120 to allianceOp, 120 to creditOp), guestApplied)

        // Simulate a resync save jumping guest past a stale mutation while keeping a future mutation.
        val staleOp = SyncedSimMutation.SetSharedControl(1, true)
        val futureOp = SyncedSimMutation.SetTeamFrozen(1, true)
        SyncedSimulationExecutor.receiveRemote(ScheduledSimMutation(130, 10L, staleOp))
        SyncedSimulationExecutor.receiveRemote(ScheduledSimMutation(150, 11L, futureOp))
        guestNet.resyncCount = 1
        guestEngine.simulationTick = 140
        SyncedSimulationExecutor.beforeTick(guestEngine)
        assertEquals(2, guestApplied.size, "Stale mutation <= resync tick 140 must be discarded")

        guestEngine.simulationTick = 150
        SyncedSimulationExecutor.beforeTick(guestEngine)
        assertEquals(3, guestApplied.size)
        assertEquals(150 to futureOp, guestApplied.last())
    }
}
