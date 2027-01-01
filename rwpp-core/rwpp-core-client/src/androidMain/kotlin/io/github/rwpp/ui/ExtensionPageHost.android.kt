/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.aero.AERO_UI_SCALE_RANGE
import io.github.rwpp.api.ui.aero.AeroAutoClearFocusHost
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroScaledContainer
import io.github.rwpp.api.ui.aero.AeroUiScalePreference
import io.github.rwpp.api.ui.aero.AnimatedAlertDialog
import io.github.rwpp.api.ui.aero.DIALOG_BUILD_TIME
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.core.autoClearFocus
import io.github.rwpp.api.ui.core.platformWindowManager
import io.github.rwpp.api.ui.host.AndroidExtensionResources
import io.github.rwpp.api.ui.navigation.ExtensionPage
import io.github.rwpp.api.ui.navigation.ExtensionPages
import io.github.rwpp.api.ui.theme.RWPPTheme
import io.github.rwpp.api.ui.theme.RWSelectionColors
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/**
 * Hosts full-screen [ExtensionPage]s (such as the TMX Map Editor) in a dedicated standard-mode
 * Android Activity declared in the RWML host APK. Keeping the extension page in its own Activity
 * avoids main-menu background surface interference and lets Android's native Activity stack pop
 * straight back from InGameActivity playtests to the live Map Editor without flashing the menu or
 * tearing down editor state.
 */
internal object AndroidExtensionPageHost {
    private const val HOST_ACTIVITY_CLASS = "io.github.rwml.android.builtin.CreditsActivity"
    private const val EXTRA_EXTENSION_PAGE_ID = "io.github.rwpp.extensionPageId"
    private const val SAVED_STATE_KEY = "rwpp.extensionPageHost"
    private const val BACKDROP_COLOR_INT = 0xFF0A0E14.toInt()
    private val BACKDROP_COLOR = Color(0xFF0A0E14)
    private const val LAUNCH_GUARD_MS = 800L

    private val lock = Any()
    private var launcherActivity: Activity? = null
    private var installedApplication: Application? = null
    private val hosts = IdentityHashMap<Activity, HostedActivity>()
    private val pendingSavedStates = IdentityHashMap<Activity, Bundle?>()
    private var pendingLaunchPageId: String? = null
    private var pendingLaunchAtMs: Long = 0L

    private class ExtensionActivityOwners(private val activity: Activity) :
        LifecycleOwner,
        SavedStateRegistryOwner,
        ViewModelStoreOwner,
        OnBackPressedDispatcherOwner {

        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()
        private var created = false

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store
        override val onBackPressedDispatcher = OnBackPressedDispatcher {
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.finish()
            }
        }

        fun create(savedState: Bundle?) {
            if (created) return
            created = true
            savedStateController.performAttach()
            savedStateController.performRestore(savedState)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun start() {
            if (!created) return
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED) &&
                !lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
        }

        fun resume() {
            if (!created) return
            start()
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                !lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun pause() {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
        }

        fun stop() {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }

        fun save(outState: Bundle) {
            if (created) savedStateController.performSave(outState)
        }

        fun destroy(changingConfigurations: Boolean) {
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
            if (!changingConfigurations) {
                store.clear()
            }
        }
    }

    private class HostedActivity(
        val pageId: String,
        val owners: ExtensionActivityOwners,
        val composeView: ComposeView,
        val cleanupBackHook: () -> Unit,
    )

