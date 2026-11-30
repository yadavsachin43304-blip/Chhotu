package android.media;
public class AudioRecord {
  public static final int STATE_INITIALIZED=1;
  public static int getMinBufferSize(int r,int c,int e){return 1280;}
  public static volatile int lastSource=-1; public AudioRecord(int src,int rate,int ch,int enc,int buf){lastSource=src;}
  public int getState(){return 1;} public int getAudioSessionId(){return 1;}
  long produced; double t0; volatile boolean rec;
  public void startRecording(){ t0=qa.World.nowMs(); produced=0; rec=true; }
  public int read(short[] a,int off,int n){
    if(!rec) return -3;
    double due=t0+(produced+n)/16.0; double w=due-qa.World.nowMs();
    if(w>0){ try{Thread.sleep((long)w,(int)((w%1)*1e6));}catch(InterruptedException e){return -3;} }
    for(int i=0;i<n;i++) a[off+i]=qa.World.mic(t0+(produced+i)/16.0);
    produced+=n; return n;
  }
  public void stop(){rec=false;} public void release(){rec=false;}
}
