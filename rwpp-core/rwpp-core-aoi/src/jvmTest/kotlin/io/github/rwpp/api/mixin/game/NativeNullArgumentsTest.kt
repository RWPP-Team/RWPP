package io.github.rwpp.api.mixin.game

import io.github.rwpp.api.aoi.client.rwml.GroupReplayEffectMixin
import io.github.rwpp.api.aoi.client.rwml.GroupReplaySoundMixin
import io.github.rwpp.api.mixin.network.NativeDecisionMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kotlin.test.*

class NativeNullArgumentsTest {
    @Test
    fun sourceLessSearchOrMissingRequestDoesNotInterceptNativeQueries() {
        val callback = CallbackInfo(null, true)
        // The receiver is deliberately never read on the native fallback path.
        ConnectedMapSearchMixin.search(callback, Any(), 10f, 20f, 30f, null, 1f, Any())
        ConnectedMapSearchMixin.search(callback, Any(), 10f, 20f, 30f, null, 1f, null)
        assertFalse(callback.isCancelled())
    }

    @Test
    fun optionalSoundAndEffectArgumentsAreAcceptedOutsideReplay() {
        val callback = CallbackInfo(null, true)
        GroupReplaySoundMixin.suppressGameSound(callback, Any(), null, 1f)
        GroupReplayEffectMixin.suppressEffect(callback, Any(), 0f, 0f, 0f, null, false, null)
        assertFalse(callback.isCancelled())
    }

    @Test
    fun emptyNativeChatIsHandledBeforePublishingAnEvent() {
        val local = CallbackInfo(null, true)
        NativeDecisionMixin.beforeLocalChat(local, Any(), null)
        assertTrue(local.isCancelled())
        val command = CallbackInfo(null, true)
        NativeDecisionMixin.beforeChatCommand(command, Any(), null, null, null, null)
        assertEquals(false, command.getReturnValue<Boolean>())
    }
}
