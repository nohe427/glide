package android.os;

/** Minimal pure-JVM stub for android.os.Process. */
public final class Process {
  public static final int THREAD_PRIORITY_BACKGROUND = 10;
  public static final int THREAD_PRIORITY_MORE_FAVORABLE = -1;

  private Process() {}

  public static void setThreadPriority(int priority) {}

  public static void setThreadPriority(int tid, int priority) {}
}
