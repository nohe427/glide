package com.bumptech.glide.core

import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo

internal actual fun loadRepoFixture(relativePath: String): ByteArray {
    val startDirs = buildList {
        val currentDir = NSFileManager.defaultManager.currentDirectoryPath
        if (currentDir.isNotEmpty()) {
            add(currentDir.toPath())
        }
        val executable = NSProcessInfo.processInfo.arguments.firstOrNull() as? String
        if (!executable.isNullOrEmpty()) {
            executable.toPath().parent?.let(::add)
        }
    }
    for (startDir in startDirs) {
        var dir: Path? = startDir
        while (dir != null) {
            val candidate = dir / relativePath
            if (FileSystem.SYSTEM.exists(candidate)) {
                return FileSystem.SYSTEM.read(candidate) { readByteArray() }
            }
            dir = dir.parent
        }
    }
    error("Test fixture not found: $relativePath (searched from $startDirs)")
}
