package android.os;

/** Minimal pure-JVM stub for android.os.Handler. */
public class Handler {
  /** Callback interface for handling messages. */
  public interface Callback {
    boolean handleMessage(Message msg);
  }

  private final Looper looper;
  private final Callback callback;

  public Handler() {
    this(Looper.getMainLooper(), null);
  }

  public Handler(Callback callback) {
    this(Looper.getMainLooper(), callback);
  }

  public Handler(Looper looper) {
    this(looper, null);
  }

  public Handler(Looper looper, Callback callback) {
    this.looper = looper != null ? looper : Looper.getMainLooper();
    this.callback = callback;
  }

  public final Message obtainMessage(int what, Object obj) {
    return Message.obtain(this, what, obj);
  }

  public final boolean sendMessage(Message msg) {
    if (callback != null && callback.handleMessage(msg)) {
      return true;
    }
    handleMessage(msg);
    return true;
  }

  public void handleMessage(Message msg) {}

  public final boolean post(Runnable runnable) {
    if (runnable != null) {
      runnable.run();
    }
    return true;
  }

  public final boolean postAtFrontOfQueue(Runnable runnable) {
    return post(runnable);
  }

  public final void removeCallbacks(Runnable runnable) {}

  public final void removeCallbacksAndMessages(Object token) {}

  public final Looper getLooper() {
    return looper;
  }
}
