/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

/** Pure Kotlin wire format; no java.io so both JVM and Android targets can use it. */
internal object DiplomacyCodec {
    private const val MAX_OFFERS = 256
    private const val MAX_PACTS = 1_024
    private const val MAX_VASSALS = 64

    fun encodeRules(rules: DiplomacyRules): ByteArray = Writer().apply {
        writeBoolean(rules.alliancesEnabled)
        writeBoolean(rules.allianceDissolveEnabled)
        writeByte(rules.teamCap.mode.ordinal)
        writeByte(rules.teamCap.teamCount)
        writeShort(rules.teamCap.incomeNumerator)
        writeShort(rules.teamCap.incomeDenominator)
        writeShort(rules.vassalEconomyGapPercent)
        writeLong(rules.offerTtlTicks)
    }.bytes()

    fun decodeRules(bytes: ByteArray): DiplomacyRules = Reader(bytes).run {
        DiplomacyRules(
            alliancesEnabled = readBoolean(),
            allianceDissolveEnabled = readBoolean(),
            teamCap = TeamCapRule(
                mode = requireNotNull(TeamCapMode.entries.getOrNull(readUnsignedByte().toInt())) { "Unknown team cap mode" },
                teamCount = readUnsignedByte().toInt(),
                incomeNumerator = readUnsignedShort().toInt(),
                incomeDenominator = readUnsignedShort().toInt(),
            ),
            vassalEconomyGapPercent = readUnsignedShort().toInt(),
            offerTtlTicks = readLong(),
        ).also { require(remaining() == 0) { "Trailing rule bytes" } }
    }

    fun encodeSnapshot(snapshot: DiplomacySnapshot): ByteArray = Writer().apply {
        writeLong(snapshot.revision)
        writeBytes(encodeRules(snapshot.rules))
        writeShort(snapshot.players.size)
        for (team in snapshot.players) writeShort(team)
        writeShort(snapshot.pacts.size)
        for (pact in snapshot.pacts) {
            writeShort(pact.left)
            writeShort(pact.right)
            writeByte(pact.level.ordinal)
        }
        writeShort(snapshot.offers.size)
        for (offer in snapshot.offers) writeOffer(offer)
        writeShort(snapshot.vassalages.size)
        for (vassal in snapshot.vassalages) {
            writeShort(vassal.lord)
            writeShort(vassal.vassal)
            writeByte(vassal.economySharePercent)
            writeBoolean(vassal.frozen)
        }
        writeShort(snapshot.frozenTeams.size)
        for (team in snapshot.frozenTeams) writeShort(team)
        writeBoolean(snapshot.capabilities.canPropose)
        writeBoolean(snapshot.capabilities.canDeclareWar)
        writeBoolean(snapshot.capabilities.canTransferEconomy)
        writeBoolean(snapshot.capabilities.canRequestVassal)
    }.bytes()

    fun decodeSnapshot(bytes: ByteArray): DiplomacySnapshot = Reader(bytes).run {
        val revision = readLong()
        val rules = decodeRules(readBytes())
        val players = List(readUnsignedShort().toInt().also { require(it <= 64) }) { readShort().toInt() }
        val pacts = List(readUnsignedShort().toInt().also { require(it <= MAX_PACTS) }) {
            PactChange(readShort().toInt(), readShort().toInt(), requireNotNull(PactLevel.entries.getOrNull(readUnsignedByte().toInt())))
        }
        val offers = List(readUnsignedShort().toInt().also { require(it <= MAX_OFFERS) }) { readOffer() }
        val vassalages = List(readUnsignedShort().toInt().also { require(it <= MAX_VASSALS) }) {
            Vassalage(readShort().toInt(), readShort().toInt(), readUnsignedByte().toInt(), readBoolean())
        }
        val frozen = List(readUnsignedShort().toInt()) { readShort().toInt() }.toSet()
        DiplomacySnapshot(
            revision = revision,
            rules = rules,
            players = players,
            pacts = pacts,
            offers = offers,
            vassalages = vassalages,
            frozenTeams = frozen,
            capabilities = DiplomacyCapabilities(readBoolean(), readBoolean(), readBoolean(), readBoolean()),
        ).also { require(remaining() == 0) { "Trailing snapshot bytes" } }
    }

    /** Client request. [actor] is never trusted; the host replaces it with the connection's team. */
    fun encodeRequest(request: DiplomacyRequest): ByteArray = Writer().apply {
        writeByte(request.op.ordinal)
        writeShort(request.actor)
        writeShort(request.target)
        writeInt(request.amount)
        writeLong(request.offerId)
        val rect = request.rect
        writeBoolean(rect != null)
        if (rect != null) {
            writeFloat(rect.left); writeFloat(rect.top); writeFloat(rect.right); writeFloat(rect.bottom)
        }
    }.bytes()

