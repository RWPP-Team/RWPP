/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExtensionSurfacesAndOverlaysTest {
    @AfterTest
    fun cleanup() {
        ExtensionSurfaces.clear()
        ExtensionSurfaces.localTeamIdProvider = { 0 }
        ExtensionSurfaces.onHostPublish = null
        ExtensionSurfaces.onHostClose = null
        ExtensionSurfaces.onClientDispatch = null
        MapOverlays.clearAll()
        MapOverlays.localTeamIdProvider = { 0 }
        MapOverlays.onHostPublish = null
        SelectionObserver.clear()
        SelectionObserver.localTeamIdProvider = { 0 }
        SelectionObserver.onLocalReported = null
        SelectionObserver.remoteSyncNeededProvider = { false }
    }

    @Test
    fun surfaceKeysStayStableOnContentRefreshAndIdleSelectionHasNoObservers() {
        assertFalse(SelectionObserver.hasObservers)
        val key = ExtensionSurfaceKey("test:stable")
        val handle = ExtensionSurfaces.registerHost(key) { _, _ -> }
        assertTrue(ExtensionSurfaces.surfaceKeys.value.isEmpty())
        handle.publish(ExtensionSurfaceState(hudLabel = "v1"), teamId = 0)
        val keysAfterFirst = ExtensionSurfaces.surfaceKeys.value
        assertEquals(setOf(key), keysAfterFirst)
        handle.publish(ExtensionSurfaceState(hudLabel = "v2"), teamId = 0)
        // Updating surface content must NOT replace the surfaceKeys Set reference!
        assertTrue(ExtensionSurfaces.surfaceKeys.value === keysAfterFirst)
        handle.close()
        assertTrue(ExtensionSurfaces.surfaceKeys.value.isEmpty())
    }

    @Test
    fun surfacePublishDispatchAndCloseLifecycle() {
        val key = ExtensionSurfaceKey("test:panel")
        val dispatched = ArrayList<String>()
        val handle = ExtensionSurfaces.register(key) { dispatched += it }
        val state = ExtensionSurfaceState(
            hudLabel = "Panel",
            launcher = HudLauncher("PANEL", badgeCount = 2),
        )
        handle.publish(state)
        assertEquals(state, ExtensionSurfaces.surfaces.value[key])
        ExtensionSurfaces.dispatch(key, "act_1")
        assertEquals(listOf("act_1"), dispatched)
        handle.close()
        assertNull(ExtensionSurfaces.surfaces.value[key])
        ExtensionSurfaces.dispatch(key, "act_2")
        assertEquals(listOf("act_1"), dispatched)
    }

    @Test
    fun hostSurfacePerTeamPublishValidationAndClientFallback() {
        val key = ExtensionSurfaceKey("test:hosted")
        val received = ArrayList<Pair<Int, String>>()
        ExtensionSurfaces.localTeamIdProvider = { 0 }
        val publishedTargets = ArrayList<Int?>()
        ExtensionSurfaces.onHostPublish = { _, target, _ -> publishedTargets += target }

        val handle = ExtensionSurfaces.registerHost(key) { teamId, actionId ->
            received += teamId to actionId
        }

        val stateTeam0 = ExtensionSurfaceState(
            hudLabel = "T0",
            notifications = listOf(
                HudNotificationCard(
                    id = "n1",
                    accentColorArgb = 0xff00ff00.toInt(),
                    title = "Offer",
                    actions = listOf(
                        SurfaceAction("accept_1", "Accept", enabled = true),
                        SurfaceAction("disabled_1", "Disabled", enabled = false),
                    ),
                ),
            ),
        )
        val stateTeam1 = ExtensionSurfaceState(
            hudLabel = "T1",
            dialog = PanelDialogSpec(
                title = "Dialog",
                headerToggle = SurfaceToggle("toggle_lens", "Map Lens", checked = true),
                tabs = emptyList(),
            ),
        )

        handle.publish(stateTeam0, teamId = 0)
        handle.publish(stateTeam1, teamId = 1)

        // Local host view sees team 0's private state.
        assertEquals(stateTeam0, ExtensionSurfaces.surfaces.value[key])
        // Snapshot for remote peer team 1 sees team 1's private state.
        assertEquals(stateTeam1, ExtensionSurfaces.hostedSnapshotFor(1)[key])
        assertEquals(listOf<Int?>(0, 1), publishedTargets)

        // Remote action validation: allowed enabled action succeeds, disabled or unknown rejected.
        assertTrue(ExtensionSurfaces.handleRemoteAction(0, key, "accept_1"))
        assertFalse(ExtensionSurfaces.handleRemoteAction(0, key, "disabled_1"))
        assertFalse(ExtensionSurfaces.handleRemoteAction(0, key, "spoofed_action"))
        assertTrue(ExtensionSurfaces.handleRemoteAction(1, key, "toggle_lens"))
        assertFalse(ExtensionSurfaces.handleRemoteAction(1, key, "accept_1"))
        assertEquals(listOf(0 to "accept_1", 1 to "toggle_lens"), received)

        // Local host click dispatches directly to hosted handler.
        ExtensionSurfaces.dispatch(key, "accept_1")
        assertEquals(3, received.size)

        handle.close()
        assertNull(ExtensionSurfaces.surfaces.value[key])

        // On a remote guest (no local/hosted handler), dispatch routes to onClientDispatch.
        val clientDispatched = ArrayList<Pair<ExtensionSurfaceKey, String>>()
        ExtensionSurfaces.onClientDispatch = { k, a -> clientDispatched += k to a; true }
        ExtensionSurfaces.applyRemote(key, stateTeam1)
        ExtensionSurfaces.dispatch(key, "toggle_lens")
        assertEquals(listOf(key to "toggle_lens"), clientDispatched)
    }

    @Test
    fun mapOverlaysAndSelectionObserverWorkGenericallyAcrossTeams() {
        val layer0 = MapOverlayLayer(
            areas = listOf(WorldAreaOverlay(0f, 0f, 10f, 10f, 0xff00ff00.toInt())),
            borders = listOf(WorldBorderSegment(0f, 0f, 10f, 0f, 0xffff0000.toInt())),
            minimapGrid = MinimapGridOverlay(10f, 2, 2, intArrayOf(1, 0, 0, 2)),
        )
        val layer1 = MapOverlayLayer(
            areas = listOf(WorldAreaOverlay(20f, 20f, 30f, 30f, 0xff0000ff.toInt())),
        )
        MapOverlays.localTeamIdProvider = { 0 }
        MapOverlays.publishForTeam("test:layer", layer0, teamId = 0)
        MapOverlays.publishForTeam("test:layer", layer1, teamId = 1)
        assertEquals(layer0, MapOverlays.layers.value["test:layer"])
        assertEquals(layer1, MapOverlays.hostedSnapshotFor(1)["test:layer"])
        MapOverlays.clearHostLayer("test:layer")
        assertTrue(MapOverlays.layers.value.isEmpty())
        assertTrue(MapOverlays.hostedSnapshotFor(1).isEmpty())

        val teamEvents = ArrayList<Pair<Int, Int>>()
        val reg = SelectionObserver.registerForTeam { team, snap -> teamEvents += team to snap.ownedUnitCount }
        SelectionObserver.localTeamIdProvider = { 0 }
        SelectionObserver.report(LocalSelectionSnapshot(ownedUnitCount = 5, ownedLeft = 0f, ownedTop = 0f, ownedRight = 10f, ownedBottom = 10f, primaryExternalUnitId = 42L))
        SelectionObserver.reportRemote(2, LocalSelectionSnapshot(ownedUnitCount = 3, ownedLeft = 5f, ownedTop = 5f, ownedRight = 15f, ownedBottom = 15f, primaryExternalUnitId = 99L))
        assertEquals(5, SelectionObserver.forTeam(0).ownedUnitCount)
        assertEquals(42L, SelectionObserver.forTeam(0).primaryExternalUnitId)
        assertEquals(3, SelectionObserver.forTeam(2).ownedUnitCount)
        assertEquals(99L, SelectionObserver.forTeam(2).primaryExternalUnitId)
        assertEquals(listOf(0 to 5, 2 to 3), teamEvents)
        assertTrue(SelectionObserver.latest.hasOwnedBounds)
        reg.close()
    }
}
