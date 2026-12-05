package android.os;

/** Minimal pure-JVM stub for android.os.StrictMode. */
public final class StrictMode {
  private static volatile ThreadPolicy currentPolicy = ThreadPolicy.LAX;

  private StrictMode() {}

  public static ThreadPolicy getThreadPolicy() {
    return currentPolicy;
  }

  public static void setThreadPolicy(ThreadPolicy policy) {
    currentPolicy = policy != null ? policy : ThreadPolicy.LAX;
  }

  /** Thread policy stub. */
  public static final class ThreadPolicy {
    public static final ThreadPolicy LAX = new ThreadPolicy();

    private ThreadPolicy() {}

    /** Builder for ThreadPolicy. */
    public static final class Builder {
      public Builder() {}

      public Builder(ThreadPolicy policy) {}

      public Builder detectNetwork() {
        return this;
      }

      public Builder detectAll() {
        return this;
      }

      public Builder permitUnbufferedIo() {
        return this;
      }

      public Builder penaltyDeath() {
        return this;
      }

      public Builder penaltyLog() {
        return this;
      }

      public ThreadPolicy build() {
        return LAX;
      }
    }
  }
}
