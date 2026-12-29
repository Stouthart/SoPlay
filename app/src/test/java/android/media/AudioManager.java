package android.media;

import java.util.List;

/** Grants the audio focus, unless a test has it refuse, and knows of no output but Android's mixer. */
public class AudioManager {
    public interface OnAudioFocusChangeListener { void onAudioFocusChange(int change); }

    public volatile boolean refuses; // As while another app holds the audio

    public int requestAudioFocus(AudioFocusRequest r) { return refuses ? 0 : 1; }
    public int abandonAudioFocusRequest(AudioFocusRequest r) { return 1; }
    public List<AudioDeviceInfo> getAudioDevicesForAttributes(AudioAttributes a) { return List.of(); }
    public static int getDirectPlaybackSupport(AudioFormat f, AudioAttributes a) { return 0; }
}
