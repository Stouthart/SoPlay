package android.media;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/** An output that plays 16-bit stereo in real time, to nowhere: what is written waits its turn in the buffer. */
public class AudioTrack {
    private static final int FRAME = 4;
    private static final int ERROR_DEAD_OBJECT = -6;
    public static final AtomicBoolean UNDERRUN_NEXT_WRITE = new AtomicBoolean(); // A test's: the next write ran dry
    public static final AtomicBoolean LOSE_NEXT_WRITE = new AtomicBoolean(); // A test's: Android lets go of the stream
    private final int rate;
    private final int size;
    private long waiting;
    private long at; // When waiting was right
    private boolean playing;
    private int underruns;

    private AudioTrack(int rate, int size) { this.rate = rate; this.size = size; }

    public static int getMinBufferSize(int rate, int mask, int encoding) { return rate / 10 * FRAME; }

    private void run() {
        long now = System.nanoTime();
        long played = playing ? Math.min(waiting, (now - at) * rate / 1_000_000_000 * FRAME) : 0;
        waiting -= played;
        if (played > 0 || !playing || waiting == 0) at = now; // Else less than a frame: it counts at the next look
    }

    public synchronized void play() { run(); playing = true; }
    public synchronized void pause() { run(); playing = false; notifyAll(); }
    public synchronized void flush() { waiting = 0; notifyAll(); }
    public synchronized void release() { pause(); }
    public synchronized int getUnderrunCount() { return underruns; }

    /** Blocks while the buffer is full, until a pause. */
    public synchronized int write(ByteBuffer b, int n, int mode) {
        if (LOSE_NEXT_WRITE.getAndSet(false)) return ERROR_DEAD_OBJECT;
        if (UNDERRUN_NEXT_WRITE.getAndSet(false)) underruns++;
        int done = 0;
        for (run(); done < n && playing; run()) {
            int k = (int) Math.min(size - waiting, n - done);
            if (k > 0) {
                b.position(b.position() + k);
                waiting += k;
                done += k;
            } else try {
                wait(5);
            } catch (InterruptedException e) {
                break;
            }
        }
        return done;
    }

    public static class Builder {
        private int rate;
        private int size;
        public Builder setAudioAttributes(AudioAttributes a) { return this; }
        public Builder setAudioFormat(AudioFormat f) { rate = f.rate; return this; }
        public Builder setTransferMode(int mode) { return this; }
        public Builder setBufferSizeInBytes(int bytes) { size = bytes; return this; }
        public AudioTrack build() { return new AudioTrack(rate, size); }
    }
}
