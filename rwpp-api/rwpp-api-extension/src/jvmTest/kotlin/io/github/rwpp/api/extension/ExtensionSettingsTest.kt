package io.github.rwpp.api.extension

import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.MixinBridge
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ExtensionSettingsTest {
    @Test
    fun legacySettingsAreEditableByDefault() {
        var name = ""
        val text = ExtensionSetting.Text("Name", { name }) { name = it }
        val toggle = ExtensionSetting.Toggle("Enabled", { true }) {}
        val choice = ExtensionSetting.Choice("Mode", listOf("A"), { 0 }) {}
        for (setting in listOf(text, toggle, choice)) {
            assertTrue(setting.enabledState?.value ?: setting.isEnabled())
        }
        text.write("中文")
        assertEquals("中文", text.read())
    }

    @Test
    fun textSettingCanExposeLiveValueAndEnabledState() {
        val value = MutableStateFlow("initial")
        val enabled = MutableStateFlow(false)
        val setting = ExtensionSetting.Text(
            "Path",
            read = { value.value },
            write = { value.value = it },
            state = value.asStateFlow(),
            enabledState = enabled.asStateFlow(),
        )
        assertEquals("initial", setting.state?.value)
        assertEquals(false, setting.enabledState?.value)
        setting.write("updated")
        assertEquals("updated", setting.state?.value)
        enabled.value = true
        assertEquals(true, setting.enabledState?.value)
    }

    @Test
    fun closingAnOwnerRemovesItsPanelAndStaleHandlesCannotRemoveAReplacement() {
        val owner = Owner("test.settings")
        val setting = ExtensionSetting.Toggle("Enabled", { true }, {})
        val handle = ExtensionSettings.register(owner, listOf(setting))
        try {
            assertEquals(listOf(setting), ExtensionSettings.panels.value[owner.extensionId()])
            assertFailsWith<IllegalStateException> { ExtensionSettings.register(owner, listOf(setting)) }
        } finally {
            owner.close()
        }
        assertFalse(owner.extensionId() in ExtensionSettings.panels.value)

        val replacement = Owner(owner.extensionId())
        ExtensionSettings.register(replacement, listOf(setting)).use {
            handle.close()
            assertEquals(listOf(setting), ExtensionSettings.panels.value[owner.extensionId()])
        }
    }

    @Test
    fun ownershipFailureDoesNotLeaveAVisiblePanel() {
        val owner = Owner("test.failing")
        owner.close()
        assertFailsWith<IllegalStateException> {
            ExtensionSettings.register(owner, listOf(ExtensionSetting.Text("Name", { "initial" }, {})))
        }
        assertFalse(owner.extensionId() in ExtensionSettings.panels.value)
    }

    private class Owner(private val id: String) : ExtensionContext {
        private var closed = false
        private val registrations = ArrayList<AutoCloseable>()
        override fun extensionId(): String = id
        override fun dataDirectory(): Path = error("Unused")
        override fun classLoader(): ClassLoader = javaClass.classLoader
        override fun mixin(): MixinBridge = error("Unused")
        override fun log(message: String) = Unit
        override fun log(message: String, error: Throwable) = Unit

        override fun <T : AutoCloseable> own(resource: T): T {
            check(!closed)
            registrations.add(resource)
            return resource
        }

        fun close() {
            closed = true
            registrations.asReversed().forEach(AutoCloseable::close)
            registrations.clear()
        }
    }
}
