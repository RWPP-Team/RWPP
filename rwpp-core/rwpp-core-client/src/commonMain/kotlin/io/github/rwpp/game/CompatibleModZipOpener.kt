/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game

import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Compatible `.rwmod` ZIP opener supporting archives rejected by strict UTF-8 CEN validation (JDK 17+)
 * or restricted entry name checks (e.g. Android `ZipPathValidator` / "Restricted zip entry name").
 *
 * Strategy:
 * 1. Fast path: open with UTF-8 and validate entries are readable and path-safe.
 * 2. Lossless legacy path: open with ISO-8859-1 if all entry names are path-safe and control-char free.
 * 3. Sanitized cache repack: parse raw ZIP Central Directory directly (never invoking OS `ZipFile` on
 *    untrusted raw names), decode legacy encodings cleanly, normalize restricted paths without allowing
 *    archive escape, cache a clean standard UTF-8 ZIP on disk, and open the cached copy.
 *    The original `.rwmod` file is never modified.
 */
internal object CompatibleModZipOpener {
    private const val EOCD_SIGNATURE = 0x06054b50
    private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50
    private const val ZIP64_EOCD_SIGNATURE = 0x06064b50
    private const val CENTRAL_DIR_SIGNATURE = 0x02014b50
    private const val LOCAL_FILE_SIGNATURE = 0x04034b50
    private const val ZIP64_EXTRA_HEADER_ID = 0x0001
    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8
    private const val MAX_EOCD_SEARCH = 65_535 + 22
    private const val CACHE_VERSION = "v1"

    private val cacheLocks = ConcurrentHashMap<String, Any>()

    // Standard IBM CP437 table for bytes 0x80..0xFF (PKWARE APPNOTE legacy OEM charset).
    // Every entry is a printable non-control Unicode character with no path separators.
    private val CP437_HIGH: CharArray = charArrayOf(
        '\u00C7', '\u00FC', '\u00E9', '\u00E2', '\u00E4', '\u00E0', '\u00E5', '\u00E7',
        '\u00EA', '\u00EB', '\u00E8', '\u00EF', '\u00EE', '\u00EC', '\u00C4', '\u00C5',
        '\u00C9', '\u00E6', '\u00C6', '\u00F4', '\u00F6', '\u00F2', '\u00FB', '\u00F9',
        '\u00FF', '\u00D6', '\u00DC', '\u00A2', '\u00A3', '\u00A5', '\u20A7', '\u0192',
        '\u00E1', '\u00ED', '\u00F3', '\u00FA', '\u00F1', '\u00D1', '\u00AA', '\u00BA',
        '\u00BF', '\u2310', '\u00AC', '\u00BD', '\u00BC', '\u00A1', '\u00AB', '\u00BB',
        '\u2591', '\u2592', '\u2593', '\u2502', '\u2524', '\u2561', '\u2562', '\u2556',
        '\u2555', '\u2563', '\u2551', '\u2557', '\u255D', '\u255C', '\u255B', '\u2510',
        '\u2514', '\u2534', '\u252C', '\u251C', '\u2500', '\u253C', '\u255E', '\u255F',
        '\u255A', '\u2554', '\u2569', '\u2566', '\u2560', '\u2550', '\u256C', '\u2567',
        '\u2568', '\u2564', '\u2565', '\u2559', '\u2558', '\u2552', '\u2553', '\u256B',
        '\u256A', '\u2518', '\u250C', '\u2588', '\u2584', '\u258C', '\u2590', '\u2580',
        '\u03B1', '\u00DF', '\u0393', '\u03C0', '\u03A3', '\u03C3', '\u00B5', '\u03C4',
        '\u03A6', '\u0398', '\u03A9', '\u03B4', '\u221E', '\u03C6', '\u03B5', '\u2229',
        '\u2261', '\u00B1', '\u2265', '\u2264', '\u2320', '\u2321', '\u00F7', '\u2248',
        '\u00B0', '\u2219', '\u00B7', '\u221A', '\u207F', '\u00B2', '\u25A0', '\u00A0',
    )

