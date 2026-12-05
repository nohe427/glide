package android.text;

/** Minimal pure-JVM stub for android.text.TextUtils. */
public final class TextUtils {
  private TextUtils() {}

  public static boolean isEmpty(CharSequence str) {
    return str == null || str.length() == 0;
  }

  public static boolean equals(CharSequence a, CharSequence b) {
    if (a == b) {
      return true;
    }
    if (a == null || b == null) {
      return false;
    }
    int length = a.length();
    if (length != b.length()) {
      return false;
    }
    if (a instanceof String && b instanceof String) {
      return a.equals(b);
    }
    for (int i = 0; i < length; i++) {
      if (a.charAt(i) != b.charAt(i)) {
        return false;
      }
    }
    return true;
  }
}
