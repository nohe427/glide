package com.bumptech.glide.compose.resources

import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment

internal actual fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity? = null

internal actual fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? =
    if (environment == getSystemResourceEnvironment()) {
        currentSystemDrawableResourceQualifiers()
    } else {
        findRememberedEnvironmentQualifiers(environment)
    }
