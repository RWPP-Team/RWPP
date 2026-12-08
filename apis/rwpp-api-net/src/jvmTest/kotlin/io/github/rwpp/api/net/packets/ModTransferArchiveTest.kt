package io.github.rwpp.api.net.packets

import io.github.rwpp.api.util.zipFolderToByte
import java.util.zip.ZipInputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ModTransferArchiveTest {
    @Test
    fun bothFolderAndPackagedModsKeepAssetsAndExcludeMapsInAoiRooms() {
        val root = createTempDirectory().toFile()
        try {
            val mod = root.resolve("fixture").apply { mkdir() }
            val assets = mapOf(
                "mod-info.txt" to "[mod]\ntitle: Test mod",
                "units/tank.ini" to "[core]\nname: testTank",
                "maps/tileset.tsx" to "<tileset/>",
            )
            val maps = mapOf(
                "maps/hidden.TMX" to "<map><objectgroup name=\"triggers\"/></map>",
                "maps/state.rwsave" to "save data",
            )
            val allFiles = assets + maps
            for ((path, content) in allFiles) {
                mod.resolve(path).apply { parentFile.mkdirs() }.writeText(content)
            }
            val fullArchive = mod.zipFolderToByte()
            val packagedMod = root.resolve("fixture.rwmod").apply { writeBytes(fullArchive) }

            for (source in listOf(mod, packagedMod)) {
                assertEquals(allFiles, readEntries(modArchiveForTransfer(source, separateTerrain = false)))
                assertEquals(assets, readEntries(modArchiveForTransfer(source, separateTerrain = true)))
            }
            assertContentEquals(fullArchive, packagedMod.readBytes())
            assertContentEquals(fullArchive, modArchiveForTransfer(packagedMod, separateTerrain = false))

            maps.keys.forEach { mod.resolve(it).delete() }
            val assetsOnly = mod.zipFolderToByte()
            packagedMod.writeBytes(assetsOnly)
            assertContentEquals(assetsOnly, modArchiveForTransfer(packagedMod, separateTerrain = true))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun readEntries(archive: ByteArray): Map<String, String> =
        ZipInputStream(archive.inputStream()).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) put(entry.name, zip.readBytes().decodeToString())
                    zip.closeEntry()
                }
            }
        }
}
