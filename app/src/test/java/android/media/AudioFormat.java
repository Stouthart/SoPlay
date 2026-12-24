package android.media;

public final class AudioFormat {
    public static final int ENCODING_PCM_16BIT = 2, ENCODING_PCM_FLOAT = 4, ENCODING_PCM_24BIT_PACKED = 21, ENCODING_PCM_32BIT = 22;
    int rate;

    public static class Builder {
        private final AudioFormat format = new AudioFormat();
        public Builder setSampleRate(int rate) { format.rate = rate; return this; }
        public Builder setEncoding(int encoding) { return this; }
        public Builder setChannelMask(int mask) { return this; }
        public AudioFormat build() { return format; }
    }
}
