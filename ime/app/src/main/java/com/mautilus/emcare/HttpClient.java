package com.mautilus.emcare;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Minimal JSON-over-HTTPS client, substitutable in unit tests. */
public interface HttpClient {

    final class Response {
        public final int status;
        public final String body;

        public Response(int status, String body) {
            this.status = status;
            this.body = body == null ? "" : body;
        }
    }

    /** Performs a POST with a JSON body. Network failures are thrown as exceptions. */
    Response postJson(String url, Map<String, String> headers, String jsonBody) throws Exception;

    /** Default implementation based on {@link HttpURLConnection} (no extra SOUP). */
    HttpClient DEFAULT = (url, headers, jsonBody) -> {
        byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json");
            for (Map.Entry<String, String> h : headers.entrySet()) {
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) { out.write(payload); }
            int status = conn.getResponseCode();
            String body;
            try (InputStream in = status >= 200 && status < 300
                    ? conn.getInputStream() : conn.getErrorStream()) {
                body = read(in);
            }
            return new Response(status, body);
        } finally {
            conn.disconnect();
        }
    };

    static String read(InputStream in) throws java.io.IOException {
        if (in == null) return "";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int total = 0;
        int n;
        // Responses from EMD are small JSON objects; cap defensively.
        while ((n = in.read(chunk)) != -1 && total < 64 * 1024) {
            buffer.write(chunk, 0, n);
            total += n;
        }
        return buffer.toString("UTF-8");
    }
}
