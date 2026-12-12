package dev.s22.bandtoggle;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BandToggleTileService extends TileService {

    private static final String PREFS     = "band_toggle_prefs";
    private static final String KEY_STATE = "last_profile";
    private static final String SCRIPT    = "/system/bin/sh /data/adb/n78.sh";

    private static final String PROF_ECO  = "ECO";
    private static final String PROF_N78  = "N78";
    private static final String PROF_B40  = "B40";

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        if (BUSY.get()) {
            render(Tile.STATE_UNAVAILABLE, "Switching...");
            return;
        }
        // Frame-0 render from cached state, then reconcile silently with live modem
        renderProfile(getPrefs().getString(KEY_STATE, PROF_ECO));

        new Thread(() -> {
            String out = su(SCRIPT + " status");
            String live = parseProfile(out);
            if (live != null && !BUSY.get()) {
                getPrefs().edit().putString(KEY_STATE, live).apply();
                MAIN.post(() -> renderProfile(live));
            }
        }, "BandStatusSync").start();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (BUSY.get()) return;
        if (isLocked()) {
            unlockAndRun(this::triggerToggle);
        } else {
            triggerToggle();
        }
    }

    private void triggerToggle() {
        if (!BUSY.compareAndSet(false, true)) return;
        render(Tile.STATE_UNAVAILABLE, "Switching...");

        new Thread(() -> {
            try {
                String out = su(SCRIPT + " toggle");
                String next = parseProfile(out);
                if (next == null) {
                    // Fallback: query live bands if toggle was debounced or call-blocked
                    next = parseProfile(su(SCRIPT + " status"));
                }
                if (next != null) {
                    getPrefs().edit().putString(KEY_STATE, next).apply();
                }
            } finally {
                final String finalProf = getPrefs().getString(KEY_STATE, PROF_ECO);
                BUSY.set(false);
                MAIN.post(() -> renderProfile(finalProf));
            }
        }, "BandToggleRun").start();
    }

    private static String parseProfile(String out) {
        if (out == null || out.isEmpty()) return null;
        if (out.contains("profile=PURE_N78") || out.contains("Pure n78 ON") || out.contains("Pure n78 already")) {
            return PROF_N78;
        }
        if (out.contains("profile=LTE_B40") || out.contains("LTE B40 ON") || out.contains("LTE B40 already")) {
            return PROF_B40;
        }
        if (out.contains("profile=B5+N28") || out.contains("B5+n28 ON") || out.contains("B5+n28 (default) already")) {
            return PROF_ECO;
        }
        return null;
    }

    private void renderProfile(String prof) {
        if (PROF_N78.equals(prof)) {
            render(Tile.STATE_ACTIVE, "Pure n78");
        } else if (PROF_B40.equals(prof)) {
            render(Tile.STATE_ACTIVE, "LTE B40");
        } else {
            render(Tile.STATE_INACTIVE, "B5+n28");
        }
    }

    private void render(int state, String label) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(label);
        tile.setSubtitle(null);
        tile.setState(state);
        tile.updateTile();
    }

    private String su(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "";
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    private SharedPreferences getPrefs() {
        return getApplicationContext().getSharedPreferences(PREFS, MODE_PRIVATE);
    }
}
