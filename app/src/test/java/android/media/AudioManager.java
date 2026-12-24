package android.media;

import java.util.List;

/** Grants the audio focus, and knows of no output but Android's mixer. */
public class AudioManager {
    public interface OnAudioFocusChangeListener { void onAudioFocusChange(int change); }

    public int requestAudioFocus(AudioFocusRequest r) { return 1; }
    public int abandonAudioFocusRequest(AudioFocusRequest r) { return 1; }
    public List<AudioDeviceInfo> getAudioDevicesForAttributes(AudioAttributes a) { return List.of(); }
    public static int getDirectPlaybackSupport(AudioFormat f, AudioAttributes a) { return 0; }
}
