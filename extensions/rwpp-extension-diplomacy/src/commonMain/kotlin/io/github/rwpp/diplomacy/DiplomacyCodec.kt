/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

/** Pure Kotlin wire format; no java.io so both JVM and Android targets can use it. */
internal object DiplomacyCodec {
    private const val MAX_OFFERS = 256
    private const val MAX_PACTS = 1_024
    private const val MAX_VASSALS = 64
    private const val MAX_NOTICES = 256
    private const val MAX_CHRONICLE = 64

    fun encodeRules(rules: DiplomacyRules): ByteArray = Writer().apply {
        writeBoolean(rules.alliancesEnabled)
        writeBoolean(rules.allianceDissolveEnabled)
        writeByte(rules.teamCap.mode.ordinal)
        writeByte(rules.teamCap.teamCount)
        writeShort(rules.teamCap.incomeNumerator)
        writeShort(rules.teamCap.incomeDenominator)
        writeShort(rules.vassalEconomyGapPercent)
        writeLong(rules.offerTtlTicks)
        writeBoolean(rules.blockPassage)
        writeByte(rules.warNoticeSeconds)
    }.bytes()

    fun decodeRules(bytes: ByteArray): DiplomacyRules = Reader(bytes).run {
        DiplomacyRules(
            alliancesEnabled = readBoolean(),
            allianceDissolveEnabled = readBoolean(),
            teamCap = TeamCapRule(
                mode = requireNotNull(TeamCapMode.entries.getOrNull(readUnsignedByte())) { "Unknown team cap mode" },
                teamCount = readUnsignedByte(),
                incomeNumerator = readUnsignedShort(),
                incomeDenominator = readUnsignedShort(),
            ),
            vassalEconomyGapPercent = readUnsignedShort(),
            offerTtlTicks = readLong(),
            blockPassage = readBoolean(),
            warNoticeSeconds = readUnsignedByte(),
        ).also { require(remaining() == 0) { "Trailing rule bytes" } }
    }

    fun encodeSnapshot(snapshot: DiplomacySnapshot): ByteArray = Writer().apply {
        writeLong(snapshot.revision)
        writeLong(snapshot.currentTick)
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
        writeShort(snapshot.warNotices.size)
        for (notice in snapshot.warNotices) {
            writeShort(notice.left)
            writeShort(notice.right)
            writeShort(notice.initiator)
            writeLong(notice.expiresAtTick)
        }
        writeShort(snapshot.focusTargets.size)
        for (focus in snapshot.focusTargets) {
            writeShort(focus.groupId)
            writeShort(focus.targetTeam)
            writeShort(focus.setter)
        }
        writeShort(snapshot.powerScores.size)
        for (score in snapshot.powerScores) {
            writeShort(score.teamId)
            writeInt(score.score)
        }
        writeShort(snapshot.hegemonTeams.size)
        for (team in snapshot.hegemonTeams) writeShort(team)
        writeShort(snapshot.chronicle.size)
        for (event in snapshot.chronicle) {
            writeLong(event.id)
            writeLong(event.tick)
            writeString(event.key)
            writeShort(event.actor)
            writeShort(event.target)
            writeInt(event.value)
        }
    }.bytes()

    fun decodeSnapshot(bytes: ByteArray): DiplomacySnapshot = Reader(bytes).run {
        val revision = readLong()
        val currentTick = readLong()
        val rules = decodeRules(readBytes())
        val players = List(readUnsignedShort().also { require(it <= 64) }) { readShort().toInt() }
        val pacts = List(readUnsignedShort().also { require(it <= MAX_PACTS) }) {
            PactChange(readShort().toInt(), readShort().toInt(), requireNotNull(PactLevel.entries.getOrNull(readUnsignedByte())))
        }
        val offers = List(readUnsignedShort().also { require(it <= MAX_OFFERS) }) { readOffer() }
        val vassalages = List(readUnsignedShort().also { require(it <= MAX_VASSALS) }) {
            Vassalage(readShort().toInt(), readShort().toInt(), readUnsignedByte(), readBoolean())
        }
        val frozen = List(readUnsignedShort().also { require(it <= 64) }) { readShort().toInt() }.toSet()
        val capabilities = DiplomacyCapabilities(readBoolean(), readBoolean(), readBoolean(), readBoolean())
        val warNotices = List(readUnsignedShort().also { require(it <= MAX_NOTICES) }) {
            WarNotice(readShort().toInt(), readShort().toInt(), readShort().toInt(), readLong())
        }
        val focusTargets = List(readUnsignedShort().also { require(it <= 64) }) {
            AllianceFocus(readShort().toInt(), readShort().toInt(), readShort().toInt())
        }
        val powerScores = List(readUnsignedShort().also { require(it <= 64) }) {
            PowerScore(readShort().toInt(), readInt())
        }
        val hegemonTeams = List(readUnsignedShort().also { require(it <= 64) }) { readShort().toInt() }.toSet()
        val chronicle = List(readUnsignedShort().also { require(it <= MAX_CHRONICLE) }) {
            ChronicleEvent(readLong(), readLong(), readString(), readShort().toInt(), readShort().toInt(), readInt())
        }
        DiplomacySnapshot(
            revision = revision,
            currentTick = currentTick,
            rules = rules,
            players = players,
            pacts = pacts,
            offers = offers,
            vassalages = vassalages,
            frozenTeams = frozen,
            capabilities = capabilities,
            warNotices = warNotices,
            focusTargets = focusTargets,
            powerScores = powerScores,
            hegemonTeams = hegemonTeams,
            chronicle = chronicle,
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
        val op = requireNotNull(DiplomacyOp.entries.getOrNull(readUnsignedByte())) { "Unknown diplomacy op" }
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
        val kind = requireNotNull(OfferKind.entries.getOrNull(readUnsignedByte())) { "Unknown offer kind" }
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

        fun writeString(value: String) = writeBytes(value.encodeToByteArray())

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

        fun readString(): String = readBytes().decodeToString()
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
    SEND_CREDITS_PERCENT,
    SET_FOCUS_TARGET,
    TRANSFER_AREA_DIRECT,
    HANDOVER_NEW_AI,
}

internal data class DiplomacyRequest(
    val op: DiplomacyOp,
    val actor: Int,
    val target: Int,
    val amount: Int,
    val offerId: Long,
    val rect: WorldRect?,
)
