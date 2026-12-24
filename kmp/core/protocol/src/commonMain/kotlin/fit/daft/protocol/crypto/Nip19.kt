package fit.daft.protocol.crypto

import fit.daft.protocol.ProtocolValidation

sealed interface Nip19Entity {
    data class NPub(val pubkeyHex: String) : Nip19Entity
    data class NSec(val secretKey: ByteArray) : Nip19Entity
    data class Note(val eventIdHex: String) : Nip19Entity
    data class NProfile(val pubkeyHex: String, val relays: List<String> = emptyList()) : Nip19Entity
    data class NEvent(
        val idHex: String,
        val relays: List<String> = emptyList(),
        val authorHex: String? = null,
        val kind: Int? = null,
    ) : Nip19Entity
    data class NAddr(
        val identifier: String,
        val pubkeyHex: String,
        val kind: Int,
        val relays: List<String> = emptyList(),
    ) : Nip19Entity
}

/**
 * Pure-Kotlin NIP-19 Bech32 entity encoder/decoder (`npub`, `nsec`, `note`, `nprofile`, `nevent`, `naddr`).
 */
object Nip19 {
    private const val BECH32_MAX_LEN = 5000

    fun npubEncode(pubkeyHex: String): String {
        val hex = pubkeyHex.lowercase()
        require(ProtocolValidation.isPubkeyHex(hex)) { "Invalid hex pubkey" }
        return ByteEncoding.bech32Encode("npub", ByteEncoding.hexToBytes(hex), BECH32_MAX_LEN)
    }

    fun nsecEncode(secretKey: ByteArray): String {
        require(secretKey.size == 32) { "Expected 32-byte secret key" }
        return ByteEncoding.bech32Encode("nsec", secretKey, BECH32_MAX_LEN)
    }

    fun noteEncode(eventIdHex: String): String {
        val hex = eventIdHex.lowercase()
        require(ProtocolValidation.isSha256Hex(hex)) { "Invalid hex event id" }
        return ByteEncoding.bech32Encode("note", ByteEncoding.hexToBytes(hex), BECH32_MAX_LEN)
    }

    fun nprofileEncode(pubkeyHex: String, relays: List<String> = emptyList()): String {
        val hex = pubkeyHex.lowercase()
        require(ProtocolValidation.isPubkeyHex(hex)) { "Invalid hex pubkey" }
        val tlv = ArrayList<Byte>()
        writeTlv(tlv, 0, ByteEncoding.hexToBytes(hex))
        for (r in relays) writeTlv(tlv, 1, r.encodeToByteArray())
        return ByteEncoding.bech32Encode("nprofile", tlv.toByteArray(), BECH32_MAX_LEN)
    }

    fun neventEncode(
        idHex: String,
        relays: List<String> = emptyList(),
        authorHex: String? = null,
        kind: Int? = null,
    ): String {
        val hex = idHex.lowercase()
        require(ProtocolValidation.isSha256Hex(hex)) { "Invalid hex event id" }
        val tlv = ArrayList<Byte>()
        writeTlv(tlv, 0, ByteEncoding.hexToBytes(hex))
        for (r in relays) writeTlv(tlv, 1, r.encodeToByteArray())
        if (authorHex != null) {
            val a = authorHex.lowercase()
            require(ProtocolValidation.isPubkeyHex(a)) { "Invalid author hex pubkey" }
            writeTlv(tlv, 2, ByteEncoding.hexToBytes(a))
        }
        if (kind != null) writeTlv(tlv, 3, intToBe4(kind))
        return ByteEncoding.bech32Encode("nevent", tlv.toByteArray(), BECH32_MAX_LEN)
    }

    fun naddrEncode(identifier: String, pubkeyHex: String, kind: Int, relays: List<String> = emptyList()): String {
        val hex = pubkeyHex.lowercase()
        require(ProtocolValidation.isPubkeyHex(hex)) { "Invalid author hex pubkey" }
        val tlv = ArrayList<Byte>()
        writeTlv(tlv, 0, identifier.encodeToByteArray())
        for (r in relays) writeTlv(tlv, 1, r.encodeToByteArray())
        writeTlv(tlv, 2, ByteEncoding.hexToBytes(hex))
        writeTlv(tlv, 3, intToBe4(kind))
        return ByteEncoding.bech32Encode("naddr", tlv.toByteArray(), BECH32_MAX_LEN)
    }