    private val gbkCharset: Charset? by lazy {
        listOf("GB18030", "GBK").firstNotNullOfOrNull { name ->
            runCatching { if (Charset.isSupported(name)) Charset.forName(name) else null }.getOrNull()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun openZipFile(path: String): ZipFile = openZipFile(File(path), preferredCharset = null)

    @JvmStatic
    @Throws(IOException::class)
    fun openZipFileWithCharset(path: String, charset: Charset?): ZipFile =
        openZipFile(File(path), preferredCharset = charset)

    @JvmStatic
    @Throws(IOException::class)
    fun openZipFile(
        file: File,
        preferredCharset: Charset? = null,
        cacheDirOverride: File? = null,
    ): ZipFile {
        if (!file.isFile) {
            throw IOException("Zip file not found: ${file.path}")
        }
        val attempt = tryOpenPreferredCharsets(file, preferredCharset, deleteOnClose = false)
        if (attempt.opened != null) return attempt.opened

        return openViaSanitizedCache(file, cacheDirOverride, attempt.failure)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun openZipFileFromStream(input: InputStream, charset: Charset? = null): ZipFile {
        val cacheDir = resolveZipCacheDir(null)
        val tempFile = File.createTempFile("rwpp-saf-mod-", ".zip", cacheDir)
        try {
            input.use { source ->
                FileOutputStream(tempFile).use { output ->
                    source.copyTo(output, 64 * 1024)
                }
            }
            val attempt = tryOpenPreferredCharsets(tempFile, charset, deleteOnClose = true)
            if (attempt.opened != null) return attempt.opened

            val sanitizedFile = File.createTempFile("rwpp-saf-sanitized-", ".zip", cacheDir)
            try {
                buildSanitizedZipFile(tempFile, sanitizedFile)
                runCatching { tempFile.delete() }
                return openValidatedZip(sanitizedFile, StandardCharsets.UTF_8, deleteOnClose = true)
            } catch (sanitizeError: Throwable) {
                runCatching { sanitizedFile.delete() }
                throw wrapIoFailure(sanitizeError, attempt.failure)
            }
        } catch (failure: Throwable) {
            runCatching { tempFile.delete() }
            if (failure is IOException) throw failure
            throw IOException("Failed to open streamed zip: ${failure.message}", failure)
        }
    }

    private data class OpenAttempt(val opened: ZipFile?, val failure: Throwable?)

    private fun tryOpenPreferredCharsets(
        file: File,
        preferredCharset: Charset?,
        deleteOnClose: Boolean,
    ): OpenAttempt {
        val charsets = buildList {
            if (preferredCharset != null) add(preferredCharset)
            if (StandardCharsets.UTF_8 !in this) add(StandardCharsets.UTF_8)
            if (StandardCharsets.ISO_8859_1 !in this) add(StandardCharsets.ISO_8859_1)
        }
        var firstFailure: Throwable? = null
        for (charset in charsets) {
            try {
                val zip = openValidatedZip(file, charset, deleteOnClose)
                return OpenAttempt(zip, null)
            } catch (failure: Throwable) {
                if (firstFailure == null) firstFailure = failure
                if (!isRecoverableZipOpenError(failure)) {
                    throw wrapIoFailure(failure, null)
                }
            }
        }
        return OpenAttempt(null, firstFailure)
    }

    private fun openValidatedZip(file: File, charset: Charset, deleteOnClose: Boolean): ZipFile {
        val zip = if (deleteOnClose) {
            TempBackedZipFile(file, charset)
        } else {
            ZipFile(file, charset)
        }
        try {
            validateZipEntries(zip)
            if (zip is TempBackedZipFile) {
                zip.armDeleteOnClose()
            }
            return zip
        } catch (failure: Throwable) {
            runCatching { zip.close() }
            throw failure
        }
    }

    private fun validateZipEntries(zip: ZipFile) {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val name = entry.name ?: throw ZipException("Null zip entry name")
            if (!isSafeCleanZipEntryName(name)) {
                throw ZipException("Restricted zip entry name: $name")
            }
        }
    }

    internal fun isRecoverableZipOpenError(failure: Throwable): Boolean =
        failure is ZipException ||
            failure is IllegalArgumentException ||
            failure is SecurityException ||
            failure.cause?.let {
                it is ZipException || it is IllegalArgumentException || it is SecurityException
            } == true

    /**
     * Checks that a ZIP entry name is clean, relative, uses forward slashes only, and contains no
     * traversal segments or C0/C1 control characters (which trigger JDK/Android validators).
     */
    internal fun isSafeCleanZipEntryName(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name.startsWith('/') || name.indexOf('\\') >= 0) return false
        for (i in name.indices) {
            val ch = name[i]
            if (ch < ' ' || ch == '\u007F' || (ch in '\u0080'..'\u009F')) return false
        }
        var segmentStart = 0
        for (i in 0..name.length) {
            if (i == name.length || name[i] == '/') {
                val len = i - segmentStart
                if (len == 2 && name[segmentStart] == '.' && name[segmentStart + 1] == '.') {
                    return false
                }
                if (len == 1 && name[segmentStart] == '.') {
                    return false
                }
                if (len == 0 && i < name.length) {
                    return false
                }
                segmentStart = i + 1
            }
        }
        return true
    }

    internal fun decodeRawZipEntryName(rawBytes: ByteArray, utf8Flag: Boolean): String {
        if (rawBytes.isEmpty()) return ""
        if (utf8Flag || isStrictValidUtf8(rawBytes)) {
            return String(rawBytes, StandardCharsets.UTF_8)
        }
        tryDecodeCjkGbk(rawBytes)?.let { return it }
        val chars = CharArray(rawBytes.size)
        for (i in rawBytes.indices) {
            val unsigned = rawBytes[i].toInt() and 0xFF
            chars[i] = if (unsigned < 0x80) unsigned.toChar() else CP437_HIGH[unsigned - 0x80]
        }
        return String(chars)
    }

    private fun isStrictValidUtf8(bytes: ByteArray): Boolean {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        }.getOrDefault(false)
    }

