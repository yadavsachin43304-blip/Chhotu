package android.media;
/** v38-merge stub: android.jar's AudioTimestamp throws "Stub!" in a plain JVM. */
public final class AudioTimestamp {
  public static final int TIMEBASE_MONOTONIC = 0, TIMEBASE_BOOTTIME = 1;
  public long framePosition;
  public long nanoTime;
  public AudioTimestamp() {}
}
