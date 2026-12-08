package io.github.rwpp

import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwpp.api.ApiRuntime
import io.github.rwpp.api.aoi.client.rwml.AoiProtectedSessionBridge
import io.github.rwpp.api.command.CommandText
import io.github.rwpp.api.command.GameCommandRuntime
import io.github.rwpp.api.commands

/** Unified RWML extension entry point declaring ApiRuntime, AOI, transport, and client runtime initialization. */
class RwppExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        AoiProtectedSessionBridge.register()
        ApiRuntime.initialize(context)
        runCatching { Rwml.get()?.ui()?.messages() }.getOrNull()?.let(CommandText::attach)
        commands.registerHelpCommand()
        GameCommandRuntime.install(context)
        io.github.rwpp.api.net.transport.TransportRuntime.installIfAbsent {
            io.github.rwpp.client.net.JdkTransportBackend()
        }
        RwppExtensionRuntime.initialize(context)
        context.log("RWPP extension services initialized")
    }
}