    /**
     * Decodes legacy GBK/GB18030 mod entry names (common in Chinese RW mods) while avoiding false
     * positives on single-byte 8-bit Cyrillic/OEM names where a high byte precedes a Latin letter.
     */
    private fun tryDecodeCjkGbk(bytes: ByteArray): String? {
        val charset = gbkCharset ?: return null
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = runCatching { decoder.decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull() ?: return null
        var hasCjk = false
        for (ch in decoded) {
            if (ch.code < 0x80) continue
            val isCjkOrPunct = ch in '\u4E00'..'\u9FFF' ||
                ch in '\u3400'..'\u4DBF' ||
                ch in '\u3000'..'\u303F' ||
                ch in '\uFF00'..'\uFFEF'
            if (!isCjkOrPunct) return null
            if (ch in '\u4E00'..'\u9FFF') hasCjk = true
        }
        if (!hasCjk) return null
        // Guard against single-byte encodings (e.g. CP866 0x91 + "onejo") where a high byte eats a Latin letter.
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b < 0x80) {
                i++
                continue
            }
            if (i + 1 >= bytes.size) return null
            val b2 = bytes[i + 1].toInt() and 0xFF
            val b2IsAsciiLetter = b2 in 'A'.code..'Z'.code || b2 in 'a'.code..'z'.code
            val nextIsAsciiLetter = i + 2 < bytes.size && (
                (bytes[i + 2].toInt() and 0xFF).let { it in 'A'.code..'Z'.code || it in 'a'.code..'z'.code }
            )
            if (b2IsAsciiLetter && nextIsAsciiLetter) return null
            i += 2
        }
        return decoded
    }

    /**
     * Normalizes a decoded ZIP entry name to a safe relative forward-slash path.
     * Returns `null` if the path resolves to empty (e.g. `/`, `.`, or escaping `..`).
     */
    internal fun sanitizeZipEntryName(rawName: String, isDirectory: Boolean): String? {
        if (rawName.isEmpty()) return null
        val normalizedSlashes = buildString(rawName.length) {
            for (ch in rawName) {
                when {
                    ch == '\\' -> append('/')
                    ch == '\u0000' -> {}
                    ch < ' ' || ch == '\u007F' || (ch in '\u0080'..'\u009F') -> append('_')
                    else -> append(ch)
                }
            }
        }
        val segments = ArrayList<String>()
        for (segment in normalizedSlashes.split('/')) {
            when (segment) {
                "", "." -> continue
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(segment)
            }
        }
        if (segments.isEmpty()) return null
        val joined = segments.joinToString("/")
        return if (isDirectory) "$joined/" else joined
    }

    private fun openViaSanitizedCache(
        source: File,
        cacheDirOverride: File?,
        originalFailure: Throwable?,
    ): ZipFile {
        val cacheDir = resolveZipCacheDir(cacheDirOverride)
        val cacheKey = computeCacheKey(source)
        val cachedZip = File(cacheDir, "$cacheKey.zip")
        val lock = cacheLocks.computeIfAbsent(cacheKey) { Any() }
        synchronized(lock) {
            if (cachedZip.isFile && cachedZip.length() > 0L) {
                runCatching {
                    return openValidatedZip(cachedZip, StandardCharsets.UTF_8, deleteOnClose = false)
                }
                runCatching { cachedZip.delete() }
            }
            val partFile = File(cacheDir, "$cacheKey.${UUID.randomUUID()}.part")
            try {
                buildSanitizedZipFile(source, partFile)
                moveAtomically(partFile, cachedZip)
                return openValidatedZip(cachedZip, StandardCharsets.UTF_8, deleteOnClose = false)
            } catch (sanitizeError: Throwable) {
                runCatching { partFile.delete() }
                throw wrapIoFailure(sanitizeError, originalFailure)
            }
        }
    }

    private fun resolveZipCacheDir(overrideDir: File?): File {
        val base = overrideDir
            ?: resolveAndroidCacheDir()
            ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        val dir = File(base, "rwpp-zip-cache")
        if (!dir.isDirectory) {
            dir.mkdirs()
        }
        return dir
    }

    private fun resolveAndroidCacheDir(): File? = runCatching {
        val appContextClass = Class.forName("com.corrodinggames.rts.appFramework.AppContext")
        val ctx = appContextClass.getMethod("getApplicationContext").invoke(null) ?: return null
        ctx.javaClass.getMethod("getCacheDir").invoke(ctx) as? File
    }.getOrNull()

    private fun computeCacheKey(source: File): String {
        val canonical = runCatching { source.canonicalPath }.getOrDefault(source.absolutePath)
        val identity = "$CACHE_VERSION|$canonical|${source.length()}|${source.lastModified()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(StandardCharsets.UTF_8))
        val hex = StringBuilder(24)
        for (i in 0 until 12) {
            val v = digest[i].toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }

    private fun moveAtomically(partFile: File, target: File) {
        try {
            Files.move(partFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            if (target.exists()) target.delete()
            if (!partFile.renameTo(target)) {
                Files.copy(partFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                partFile.delete()
            }
        }
    }

    private fun wrapIoFailure(primary: Throwable, secondary: Throwable?): IOException {
        if (primary is IOException) {
            if (secondary != null && secondary !== primary) primary.addSuppressed(secondary)
            return primary
        }
        val wrapped = IOException(primary.message ?: secondary?.message ?: "Failed to open zip archive", primary)
        if (secondary != null && secondary !== primary) wrapped.addSuppressed(secondary)
        return wrapped
    }

    private data class RawCentralEntry(
        val sanitizedName: String,
        val isDirectory: Boolean,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
    )

    @Throws(IOException::class)
    internal fun buildSanitizedZipFile(source: File, target: File) {
        RandomAccessFile(source, "r").use { raf ->
            val fileLength = raf.length()
            if (fileLength < 22L) {
                throw ZipException("Archive too short to be a valid zip: ${source.name}")
            }
            val eocdPos = findEndOfCentralDirectory(raf, fileLength)
            if (eocdPos < 0L) {
                throw ZipException("End of central directory not found: ${source.name}")
            }
            val (cdOffset, cdSize, entryCount) = readCentralDirectoryLocation(raf, eocdPos)
            if (cdOffset < 0L || cdSize < 0L || cdOffset + cdSize > fileLength) {
                throw ZipException("Invalid central directory bounds in ${source.name}")
            }
            val rawEntries = parseCentralDirectory(raf, cdOffset, cdSize, entryCount)
            if (rawEntries.isEmpty()) {
                throw ZipException("Archive contains no readable entries: ${source.name}")
            }
            // Deduplicate colliding normalized names (last entry wins, matching standard extraction).
            val deduped = LinkedHashMap<String, RawCentralEntry>(rawEntries.size)
            for (entry in rawEntries) {
                deduped[entry.sanitizedName] = entry
            }

            val copyBuffer = ByteArray(64 * 1024)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(target), 64 * 1024), StandardCharsets.UTF_8).use { zos ->
                zos.setLevel(Deflater.BEST_SPEED)
                val lfhHeader = ByteArray(30)
                for (entry in deduped.values) {
                    if (entry.isDirectory) {
                        val dirEntry = ZipEntry(entry.sanitizedName)
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                        continue
                    }
                    if (entry.localHeaderOffset < 0L || entry.localHeaderOffset + 30L > fileLength) {
                        throw ZipException("Invalid local header offset for ${entry.sanitizedName}")
                    }
                    raf.seek(entry.localHeaderOffset)
                    raf.readFully(lfhHeader)
                    val lfhBuf = ByteBuffer.wrap(lfhHeader).order(ByteOrder.LITTLE_ENDIAN)
                    if (lfhBuf.getInt(0) != LOCAL_FILE_SIGNATURE) {
                        throw ZipException("Invalid local file header signature for ${entry.sanitizedName}")
                    }
                    val localNameLen = lfhBuf.getShort(26).toInt() and 0xFFFF
                    val localExtraLen = lfhBuf.getShort(28).toInt() and 0xFFFF
                    val dataOffset = entry.localHeaderOffset + 30L + localNameLen + localExtraLen
                    if (dataOffset < 0L || dataOffset + entry.compressedSize > fileLength) {
                        throw ZipException("Truncated entry payload for ${entry.sanitizedName}")
                    }
                    raf.seek(dataOffset)
                    when (entry.method) {
                        METHOD_STORED -> {
                            val outEntry = ZipEntry(entry.sanitizedName).apply {
                                method = ZipEntry.STORED
                                size = entry.uncompressedSize
                                compressedSize = entry.compressedSize
                                crc = entry.crc32
                            }
                            zos.putNextEntry(outEntry)
                            val bounded = BoundedRafInputStream(raf, entry.compressedSize, appendDummyByte = false)
                            copyStream(bounded, zos, copyBuffer)
                            zos.closeEntry()
                        }

                        METHOD_DEFLATED -> {
                            val outEntry = ZipEntry(entry.sanitizedName).apply {
                                method = ZipEntry.DEFLATED
                            }
                            zos.putNextEntry(outEntry)
                            val inflater = Inflater(true)
                            try {
                                val bounded = BoundedRafInputStream(raf, entry.compressedSize, appendDummyByte = true)
                                val inflated = InflaterInputStream(bounded, inflater, 64 * 1024)
                                copyStream(inflated, zos, copyBuffer)
                            } finally {
                                inflater.end()
                            }
                            zos.closeEntry()
                        }

                        else -> throw ZipException(
                            "Unsupported zip compression method ${entry.method} for ${entry.sanitizedName}",
                        )
                    }
                }
            }
        }
    }

    private fun copyStream(input: InputStream, output: ZipOutputStream, buffer: ByteArray) {
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
    }

    private fun findEndOfCentralDirectory(raf: RandomAccessFile, fileLength: Long): Long {
        val searchLength = minOf(fileLength, MAX_EOCD_SEARCH.toLong()).toInt()
        val startOffset = fileLength - searchLength
        val tail = ByteArray(searchLength)
        raf.seek(startOffset)
        raf.readFully(tail)
        for (i in searchLength - 22 downTo 0) {
            if (tail[i].toInt() == 0x50 &&
                tail[i + 1].toInt() == 0x4B &&
                tail[i + 2].toInt() == 0x05 &&
                tail[i + 3].toInt() == 0x06
            ) {
                val commentLen = (tail[i + 20].toInt() and 0xFF) or ((tail[i + 21].toInt() and 0xFF) shl 8)
                if (i + 22 + commentLen == searchLength) {
                    return startOffset + i
                }
            }
        }
        return -1L
    }

    private data class CentralDirLocation(val offset: Long, val size: Long, val entryCount: Long)

    private fun readCentralDirectoryLocation(raf: RandomAccessFile, eocdPos: Long): CentralDirLocation {
        val eocd = ByteArray(22)
        raf.seek(eocdPos)
        raf.readFully(eocd)
        val buf = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.getInt(0) != EOCD_SIGNATURE) {
            throw ZipException("Invalid EOCD signature")
        }
        var entryCount = (buf.getShort(10).toInt() and 0xFFFF).toLong()
        var cdSize = buf.getInt(12).toLong() and 0xFFFF_FFFFL
        var cdOffset = buf.getInt(16).toLong() and 0xFFFF_FFFFL

        if (entryCount == 0xFFFFL || cdSize == 0xFFFF_FFFFL || cdOffset == 0xFFFF_FFFFL) {
            val locatorPos = eocdPos - 20L
            if (locatorPos >= 0L) {
                val locator = ByteArray(20)
                raf.seek(locatorPos)
                raf.readFully(locator)
                val locBuf = ByteBuffer.wrap(locator).order(ByteOrder.LITTLE_ENDIAN)
                if (locBuf.getInt(0) == ZIP64_LOCATOR_SIGNATURE) {
                    val zip64EocdPos = locBuf.getLong(8)
                    val z64 = ByteArray(56)
                    raf.seek(zip64EocdPos)
                    raf.readFully(z64)
                    val z64Buf = ByteBuffer.wrap(z64).order(ByteOrder.LITTLE_ENDIAN)
                    if (z64Buf.getInt(0) != ZIP64_EOCD_SIGNATURE) {
                        throw ZipException("Invalid ZIP64 EOCD signature")
                    }
                    entryCount = z64Buf.getLong(32)
                    cdSize = z64Buf.getLong(40)
                    cdOffset = z64Buf.getLong(48)
                }
            }
        }
        return CentralDirLocation(cdOffset, cdSize, entryCount)
    }

    private fun parseCentralDirectory(
        raf: RandomAccessFile,
        cdOffset: Long,
        cdSize: Long,
        expectedCount: Long,
    ): List<RawCentralEntry> {
        val entries = ArrayList<RawCentralEntry>(expectedCount.coerceIn(0L, 65_536L).toInt())
        val cdEnd = cdOffset + cdSize
        var pos = cdOffset
        val header = ByteArray(46)
        raf.seek(pos)
        while (pos + 46L <= cdEnd) {
            raf.readFully(header)
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.getInt(0) != CENTRAL_DIR_SIGNATURE) break
            val flags = buf.getShort(8).toInt() and 0xFFFF
            val method = buf.getShort(10).toInt() and 0xFFFF
            val dosTime = buf.getShort(12).toInt() and 0xFFFF
            val dosDate = buf.getShort(14).toInt() and 0xFFFF
            val crc32 = buf.getInt(16).toLong() and 0xFFFF_FFFFL
            var compressedSize = buf.getInt(20).toLong() and 0xFFFF_FFFFL
            var uncompressedSize = buf.getInt(24).toLong() and 0xFFFF_FFFFL
            val nameLen = buf.getShort(28).toInt() and 0xFFFF
            val extraLen = buf.getShort(30).toInt() and 0xFFFF
            val commentLen = buf.getShort(32).toInt() and 0xFFFF
            var localHeaderOffset = buf.getInt(42).toLong() and 0xFFFF_FFFFL

            val nameBytes = ByteArray(nameLen)
            if (nameLen > 0) raf.readFully(nameBytes)
            val extraBytes = if (extraLen > 0) ByteArray(extraLen).also(raf::readFully) else ByteArray(0)
            if (commentLen > 0) {
                var remaining = commentLen
                while (remaining > 0) {
                    val skipped = raf.skipBytes(remaining)
                    if (skipped <= 0) throw EOFException("Truncated central directory comment")
                    remaining -= skipped
                }
            }
            pos += 46L + nameLen + extraLen + commentLen

            if (uncompressedSize == 0xFFFF_FFFFL ||
                compressedSize == 0xFFFF_FFFFL ||
                localHeaderOffset == 0xFFFF_FFFFL
            ) {
                val z64 = parseZip64ExtraField(
                    extraBytes,
                    needUncompressed = uncompressedSize == 0xFFFF_FFFFL,
                    needCompressed = compressedSize == 0xFFFF_FFFFL,
                    needOffset = localHeaderOffset == 0xFFFF_FFFFL,
                )
                if (z64 != null) {
                    if (uncompressedSize == 0xFFFF_FFFFL && z64.uncompressedSize >= 0L) {
                        uncompressedSize = z64.uncompressedSize
                    }
                    if (compressedSize == 0xFFFF_FFFFL && z64.compressedSize >= 0L) {
                        compressedSize = z64.compressedSize
                    }
                    if (localHeaderOffset == 0xFFFF_FFFFL && z64.localHeaderOffset >= 0L) {
                        localHeaderOffset = z64.localHeaderOffset
                    }
                }
            }

            val rawName = decodeRawZipEntryName(nameBytes, utf8Flag = (flags and 0x0800) != 0)
            val isDirectory = rawName.endsWith('/') || rawName.endsWith('\\')
            val sanitized = sanitizeZipEntryName(rawName, isDirectory) ?: continue
            entries.add(
                RawCentralEntry(
                    sanitizedName = sanitized,
                    isDirectory = isDirectory,
                    method = method,
                    dosTime = dosTime,
                    dosDate = dosDate,
                    crc32 = crc32,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                    localHeaderOffset = localHeaderOffset,
                )
            )
        }
        return entries
    }

    private data class Zip64ExtraValues(
        val uncompressedSize: Long,
        val compressedSize: Long,
        val localHeaderOffset: Long,
    )

    private fun parseZip64ExtraField(
        extra: ByteArray,
        needUncompressed: Boolean,
        needCompressed: Boolean,
        needOffset: Boolean,
    ): Zip64ExtraValues? {
        val buf = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset + 4 <= extra.size) {
            val headerId = buf.getShort(offset).toInt() and 0xFFFF
            val dataSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            offset += 4
            if (offset + dataSize > extra.size) break
            if (headerId == ZIP64_EXTRA_HEADER_ID) {
                var cursor = offset
                val end = offset + dataSize
                var uncomp = -1L
                var comp = -1L
                var localOff = -1L
                if (needUncompressed && cursor + 8 <= end) {
                    uncomp = buf.getLong(cursor)
                    cursor += 8
                }
                if (needCompressed && cursor + 8 <= end) {
                    comp = buf.getLong(cursor)
                    cursor += 8
                }
                if (needOffset && cursor + 8 <= end) {
                    localOff = buf.getLong(cursor)
                }
                return Zip64ExtraValues(uncomp, comp, localOff)
            }
            offset += dataSize
        }
        return null
    }

    private class BoundedRafInputStream(
        private val raf: RandomAccessFile,
        private var remaining: Long,
        private var appendDummyByte: Boolean,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining > 0L) {
                val b = raf.read()
                if (b >= 0) remaining--
                return b
            }
            if (appendDummyByte) {
                appendDummyByte = false
                return 0
            }
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining > 0L) {
                val toRead = minOf(len.toLong(), remaining).toInt()
                val n = raf.read(b, off, toRead)
                if (n > 0) remaining -= n
                return n
            }
            if (appendDummyByte) {
                appendDummyByte = false
                b[off] = 0
                return 1
            }
            return -1
        }
    }

    private class TempBackedZipFile(
        private val backingFile: File,
        charset: Charset,
    ) : ZipFile(backingFile, charset) {
        @Volatile
        private var armedForDelete: Boolean = false

        fun armDeleteOnClose() {
            armedForDelete = true
        }

        override fun close() {
            try {
                super.close()
            } finally {
                if (armedForDelete) runCatching { backingFile.delete() }
            }
        }
    }
}
