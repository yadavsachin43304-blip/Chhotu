package android.util;
public class Log { public static java.util.List<String> LINES=java.util.Collections.synchronizedList(new java.util.ArrayList<>());
  public static int w(String t,String m){LINES.add("W "+m);return 0;} public static int i(String t,String m){LINES.add("I "+m);return 0;}
  public static int d(String t,String m){return 0;} public static int e(String t,String m){LINES.add("E "+m);return 0;} public static int e(String t,String m,Throwable x){return 0;} }
