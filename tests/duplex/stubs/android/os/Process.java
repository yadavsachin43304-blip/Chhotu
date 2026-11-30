package android.os;
public class Process { public static final int THREAD_PRIORITY_URGENT_AUDIO=-19;
  public static void setThreadPriority(int p){ try{Thread.currentThread().setPriority(Thread.MAX_PRIORITY);}catch(Exception e){} } }
