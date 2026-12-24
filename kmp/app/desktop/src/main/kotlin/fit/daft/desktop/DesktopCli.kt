package fit.daft.desktop

import java.io.File

/** Parsed command line: `--smoke`, `daftfit://` links (preview only) and activity/workout files. */
data class DesktopLaunch(
    val smoke: Boolean = false,
    val deepLinks: List<String> = emptyList(),
    val files: List<File> = emptyList(),
    val ignored: List<String> = emptyList(),
)

object DesktopCli {
    private val FILE_EXT = setOf("fit", "gpx", "tcx", "zwo", "erg", "mrc")

    fun parse(args: Array<String>): DesktopLaunch {
        var smoke = false
        val links = ArrayList<String>()
        val files = ArrayList<File>()
        val ignored = ArrayList<String>()
        for (arg in args) {
            when {
                arg == "--smoke" -> smoke = true
                arg.startsWith("daftfit://", ignoreCase = true) || arg.startsWith("daftfit:", ignoreCase = true) -> links += arg
                isSupportedFile(arg) -> {
                    val f = File(arg)
                    if (f.isFile) files += f else ignored += arg
                }
                else -> ignored += arg
            }
        }
        return DesktopLaunch(smoke, links, files, ignored)
    }

    fun isSupportedFile(path: String): Boolean {
        val n = path.lowercase()
        return n.substringAfterLast('.', "") in FILE_EXT || n.endsWith(".fit.gz")
    }
}
