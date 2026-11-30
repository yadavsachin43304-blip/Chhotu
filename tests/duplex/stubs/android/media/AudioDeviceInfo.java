package android.media;
public class AudioDeviceInfo { public static final int TYPE_BUILTIN_EARPIECE=1,TYPE_BUILTIN_SPEAKER=2,TYPE_WIRED_HEADSET=3,TYPE_WIRED_HEADPHONES=4,TYPE_BLUETOOTH_A2DP=8,TYPE_BLUETOOTH_SCO=7,TYPE_USB_HEADSET=22;
  final int type; public AudioDeviceInfo(){type=2;} public AudioDeviceInfo(int t){type=t;} public int getType(){return type;} }
