package fit.daft.domain.coach

/** Thrown when [SecretGuard.assertNoSecrets] rejects data that looks like a key, credential, or token. */
class SecretDetectedException(message: String) : IllegalArgumentException(message)

/**
 * Recursive secret/key scanner ported from `src/daft-protocol/device-sync.ts`
 * (`assertNoSecrets`). Protects AI notes, plan writes, and sync payloads.
 */
object SecretGuard {
    const val SYNC_MAX_DEPTH: Int = 16

    private val SECRET_KEY_NAME = Regex(
        """secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential""",
        RegexOption.IGNORE_CASE,
    )

    private val SECRET_VALUE = Regex(
        """(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})""",
        RegexOption.IGNORE_CASE,
    )

    fun assertNoSecrets(value: Any?, depth: Int = 0) {
        if (depth > SYNC_MAX_DEPTH) {
            throw IllegalArgumentException("Data nested too deeply")
        }
        when (value) {
            null -> Unit
            is String -> {
                if (SECRET_VALUE.containsMatchIn(value)) {
                    throw SecretDetectedException("Refused data that contains a private key")
                }
            }
            is List<*> -> {
                for (item in value) assertNoSecrets(item, depth + 1)
            }
            is Map<*, *> -> {
                for ((k, v) in value) {
                    val key = k?.toString() ?: ""
                    if (SECRET_KEY_NAME.containsMatchIn(key) || SECRET_VALUE.containsMatchIn(key)) {
                        throw SecretDetectedException("Refused data that contains a private key")
                    }
                    assertNoSecrets(v, depth + 1)
                }
            }
        }
    }

    fun isClean(value: Any?): Boolean = runCatching { assertNoSecrets(value) }.isSuccess
}
