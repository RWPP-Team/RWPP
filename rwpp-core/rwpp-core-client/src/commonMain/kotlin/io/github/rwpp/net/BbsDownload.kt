/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.net

import com.corrodinggames.rts.gameFramework.files.FileLoader
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.net.Net
import io.github.rwpp.appKoin
import io.github.rwpp.game.CompatibleModZipOpener
import io.github.rwpp.game.importRwmod
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.coroutines.ContinuationInterceptor

private const val RCN_DOWNLOAD_MISMATCH_MAX_ATTEMPTS = 8

internal suspend fun Net.downloadRcnMap(
    item: RcnMapItem,
    guardToken: String,
    onProgress: (Float) -> Unit,
) {
    val downloadUrl = RcnMapClient.resolveDownloadUrl(client, item, guardToken)
    val progressContext = currentCoroutineContext()[ContinuationInterceptor] ?: Dispatchers.Default
    val baseHttpClient = RcnMapClient.configuredClient(client)

    withContext(Dispatchers.IO) {
        val staging = Files.createTempDirectory("rwpp-rcn-map-").toFile()
        try {
            var file: File? = null
            var lastFailure: IOException? = null
            for (attempt in 1..RCN_DOWNLOAD_MISMATCH_MAX_ATTEMPTS) {
                ensureActive()
                val attemptClient = if (attempt == 1) {
                    baseHttpClient
                } else {
                    // Use an unpooled connection on retry so a pooled HTTP/2 socket bound to a
                    // different egress IP (e.g. load-balanced proxy / dual-stack) is not reused.
                    baseHttpClient.newBuilder()
                        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                        .build()
                }
                val request = Request.Builder()
                    .url(downloadUrl)
                    .header("User-Agent", RcnMapClient.USER_AGENT)
                    .apply { if (attempt > 1) header("Connection", "close") }
                    .get()
                    .build()
                try {
                    file = downloadToStaging(
                        httpClient = attemptClient,
                        request = request,
                        staging = staging,
                        fallbackTitle = item.name,
                        extension = "tmx",
                        progressContext = progressContext,
                        onProgress = onProgress,
                    )
                    break
                } catch (failure: DownloadHttpException) {
                    lastFailure = failure
                    val canRetryMismatch = failure.statusCode == 403 &&
                        attempt < RCN_DOWNLOAD_MISMATCH_MAX_ATTEMPTS
                    if (!canRetryMismatch) throw failure
                }
            }
            val downloaded = file ?: throw (lastFailure ?: IOException("Download failed"))
            ensureActive()
            installBbsMap(downloaded)
            appKoin.get<Game>().invalidateMapCatalog()
        } finally {
            staging.listFiles()?.forEach(File::delete)
            staging.delete()
        }
    }
    onProgress(1f)
}

internal suspend fun Net.downloadBbsResource(
    info: NetResourceInfo,
    type: ResourceType,
    onProgress: (Float) -> Unit,
) {
    val url = checkNotNull(info.downloadUrl)
    val extension = if (type == ResourceType.Mod) "rwmod" else "tmx"
    val progressContext = currentCoroutineContext()[ContinuationInterceptor] ?: Dispatchers.Default
    val httpClient = client.newBuilder().followSslRedirects(false).build()
    val request = Request.Builder().url(url).build()

    withContext(Dispatchers.IO) {
        val staging = Files.createTempDirectory("rwpp-resource-").toFile()
        try {
            val file = downloadToStaging(
                httpClient = httpClient,
                request = request,
                staging = staging,
                fallbackTitle = info.title,
                extension = extension,
                progressContext = progressContext,
                onProgress = onProgress,
            )

            ensureActive()
            when (type) {
                ResourceType.Mod -> {
                    CompatibleModZipOpener.openZipFile(file).use {
                        if (it.size() == 0) throw IOException(readI18n("rwpp.browser.invalidResource"))
                    }
                    importRwmod(file)
                }
                ResourceType.Map -> {
                    installBbsMap(file)
                    appKoin.get<Game>().invalidateMapCatalog()
                }
            }
        } finally {
            staging.listFiles()?.forEach(File::delete)
            staging.delete()
        }
    }
    onProgress(1f)
}

