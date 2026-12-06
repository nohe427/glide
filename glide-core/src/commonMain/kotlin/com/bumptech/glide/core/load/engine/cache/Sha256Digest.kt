package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.KeyDigest

/**
 * Synchronous SHA-256 digest implementing [KeyDigest] across all Kotlin Multiplatform targets.
 *
 * On JVM and Android this wraps `java.security.MessageDigest("SHA-256")`; on Apple it uses
 * CommonCrypto (`CC_SHA256`); on WasmJs it uses a synchronous pure-Kotlin FIPS 180-4
 * implementation.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public expect class Sha256Digest() : KeyDigest {
    override fun update(bytes: ByteArray, offset: Int, length: Int)

    override fun updateByte(b: Byte)

    override fun updateInt(v: Int)

    /** Finalizes the hash, returning the 32-byte SHA-256 digest and resetting this instance. */
    public fun digest(): ByteArray

    /** Resets the digest state for reuse. */
    public fun reset()
}
