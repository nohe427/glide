package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.KeyDigest

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class Sha256Digest actual constructor() : KeyDigest {
    private val delegate = PureKotlinSha256Digest()

    actual override fun update(bytes: ByteArray, offset: Int, length: Int) {
        delegate.update(bytes, offset, length)
    }

    actual override fun updateByte(b: Byte) {
        delegate.updateByte(b)
    }

    actual override fun updateInt(v: Int) {
        delegate.updateInt(v)
    }

    public actual fun digest(): ByteArray = delegate.digest()

    public actual fun reset() {
        delegate.reset()
    }
}
