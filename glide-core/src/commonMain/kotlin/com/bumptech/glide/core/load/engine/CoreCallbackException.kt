package com.bumptech.glide.core.load.engine

/**
 * Exception indicating that caller-supplied callback code outside of Glide threw an unexpected
 * exception during resource or failure delivery.
 */
public class CoreCallbackException(cause: Throwable) :
    RuntimeException("Unexpected exception thrown by non-Glide code", cause)
