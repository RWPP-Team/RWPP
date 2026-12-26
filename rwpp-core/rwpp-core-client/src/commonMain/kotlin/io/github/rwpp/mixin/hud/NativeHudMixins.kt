/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import android.graphics.Paint
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.actions.PingMapAction
import com.corrodinggames.rts.game.units.custom.resources.CustomResource
import com.corrodinggames.rts.game.units.custom.resources.StoredResources
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import com.corrodinggames.rts.gameFramework.effects.EffectObject
import com.corrodinggames.rts.gameFramework.effects.EffectType
import com.corrodinggames.rts.gameFramework.effects.Priority
import com.corrodinggames.rts.gameFramework.gui.PromptResult
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.game.hud.AdvancedRally
import io.github.rwpp.game.minimap.AeroMinimapSignals
import io.github.rwpp.game.minimap.mapPingCaptureAllowed
import io.github.rwpp.graphics.AERO_DRAG_SELECTION_STROKE_WIDTH
import io.github.rwpp.graphics.AeroPlacementPromptPainter
import io.github.rwpp.graphics.aeroPlacementPromptIcon
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.logic.hud.NativeHudVisibility
import io.github.rwpp.mixin.sandbox.SandboxModReloadMixin
import io.github.rwpp.ui.UI
import io.github.rwpp.ui.isSendingTeamChat
import io.github.rwpp.api.ui.hud.requestTouchPauseMenu
import io.github.rwpp.ui.showSendMessageDialog
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/corrodinggames/rts/game/units/buildings/Factory")
object AeroFactoryRallyMixin {
    @AsmInject(method = "drawRallyPointLine()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun rally(callback: CallbackInfo, target: Any) {
        if (NativeHudVisibility.aeroRallyPoints || AdvancedRally.displayedRoute(target as OrderableUnit) != null) callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/custom/CustomUnit")
object AeroCustomRallyMixin {
    @AsmInject(method = "drawRallyPointLine()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun rally(callback: CallbackInfo, target: Any) {
        if (NativeHudVisibility.aeroRallyPoints || AdvancedRally.displayedRoute(target as OrderableUnit) != null) callback.cancel()
    }
}

/** Cancel only HUD panels. Pointer handling, placement previews and native commands still run. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object NativeBattleHudMixin {
    @ModifyConstant(method = "handleDragSelection(F)V", constant = "1.0", require = 1)
    fun dragSelectionStrokeWidth(@Suppress("UNUSED_PARAMETER") nativeWidth: Float): Float =
        AERO_DRAG_SELECTION_STROKE_WIDTH

    @AsmInject(method = "selectMenuOption(I)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun chat(callback: CallbackInfo, self: Any, option: Int) {
        if (option == 21) {
            // The API's RoomReturnedEvent keeps the connection and restores the RWPP lobby.
            // Do not additionally launch a native battleroom Activity over the UI extension.
            callback.cancel()
        } else if (option == 13 || option == 16) {
            isSendingTeamChat = option == 16
            showSendMessageDialog()
            callback.cancel()
        }
    }

    @AsmInject(method = "renderActionBar(F)I", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun actionBar(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.setReturnValue(0)
    }

    @AsmInject(method = "drawSelectionInfoBar(FI)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun selection(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.cancel()
    }

    @AsmInject(method = "handleTopButtons(FZ)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun buttons(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.cancel()
    }

    @AsmInject(
        method = "handleTopButtons(FZ)V", target = InjectionPoint.INVOKE,
        at = At(InjectionPoint.INVOKE, target = "com/corrodinggames/rts/gameFramework/gui/BattleInterface.getInGameMenu()Landroid/view/Menu;"),
        cancellable = true, require = 1,
    )
    fun redirectAndroidPauseMenu(callback: CallbackInfo) {
        if (GameEngine.isDesktopPlatform || GameEngine.isIOSPlatform) return
        // The native control has already handled the tap and finished drawing its icon.
        val ui = GameEngine.getInstance()?.interfaceEngine ?: return
        ui.pauseMenuOpen = false
        requestTouchPauseMenu()
        callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object NativeResourceHudMixin {
    @AsmInject(
        method = "drawSpecialActionTooltip(Lcom/corrodinggames/rts/game/units/actions/SpecialAction;ZLcom/corrodinggames/rts/game/units/Unit;ZZFZ)Z",
        target = InjectionPoint.HEAD, cancellable = true, require = 1
    )
    fun tooltip(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.setReturnValue(false)
    }

    @AsmInject(method = "drawResourceSidebar(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun resources(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.cancel()
    }

    @AsmInject(
        method = "drawResourceEntry(Lcom/corrodinggames/rts/gameFramework/GameEngine;Lcom/corrodinggames/rts/game/Team;ZLcom/corrodinggames/rts/game/units/custom/resources/CustomResource;DLcom/corrodinggames/rts/game/units/custom/resources/StoredResources;ILcom/corrodinggames/rts/game/units/custom/resources/CustomResource;)Z",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun credits(
        callback: CallbackInfo, self: Any, engine: GameEngine, team: Team, secondary: Boolean,
        resource: CustomResource, amount: Double, stored: StoredResources?, depth: Int, parent: CustomResource?,
    ) {
        if (resource === CustomResource.CREDITS && GameVisualSettings.get()?.hideOriginalCredits == true) {
            callback.setReturnValue(false)
        }
    }
}

/** Replaces prompt button artwork and honors custom HUD editor bounds while keeping native hit testing. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object AeroPlacementPromptMixin {
    @WrapOperation(
        method = "handlePromptButton(Lcom/corrodinggames/rts/gameFramework/gui/PromptResult;Z)Z",
        at = At(
            InjectionPoint.INVOKE,
            target = "android/graphics/Rect.set(IIII)V",
        ),
        require = 3,
    )
    fun applyCustomPromptRect(
        rect: android.graphics.Rect,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        original: Operation<Unit>,
        result: PromptResult,
        skipDesktopCheck: Boolean,
    ) {
        val custom = io.github.rwpp.game.hud.NativeTouchHudLayout.promptButtonRect(result, GameEngine.getInstance())
        if (custom != null) {
            original.call(rect, custom.left, custom.top, custom.right, custom.bottom)
        } else {
            original.call(rect, left, top, right, bottom)
        }
    }

    @ModifyReturnValue(
        method = "handlePromptButton(Lcom/corrodinggames/rts/gameFramework/gui/PromptResult;Z)Z",
        require = 1
    )
    fun promptSound(handled: Boolean, result: PromptResult, skipDesktopCheck: Boolean): Boolean {
        if (handled && NativeHudVisibility.hidden) io.github.rwpp.sound.Sounds.playSound(
            when (result) {
                PromptResult.no -> io.github.rwpp.sound.Sounds.cancel
                PromptResult.more -> io.github.rwpp.sound.Sounds.select2
                else -> io.github.rwpp.sound.Sounds.select
            }
        )
        return handled
    }

    @WrapOperation(
        method = "handlePromptButton(Lcom/corrodinggames/rts/gameFramework/gui/PromptResult;Z)Z",
        at = At(
            InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/render/GraphicsEngine.PENDING_drawImageRotatedClipped(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;FF)V"
        ),
        require = 3,
    )
    fun renderAeroPromptButton(
        graphics: GraphicsEngine,
        image: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint,
        rotation: Float,
        scale: Float,
        original: Operation<Unit>,
        result: PromptResult,
        skipDesktopCheck: Boolean,
    ) {
        val drawScale = io.github.rwpp.game.hud.NativeTouchHudLayout.promptDrawScale(result, GameEngine.getInstance()) ?: scale
        if (NativeHudVisibility.hidden) {
            AeroPlacementPromptPainter.draw(graphics, aeroPlacementPromptIcon(result), x, y, drawScale)
        } else {
            original.call(graphics, image, x, y, paint, rotation, drawScale)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/WarLogInterface")
object NativeEventHudMixin {
    @AsmInject(method = "paint(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun events(callback: CallbackInfo, self: Any) {
        if (NativeHudVisibility.hidden) {
            (self as com.corrodinggames.rts.gameFramework.gui.WarLogInterface).pruneOldItems()
            callback.cancel()
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/MessageInterface")
object NativeChatHudMixin {
    @AsmInject(method = "paint(FI)I", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun chat(callback: CallbackInfo, self: Any, delta: Float, y: Int) {
        if (NativeHudVisibility.hidden) callback.setReturnValue(y)
    }
}

/**
 * The native transient message paints across the middle of the play field. The Aero HUD owns that
 * spot, so the countdown is advanced here and the AeroScreenMessage overlay presents the text. If
 * the accessor is missing the native body runs unchanged, so the message is never lost.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object NativeScreenMessageHudMixin {
    @Volatile
    private var warnedMissingAccessor = false

    @AsmInject(method = "drawScreenMessage(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun message(callback: CallbackInfo, self: Any, delta: Float) {
        if (!NativeHudVisibility.hidden) return
        val state = self as? io.github.rwpp.game.nativeaccess.NativeScreenMessageAccess
        if (state == null) {
            if (!warnedMissingAccessor) {
                warnedMissingAccessor = true
                io.github.rwpp.api.logging.logger().warn(
                    "Screen message accessor missing; native draw left enabled"
                )
            }
            return
        }
        // The native body owns this countdown; keep it running while the draw is suppressed.
        state.rwppScreenMessageTimer(
            com.corrodinggames.rts.gameFramework.CommonUtils.applyDeadzone(state.rwppScreenMessageTimer(), delta)
        )
        callback.cancel()
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/MinimapHandler")
object NativeMinimapHudMixin {
    @AsmInject(method = "render(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun drawing(callback: CallbackInfo, self: Any, delta: Float) {
        if (NativeHudVisibility.hidden) {
            AeroMinimapSignals.capture(self as com.corrodinggames.rts.gameFramework.gui.MinimapHandler, delta)
            callback.cancel()
        } else {
            // The original renderer owns these animations again; discard stale Aero snapshots.
            AeroMinimapSignals.clear()
        }
    }

    @AsmInject(
        method = "minimapToWorld(FF)Landroid/graphics/Point;",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1
    )
    fun input(callback: CallbackInfo) {
        if (NativeHudVisibility.hidden) callback.setReturnValue(null)
    }

    @AsmInject(
        method = "resetForMap(Lcom/corrodinggames/rts/game/map/Map;Z)V",
        target = InjectionPoint.HEAD,
        require = 1
    )
    fun onResetForMap(self: Any) {
        // The same MinimapHandler instance is reused across maps, so the owner-claim in the signals
        // never fires; without this, pings bound to the old world keep drawing on the new map.
        AeroMinimapSignals.clear()
    }
}

/**
 * Keeps map pings on the Aero minimap. The native layer-4 ping sprites are bound to the hidden
 * MinimapHandler's pixel grid, so their world coordinates are captured for the Aero snapshot and
 * the two MinimapHandler-space spawn calls are dropped. Battlefield pings keep spawning natively.
 * Ping life advances on the game update path (see [AeroMinimapPingLifecycleMixin]) and switching
 * the native HUD back on clears stale native pings via NativeHudVisibility.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object AeroMinimapPingMixin {
    private const val EXECUTE_MAP_PING =
        "executeMapPing(FFLcom/corrodinggames/rts/game/Team;" +
                "Lcom/corrodinggames/rts/game/units/actions/PingMapAction;)V"
    private const val SPAWN_EFFECT =
        "com/corrodinggames/rts/gameFramework/effects/EffectEngine.spawnEffectMarked(" +
                "FFFLcom/corrodinggames/rts/gameFramework/effects/EffectType;Z" +
                "Lcom/corrodinggames/rts/gameFramework/effects/Priority;)" +
                "Lcom/corrodinggames/rts/gameFramework/effects/EffectObject;"

    @AsmInject(method = EXECUTE_MAP_PING, target = InjectionPoint.HEAD, require = 1)
    fun capture(self: Any, x: Float, y: Float, team: Team?, ping: PingMapAction) {
        val engine = GameEngine.getInstance()
        if (!mapPingCaptureAllowed(
                hidden = NativeHudVisibility.hidden,
                showMapPingsOnMinimap = engine.settings.showMapPingsOnMinimap,
            )
        ) {
            return
        }
        AeroMinimapSignals.capturePing(x, y, team?.color ?: -1, ping.pingType, engine.minimap)
    }

    @WrapOperation(
        method = EXECUTE_MAP_PING, ordinal = 2,
        at = At(InjectionPoint.INVOKE, target = SPAWN_EFFECT), require = 1,
    )
    fun skipMinimapIcon(
        effects: EffectEngine, x: Float, y: Float, height: Float, type: EffectType, forced: Boolean,
        priority: Priority, original: Operation<EffectObject?>,
    ): EffectObject? =
        if (NativeHudVisibility.hidden) null else original.call(effects, x, y, height, type, forced, priority)

    @WrapOperation(
        method = EXECUTE_MAP_PING, ordinal = 3,
        at = At(InjectionPoint.INVOKE, target = SPAWN_EFFECT), require = 1,
    )
    fun skipMinimapMarker(
        effects: EffectEngine, x: Float, y: Float, height: Float, type: EffectType, forced: Boolean,
        priority: Priority, original: Operation<EffectObject?>,
    ): EffectObject? =
        if (NativeHudVisibility.hidden) null else original.call(effects, x, y, height, type, forced, priority)
}

/**
 * Advances Aero map ping life on the game update path instead of the render path. The native
 * EffectObject.update runs inside EffectEngine.updateEffects(F), so hooks there reproduce the
 * native cadence for pause, replay speeds and camera pans (RWGameEngine.drawAll skips drawGui
 * while the camera moves, which previously froze the Aero fade-out).
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/effects/EffectEngine")
object AeroMinimapPingLifecycleMixin {
    @AsmInject(method = "updateEffects(F)V", target = InjectionPoint.HEAD, require = 1)
    fun advancePings(self: Any, delta: Float) {
        AeroMinimapSignals.advancePings(delta)
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object AeroNativeSelectionMixin {
    @AsmInject(method = "drawSelection(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun selection(callback: CallbackInfo, self: Any) {
        if (!NativeHudVisibility.aeroSelection) return
        // Preserve native selectionFlashTimer countdown and flashing capture ring/crosshair
        // (e.g. TriggerEngine.captureNeutralUnit sets selectionFlashTimer = 60f).
        val unit = self as com.corrodinggames.rts.game.units.Unit
        if (unit.selectionFlashTimer <= 0f) callback.cancel()
    }

    @AsmInject(method = "drawWaypointLines()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun waypoints(callback: CallbackInfo, self: Any) {
        if (NativeHudVisibility.aeroOrders) callback.cancel()
    }

    @AsmInject(method = "drawOverlay(FZ)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun bars(callback: CallbackInfo, self: Any) {
        if (NativeHudVisibility.aeroBars) callback.cancel()
    }
}

/** Native server results and menu messages survive navigation on both platforms. */
@AsmMixin("com/corrodinggames/rts/gameFramework/GameEngine")
object NativeCommandMessageBoxMixin {
    @AsmInject(
        method = "showMessageBox(Ljava/lang/String;Ljava/lang/String;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1
    )
    fun message(callback: CallbackInfo, self: Any, title: String?, message: String?) {
        // loadCallback is the native dialog presenter too; Aero owns presentation from here.
        val network = (self as GameEngine).networkEngine
        val multiplayer = network != null && network.networked && !network.singlePlayerServer
        if (title == "Briefing" && message != null && !multiplayer) {
            UI.showBriefing(message)
        } else {
            UI.showNativeMessage(title, message)
        }
        callback.cancel()
    }

    @AsmInject(
        method = "showAlert(Ljava/lang/String;I)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1
    )
    fun duplicateAlert(callback: CallbackInfo, self: Any, message: String?, duration: Int) {
        if (message != null && SandboxModReloadMixin.captureAlert(message)) {
            callback.cancel()
            return
        }
        // Native kick handling emits both a message box and an alert for the identical result.
        if (message != null && (UI.warning?.nativeMessage == message || UI.briefing?.nativeMessage == message)) {
            callback.cancel()
        }
    }
}

/**
 * Suppresses the legacy vanilla EndGamePopup & PostBattleStatsInterface overlay.
 * InterfaceEngine.showVictoryScreen / showDefeatScreen still record statsHandler.onGameEnded()
 * and set GameEngine.victoryScreenShown / defeatScreenShown, which drive AeroEndGameSummary.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/EndGamePopup")
object NativeEndGamePopupMixin {
    @AsmInject(method = "update(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun suppressUpdate(callback: CallbackInfo) {
        callback.cancel()
    }

    @AsmInject(method = "paint(F)V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun suppressPaint(callback: CallbackInfo) {
        callback.cancel()
    }

    @AsmInject(method = "createStatsInterface()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun suppressLegacyStatsInterface(callback: CallbackInfo) {
        callback.cancel()
    }
}
