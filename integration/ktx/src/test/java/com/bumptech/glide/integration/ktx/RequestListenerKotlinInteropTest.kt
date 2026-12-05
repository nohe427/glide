package com.bumptech.glide.integration.ktx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onIdle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.executor.GlideIdlingResources
import com.bumptech.glide.request.ExperimentalRequestListener
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RequestListenerKotlinInteropTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        GlideIdlingResources.initGlide()
    }

    @After
    fun tearDown() {
        Glide.tearDown()
    }

    @Test
    fun onLoadFailed_withNullModel_invokesKotlinDrawableListenerCleanly() {
        val failedCalled = AtomicBoolean(false)
        val readyCalled = AtomicBoolean(false)
        val capturedException = AtomicReference<GlideException?>()
        val capturedModel = AtomicReference<Any?>(Any())
        val capturedTarget = AtomicReference<Target<Drawable>>()
        val target = noOpTarget<Drawable>()

        val listener =
            object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean,
                ): Boolean {
                    failedCalled.set(true)
                    capturedException.set(e)
                    capturedModel.set(model)
                    capturedTarget.set(target)
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    readyCalled.set(true)
                    return false
                }
            }

        Glide.with(context).load(null as Any?).listener(listener).into(target)
        onIdle()

        assertThat(failedCalled.get()).isTrue()
        assertThat(readyCalled.get()).isFalse()
        assertThat(capturedException.get()).isNotNull()
        assertThat(capturedModel.get()).isNull()
        assertThat(capturedTarget.get()).isSameInstanceAs(target)
    }

    @Test
    fun onLoadFailed_withMissingFile_invokesKotlinListenerWithNonNullModel() {
        val missingFile = File(temporaryFolder.root, "missing.jpg")
        val failedCalled = AtomicBoolean(false)
        val capturedException = AtomicReference<GlideException?>()
        val capturedModel = AtomicReference<Any?>()
        val capturedTarget = AtomicReference<Target<Drawable>>()
        val target = noOpTarget<Drawable>()

        val listener =
            object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean,
                ): Boolean {
                    failedCalled.set(true)
                    capturedException.set(e)
                    capturedModel.set(model)
                    capturedTarget.set(target)
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean = false
            }

        Glide.with(context).load(missingFile).listener(listener).into(target)
        onIdle()

        assertThat(failedCalled.get()).isTrue()
        assertThat(capturedException.get()).isNotNull()
        assertThat(capturedModel.get()).isEqualTo(missingFile)
        assertThat(capturedTarget.get()).isSameInstanceAs(target)
    }

    @Test
    fun onResourceReady_withDrawableListener_invokesKotlinListenerWithNonNullArguments() {
        val imageFile = newImageFile()
        val readyCalled = AtomicBoolean(false)
        val failedCalled = AtomicBoolean(false)
        val capturedResource = AtomicReference<Drawable>()
        val capturedModel = AtomicReference<Any>()
        val capturedTarget = AtomicReference<Target<Drawable>>()
        val capturedDataSource = AtomicReference<DataSource>()
        val target = noOpTarget<Drawable>()

        val listener =
            object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean,
                ): Boolean {
                    failedCalled.set(true)
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    readyCalled.set(true)
                    capturedResource.set(resource)
                    capturedModel.set(model)
                    capturedTarget.set(target)
                    capturedDataSource.set(dataSource)
                    return false
                }
            }

        Glide.with(context).load(imageFile).listener(listener).into(target)
        onIdle()

        assertThat(failedCalled.get()).isFalse()
        assertThat(readyCalled.get()).isTrue()
        assertThat(capturedResource.get()).isNotNull()
        assertThat(capturedModel.get()).isEqualTo(imageFile)
        assertThat(capturedTarget.get()).isSameInstanceAs(target)
        assertThat(capturedDataSource.get()).isEqualTo(DataSource.LOCAL)
    }

    @Test
    fun onResourceReady_withBitmapListener_invokesKotlinListenerWithNonNullArguments() {
        val imageFile = newImageFile()
        val readyCalled = AtomicBoolean(false)
        val failedCalled = AtomicBoolean(false)
        val capturedResource = AtomicReference<Bitmap>()
        val capturedModel = AtomicReference<Any>()
        val capturedTarget = AtomicReference<Target<Bitmap>>()
        val capturedDataSource = AtomicReference<DataSource>()
        val target = noOpTarget<Bitmap>()

        val listener =
            object : RequestListener<Bitmap> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Bitmap>,
                    isFirstResource: Boolean,
                ): Boolean {
                    failedCalled.set(true)
                    return false
                }

                override fun onResourceReady(
                    resource: Bitmap,
                    model: Any,
                    target: Target<Bitmap>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    readyCalled.set(true)
                    capturedResource.set(resource)
                    capturedModel.set(model)
                    capturedTarget.set(target)
                    capturedDataSource.set(dataSource)
                    return false
                }
            }

        Glide.with(context).asBitmap().load(imageFile).listener(listener).into(target)
        onIdle()

        assertThat(failedCalled.get()).isFalse()
        assertThat(readyCalled.get()).isTrue()
        assertThat(capturedResource.get()).isNotNull()
        assertThat(capturedModel.get()).isEqualTo(imageFile)
        assertThat(capturedTarget.get()).isSameInstanceAs(target)
        assertThat(capturedDataSource.get()).isEqualTo(DataSource.LOCAL)
    }

    @Suppress("DEPRECATION")
    @Test
    fun experimentalRequestListener_withNullModelAndValidModel_invokesKotlinCallbacksCleanly() {
        val startedModels = mutableListOf<Any>()
        val failedModels = mutableListOf<Any?>()
        val fiveArgReadyCount = AtomicInteger(0)
        val sixArgReadyCount = AtomicInteger(0)

        val listener =
            object : ExperimentalRequestListener<Drawable>() {
                override fun onRequestStarted(model: Any) {
                    startedModels.add(model)
                }

                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean,
                ): Boolean {
                    failedModels.add(model)
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    fiveArgReadyCount.incrementAndGet()
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                    isAlternateCacheKey: Boolean,
                ): Boolean {
                    sixArgReadyCount.incrementAndGet()
                    return false
                }
            }

        Glide.with(context).load(null as Any?).listener(listener).into(noOpTarget())
        onIdle()

        assertThat(startedModels).isEmpty()
        assertThat(failedModels).containsExactly(null)

        val imageFile = newImageFile()
        Glide.with(context).load(imageFile).listener(listener).into(noOpTarget())
        onIdle()

        assertThat(startedModels).containsExactly(imageFile)
        assertThat(fiveArgReadyCount.get()).isEqualTo(1)
        assertThat(sixArgReadyCount.get()).isEqualTo(1)
    }

    private fun <T : Any> noOpTarget(): Target<T> =
        object : CustomTarget<T>(100, 100) {
            override fun onResourceReady(resource: T, transition: Transition<in T>?) {}

            override fun onLoadCleared(placeholder: Drawable?) {}
        }

    private fun newImageFile(): File {
        val file = temporaryFolder.newFile()
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.GREEN)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it) }
        return file
    }
}