    private fun attachIfNeeded(activity: Activity, savedInstanceState: Bundle?) {
        val pageId = activity.intent?.getStringExtra(EXTRA_EXTENSION_PAGE_ID)
            ?.takeIf(String::isNotBlank)
            ?: return
        val alreadyAttached = synchronized(lock) {
            if (pendingLaunchPageId == pageId) {
                pendingLaunchPageId = null
                pendingLaunchAtMs = 0L
            }
            hosts.containsKey(activity)
        }
        if (alreadyAttached) return
        val page = ExtensionPages.find(pageId)
        if (page == null) {
            activity.finish()
            return
        }
        try {
            attachPageToActivity(activity, page, savedInstanceState)
        } catch (failure: Throwable) {
            logger().error("Failed to attach extension page {} to dedicated Activity", pageId, failure)
            activity.finish()
        }
    }

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            // Note: onActivityCreated runs inside super.onCreate(), BEFORE the host Activity's
            // own onCreate() calls setContentView(R.layout.credits). Stash savedInstanceState here
            // and attach our ComposeView in onActivityPostCreated (API 29+) / onActivityStarted.
            val pageId = activity.intent?.getStringExtra(EXTRA_EXTENSION_PAGE_ID)
                ?.takeIf(String::isNotBlank)
                ?: return
            synchronized(lock) {
                if (pendingLaunchPageId == pageId) {
                    pendingLaunchPageId = null
                    pendingLaunchAtMs = 0L
                }
                pendingSavedStates[activity] = savedInstanceState
            }
        }

        override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
            val stashed = synchronized(lock) { pendingSavedStates.remove(activity) }
            attachIfNeeded(activity, savedInstanceState ?: stashed)
        }

        override fun onActivityStarted(activity: Activity) {
            val stashed = synchronized(lock) { pendingSavedStates.remove(activity) }
            attachIfNeeded(activity, stashed)
            synchronized(lock) { hosts[activity] }?.owners?.start()
        }

        override fun onActivityResumed(activity: Activity) {
            val host = synchronized(lock) { hosts[activity] } ?: return
            activity.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            host.owners.resume()
        }

        override fun onActivityPaused(activity: Activity) {
            synchronized(lock) { hosts[activity] }?.owners?.pause()
        }

        override fun onActivityStopped(activity: Activity) {
            synchronized(lock) { hosts[activity] }?.owners?.stop()
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
            val host = synchronized(lock) { hosts[activity] } ?: return
            val bundle = Bundle()
            host.owners.save(bundle)
            outState.putBundle(SAVED_STATE_KEY, bundle)
        }

        override fun onActivityDestroyed(activity: Activity) {
            val host = synchronized(lock) {
                pendingSavedStates.remove(activity)
                hosts.remove(activity)
            } ?: return
            runCatching { host.cleanupBackHook() }
            runCatching { host.composeView.disposeComposition() }
            runCatching { host.owners.destroy(activity.isChangingConfigurations) }
        }
    }

    fun install(activity: Activity) {
        val app = activity.application ?: return
        synchronized(lock) {
            if (installedApplication === app && launcherActivity === activity) return
            installedApplication?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
            installedApplication = app
            launcherActivity = activity
            app.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        }
    }

    fun uninstall(activity: Activity) {
        val toFinish: List<Activity>
        synchronized(lock) {
            if (launcherActivity !== activity) return
            installedApplication?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
            installedApplication = null
            launcherActivity = null
            pendingLaunchPageId = null
            pendingLaunchAtMs = 0L
            pendingSavedStates.clear()
            toFinish = hosts.keys.toList()
        }
        toFinish.forEach { hosted ->
            runCatching {
                if (!hosted.isFinishing && !hosted.isDestroyed) hosted.finish()
            }
        }
    }

    fun open(page: ExtensionPage): Boolean {
        if (!page.pausesBackground) return false
        val hostActivity = synchronized(lock) {
            val launcher = launcherActivity?.takeUnless { it.isFinishing || it.isDestroyed } ?: return false
            val now = SystemClock.uptimeMillis()
            val alreadyOpen = hosts.entries.any { (act, hosted) ->
                hosted.pageId == page.id && !act.isFinishing && !act.isDestroyed
            }
            if (alreadyOpen) return true
            if (pendingLaunchPageId == page.id && now - pendingLaunchAtMs < LAUNCH_GUARD_MS) {
                return true
            }
            pendingLaunchPageId = page.id
            pendingLaunchAtMs = now
            launcher
        }
        return runCatching {
            val intent = Intent()
                .setClassName(hostActivity, HOST_ACTIVITY_CLASS)
                .putExtra(EXTRA_EXTENSION_PAGE_ID, page.id)
            hostActivity.startActivity(intent)
            true
        }.onFailure { failure ->
            synchronized(lock) {
                if (pendingLaunchPageId == page.id) {
                    pendingLaunchPageId = null
                    pendingLaunchAtMs = 0L
                }
            }
            logger().warn("Could not start dedicated Activity for extension page {}", page.id, failure)
        }.getOrDefault(false)
    }

    fun foregroundPage(): Activity? = synchronized(lock) {
        // An editor dialog can own window focus while the Activity remains resumed.
        hosts.entries.firstOrNull { (activity, page) ->
            !activity.isFinishing && !activity.isDestroyed &&
                page.owners.lifecycle.currentState == Lifecycle.State.RESUMED
        }?.key
    }

    fun hasActivePage(): Boolean = synchronized(lock) {
        hosts.keys.any { !it.isFinishing && !it.isDestroyed }
    }

    private fun attachPageToActivity(
        activity: Activity,
        page: ExtensionPage,
        savedInstanceState: Bundle?,
    ) {
        val owners = ExtensionActivityOwners(activity)
        owners.create(savedInstanceState?.getBundle(SAVED_STATE_KEY))
        activity.title = runCatching { page.title() }.getOrDefault(page.id)

        activity.window?.apply {
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            setBackgroundDrawable(ColorDrawable(BACKDROP_COLOR_INT))
            decorView.setViewTreeLifecycleOwner(owners)
            decorView.setViewTreeSavedStateRegistryOwner(owners)
            decorView.setViewTreeViewModelStoreOwner(owners)
            decorView.setViewTreeOnBackPressedDispatcherOwner(owners)
        }

        val cleanupBackHook = installBackHook(activity, owners)
        val composeView = ComposeView(AndroidExtensionResources.context(activity)).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owners) {
                    ExtensionPageActivityContent(
                        page = page,
                        onClose = {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                activity.finish()
                            }
                        },
                    )
                }
            }
        }
        val container = FrameLayout(activity).apply {
            setBackgroundColor(BACKDROP_COLOR_INT)
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        activity.setContentView(container)

        synchronized(lock) {
            hosts[activity] = HostedActivity(
                pageId = page.id,
                owners = owners,
                composeView = composeView,
                cleanupBackHook = cleanupBackHook,
            )
        }
    }

    private fun installBackHook(activity: Activity, owners: ExtensionActivityOwners): () -> Unit {
        val cleaned = AtomicBoolean(false)
        var unregisterApi33: (() -> Unit)? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback {
                owners.onBackPressedDispatcher.onBackPressed()
            }
            runCatching {
                activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    callback,
                )
                unregisterApi33 = {
                    runCatching { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
                }
            }
        }

        val window = activity.window
        val original = window?.callback
        var restoreWindowCallback: (() -> Unit)? = null
        if (window != null && original != null) {
            lateinit var wrapped: Window.Callback
            val handler = InvocationHandler { _, method, args ->
                if (method.name == "dispatchKeyEvent") {
                    val event = args?.firstOrNull() as? KeyEvent
                    if (event != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            event.startTracking()
                            return@InvocationHandler true
                        }
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                            owners.onBackPressedDispatcher.onBackPressed()
                            return@InvocationHandler true
                        }
                    }
                }
                try {
                    method.invoke(original, *(args ?: emptyArray()))
                } catch (failure: java.lang.reflect.InvocationTargetException) {
                    throw failure.targetException
                }
            }
            wrapped = Proxy.newProxyInstance(
                Window.Callback::class.java.classLoader,
                arrayOf(Window.Callback::class.java),
                handler,
            ) as Window.Callback
            window.callback = wrapped
            restoreWindowCallback = {
                if (window.callback === wrapped) {
                    window.callback = original
                }
            }
        }

        return {
            if (cleaned.compareAndSet(false, true)) {
                unregisterApi33?.invoke()
                restoreWindowCallback?.invoke()
            }
        }
    }

    @Composable
    private fun ExtensionPageActivityContent(
        page: ExtensionPage,
        onClose: () -> Unit,
    ) {
        val appSettings = remember { appKoin.get<Settings>() }
        val globalUiScale = AeroUiScalePreference.multiplier
        SideEffect {
            val configuredScale = appSettings.globalUiScale.coerceIn(AERO_UI_SCALE_RANGE)
            if (AeroUiScalePreference.multiplier != configuredScale) {
                AeroUiScalePreference.multiplier = configuredScale
            }
            syncUiApiSettings()
        }

        val pages by ExtensionPages.pages.collectAsState()
        val registered = pages.any { it === page }
        LaunchedEffect(registered) {
            if (!registered) onClose()
        }

        val foregroundInsets = Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))

        AeroAutoClearFocusHost(
            modifier = Modifier.fillMaxSize().background(BACKDROP_COLOR),
            clearUnfocusedClicks = true,
        ) {
            Box(modifier = Modifier.fillMaxSize().then(foregroundInsets)) {
                RWPPTheme {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val dialogMaxHeight = maxHeight * 0.9f
                        CompositionLocalProvider(
                            LocalTextSelectionColors provides RWSelectionColors,
                            LocalWindowManager provides platformWindowManager(maxWidth, maxHeight),
                        ) {
                            AeroScaledContainer(userScale = globalUiScale) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    if (registered) {
                                        page.content(onClose)
                                    }

                                    // Render extension-requested dialogs/warnings inside this Activity
                                    // only when the gameplay Activity is not currently in front.
                                    if (!UI.nativeWorldOwnsSurface) {
                                        var currentDialog by remember {
                                            mutableStateOf<(@Composable (dismiss: () -> Unit) -> Unit)?>(null)
                                        }
                                        LaunchedEffect(UI.dialogContent) {
                                            val next = UI.dialogContent
                                            if (next != null) {
                                                currentDialog = next
                                            } else if (currentDialog != null) {
                                                delay(DIALOG_BUILD_TIME.milliseconds)
                                                if (UI.dialogContent == null) currentDialog = null
                                            }
                                        }
                                        AnimatedAlertDialog(
                                            visible = UI.dialogContent != null && currentDialog != null,
                                            onDismissRequest = {
                                                UI.dialogContent = null
                                                currentDialog = null
                                            },
                                        ) { dismiss ->
                                            currentDialog?.invoke {
                                                UI.dialogContent = null
                                                dismiss()
                                            }
                                        }

                                        val activeWarning = UI.warning
                                        key(activeWarning) {
                                            AnimatedAlertDialog(
                                                visible = activeWarning != null,
                                                isDanger = true,
                                                onDismissRequest = { activeWarning?.let(UI::dismissWarning) },
                                            ) { dismiss ->
                                                AeroPanel(
                                                    modifier = Modifier
                                                        .widthIn(max = 500.dp)
                                                        .fillMaxWidth(0.92f)
                                                        .heightIn(max = dialogMaxHeight)
                                                        .autoClearFocus(),
                                                    borderColor = MaterialTheme.colorScheme.error,
                                                ) {
                                                    Column(
                                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        AeroHeaderWithCloseButton(
                                                            title = "SYSTEM ALERT",
                                                            tag = "WARN.SYS",
                                                            color = MaterialTheme.colorScheme.error,
                                                            onDismissRequest = dismiss,
                                                        )
                                                        AeroDivider(color = MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                                                        Column(
                                                            modifier = Modifier
                                                                .weight(1f, fill = false)
                                                                .fillMaxWidth()
                                                                .verticalScroll(rememberScrollState()),
                                                        ) {
                                                            Text(
                                                                text = activeWarning?.reason?.ifEmpty { "UNKNOWN SYSTEM EXCEPTION DETECTED" }.orEmpty(),
                                                                color = MaterialTheme.colorScheme.onSurface,
                                                                style = MaterialTheme.typography.bodyLarge,
                                                                fontFamily = FontFamily.Monospace,
                                                            )
                                                        }
                                                        AeroButton(
                                                            text = readI18n("rwpp.common.acknowledge"),
                                                            isDanger = true,
                                                            onClick = dismiss,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal actual fun openExtensionPageInHostActivity(page: ExtensionPage): Boolean =
    AndroidExtensionPageHost.open(page)

internal actual fun hasActiveExtensionPageActivity(): Boolean =
    AndroidExtensionPageHost.hasActivePage()
