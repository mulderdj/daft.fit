package fit.daft.fit

import java.io.File

private fun findFixtureFile(name: String): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    val dir = generateSequence(cwd) { it.parentFile }
        .map { File(it, "test-fixtures") }
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate kmp/test-fixtures/ starting from ${cwd.absolutePath}")
    val file = File(dir, name)
    require(file.isFile) { "Missing fixture: ${file.absolutePath}" }
    return file
}

actual fun loadFitFixtureBytes(name: String): ByteArray = findFixtureFile(name).readBytes()
actual fun loadFitFixtureText(name: String): String = findFixtureFile(name).readText(Charsets.UTF_8)
