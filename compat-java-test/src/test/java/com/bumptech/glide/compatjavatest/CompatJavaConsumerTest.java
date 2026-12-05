package com.bumptech.glide.compatjavatest;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.request.RequestOptions;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pure Java 8 Robolectric compatibility tests verifying annotation processing, custom Glide module
 * discovery, {@code GlideApp} usage, nullability interop, and Java 8 bytecode output.
 */
@RunWith(AndroidJUnit4.class)
public final class CompatJavaConsumerTest {
  private static final int CLASS_FILE_MAGIC = 0xCAFEBABE;
  private static final int JAVA_8_MAJOR_VERSION = 52;
  private static final long ASYNC_TIMEOUT_SECONDS = 10L;

  private Context context;

  @Before
  public void setUp() {
    Glide.tearDown();
    CompatBitmapDecoder.resetLastSeenOptions();
    context = ApplicationProvider.getApplicationContext();
  }

  @After
  public void tearDown() {
    Glide.tearDown();
    CompatBitmapDecoder.resetLastSeenOptions();
  }

  @Test
  public void glideGet_discoversGeneratedAppGlideModule_appliesOptionsAndRegistersComponents()
      throws ClassNotFoundException {
    Class<?> generatedModuleClass =
        Class.forName("com.bumptech.glide.GeneratedAppGlideModuleImpl");
    assertThat(AppGlideModule.class.isAssignableFrom(generatedModuleClass)).isTrue();

    Glide glide = Glide.get(context);

    assertThat(glide.getBitmapPool().getMaxSize())
        .isEqualTo(CompatJavaAppGlideModule.CUSTOM_BITMAP_POOL_BYTES);
    assertThat(
            glide
                .getRegistry()
                .getModelLoaders(CompatImageModel.valid("probe", Color.RED, 8, 8)))
        .isNotEmpty();
    assertThat(
            glide.getRegistry().getLoadPath(CompatPayload.class, Bitmap.class, Bitmap.class))
        .isNotNull();
  }

  @Test
  public void glideAppWith_returnsGlideRequests_andAppliesCustomOptionAndType()
      throws InterruptedException {
    GlideRequests requests = CompatJavaGlideConsumer.requests(context);
    assertThat(requests).isInstanceOf(GlideRequests.class);

    GlideOptions tagOptions = CompatJavaGlideConsumer.tagOptions("option-tag");
    assertThat(tagOptions).isInstanceOf(RequestOptions.class);
    assertThat(tagOptions.getOptions().get(CompatJavaGlideExtension.COMPAT_TAG))
        .isEqualTo("option-tag");
    assertThat(tagOptions.getDiskCacheStrategy()).isEqualTo(DiskCacheStrategy.NONE);

    CompatImageModel model = CompatImageModel.valid("glide-app-load", Color.BLUE, 20, 16);
    CompatBitmapRequestListener listener = new CompatBitmapRequestListener();
    CompatBitmapTarget target = new CompatBitmapTarget();

    CompatJavaGlideConsumer.loadWithGlideApp(
        context, model, "glide-app-tag", listener, target);
    awaitTargetDone(target);

    assertThat(target.isResourceReadyCalled()).isTrue();
    assertThat(target.isLoadFailedCalled()).isFalse();
    assertThat(listener.isResourceReadyCalled()).isTrue();
    assertThat(listener.isLoadFailedCalled()).isFalse();
    assertThat(listener.getReadyModel()).isEqualTo(model);
    assertThat(listener.getReadyDataSource()).isEqualTo(DataSource.LOCAL);

    Bitmap bitmap = target.getBitmap();
    assertThat(bitmap).isNotNull();
    assertThat(bitmap).isSameInstanceAs(listener.getReadyBitmap());
    assertThat(bitmap.getWidth()).isEqualTo(20);
    assertThat(bitmap.getHeight()).isEqualTo(16);
    assertThat(bitmap.getPixel(0, 0)).isEqualTo(Color.BLUE);

    assertThat(CompatBitmapDecoder.getLastDecodedTag()).isEqualTo("glide-app-tag");
    assertThat(CompatBitmapDecoder.wasLastDecodedCompatBitmapMarker()).isTrue();
    assertThat(CompatBitmapDecoder.wasLastDecodedModuleApplied()).isTrue();
  }

