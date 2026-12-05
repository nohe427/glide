package com.bumptech.glide.load.engine;

import com.bumptech.glide.util.MainThreadDispatcher;

/** A class that can safely recycle recursive resources. */
class ResourceRecycler {
  private boolean isRecycling;

  synchronized void recycle(Resource<?> resource, boolean forceNextFrame) {
    if (isRecycling || forceNextFrame) {
      // If a resource has sub-resources, releasing a sub resource can cause it's parent to be
      // synchronously evicted which leads to a recycle loop when the parent releases it's children.
      // Posting breaks this loop.
      MainThreadDispatcher.post(new RecycleRunnable(resource));
    } else {
      isRecycling = true;
      try {
        resource.recycle();
      } finally {
        isRecycling = false;
      }
    }
  }

  private static final class RecycleRunnable implements Runnable {
    private final Resource<?> resource;

    RecycleRunnable(Resource<?> resource) {
      this.resource = resource;
    }

    @Override
    public void run() {
      resource.recycle();
    }
  }
}
