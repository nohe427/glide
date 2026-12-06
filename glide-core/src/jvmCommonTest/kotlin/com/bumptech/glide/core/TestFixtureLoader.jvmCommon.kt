package com.bumptech.glide.core

import java.io.File

internal actual fun loadRepoFixture(relativePath: String): ByteArray {
    var dir: File? = File(".").canonicalFile
    while (dir != null) {
        val candidate = File(dir, relativePath)
        if (candidate.isFile) {
            return candidate.readBytes()
        }
        dir = dir.parentFile
    }
    error("Test fixture not found: $relativePath (cwd=${File(".").canonicalPath})")
}
