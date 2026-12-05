package android.content;

import java.io.File;

/** Minimal pure-JVM stub for android.content.Context. */
public abstract class Context {
  public abstract Context getApplicationContext();

  public File getCacheDir() {
    return new File(System.getProperty("java.io.tmpdir"));
  }

  public String getPackageName() {
    return "com.bumptech.glide.benchmark.kmp";
  }
}
