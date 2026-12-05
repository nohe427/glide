package android.os;

/** Minimal pure-JVM stub for android.os.Message. */
public final class Message {
  public int what;
  public int arg1;
  public int arg2;
  public Object obj;
  Handler target;

  public static Message obtain() {
    return new Message();
  }

  public static Message obtain(Handler h, int what, Object obj) {
    Message msg = new Message();
    msg.target = h;
    msg.what = what;
    msg.obj = obj;
    return msg;
  }

  public void sendToTarget() {
    if (target != null) {
      target.sendMessage(this);
    }
  }

  public void recycle() {}
}
