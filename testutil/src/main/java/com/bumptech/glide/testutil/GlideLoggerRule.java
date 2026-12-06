package com.bumptech.glide.testutil;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.GlideLogger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;

/**
 * Pure-JVM JUnit 4 {@link TestRule} that configures {@link GlideLogger} for the duration of a test
 * and restores the default backend in a {@code finally} block.
 *
 * <p>This is the pure-JVM replacement for Robolectric's {@code GlideShadowLog} / {@code ShadowLog}:
 * it enables {@link GlideLogger#isLoggable(String, int)} for all levels at or above the configured
 * minimum level (default {@link GlideLogger#VERBOSE}) and optionally captures emitted log entries
 * in a thread-safe list for inspection.
 *
 * <p>Pure-JVM safe: has zero {@code android.*} or non-annotation {@code androidx.*} dependencies.
 */
@SuppressWarnings("RestrictedApi")
public final class GlideLoggerRule implements TestRule {
  private final int minLevel;
  private final boolean captureLogs;
  private final List<LogEntry> logs = new ArrayList<>();
  private final GlideLogger.Backend backend = new RuleBackend();

  /** Creates a rule enabling {@link GlideLogger#VERBOSE} logging with log capture enabled. */
  public GlideLoggerRule() {
    this(GlideLogger.VERBOSE, /* captureLogs= */ true);
  }

  /**
   * Creates a rule enabling logging at or above {@code minLevel} with log capture enabled.
   *
   * @param minLevel Minimum {@link GlideLogger} level (e.g. {@link GlideLogger#VERBOSE}, {@link
   *     GlideLogger#DEBUG}, {@link GlideLogger#INFO}, {@link GlideLogger#WARN}, {@link
   *     GlideLogger#ERROR}).
   */
  public GlideLoggerRule(int minLevel) {
    this(minLevel, /* captureLogs= */ true);
  }

  /**
   * Creates a rule enabling logging at or above {@code minLevel} with configurable log capture.
   *
   * @param minLevel Minimum {@link GlideLogger} level.
   * @param captureLogs Whether to record logged entries for retrieval via {@link #getLogs()}.
   */
  public GlideLoggerRule(int minLevel, boolean captureLogs) {
    this.minLevel = minLevel;
    this.captureLogs = captureLogs;
  }

  /** Returns the configured minimum log level. */
  public int getMinLevel() {
    return minLevel;
  }

  /** Returns whether log capture is enabled for this rule. */
  public boolean isCapturingLogs() {
    return captureLogs;
  }

  /** Returns an unmodifiable snapshot of captured {@link LogEntry} records in emission order. */
  @NonNull
  public List<LogEntry> getLogs() {
    synchronized (logs) {
      return Collections.unmodifiableList(new ArrayList<>(logs));
    }
  }

  /** Clears all captured log entries. */
  public void clearLogs() {
    synchronized (logs) {
      logs.clear();
    }
  }

  @Override
  public Statement apply(final Statement base, Description description) {
    return new Statement() {
      @Override
      public void evaluate() throws Throwable {
        clearLogs();
        GlideLogger.setBackend(backend);
        try {
          base.evaluate();
        } finally {
          GlideLogger.resetBackend();
        }
      }
    };
  }

  /** Immutable captured log record emitted through {@link GlideLogger}. */
  public static final class LogEntry {
    private final int level;
    @NonNull private final String tag;
    @NonNull private final String message;
    @Nullable private final Throwable throwable;

    LogEntry(
        int level, @NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      this.level = level;
      this.tag = tag;
      this.message = message;
      this.throwable = throwable;
    }

    public int getLevel() {
      return level;
    }

    @NonNull
    public String getTag() {
      return tag;
    }

    @NonNull
    public String getMessage() {
      return message;
    }

    @Nullable
    public Throwable getThrowable() {
      return throwable;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) {
        return true;
      }
      if (!(o instanceof LogEntry)) {
        return false;
      }
      LogEntry other = (LogEntry) o;
      return level == other.level
          && tag.equals(other.tag)
          && message.equals(other.message)
          && Objects.equals(throwable, other.throwable);
    }

    @Override
    public int hashCode() {
      return Objects.hash(level, tag, message, throwable);
    }

    @Override
    public String toString() {
      return "LogEntry{"
          + "level="
          + level
          + ", tag='"
          + tag
          + '\''
          + ", message='"
          + message
          + '\''
          + ", throwable="
          + throwable
          + '}';
    }
  }

  private final class RuleBackend implements GlideLogger.Backend {
    @Override
    public boolean isLoggable(@NonNull String tag, int level) {
      return level >= minLevel;
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message) {
      record(GlideLogger.VERBOSE, tag, message, /* throwable= */ null);
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record(GlideLogger.VERBOSE, tag, message, throwable);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
      record(GlideLogger.DEBUG, tag, message, /* throwable= */ null);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record(GlideLogger.DEBUG, tag, message, throwable);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
      record(GlideLogger.INFO, tag, message, /* throwable= */ null);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record(GlideLogger.INFO, tag, message, throwable);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message) {
      record(GlideLogger.WARN, tag, message, /* throwable= */ null);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record(GlideLogger.WARN, tag, message, throwable);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message) {
      record(GlideLogger.ERROR, tag, message, /* throwable= */ null);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record(GlideLogger.ERROR, tag, message, throwable);
    }

    private void record(
        int level, @NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      if (!captureLogs || level < minLevel) {
        return;
      }
      synchronized (logs) {
        logs.add(new LogEntry(level, tag, message, throwable));
      }
    }
  }
}
