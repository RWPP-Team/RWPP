package io.github.rwpp.game

import io.github.rwpp.mixin.mod.CompatibleModZipMixin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompatibleModZipOpenerTest {

    @Test
    fun `ZipFileReader mixin redirects zip open and stream helpers`() {
        val className = "com/corrodinggames/rts/gameFramework/utility/ZipFileReader"
        val classLoader = javaClass.classLoader
        val original = requireNotNull(classLoader.getResourceAsStream("$className.class")) {
            "named game-lib target $className is missing from the JVM test classpath"
        }.use { it.readBytes() }

        AsmRegistry.clear()
        try {
            AsmRegistry.register(CompatibleModZipMixin::class.java)
            val transformed = AsmProcessor().transform(className, original, classLoader)
            assertFalse(original.contentEquals(transformed), "ZipFileReader must be transformed")

            val node = ClassNode()
            ClassReader(transformed).accept(node, 0)

            val initMethod = node.methods.single {
                it.name == "<init>" && it.desc == "(Ljava/lang/String;Ljava/lang/String;)V"
            }
            assertTrue(
                initMethod.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                    it.owner == "io/github/rwpp/mixin/mod/CompatibleModZipMixin" &&
                        it.name == "openSourceZip"
                },
                "ZipFileReader.<init> must redirect ZipFile.<init>(String) to CompatibleModZipMixin.openSourceZip",
            )

            val streamMethod = node.methods.single {
                it.name == "openZipFileFromStream" &&
                    it.desc == "(Ljava/io/InputStream;Ljava/nio/charset/Charset;)Ljava/util/zip/ZipFile;"
            }
            assertTrue(
                streamMethod.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                    it.owner == "io/github/rwpp/mixin/mod/CompatibleModZipMixin" &&
                        it.name == "openStreamedZip"
                },
                "openZipFileFromStream must delegate to CompatibleModZipMixin.openStreamedZip",
            )

            val charsetMethod = node.methods.single {
                it.name == "openZipFileWithCharset" &&
                    it.desc == "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/util/zip/ZipFile;"
            }
            assertTrue(
                charsetMethod.instructions.toArray().filterIsInstance<MethodInsnNode>().any {
                    it.owner == "io/github/rwpp/mixin/mod/CompatibleModZipMixin" &&
                        it.name == "openZipWithCharset"
                },
                "openZipFileWithCharset must delegate to CompatibleModZipMixin.openZipWithCharset",
            )
        } finally {
            AsmRegistry.clear()
        }
    }

    @Test
    fun `standard utf8 mod zip opens on fast path without cache repack`() {
        val tempDir = Files.createTempDirectory("rwpp-zip-utf8-").toFile()
        val cacheDir = File(tempDir, "cache")
        try {
            val archive = File(tempDir, "clean.rwmod")
            ZipOutputStream(archive.outputStream(), StandardCharsets.UTF_8).use { zos ->
                zos.putNextEntry(ZipEntry("mod/mod-info.txt"))
                zos.write("[mod]\ntitle: Clean Mod\n".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            CompatibleModZipOpener.openZipFile(archive, cacheDirOverride = cacheDir).use { zip ->
                assertEquals(1, zip.size())
                val entry = assertNotNull(zip.getEntry("mod/mod-info.txt"))
                assertTrue(zip.getInputStream(entry).readBytes().decodeToString().contains("Clean Mod"))
            }
            val cacheFiles = File(cacheDir, "rwpp-zip-cache").listFiles().orEmpty()
            assertTrue(cacheFiles.isEmpty(), "UTF-8 clean archives should not trigger cache repacking")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `legacy non-utf8 bytes and restricted paths are sanitized cleanly without modifying source`() {
        val tempDir = Files.createTempDirectory("rwpp-zip-compat-").toFile()
        val cacheDir = File(tempDir, "cache")
        try {
            val archive = File(tempDir, "legacy.rwmod")
            // Build raw ZIP with:
            // 1. CP866 non-UTF-8 bytes (0x80, 0x91, 0x92 — matching VGR_1_2_1_9(1).rwmod)
            // 2. Leading slash + backslashes + ".." traversal + control character
            val cp866EntryName = "VGR/vehicles/KP".toByteArray(StandardCharsets.US_ASCII) +
                byteArrayOf(0x80.toByte()) +
                "-27/st2.ini".toByteArray(StandardCharsets.US_ASCII)
            val cp866ConejoName = "VGR/vehicles/".toByteArray(StandardCharsets.US_ASCII) +
                byteArrayOf(0x91.toByte()) +
                "onejo/unit.ini".toByteArray(StandardCharsets.US_ASCII)
            val restrictedPathName = "/../../VGR\\sub\\./dir/../unit\u0007.ini".toByteArray(StandardCharsets.US_ASCII)

            val rawZipBytes = buildRawZip(
                listOf(
                    RawEntrySpec("VGR/mod-info.txt".toByteArray(StandardCharsets.US_ASCII), "[mod]\ntitle: VGR\n".toByteArray(), deflated = false),
                    RawEntrySpec(cp866EntryName, "[core]\nname: kpa27\n".toByteArray(), deflated = true),
                    RawEntrySpec(cp866ConejoName, "[core]\nname: conejo\n".toByteArray(), deflated = true),
                    RawEntrySpec(restrictedPathName, "[core]\nname: sanitized\n".toByteArray(), deflated = false),
                ),
            )
            archive.writeBytes(rawZipBytes)
            val originalCopy = rawZipBytes.copyOf()

            CompatibleModZipOpener.openZipFile(archive, cacheDirOverride = cacheDir).use { zip ->
                val names = zip.entries().toList().map { it.name }
                assertEquals(4, names.size)
                assertTrue(names.all(CompatibleModZipOpener::isSafeCleanZipEntryName), "All names must be clean: $names")
                assertTrue("VGR/mod-info.txt" in names)
                assertTrue("VGR/sub/unit_.ini" in names, "Expected normalized path in $names")

                val st2Entry = assertNotNull(names.firstOrNull { it.endsWith("-27/st2.ini") })
                assertTrue(zip.getInputStream(zip.getEntry(st2Entry)).readBytes().decodeToString().contains("kpa27"))

                val conejoEntry = assertNotNull(names.firstOrNull { it.endsWith("onejo/unit.ini") })
                assertTrue(zip.getInputStream(zip.getEntry(conejoEntry)).readBytes().decodeToString().contains("conejo"))
            }

            // Source archive must remain byte-for-byte untouched.
            assertTrue(originalCopy.contentEquals(archive.readBytes()))

            // Streamed open must also handle the same non-UTF-8 / restricted archive.
            CompatibleModZipOpener.openZipFileFromStream(archive.inputStream()).use { streamed ->
                assertEquals(4, streamed.size())
                assertTrue(streamed.entries().toList().all { CompatibleModZipOpener.isSafeCleanZipEntryName(it.name) })
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `sanitizeZipEntryName normalizes slashes traversal and control chars`() {
        assertEquals("a/c.ini", CompatibleModZipOpener.sanitizeZipEntryName("/a/b/../c.ini", isDirectory = false))
        assertEquals("dir/sub/", CompatibleModZipOpener.sanitizeZipEntryName("\\dir\\sub\\", isDirectory = true))
        assertEquals("safe.ini", CompatibleModZipOpener.sanitizeZipEntryName("../../../safe.ini", isDirectory = false))
        assertEquals("a_b.ini", CompatibleModZipOpener.sanitizeZipEntryName("a\u0080b.ini", isDirectory = false))
        assertNull(CompatibleModZipOpener.sanitizeZipEntryName("/../../", isDirectory = true))
        assertNull(CompatibleModZipOpener.sanitizeZipEntryName(".", isDirectory = false))
    }

    @Test
    fun `decodeRawZipEntryName preserves GBK Chinese names without corrupting CP866 Latin words`() {
        if (Charset.isSupported("GB18030")) {
            val gbkBytes = "模组/单位.ini".toByteArray(Charset.forName("GB18030"))
            assertEquals("模组/单位.ini", CompatibleModZipOpener.decodeRawZipEntryName(gbkBytes, utf8Flag = false))
        }
        val conejoBytes = byteArrayOf(0x91.toByte()) + "onejo".toByteArray(StandardCharsets.US_ASCII)
        val decoded = CompatibleModZipOpener.decodeRawZipEntryName(conejoBytes, utf8Flag = false)
        assertTrue(decoded.endsWith("onejo"), "Single-byte CP866 prefix must not swallow Latin word: $decoded")
        assertTrue(CompatibleModZipOpener.isSafeCleanZipEntryName(decoded))
    }

    @Test
    fun `real downloads VGR rwmod loads cleanly when present`() {
        val vgr = File("C:\\Users\\12253\\Downloads\\VGR_1_2_1_9(1).rwmod")
        if (!vgr.isFile) return
        val cacheDir = Files.createTempDirectory("rwpp-vgr-cache-").toFile()
        try {
            CompatibleModZipOpener.openZipFile(vgr, cacheDirOverride = cacheDir).use { zip ->
                assertEquals(6023, zip.size())
                val entries = zip.entries().toList()
                assertTrue(entries.all { CompatibleModZipOpener.isSafeCleanZipEntryName(it.name) })
                val modInfo = assertNotNull(zip.getEntry("VGR_1_2_1_9/mod-info.txt"))
                assertTrue(zip.getInputStream(modInfo).readBytes().isNotEmpty())
                val st2 = assertNotNull(entries.firstOrNull { it.name.endsWith("-27/st2.ini") })
                assertTrue(zip.getInputStream(st2).readBytes().decodeToString().contains("KP"))
            }
            // Second open hits the disk cache immediately.
            CompatibleModZipOpener.openZipFile(vgr, cacheDirOverride = cacheDir).use { cached ->
                assertEquals(6023, cached.size())
            }
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    private data class RawEntrySpec(val nameBytes: ByteArray, val content: ByteArray, val deflated: Boolean)

    private fun buildRawZip(entries: List<RawEntrySpec>): ByteArray {
        val out = ByteArrayOutputStream()
        val cd = ByteArrayOutputStream()
        for (spec in entries) {
            val localOffset = out.size()
            val crc = CRC32().apply { update(spec.content) }.value
            val payload = if (spec.deflated) deflateRaw(spec.content) else spec.content
            val method = if (spec.deflated) 8 else 0

            val lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x04034b50)
                putShort(20)
                putShort(0) // No UTF-8 flag bit 11
                putShort(method.toShort())
                putShort(0)
                putShort(0)
                putInt(crc.toInt())
                putInt(payload.size)
                putInt(spec.content.size)
                putShort(spec.nameBytes.size.toShort())
                putShort(0)
            }.array()
            out.write(lfh)
            out.write(spec.nameBytes)
            out.write(payload)

            val cdh = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x02014b50)
                putShort(20)
                putShort(20)
                putShort(0) // No UTF-8 flag bit 11
                putShort(method.toShort())
                putShort(0)
                putShort(0)
                putInt(crc.toInt())
                putInt(payload.size)
                putInt(spec.content.size)
                putShort(spec.nameBytes.size.toShort())
                putShort(0)
                putShort(0)
                putShort(0)
                putShort(0)
                putInt(0)
                putInt(localOffset)
            }.array()
            cd.write(cdh)
            cd.write(spec.nameBytes)
        }
        val cdOffset = out.size()
        val cdBytes = cd.toByteArray()
        out.write(cdBytes)
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(entries.size.toShort())
            putShort(entries.size.toShort())
            putInt(cdBytes.size)
            putInt(cdOffset)
            putShort(0)
        }.array()
        out.write(eocd)
        return out.toByteArray()
    }

    private fun deflateRaw(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        return try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }
}
