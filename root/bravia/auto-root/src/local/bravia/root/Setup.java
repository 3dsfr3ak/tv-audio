package local.bravia.root;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Setup {
    static final String TAG = "BraviaRoot";
    static final String PREFS = "bravia_root";
    static final String K_BOOT = "boot_id";
    static final String K_OK = "ok";
    static final String K_TIME = "time";
    static final String K_RESULT = "result";

    static synchronized String run(Context ctx, String reason, boolean force) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String bootId = readBootId();
        boolean already = sp.getBoolean(K_OK, false) && bootId.equals(sp.getString(K_BOOT, ""));
        Log.i(TAG, "setup start reason=" + reason + " force=" + force + " boot=" + bootId + " already=" + already);
        if (already && !force) {
            return "OK: bereits eingerichtet";
        }
        if (!force && bootId.equals(readSmallFile("/data/local/tmp/.brs")) && rulesPresent()) {
            sp.edit().putString(K_BOOT, bootId).putBoolean(K_OK, true)
              .putString(K_TIME, now()).putString(K_RESULT, "OK: bereits eingerichtet (Marker vorhanden)").apply();
            Log.i(TAG, "setup ok via existing marker");
            return "OK: bereits eingerichtet";
        }
        String result;
        boolean ok = false;
        try {
            int nrc = Native.setup();
            Log.i(TAG, "native patch rc=" + nrc);
            if (nrc != 0) {
                result = "Patch fehlgeschlagen (Code " + nrc + ")";
            } else {
                String trg = AdbTrigger.trigger(ctx);
                if (trg.startsWith("OK") && waitMarker(bootId)) {
                    result = trg + " [Root-Marker ok]";
                    ok = true;
                } else if (trg.startsWith("OK")) {
                    result = "Root-Marker fehlt (Trigger: " + trg + ")";
                } else {
                    result = trg;
                }
            }
        } catch (Throwable t) {
            result = "Fehler: " + t;
            Log.e(TAG, "setup exception", t);
        }
        SharedPreferences.Editor e = sp.edit().putString(K_TIME, now()).putString(K_RESULT, result);
        if (ok) {
            e.putString(K_BOOT, bootId).putBoolean(K_OK, true);
        }
        e.apply();
        Log.i(TAG, "setup done ok=" + ok + " result=" + result);
        return result;
    }

    static String now() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    static String readSmallFile(String path) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(path));
            String l = r.readLine();
            r.close();
            return l == null ? "" : l.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static String readAllFile(String path) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(path));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Root payload writes .brs (boot_id) and .brr (iptables -S PREROUTING) to /data/local/tmp. */
    static boolean rulesPresent() {
        String r = readAllFile("/data/local/tmp/.brr");
        return r.contains("dport 319 -j REDIRECT --to-ports 1319") && r.contains("dport 320 -j REDIRECT --to-ports 1320");
    }

    static boolean waitMarker(String bootId) {
        for (int i = 0; i < 40; i++) {
            if (bootId.equals(readSmallFile("/data/local/tmp/.brs")) && rulesPresent()) return true;
            try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
        }
        return false;
    }

    static String readBootId() {
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"));
            String l = r.readLine();
            r.close();
            return l == null ? "" : l.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static String statusText(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String bootId = readBootId();
        boolean ok = sp.getBoolean(K_OK, false) && bootId.equals(sp.getString(K_BOOT, ""));
        return "Boot-ID: " + bootId + "\n"
                + "Letzte Einrichtung: " + sp.getString(K_TIME, "-") + "\n"
                + "Ergebnis: " + sp.getString(K_RESULT, "-") + "\n"
                + "Status: " + (ok ? "eingerichtet (dieser Boot)" : "nicht eingerichtet") + "\n"
                + "iptables-Regeln: " + (ok && rulesPresent() ? "aktiv" : "nicht sichtbar");
    }
}
