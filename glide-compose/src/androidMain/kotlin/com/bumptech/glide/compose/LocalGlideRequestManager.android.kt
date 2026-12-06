package com.bumptech.glide.compose

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults

private object AndroidDefaultGlideRequestManagerHolder {
    private val lock = Any()
    private var cachedAppContext: Context? = null
    private var cachedManager: GlideRequestManager? = null

    fun getOrCreate(context: Context): GlideRequestManager {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            val existing = cachedManager
            if (existing != null && cachedAppContext === appContext) {
                return existing
            }
            val created =
                GlideRequestManager(GlideCore.builder().withAndroidDefaults(appContext).build())
            cachedAppContext = appContext
            cachedManager = created
            return created
        }
    }
}

@Composable
internal actual fun rememberDefaultGlideRequestManager(): GlideRequestManager {
    val context = LocalContext.current
    return remember(context) { AndroidDefaultGlideRequestManagerHolder.getOrCreate(context) }
}
