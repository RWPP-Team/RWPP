/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("unused")

package io.github.rwpp.api

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet as NativePacket
import com.corrodinggames.rts.gameFramework.network.PasswordPrompt
import io.github.rwml.api.ExtensionContext
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.command.GameCommandRuntime
import io.github.rwpp.api.coroutines.GameDispatcherHooks
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GameEventPublisher
import io.github.rwpp.api.event.broadcastNativeEvent
import io.github.rwpp.api.event.events.FrameBeginEvent
import io.github.rwpp.api.event.events.FrameBeginEventPool
import io.github.rwpp.api.event.events.FrameEndEvent
import io.github.rwpp.api.event.events.FrameEndEventPool
import io.github.rwpp.api.event.hasNativeEventListeners
import io.github.rwpp.api.game.NativeJoinPromptHandler
import io.github.rwpp.api.game.NativeJoinPrompts
import io.github.rwpp.api.game.RoomCommandHooks
import io.github.rwpp.api.game.impl.ExtensionDataProtocol
import io.github.rwpp.api.game.impl.GamePlatform
import io.github.rwpp.api.game.impl.NativeGameFaults
import io.github.rwpp.api.game.impl.NativeGameLifecycle
import io.github.rwpp.api.game.impl.RwppRoomProtocol
import io.github.rwpp.api.game.impl.nativeGameFailure
import io.github.rwpp.api.game.impl.openGamePath
import io.github.rwpp.api.game.impl.openGamePathWithModTag
import io.github.rwpp.api.game.map.MapResourceAccess
import io.github.rwpp.api.game.mode.RoomFeatureProtocol
import io.github.rwpp.api.net.CommandCarrierBridge
import io.github.rwpp.api.net.CommandCarrierCodec
import io.github.rwpp.api.net.impl.NativeCommandPayload
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.plugin.module.dsl.modules

/** Runtime owned by the core RWPP extension and shared with host-side extension modules. */
object ApiRuntime {
    private val lock = Any()
    private var application: KoinApplication? = null
    private var context: ExtensionContext? = null
    private val components = InitializationRegistry()
    private var gameLoaded = false

    val extensionContext: ExtensionContext
        get() = checkNotNull(context) {
            "The RWML API extension has not been loaded"
        }

    /** Wires decoupled SPI bridges between pure API modules and native runtime implementations. */
    fun installRuntimeBridges() {
        GameDispatcherHooks.onFrameBegin = { target, deltaTime, deltaMillis ->
            if (hasNativeEventListeners(FrameBeginEvent::class)) {
                val event = FrameBeginEventPool.acquire(target as RWGameEngine, deltaTime, deltaMillis)
                try {
                    broadcastNativeEvent(event)
                } finally {
                    FrameBeginEventPool.release(event)
                }
            }
        }
        GameDispatcherHooks.onFrameEnd = { target, deltaTime, deltaMillis ->
            if (hasNativeEventListeners(FrameEndEvent::class)) {
                val event = FrameEndEventPool.acquire(target as RWGameEngine, deltaTime, deltaMillis)
                try {
                    broadcastNativeEvent(event)
                } finally {
                    FrameEndEventPool.release(event)
                }
            }
        }
        GameDispatcherHooks.onGameTaskFailure = { engine, failure ->
            val gameEngine = engine as? GameEngine
            if (gameEngine != null) NativeGameFaults.report(gameEngine, failure, "game task")
            else {
                val error = nativeGameFailure(failure)
                io.github.rwpp.api.logging.logger().warn("Game task failed before engine initialization", error)
            }
        }
        CommandCarrierBridge.codec = object : CommandCarrierCodec {
            override fun isCarrier(packet: NativePacket, fromServer: Boolean): Boolean =
                NativeCommandPayload.isCarrier(packet, fromServer)

            override fun pack(network: NetworkEngine, type: Int, payload: ByteArray): NativePacket =
                NativeCommandPayload.pack(network, type, payload)

            override fun guestPacket(team: Team, type: Int, payload: ByteArray): NativePacket =
                NativeCommandPayload.guestPacket(team, type, payload)

            override fun unpack(packet: NativePacket, fromServer: Boolean): NativePacket? =
                NativeCommandPayload.unpack(packet, fromServer)
        }
        NativeJoinPrompts.handler = object : NativeJoinPromptHandler {
            override fun onOpened(prompt: PasswordPrompt) = NativeGameLifecycle.onJoinPromptOpened(prompt)
            override fun onCancelJoinServer() = GamePlatform.cancelJoinServer()
            override fun onClosed(prompt: PasswordPrompt) = NativeGameLifecycle.onJoinPromptClosed(prompt)
        }
        RoomCommandHooks.executeLocalInput = { room, message, title ->
            GameCommandRuntime.executeLocalInput(room, message, title)
        }
        MapResourceAccess.openGamePath = { path -> openGamePath(path) }
        MapResourceAccess.openGamePathWithModTag = { path -> openGamePathWithModTag(path) }
    }

