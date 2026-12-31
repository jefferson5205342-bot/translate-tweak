package com.ejemplo.tweak.translate;

import net.ple.sdk.Handler;
import net.ple.sdk.Request;
import net.ple.sdk.Response;
import net.ple.sdk.Tweak;
import net.ple.sdk.TweakContext;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

public class TranslateTweak implements Tweak {

    @Override
    public void onLoad(final TweakContext ctx) throws Exception {
        ctx.router().get("translate.googleapis.com", "/translate_a/single", new Handler() {
            @Override
            public Response handle(Request request) {
                try {
                    String q = request.queryParam("q");
                    String sl = request.queryParam("sl");
                    String tl = request.queryParam("tl");

                    if (q == null || q.length() == 0) {
                        return Response.text("[]");
                    }
                    if (sl == null || sl.length() == 0) {
                        sl = "auto";
                    }
                    if (tl == null || tl.length() == 0) {
                        tl = "es";
                    }

                    String encodedQ = URLEncoder.encode(q, "UTF-8");
                    String endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                            + sl + "&tl=" + tl + "&dt=t&q=" + encodedQ;

                    HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(10000);

                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                    reader.close();
                    conn.disconnect();

                    return Response.text(sb.toString());
                } catch (Exception e) {
                    return Response.text("Error: " + e.getMessage());
                }
            }
        });
    }
}
