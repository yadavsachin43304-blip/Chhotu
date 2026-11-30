package android.media.audiofx;
public class AcousticEchoCanceler { public static volatile boolean avail=Boolean.getBoolean("aec"); public static volatile boolean enabled=false;
  public static boolean isAvailable(){return avail;} public static AcousticEchoCanceler create(int s){return avail?new AcousticEchoCanceler():null;}
  public int setEnabled(boolean b){enabled=b;return 0;} public void release(){enabled=false;} }
