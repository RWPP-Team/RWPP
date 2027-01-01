/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui


import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import io.github.rwpp.AppContext
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.config.UnitMapColorMode
import io.github.rwpp.game.hud.NativeHudGroups
import io.github.rwpp.api.ui.aero.AeroSettingDropDown
import io.github.rwpp.api.ui.aero.AeroSettingGroup
import io.github.rwpp.api.ui.aero.AeroSettingRow
import io.github.rwpp.api.ui.aero.AeroSettingSlider
import io.github.rwpp.api.ui.aero.AeroSettingToggle
import org.koin.compose.koinInject
import kotlin.math.roundToInt

/** Both settings entry points edit the existing persisted fields. No migration or reset. */
@Composable
internal fun ClientHudSettings(settings: Settings) {
    val appContext = koinInject<AppContext>()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AeroSettingGroup("GENERAL") {
            AeroSettingToggle(
                readI18n("rwpp.settings.hideOriginalHud"),
                settings.hideOriginalHud
            ) { appKoin.get<GameScreen>().setOriginalHudHidden(it, persist = false) }
            AeroSettingToggle(
                readI18n("rwpp.settings.showHotkeyHints"),
                settings.showHotkeyHints,
            ) { settings.showHotkeyHints = it }
            AeroSettingToggle(
                readI18n("rwpp.settings.hideOriginalCredits"),
                settings.hideOriginalCredits,
            ) { settings.hideOriginalCredits = it }
            AeroSettingToggle(
                label = readI18n("rwpp.hud.editor.settings.creditsFlashEffect"),
                defaultValue = settings.hudCreditsFlashEffect,
                subLabel = readI18n("rwpp.hud.editor.settings.creditsFlashEffect.hint"),
                onCheckedChange = { settings.hudCreditsFlashEffect = it },
            )
            AeroSettingToggle(
                label = readI18n("rwpp.settings.enhancedReinforceTroops"),
                defaultValue = settings.enhancedReinforceTroops,
                subLabel = readI18n("rwpp.settings.enhancedReinforceTroops.hint"),
                onCheckedChange = { settings.enhancedReinforceTroops = it }
            )
            AeroSettingToggle(
                label = readI18n("rwpp.settings.showUnitTargetLine"),
                defaultValue = settings.showUnitTargetLine,
                onCheckedChange = { settings.showUnitTargetLine = it }
            )

            var unitMapColorMode by remember(settings) { mutableStateOf(settings.unitMapColorMode) }
            AeroSettingDropDown(
                label = readI18n("rwpp.settings.unitMapColorMode"),
                items = listOf(
                    readI18n("rwpp.settings.unitMapColorMode.player"),
                    readI18n("rwpp.settings.unitMapColorMode.team"),
                    readI18n("rwpp.settings.unitMapColorMode.relation"),
                ),
                selectedIndex = unitMapColorMode.ordinal,
                onItemSelected = { index, _ ->
                    val mode = UnitMapColorMode.entries[index]
                    unitMapColorMode = mode
                    settings.unitMapColorMode = mode
                },
            )

            var mapTextScale by remember(settings) { mutableFloatStateOf(settings.mapTextScale.coerceIn(0.5f, 2f)) }

            AeroSettingToggle(
                readI18n("rwpp.settings.advancedRallyPoints"),
                settings.advancedRallyPoints,
                onCheckedChange = { settings.advancedRallyPoints = it },
            )
            AeroSettingToggle(
                readI18n("rwpp.settings.singleUnitMoveAssist"),
                settings.singleUnitMoveAssist,
                onCheckedChange = { settings.singleUnitMoveAssist = it },
            )

            AeroSettingToggle(
                readI18n("rwpp.settings.overflowProductionQueue"),
                settings.overflowProductionQueue,
                onCheckedChange = { settings.overflowProductionQueue = it },
            )
            AeroSettingToggle(
                label = readI18n("rwpp.settings.constructionAssistance"),
                defaultValue = settings.constructionAssistanceEnabled,
                subLabel = readI18n("rwpp.settings.constructionAssistance.hint"),
                onCheckedChange = { settings.constructionAssistanceEnabled = it },
            )
            AeroSettingToggle(
                readI18n("rwpp.graphics.terrainEdgeBuilding"),
                settings.terrainEdgeBuilding,
                onCheckedChange = { settings.terrainEdgeBuilding = it },
            )
            AeroSettingSlider(
                label = readI18n("rwpp.settings.mapTextScale"),
                value = mapTextScale,
                onValueChange = { mapTextScale = it; settings.mapTextScale = it },
                valueRange = 0.5f..2f,
                valueFormat = { "${(it * 100).roundToInt()}%" },
            )
            AeroSettingToggle(
                label = readI18n("rwpp.settings.mapTextFixedWorldSize"),
                defaultValue = settings.mapTextFixedWorldSize,
                subLabel = readI18n("rwpp.settings.mapTextFixedWorldSize.hint"),
            ) { settings.mapTextFixedWorldSize = it }

            AeroSettingToggle(
                label = readI18n("rwpp.settings.targetedSalvo"),
                defaultValue = settings.showTargetedSalvo,
                subLabel = readI18n("rwpp.settings.targetedSalvo.hint"),
                onCheckedChange = { settings.showTargetedSalvo = it },
            )

            AeroSettingToggle(
                label = readI18n("rwpp.settings.factoryEconomy"),
                defaultValue = settings.showFactoryEconomy,
                subLabel = readI18n("rwpp.settings.factoryEconomy.hint"),
                onCheckedChange = { settings.showFactoryEconomy = it }
            )

            if (appContext.isAndroid()) {
                AeroSettingToggle(
                    label = readI18n("rwpp.settings.extendIntoCutout"),
                    defaultValue = settings.extendIntoCutout,
                    subLabel = readI18n("rwpp.settings.extendIntoCutout.hint"),
                    onCheckedChange = { settings.extendIntoCutout = it },
                )
                AeroSettingToggle(
                    label = readI18n("rwpp.settings.enableVolumeKeyMapping"),
                    defaultValue = settings.enableVolumeKeyMapping,
                    onCheckedChange = { settings.enableVolumeKeyMapping = it }
                )
            }
            if (appContext.isDesktop()) {
                AeroSettingToggle(
                    label = readI18n("rwpp.settings.mouseMoveView"),
                    defaultValue = settings.mouseMoveView,
                    onCheckedChange = { settings.mouseMoveView = it }
                )
            }
        }
        AeroSettingGroup(
            title = "SMART SELECTION",
            tag = "OPTIONAL"
        ) {
            SmartSelectionSettings(settings)
        }
        AeroSettingGroup("SURVIVAL") {
            var showPoints by remember { mutableStateOf(settings.showSurvivalSpawnPoints) }
            AeroSettingToggle(readI18n("rwpp.survival.showSpawnPoints"), showPoints) {
                settings.showSurvivalSpawnPoints = it
                showPoints = it
            }
            if (showPoints) {
                AeroSettingToggle(readI18n("rwpp.survival.showWaveAtSpawn"), settings.showSurvivalWaveAtSpawn) {
                    settings.showSurvivalWaveAtSpawn = it
                }
            }
        }
        AeroSettingGroup("AERO EFFECTS") {
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.selection"),
                settings.aeroSelection
            ) { settings.aeroSelection = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.damageTrail"),
                settings.aeroDamageAnimation
            ) { settings.aeroDamageAnimation = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.damageNumbers"),
                settings.aeroDamageNumbers
            ) { settings.aeroDamageNumbers = it }
            AeroSettingToggle(readI18n("rwpp.hud.editor.settings.orderClickEffects"), settings.aeroOrderClickEffects) {
                settings.aeroOrderClickEffects = it
            }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.orderEffects"),
                settings.aeroOrderEffects
            ) { settings.aeroOrderEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.waypointEffects"),
                settings.aeroWaypointEffects
            ) { settings.aeroWaypointEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.guardEffects"),
                settings.aeroGuardEffects
            ) { settings.aeroGuardEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.hoverEffects"),
                settings.aeroHoverEffects
            ) { settings.aeroHoverEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.unitGlow"),
                settings.aeroUnitGlowHighlight
            ) { settings.aeroUnitGlowHighlight = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.rallyEffects"),
                settings.aeroRallyPointEffects
            ) { settings.aeroRallyPointEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.productionLabels"),
                settings.aeroProductionLabels
            ) { settings.aeroProductionLabels = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.alliedProduction"),
                settings.aeroAlliedProductionLabels
            ) { settings.aeroAlliedProductionLabels = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.buildEffects"),
                settings.aeroBuildEffects
            ) { settings.aeroBuildEffects = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.groupOrders"),
                settings.aeroGroupOrders
            ) { settings.aeroGroupOrders = it }
            var exclusiveUnitGroups by remember(settings) { mutableStateOf(settings.exclusiveUnitGroups) }
            AeroSettingToggle(
                label = readI18n("rwpp.settings.exclusiveUnitGroups"),
                defaultValue = exclusiveUnitGroups,
                subLabel = readI18n("rwpp.settings.exclusiveUnitGroups.hint"),
            ) {
                NativeHudGroups.setExclusiveMembership(settings, it)
                exclusiveUnitGroups = it
            }
            WorldUnitGroupsSetting(settings, exclusiveUnitGroups)

        }
        AeroSettingGroup("UNIT OVERLAYS") {
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.rangeAnimations"),
                settings.aeroRangeEffects
            ) { settings.aeroRangeEffects = it }
            AeroSettingToggle(readI18n("rwpp.hud.editor.settings.rangeTeamColors"), settings.aeroRangeUseTeamColors) {
                settings.aeroRangeUseTeamColors = it
            }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.enemyRanges"),
                settings.aeroEnemyRangesOnly
            ) { settings.aeroEnemyRangesOnly = it }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.buildingRanges"),
                settings.showBuildingAttackRange
            ) { settings.showBuildingAttackRange = it }
            val rangeTypes = Settings.unitAttackRangeTypes
            var selected by remember {
                mutableIntStateOf(
                    rangeTypes.indexOf(settings.showAttackRangeUnit).coerceAtLeast(0)
                )
            }
            AeroSettingDropDown(
                label = readI18n("rwpp.hud.editor.settings.unitRanges"),
                items = listOf(
                    "rangeOff",
                    "rangeGround",
                    "rangeAir",
                    "rangeAll"
                ).map { readI18n("rwpp.hud.editor.settings.$it") },
                selectedIndex = selected,
                onItemSelected = { index, _ -> selected = index; settings.showAttackRangeUnit = rangeTypes[index] },
            )
        }
        AeroSettingGroup("MINIMAP") {
            AeroSettingToggle(
                readI18n("rwpp.settings.minimapUsePlayerColors"),
                settings.minimapUsePlayerColors
            ) { settings.minimapUsePlayerColors = it }
        }
        AeroSettingGroup("CONTROLS") {
            AeroSettingToggle(readI18n("rwpp.settings.holdFire"), settings.holdFireEnabled) {
                settings.holdFireEnabled = it
            }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.attackActions"),
                settings.showExtraButton
            ) { settings.showExtraButton = it }
            val counts = remember { (0..10).map(Int::toString) }
            var selected by remember { mutableIntStateOf(settings.maxDisplayUnitGroupCount.coerceIn(0, 10)) }
            AeroSettingDropDown(
                readI18n("rwpp.hud.editor.settings.visibleGroups"), counts, selectedIndex = selected,
                onItemSelected = { index, _ -> selected = index; settings.maxDisplayUnitGroupCount = index })
        }
        AeroSettingGroup("CHAT") {
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.chatTeam"),
                settings.hudChatShowTeam
            ) { settings.hudChatShowTeam = it; UI.refreshChatMessages() }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.chatSpawn"),
                settings.hudChatShowSpawn
            ) { settings.hudChatShowSpawn = it; UI.refreshChatMessages() }
            AeroSettingToggle(
                readI18n("rwpp.hud.editor.settings.chatTimestamp"),
                settings.hudChatShowTimestamp
            ) { settings.hudChatShowTimestamp = it }
        }

    }
}

@Composable
internal fun WorldUnitGroupsSetting(settings: Settings, exclusiveUnitGroups: Boolean = settings.exclusiveUnitGroups) {
    val label = readI18n("rwpp.hud.editor.settings.worldUnitGroups")
    if (exclusiveUnitGroups) {
        AeroSettingToggle(label, settings.aeroWorldUnitGroups) { settings.aeroWorldUnitGroups = it }
    } else {
        AeroSettingRow(label = label, subLabel = readI18n("rwpp.hud.editor.settings.worldUnitGroups.requiresExclusive")) {}
    }
}

@Composable
private fun SmartSelectionSettings(settings: Settings) {
    SmartSelectionExtraBuilderTypesButton(settings)
}
