package dev.phonemic;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.util.Log;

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

    /** Which microphone is in use right now; shown in the app. */
    static volatile String route = null;

    private static final String TAG = "PhoneMic";
    /** How often to look for a headset appearing or going away. */
    private static final long ROUTE_CHECK_MS = 1000;
    /** After the headset's voice link fails to start, wait this long before trying again. */
    private static final long BT_RETRY_MS = 30000;
    private volatile long btRetryAt = 0;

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
            route = null;
        }
    }

    @Override
    protected void handle(Socket client) throws IOException {
        // If the network stalls, drop audio instead of queueing seconds of it
        // to be delivered late once the link comes back.
        client.setSendBufferSize(16 * 1024);
        OutputStream out = client.getOutputStream();

        // One pass per microphone route. capture() returns when the route should
        // change (a Bluetooth headset appeared or went away, or the setting was
        // flipped), and the loop then reopens the microphone on the new route
        // without dropping the connection to the PC.
        while (!stop) {
            BluetoothMic bt = null;
            if (wantBluetooth()) {
                route = "connecting to the Bluetooth headset...";
                bt = BluetoothMic.open(this);
                if (bt == null) {
                    // Do not retry every second: bringing the link up takes seconds.
                    btRetryAt = SystemClock.elapsedRealtime() + BT_RETRY_MS;
                    Log.w(TAG, "Bluetooth headset microphone did not start; using the phone microphone");
                }
            }
            try {
                capture(out, bt);
            } finally {
                if (bt != null) {
                    bt.close();
                }
            }
        }
    }

    /** Should the Bluetooth headset's microphone be used right now? */
    private boolean wantBluetooth() {
        return Prefs.btMic(this)
                && SystemClock.elapsedRealtime() >= btRetryAt
                && BluetoothMic.headsetPresent(this);
    }

    /** Opens a recorder and returns it already recording, or null. */
    private AudioRecord openRecorder(int source, int rate) {
        int minBuf = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            return null;
        }
        AudioRecord r = new AudioRecord(
                source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            return null;
        }
        try {
            r.startRecording();
        } catch (IllegalStateException e) {
            r.release();
            return null;
        }
        if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            r.release();
            return null;
        }
        return r;
    }

    /**
     * Streams one microphone route to the PC: the Bluetooth headset when bt is
     * given, else the phone's own microphone. Returns when the route should change.
     */
    private void capture(OutputStream out, BluetoothMic bt) throws IOException {
        AudioRecord rec = null;
        int rate = SAMPLE_RATE;
        if (bt != null) {
            // The headset's link is 16 kHz or 8 kHz; the PC side always gets 44.1 kHz.
            for (int r : BluetoothMic.RATES) {
                rec = openRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, r);
                if (rec != null) {
                    rate = r;
                    break;
                }
            }
            if (rec == null) {
                btRetryAt = SystemClock.elapsedRealtime() + BT_RETRY_MS;
                return; // the loop in handle() carries on with the phone microphone
            }
        } else {
            rec = openRecorder(MediaRecorder.AudioSource.MIC, SAMPLE_RATE);
            if (rec == null) {
                problem = "Cannot open the microphone: permission denied, or another app / a call has it.";
                throw new IOException("AudioRecord did not start (permission denied, or mic busy?)");
            }
        }

        try {
            problem = null;
            route = bt != null
                    ? "Bluetooth headset (" + (rate / 1000) + " kHz voice link)"
                    : "phone microphone";
            setStreaming(true);

            int chunk = 2 * (rate / 80); // about 12 ms of audio per read
            byte[] buf = new byte[chunk];
            Upsampler up = rate == SAMPLE_RATE ? null : new Upsampler(rate, SAMPLE_RATE);
            byte[] converted = up == null ? null : new byte[up.maxOutBytes(chunk)];
            int silent = 0;
            long nextCheck = SystemClock.elapsedRealtime() + ROUTE_CHECK_MS;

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
                if (up == null) {
                    out.write(buf, 0, n);
                } else {
                    out.write(converted, 0, up.process(buf, n, converted));
                }

                long now = SystemClock.elapsedRealtime();
                if (now >= nextCheck) {
                    nextCheck = now + ROUTE_CHECK_MS;
                    if (wantBluetooth() != (bt != null)) {
                        return; // switch route
                    }
                }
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