  @Test
  public void glideWith_andGlideOptions_decodeIntoCustomTargetAndNotifyListener()
      throws InterruptedException {
    CompatImageModel directModel = CompatImageModel.valid("glide-direct", Color.GREEN, 24, 12);
    CompatBitmapRequestListener directListener = new CompatBitmapRequestListener();
    CompatBitmapTarget directTarget = new CompatBitmapTarget(24, 12);

    CompatJavaGlideConsumer.loadWithGlide(
        context,
        directModel,
        RequestOptions.diskCacheStrategyOf(DiskCacheStrategy.NONE),
        directListener,
        directTarget);
    awaitTargetDone(directTarget);

    assertThat(directTarget.isResourceReadyCalled()).isTrue();
    assertThat(directListener.isResourceReadyCalled()).isTrue();
    assertThat(directListener.getReadyModel()).isEqualTo(directModel);
    Bitmap directBitmap = directTarget.getBitmap();
    assertThat(directBitmap).isNotNull();
    assertThat(directBitmap.getWidth()).isEqualTo(24);
    assertThat(directBitmap.getHeight()).isEqualTo(12);
    assertThat(directBitmap.getPixel(0, 0)).isEqualTo(Color.GREEN);
    assertThat(CompatBitmapDecoder.wasLastDecodedModuleApplied()).isTrue();

    CompatBitmapDecoder.resetLastSeenOptions();
    CompatImageModel optionsModel = CompatImageModel.valid("glide-options", Color.MAGENTA, 10, 14);
    CompatBitmapRequestListener optionsListener = new CompatBitmapRequestListener();
    CompatBitmapTarget optionsTarget = new CompatBitmapTarget();

    CompatJavaGlideConsumer.loadWithGlideOptions(
        context, optionsModel, "applied-options-tag", optionsListener, optionsTarget);
    awaitTargetDone(optionsTarget);

    assertThat(optionsTarget.isResourceReadyCalled()).isTrue();
    assertThat(optionsListener.isResourceReadyCalled()).isTrue();
    assertThat(optionsTarget.getBitmap()).isNotNull();
    assertThat(optionsTarget.getBitmap().getPixel(0, 0)).isEqualTo(Color.MAGENTA);
    assertThat(CompatBitmapDecoder.getLastDecodedTag()).isEqualTo("applied-options-tag");
    assertThat(CompatBitmapDecoder.wasLastDecodedCompatBitmapMarker()).isTrue();
  }

  @Test
  public void loadFailure_notifiesRequestListenerOnLoadFailed_withGlideExceptionAndModel()
      throws InterruptedException {
    CompatImageModel failingModel = CompatImageModel.failing("fail-1");
    CompatBitmapRequestListener listener = new CompatBitmapRequestListener();
    CompatBitmapTarget target = new CompatBitmapTarget();

    CompatJavaGlideConsumer.loadWithGlideApp(
        context, failingModel, "failing-tag", listener, target);
    awaitTargetDone(target);

    assertThat(target.isLoadFailedCalled()).isTrue();
    assertThat(target.isResourceReadyCalled()).isFalse();
    assertThat(listener.isLoadFailedCalled()).isTrue();
    assertThat(listener.isResourceReadyCalled()).isFalse();
    assertThat(listener.getFailedModel()).isEqualTo(failingModel);

    GlideException exception = listener.getFailedException();
    assertThat(exception).isNotNull();
    List<Throwable> rootCauses = exception.getRootCauses();
    assertThat(rootCauses).isNotEmpty();
    assertThat(rootCauses.get(0)).isInstanceOf(IllegalStateException.class);
    assertThat(rootCauses.get(0)).hasMessageThat().contains("Simulated fetch failure for fail-1");
  }

  @Test
  public void compiledClasses_targetJava8BytecodeMajorVersion52() throws IOException {
    List<String> classResources =
        Arrays.asList(
            "com/bumptech/glide/compatjavatest/CompatImageModel.class",
            "com/bumptech/glide/compatjavatest/CompatImageKey.class",
            "com/bumptech/glide/compatjavatest/CompatPayload.class",
            "com/bumptech/glide/compatjavatest/CompatModelLoader.class",
            "com/bumptech/glide/compatjavatest/CompatBitmapDecoder.class",
            "com/bumptech/glide/compatjavatest/CompatJavaAppGlideModule.class",
            "com/bumptech/glide/compatjavatest/CompatJavaGlideExtension.class",
            "com/bumptech/glide/compatjavatest/CompatBitmapRequestListener.class",
            "com/bumptech/glide/compatjavatest/CompatBitmapTarget.class",
            "com/bumptech/glide/compatjavatest/CompatJavaGlideConsumer.class",
            "com/bumptech/glide/compatjavatest/GlideApp.class",
            "com/bumptech/glide/compatjavatest/GlideOptions.class",
            "com/bumptech/glide/compatjavatest/GlideRequest.class",
            "com/bumptech/glide/compatjavatest/GlideRequests.class",
            "com/bumptech/glide/GeneratedAppGlideModuleImpl.class");

    ClassLoader classLoader = CompatJavaGlideConsumer.class.getClassLoader();
    assertThat(classLoader).isNotNull();

    for (String classResource : classResources) {
      try (InputStream stream = classLoader.getResourceAsStream(classResource)) {
        assertWithMessage("Missing compiled class resource: %s", classResource)
            .that(stream)
            .isNotNull();
        DataInputStream dataInput = new DataInputStream(stream);
        int magic = dataInput.readInt();
        int minorVersion = dataInput.readUnsignedShort();
        int majorVersion = dataInput.readUnsignedShort();
        assertWithMessage("Invalid class magic for %s (minor=%s)", classResource, minorVersion)
            .that(magic)
            .isEqualTo(CLASS_FILE_MAGIC);
        assertWithMessage("Expected Java 8 bytecode (major 52) for %s", classResource)
            .that(majorVersion)
            .isEqualTo(JAVA_8_MAJOR_VERSION);
      }
    }
  }

  private static void awaitTargetDone(@NonNull CompatBitmapTarget target)
      throws InterruptedException {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(ASYNC_TIMEOUT_SECONDS);
    while (!target.isDone() && System.nanoTime() < deadlineNanos) {
      shadowOf(Looper.getMainLooper()).idle();
      if (!target.isDone()) {
        Thread.sleep(10L);
      }
    }
    shadowOf(Looper.getMainLooper()).idle();
    assertWithMessage("Timed out waiting for Glide request completion")
        .that(target.isDone())
        .isTrue();
  }
}
