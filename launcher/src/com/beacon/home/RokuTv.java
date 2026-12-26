package com.beacon.home;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Switches inputs on a Roku TV over the home network (Roku's External Control Protocol, port 8060), for boxes
 * and sticks with no HDMI inputs of their own. Every call here blocks: use it off the main thread.
 */
final class RokuTv {
    static final int PORT = 8060;
    static final int OK = 0, BLOCKED = 1, FAILED = 2;

    static final class Input {
        final String id, name;   // "tvinput.hdmi1", "HDMI 1" (or the name given to it on the TV)
        Input(String id, String name) { this.id = id; this.name = name; }
    }

    final String ip, name;
    final List<Input> inputs = new ArrayList<>();
    String current = "";         // id of the input showing now, "" when unknown

    private RokuTv(String ip, String name) { this.ip = ip; this.name = name; }

    // ------------------------------------------------------------------ finding TVs

    /** Roku TVs on this network. Roku sticks and boxes are left out, since they have no inputs either. */
    static List<RokuTv> find() {
        Set<String> ips = ssdp();
        List<RokuTv> tvs = describe(ips);
        // Some routers drop the search broadcast, so knock on each address of the home network instead
        if (tvs.isEmpty()) tvs = describe(scan());
        return tvs;
    }

    private static List<RokuTv> describe(Collection<String> ips) {
        List<RokuTv> out = new ArrayList<>();
        for (String ip : ips) {
            try {
                RokuTv tv = read(ip);
                if (tv != null) out.add(tv);
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** Reads one device; null when it isn't a TV. */
    private static RokuTv read(String ip) throws Exception {
        String info = get(ip, "/query/device-info");
        if (!"true".equals(tag(info, "is-tv"))) return null;
        String name = tag(info, "friendly-device-name");
        if (name.isEmpty()) name = tag(info, "user-device-name");
        RokuTv tv = new RokuTv(ip, name.isEmpty() ? "Roku TV" : name);
        try { tv.inputs.addAll(parseInputs(get(ip, "/query/apps"))); } catch (Exception ignored) {}
        if (tv.inputs.isEmpty()) for (int i = 1; i <= 3; i++) tv.inputs.add(new Input("tvinput.hdmi" + i, "HDMI " + i));
        try {
            Matcher m = Pattern.compile("<app\\b[^>]*\\bid=\"(tvinput\\.[^\"]+)\"").matcher(get(ip, "/query/active-app"));
            if (m.find()) tv.current = m.group(1);
        } catch (Exception ignored) {}
        return tv;
    }

    static List<Input> parseInputs(String xml) {
        List<Input> out = new ArrayList<>();
        Matcher m = Pattern.compile("<app\\b[^>]*\\bid=\"(tvinput\\.[A-Za-z0-9]+)\"[^>]*>([^<]*)</app>").matcher(xml);
        while (m.find()) if (key(m.group(1)) != null) out.add(new Input(m.group(1), unescape(m.group(2).trim())));
        return out;
    }

    private static Set<String> ssdp() {
        Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        for (InterfaceAddress ia : lan()) {
            try (DatagramSocket s = new DatagramSocket(new InetSocketAddress(ia.getAddress(), 0))) {
                byte[] q = ("M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nMan: \"ssdp:discover\"\r\n"
                        + "ST: roku:ecp\r\nMX: 1\r\n\r\n").getBytes("US-ASCII");
                DatagramPacket out = new DatagramPacket(q, q.length, InetAddress.getByName("239.255.255.250"), 1900);
                s.send(out);
                s.send(out);
                long end = System.currentTimeMillis() + 1600;
                byte[] buf = new byte[2048];
                for (long left; (left = end - System.currentTimeMillis()) > 0; ) {
                    s.setSoTimeout((int) left);
                    DatagramPacket in = new DatagramPacket(buf, buf.length);
                    try { s.receive(in); } catch (SocketTimeoutException done) { break; }
                    if (new String(in.getData(), 0, in.getLength(), "US-ASCII").toLowerCase(java.util.Locale.US).contains("roku:ecp"))
                        found.add(in.getAddress().getHostAddress());
                }
            } catch (Exception ignored) {}
        }
        return new LinkedHashSet<>(found);
    }

    private static Set<String> scan() {
        final Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        ExecutorService ex = Executors.newFixedThreadPool(32);
        for (InterfaceAddress ia : lan()) {
            byte[] a = ia.getAddress().getAddress();
            for (int i = 1; i < 255; i++) {
                if (i == (a[3] & 255)) continue;
                final String ip = (a[0] & 255) + "." + (a[1] & 255) + "." + (a[2] & 255) + "." + i;
                ex.execute(() -> {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(ip, PORT), 400);
                        found.add(ip);
                    } catch (Exception ignored) {}
                });
            }
        }
        ex.shutdown();
        try { ex.awaitTermination(8, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        ex.shutdownNow();
        synchronized (found) { return new LinkedHashSet<>(found); }
    }

    /** This box's own home-network addresses, without VPN tunnels. */
    private static List<InterfaceAddress> lan() {
        List<InterfaceAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint() || n.getName().startsWith("tun")) continue;
                for (InterfaceAddress ia : n.getInterfaceAddresses())
                    if (ia.getAddress() instanceof Inet4Address && ia.getAddress().isSiteLocalAddress()) out.add(ia);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ------------------------------------------------------------------ switching

    /** Shows an input on the TV: OK, BLOCKED (the TV refuses app control) or FAILED. */
    int show(Input in) {
        try {
            int code = post("/keypress/" + key(in.id));
            if (code / 100 == 2) return OK;
            // "Limited" network access refuses remote keys but can still allow opening an input like an app
            if (post("/launch/" + in.id) / 100 == 2) return OK;
            return code == 401 || code == 403 ? BLOCKED : FAILED;
        } catch (Exception e) {
            return FAILED;
        }
    }

    /** The remote key for an input id, null for one Lume doesn't know. */
    static String key(String id) {
        if (id.matches("tvinput\\.hdmi[1-4]")) return "InputHDMI" + id.charAt(id.length() - 1);
        if ("tvinput.cvbs".equals(id)) return "InputAV1";
        if ("tvinput.dtv".equals(id)) return "InputTuner";
        return null;
    }

    private int post(String path) throws Exception {
        HttpURLConnection con = open(ip, path);
        try {
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setFixedLengthStreamingMode(0);
            con.getOutputStream().close();
            return con.getResponseCode();
        } finally {
            con.disconnect();
        }
    }

    private static String get(String ip, String path) throws Exception {
        HttpURLConnection con = open(ip, path);
        try {
            if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0 && bo.size() < 1 << 20; ) bo.write(b, 0, n);
                return bo.toString("UTF-8");
            }
        } finally {
            con.disconnect();
        }
    }

    private static HttpURLConnection open(String ip, String path) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL("http://" + ip + ":" + PORT + path).openConnection();
        con.setConnectTimeout(2000);
        con.setReadTimeout(4000);
        return con;
    }

    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + ">([^<]*)</" + name + ">").matcher(xml);
        return m.find() ? unescape(m.group(1).trim()) : "";
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#39;", "'").replace("&amp;", "&");
    }
}
