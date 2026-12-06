package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlinx.coroutines.sync.Mutex

/**
 * Maintains a bounded, reference-counted map of per-key suspending [Mutex] locks so concurrent disk
 * cache writes for the same safe key serialize without blocking threads, while writes for distinct
 * keys proceed in parallel.
 *
 * Unused locks are evicted from the active map as soon as no coroutines hold or await them and
 * recycled through a bounded pool of up to 10 instances.
 */
public class CoreDiskCacheWriteLocker {
    private val poolLock = ReentrantLock()
    private val locks = HashMap<String, WriteLock>()
    private val writeLockPool = WriteLockPool()

    internal val activeLockCount: Int
        get() = poolLock.withLock { locks.size }

    internal val pooledLockCount: Int
        get() = poolLock.withLock { writeLockPool.size }

    /**
     * Suspends until exclusive write access for [safeKey] is acquired.
     *
     * Every successful call to [acquire] must be paired with a matching call to [release] (or use
     * [withWriteLock]). If the awaiting coroutine is cancelled before acquiring the lock, the
     * internal reference count is decremented cleanly without leaking the lock entry.
     */
    @Suppress("TooGenericExceptionCaught")
    public suspend fun acquire(safeKey: String) {
        val writeLock =
            poolLock.withLock {
                val existing = locks[safeKey]
                val target =
                    if (existing != null) {
                        existing
                    } else {
                        val obtained = writeLockPool.obtain()
                        locks[safeKey] = obtained
                        obtained
                    }
                target.interestedThreads++
                target
            }

        try {
            writeLock.mutex.lock()
        } catch (t: Throwable) {
            decrementWithoutUnlock(safeKey, writeLock)
            throw t
        }
    }

    /** Releases exclusive write access for [safeKey] previously acquired via [acquire]. */
    public fun release(safeKey: String) {
        var writeLock: WriteLock? = null
        var shouldOfferToPool = false
        poolLock.withLock {
            val existing =
                locks[safeKey]
                    ?: throw IllegalStateException(
                        "Cannot release a lock that is not held, safeKey: $safeKey"
                    )
            check(existing.interestedThreads >= 1) {
                "Cannot release a lock that is not held, safeKey: $safeKey, " +
                    "interestedThreads: ${existing.interestedThreads}"
            }
            existing.interestedThreads--
            if (existing.interestedThreads == 0) {
                val removed = locks.remove(safeKey)
                check(removed === existing) {
                    "Removed the wrong lock, expected to remove: $existing, " +
                        "but actually removed: $removed, safeKey: $safeKey"
                }
                shouldOfferToPool = true
            }
            writeLock = existing
        }

        val lockToRelease = checkNotNull(writeLock)
        lockToRelease.mutex.unlock()

        if (shouldOfferToPool) {
            poolLock.withLock { writeLockPool.offer(lockToRelease) }
        }
    }

    /**
     * Acquires the write lock for [safeKey], executes [block], and guarantees [release] is called
     * in a `finally` block.
     */
    public suspend inline fun <T> withWriteLock(safeKey: String, block: () -> T): T {
        acquire(safeKey)
        try {
            return block()
        } finally {
            release(safeKey)
        }
    }

    private fun decrementWithoutUnlock(safeKey: String, writeLock: WriteLock) {
        poolLock.withLock {
            writeLock.interestedThreads--
            if (writeLock.interestedThreads == 0) {
                val removed = locks.remove(safeKey)
                if (removed === writeLock && !writeLock.mutex.isLocked) {
                    writeLockPool.offer(writeLock)
                }
            }
        }
    }

    private class WriteLock {
        val mutex: Mutex = Mutex()
        var interestedThreads: Int = 0
    }

    private class WriteLockPool {
        private val pool = ArrayDeque<WriteLock>(MAX_POOL_SIZE)

        val size: Int
            get() = pool.size

        fun obtain(): WriteLock = pool.removeLastOrNull() ?: WriteLock()

        fun offer(writeLock: WriteLock) {
            if (pool.size < MAX_POOL_SIZE) {
                pool.addLast(writeLock)
            }
        }
    }

    private companion object {
        private const val MAX_POOL_SIZE = 10
    }
}
