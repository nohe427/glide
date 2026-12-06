package com.bumptech.glide.core.load.model

/**
 * Factory interface for constructing [CoreModelLoader] instances for a given model and data type.
 *
 * @param T The model type handled by loaders produced by this factory.
 * @param Y The data type loaded by loaders produced by this factory.
 */
public interface CoreModelLoaderFactory<T : Any, Y : Any> {
    /**
     * Builds a concrete [CoreModelLoader], optionally delegating to other loaders obtained from
     * [multiFactory].
     */
    public fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<T, Y>

    /** Lifecycle callback invoked when this factory is removed or replaced in the registry. */
    public fun teardown()
}
