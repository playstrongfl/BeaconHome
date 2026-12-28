package com.beacon.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The TV's own antenna channels, for the Live TV guide. The TV finds them with its channel scan and keeps them, with
 * the programmes the stations announce, in Android's channel list. Lume may read that list (READ_TV_LISTINGS), and a
 * TvView plays a channel through the TV's tuner. Only when the TV shares no programmes does what's on come from the
 * internet (see AntennaListings). A streaming box or stick has no tuner and never offers any of it.
 */
final class Antenna {
    /** The guide's pseudo-country for these channels. */
    static final String CC = "antenna";
    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    private static final String TAG = "BeaconAntenna";
    /** How far ahead the guide can be scrolled. */
    private static final long AHEAD = 3 * 24 * 3600_000L;
    /** The end of an input's id when it's a real tuner in the TV. Streaming apps call their channels a tuner too, without this. */
    private static final Pattern HARDWARE = Pattern.compile("/HW\\d+$");

    private Antenna() {}

    /** The tuners built into this TV; none on a box or stick. */
    private static List<TvInputInfo> tuners(Context c) {
        List<TvInputInfo> l = new ArrayList<>();
        try {
            TvInputManager m = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
            if (m != null) for (TvInputInfo i : m.getTvInputList())
                if (i.getType() == TvInputInfo.TYPE_TUNER && !i.isPassthroughInput() && HARDWARE.matcher(i.getId()).find()) l.add(i);
        } catch (Throwable t) {
            Log.w(TAG, "inputs", t);
        }
        return l;
    }

    static boolean hasTuner(Context c) { return !tuners(c).isEmpty(); }

    static boolean allowed(Context c) { return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }

