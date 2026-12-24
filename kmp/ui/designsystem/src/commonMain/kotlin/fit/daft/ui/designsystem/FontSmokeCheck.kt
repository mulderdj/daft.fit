package fit.daft.ui.designsystem

import fit.daft.ui.designsystem.generated.resources.Res

/** Validates that all bundled TTF fonts are readable from Compose Resources with valid sfnt headers. */
object FontSmokeCheck {
    val BUNDLED_FONT_PATHS: List<String> = listOf(
        "font/barlow_condensed_500.ttf",
        "font/barlow_condensed_600.ttf",
        "font/barlow_condensed_700.ttf",
        "font/barlow_condensed_800.ttf",
        "font/jetbrains_mono_400.ttf",
        "font/jetbrains_mono_500.ttf",
        "font/jetbrains_mono_600.ttf",
        "font/lexend_deca_variable.ttf",
    )

    suspend fun readAllFonts(): List<Pair<String, ByteArray>> =
        BUNDLED_FONT_PATHS.map { path -> path to Res.readBytes(path) }

    suspend fun run(): SmokeCheckItem = runCatching {
        var totalBytes = 0
        for (path in BUNDLED_FONT_PATHS) {
            val bytes = Res.readBytes(path)
            require(bytes.size > 1024) { "Font $path unexpectedly small (${bytes.size} bytes)" }
            require(isValidSfntHeader(bytes)) { "Font $path has invalid sfnt header" }
            totalBytes += bytes.size
        }
        SmokeCheckItem(
            name = "Bundled TTF Fonts (Compose Resources)",
            passed = true,
            detail = "${BUNDLED_FONT_PATHS.size} fonts verified (${totalBytes / 1024} KiB)",
        )
    }.getOrElse { err ->
        SmokeCheckItem(
            name = "Bundled TTF Fonts (Compose Resources)",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }

    private fun isValidSfntHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // TrueType (0x00010000), OpenType CFF ('OTTO'), or Apple TrueType ('true')
        val isTtf = b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00
        val isOtto = b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code
        val isTrue = b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code
        return isTtf || isOtto || isTrue
    }
}