private class DownloadHttpException(
    val statusCode: Int,
    message: String,
) : IOException(message)

private suspend fun downloadToStaging(
    httpClient: OkHttpClient,
    request: Request,
    staging: File,
    fallbackTitle: String,
    extension: String,
    progressContext: kotlin.coroutines.CoroutineContext,
    onProgress: (Float) -> Unit,
): File {
    val call = httpClient.newCall(request)
    return coroutineScope {
        // Interrupt both execute() and a blocked response read when the dialog closes.
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val headerError = response.header("X-Download-Error-Message")
                        ?.takeIf(String::isNotBlank)
                        ?.let { raw -> runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim() }
                        ?.takeIf(String::isNotEmpty)
                    val message = if (headerError != null) {
                        "$headerError (HTTP ${response.code})"
                    } else {
                        "HTTP ${response.code}"
                    }
                    throw DownloadHttpException(response.code, message)
                }
                val dispositionName = parseContentDispositionFilename(response.header("Content-Disposition"))
                val candidateName = dispositionName ?: response.request.url.pathSegments.lastOrNull().orEmpty()
                val name = bbsResourceFileName(candidateName, fallbackTitle, extension)
                val target = File(staging, name)
                val length = response.body.contentLength()
                var written = 0L
                var lastProgress = -1
                response.body.byteStream().use { input ->
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            written += count
                            if (length > 0) {
                                val percent = (written.toDouble() * 100 / length).toInt().coerceIn(0, 99)
                                if (percent != lastProgress) {
                                    lastProgress = percent
                                    withContext(progressContext) { onProgress(percent / 100f) }
                                }
                            }
                        }
                    }
                }
                if (written == 0L || (length >= 0L && length != written)) throw IOException("Incomplete download")
                target
            }
        } catch (failure: IOException) {
            // OkHttp reports a cancelled socket as IOException. Preserve coroutine cancellation.
            ensureActive()
            throw failure
        } finally {
            cancelCall.cancel()
        }
    }
}

private val unsafeResourceFileCharacters = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
private val mapHeader = Regex("""<map(?=[\s>])""")
private val contentDispositionUtf8Filename = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;\s]+)""")
private val contentDispositionFilename = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)

internal fun parseContentDispositionFilename(header: String?): String? {
    if (header.isNullOrBlank()) return null
    contentDispositionUtf8Filename.find(header)?.groupValues?.getOrNull(1)?.let { encoded ->
        val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()?.trim()
        if (!decoded.isNullOrEmpty()) return decoded
    }
    return contentDispositionFilename.find(header)?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty)
}

internal fun bbsResourceFileName(downloadName: String, title: String, extension: String): String {
    fun safeStem(candidate: String): String {
        val stem = if (candidate.endsWith(".$extension", ignoreCase = true)) {
            candidate.dropLast(extension.length + 1)
        } else candidate
        return stem.replace(unsafeResourceFileCharacters, "_").take(100).trim(' ', '.')
    }

    val candidate = downloadName.takeIf { it.endsWith(".$extension", ignoreCase = true) }?.let(::safeStem)
    return (candidate?.takeIf(String::isNotBlank) ?: safeStem(title).ifBlank { "resource" }) + ".$extension"
}

private fun installBbsMap(file: File) {
    val buffer = ByteArray(8192)
    val count = file.inputStream().use { it.read(buffer) }
    if (count < 0 || !mapHeader.containsMatchIn(String(buffer, 0, count, Charsets.UTF_8))) {
        throw IOException(readI18n("rwpp.browser.invalidResource"))
    }
    val directory = File(FileLoader.convertAbstractPath("/SD/rusted_warfare_maps")).toPath()
    Files.createDirectories(directory)
    val target = directory.resolve(file.name)
    if (Files.exists(target)) throw IOException(readI18n("rwpp.browser.resourceExists", file.name))
    val pending = Files.createTempFile(directory, ".rwpp-map-", ".part")
    try {
        Files.copy(file.toPath(), pending, StandardCopyOption.REPLACE_EXISTING)
        Files.move(pending, target)
    } finally {
        Files.deleteIfExists(pending)
    }
}
