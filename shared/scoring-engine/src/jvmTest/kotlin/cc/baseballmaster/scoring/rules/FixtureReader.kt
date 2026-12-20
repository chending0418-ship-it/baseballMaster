package cc.baseballmaster.scoring.rules

import java.io.File

internal actual fun fixtureText(path: String): String =
    File(System.getenv("BM_FIXTURES") ?: "../../contracts/fixtures", path).readText(Charsets.UTF_8)
