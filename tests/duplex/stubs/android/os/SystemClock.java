package android.os;
public final class SystemClock {
  public static final long T0=System.nanoTime();
  public static long elapsedRealtime(){return (System.nanoTime()-T0)/1000000L;}
  public static long uptimeMillis(){return elapsedRealtime();}
  public static void sleep(long ms){try{Thread.sleep(ms);}catch(InterruptedException e){}}
}
