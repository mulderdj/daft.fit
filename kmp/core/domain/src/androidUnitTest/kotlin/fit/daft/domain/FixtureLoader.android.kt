package fit.daft.domain

import java.io.File

actual fun loadFixtureText(name: String): String {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val dir = generateSequence(cwd) { it.parentFile }
        .map { File(it, "test-fixtures") }
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate kmp/test-fixtures/ starting from ${cwd.absolutePath}")
    val file = File(dir, name)
    require(file.isFile) { "Missing fixture: ${file.absolutePath}" }
    return file.readText(Charsets.UTF_8)
}
