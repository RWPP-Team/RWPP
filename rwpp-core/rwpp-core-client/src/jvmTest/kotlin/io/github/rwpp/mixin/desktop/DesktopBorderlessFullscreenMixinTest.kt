package io.github.rwpp.mixin.desktop

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertTrue

class DesktopBorderlessFullscreenMixinTest {
    @Test
    fun `restore window geometry before the launcher creates the display`() {
        val className = "com/corrodinggames/rts/java/MainLauncher"
        val classLoader = javaClass.classLoader
        val original = requireNotNull(classLoader.getResourceAsStream("$className.class")).use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(DesktopFullscreenLaunchMixin::class.java)
            val node = ClassNode()
            ClassReader(AsmProcessor().transform(className, original, classLoader)).accept(node, 0)
            val method = node.methods.single { it.name == "parseArguments" && it.desc == "([Ljava/lang/String;)V" }
            val calls = method.instructions.toArray().filterIsInstance<MethodInsnNode>()
            val restoreSize = calls.indexOfFirst { it.name == "restoreWindowSize" }
            val configureDisplay = calls.indexOfFirst { it.name == "configureStartupDisplay" }
            val createContainer = calls.indexOfFirst {
                it.owner == "com/corrodinggames/rts/java/SlickGameContainer" && it.name == "<init>"
            }
            val displaySetup = calls.indexOfFirst { it.owner == "org/lwjgl/opengl/Display" && it.name == "setResizable" }
            assertTrue(restoreSize in 0 until configureDisplay)
            assertTrue(configureDisplay in 0 until createContainer)
            assertTrue(createContainer in 0 until displaySetup)
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun `applyResolution is forced onto the borderless fullscreen branch`() {
        val className = "com/corrodinggames/rts/java/SlickMainGame"
        val classLoader = javaClass.classLoader
        val original = requireNotNull(classLoader.getResourceAsStream("$className.class")) {
            "named game-lib target $className is missing from the JVM test classpath"
        }.use { it.readBytes() }
        AsmRegistry.clear()
        try {
            AsmRegistry.register(DesktopBorderlessFullscreenMixin::class.java)
            val transformed = AsmProcessor().transform(className, original, classLoader)
            assertTrue(!original.contentEquals(transformed), "applyResolution must be transformed")
            val node = ClassNode()
            ClassReader(transformed).accept(node, 0)
            val init = node.methods.single {
                it.name == "init" && it.desc == "(Lorg/newdawn/slick/GameContainer;)V"
            }
            val firstInitCall = init.instructions.toArray().filterIsInstance<MethodInsnNode>().first()
            assertTrue(
                firstInitCall.owner == "io/github/rwpp/mixin/desktop/DesktopBorderlessFullscreenMixin" &&
                        firstInitCall.name == "restoreStartupWindow",
                "Window restoration must run during Slick initialization before the loading screen",
            )
            assertTrue(init.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                it.name == "initializeCursor"
            })
            val method = node.methods.single { it.name == "applyResolution" && it.desc == "()V" }
            assertTrue(
                method.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                    it.owner == "io/github/rwpp/mixin/desktop/DesktopBorderlessFullscreenMixin" &&
                            it.name == "useBorderlessFullscreen"
                },
                "the borderless override must run before the native display-mode choice",
            )
            assertTrue(method.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                it.name == "updateFullscreenCursor"
            })
            val calls = method.instructions.toArray().filterIsInstance<MethodInsnNode>()
            val screenHeight = calls.indexOfFirst { it.name == "getScreenHeight" }
            assertTrue(screenHeight >= 0 && calls[screenHeight + 1].name == "keepFullscreenWindowComposited")
        } finally {
            AsmRegistry.clear()
        }
    }
}
