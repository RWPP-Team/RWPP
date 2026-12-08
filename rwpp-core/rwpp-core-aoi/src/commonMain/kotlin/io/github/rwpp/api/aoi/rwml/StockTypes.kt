/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.game.units.UnitType
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.IdentityHashMap

/** The two simulations use the same native type names and the same checked mod catalog. */
object StockTypes {
    internal data class ModDefinition(val id: String, val checksum: Int)
    internal class ModCatalog(
        val byId: Map<String, CustomUnitMetadata>,
        val byType: Map<CustomUnitMetadata, ModDefinition>,
        val digest: ByteArray,
    ) {
        fun definition(type: CustomUnitMetadata) = byType[type]?.takeIf { it.checksum == type.checksum }
    }

    @Volatile internal var agreedMods: ModCatalog? = null

    fun supported(type: UnitTypeInterface?) = type is UnitType ||
        (type is CustomUnitMetadata && (type.mod == null || agreedMods?.byType?.containsKey(type) == true))

    fun wireName(type: UnitTypeInterface): String = when {
        type !is CustomUnitMetadata -> type.internalName
        type.mod == null -> "@stock/" + type.internalName
        else -> checkNotNull(agreedMods?.byType?.get(type)) { "Unverified unit definition: ${type.internalName}" }.id
    }

    fun definitions(): Map<String, UnitTypeInterface> = (
        UnitType.values().toList() + CustomUnitMetadata.activeCustomUnits.filterIsInstance<CustomUnitMetadata>()
            .filter { it.mod == null }
        ).associateBy(::wireName) + agreedMods?.byId.orEmpty()

    internal fun currentMods() = CustomUnitMetadata.activeCustomUnits
        .filterIsInstance<CustomUnitMetadata>().filter { it.mod != null }

    internal fun catalog(types: List<CustomUnitMetadata>): ModCatalog? {
        if (types.isEmpty()) return null
        val byId = LinkedHashMap<String, CustomUnitMetadata>()
        val byType = IdentityHashMap<CustomUnitMetadata, ModDefinition>(types.size)
        for (type in types) {
            val id = modWireId(type.internalName, type.checksum)
            require(byId.put(id, type) == null) { "Duplicate mod unit definition: ${type.internalName}" }
            byType[type] = ModDefinition(id, type.checksum)
        }
        return ModCatalog(byId, byType, modCatalogDigest(byId.keys))
    }
}

internal fun modWireId(name: String, checksum: Int): String = "@mod/${checksum.toUInt().toString(16)}/$name".also {
    require(name.isNotBlank() && it.length <= 128) { "Invalid mod unit name: $name" }
}

internal fun modCatalogDigest(types: Collection<String>): ByteArray {
    val encoded = ByteArrayOutputStream()
    DataOutputStream(encoded).use { output -> types.sorted().forEach(output::writeUTF) }
    return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray())
}
