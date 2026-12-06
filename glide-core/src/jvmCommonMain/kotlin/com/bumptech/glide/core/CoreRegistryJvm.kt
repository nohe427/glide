@file:Suppress("TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.engine.CoreLoadPath
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.registry.TypeHierarchy
import kotlin.reflect.KClass

/** Java [Class] overload forwarding to [TypeHierarchy.isAssignableFrom]. */
public fun TypeHierarchy.isAssignableFrom(superType: Class<*>, subType: Class<*>): Boolean =
    isAssignableFrom(superType.kotlin, subType.kotlin)

/** Java [Class] overload forwarding to [CoreRegistry.append] for source encoders. */
public fun <Data : Any> CoreRegistry.append(
    dataClass: Class<Data>,
    encoder: CoreEncoder<Data>,
): CoreRegistry = append(dataClass.kotlin, encoder)

/** Java [Class] overload forwarding to [CoreRegistry.prepend] for source encoders. */
public fun <Data : Any> CoreRegistry.prepend(
    dataClass: Class<Data>,
    encoder: CoreEncoder<Data>,
): CoreRegistry = prepend(dataClass.kotlin, encoder)

/** Java [Class] overload forwarding to [CoreRegistry.append] for resource decoders. */
public fun <Data : Any, TResource : Any> CoreRegistry.append(
    dataClass: Class<Data>,
    resourceClass: Class<TResource>,
    decoder: CoreResourceDecoder<Data, TResource>,
): CoreRegistry = append(dataClass.kotlin, resourceClass.kotlin, decoder)

/** Java [Class] overload forwarding to [CoreRegistry.append] for bucketed resource decoders. */
public fun <Data : Any, TResource : Any> CoreRegistry.append(
    bucket: String,
    dataClass: Class<Data>,
    resourceClass: Class<TResource>,
    decoder: CoreResourceDecoder<Data, TResource>,
): CoreRegistry = append(bucket, dataClass.kotlin, resourceClass.kotlin, decoder)

/** Java [Class] overload forwarding to [CoreRegistry.prepend] for resource decoders. */
public fun <Data : Any, TResource : Any> CoreRegistry.prepend(
    dataClass: Class<Data>,
    resourceClass: Class<TResource>,
    decoder: CoreResourceDecoder<Data, TResource>,
): CoreRegistry = prepend(dataClass.kotlin, resourceClass.kotlin, decoder)

/** Java [Class] overload forwarding to [CoreRegistry.prepend] for bucketed resource decoders. */
public fun <Data : Any, TResource : Any> CoreRegistry.prepend(
    bucket: String,
    dataClass: Class<Data>,
    resourceClass: Class<TResource>,
    decoder: CoreResourceDecoder<Data, TResource>,
): CoreRegistry = prepend(bucket, dataClass.kotlin, resourceClass.kotlin, decoder)

/** Java [Class] overload forwarding to [CoreRegistry.append] for resource encoders. */
public fun <TResource : Any> CoreRegistry.append(
    resourceClass: Class<TResource>,
    encoder: CoreResourceEncoder<TResource>,
): CoreRegistry = append(resourceClass.kotlin, encoder)

/** Java [Class] overload forwarding to [CoreRegistry.prepend] for resource encoders. */
public fun <TResource : Any> CoreRegistry.prepend(
    resourceClass: Class<TResource>,
    encoder: CoreResourceEncoder<TResource>,
): CoreRegistry = prepend(resourceClass.kotlin, encoder)

/** Java [Class] overload forwarding to [CoreRegistry.register] for transcoders. */
public fun <TResource : Any, Transcode : Any> CoreRegistry.register(
    resourceClass: Class<TResource>,
    transcodeClass: Class<Transcode>,
    transcoder: CoreResourceTranscoder<TResource, Transcode>,
): CoreRegistry = register(resourceClass.kotlin, transcodeClass.kotlin, transcoder)

/** Java [Class] overload forwarding to [CoreRegistry.append] for model loader factories. */
public fun <Model : Any, Data : Any> CoreRegistry.append(
    modelClass: Class<Model>,
    dataClass: Class<Data>,
    factory: CoreModelLoaderFactory<Model, Data>,
): CoreRegistry = append(modelClass.kotlin, dataClass.kotlin, factory)

/** Java [Class] overload forwarding to [CoreRegistry.prepend] for model loader factories. */
public fun <Model : Any, Data : Any> CoreRegistry.prepend(
    modelClass: Class<Model>,
    dataClass: Class<Data>,
    factory: CoreModelLoaderFactory<Model, Data>,
): CoreRegistry = prepend(modelClass.kotlin, dataClass.kotlin, factory)

/** Java [Class] overload forwarding to [CoreRegistry.replace] for model loader factories. */
public fun <Model : Any, Data : Any> CoreRegistry.replace(
    modelClass: Class<Model>,
    dataClass: Class<Data>,
    factory: CoreModelLoaderFactory<out Model, out Data>,
): CoreRegistry = replace(modelClass.kotlin, dataClass.kotlin, factory)

/** Java [Class] overload forwarding to [CoreRegistry.getLoadPath]. */
public fun <Data : Any, TResource : Any, Transcode : Any> CoreRegistry.getLoadPath(
    dataClass: Class<Data>,
    resourceClass: Class<TResource>,
    transcodeClass: Class<Transcode>,
): CoreLoadPath<Data, TResource, Transcode>? =
    getLoadPath(dataClass.kotlin, resourceClass.kotlin, transcodeClass.kotlin)

/** Java [Class] overload forwarding to [CoreRegistry.getRegisteredResourceClasses]. */
public fun <Model : Any, TResource : Any, Transcode : Any> CoreRegistry
    .getRegisteredResourceClasses(
    modelClass: Class<Model>,
    resourceClass: Class<TResource>,
    transcodeClass: Class<Transcode>,
): List<KClass<*>> =
    getRegisteredResourceClasses(modelClass.kotlin, resourceClass.kotlin, transcodeClass.kotlin)
