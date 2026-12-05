package android.os;

/** Minimal pure-JVM stub for android.os.Looper. */
public final class Looper {
  private static final Looper MAIN_LOOPER = new Looper();
  private static final ThreadLocal<Looper> THREAD_LOCAL = new ThreadLocal<>();

  private Looper() {}

  public static Looper getMainLooper() {
    return MAIN_LOOPER;
  }

  public static Looper myLooper() {
    return THREAD_LOCAL.get();
  }

  public static void prepare() {
    if (THREAD_LOCAL.get() == null) {
      THREAD_LOCAL.set(new Looper());
    }
  }

  public Thread getThread() {
    return Thread.currentThread();
  }
}
