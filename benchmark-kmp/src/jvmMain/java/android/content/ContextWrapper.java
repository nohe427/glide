package android.content;

import java.io.File;

/** Minimal pure-JVM stub for android.content.ContextWrapper. */
public class ContextWrapper extends Context {
  private final Context base;

  public ContextWrapper(Context base) {
    this.base = base;
  }

  public Context getBaseContext() {
    return base;
  }

  @Override
  public Context getApplicationContext() {
    return base != null ? base.getApplicationContext() : this;
  }

  @Override
  public File getCacheDir() {
    return base != null ? base.getCacheDir() : super.getCacheDir();
  }

  @Override
  public String getPackageName() {
    return base != null ? base.getPackageName() : super.getPackageName();
  }
}