    fun decodeRequest(bytes: ByteArray): DiplomacyRequest = Reader(bytes).run {
        val op = requireNotNull(DiplomacyOp.entries.getOrNull(readUnsignedByte().toInt())) { "Unknown diplomacy op" }
        val actor = readShort().toInt()
        val target = readShort().toInt()
        val amount = readInt()
        val offerId = readLong()
        val rect = if (readBoolean()) WorldRect(readFloat(), readFloat(), readFloat(), readFloat()) else null
        require(remaining() == 0) { "Trailing request bytes" }
        DiplomacyRequest(op, actor, target, amount, offerId, rect)
    }

    private fun Writer.writeOffer(offer: Offer) {
        writeLong(offer.id)
        writeShort(offer.from)
        writeShort(offer.to)
        writeByte(offer.kind.ordinal)
        writeInt(offer.amount)
        writeLong(offer.createdAtTick)
        writeLong(offer.expiresAtTick)
        val rect = offer.rect
        writeBoolean(rect != null)
        if (rect != null) {
            writeFloat(rect.left); writeFloat(rect.top); writeFloat(rect.right); writeFloat(rect.bottom)
        }
    }

    private fun Reader.readOffer(): Offer {
        val id = readLong()
        val from = readShort().toInt()
        val to = readShort().toInt()
        val kind = requireNotNull(OfferKind.entries.getOrNull(readUnsignedByte().toInt())) { "Unknown offer kind" }
        val amount = readInt()
        val created = readLong()
        val expires = readLong()
        val rect = if (readBoolean()) WorldRect(readFloat(), readFloat(), readFloat(), readFloat()) else null
        return Offer(id, from, to, kind, amount, created, expires, rect)
    }

    private class Writer {
        private var buffer = ByteArray(64)
        private var size = 0

        private fun ensure(extra: Int) {
            if (size + extra <= buffer.size) return
            var next = buffer.size * 2
            while (next < size + extra) next *= 2
            buffer = buffer.copyOf(next)
        }

        fun writeByte(value: Int) = writeByte(value.toByte())
        fun writeByte(value: Byte) {
            ensure(1); buffer[size++] = value
        }

        fun writeBoolean(value: Boolean) = writeByte(if (value) 1 else 0)
        fun writeShort(value: Int) {
            ensure(2)
            buffer[size++] = (value ushr 8).toByte()
            buffer[size++] = value.toByte()
        }

        fun writeInt(value: Int) {
            ensure(4)
            for (shift in intArrayOf(24, 16, 8, 0)) buffer[size++] = (value ushr shift).toByte()
        }

        fun writeLong(value: Long) {
            ensure(8)
            for (shift in intArrayOf(56, 48, 40, 32, 24, 16, 8, 0)) buffer[size++] = (value ushr shift).toByte()
        }

        fun writeFloat(value: Float) = writeInt(value.toRawBits())

        fun writeBytes(value: ByteArray) {
            writeShort(value.size)
            ensure(value.size)
            value.copyInto(buffer, size)
            size += value.size
        }

        fun bytes(): ByteArray = buffer.copyOf(size)
    }

    private class Reader(private val bytes: ByteArray) {
        private var position = 0

        fun remaining(): Int = bytes.size - position
        private fun need(count: Int) {
            require(count >= 0 && remaining() >= count) { "Truncated diplomacy payload" }
        }

        fun readUnsignedByte(): Int {
            need(1); return bytes[position++].toInt() and 0xFF
        }

        fun readBoolean(): Boolean = readUnsignedByte() != 0
        fun readShort(): Short {
            need(2)
            val value = ((bytes[position].toInt() and 0xFF) shl 8) or (bytes[position + 1].toInt() and 0xFF)
            position += 2
            return value.toShort()
        }

        fun readUnsignedShort(): Int = readShort().toInt() and 0xFFFF
        fun readInt(): Int {
            need(4)
            var value = 0
            repeat(4) { value = (value shl 8) or (bytes[position++].toInt() and 0xFF) }
            return value
        }

        fun readLong(): Long {
            need(8)
            var value = 0L
            repeat(8) { value = (value shl 8) or (bytes[position++].toLong() and 0xFF) }
            return value
        }

        fun readFloat(): Float = Float.fromBits(readInt())
        fun readBytes(): ByteArray {
            val count = readUnsignedShort()
            need(count)
            return bytes.copyOfRange(position, position + count).also { position += count }
        }
    }
}

internal enum class DiplomacyOp {
    PROPOSE_ALLIANCE,
    PROPOSE_NON_AGGRESSION,
    PROPOSE_VASSALAGE,
    PROPOSE_ECONOMY,
    PROPOSE_SHARED_CONTROL,
    PROPOSE_AREA_TRANSFER,
    ACCEPT,
    REJECT,
    DECLARE_WAR,
    SET_FROZEN,
    PAY_VASSAL_SHARE,
    SET_RULES,
    /** Client reports the bounding rectangle of its own current selection. */
    REPORT_SELECTION,
    /** Client asks for a fresh snapshot and territory grid after it attaches. */
    REQUEST_SYNC,
    SELECT_UNIT,
}

internal data class DiplomacyRequest(
    val op: DiplomacyOp,
    val actor: Int,
    val target: Int,
    val amount: Int,
    val offerId: Long,
    val rect: WorldRect?,
)
