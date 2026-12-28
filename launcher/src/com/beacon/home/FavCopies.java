package com.beacon.home;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * A copy of each favourite channel of the Live TV guide (name, logo, links), beside the saved list of which ones they
 * are. With it a favourite is still there, and still plays, when the public channel list can't be reached or has left
 * that channel out. It is kept with Lume's own files, which an update leaves alone; the TV may empty the cache any time.
 */
final class FavCopies {
    private static final String TAG = "BeaconGuide", FILE = "guide_favourites.json";

    private FavCopies() {}

    private static File file(Context c) { return new File(c.getFilesDir(), FILE); }

    /** Every copy, by favourite ("us:CNN.us"). Off the main thread, like the rest. */
    static synchronized Map<String, JSONObject> all(Context c) {
        Map<String, JSONObject> m = new HashMap<>();
        try {
            File f = file(c);
            if (!f.exists()) return m;
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject v = o.optJSONObject(k);
                if (v != null) m.put(k, v);
            }
        } catch (Exception e) {
            Log.w(TAG, "favourite copies", e);
        }
        return m;
    }

    /** Adds these or brings them up to date, and lets go of the ones that are no longer favourites. */
    static synchronized void keep(Context c, Map<String, JSONObject> seen) {
        Map<String, JSONObject> m = all(c);
        m.putAll(seen);
        m.keySet().retainAll(saved(c));
        GuideActivity.write(file(c), new JSONObject(m).toString());
    }

    /** The favourites as they are saved right now. */
    private static Set<String> saved(Context c) { return U.prefs(c).getStringSet(GuideActivity.P_FAV, new HashSet<>()); }

    /** Notes in the TV's log how many there are, so an update can be checked without opening the guide. */
    static void log(Context c) {
        final Context app = c.getApplicationContext();
        U.IO.execute(() -> Log.i(TAG, "favourites saved " + saved(app).size() + ", with their own copy " + all(app).size()));
    }
}
