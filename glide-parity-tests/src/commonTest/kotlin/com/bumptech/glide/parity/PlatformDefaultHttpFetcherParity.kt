package com.bumptech.glide.parity

/**
 * Verifies each platform's default HTTP fetcher (`HttpUrlConnectionDataFetcher` on JVM/Android,
 * `AppleUrlSessionDataFetcher` on iOS/macOS, and `WasmFetchDataFetcher` on WasmJs) through
 * `with*Defaults()` without `installKtor`.
 */
internal expect suspend fun verifyPlatformDefaultHttpFetcherParity()
