package com.beacon.home;

import android.app.Activity;
import android.content.Context;
import android.view.KeyEvent;
import android.view.Window;

/**
 * Navigation sounds were removed. This stub keeps the old call sites compiling while playing nothing,
 * so no interface sounds are ever made and there is no sound thread, SoundPool or synthesis.
 */
final class Sfx {
    static final String P_ON = "sounds";
    static final String P_VOL = "sound_vol";
    static final int LEVELS = 8;
    static final int DEFAULT_LEVEL = 5;
    /** Kept so any view still tagged with it stays valid; it no longer affects anything. */
    static final String QUIET = "sfx-quiet";

    private Sfx() {}

    static void init(Context c) {}
    static void attach(Activity a) {}
    static void watch(Window w) {}
    static void key(Activity a, KeyEvent e) {}
    static void hush(long ms) {}
    static void move(float pitch) {}
    static void select() {}
    static void open() {}
    static void back() {}
    static void on() {}
    static void off() {}
    static void success() {}
    static void error() {}
    static void preview() {}
    static boolean isEnabled() { return false; }
    static int level() { return DEFAULT_LEVEL; }
    static void setEnabled(Context c, boolean on) {}
    static void setLevel(Context c, int l) {}
    static void reload(Context c) {}
}
