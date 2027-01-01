package com.google.translate.revival;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import net.ple.sdk.AbstractTweak;
import net.ple.sdk.Handler;
import net.ple.sdk.Request;
import net.ple.sdk.Response;
import net.ple.sdk.TweakContext;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

public class TranslateTweak extends AbstractTweak {

    private static final String DEFAULT_TRANSLATE_BASE =
            "https://translate.googleapis.com/translate_a/single";
    private static final String[] HOSTS = {
        "translate.googleapis.com",
        "translate.google.com"
    };

    private String proxyUrl = "";
    private boolean fallbackLegacy = true;

    @Override
    public void onLoad(final TweakContext ctx) throws Exception {
        super.onLoad(ctx);
        loadSettings(ctx);

        for (String host : HOSTS) {
            registerTranslateHandler(ctx, host, "/translate_a/single");
            registerTranslateHandler(ctx, host, "/translate_a/t");
            registerLanguagesHandler(ctx, host, "/translate_a/l");
            registerHandwritingHandler(ctx, host, "/translate_a/hw");
            registerNoopHandler(ctx, host, "/translate_tts");
            registerNoopHandler(ctx, host, "/gen204");
        }
    }

    private void loadSettings(final TweakContext ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Object value = ctx.getClass().getMethod("getSetting", String.class).invoke(ctx, "proxyUrl");
            if (value instanceof String) {
                proxyUrl = ((String) value).trim();
            }
        } catch (Exception ignored) {
        }
        try {
            Object value = ctx.getClass().getMethod("getBoolSetting", String.class).invoke(ctx, "fallbackLegacy");
            if (value instanceof Boolean) {
                fallbackLegacy = (Boolean) value;
            }
        } catch (Exception ignored) {
        }
    }

    private void registerTranslateHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                String query = request.queryParam("q");
                String sourceLang = defaultIfEmpty(request.queryParam("sl"), "auto");
                String targetLang = defaultIfEmpty(request.queryParam("tl"), "es");

                if (query == null || query.trim().isEmpty()) {
                    return jsonResponse(buildV2Response("", sourceLang, "", ""));
                }

                if (proxyUrl == null || proxyUrl.isEmpty()) {
                    if (fallbackLegacy) {
                        return jsonResponse(buildV2Response(query, sourceLang, "", ""));
                    }
                    return jsonResponse("{\"sentences\":[]}");
                }

                try {
                    String separator = proxyUrl.contains("?") ? "&" : "?";
                    String endpoint = proxyUrl + separator
                            + "client=gtx"
                            + "&sl=" + encode(sourceLang)
                            + "&tl=" + encode(targetLang)
                            + "&dt=t"
                            + "&dt=rm"
                            + "&q=" + encode(query);

                    String body = fetchGet(endpoint);
                    if (body == null || body.trim().isEmpty()) {
                        return fallbackOrEmptyV2(query, sourceLang);
                    }

                    String adapted = adaptToV2Json(body, query, sourceLang);
                    return jsonResponse(adapted);
                } catch (Exception e) {
                    return fallbackOrEmptyV2(query, sourceLang);
                }
            }
        });
    }

    private Response fallbackOrEmptyV2(final String query, final String sourceLang) {
        if (fallbackLegacy) {
            return jsonResponse(buildV2Response(query, sourceLang, "", ""));
        }
        return jsonResponse("{\"sentences\":[]}");
    }

    private String adaptToV2Json(final String raw, final String orig, final String sourceLang) {
        String trimmed = raw.trim();
        try {
            Object parsed = new JSONTokener(trimmed).nextValue();

            // Si ya viene en formato v2.0 con "sentences", lo respetamos
            if (parsed instanceof JSONObject) {
                JSONObject obj = (JSONObject) parsed;
                if (obj.has("sentences")) {
                    if (!obj.has("src")) {
                        obj.put("src", "auto".equals(sourceLang) ? "en" : sourceLang);
                    }
                    return obj.toString();
                }
            }

            // Formato single/gtx: [[["Hola","Hello",null,null,3]],null,"en",...]
            if (parsed instanceof JSONArray) {
                JSONArray root = (JSONArray) parsed;
                List<JSONObject> sentences = new ArrayList<JSONObject>();
                String detectedSrc = "auto".equals(sourceLang) ? "en" : sourceLang;

                if (root.length() > 2 && root.optString(2, "").length() > 0) {
                    detectedSrc = root.optString(2, detectedSrc);
                }

                JSONArray chunks = root.optJSONArray(0);
                if (chunks != null) {
                    for (int i = 0; i < chunks.length(); i++) {
                        JSONArray item = chunks.optJSONArray(i);
                        if (item == null || item.length() < 2) {
                            continue;
                        }
                        String trans = item.optString(0, "");
                        String srcText = item.optString(1, orig);
                        String translit = item.length() > 2 ? item.optString(2, "") : "";
                        String srcTranslit = item.length() > 3 ? item.optString(3, "") : "";

                        JSONObject s = new JSONObject();
                        s.put("trans", trans);
                        s.put("orig", srcText);
                        s.put("translit", translit);
                        s.put("src_translit", srcTranslit);
                        sentences.add(s);
                    }
                }

                if (!sentences.isEmpty()) {
                    JSONObject out = new JSONObject();
                    out.put("sentences", new JSONArray(sentences));
                    out.put("src", detectedSrc);
                    return out.toString();
                }
            }
        } catch (Exception ignored) {
        }
        return buildV2Response(orig, sourceLang, "", "");
    }

    private String buildV2Response(
            final String orig, final String sourceLang, final String translit, final String srcTranslit) {
        try {
            JSONObject s = new JSONObject();
            s.put("trans", orig);
            s.put("orig", orig);
            s.put("translit", translit);
            s.put("src_translit", srcTranslit);

            JSONArray arr = new JSONArray();
            arr.put(s);

            JSONObject out = new JSONObject();
            out.put("sentences", arr);
            out.put("src", "auto".equals(sourceLang) ? "en" : sourceLang);
            return out.toString();
        } catch (Exception e) {
            return "{\"sentences\":[],\"src\":\"en\"}";
        }
    }

    private Response jsonResponse(final String body) {
        try {
            Method textWithType = Response.class.getMethod(
                    "text", String.class, String.class);
            Object resp = textWithType.invoke(null, body, "application/json; charset=UTF-8");
            if (resp instanceof Response) {
                return (Response) resp;
            }
        } catch (Exception ignored) {
        }
        return Response.text(body);
    }

    private void registerLanguagesHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                // Formato JSONP 1(...) esperado por libraries/d/f.smali
                String payload = "1("
                        + "{\"sl\":{\"auto\":\"Auto\",\"en\":\"English\",\"es\":\"Spanish\"},"
                        + "\"tl\":{\"en\":\"English\",\"es\":\"Spanish\",\"fr\":\"French\"}"
                        + ")";
                return Response.text(payload);
            }
        });
    }

    private void registerHandwritingHandler(final TweakContext ctx, final String host, final String path) {
        final Handler hwHandler = new Handler() {
            @Override
            public Response handle(Request request) {
                return Response.text("[\"SUCCESS\",[]]");
            }
        };

        ctx.router().get(host, path, hwHandler);
        registerPostIfSupported(ctx.router(), host, path, hwHandler);
    }

    private void registerNoopHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                return Response.text("");
            }
        });
    }

    private void registerPostIfSupported(
            final Object router, final String host, final String path, final Handler handler) {
        if (router == null) {
            return;
        }
        try {
            Method postMethod = router.getClass().getMethod(
                    "post", String.class, String.class, Handler.class);
            postMethod.invoke(router, host, path, handler);
            return;
        } catch (Exception ignored) {
        }
        try {
            Method routeMethod = router.getClass().getMethod(
                    "route", String.class, String.class, String.class, Handler.class);
            routeMethod.invoke(router, "POST", host, path, handler);
        } catch (Exception ignored) {
        }
    }

    private String fetchGet(final String endpoint) throws Exception {
        HttpURLConnection conn = null;
        BufferedReader reader = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);

            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                return null;
            }

            InputStream stream = conn.getInputStream();
            if (stream == null) {
                return null;
            }

            reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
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

    private String encode(final String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private String defaultIfEmpty(final String value, final String fallback) {
        return (value == null || value.trim().isEmpty()) ? fallback : value.trim();
    }
}
