package android.media;

public final class AudioFocusRequest {
    public static final class Builder {
        public Builder(int gain) {}
        public Builder setAudioAttributes(AudioAttributes a) { return this; }
        public Builder setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener l) { return this; }
        public AudioFocusRequest build() { return new AudioFocusRequest(); }
    }
}
