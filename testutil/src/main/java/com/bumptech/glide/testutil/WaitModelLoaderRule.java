package com.bumptech.glide.testutil;

import com.bumptech.glide.testutil.WaitModelLoader.WaitModel;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.rules.ExternalResource;

/**
 * Makes sure that all {@link WaitModel}s created by it are unblocked before the test ends.
 *
 * <p>Android / Robolectric-only: delegates to {@link WaitModelLoader}.
 */
public final class WaitModelLoaderRule extends ExternalResource {
  private final List<WaitModel<?>> waitModels = new ArrayList<>();

  public <T> WaitModel<T> waitOn(T model) {
    return waitOn(model, InputStream.class);
  }

  public <T, DataT> WaitModel<T> waitOn(T model, Class<DataT> dataClass) {
    WaitModel<T> waitModel = WaitModelLoader.waitOnInternal(model, dataClass);
    synchronized (waitModels) {
      waitModels.add(waitModel);
    }
    return waitModel;
  }

  @Override
  protected void after() {
    Throwable firstFailure = null;
    try {
      super.after();
    } catch (Throwable t) {
      firstFailure = t;
    }
    synchronized (waitModels) {
      try {
        for (int i = 0, size = waitModels.size(); i < size; i++) {
          try {
            waitModels.get(i).countDownIfWaiting();
          } catch (Throwable t) {
            if (firstFailure == null) {
              firstFailure = t;
            } else {
              firstFailure.addSuppressed(t);
            }
          }
        }
      } finally {
        waitModels.clear();
      }
    }
    if (firstFailure != null) {
      ConcurrencyHelper.rethrow(firstFailure);
    }
  }
}
