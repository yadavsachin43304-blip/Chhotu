package android.media;
/** Fake AudioManager: records mode / speaker / communication-device calls (v37-duplex QA). */
public class AudioManager { public static final int STREAM_MUSIC=3, STREAM_VOICE_CALL=0, MODE_IN_COMMUNICATION=3, MODE_NORMAL=0, GET_DEVICES_OUTPUTS=2;
  public static volatile int mode=MODE_NORMAL; public static volatile boolean speaker=false; public static volatile AudioDeviceInfo commDev=null;
  public static final java.util.List<String> CALLS=java.util.Collections.synchronizedList(new java.util.ArrayList<>());
  public int getStreamMaxVolume(int s){return 15;} public int getStreamVolume(int s){return 10;} public void setStreamVolume(int s,int v,int f){}
  public int getMode(){return mode;} public void setMode(int m){mode=m; CALLS.add("mode="+m);}
  public boolean isSpeakerphoneOn(){return speaker;} public void setSpeakerphoneOn(boolean b){speaker=b; CALLS.add("speaker="+b);}
  public AudioDeviceInfo[] getDevices(int f){return new AudioDeviceInfo[0];}
  public java.util.List<AudioDeviceInfo> getAvailableCommunicationDevices(){ java.util.List<AudioDeviceInfo> l=new java.util.ArrayList<>(); l.add(new AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)); l.add(new AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)); return l; }
  public boolean setCommunicationDevice(AudioDeviceInfo d){commDev=d; CALLS.add("commDev="+d.getType()); return true;}
  public void clearCommunicationDevice(){commDev=null; CALLS.add("commDev=clear");} }
