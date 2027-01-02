package local.mitv.root;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class Setup {
    static final String TAG = "MitvRoot";
    static final String PREFS = "mitv_root";
    static final String K_LAST_BOOT = "last_boot";
    static final String K_LAST_MS = "last_ms";
    static final String K_LAST_OK = "last_ok";
    static final String K_FAILS = "fails";
    static final String K_RESULT = "last_result";
    static final String R319 = "--dport 319 -j REDIRECT --to-ports 1319";
    static final String R320 = "--dport 320 -j REDIRECT --to-ports 1320";
    static final long COOLDOWN_MS = 5 * 60 * 1000L;
    static final int MAX_FAILS = 3;

    static String readSmall(File f, int max) {
        if (f == null || !f.isFile()) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[max];
            int n = 0, r;
            while (n < max && (r = in.read(buf, n, max - n)) > 0) n += r;
            return new String(buf, 0, n, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable t) { }
        }
    }

    static String readBootId() {
        String s = readSmall(new File("/proc/sys/kernel/random/boot_id"), 128);
        return s == null ? "" : s.trim();
    }

    static boolean markerOk(File result, String bootId) {
        String s = readSmall(result, 8192);
        if (s == null || bootId.isEmpty()) return false;
        if (!s.contains("boot_id=" + bootId)) return false;
        int i4 = s.indexOf("ipv4:");
        int i6 = s.indexOf("ipv6:");
        if (i4 < 0 || i6 < 0 || i6 < i4) return false;
        String v4 = s.substring(i4, i6);
        String v6 = s.substring(i6);
        return v4.contains(R319) && v4.contains(R320) &&
               v6.contains(R319) && v6.contains(R320);
    }

    static String statusText(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String bootId = readBootId();
        File result = new File(ctx.getFilesDir(), "iptables_result.txt");
        if (markerOk(result, bootId)) {
            return "OK: AirPlay-PTP-Redirect aktiv (Boot " + bootId.substring(0, Math.min(8, bootId.length())) + ")";
        }
        String last = sp.getString(K_RESULT, "");
        if (!last.isEmpty()) return last;
        return "Nicht eingerichtet";
    }

    static void copyAsset(Context ctx, String name, File dst) throws IOException {
        InputStream in = ctx.getAssets().open(name);
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { out.close(); } catch (Throwable t) { }
            try { in.close(); } catch (Throwable t) { }
        }
        dst.setExecutable(true, false);
        dst.setReadable(true, false);
    }

    static void scheduleRetry(Context ctx, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, SetupService.class)
                    .putExtra(SetupService.EXTRA_REASON, "retry")
                    .putExtra(SetupService.EXTRA_FORCE, false);
            PendingIntent pi = PendingIntent.getService(ctx, 1, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + Math.max(1000L, delayMs), pi);
            Log.i(TAG, "retry scheduled in " + delayMs + " ms");
        } catch (Throwable t) {
            Log.w(TAG, "scheduleRetry failed", t);
        }
    }

    static synchronized String run(Context ctx, String reason, boolean force) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        File dir = ctx.getFilesDir();
        String bootId = readBootId();
        File result = new File(dir, "iptables_result.txt");
        Log.i(TAG, "setup start reason=" + reason + " force=" + force + " boot=" + bootId);

        if (markerOk(result, bootId)) {
            String msg = "OK: Regeln bereits aktiv";
            sp.edit().putString(K_RESULT, msg).putBoolean(K_LAST_OK, true).putInt(K_FAILS, 0).apply();
            return msg;
        }

        long now = System.currentTimeMillis();
        String lastBoot = sp.getString(K_LAST_BOOT, "");
        long lastMs = sp.getLong(K_LAST_MS, 0L);
        boolean lastOk = sp.getBoolean(K_LAST_OK, false);
        int fails = sp.getInt(K_FAILS, 0);
        if (!force) {
            if (bootId.equals(lastBoot)) {
                return "OK: Versuch in diesem Boot bereits gelaufen";
            }
            if (!lastOk && lastMs != 0 && now - lastMs < COOLDOWN_MS) {
                long remain = COOLDOWN_MS - (now - lastMs);
                if (fails < MAX_FAILS) {
                    scheduleRetry(ctx, remain);
                    return "Pause: naechster Versuch in " + (remain / 1000) + " s";
                }
                return "Pause: wiederholte Fehlversuche, bitte manuell starten";
            }
        }
        sp.edit().putString(K_LAST_BOOT, bootId).putLong(K_LAST_MS, now)
                .putBoolean(K_LAST_OK, false).apply();

        File hb = new File(dir, "reclaim64");
        File tb = new File(dir, "trigger32");
        File baseFile = new File(dir, "gl_base.txt");
        File helperLog = new File(dir, "helper.log");
        File triggerLog = new File(dir, "trigger.log");
        File helperDone = new File(dir, "gl_base.txt");
        Process helper = null, trigger = null;
        String outcome;
        try {
            baseFile.delete();
            result.delete();

            copyAsset(ctx, "reclaim64", hb);
            copyAsset(ctx, "trigger32", tb);

            ProcessBuilder pb = new ProcessBuilder(hb.getAbsolutePath(), baseFile.getAbsolutePath());
            pb.directory(dir);
            pb.redirectErrorStream(true);
            pb.redirectOutput(helperLog);
            helper = pb.start();

            String base = null;
            for (int i = 0; i < 400; i++) {
                String s = readSmall(baseFile, 128);
                if (s != null && s.trim().length() >= 8) {
                    base = s.trim().split("\\s+")[0];
                    break;
                }
                if (!helper.isAlive()) break;
                Thread.sleep(100);
            }
            if (base == null) {
                outcome = "FEHLER: Helper lieferte keine Page-Basis";
                helper.destroyForcibly();
                helper = null;
            } else {
                Log.i(TAG, "helper base=" + base);
                ProcessBuilder tpb = new ProcessBuilder(tb.getAbsolutePath());
                tpb.directory(dir);
                Map<String, String> env = tpb.environment();
                env.put("GHOSTLOCK_FIXED_BASE", "1");
                env.put("GHOSTLOCK_PAGE_BASE", base);
                env.put("GHOSTLOCK_ADBD_ROOT_CONFIGFS", "1");
                env.put("GHOSTLOCK_SELF_ROOT", "1");
                env.put("GHOSTLOCK_MAIN_MAX_ATTEMPTS", "1");
                env.put("GHOSTLOCK_RESULT_FILE", result.getAbsolutePath());
                tpb.redirectErrorStream(true);
                tpb.redirectOutput(triggerLog);
                trigger = tpb.start();
                boolean finished = trigger.waitFor(75, TimeUnit.SECONDS);
                int rc = finished ? trigger.exitValue() : -999;
                if (!finished) trigger.destroyForcibly();
                trigger = null;
                try { helper.destroyForcibly(); } catch (Throwable t) { }
                helper = null;

                if (markerOk(result, bootId)) {
                    outcome = "OK: AirPlay-PTP-Regeln aktiv";
                } else {
                    String log = readSmall(triggerLog, 4000);
                    String tag = "FEHLER: Trigger rc=" + rc;
                    if (log != null && log.contains("order0 prepare_kernel_page failed"))
                        tag += " (Page-Reclaim)";
                    else if (log != null && log.contains("install_adbd_root_configfs"))
                        tag += " (Root-Stage)";
                    outcome = tag;
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "setup exception", t);
            outcome = "FEHLER: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            if (trigger != null) try { trigger.destroyForcibly(); } catch (Throwable t) { }
            if (helper != null) try { helper.destroyForcibly(); } catch (Throwable t) { }
        }

        boolean ok = markerOk(result, bootId);
        int newFails = ok ? 0 : (sp.getInt(K_FAILS, 0) + 1);
        sp.edit().putBoolean(K_LAST_OK, ok).putInt(K_FAILS, newFails)
                .putString(K_RESULT, outcome).apply();
        Log.i(TAG, "setup result ok=" + ok + " fails=" + newFails + " : " + outcome);
        if (!ok && !force && newFails < MAX_FAILS) {
            scheduleRetry(ctx, COOLDOWN_MS);
        }
        return outcome;
    }
}
