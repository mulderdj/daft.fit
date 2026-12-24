package fit.daft.domain

/** Loads a golden parity fixture from `kmp/test-fixtures/<name>`. */
expect fun loadFixtureText(name: String): String
