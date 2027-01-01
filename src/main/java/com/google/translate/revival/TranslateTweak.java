package com.google.translate.revival;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.ple.sdk.AbstractTweak;
import net.ple.sdk.Request;
import net.ple.sdk.Response;
import net.ple.sdk.TweakContext;

public class TranslateTweak extends AbstractTweak {

    private static final String[] HOSTS = {
        "translate.googleapis.com",
        "translate.google.com"
    };

    private static final String[] DIRECT_BASES = {
        "https://clients5.google.com/translate_a/single",
        "https://translate.googleapis.com/translate_a/single"
    };

    private String proxyUrl = "";
    private boolean fallbackLegacy = true;
    private TextToSpeech localTts;
    private boolean ttsReady = false;
    private final android.os.Handler mainHandler = new android.os.Handler(Looper.getMainLooper());

    @Override
    public void onLoad(final TweakContext ctx) throws Exception {
        super.onLoad(ctx);
        loadSettings(ctx);
        initLocalTts(ctx);

        for (String host : HOSTS) {
            registerTranslateHandler(ctx, host, "/translate_a/single");
            registerTranslateHandler(ctx, host, "/translate_a/t");
            registerLanguagesHandler(ctx, host, "/translate_a/l");
            registerHandwritingHandler(ctx, host, "/translate_a/hw");
            registerTtsHandler(ctx, host, "/translate_tts");
            registerNoopHandler(ctx, host, "/gen204");
        }
    }

