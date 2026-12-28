package local.bravia.root;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * Minimal ADB client (loopback 127.0.0.1:5555) that authenticates with the
 * embedded, already-authorized RSA key and runs "shell:bugreportz" as the
 * shell user. bugreportz triggers init's dumpstate service (root), which
 * loads the patched libdumpstateutil.so and runs the root payload.
 */
public final class AdbTrigger {
    static final String TAG = "BraviaRoot";
    static final int CMD_CNXN = 0x4e584e43;
    static final int CMD_AUTH = 0x48545541;
    static final int CMD_OPEN = 0x4e45504f;
    static final int CMD_OKAY = 0x59414b4f;
    static final int CMD_CLSE = 0x45534c43;
    static final int CMD_WRTE = 0x45545257;
    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int A_VERSION = 0x01000000;
    static final int MAX_PAYLOAD = 256 * 1024;
    /** DER DigestInfo(SHA-1) prefix: adb signs DigestInfo || token (token is the 20-byte digest). */
    static final byte[] SHA1_DIGEST_INFO = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    static final class Packet {
        int cmd, a0, a1;
        byte[] data;
    }

    static PrivateKey loadKey(Context ctx) throws Exception {
        InputStream in = ctx.getAssets().open("adbkey");
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        String pem = new String(bo.toByteArray(), StandardCharsets.US_ASCII);
        StringBuilder sb = new StringBuilder();
        for (String line : pem.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("-----")) continue;
            sb.append(line);
        }
        byte[] der = Base64.decode(sb.toString(), Base64.DEFAULT);
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    static void send(OutputStream out, int cmd, int a0, int a1, byte[] data) throws IOException {
        if (data == null) data = new byte[0];
        int sum = 0;
        for (byte b : data) sum += (b & 0xff);
        ByteBuffer bb = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd); bb.putInt(a0); bb.putInt(a1); bb.putInt(data.length); bb.putInt(sum); bb.putInt(~cmd);
        bb.put(data);
        out.write(bb.array());
        out.flush();
    }

    static void readFully(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }

    static Packet read(InputStream in) throws IOException {
        byte[] h = new byte[24];
        readFully(in, h);
        ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Packet p = new Packet();
        p.cmd = bb.getInt(); p.a0 = bb.getInt(); p.a1 = bb.getInt();
        int len = bb.getInt();
        bb.getInt();
        int magic = bb.getInt();
        if (magic != ~p.cmd) throw new IOException("bad magic");
        if (len < 0 || len > 4 * 1024 * 1024) throw new IOException("bad len " + len);
        p.data = new byte[len];
        if (len > 0) readFully(in, p.data);
        return p;
    }

    public static String trigger(Context ctx) {
        Socket s = null;
        try {
            PrivateKey key = loadKey(ctx);
            IOException last = null;
            for (int attempt = 0; attempt < 5 && s == null; attempt++) {
                Socket cand = new Socket();
                try {
                    cand.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
                    s = cand;
                } catch (IOException e) {
                    last = e;
                    try { cand.close(); } catch (Throwable t) { }
                    Thread.sleep(1500);
                }
            }
            if (s == null) return "ADB-Verbindung fehlgeschlagen: " + last;

            s.setSoTimeout(10000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            send(out, CMD_CNXN, A_VERSION, MAX_PAYLOAD, "host::\0".getBytes(StandardCharsets.US_ASCII));

            boolean authed = false;
            int sigSent = 0;
            while (!authed) {
                Packet p = read(in);
                if (p.cmd == CMD_CNXN) {
                    authed = true;
                } else if (p.cmd == CMD_AUTH) {
                    if (p.a0 == AUTH_TOKEN && sigSent < 3) {
                        byte[] tok = p.data == null ? new byte[0] : p.data;
                        byte[] toSign = new byte[SHA1_DIGEST_INFO.length + tok.length];
                        System.arraycopy(SHA1_DIGEST_INFO, 0, toSign, 0, SHA1_DIGEST_INFO.length);
                        System.arraycopy(tok, 0, toSign, SHA1_DIGEST_INFO.length, tok.length);
                        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                        cipher.init(Cipher.ENCRYPT_MODE, key);
                        send(out, CMD_AUTH, AUTH_SIGNATURE, 0, cipher.doFinal(toSign));
                        sigSent++;
                    } else {
                        return "ADB-Auth abgelehnt (Key nicht autorisiert?)";
                    }
                } else {
                    return "ADB unerwartete Antwort 0x" + Integer.toHexString(p.cmd);
                }
            }
            Log.i(TAG, "adb connected+authorized");

            byte[] dest = "shell:bugreportz\0".getBytes(StandardCharsets.US_ASCII);
            send(out, CMD_OPEN, 1, 0, dest);

            int localId = 1;
            boolean opened = false;
            long deadline = System.currentTimeMillis() + 5 * 60 * 1000L;
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            while (System.currentTimeMillis() < deadline) {
                Packet p;
                try {
                    p = read(in);
                } catch (SocketTimeoutException te) {
                    continue;
                } catch (EOFException eof) {
                    Log.i(TAG, "adb stream EOF, opened=" + opened);
                    break;
                }
                if (p.cmd == CMD_OKAY) {
                    if (!opened && p.a1 == localId) {
                        opened = true;
                        Log.i(TAG, "shell stream opened (remote=" + p.a0 + ")");
                    }
                    continue;
                }
                if (p.cmd == CMD_WRTE) {
                    if (!opened) opened = true;
                    text.write(p.data);
                    send(out, CMD_OKAY, localId, p.a0, null);
                    if (text.size() > 8192) text.reset();
                    continue;
                }
                if (p.cmd == CMD_CLSE) {
                    Log.i(TAG, "shell stream closed, tail=" + new String(text.toByteArray(), StandardCharsets.UTF_8).trim());
                    break;
                }
            }
            try { s.close(); } catch (Throwable t) { }
            if (!opened) return "ADB: shell:bugreportz nicht geoeffnet";
            return "OK: Root-Trigger ausgefuehrt (" + Setup.now() + ")";
        } catch (Throwable t) {
            Log.e(TAG, "adb trigger failed", t);
            if (s != null) try { s.close(); } catch (Throwable x) { }
            return "ADB-Fehler: " + t;
        }
    }
}
