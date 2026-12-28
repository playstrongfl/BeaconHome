package com.beacon.home;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * What's on the antenna channels of a TV that keeps the stations' own listings to itself, as Sony's do. The schedules
 * come from epg.pw, a free public service without accounts, which puts three days of every American channel in one file
 * each day. The file is read as it comes in and only this TV's channels are kept, once a day and only when the guide
 * shows them. assets/antenna-listings.txt says which schedule belongs to which channel.
 */
final class AntennaListings {
    private static final String TAG = "BeaconAntenna", TABLE = "antenna-listings.txt", ALL = "https://epg.pw/xmltv/epg_US.xml.gz";
    private static final long HOUR = 3600_000L;
    /** A station's main channel goes by its call sign, with one ending or another: WLRN-HD is WLRN-DT. */
    private static final Pattern CALL_SIGN = Pattern.compile("([KW][A-Z]{2,3})(?:TV|HD|DT|CD|LD|LP|CA)?");
    /** What the service puts in the schedule of a channel that has closed. */
    private static final String CLOSED = "Channel No Longer Available";

    private static Map<String, String> names;                       // what a station calls a channel -> the name of its schedule
    private static Map<String, List<GuideActivity.Prog>> current;   // the schedules on this TV, while the guide is open
    private static volatile long quietUntil, arrived;
    private static int failures;

    private AntennaListings() {}

    // ------------------------------------------------------------------ which schedule

    /** The name of the schedule for a channel, going by the number and name the station sends, or null. Off the main thread, like the rest. */
    static synchronized String find(Context c, String no, String name) {
        if (names == null) names = table(c);
        String n = key(name), s = names.get(key(no) + n);
        if (s == null) s = names.get(n);
        if (s == null && (no.endsWith(".1") || !no.contains("."))) {
            Matcher m = CALL_SIGN.matcher(n);
            if (m.matches()) s = names.get(m.group(1));
        }
        return s;
    }

    private static String key(String s) { return s.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9+]", ""); }

