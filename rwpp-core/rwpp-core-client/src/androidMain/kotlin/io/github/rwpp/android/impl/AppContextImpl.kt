/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext", "UNUSED_PARAMETER", "unused")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.android.impl

import android.os.Environment
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.AppContext
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.impl.BaseAppContextImpl
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.koin.core.annotation.Single
import org.koin.core.component.get
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess

@Single([AppContext::class])
class AppContextImpl : BaseAppContextImpl() {
    private val exitActions = mutableListOf<() -> Unit>()
    private val fileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        Logger.getLogger(OkHttpClient::class.java.name).level = Level.FINE
        onExit { fileScope.cancel() }
    }

    override fun onExit(action: () -> Unit) {
        exitActions.add(action)
    }

    override fun isAndroid(): Boolean = true

    override fun isDesktop(): Boolean = false

    override fun openFileChooser(onChooseFile: (java.io.File) -> Unit) {
        openDocument(arrayOf("*/*")) { result ->
            result.onSuccess { file -> file?.let(onChooseFile) }.onFailure { failure ->
                io.github.rwpp.ui.UI.showWarning(
                    io.github.rwpp.api.i18n.readI18n("rwpp.files.importFailed", failure.message.orEmpty())
                )
            }
        }
    }

    fun openDocument(mimeTypes: Array<String>, onResult: (Result<java.io.File?>) -> Unit) {
        val launcherActivity = get<android.app.Activity>()
        launcherActivity.runOnUiThread {
            val page = io.github.rwpp.ui.AndroidExtensionPageHost.foregroundPage()
            val selected: (android.net.Uri?) -> Unit = { uri ->
                if (uri == null) onResult(Result.success(null))
                else fileScope.launch {
                    val result = runCatching { stageDocument(launcherActivity.applicationContext, uri) }
                    withContext(Dispatchers.Main) { onResult(result) }
                }
            }
            try {
                if (page != null) {
                    // The dedicated extension page is a plain Activity. Its stopped launcher may
                    // not receive activity results until the editor is closed.
                    PageDocumentPicker().open(page, mimeTypes, selected)
                } else {
                    val owner = launcherActivity as ActivityResultRegistryOwner
                    lateinit var launcher: ActivityResultLauncher<Array<String>>
                    launcher = owner.activityResultRegistry.register(
                        "rwpp:file:${java.util.UUID.randomUUID()}", ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        launcher.unregister()
                        selected(uri)
                    }
                    try {
                        launcher.launch(mimeTypes)
                    } catch (failure: Exception) {
                        launcher.unregister()
                        throw failure
                    }
                }
            } catch (failure: Exception) {
                onResult(Result.failure(failure))
            }
        }
    }

    private fun stageDocument(context: android.content.Context, uri: android.net.Uri): java.io.File {
        val resolver = context.contentResolver
        // The display name is optional. Some providers allow streaming but reject metadata queries.
        val displayName = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
            }
        }.getOrNull()
        val name = java.io.File(displayName ?: uri.lastPathSegment ?: "selected-file").name
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "selected-file"
        val directory = java.io.File(context.filesDir, "rwpp/imports/${java.util.UUID.randomUUID()}")
        check(directory.mkdirs()) { "Cannot prepare file import" }
        val file = java.io.File(directory, name)
        try {
            checkNotNull(resolver.openInputStream(uri)) { "The document provider could not open the file" }.use { input ->
                java.io.FileOutputStream(file).use { output -> input.copyTo(output); output.fd.sync() }
            }
            return file
        } catch (failure: Exception) {
            file.delete()
            directory.delete()
            throw failure
        }
    }

    override fun externalStoragePath(path: String): String {
        return Environment.getExternalStorageDirectory().absolutePath + "/rustedWarfare/$path"
    }

    override fun releasePickerFile(file: java.io.File) {
        val imports = java.io.File(get<android.app.Activity>().filesDir, "rwpp/imports").canonicalFile
        val selected = file.canonicalFile
        val staging = selected.parentFile ?: return
        if (staging.parentFile != imports) return
        selected.delete()
        staging.delete()
    }

    /** Encode before launching SAF. No empty document is created if rendering or compression fails. */
    fun saveDocument(
        name: String, mime: String, write: (java.io.OutputStream) -> Unit, done: (Result<Boolean>) -> Unit,
    ) {
        val host = get<android.app.Activity>()
        val page = io.github.rwpp.ui.AndroidExtensionPageHost.foregroundPage() ?: host
        val resolver = page.applicationContext.contentResolver
        fileScope.launch {
            val staged = runCatching {
                val temp = java.io.File.createTempFile("rwpp-export-", ".tmp", host.cacheDir)
                try {
                    temp.outputStream().buffered().use(write)
                    check(temp.length() > 0) { "Empty export" }
                    temp
                } catch (failure: Throwable) {
                    temp.delete()
                    throw failure
                }
            }
            withContext(Dispatchers.Main) {
                val temp = staged.getOrElse {
                    done(Result.failure(it))
                    return@withContext
                }
                try {
                    check(!page.isDestroyed && !page.isFinishing) { "Editor closed during export" }
                    PageDocumentPicker().create(page, name, mime) { uri ->
                        if (uri == null) {
                            temp.delete()
                            done(Result.success(false))
                        } else fileScope.launch {
                            val result = runCatching {
                                val size = temp.length()
                                val output = try {
                                    resolver.openOutputStream(uri, "wt")
                                } catch (_: java.io.FileNotFoundException) {
                                    resolver.openOutputStream(uri, "w")
                                }
                                val sent = checkNotNull(output) { "Cannot write selected document" }.use { stream ->
                                    temp.inputStream().use { it.copyTo(stream) }.also { stream.flush() }
                                }
                                check(sent == size && sent > 0) { "Incomplete export ($sent/$size)" }
                                // Streaming providers may not expose a size or a seekable descriptor.
                                val actual = runCatching {
                                    resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                                }.getOrNull()
                                check(actual == null || actual < 0 || actual == sent) { "Incomplete document ($actual/$sent)" }
                                true
                            }
                            temp.delete()
                            withContext(Dispatchers.Main) { done(result) }
                        }
                    }
                } catch (failure: Exception) {
                    temp.delete()
                    done(Result.failure(failure))
                }
            }
        }
    }

    override fun shareFile(
        name: String,
        sourcePath: String,
        openSource: () -> java.io.InputStream,
        onResult: (Result<Unit>) -> Unit
    ) {
        val activity = get<android.app.Activity>()
        fileScope.launch {
            val temp = try {
                java.io.File.createTempFile("rwpp-replay-", ".tmp", activity.cacheDir).also { staged ->
                    try {
                        openSource().use { input -> staged.outputStream().use { input.copyTo(it) } }
                    } catch (failure: Exception) {
                        staged.delete(); throw failure
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                withContext(Dispatchers.Main) { onResult(Result.failure(failure)) }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val owner = activity as? ActivityResultRegistryOwner
                if (owner == null) {
                    temp.delete()
                    onResult(Result.failure(IllegalStateException("Document picker is unavailable")))
                    return@withContext
                }
                lateinit var launcher: ActivityResultLauncher<String>
                launcher = owner.activityResultRegistry.register(
                    "rwpp:export:${java.util.UUID.randomUUID()}",
                    ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { uri ->
                    launcher.unregister()
                    if (uri == null) temp.delete() else fileScope.launch {
                        val result = runCatching {
                            try {
                                val output = checkNotNull(
                                    activity.contentResolver.openOutputStream(
                                        uri,
                                        "wt"
                                    )
                                ) { "Cannot write selected document" }
                                temp.inputStream().use { input -> output.use { input.copyTo(it) } }
                                Unit
                            } finally {
                                temp.delete()
                            }
                        }
                        withContext(Dispatchers.Main) {
                            onResult(result)
                            if (result.isSuccess) {
                                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "application/octet-stream"
                                    putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                    clipData = android.content.ClipData.newRawUri(name, uri)
                                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    activity.startActivity(
                                        android.content.Intent.createChooser(
                                            intent,
                                            null
                                        )
                                    )
                                }
                                    .onFailure { onResult(Result.failure(it)) }
                            }
                        }
                    }
                }
                try {
                    launcher.launch(name)
                } catch (failure: Exception) {
                    launcher.unregister()
                    temp.delete()
                    onResult(Result.failure(failure))
                }
            }
        }
    }

    override fun exit() {
        try {
            val engine = runCatching { GameEngine.getInstance() }.getOrNull()
            runCatching {
                val replay = engine?.replayEngine
                if (replay != null && replay.isRecordingReplay) replay.stop()
            }
            runCatching { get<ConfigIO>().saveAllConfig() }.onFailure {
                io.github.rwpp.api.logging.logger().error("Could not save client configuration before exit", it)
            }
            runCatching {
                engine?.settings?.apply {
                    numLoadsSinceRunningGameOrNormalExit = 0
                    numIncompleteLoadAttempts = 0
                    save()
                }
            }
            exitActions.toList().forEach { action -> runCatching(action) }
        } finally {
            exitProcess(0)
        }
    }
}

/** A one-shot result owner for the host's plain Activity, which has no AndroidX registry. */
@Suppress("DEPRECATION")
class PageDocumentPicker : android.app.Fragment() {
    private var callback: ((android.net.Uri?) -> Unit)? = null

    fun open(page: android.app.Activity, types: Array<String>, selected: (android.net.Uri?) -> Unit) {
        launch(page, ActivityResultContracts.OpenDocument().createIntent(page, types), selected)
    }

    fun create(page: android.app.Activity, name: String, mime: String, selected: (android.net.Uri?) -> Unit) {
        launch(page, ActivityResultContracts.CreateDocument(mime).createIntent(page, name), selected)
    }

    private fun launch(page: android.app.Activity, intent: android.content.Intent, selected: (android.net.Uri?) -> Unit) {
        retainInstance = true
        callback = selected
        page.fragmentManager.beginTransaction().add(this, "rwpp-document").commitNow()
        try {
            startActivityForResult(intent, 1)
        } catch (failure: Exception) {
            callback = null
            fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss()
            throw failure
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        if (requestCode != 1) return
        val selected = callback
        callback = null
        fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss()
        selected?.invoke(if (resultCode == android.app.Activity.RESULT_OK) data?.data else null)
    }
}
