package android.content;
import java.io.File;
/** v38-brain eval stub: just enough Context for the prompt builders (runtime shadow of android.jar). */
public class Context {
  public static final int MODE_PRIVATE=0;
  public static final String CONNECTIVITY_SERVICE="connectivity";
  public static File ROOT=new File(System.getProperty("eval.ctx","/tmp/maya-eval-ctx"));
  public static String ASSETS=System.getProperty("eval.assets","assets");
  static java.util.Map<String,SharedPreferences> P=new java.util.HashMap<>();
  public Context getApplicationContext(){return this;}
  public File getFilesDir(){File f=new File(ROOT,"files");f.mkdirs();return f;}
  public File getCacheDir(){File f=new File(ROOT,"cache");f.mkdirs();return f;}
  public File getExternalFilesDir(String t){File f=new File(ROOT,"ext");f.mkdirs();return f;}
  public File getDir(String n,int m){File f=new File(ROOT,"app_"+n);f.mkdirs();return f;}
  public synchronized SharedPreferences getSharedPreferences(String n,int m){return P.computeIfAbsent(n,k->new MemPrefs());}
  public Object getSystemService(String s){return null;}
  public String getPackageName(){return "com.priya.ai";}
  public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager(ASSETS);}
}
