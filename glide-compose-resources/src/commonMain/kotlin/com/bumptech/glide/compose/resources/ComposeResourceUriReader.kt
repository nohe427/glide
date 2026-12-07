package com.bumptech.glide.compose.resources

internal fun interface ComposeResourceUriReader {
    suspend fun readUriBytes(uri: String): ByteArray
}

internal expect fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader
