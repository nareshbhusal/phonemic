package dev.phonemic;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;

/**
 * Mirror image of MicService. While a client is connected it plays the raw PCM
 * it receives (16-bit little-endian, stereo, SAMPLE_RATE Hz) through the
 * phone's speaker or headphones.
 *
 * Latency control: the AudioTrack buffer is kept small, and if the PC runs
 * ahead (clock drift, a stalled network catching up) the backlog is trimmed
 * instead of being allowed to grow into seconds of delay. A trim is a tiny
 * click, and it is rare.
 */
public class SpeakerService extends BridgeService {
    static final int PORT = 5001;
    static final int SAMPLE_RATE = 48000; // most phones run their audio hardware at 48 kHz
    static final int FRAME_BYTES = 4;     // 16-bit stereo
    static final int BYTES_PER_MS = SAMPLE_RATE / 1000 * FRAME_BYTES; // 192

    static final int TRACK_BUFFER_BYTES = 40 * BYTES_PER_MS; // AudioTrack buffer: 40 ms
    static final int MAX_BACKLOG_BYTES = 120 * BYTES_PER_MS; // above this, trim ...
    static final int TARGET_BACKLOG_BYTES = 40 * BYTES_PER_MS; // ... down to this

    /** Read by MainActivity for the status line. */
    static volatile boolean running = false;
    static volatile boolean streaming = false;
    static volatile boolean network = false;

    @Override
    protected int port() {
        return PORT;
    }

    @Override
    protected int notificationId() {
        return 2;
    }

    @Override
    protected String label() {
        return "Speaker";
    }

    @Override
    protected void publish(boolean r, boolean s, boolean n) {
        running = r;
        streaming = s;
        network = n;
    }

    private AudioTrack createTrack(int bufBytes) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
        }
        return new AudioTrack(AudioManager.STREAM_MUSIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                bufBytes, AudioTrack.MODE_STREAM);
    }

    @Override
    protected void handle(Socket client) throws IOException {
        int minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            throw new IOException("audio config not supported (getMinBufferSize=" + minBuf + ")");
        }
        AudioTrack track = createTrack(Math.max(minBuf, TRACK_BUFFER_BYTES));
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            track.release();
            throw new IOException("AudioTrack did not initialize");
        }
        try {
            InputStream in = client.getInputStream();
            byte[] buf = new byte[4096];
            byte[] scratch = new byte[4096];
            int pending = 0; // bytes at the start of buf that are not yet a whole frame

            track.play();
            setStreaming(true);
            while (!stop) {
                int n = in.read(buf, pending, buf.length - pending);
                if (n < 0) {
                    break; // PC closed the connection
                }
                pending += n;

                // Only ever hand AudioTrack whole frames, or left/right would
                // swap for the rest of the stream.
                int usable = pending - (pending % FRAME_BYTES);
                if (usable > 0) {
                    int written = track.write(buf, 0, usable);
                    if (written < 0) {
                        throw new IOException("AudioTrack.write returned " + written);
                    }
                    pending -= usable;
                    System.arraycopy(buf, usable, buf, 0, pending);
                }

                // If we are falling behind, drop the oldest audio. The amount
                // is a multiple of the frame size so alignment is preserved.
                int avail = in.available();
                if (avail > MAX_BACKLOG_BYTES) {
                    int toDrop = avail - TARGET_BACKLOG_BYTES;
                    toDrop -= toDrop % FRAME_BYTES;
                    while (toDrop > 0) {
                        int r = in.read(scratch, 0, Math.min(scratch.length, toDrop));
                        if (r < 0) {
                            throw new IOException("connection closed while trimming");
                        }
                        toDrop -= r;
                    }
                }
            }
        } finally {
            try {
                track.pause();
                track.flush();
            } catch (IllegalStateException ignored) {
            }
            track.release();
        }
    }
}
