package android.media;
public class AudioAttributes { public static final int USAGE_ASSISTANT=16, USAGE_VOICE_COMMUNICATION=2, CONTENT_TYPE_SPEECH=1;
  public int usage, ct;
  public static class Builder { AudioAttributes a=new AudioAttributes();
    public Builder setUsage(int u){a.usage=u;return this;} public Builder setContentType(int c){a.ct=c;return this;} public AudioAttributes build(){return a;} } }