    private void initLocalTts(final TweakContext ctx) {
        try {
            Context androidCtx = resolveAndroidContext(ctx);
            if (androidCtx == null) {
                return;
            }
            localTts = new TextToSpeech(androidCtx, new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(int status) {
                    ttsReady = (status == TextToSpeech.SUCCESS);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private Context resolveAndroidContext(final TweakContext ctx) {
        if (ctx == null) {
            return null;
        }
        String[] methods = {"getContext", "getApplicationContext", "context"};
        for (String m : methods) {
            try {
                Object res = ctx.getClass().getMethod(m).invoke(ctx);
                if (res instanceof Context) {
                    return (Context) res;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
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
        ctx.router().get(host, path, new net.ple.sdk.Handler() {
            @Override
            public Response handle(Request request) {
                String query = request.queryParam("q");
                String sourceLang = defaultIfEmpty(request.queryParam("sl"), "auto");
                String targetLang = defaultIfEmpty(request.queryParam("tl"), "es");

                if (query == null || query.trim().isEmpty()) {
                    return jsonResponse(buildV2Response("", sourceLang, "", ""));
                }

                List<String> bases = new ArrayList<String>();
                if (proxyUrl != null && !proxyUrl.isEmpty()) {
                    bases.add(proxyUrl);
                }
                for (String direct : DIRECT_BASES) {
                    bases.add(direct);
                }

                for (String base : bases) {
                    try {
                        String separator = base.contains("?") ? "&" : "?";
                        String endpoint = base + separator
                                + "client=gtx"
                                + "&sl=" + encode(sourceLang)
                                + "&tl=" + encode(targetLang)
                                + "&dt=t"
                                + "&dt=rm"
                                + "&q=" + encode(query);

                        String body = fetchGetText(endpoint);
                        if (body != null && !body.trim().isEmpty()) {
                            String adapted = adaptToV2Json(body, query, sourceLang);
                            if (adapted != null && !adapted.isEmpty()) {
                                return jsonResponse(adapted);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }

                return fallbackOrEmptyV2(query, sourceLang);
            }
        });
    }

    private void registerTtsHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new net.ple.sdk.Handler() {
            @Override
            public Response handle(Request request) {
                String text = request.queryParam("q");
                String lang = defaultIfEmpty(request.queryParam("tl"), "es");

                // 1) Si hay proxyUrl, intentamos obtener MP3 real desde el proxy
                if (proxyUrl != null && !proxyUrl.isEmpty()) {
                    try {
                        String baseTts = proxyUrl.replace("/translate_a/single", "/translate_tts");
                        String sep = baseTts.contains("?") ? "&" : "?";
                        String url = baseTts + sep
                                + "ie=UTF-8"
                                + "&tl=" + encode(lang)
                                + "&q=" + encode(defaultIfEmpty(text, ""));
                        byte[] audio = fetchBytes(url);
                        if (audio != null && audio.length > 64) {
                            return audioResponse(audio);
                        }
                    } catch (Exception ignored) {
                    }
                }

                // 2) Sin proxy (o si falla el audio remoto): disparamos TTS local en el S3 Mini
                if (text != null && !text.trim().isEmpty()) {
                    speakLocal(text.trim(), lang);
                }
                return Response.text("");
            }
        });
    }

    private void speakLocal(final String text, final String lang) {
        if (localTts == null || !ttsReady) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Locale locale = localeFromLang(lang);
                    localTts.setLanguage(locale);
                    localTts.speak(text, TextToSpeech.QUEUE_FLUSH, null);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private Locale localeFromLang(final String lang) {
        if (lang == null || lang.isEmpty()) {
            return Locale.getDefault();
        }
        String lower = lang.toLowerCase(Locale.ROOT);
        if (lower.startsWith("es")) {
            return new Locale("es", "ES");
        }
        if (lower.startsWith("en")) {
            return Locale.US;
        }
        if (lower.startsWith("fr")) {
            return Locale.FRANCE;
        }
        return new Locale(lower);
    }

    private Response fallbackOrEmptyV2(final String query, final String sourceLang) {
        if (fallbackLegacy) {
            return jsonResponse(buildV2Response(query, sourceLang, "", ""));
        }
        return jsonResponse("{\"sentences\":[],\"src\":\"en\"}");
    }

    private String adaptToV2Json(final String raw, final String orig, final String sourceLang) {
        String trimmed = raw.trim();
        String defaultSrc = "auto".equals(sourceLang) ? "en" : sourceLang;

        if (trimmed.startsWith("{") && trimmed.contains("\"sentences\"")) {
            if (!trimmed.contains("\"src\"")) {
                int lastBrace = trimmed.lastIndexOf('}');
                if (lastBrace > 0) {
                    return trimmed.substring(0, lastBrace)
                            + ",\"src\":\"" + escapeJson(defaultSrc) + "\"}";
                }
            }
            return trimmed;
        }

        List<String[]> chunks = extractSentenceChunks(trimmed);
        if (!chunks.isEmpty()) {
            String detectedSrc = extractDetectedLang(trimmed, defaultSrc);
            StringBuilder sb = new StringBuilder();
            sb.append("{\"sentences\":[");
            for (int i = 0; i < chunks.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                String[] item = chunks.get(i);
                sb.append("{\"trans\":\"").append(escapeJson(item[0])).append('"')
                  .append(",\"orig\":\"").append(escapeJson(item[1])).append('"')
                  .append(",\"translit\":\"").append(escapeJson(item[2])).append('"')
                  .append(",\"src_translit\":\"").append(escapeJson(item[3])).append("\"}");
            }
            sb.append("],\"src\":\"").append(escapeJson(detectedSrc)).append("\"}");
            return sb.toString();
        }
        return null;
    }

    private List<String[]> extractSentenceChunks(final String json) {
        List<String[]> result = new ArrayList<String[]>();
        int idx = 0;
        int len = json.length();
        while (idx < len - 1) {
            if (json.charAt(idx) == '[' && json.charAt(idx + 1) == '"') {
                int start = idx;
                int[] endHolder = new int[1];
                List<String> fields = readJsonStringArray(json, start, endHolder);
                if (fields != null && fields.size() >= 2) {
                    String trans = fields.get(0);
                    String orig = fields.get(1);
                    String translit = fields.size() > 2 ? fields.get(2) : "";
                    String srcTranslit = fields.size() > 3 ? fields.get(3) : "";
                    result.add(new String[] { trans, orig, translit, srcTranslit });
                    idx = endHolder[0];
                    continue;
                }
            }
            idx++;
        }
        return result;
    }

    private List<String> readJsonStringArray(final String s, final int start, final int[] endOut) {
        List<String> items = new ArrayList<String>();
        int i = start + 1;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ',') {
                i++;
                continue;
            }
            if (c == ']') {
                endOut[0] = i + 1;
                return items;
            }
            if (c == '"') {
                StringBuilder val = new StringBuilder();
                i++;
                boolean escaped = false;
                while (i < len) {
                    char ch = s.charAt(i);
                    if (escaped) {
                        switch (ch) {
                            case '"': val.append('"'); break;
                            case '\\': val.append('\\'); break;
                            case '/': val.append('/'); break;
                            case 'n': val.append('\n'); break;
                            case 'r': val.append('\r'); break;
                            case 't': val.append('\t'); break;
                            default: val.append(ch); break;
                        }
                        escaped = false;
                    } else if (ch == '\\') {
                        escaped = true;
                    } else if (ch == '"') {
                        i++;
                        break;
                    } else {
                        val.append(ch);
                    }
                    i++;
                }
                items.add(val.toString());
            } else if (s.startsWith("null", i)) {
                items.add("");
                i += 4;
            } else {
                while (i < len && s.charAt(i) != ',' && s.charAt(i) != ']') {
                    i++;
                }
            }
        }
        return null;
    }

    private String extractDetectedLang(final String json, final String fallback) {
        int lastComma = json.lastIndexOf(',');
        if (lastComma > 0) {
            String tail = json.substring(Math.max(0, json.length() - 40));
            int quote1 = tail.indexOf('"');
            if (quote1 >= 0) {
                int quote2 = tail.indexOf('"', quote1 + 1);
                if (quote2 > quote1) {
                    String candidate = tail.substring(quote1 + 1, quote2);
                    if (candidate.length() >= 2 && candidate.length() <= 8) {
                        return candidate;
                    }
                }
            }
        }
        return fallback;
    }

    private String buildV2Response(
            final String orig, final String sourceLang, final String translit, final String srcTranslit) {
        String src = "auto".equals(sourceLang) ? "en" : sourceLang;
        String escOrig = escapeJson(orig);
        return "{\"sentences\":[{"
                + "\"trans\":\"" + escOrig + "\","
                + "\"orig\":\"" + escOrig + "\","
                + "\"translit\":\"" + escapeJson(translit) + "\","
                + "\"src_translit\":\"" + escapeJson(srcTranslit) + "\""
                + "}],\"src\":\"" + escapeJson(src) + "\"}";
    }

    private String escapeJson(final String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    private Response jsonResponse(final String body) {
        try {
            Method textWithType = Response.class.getMethod("text", String.class, String.class);
            Object resp = textWithType.invoke(null, body, "application/json; charset=UTF-8");
            if (resp instanceof Response) {
                return (Response) resp;
            }
        } catch (Exception ignored) {
        }
        return Response.text(body);
    }

    private Response audioResponse(final byte[] data) {
        try {
            for (Method m : Response.class.getMethods()) {
                if (m.getName().equals("bytes") || m.getName().equals("binary")) {
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length == 2 && params[0] == byte[].class && params[1] == String.class) {
                        Object resp = m.invoke(null, data, "audio/mpeg");
                        if (resp instanceof Response) {
                            return (Response) resp;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return Response.text("");
    }

    private void registerLanguagesHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new net.ple.sdk.Handler() {
            @Override
            public Response handle(Request request) {
                String payload = "1("
                        + "{\"sl\":{\"auto\":\"Auto\",\"en\":\"English\",\"es\":\"Spanish\"},"
                        + "\"tl\":{\"en\":\"English\",\"es\":\"Spanish\",\"fr\":\"French\"}"
                        + ")";
                return Response.text(payload);
            }
        });
    }

    private void registerHandwritingHandler(final TweakContext ctx, final String host, final String path) {
        final net.ple.sdk.Handler hwHandler = new net.ple.sdk.Handler() {
            @Override
            public Response handle(Request request) {
                return Response.text("[\"SUCCESS\",[]]");
            }
        };

        ctx.router().get(host, path, hwHandler);
        registerPostIfSupported(ctx.router(), host, path, hwHandler);
    }

    private void registerNoopHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new net.ple.sdk.Handler() {
            @Override
            public Response handle(Request request) {
                return Response.text("");
            }
        });
    }

    private void registerPostIfSupported(
            final Object router, final String host, final String path, final net.ple.sdk.Handler handler) {
        if (router == null) {
            return;
        }
        try {
            Method postMethod = router.getClass().getMethod(
                    "post", String.class, String.class, net.ple.sdk.Handler.class);
            postMethod.invoke(router, host, path, handler);
            return;
        } catch (Exception ignored) {
        }
        try {
            Method routeMethod = router.getClass().getMethod(
                    "route", String.class, String.class, String.class, net.ple.sdk.Handler.class);
            routeMethod.invoke(router, "POST", host, path, handler);
        } catch (Exception ignored) {
        }
    }

    private String fetchGetText(final String endpoint) throws Exception {
        byte[] raw = fetchBytes(endpoint);
        if (raw == null || raw.length == 0) {
            return null;
        }
        return new String(raw, "UTF-8");
    }

    private byte[] fetchBytes(final String endpoint) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setRequestProperty("Accept", "*/*");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);

            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                return null;
            }

            in = conn.getInputStream();
            if (in == null) {
                return null;
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            if (in != null) {
                try {
                    in.close();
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
