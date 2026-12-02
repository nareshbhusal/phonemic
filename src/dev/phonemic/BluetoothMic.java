package dev.phonemic;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.util.Log;

import java.util.List;

/**
 * Makes Android record from a connected Bluetooth headset's microphone instead of
 * the phone's own. Android does not do that by itself: an app has to bring up the
 * headset's voice link (SCO) first, and has to record from the VOICE_COMMUNICATION
 * source while it is up.
 *
 * Android 12+ routes this with setCommunicationDevice(); older versions use
 * startBluetoothSco(). The voice link is narrow-band (8 kHz) or wide-band (16 kHz)
 * audio, and while it is up Android also plays sound to the headset over it, at
 * the same call quality.
 */
final class BluetoothMic {
    private static final String TAG = "PhoneMic";

    /** Sample rates to try for recording over the voice link, best first. */
    static final int[] RATES = {16000, 8000};

    private final AudioManager am;
    private final boolean modern;

    private BluetoothMic(AudioManager am, boolean modern) {
        this.am = am;
        this.modern = modern;
    }

    private static AudioManager audio(Context c) {
        return (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    }

    private static boolean isBluetoothInput(int type) {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET);
    }

    /**
     * Is a Bluetooth headset with a microphone connected right now? Needs Android
     * 6+: older versions give no way to ask without extra permissions.
     */
    static boolean headsetPresent(Context c) {
        if (Build.VERSION.SDK_INT < 23) {
            return false;
        }
        try {
            for (AudioDeviceInfo d : audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (isBluetoothInput(d.getType())) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "listing audio inputs failed: " + e);
        }
        return false;
    }

    /** Brings up the headset's microphone link. Returns null if there is none or it did not come up. */
    static BluetoothMic open(Context c) {
        AudioManager am = audio(c);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                return openModern(am);
            }
            return openLegacy(c, am);
        } catch (RuntimeException e) { // SecurityException when Bluetooth permission is refused
            Log.w(TAG, "Bluetooth microphone failed: " + e);
            return null;
        }
    }

    private static BluetoothMic openModern(AudioManager am) {
        AudioDeviceInfo target = null;
        List<AudioDeviceInfo> devices = am.getAvailableCommunicationDevices();
        for (AudioDeviceInfo d : devices) {
            if (isBluetoothInput(d.getType())) {
                target = d;
                break;
            }
        }
        if (target == null || !am.setCommunicationDevice(target)) {
            return null;
        }
        // The call returns before the voice link is up; give it a moment.
        for (int i = 0; i < 30; i++) {
            AudioDeviceInfo now = am.getCommunicationDevice();
            if (now != null && isBluetoothInput(now.getType())) {
                sleep(600);
                return new BluetoothMic(am, true);
            }
            sleep(100);
        }
        am.clearCommunicationDevice();
        return null;
    }

    @SuppressWarnings("deprecation") // startBluetoothSco: the only way before Android 12
    private static BluetoothMic openLegacy(Context c, AudioManager am) {
        if (!am.isBluetoothScoAvailableOffCall()) {
            return null;
        }
        am.startBluetoothSco();
        am.setBluetoothScoOn(true);
        for (int i = 0; i < 40; i++) { // up to 4 s
            if (scoConnected(c)) {
                return new BluetoothMic(am, false);
            }
            sleep(100);
        }
        am.setBluetoothScoOn(false);
        am.stopBluetoothSco();
        return null;
    }

    /** The state broadcast is sticky, so registering without a receiver reads the latest one. */
    private static boolean scoConnected(Context c) {
        Intent last = c.registerReceiver(null,
                new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED));
        return last != null && last.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                == AudioManager.SCO_AUDIO_STATE_CONNECTED;
    }

    @SuppressWarnings("deprecation")
    void close() {
        try {
            if (modern) {
                am.clearCommunicationDevice();
            } else {
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "closing the Bluetooth microphone failed: " + e);
        }
    }

    /** The audio inputs Android currently lists, in words, for the status line. */
    static String describeInputs(Context c) {
        if (Build.VERSION.SDK_INT < 23) {
            return "phone microphone";
        }
        StringBuilder sb = new StringBuilder();
        try {
            for (AudioDeviceInfo d : audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                String label;
                switch (d.getType()) {
                    case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                        label = "phone microphone";
                        break;
                    case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                        label = "Bluetooth headset";
                        break;
                    case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                        label = "wired headset";
                        break;
                    case AudioDeviceInfo.TYPE_USB_DEVICE:
                    case AudioDeviceInfo.TYPE_USB_HEADSET:
                        label = "USB audio";
                        break;
                    default:
                        label = (Build.VERSION.SDK_INT >= 31
                                && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET)
                                ? "Bluetooth LE headset" : "other input (type " + d.getType() + ")";
                }
                if (sb.indexOf(label) < 0) {
                    if (sb.length() > 0) {
                        sb.append(", ");
                    }
                    sb.append(label);
                }
            }
        } catch (RuntimeException e) {
            return "unknown";
        }
        return sb.length() == 0 ? "none found" : sb.toString();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
