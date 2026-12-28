package android.content.res;
/** v38-brain eval stub: reads the repo's real assets/ folder. */
public class AssetManager {
  private final String dir;
  public AssetManager(String d){dir=d;}
  public java.io.InputStream open(String name) throws java.io.IOException { return new java.io.FileInputStream(new java.io.File(dir,name)); }
  public String[] list(String p){String[] s=new java.io.File(dir,p).list();return s==null?new String[0]:s;}
}
