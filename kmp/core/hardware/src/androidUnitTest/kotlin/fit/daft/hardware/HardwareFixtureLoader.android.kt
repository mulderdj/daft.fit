package fit.daft.hardware

import java.io.File

actual fun loadHardwareFixtureText(fileName: String): String {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val dir = generateSequence(cwd) { it.parentFile }
        .map { File(it, "test-fixtures") }
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate kmp/test-fixtures/ starting from $cwd")
    return File(dir, fileName).readText(Charsets.UTF_8)
}
