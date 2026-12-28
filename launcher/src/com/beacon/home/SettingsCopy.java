package com.beacon.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A second copy of everything Lume has saved: the look, the language, the order of the dock and of the streaming row,
 * what is hidden, the favourites and the rest. Android keeps a settings file in one piece, and when it can't read one it
 * starts over with an empty one without a word. With the copy, all of it is put back before anything looks at it.
 * An update touches neither; only removing Lume from the TV, or clearing its data, takes both.
 */
final class SettingsCopy {
    private static final String TAG = "BeaconSettings", FILE = "settings_copy.json";
    /** Stands in every settings file from its first use on, so a file without it has lost what it held. */
    static final String MARK = "kept";
    private static final long WAIT_MS = 3000;

    /** The settings files in use since Lume started, by name. */
    private static final Map<String, SharedPreferences> OPEN = new ConcurrentHashMap<>();
    private static Runnable saving;
    private static int putBack;
    private static boolean noted;

    private SettingsCopy() {}

    /** Opens a settings file, and first puts back what it held if that was lost. */
    static SharedPreferences open(Context app, String name) {
        SharedPreferences p = app.getSharedPreferences(name, Context.MODE_PRIVATE);
        if (!p.contains(MARK)) {
            SharedPreferences.Editor e = p.edit().putBoolean(MARK, true);
            JSONObject had = parse(text(file(app))).optJSONObject(name);
            if (had != null) for (Iterator<String> it = had.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = value(had.opt(k));
                if (v == null || p.contains(k)) continue;
                ProfilePrefs.put(e, k, v);
                putBack++;
            }
            e.apply();
        }
        OPEN.put(name, p);
        return p;
    }

    /** Brings the copy up to date, a moment after the last change. */
    static synchronized void later(final Context app) {
        if (saving == null) saving = () -> U.IO.execute(() -> save(app));
        U.MAIN.removeCallbacks(saving);
        U.MAIN.postDelayed(saving, WAIT_MS);
    }

    private static void save(Context app) {
        synchronized (OPEN) {   // a lock of its own: later() must never wait for the writing
            String was = text(file(app));
            JSONObject all = parse(was);   // the profiles that aren't in use now stay in it as they were
            try {
                for (Map.Entry<String, SharedPreferences> f : OPEN.entrySet()) all.put(f.getKey(), json(f.getValue()));
            } catch (JSONException e) {
                Log.w(TAG, "no copy made", e);
                return;
            }
            String s = all.toString();
            if (!s.equals(was)) GuideActivity.write(file(app), s);
            if (!noted) { noted = true; Log.i(TAG, summary()); }
        }
    }

    private static File file(Context app) { return new File(app.getFilesDir(), FILE); }

    private static String text(File f) {
        try {
            return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            Log.w(TAG, "the copy can't be read", e);
            return "";
        }
    }

    private static JSONObject parse(String s) {
        try {
            if (!s.isEmpty()) return new JSONObject(s);
        } catch (JSONException e) {
            Log.w(TAG, "the copy is damaged", e);
        }
        return new JSONObject();
    }

    /** Every value with the first letter of its type in front ("B:true", "I:12"), a set as a list: each comes back as the type it was. */
    private static JSONObject json(SharedPreferences p) throws JSONException {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, ?> e : new TreeMap<>(p.getAll()).entrySet()) {
            Object v = e.getValue();
            if (v instanceof Set) o.put(e.getKey(), new JSONArray(new TreeSet<>((Set<?>) v)));
            else if (v != null) o.put(e.getKey(), v.getClass().getSimpleName().charAt(0) + ":" + v);
        }
        return o;
    }

    /** The value behind one entry of the copy, or null when it makes no sense. */
    private static Object value(Object o) {
        if (o instanceof JSONArray) {
            Set<String> set = new HashSet<>();
            for (int i = 0; i < ((JSONArray) o).length(); i++) set.add(((JSONArray) o).optString(i));
            return set;
        }
        String s = String.valueOf(o);
        if (s.length() < 2 || s.charAt(1) != ':') return null;
        String v = s.substring(2);
        try {
            switch (s.charAt(0)) {
                case 'S': return v;
                case 'I': return Integer.valueOf(v);
                case 'L': return Long.valueOf(v);
                case 'F': return Float.valueOf(v);
                case 'B': return Boolean.valueOf(v);
                default: return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * One line for the TV's log at each start, so before and after an update can be compared: how many choices are saved,
     * a sum over all of them (not the choices themselves), how many had to be put back, and both orders.
     */
    private static String summary() {
        int n = 0, sum = 0;
        for (Map.Entry<String, SharedPreferences> f : OPEN.entrySet()) {
            for (Map.Entry<String, ?> e : f.getValue().getAll().entrySet()) {
                String k = e.getKey();
                if (k.equals(MARK) || k.matches("(count|last|swp|nuvio_profiles)_.*|update_(last|pend.*)")) continue;   // these change by themselves
                Object v = e.getValue();
                n++;
                sum += (f.getKey() + '/' + k + '=' + (v instanceof Set ? new TreeSet<>((Set<?>) v) : v)).hashCode();
            }
        }
        SharedPreferences home = OPEN.get("home");
        return n + " choices saved, sum " + Integer.toHexString(sum) + ", put back " + putBack
                + (home == null ? "" : "; dock " + home.getString("pins", "") + "; streaming " + home.getString("svc_order", "") + "; Live TV at " + home.getInt("live_pos", 0));
    }
}
