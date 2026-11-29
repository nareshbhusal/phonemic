package dev.phonemic;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * While a client is connected, records the microphone and streams raw PCM
 * (16-bit little-endian, mono, SAMPLE_RATE Hz) to it. The mic is only open
 * while someone is connected.
 */
public class MicService extends BridgeService {
    static final int PORT = 5000;
    static final int SAMPLE_RATE = 44100; // the one rate every device must support

    /** Read by MainActivity for the status line. */
    static volatile boolean running = false;
    static volatile boolean streaming = false;
    static volatile boolean network = false;
    /** Why the microphone is not delivering sound (null = fine). Shown in the app. */
    static volatile String problem = null;

    /** About 3 s of exact zeros: Android 9+ does this to an app whose mic is taken by another. */
    private static final int SILENT_CHUNKS = 260;

    @Override
    protected int port() {
        return PORT;
    }

    @Override
    protected int notificationId() {
        return 1;
    }

    @Override
    protected String label() {
        return "Mic";
    }

    @Override
    protected void publish(boolean r, boolean s, boolean n) {
        running = r;
        streaming = s;
        network = n;
        if (!r) {
            problem = null;
        }
    }

    @Override
    protected void handle(Socket client) throws IOException {
        // If the network stalls, drop audio instead of queueing seconds of it
        // to be delivered late once the link comes back.
        client.setSendBufferSize(16 * 1024);

        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            throw new IOException("audio config not supported (getMinBufferSize=" + minBuf + ")");
        }
        AudioRecord rec = new AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            problem = "Cannot open the microphone: permission denied, or another app / a call has it.";
            throw new IOException("AudioRecord did not initialize (permission denied, or mic busy?)");
        }
        try {
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                problem = "Cannot start recording: another app or a call has the microphone.";
                throw new IOException("AudioRecord did not start (mic busy?)");
            }
            problem = null;
            setStreaming(true);
            OutputStream out = client.getOutputStream();
            byte[] buf = new byte[1024]; // ~12 ms of audio per chunk
            int silent = 0;
            while (!stop) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) {
                    problem = "The microphone was taken by another app or a call.";
                    throw new IOException("AudioRecord.read returned " + n);
                }
                if (allZero(buf, n)) {
                    if (++silent == SILENT_CHUNKS) {
                        problem = "The microphone is returning silence: another app or a call may have it.";
                    }
                } else if (silent > 0) {
                    silent = 0;
                    problem = null;
                }
                out.write(buf, 0, n);
            }
        } finally {
            try {
                rec.stop();
            } catch (IllegalStateException ignored) {
            }
            rec.release();
        }
    }

    private static boolean allZero(byte[] b, int n) {
        for (int i = 0; i < n; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
