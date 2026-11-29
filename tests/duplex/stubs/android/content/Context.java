package android.content;
import java.io.File;
public class Context {
  public static final int MODE_PRIVATE=0; public static final String AUDIO_SERVICE="audio";
  public static File ROOT=new File("/tmp/priya-ctx");
  static java.util.Map<String,SharedPreferences> P=new java.util.HashMap<>();
  public Context getApplicationContext(){return this;}
  public File getFilesDir(){File f=new File(ROOT,"files");f.mkdirs();return f;}
  public File getCacheDir(){File f=new File(ROOT,"cache");f.mkdirs();return f;}
  public File getExternalFilesDir(String t){File f=new File(ROOT,"ext");f.mkdirs();return f;}
  public synchronized SharedPreferences getSharedPreferences(String n,int m){return P.computeIfAbsent(n,k->new MemPrefs());}
  public Object getSystemService(String s){return "audio".equals(s)? new android.media.AudioManager() : null;}
  public String getPackageName(){return "com.priya.ai";}
}
