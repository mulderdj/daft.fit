package fit.daft.ai.coach

/**
 * Platform SHA-256 hex digest helper so `:core:ai` stays strictly free of
 * `:core:protocol` and BouncyCastle dependencies.
 */
expect fun aiSha256Hex(data: ByteArray): String
