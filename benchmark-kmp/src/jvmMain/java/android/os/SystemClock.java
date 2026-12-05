package android.os;

/** Minimal pure-JVM stub for android.os.SystemClock. */
public final class SystemClock {
  private SystemClock() {}

  public static long elapsedRealtimeNanos() {
    return System.nanoTime();
  }

  public static long elapsedRealtime() {
    return System.nanoTime() / 1_000_000L;
  }

  public static long uptimeMillis() {
    return System.nanoTime() / 1_000_000L;
  }

  public static long currentThreadTimeMillis() {
    return System.nanoTime() / 1_000_000L;
  }
}
