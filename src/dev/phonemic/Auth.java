package dev.phonemic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Shared-password check for connections that arrive over the network.
 *
 * Challenge/response, so the password itself never crosses the wire (and a
 * PC probing the network for the phone cannot leak it to the wrong host):
 *
 *   phone -> PC : "PHONEMIC1 <nonce>\n"              (nonce = 32 hex chars)
 *   PC -> phone : "<sha256-hex of nonce + ":" + password>\n"
 *   phone -> PC : "OK\n"                              (then the audio stream)
 *
 * Connections from the phone's own loopback address (the adb forward path)
 * skip all of this, so USB mode works exactly as before.
 *
 * This proves the PC knows the password. It does not encrypt the audio.
 */
final class Auth {
    static final String BANNER = "PHONEMIC1";
    private static final int HANDSHAKE_TIMEOUT_MS = 3000;
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Auth() {
    }

    /** True if this client may be served. */
    static boolean accept(Socket s, String secret) throws IOException {
        if (s.getInetAddress().isLoopbackAddress()) {
            return true;
        }
        return verify(s, secret);
    }

    /** Runs the handshake unconditionally. Visible for testing. */
    static boolean verify(Socket s, String secret) throws IOException {
        if (secret == null || secret.length() == 0) {
            return false; // network mode without a password never lets anyone in
        }
        byte[] raw = new byte[16];
        RNG.nextBytes(raw);
        String nonce = hex(raw);

        OutputStream out = s.getOutputStream();
        out.write((BANNER + " " + nonce + "\n").getBytes("US-ASCII"));
        out.flush();

        String line;
        int oldTimeout = s.getSoTimeout();
        s.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        try {
            line = readLine(s.getInputStream(), 80);
        } catch (SocketTimeoutException e) {
            return false;
        } finally {
            s.setSoTimeout(oldTimeout);
        }
        if (line == null) {
            return false; // peer hung up, e.g. a discovery probe that only wanted the banner
        }

        byte[] expected = sha256Hex(nonce + ":" + secret).getBytes("US-ASCII");
        if (!MessageDigest.isEqual(expected, line.getBytes("US-ASCII"))) {
            try {
                Thread.sleep(1000); // slow down password guessing
            } catch (InterruptedException ignored) {
            }
            return false;
        }
        out.write("OK\n".getBytes("US-ASCII"));
        out.flush();
        return true;
    }

    /** Reads one line a byte at a time, so no audio bytes are consumed by accident. */
    private static String readLine(InputStream in, int max) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < max) {
            int c = in.read();
            if (c < 0) {
                return null;
            }
            if (c == '\n') {
                return sb.toString();
            }
            if (c != '\r') {
                sb.append((char) c);
            }
        }
        return sb.toString(); // too long to be a valid answer; will not match
    }

    static String sha256Hex(String s) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(s.getBytes("UTF-8")));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable: " + e);
        }
    }

    private static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[i * 2] = HEX[(b[i] >> 4) & 0xf];
            c[i * 2 + 1] = HEX[b[i] & 0xf];
        }
        return new String(c);
    }
}
