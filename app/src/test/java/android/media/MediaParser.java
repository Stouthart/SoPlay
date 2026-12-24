package android.media;

import android.util.Pair;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Reads files of the tests' own kind: the sample rate (4 bytes), then 16-bit stereo, given out by 4 KB. */
public final class MediaParser {
    private static final int HEAD = 4;
    private static final int FRAME = 4;

    public interface InputReader {
        int read(byte[] buffer, int offset, int size) throws IOException;
        long getPosition();
        long getLength();
    }

    public interface SeekableInputReader extends InputReader { void seekToPosition(long position); }

    public interface OutputConsumer {
        void onSeekMapFound(SeekMap map);
        void onTrackCountFound(int count);
        void onTrackDataFound(int track, TrackData data);
        void onSampleDataFound(int track, InputReader input) throws IOException;
        void onSampleCompleted(int track, long timeUs, int flags, int size, int offset, MediaCodec.CryptoInfo crypto);
    }

    public static final class TrackData {
        public final MediaFormat mediaFormat;
        private TrackData(MediaFormat format) { mediaFormat = format; }
    }

    public static final class SeekPoint {
        public final long timeMicros;
        public final long position;
        private SeekPoint(long frame, int rate) { timeMicros = frame * 1_000_000 / rate; position = HEAD + frame * FRAME; }
    }

    public static final class SeekMap {
        private final int rate;
        private final long frames;
        private SeekMap(int rate, long length) { this.rate = rate; frames = (length - HEAD) / FRAME; }
        public boolean isSeekable() { return true; }
        public long getDurationMicros() { return frames * 1_000_000 / rate; }
        public Pair<SeekPoint, SeekPoint> getSeekPoints(long us) {
            SeekPoint p = new SeekPoint(Math.min(us * rate / 1_000_000, frames), rate);
            return new Pair<>(p, p);
        }
    }

    public static class ParsingException extends IOException {}

    private final OutputConsumer consumer;
    private int rate;
    private long frame;

    private MediaParser(OutputConsumer consumer) { this.consumer = consumer; }

    public static MediaParser create(OutputConsumer consumer, String... names) { return new MediaParser(consumer); }
    public MediaParser setParameter(String name, Object value) { return this; }
    public String getParserName() { return "android.media.mediaparser.WavParser"; }
    public void seek(SeekPoint p) { frame = (p.position - HEAD) / FRAME; }
    public void release() {}

    public boolean advance(SeekableInputReader input) throws IOException {
        byte[] data = new byte[rate == 0 ? HEAD : 4096];
        int size = 0;
        for (int n = 0; n >= 0 && size < data.length; n = input.read(data, size, data.length - size)) size += n;
        if (size == 0) return false;
        if (rate == 0) {
            rate = ByteBuffer.wrap(data).getInt();
            consumer.onSeekMapFound(new SeekMap(rate, input.getLength()));
            MediaFormat format = new MediaFormat();
            format.setString("mime", "audio/raw");
            format.setInteger("sample-rate", rate);
            format.setInteger("channel-count", 2);
            consumer.onTrackDataFound(0, new TrackData(format));
            return true;
        }
        ByteBuffer sample = ByteBuffer.wrap(data, 0, size);
        while (sample.hasRemaining()) consumer.onSampleDataFound(0, new InputReader() {
            public int read(byte[] buffer, int offset, int most) {
                int n = Math.min(most, sample.remaining());
                sample.get(buffer, offset, n);
                return n;
            }
            public long getPosition() { return sample.position(); }
            public long getLength() { return sample.limit(); }
        });
        consumer.onSampleCompleted(0, frame * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME, size, 0, null);
        frame += size / FRAME;
        return true;
    }
}