    /** Starts the one Koin container used by the API and the application extension. */
    fun initialize(extensionContext: ExtensionContext) {
        synchronized(lock) {
            check(context == null) { "The RWML API extension was loaded more than once" }
            context = extensionContext
            installRuntimeBridges()
            extensionContext.own(io.github.rwpp.api.net.transport.TransportRuntime)
            val started = startKoin {
                modules(RwmlApiModule::class)
            }
            application = started
            bindApiCoreRuntime(started.koin, extensionContext)
            bindGameScope(GameScope)
            GameMainDispatcher.startPump()
        }
    }

    /** Adds the platform and application modules to the same container the API already created. */
    fun configureKoin(configuration: KoinApplication.() -> Unit) {
        synchronized(lock) {
            val started = checkNotNull(application) {
                "The RWML API extension must load before application Koin modules are installed"
            }
            configuration(started)
        }
    }

    /** Custom headless loops call this once per frame, including while waiting in a lobby. */
    fun pumpHeadlessFrame() {
        checkNotNull(application) { "The RWPP API extension must load before the server loop starts" }
        GameMainDispatcher.drainNativeFrame()
    }

    /** Wait for a custom server loop while keeping suspended game-thread work on its owner. */
    fun <T> runHeadlessLoop(block: suspend () -> T): T =
        GameMainDispatcher.runBlockingWithGameDispatcher(block)

    /** Runs all API and application initialization hooks once the Koin modules are ready. */
    fun initializeComponents() {
        synchronized(lock) {
            val koin = checkNotNull(application) {
                "The RWML API extension must load before components are initialized"
            }.koin
            components.initialize(koin.getAll<Initialization>(), gameLoaded)
        }
    }

    /** Client calls this after loading its configuration and declaring its UI services. */
    fun initializeLateComponents() {
        synchronized(lock) { if (gameLoaded) initializeComponents() }
    }

    /** Finishes the shared game-loaded lifecycle, then publishes the API event. */
    fun onGameLoaded() {
        GameMainDispatcher.noteEngineInitialized()
        initializeComponents()
        val publish = synchronized(lock) {
            if (gameLoaded) return
            val koin = checkNotNull(application) {
                "The RWML API extension must load before the game is loaded"
            }.koin
            val roomOwner = EventOwner(extensionContext)
            RwppRoomProtocol.install(roomOwner)
            RoomFeatureProtocol.isPeerAdmitted = { peer -> RwppRoomProtocol.isAdmitted(peer) }
            RoomFeatureProtocol.install(roomOwner)
            ExtensionDataProtocol.install(roomOwner)
            ProtectedSessionBridge.current.install(extensionContext, roomOwner)
            components.initialize(koin.getAll<Initialization>(), engineReady = true)
            gameLoaded = true
            true
        }
        if (publish) {
            GameEventPublisher.gameLoaded()
        }
    }
}
