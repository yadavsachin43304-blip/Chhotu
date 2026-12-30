package android.media;
/** Fake AudioTrack: a "mixer" thread consumes frames in real time (period World.mixMs), records the speaker timeline. */
public class AudioTrack {
  public static final int MODE_STREAM=1, PERFORMANCE_MODE_NONE=0, PERFORMANCE_MODE_LOW_LATENCY=1, PERFORMANCE_MODE_POWER_SAVING=2;
  public static int getMinBufferSize(int r,int c,int e){ return qa.World.minBufBytes; }
  final short[] ring; public final int cap; int rpos, wpos, avail; long head; boolean playing, released;
  boolean prevReady=false, pausing=false;
  float vol=1f, curVol=1f; int underrunCount; boolean contentSinceFlush;
  final Object lock=new Object();
  public final int rate, enc, mask, usage, perf, bufBytes, mode;
  AudioTrack(Builder b){
    rate=b.f.rate; enc=b.f.enc; mask=b.f.mask; usage=b.a.usage; perf=b.perf; bufBytes=b.buf; mode=b.mode;
    cap=bufBytes/2; ring=new short[cap];
    qa.World.onTrack(this);
    Thread m=new Thread(this::mix,"fake-mixer"); m.setDaemon(true); m.setPriority(Thread.MAX_PRIORITY); m.start();
  }
  public static class Builder { AudioAttributes a; AudioFormat f; int buf, mode, perf;
    public Builder setAudioAttributes(AudioAttributes x){a=x;return this;} public Builder setAudioFormat(AudioFormat x){f=x;return this;}
    public Builder setBufferSizeInBytes(int b){buf=b;return this;} public Builder setTransferMode(int m){mode=m;return this;}
    public Builder setPerformanceMode(int p){perf=p;return this;} public AudioTrack build(){return new AudioTrack(this);} }
  public void play(){synchronized(lock){playing=true; lock.notifyAll();}}
  public void pause(){synchronized(lock){ if(qa.World.af && playing && avail>0) pausing=true; playing=false; lock.notifyAll();}}
  public void stop(){synchronized(lock){playing=false; lock.notifyAll();}}
  public void flush(){synchronized(lock){ if(!playing){ long until=System.currentTimeMillis()+200; while(pausing && System.currentTimeMillis()<until){ try{lock.wait(5);}catch(InterruptedException e){break;} }  qa.World.flushes++; qa.World.flushedFrames+=avail; avail=0; rpos=wpos; head=0; contentSinceFlush=false;} lock.notifyAll(); }}
  public void release(){synchronized(lock){released=true; playing=false; lock.notifyAll();}}
  public int setVolume(float v){ synchronized(lock){vol=v;} qa.World.volEvent(v); return 0; }
  public int getPlaybackHeadPosition(){ synchronized(lock){ return (int) head; } }
  // v38-merge: lipsync latency probe (AudioEngine uses getTimestamp); report frames already mixed out, now.
  public boolean getTimestamp(AudioTimestamp ts){ synchronized(lock){ if(!playing && head==0) return false; ts.framePosition=head; ts.nanoTime=System.nanoTime(); return true; } }
  public int getUnderrunCount(){ synchronized(lock){ return underrunCount; } }
  public int write(byte[] b,int off,int n){
    if (qa.World.trackWriteThread==null) qa.World.trackWriteThread=Thread.currentThread();
    int frames=n/2, done=0;
    synchronized(lock){
      while(done<frames){
        if(released) break;
        int space=cap-avail;
        if(space==0){ try{lock.wait(50);}catch(InterruptedException e){break;} continue; }
        int k=Math.min(space, frames-done);
        for(int i=0;i<k;i++){ int j=off+2*(done+i); short s=(short)((b[j]&0xff)|(b[j+1]<<8)); ring[wpos]=s; wpos=(wpos+1)%cap; qa.World.written(s); }
        avail+=k; done+=k;
      }
    }
    return done*2;
  }
  void mix(){
    int n=qa.World.mixMs*24; long t0=System.nanoTime(); qa.World.mixT0(t0); long k=0;
    while(true){
      long due=t0+k*qa.World.mixMs*1000000L; long w=due-System.nanoTime();
      if(w>0){ try{Thread.sleep(w/1000000L,(int)(w%1000000L));}catch(InterruptedException e){return;} }
      synchronized(lock){
        if(released) return;
        int m=0;
        if(pausing){ // AudioFlinger: pause ramps volume to 0 over one mix buffer
          m=Math.min(n,avail);
          for(int i=0;i<m;i++){ float v=curVol*(1f-(i+1)/(float)n); qa.World.out((short)Math.round(ring[rpos]*v)); rpos=(rpos+1)%cap; }
          avail-=m; head+=m; pausing=false; for(int i=m;i<n;i++) qa.World.out((short)0); lock.notifyAll(); k++; continue;
        }
        if(playing){
          int minFrames = (qa.World.af && prevReady) ? n : 1;
          m = avail>=minFrames ? Math.min(n,avail) : 0;
          prevReady = (m==n);
          for(int i=0;i<m;i++){ float v=curVol+(vol-curVol)*(i+1)/(float)n; qa.World.out((short)Math.round(ring[rpos]*v)); rpos=(rpos+1)%cap; }
          curVol=vol; avail-=m; head+=m; if(m>0) contentSinceFlush=true;
          if(m<n && contentSinceFlush) underrunCount++;
        }
        for(int i=m;i<n;i++) qa.World.out((short)0);
        lock.notifyAll();
      }
      k++;
    }
  }
}
