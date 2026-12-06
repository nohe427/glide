package com.bumptech.glide.load.engine;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM (non-Robolectric) unit tests for {@link LockedResource} pooling and locking. */
@RunWith(JUnit4.class)
public final class LockedResourcePureJvmTest {

  @Test
  public void lockedResource_defersRecycleUntilUnlockAndReusesPooledInstance() {
    FakeResource firstDelegate = new FakeResource("one");
    LockedResource<String> locked = LockedResource.obtain(firstDelegate);

    assertThat(locked.getResourceClass()).isEqualTo(String.class);
    assertThat(locked.get()).isEqualTo("one");
    assertThat(locked.getSize()).isEqualTo(3);

    // Recycling while locked must defer recycling the underlying resource.
    locked.recycle();
    assertThat(firstDelegate.recycled).isFalse();

    // Unlocking triggers the deferred recycle and releases LockedResource back to POOL.
    locked.unlock();
    assertThat(firstDelegate.recycled).isTrue();
    assertThrows(IllegalStateException.class, locked::unlock);
    assertThrows(IllegalStateException.class, locked::recycle);

    // Re-obtaining reuses the pooled LockedResource instance cleanly.
    FakeResource secondDelegate = new FakeResource("two");
    LockedResource<String> reused = LockedResource.obtain(secondDelegate);
    assertThat(reused).isSameInstanceAs(locked);
    assertThat(reused.get()).isEqualTo("two");

    // Unlocking before recycle leaves delegate alive until recycle() is invoked.
    reused.unlock();
    assertThat(secondDelegate.recycled).isFalse();
    assertThrows(IllegalStateException.class, reused::unlock);

    reused.recycle();
    assertThat(secondDelegate.recycled).isTrue();
  }

  private static final class FakeResource implements Resource<String> {
    private final String value;
    boolean recycled;

    FakeResource(String value) {
      this.value = value;
    }

    @NonNull
    @Override
    public Class<String> getResourceClass() {
      return String.class;
    }

    @NonNull
    @Override
    public String get() {
      return value;
    }

    @Override
    public int getSize() {
      return value.length();
    }

    @Override
    public void recycle() {
      recycled = true;
    }
  }
}
