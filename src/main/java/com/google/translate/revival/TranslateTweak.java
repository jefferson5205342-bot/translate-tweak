package com.google.translate.revival;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import net.ple.sdk.AbstractTweak;
import net.ple.sdk.Handler;
import net.ple.sdk.Request;
import net.ple.sdk.Response;
import net.ple.sdk.TweakContext;

public class TranslateTweak extends AbstractTweak {

    @Override
    public void onLoad(final TweakContext ctx) throws Exception {
        super.onLoad(ctx);
        registerTranslateRoute(ctx, "translate.googleapis.com", "/translate_a/single");
        registerTranslateRoute(ctx, "translate.google.com", "/translate_a/single");
        registerTranslateRoute(ctx, "translate.google.com", "/translate_a");
    }

    private void registerTranslateRoute(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                String query = request.queryParam("q");
                String sourceLang = request.queryParam("sl");
                String targetLang = request.queryParam("tl");

                if (query == null || query.isEmpty()) {
                    return Response.text("[]");
                }
                if (sourceLang == null || sourceLang.isEmpty()) {
                    sourceLang = "auto";
                }
                if (targetLang == null || targetLang.isEmpty()) {
                    targetLang = "es";
                }

                HttpURLConnection conn = null;
                BufferedReader reader = null;
                try {
                    String encodedQuery = URLEncoder.encode(query, "UTF-8");
                    String encodedSource = URLEncoder.encode(sourceLang, "UTF-8");
                    String encodedTarget = URLEncoder.encode(targetLang, "UTF-8");
                    String endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                            + encodedSource + "&tl=" + encodedTarget + "&dt=t&q=" + encodedQuery;

                    URL url = new URL(endpoint);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);

                    int status = conn.getResponseCode();
                    InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                    if (stream == null) {
                        return Response.text("Error: HTTP " + status);
                    }

                    reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                    return Response.text(sb.toString());
                } catch (Exception e) {
                    return Response.text("Error: " + e.getMessage());
                } finally {
                    if (reader != null) {
                        try {
                            reader.close();
                        } catch (Exception ignored) {
                        }
                    }
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        });
    }
}
