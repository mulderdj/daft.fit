package fit.daft.sync.social

import fit.daft.protocol.Circles
import fit.daft.protocol.DeviceSync
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile

/** Written like the web app does: a field without a value is left out. */
internal val socialJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

/** One plain record in the rider's vault, parsed again only when it changed. */
internal class RiderCell<T>(
    private val storage: VaultKeyValue,
    private val key: String,
    private val serializer: KSerializer<T>,
    private val fallback: T,
) {
    @Volatile private var cache: Pair<String, T>? = null

    fun get(): T {
        val raw = storage.getItem(key) ?: return fallback
        cache?.let { if (it.first == raw) return it.second }
        val value = runCatching { socialJson.decodeFromString(serializer, raw) }.getOrDefault(fallback)
        cache = raw to value
        return value
    }

    fun set(value: T) {
        val raw = socialJson.encodeToString(serializer, value)
        DeviceSync.assertNoSecrets(raw)
        storage.setItem(key, raw)
        cache = raw to value
    }
}

/**
 * A list kept encrypted to the rider themselves, in as many pieces as needed (NIP-44 takes at most
 * 65,535 bytes). Without the rider's key it reads as empty.
 */
internal class SealedList<T>(
    private val storage: VaultKeyValue,
    private val key: String,
    item: KSerializer<T>,
    private val getPubkey: () -> String,
    private val getSecretKey: () -> ByteArray,
) {
    private class Cached<T>(val raw: String, val pubkey: String, val value: List<T>)

    private val serializer = ListSerializer(item)
    private val itemSerializer = item
    @Volatile private var cache: Cached<T>? = null

    private inline fun <R> withKey(block: (ByteArray) -> R): R {
        val sk = getSecretKey()
        return try {
            block(sk)
        } finally {
            sk.fill(0)
        }
    }

    fun get(): List<T> {
        val raw = storage.getItem(key) ?: return emptyList()
        val pk = getPubkey()
        cache?.let { if (it.raw == raw && it.pubkey == pk) return it.value }
        return runCatching {
            val pieces = if (raw.startsWith("[")) socialJson.decodeFromString<List<String>>(raw) else listOf(raw)
            withKey { sk -> pieces.flatMap { socialJson.decodeFromString(serializer, Circles.openForSelf(it, sk)) } }
        }.getOrNull()?.also { cache = Cached(raw, pk, it) }.orEmpty()
    }

    fun set(all: List<T>) {
        if (all == get() && storage.getItem(key) != null) return
        val pieces = ArrayList<MutableList<T>>().apply { add(ArrayList()) }
        var size = 0
        for (x in all) {
            val n = socialJson.encodeToString(itemSerializer, x).encodeToByteArray().size + 1
            if (size + n > PIECE_MAX_BYTES && pieces.last().isNotEmpty()) {
                pieces.add(ArrayList())
                size = 0
            }
            pieces.last().add(x)
            size += n
        }
        val sealed = withKey { sk -> pieces.map { Circles.sealForSelf(socialJson.encodeToString(serializer, it), sk) } }
        val raw = socialJson.encodeToString(ListSerializer(kotlinx.serialization.serializer<String>()), sealed)
        storage.setItem(key, raw)
        cache = Cached(raw, getPubkey(), all.toList())
    }

    private companion object {
        const val PIECE_MAX_BYTES = 60_000
    }
}
