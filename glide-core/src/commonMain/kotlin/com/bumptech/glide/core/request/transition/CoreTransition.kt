package com.bumptech.glide.core.request.transition

import com.bumptech.glide.core.load.CoreDataSource

/**
 * Platform-neutral transition strategy that animates or applies a loaded resource [current] into a
 * platform-specific display [adapter], decoupled from Android's `View` and `Drawable`.
 *
 * @param R The type of resource whose entrance will be transitioned.
 * @param A The platform-specific target/view adapter type.
 */
public fun interface CoreTransition<R, A> {
    /**
     * Transitions from the adapter's current state to [current].
     *
     * @param current The newly loaded resource.
     * @param adapter Platform-specific display adapter.
     * @return `true` if this transition applied [current] onto [adapter] itself, or `false` if the
     *   caller should apply [current] manually.
     */
    public fun transition(current: R, adapter: A): Boolean
}

/**
 * Factory creating a [CoreTransition] for a resource loaded from a given [CoreDataSource].
 *
 * @param R The type of resource being transitioned.
 * @param A The platform-specific target/view adapter type.
 */
public fun interface CoreTransitionFactory<R, A> {
    /**
     * Returns a [CoreTransition] for a resource loaded from [dataSource].
     *
     * @param dataSource Where the resource was loaded from.
     * @param isFirstResource `true` if this is the first resource delivered to the target for the
     *   current request.
     */
    public fun build(dataSource: CoreDataSource, isFirstResource: Boolean): CoreTransition<R, A>
}

/**
 * A no-op [CoreTransition] that performs no animation and always returns `false`.
 *
 * @param R The resource type being transitioned.
 * @param A The platform-specific target/view adapter type.
 */
public class CoreNoTransition<R, A> private constructor() : CoreTransition<R, A> {
    override fun transition(current: R, adapter: A): Boolean = false

    /** A [CoreTransitionFactory] that always returns [CoreNoTransition]. */
    public class NoAnimationFactory<R, A> : CoreTransitionFactory<R, A> {
        @Suppress("UNCHECKED_CAST")
        override fun build(
            dataSource: CoreDataSource,
            isFirstResource: Boolean,
        ): CoreTransition<R, A> = INSTANCE as CoreTransition<R, A>
    }

    public companion object {
        private val INSTANCE: CoreNoTransition<Any?, Any?> = CoreNoTransition()
        private val FACTORY: CoreTransitionFactory<Any?, Any?> = NoAnimationFactory()

        /** Returns the shared no-op [CoreTransition] instance. */
        @Suppress("UNCHECKED_CAST")
        public fun <R, A> get(): CoreTransition<R, A> = INSTANCE as CoreTransition<R, A>

        /** Returns the shared [CoreTransitionFactory] that always produces [CoreNoTransition]. */
        @Suppress("UNCHECKED_CAST")
        public fun <R, A> getFactory(): CoreTransitionFactory<R, A> =
            FACTORY as CoreTransitionFactory<R, A>
    }
}
