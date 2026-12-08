/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.core.HudOpacity
import io.github.rwpp.api.ui.hud.IUserInterface

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.corrodinggames.rts.game.Team
import io.github.rwpp.api.Initialization
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.chat.ChatTranscriptGeneration
import io.github.rwpp.game.configuredPlayerNameColor
import io.github.rwpp.api.ui.navigation.ScreenNavigator
import io.github.rwpp.api.ui.color.playerNameColor

object UI : Initialization, IUserInterface {
    /** Live HUD panel opacity; the settings slider writes here so panels restyle immediately. */
    internal var backgroundTransparency: Float
        get() = HudOpacity.value
        set(value) {
            HudOpacity.value = value
        }
    internal var selectedColorSchemeName by mutableStateOf(appKoin.get<Settings>().selectedTheme ?: "RWPP")

    /**
     * Published when the app composition is applied. The window layer reads this as Compose
     * state, so a GameScreen entering the back stack hides the wallpaper in the same frame.
     */
    internal var liveNavigator by mutableStateOf<ScreenNavigator?>(null)
        private set

    internal var nativeWorldOwnsSurface by mutableStateOf(false)

    /** Null clears the published navigator when its composition is disposed. */
    internal fun publishNavigator(navigator: ScreenNavigator?) {
        liveNavigator = navigator
    }

    var question by mutableStateOf<Question?>(null)
        internal set
    var warning by mutableStateOf<Warning?>(null)
        internal set
    internal var briefing by mutableStateOf<Warning?>(null)
        private set
    var dialogContent by mutableStateOf<(@Composable (dismiss: () -> Unit) -> Unit)?>(null)
        internal set
    var chatMessages by mutableStateOf(AnnotatedString(""))
        internal set
    var inspectingMap: GameMap? by mutableStateOf(null)
    var showMapPlayerPositions by mutableStateOf(true)
    var showPlayerList by mutableStateOf(false)

    var backgroundImagePath by mutableStateOf(appKoin.get<Settings>().backgroundImagePath ?: "")

    /** Generation captured before dispatching a chat line so queued messages cannot cross a clear. */
    private val chatTranscriptGeneration = ChatTranscriptGeneration()

    internal val currentChatTranscriptGeneration: Long
        get() = synchronized(UI) { chatTranscriptGeneration.snapshot() }

    internal fun clearChatMessages() {
        synchronized(UI) {
            chatTranscriptGeneration.clear()
            chatMessages = AnnotatedString("")
        }
    }

    override fun showWarning(reason: String, isKicked: Boolean) {
        synchronized(UI) {
            warning = Warning(reason, isKicked)
        }
    }

    internal fun showNativeMessage(title: String?, message: String?) {
        val text = listOfNotNull(title, message).filter(String::isNotBlank).joinToString("\n")
        if (text.isBlank()) return
        synchronized(UI) {
            warning = Warning(text, title == "Kicked", nativeMessage = message)
        }
    }

    internal fun showBriefing(message: String) {
        if (message.isNotBlank()) synchronized(UI) {
            briefing = Warning(message, nativeMessage = message)
        }
    }

    internal fun dismissWarning(closing: Warning) {
        synchronized(UI) {
            if (briefing === closing) briefing = null
            if (warning === closing) warning = null
        }
    }

    override fun showQuestion(title: String, message: String, callback: (String?) -> Unit) {
        synchronized(UI) {
            question = Question(title, message, callback)
        }
    }

    override fun showDialog(content: (@Composable (dismiss: () -> Unit) -> Unit)?) {
        synchronized(UI) {
            dialogContent = content
        }
    }

    fun showQuestion(title: String, message: String, allowEmptyReply: Boolean, callback: (String?) -> Unit) {
        synchronized(UI) { question = Question(title, message, callback, allowEmptyReply) }
    }

    /** Dismissing a prompt owns only that prompt, never the screen beneath it. */
    fun dismissQuestion(closing: Question?) {
        synchronized(UI) { if (question === closing) question = null }
        closing?.replyOnce(null)
    }

    private val relayRegex = Regex("""R\d+""")

    fun onReceiveChatMessage(
        sender: String,
        message: String,
        color: Int,
        expectedGeneration: Long = currentChatTranscriptGeneration,
    ): Boolean {
        synchronized(UI) {
            if (!chatTranscriptGeneration.accepts(expectedGeneration)) return false
            val configIO = appKoin.get<ConfigIO>()
            chatMessages =
                buildAnnotatedString {
                    if (sender == "RELAY_CN-ADMIN") {
                        val result = relayRegex.find(message)?.value

                        if (!result.isNullOrBlank()) {
                            configIO.setGameConfig("lastNetworkIP", result)
                        }
                    }

                    if (sender.isNotBlank()) {
                        val player = if (color in 0 until Team.totalTeamSlots) Team.getTeam(color) else null
                        val nameColor = playerNameColor(player?.configuredPlayerNameColor, Color.Black, Color.White)
                        withStyle(
                            style = SpanStyle(
                                color = nameColor,
                                fontWeight = FontWeight.Bold
                            )
                        ) {
                            append("$sender: ")
                        }
                    }

                    withStyle(style = SpanStyle(color = Color.White)) {
                        append(message)
                    }

                    append("\n")
                } + chatMessages
        }
        return true
    }

    /**
     * @see [showQuestion]
     */
    class Question(
        val title: String, val message: String, val callback: (String?) -> Unit,
        val allowEmptyReply: Boolean = false
    ) {
        private val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        fun replyOnce(answer: String?): Boolean {
            if (!answered.compareAndSet(false, true)) return false
            callback(answer)
            return true
        }
    }

    /**
     * @see [showWarning]
     */
    class Warning(val reason: String, val isKicked: Boolean = false, val nativeMessage: String? = null)

    override fun init() {
    }
}