    fun decode(encoded: String): Nip19Entity {
        val clean = encoded.trim().removePrefix("nostr:")
        val dec = ByteEncoding.bech32Decode(clean, BECH32_MAX_LEN)
        return when (dec.hrp) {
            "npub" -> {
                require(dec.data.size == 32) { "Invalid npub payload length" }
                Nip19Entity.NPub(ByteEncoding.bytesToHex(dec.data))
            }
            "nsec" -> {
                require(dec.data.size == 32) { "Invalid nsec payload length" }
                Nip19Entity.NSec(dec.data)
            }
            "note" -> {
                require(dec.data.size == 32) { "Invalid note payload length" }
                Nip19Entity.Note(ByteEncoding.bytesToHex(dec.data))
            }
            "nprofile" -> {
                val tlv = parseTlv(dec.data)
                val pk = tlv[0]?.firstOrNull() ?: error("Missing pubkey TLV in nprofile")
                require(pk.size == 32) { "Invalid pubkey length in nprofile" }
                val relays = tlv[1].orEmpty().map { it.decodeToString() }
                Nip19Entity.NProfile(ByteEncoding.bytesToHex(pk), relays)
            }
            "nevent" -> {
                val tlv = parseTlv(dec.data)
                val id = tlv[0]?.firstOrNull() ?: error("Missing id TLV in nevent")
                require(id.size == 32) { "Invalid id length in nevent" }
                val relays = tlv[1].orEmpty().map { it.decodeToString() }
                val author = tlv[2]?.firstOrNull()?.also { require(it.size == 32) }?.let { ByteEncoding.bytesToHex(it) }
                val kind = tlv[3]?.firstOrNull()?.also { require(it.size == 4) }?.let { be4ToInt(it) }
                Nip19Entity.NEvent(ByteEncoding.bytesToHex(id), relays, author, kind)
            }
            "naddr" -> {
                val tlv = parseTlv(dec.data)
                val idBytes = tlv[0]?.firstOrNull() ?: error("Missing identifier TLV in naddr")
                val relays = tlv[1].orEmpty().map { it.decodeToString() }
                val pk = tlv[2]?.firstOrNull() ?: error("Missing author TLV in naddr")
                require(pk.size == 32) { "Invalid author length in naddr" }
                val kindBytes = tlv[3]?.firstOrNull() ?: error("Missing kind TLV in naddr")
                require(kindBytes.size == 4) { "Invalid kind length in naddr" }
                Nip19Entity.NAddr(idBytes.decodeToString(), ByteEncoding.bytesToHex(pk), be4ToInt(kindBytes), relays)
            }
            else -> throw IllegalArgumentException("Unsupported NIP-19 prefix: ${dec.hrp}")
        }
    }

    private fun writeTlv(out: MutableList<Byte>, type: Int, value: ByteArray) {
        require(value.size <= 255) { "TLV value too long: ${value.size}" }
        out.add(type.toByte())
        out.add(value.size.toByte())
        for (b in value) out.add(b)
    }

    private fun parseTlv(data: ByteArray): Map<Int, List<ByteArray>> {
        val map = LinkedHashMap<Int, MutableList<ByteArray>>()
        var i = 0
        while (i < data.size) {
            require(i + 2 <= data.size) { "Truncated TLV entry" }
            val type = data[i].toInt() and 0xFF
            val len = data[i + 1].toInt() and 0xFF
            i += 2
            require(i + len <= data.size) { "Truncated TLV value" }
            map.getOrPut(type) { mutableListOf() }.add(data.copyOfRange(i, i + len))
            i += len
        }
        return map
    }

    private fun intToBe4(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun be4ToInt(b: ByteArray): Int =
        ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)
}
