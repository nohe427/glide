package com.bumptech.glide.core

/** Loads a binary test fixture given its path relative to the repository root. */
internal expect fun loadRepoFixture(relativePath: String): ByteArray

/** Loads one of the 11 GIF test fixtures from `third_party/gif_decoder/src/test/resources/`. */
internal fun loadGifFixture(name: String): ByteArray =
    loadRepoFixture("third_party/gif_decoder/src/test/resources/$name")

/** Loads one of the image header test fixtures from `library/test/src/test/resources/`. */
internal fun loadHeaderFixture(name: String): ByteArray =
    loadRepoFixture("library/test/src/test/resources/$name")
