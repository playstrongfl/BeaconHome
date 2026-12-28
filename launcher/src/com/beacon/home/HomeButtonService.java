package com.beacon.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Makes the remote's Home button open beacon (after Veil's HomeButtonService). It only looks at
 * the Home key and at which app's window comes to the front; it never reads screen content.
 */
public class HomeButtonService extends AccessibilityService {
    @Override protected void onServiceConnected() {
        android.util.Log.i("BeaconHomeKey", "connected");
        FavCopies.log(this);
        // just updated: this service restarts with the new version, so bring beacon back to the front
        if (Updater.reopenWanted(this)) {
            Updater.reopenDone(this);
            goHome();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::goHome, 2500);
        }
    }

    @Override public boolean onKeyEvent(KeyEvent e) {
        android.util.Log.i("BeaconHomeKey", "key " + e.getKeyCode() + " action " + e.getAction());
        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;
        if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) goHome();
        return true;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = e.getPackageName(), c = e.getClassName();
        if (p == null || c == null) return;
        String pkg = p.toString(), cls = c.toString();
        android.util.Log.i("BeaconHomeKey", "window " + pkg + " / " + cls);
        // While an app is installing, the install-confirm screen is up; don't snap Home over it.
        if (Updater.installPending(this)) return;
        // Only the stock home *screen* itself, not its other screens.
        // Includes the Tungsten "setupwraith" recovery home used as the built-in launcher on some
        // Google TVs (e.g. TCL), so Lume can take over as home there the way it does on Google's own launcher.
        if ((pkg.equals("com.google.android.tvlauncher") && cls.endsWith("MainActivity"))
                || (pkg.equals("com.google.android.apps.tv.launcherx") && cls.endsWith("HomeActivity"))
                || (pkg.equals("com.google.android.tungsten.setupwraith") && cls.endsWith("RecoveryActivity"))) {
            goHome();
        }
    }

    @Override public void onInterrupt() {}

    private void goHome() {
        try {
            startActivity(new Intent(this, HomeActivity.class).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (Throwable ignored) {
            // never crash; the stock home stays as a fallback
        }
    }
}
