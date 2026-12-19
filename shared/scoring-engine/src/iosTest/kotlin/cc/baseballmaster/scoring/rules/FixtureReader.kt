@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cc.baseballmaster.scoring.rules

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo

internal actual fun fixtureText(path: String): String {
    val root = NSProcessInfo.processInfo.environment["BM_FIXTURES"] as? String
        ?: error("BM_FIXTURES must point to contracts/fixtures")
    val data = NSFileManager.defaultManager.contentsAtPath("$root/$path") ?: error("Missing fixture $path")
    return requireNotNull(data.bytes).reinterpret<ByteVar>().readBytes(data.length.toInt()).decodeToString()
}
