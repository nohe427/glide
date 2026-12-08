package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.BufferedSource
import org.jetbrains.compose.resources.DrawableResource

/**
 * [GlideCoreModule] registering Compose Multiplatform Resources loaders on a [GlideCore] instance
 * without reflection:
 * - [DrawableResource] -> [BufferedSource] via [DrawableResourceModelLoader]
 * - [DrawableResourceModel] -> [BufferedSource] via [DrawableResourceWrapperModelLoader]
 * - `Res.getUri(...)` [String] URIs -> [BufferedSource] via [ComposeResourceUriModelLoader]
 * - `Res.readBytes(...)` [ByteArray] payloads -> [BufferedSource] via
 *   [ComposeResourceByteArrayModelLoader]
 * - [DrawableResourceKey] -> [CoreKey] edge in [MutableTypeHierarchy] for Apple/WasmJs targets
 */
public class ComposeResourcesGlideModule : GlideCoreModule {
    private val uriReader: ComposeResourceUriReader

    /**
     * Creates a [ComposeResourcesGlideModule] backed by the platform default resource URI reader.
     */
    public constructor() : this(uriReader = createDefaultComposeResourceUriReader())

    internal constructor(uriReader: ComposeResourceUriReader) {
        this.uriReader = uriReader
    }

    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        (registry.typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
            DrawableResourceKey::class,
            CoreKey::class,
        )
        val loadScope = CoroutineScope(SupervisorJob() + core.dispatchers.sourceDispatcher)
        core.registerShutdownHook { loadScope.cancel() }

        registry.append(
            DrawableResource::class,
            BufferedSource::class,
            DrawableResourceModelLoader.Factory(loadScope),
        )
        registry.append(
            DrawableResourceModel::class,
            BufferedSource::class,
            DrawableResourceWrapperModelLoader.Factory(loadScope),
        )
        registry.append(
            String::class,
            BufferedSource::class,
            ComposeResourceUriModelLoader.Factory(loadScope = loadScope, uriReader = uriReader),
        )
        registry.append(
            ByteArray::class,
            BufferedSource::class,
            ComposeResourceByteArrayModelLoader.Factory(),
        )
        registerXmlVectorSourceDecoder(registry)
    }
}

/**
 * Installs JetBrains Compose Multiplatform Resources support ([DrawableResource],
 * [DrawableResourceModel], `Res.getUri(...)`, and `Res.readBytes(...)`) on this [GlideCore.Builder]
 * without reflection.
 */
public fun GlideCore.Builder.installComposeResources(): GlideCore.Builder =
    registerModule(ComposeResourcesGlideModule())
