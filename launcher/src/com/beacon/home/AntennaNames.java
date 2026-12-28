package com.beacon.home;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What an antenna channel really is. All a station sends is a number and seven letters, like "2.1 WPBT-HD" or
 * "2.5 PBSWRLD". assets/antenna-channels.txt lists the stations around here, and the networks of the whole country, by
 * the names stations use for them, so a channel that a new scan finds has its proper name at once.
 */
final class AntennaNames {
    private static final String TAG = "BeaconAntenna", TABLE = "antenna-channels.txt";
    /** What a station calls its main channel: its call sign with one ending or another, or none. */
    private static final Pattern CALL_SIGN = Pattern.compile("([KW][A-Z]{2,3})(?:TV|HD|DT|SD|CD|LD|LP|CA)?");
    /** In the table: a station's main channel, and a name that counts for one number only. */
    private static final Pattern STATION = Pattern.compile("([KW][A-Z]{2,3})-(?:TV|DT|CD|LD)"), NUMBERED = Pattern.compile("(\\d+\\.\\d+) (.+)");

    static final class Known {
        final String name, listing;   // the name of its schedule on the internet, or null (see AntennaListings)
        Known(String name, String listing) { this.name = name; this.listing = listing; }
    }

    private static Map<String, Known> table;   // what a station calls a channel -> what it is

    private AntennaNames() {}

    /** The channel with the number and name a station sends, or null when it isn't in the table. Off the main thread. */
    static synchronized Known find(Context c, String no, String sent) {
        if (table == null) table = read(c);
        String k = key(sent);
        Known f = table.get(no + " " + k);
        if (f == null) f = table.get(k);
        if (f != null) return f;
        Matcher m = CALL_SIGN.matcher(k);
        if (m.matches()) return no.endsWith(".1") || !no.contains(".") ? table.get(m.group(1) + "-") : null;
        // A longer name comes in cut off: "RightNo" for Right Now TV
        if (sent.length() == 7 && k.length() > 4) {
            String whole = null;
            for (String s : table.keySet()) if (s.startsWith(k) && (whole == null || s.length() < whole.length())) whole = s;
            if (whole != null) return table.get(whole);
        }
        // And a short one with something behind it: "TBN HD", "FOX29"
        for (String s = k; ; ) {
            String less = s.replaceFirst("(?:TV|HD|DT|SD|\\d+)$", "");
            if (less.equals(s) || less.length() < 2) return null;
            if ((f = table.get(s = less)) != null) return f;
        }
    }

    /** What to show for a channel that isn't in the table: a call sign without its ending, and no shouting. */
    static String readable(String sent) {
        Matcher m = CALL_SIGN.matcher(key(sent));
        if (m.matches()) return m.group(1);
        StringBuilder b = new StringBuilder();
        for (String w : sent.replace('_', ' ').trim().split("\\s+")) {
            String tv = w.endsWith("TV") ? "TV" : "", s = w.substring(0, w.length() - tv.length());
            if (s.matches("[A-Z]{5,}")) w = s.charAt(0) + s.substring(1).toLowerCase(Locale.ROOT) + tv;   // up to four letters are often initials
            b.append(b.length() == 0 ? "" : " ").append(w);
        }
        return b.toString();
    }

    private static String key(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9+]", "");
    }

    private static Map<String, Known> read(Context c) {
        Map<String, Known> t = new HashMap<>(), own = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(TABLE), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.trim().isEmpty() || l.startsWith("#")) continue;
                String[] p = l.split("\\|");
                Known k = new Known(p[0].trim(), p.length > 2 ? p[2].trim() : null);
                boolean local = false;
                if (p.length > 1) for (String called : p[1].trim().split("\\s*,\\s*")) {
                    Matcher n = NUMBERED.matcher(called), s = STATION.matcher(called);
                    boolean numbered = n.matches(), station = s.matches();
                    t.put(numbered ? n.group(1) + " " + key(n.group(2)) : station ? s.group(1) + "-" : key(called), k);
                    local |= numbered || station;
                }
                // Another city's ABC has the same name but its own schedule
                own.put(key(k.name), local ? new Known(k.name, null) : k);
            }
        } catch (IOException e) {
            Log.w(TAG, TABLE, e);
        }
        for (Map.Entry<String, Known> e : own.entrySet()) t.putIfAbsent(e.getKey(), e.getValue());
        return t;
    }
}
