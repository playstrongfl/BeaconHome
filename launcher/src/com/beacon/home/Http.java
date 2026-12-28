package com.beacon.home;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

final class Http {
    private Http() {}

    /** The answer to a request, once it's a good one. The caller reads it and disconnects. */
    static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(8000);
        con.setReadTimeout(12000);
        con.setRequestProperty("User-Agent", "BeaconHome/2.0 (Android TV)");
        int code;
        try { code = con.getResponseCode(); } catch (Exception e) { con.disconnect(); throw e; }
        if (code != 200) { con.disconnect(); throw new Exception("HTTP " + code); }
        return con;
    }

    static String get(String url) throws Exception {
        HttpURLConnection con = open(url);
        try {
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                return bo.toString("UTF-8");
            }
        } finally {
            con.disconnect();
        }
    }
}