    private static Map<String, String> table(Context c) {
        Map<String, String> t = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(TABLE), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.trim().isEmpty() || l.startsWith("#")) continue;
                String[] p = l.split("=", 2);
                String name = p[0].trim();
                t.put(key(name), name);
                Matcher m = CALL_SIGN.matcher(key(name));
                if (m.matches()) t.put(m.group(1), name);
                if (p.length > 1) for (String called : p[1].split(",")) t.put(key(called), name);
            }
        } catch (IOException e) {
            Log.w(TAG, TABLE, e);
        }
        return t;
    }

    // ------------------------------------------------------------------ what's on

    private static File file(Context c) { return new File(c.getCacheDir(), "guide_antenna.json"); }

    /** The schedules on this TV, by name; a name that isn't there hasn't been looked up yet. */
    static synchronized Map<String, List<GuideActivity.Prog>> current(Context c) {
        if (current != null) return current;
        Map<String, List<GuideActivity.Prog>> m = new HashMap<>();
        try {
            File f = file(c);
            if (f.exists()) {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); m.put(k, GuideActivity.parseProgs(o.optJSONArray(k))); }
            }
        } catch (Exception e) {
            Log.w(TAG, "the schedules kept on the TV", e);
        }
        return current = m;
    }

    /** The guide has closed: no need to hold on to them. */
    static synchronized void forget() { current = null; }

    private static Set<String> wanted(List<GuideActivity.Ch> channels) {
        Set<String> s = new HashSet<>();
        for (GuideActivity.Ch ch : channels) if (ch.listing != null) s.add(ch.listing);
        return s;
    }

    private static final AtomicBoolean coming = new AtomicBoolean();

    /** New schedules are on their way. */
    static boolean coming() { return coming.get(); }

    /** When the last ones came in, for a list that was opened while they were on their way. */
    static long arrived() { return arrived; }

    /** True when the schedules on this TV are a day old or lack one of these channels, and it's up to the caller to fetch() them. */
    static boolean due(Context c, List<GuideActivity.Ch> channels) {
        Set<String> w = wanted(channels);
        long now = System.currentTimeMillis(), age = now - file(c).lastModified();
        return !w.isEmpty() && now >= quietUntil && (age < 0 || age > 20 * HOUR || !current(c).keySet().containsAll(w)) && coming.compareAndSet(false, true);
    }

    /** Gets today's schedules for these channels, after due(); true when they're in. Takes several seconds. */
    static boolean fetch(Context c, List<GuideActivity.Ch> channels) {
        try {
            long t = System.currentTimeMillis();
            Map<String, List<GuideActivity.Prog>> m = download(wanted(channels));
            for (Map.Entry<String, List<GuideActivity.Prog>> e : current(c).entrySet())
                m.computeIfPresent(e.getKey(), (k, l) -> l.isEmpty() ? e.getValue() : l);   // left out today: the last copy knows the next two days
            JSONObject o = new JSONObject();
            for (Map.Entry<String, List<GuideActivity.Prog>> e : m.entrySet()) o.put(e.getKey(), json(e.getValue()));
            GuideActivity.write(file(c), o.toString());
            synchronized (AntennaListings.class) { current = m; }
            failures = 0;
            arrived = System.currentTimeMillis();
            Log.i(TAG, "schedules for " + m.size() + " channels in " + (arrived - t) + " ms");
            return true;
        } catch (Exception e) {
            quietUntil = System.currentTimeMillis() + (5 * 60_000L << Math.min(failures++, 6));   // 5 minutes until the next try, then 10, 20 and so on
            Log.w(TAG, "no schedules: " + e);
            return false;
        } finally {
            coming.set(false);
        }
    }

    private static final byte[] START = "<programme channel=\"".getBytes(StandardCharsets.US_ASCII), END = "</programme>".getBytes(StandardCharsets.US_ASCII);

    /** Reads the whole country's file (about 20 MB, eight times that unpacked) byte by byte and keeps the programmes of these schedules. */
    private static Map<String, List<GuideActivity.Prog>> download(Set<String> wanted) throws Exception {
        Map<String, List<GuideActivity.Prog>> found = new HashMap<>();
        for (String name : wanted) found.put(name, new ArrayList<>());
        HttpURLConnection con = Http.open(ALL);
        try (InputStream in = new GZIPInputStream(con.getInputStream(), 1 << 16)) {
            ByteArrayOutputStream part = new ByteArrayOutputStream(1 << 20);   // first all that comes before the programmes, then one programme at a time
            Map<Integer, List<GuideActivity.Prog>> numbers = null;             // the number a schedule has in this file -> where its programmes go
            List<GuideActivity.Prog> into = null;
            boolean inNumber = false;
            int seen = 0, number = 0, total = 0;
            long ahead = 0;
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) for (int i = 0; i < n; i++) {
                byte x = b[i];
                if (inNumber) {
                    if (x != '"') { number = number * 10 + x - '0'; continue; }
                    inNumber = false;
                    into = numbers.get(number);
                } else if (into == null) {
                    if (numbers == null) part.write(x);
                    if (x != START[seen]) { seen = x == '<' ? 1 : 0; continue; }
                    if (++seen < START.length) continue;
                    if (numbers == null) {
                        String top = part.toString("UTF-8");
                        numbers = numbers(top, found);
                        ahead = ahead(top, con.getLastModified());
                        part.reset();
                    }
                    seen = 0; number = 0; inNumber = true;
                } else {
                    part.write(x);
                    if (x != END[seen]) { seen = x == '<' ? 1 : 0; continue; }
                    if (++seen < END.length) continue;
                    GuideActivity.Prog p = programme(part.toString("UTF-8"), ahead);
                    if (p != null) { into.add(p); total++; }
                    part.reset();
                    into = null; seen = 0;
                }
            }
            if (total == 0) throw new Exception("nothing in it for " + wanted.size() + " channels");
            return found;
        } finally {
            con.disconnect();
        }
    }

    private static final Pattern CHANNEL = Pattern.compile("<channel id=\"(\\d+)\">\\s*<display-name[^>]*>([^<]*)</display-name>");

    private static Map<Integer, List<GuideActivity.Prog>> numbers(String top, Map<String, List<GuideActivity.Prog>> found) {
        Map<Integer, List<GuideActivity.Prog>> m = new HashMap<>();
        for (Matcher c = CHANNEL.matcher(top); c.find(); ) {
            List<GuideActivity.Prog> l = found.get(text(c.group(2)));
            if (l != null) m.put(Integer.parseInt(c.group(1)), l);
        }
        return m;
    }

    /**
     * How many seconds the file's clock runs ahead. It gives China's time but calls it UTC, eight hours off. The file also
     * says when it was made, and the server when it was saved, minutes later: once they've put it right, the two agree.
     */
    private static long ahead(String top, long saved) {
        Matcher m = Pattern.compile("<tv date=\"([^\"]+)\"").matcher(top);
        return saved > 0 && m.find() && time(m.group(1)) - saved / 1000 < 4 * 3600 ? 0 : 8 * 3600;
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z", Locale.ROOT);

    private static long time(String s) { return OffsetDateTime.parse(s, STAMP).toEpochSecond(); }

    private static final Pattern PROGRAMME = Pattern.compile("start=\"([^\"]+)\" stop=\"([^\"]+)\".*?<title[^>]*>(.*?)</title>(?:.*?<desc[^>]*>(.*?)</desc>)?", Pattern.DOTALL);

    private static GuideActivity.Prog programme(String xml, long ahead) {
        Matcher m = PROGRAMME.matcher(xml);
        if (!m.find()) return null;
        GuideActivity.Prog p = new GuideActivity.Prog();
        p.s = time(m.group(1)) - ahead;
        p.e = time(m.group(2)) - ahead;
        p.t = text(m.group(3));
        p.desc = m.group(4) == null || m.group(4).trim().isEmpty() ? null : text(m.group(4));
        return p.t.isEmpty() || p.t.equals(CLOSED) || p.e <= p.s ? null : p;
    }

    private static String text(String xml) {
        return xml.trim().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&");
    }

    /** The form GuideActivity.parseProgs reads. */
    private static JSONArray json(List<GuideActivity.Prog> l) throws JSONException {
        JSONArray a = new JSONArray();
        for (GuideActivity.Prog p : l) a.put(new JSONObject().put("s", p.s).put("e", p.e).put("t", p.t).put("d", p.desc));
        return a;
    }
}
