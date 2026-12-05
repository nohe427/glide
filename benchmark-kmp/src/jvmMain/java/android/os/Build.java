package android.os;

/** Minimal pure-JVM stub for android.os.Build. */
public final class Build {
  public static final String DEVICE = "jvm-benchmark";

  private Build() {}

  /** Build version information. */
  public static final class VERSION {
    public static final int SDK_INT = 34;

    private VERSION() {}
  }

  /** Known Android SDK version codes. */
  @SuppressWarnings("checkstyle:TypeName")
  public static final class VERSION_CODES {
    public static final int O = 26;
    public static final int P = 28;
    public static final int Q = 29;
    public static final int R = 30;
    public static final int S = 31;
    public static final int TIRAMISU = 33;
    public static final int UPSIDE_DOWN_CAKE = 34;

    private VERSION_CODES() {}
  }
}
