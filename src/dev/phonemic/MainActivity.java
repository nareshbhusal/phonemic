package dev.phonemic;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Two independent switches: microphone (phone to PC) and speaker (PC to phone),
 * plus the network settings. Everything else happens on the PC.
 */
public class MainActivity extends Activity {
    private LinearLayout root;
    private TextView micStatus;
    private Button micBtn;
    private CheckBox btBox;
    private TextView micRoute;
    private TextView spkStatus;
    private Button spkBtn;
    private CheckBox netBox;
    private EditText pw;
    private CheckBox showPw;
    private LinearLayout pwBox;
    private TextView netInfo;
    /** Mic start was requested but is waiting for the permission dialog. */
    private boolean pendingMic;
    /** Ask about notifications once per run of the app; Android also stops asking after refusals. */
    private boolean askedNotifications;
    private boolean askedBluetooth;

    /** Keeps the status lines current while the screen is showing. */
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            root.postDelayed(this, 1000);
        }
    };

    private final Runnable soon = new Runnable() {
        @Override
        public void run() {
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = dp(24);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        root.addView(heading("Microphone (phone to PC)"));
        micStatus = new TextView(this);
        micStatus.setTextSize(16);
        micBtn = new Button(this);
        micBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggleMic();
            }
        });
        root.addView(micStatus);
        root.addView(micBtn);
        btBox = new CheckBox(this);
        btBox.setText("Use the Bluetooth headset's microphone when one is connected");
        btBox.setChecked(Prefs.btMic(this));
        btBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean checked) {
                Prefs.setBtMic(MainActivity.this, checked); // takes effect within a second, even while streaming
                if (checked) {
                    requestPermissionsNow(false);
                }
                refreshUi();
            }
        });
        micRoute = new TextView(this);
        root.addView(btBox);
        root.addView(micRoute);

        root.addView(heading("Speaker (PC to phone)"));
        spkStatus = new TextView(this);
        spkStatus.setTextSize(16);
        spkBtn = new Button(this);
        spkBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggleSpeaker();
            }
        });
        root.addView(spkStatus);
        root.addView(spkBtn);

        root.addView(heading("Network (Wi-Fi or hotspot)"));
        netBox = new CheckBox(this);
        netBox.setText("Also accept connections over the network");
        netBox.setChecked(Prefs.networkEnabled(this));
        netBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean checked) {
                saveSettings();
                refreshUi();
            }
        });
        // The password stays hidden: masked, no keyboard suggestions, and only
        // shown at all while network mode is ticked. "Show" is a deliberate peek
        // and switches itself off whenever the app leaves the screen.
        pwBox = new LinearLayout(this);
        pwBox.setOrientation(LinearLayout.VERTICAL);
        pw = new EditText(this);
        pw.setSingleLine(true);
        pw.setHint("Password (same one on the PC)");
        pw.setText(Prefs.secret(this));
        showPw = new CheckBox(this);
        showPw.setText("Show password");
        showPw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean checked) {
                applyPasswordMask(checked);
            }
        });
        applyPasswordMask(false);
        pwBox.addView(pw);
        pwBox.addView(showPw);
        netInfo = new TextView(this);
        root.addView(netBox);
        root.addView(pwBox);
        root.addView(netInfo);

        TextView help = new TextView(this);
        help.setPadding(0, pad, 0, 0);
        help.setText("On the PC:\n\n"
                + "  ./pc-mic.sh       phone mic to PC\n"
                + "  ./pc-speaker.sh   PC sound to phone\n\n"
                + "They use USB when the phone is attached through adb, and the network "
                + "otherwise (or force it with --net). Use either or both, in separate terminals.");
        root.addView(help);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setClipToPadding(false);
            EdgeToEdge.apply(scroll); // Android 15+ draws behind the system bars
        }
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ticker.run();
    }

    @Override
    protected void onPause() {
        saveSettings();
        showPw.setChecked(false); // cover the password again
        root.removeCallbacks(ticker);
        root.removeCallbacks(soon);
        super.onPause();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(20);
        t.setPadding(0, dp(16), 0, dp(4));
        return t;
    }

    private void applyPasswordMask(boolean show) {
        int variation = show
                ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD;
        pw.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        pw.setSelection(pw.getText().length());
    }

    private void saveSettings() {
        Prefs.save(this, netBox.isChecked(), pw.getText().toString().trim());
    }

    private boolean hasMicPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotificationPermission() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Asks for what is missing in one dialog: the microphone (only when asked for),
     * on Android 13+ permission to show the service notification, and on Android 12+
     * Bluetooth access when the Bluetooth microphone is switched on (each once).
     * Only the microphone blocks anything: without notifications the service still
     * runs (Android just hides its notification), and without Bluetooth the phone's
     * own microphone is used.
     */
    private void requestPermissionsNow(boolean needMic) {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        List<String> need = new ArrayList<String>();
        if (needMic && !hasMicPermission()) {
            need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (!hasNotificationPermission() && !askedNotifications) {
            askedNotifications = true;
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        // Android 12+ wants this for Bluetooth headsets. Never blocks anything:
        // if refused, the phone's own microphone is used.
        if (Build.VERSION.SDK_INT >= 31 && btBox.isChecked() && !askedBluetooth
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            askedBluetooth = true;
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (pendingMic) {
            pendingMic = false;
            if (hasMicPermission() && !MicService.running) {
                startMic(); // the user just said yes to the microphone: carry on
            }
        }
        refreshUi();
    }

    private void startCompat(Intent svc) {
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
    }

    private void onToggleMic() {
        if (MicService.running) {
            stopService(new Intent(this, MicService.class));
            // The service flips its flag asynchronously, so look again shortly.
            root.postDelayed(soon, 300);
        } else if (!hasMicPermission()) {
            // Android 14+ refuses to start a microphone service without this
            // permission, so wait for the answer before starting.
            pendingMic = true;
            requestPermissionsNow(true);
        } else {
            requestPermissionsNow(false); // notifications, once; does not wait
            startMic();
        }
    }

    private void startMic() {
        saveSettings(); // the service reads the network settings when it starts
        startCompat(new Intent(this, MicService.class));
        root.postDelayed(soon, 300);
    }

    private void onToggleSpeaker() {
        Intent svc = new Intent(this, SpeakerService.class);
        if (SpeakerService.running) {
            stopService(svc);
        } else {
            requestPermissionsNow(false);
            saveSettings();
            startCompat(svc);
        }
        root.postDelayed(soon, 300);
    }

    private static String listening(boolean network) {
        return network ? "\nListening: network and USB" : "\nListening: USB only";
    }

    /** IPv4 addresses of the phone, so you can see which one the PC should use. */
    private static String addresses() {
        StringBuilder sb = new StringBuilder();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (ni.isLoopback() || !ni.isUp()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        if (sb.length() > 0) {
                            sb.append("\n");
                        }
                        sb.append("  ").append(a.getHostAddress())
                                .append("  (").append(ni.getName()).append(")");
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return sb.length() == 0 ? "  none (not on a network)" : sb.toString();
    }

    private String btNote() {
        return btBox.isChecked()
                ? "\n\nThe headset's microphone puts it into phone-call mode: its sound is lower quality, "
                + "and sound played to the headset, speaker mode included, drops to the same quality "
                + "while that is on. Untick the box to keep using the phone's own microphone."
                : "";
    }

    private void refreshUi() {
        if (MicService.running) {
            String problem = MicService.problem;
            micStatus.setText((MicService.streaming ? "Streaming to the PC" : "Running, waiting for the PC")
                    + listening(MicService.network)
                    + (problem != null ? "\nProblem: " + problem : ""));
            micBtn.setText("Stop microphone");
            String route = MicService.route;
            micRoute.setText((route != null ? "Microphone in use: " + route : "") + btNote());
        } else {
            micStatus.setText(hasMicPermission()
                    ? "Stopped"
                    : "Stopped (Start will ask for microphone permission)");
            micBtn.setText("Start microphone");
            micRoute.setText("Microphones Android sees: " + BluetoothMic.describeInputs(this) + btNote());
        }

        if (SpeakerService.running) {
            spkStatus.setText((SpeakerService.streaming ? "Playing from the PC" : "Running, waiting for the PC")
                    + listening(SpeakerService.network));
            spkBtn.setText("Stop speaker");
        } else {
            spkStatus.setText("Stopped");
            spkBtn.setText("Start speaker");
        }

        pwBox.setVisibility(netBox.isChecked() ? View.VISIBLE : View.GONE);

        StringBuilder sb = new StringBuilder();
        if (netBox.isChecked() && pw.getText().toString().trim().length() == 0) {
            sb.append("Enter a password to turn network mode on.\n\n");
        }
        sb.append("Phone address:\n").append(addresses());
        sb.append("\n\nNetwork changes apply the next time you start the microphone or speaker.");

        netInfo.setText(sb.toString());
    }
}