    /** Tells the observer when the TV's list changes: after a scan, and as each station's programmes come in. */
    static boolean listen(Context c, ContentObserver o) {
        try {
            c.getContentResolver().registerContentObserver(TvContract.Channels.CONTENT_URI, true, o);
            c.getContentResolver().registerContentObserver(TvContract.Programs.CONTENT_URI, true, o);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "listen", t);
            return false;
        }
    }

    /** Every antenna channel the TV has found, in number order, with what's on. Off the main thread. */
    static List<GuideActivity.Ch> channels(Context c) {
        List<GuideActivity.Ch> shown = new ArrayList<>(), hidden = new ArrayList<>(), cable = new ArrayList<>();
        String[] cols = {TvContract.Channels._ID, TvContract.Channels.COLUMN_INPUT_ID, TvContract.Channels.COLUMN_TYPE,
                TvContract.Channels.COLUMN_DISPLAY_NUMBER, TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_BROWSABLE};
        int seen = 0;
        try (Cursor q = c.getContentResolver().query(TvContract.Channels.CONTENT_URI, cols, null, null, null)) {
            while (q != null && q.moveToNext()) {
                seen++;
                String input = q.getString(1), type = q.getString(2);
                if (TextUtils.isEmpty(input) || !fromTuner(type, input)) continue;
                GuideActivity.Ch ch = new GuideActivity.Ch();
                ch.cc = CC;
                ch.row = q.getLong(0);
                ch.input = input;
                ch.tv = TvContract.buildChannelUri(ch.row);
                ch.no = q.getString(3) == null ? "" : q.getString(3).trim().replace('-', '.');
                ch.name = q.getString(4) == null ? "" : q.getString(4).trim();
                if (ch.name.isEmpty()) {
                    if (TvContract.Channels.TYPE_OTHER.equals(type)) continue;   // an analog number, from the days of the VCR
                    ch.name = ch.no;
                }
                if (type != null && (type.endsWith("_C") || type.endsWith("_C2"))) cable.add(ch);
                ch.srcs = new String[] {CC};
                ch.works = true;
                ch.full = true;   // nothing more to fetch from the internet
                (q.getInt(5) == 1 ? shown : hidden).add(ch);
            }
        } catch (Throwable t) {
            Log.w(TAG, "channels", t);
        }
        // Channels taken off the TV's own list stay out, unless this TV doesn't mark any.
        List<GuideActivity.Ch> l = shown.isEmpty() ? hidden : shown;
        // An old cable scan leaves its channels behind; the antenna's own of the same number takes their place.
        Set<String> air = new HashSet<>();
        for (GuideActivity.Ch ch : l) if (!cable.contains(ch)) air.add(ch.no);
        l.removeIf(ch -> cable.contains(ch) && air.contains(ch.no));
        Collections.sort(l, (a, b) -> {
            int[] x = number(a.no), y = number(b.no);
            int d = x[0] != y[0] ? Integer.compare(x[0], y[0]) : x[1] != y[1] ? Integer.compare(x[1], y[1]) : a.name.compareToIgnoreCase(b.name);
            return d != 0 ? d : Long.compare(a.row, b.row);
        });
        Set<String> ids = new HashSet<>();
        Set<Long> announced = announced(c);
        List<String> unknown = new ArrayList<>();
        int progs = 0, listed = 0;
        for (int i = 0; i < l.size(); i++) {
            GuideActivity.Ch ch = l.get(i);
            ch.num = i + 1;
            // The number outlives a new scan, which the row's own id doesn't, so favourites are kept by number.
            ch.id = ch.no;
            if (ch.id.isEmpty() || !ids.add(ch.id)) { ch.id = ch.no + " " + ch.name; if (!ids.add(ch.id)) { ch.id += " " + ch.row; ids.add(ch.id); } }
            if (announced == null || announced.contains(ch.row)) ch.progs = programmes(c, ch.row);
            progs += ch.progs.size();
            AntennaNames.Known known = AntennaNames.find(c, ch.no, ch.name);
            if (ch.progs.isEmpty() && known != null && (ch.listing = known.listing) != null) {
                listed++;
                List<GuideActivity.Prog> p = AntennaListings.current(c).get(ch.listing);
                if (p != null) ch.progs = p;
                ch.guide = p == null || !p.isEmpty();   // not looked up yet, or really there
            } else {
                ch.guide = !ch.progs.isEmpty();
            }
            if (known == null) unknown.add(ch.no + " " + ch.name);
            ch.name = known != null ? known.name : AntennaNames.readable(ch.name);   // last, because the id above has the station's own name in it
        }
        Log.i(TAG, "rows " + seen + ", antenna " + shown.size() + " shown + " + hidden.size() + " hidden, listed " + l.size()
                + ", programmes from the TV " + progs + ", channels with a schedule on the internet " + listed
                + ", names that aren't in the table " + unknown);
        return l;
    }

    /** The channels the TV shares programmes for: often none, and asking for each one on its own is slow. Null when it won't say. */
    private static Set<Long> announced(Context c) {
        Set<Long> s = new HashSet<>();
        try (Cursor q = c.getContentResolver().query(TvContract.Programs.CONTENT_URI, new String[] {TvContract.Programs.COLUMN_CHANNEL_ID}, null, null, null)) {
            while (q != null && q.moveToNext()) s.add(q.getLong(0));
            return s;
        } catch (Throwable t) {
            Log.w(TAG, "programmes", t);
            return null;
        }
    }

    /** The TV's own word for how a channel arrives; a streaming app's are "other" or "preview". */
    private static boolean fromTuner(String type, String input) {
        if (TvContract.Channels.TYPE_PREVIEW.equals(type)) return false;
        if (!TextUtils.isEmpty(type) && !TvContract.Channels.TYPE_OTHER.equals(type)) return true;
        return HARDWARE.matcher(input).find();
    }

    /** {4, 1} for "4.1"; a channel without a number goes last. */
    private static int[] number(String no) {
        int[] v = {Integer.MAX_VALUE, 0};
        int k = 0;
        for (String s : no.split("[^0-9]+")) {
            if (s.isEmpty() || k > 1) continue;
            try { v[k++] = Integer.parseInt(s); } catch (NumberFormatException ignored) {}
        }
        return v;
    }

    /** What the station says is on, from the programme running now onwards. */
    private static List<GuideActivity.Prog> programmes(Context c, long channel) {
        List<GuideActivity.Prog> l = new ArrayList<>();
        long now = System.currentTimeMillis();
        String[] cols = {TvContract.Programs.COLUMN_TITLE, TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS,
                TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, TvContract.Programs.COLUMN_EPISODE_TITLE,
                TvContract.Programs.COLUMN_SHORT_DESCRIPTION, TvContract.Programs.COLUMN_LONG_DESCRIPTION, TvContract.Programs.COLUMN_POSTER_ART_URI};
        Uri u = TvContract.buildProgramsUriForChannel(channel, now - 3600_000L, now + AHEAD);
        try (Cursor q = c.getContentResolver().query(u, cols, null, null, null)) {
            while (q != null && q.moveToNext()) {
                GuideActivity.Prog p = new GuideActivity.Prog();
                p.t = q.getString(0);
                p.s = q.getLong(1) / 1000;
                p.e = q.getLong(2) / 1000;
                if (TextUtils.isEmpty(p.t) || p.e <= p.s) continue;
                p.sub = q.getString(3);
                p.desc = TextUtils.isEmpty(q.getString(5)) ? q.getString(4) : q.getString(5);
                if (TextUtils.isEmpty(p.desc)) p.desc = null;
                p.img = q.getString(6);
                l.add(p);
            }
        } catch (Throwable t) {
            Log.w(TAG, "programmes", t);
        }
        Collections.sort(l, (a, b) -> Long.compare(a.s, b.s));
        return l;
    }

    /** Opens the TV's own channel scan, or its settings when it has no screen for that. */
    static void scan(Activity a) {
        for (TvInputInfo i : tuners(a)) {
            Intent setup = i.createSetupIntent();
            // Sony's tuner names its scan screen this way instead
            if (setup == null) setup = new Intent("android.media.tv.SetupActivity").setPackage(i.getServiceInfo().packageName);
            if (start(a, setup)) return;
        }
        start(a, new Intent(Settings.ACTION_SETTINGS));
    }

    /** Shows a channel in the TV's own app instead. */
    static boolean openInTvApp(Activity a, Uri channel) { return start(a, new Intent(Intent.ACTION_VIEW, channel)); }

    private static boolean start(Activity a, Intent i) {
        try {
            a.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "can't open " + i, t);
            return false;
        }
    }
}
