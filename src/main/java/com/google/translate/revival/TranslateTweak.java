package com.google.translate.revival;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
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

public class TranslateTweak extends AbstractTweak {

    private static final String TAG = "PLE_TTS";

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 8000;

    private static final String[] HOSTS = {
        "translate.googleapis.com",
        "translate.google.com"
    };

    private static final String VOICE_SEARCH_HOST = "www.google.com";

    private static final String[] DIRECT_BASES = {
        "https://clients5.google.com/translate_a/single",
        "https://translate.googleapis.com/translate_a/single"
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
            registerTtsHandler(ctx, host, "/translate_tts");
            registerNoopHandler(ctx, host, "/gen204");
        }

        registerVoiceSearchHandlers(ctx, VOICE_SEARCH_HOST);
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

    private void registerVoiceSearchHandlers(final TweakContext ctx, final String host) {
        final Handler voiceHandler = new Handler() {
            @Override
            public Response handle(Request request) {
                String path = safePath(request);
                String method = safeMethod(request);
                String pair = safeQueryParam(request, "pair");
                log("w", "VOICE_SEARCH " + method + " " + path + " pair=" + pair);

                if ("/m/voice-search/down".equals(path)) {
                    Response resp = Response.status(204);
                    return resp != null ? resp : Response.text("");
                }
                return Response.text("");
            }
        };

        // Si el router de tu SDK ya trata "/m/voice-search/" como prefijo y lanza
        // "Duplicate route" al agregar /down y /up, deja solo las dos primeras líneas.
        ctx.router().get(host, "/m/voice-search/", voiceHandler);
        ctx.router().post(host, "/m/voice-search/", voiceHandler);
        safeRegisterSubRoute(ctx, host, "/m/voice-search/down", voiceHandler);
        safeRegisterSubRoute(ctx, host, "/m/voice-search/up", voiceHandler);
    }

    private void safeRegisterSubRoute(
            final TweakContext ctx, final String host, final String path, final Handler handler) {
        try {
            ctx.router().get(host, path, handler);
        } catch (IllegalArgumentException ignored) {
        }
        try {
            ctx.router().post(host, path, handler);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private String safePath(final Request request) {
        if (request == null) {
            return "";
        }
        try {
            Method m = request.getClass().getMethod("path");
            Object out = m.invoke(request);
            return out instanceof String ? (String) out : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private String safeMethod(final Request request) {
        if (request == null) {
            return "";
        }
        try {
            return defaultIfEmpty(request.method(), "");
        } catch (Exception ignored) {
            return "";
        }
    }

    private String safeQueryParam(final Request request, final String key) {
        if (request == null || key == null) {
            return "";
        }
        try {
            String val = request.queryParam(key);
            return val != null ? val : "";
        } catch (Exception ignored) {
            return "";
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
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                String text = defaultIfEmpty(request.queryParam("q"), "");
                if (text.isEmpty()) {
                    text = defaultIfEmpty(request.queryParam("text"), "");
                }
                String lang = defaultIfEmpty(request.queryParam("tl"), "");
                if (lang.isEmpty()) {
                    lang = defaultIfEmpty(request.queryParam("lang"), "es");
                }
                if (text.isEmpty()) {
                    log("w", "Empty TTS text");
                    return errorOrEmptyResponse(400, "Empty TTS text");
                }

                String[] probeClients = { "tw-ob", "gtx", "at" };
                byte[] audio = null;

                List<String> ttsBases = new ArrayList<String>();
                if (proxyUrl != null && !proxyUrl.isEmpty()) {
                    String normalized = proxyUrl.replaceAll("/+$", "");
                    if (normalized.contains("/translate_a/single")) {
                        normalized = normalized.replace("/translate_a/single", "/translate_tts");
                    } else if (!normalized.endsWith("/translate_tts")) {
                        normalized = normalized + "/translate_tts";
                    }
                    ttsBases.add(normalized);
                }
                ttsBases.add("https://translate.google.com/translate_tts");
                ttsBases.add("https://translate.googleapis.com/translate_tts");

                outer:
                for (String base : ttsBases) {
                    for (String client : probeClients) {
                        try {
                            String sep = base.contains("?") ? "&" : "?";
                            String url = base + sep
                                    + "ie=UTF-8"
                                    + "&client=" + encode(client)
                                    + "&tl=" + encode(lang)
                                    + "&q=" + encode(text);

                            byte[] candidate = fetchTtsBytes(url, lang);
                            if (candidate != null && candidate.length > 128 && !looksLikeHtmlOrJson(candidate)) {
                                audio = candidate;
                                log("d", "OK base=" + base + " client=" + client + " bytes=" + candidate.length);
                                break outer;
                            }
                            int len = (candidate == null) ? -1 : candidate.length;
                            log("w", "REJECT base=" + base + " client=" + client + " len=" + len);
                        } catch (Exception e) {
                            log("e", "ERR base=" + base + " client=" + client + ": " + e.getMessage());
                        }
                    }
                }

                if (audio == null) {
                    return errorOrEmptyResponse(502, "TTS fetch failed");
                }

                Response resp = audioResponse(audio);
                if (resp != null) {
                    log("d", "audioResponse OK");
                    return resp;
                }

                log("e", "audioResponse returned NULL");
                return errorOrEmptyResponse(500, "No audioResponse");
            }
        });
    }

    private Response errorOrEmptyResponse(final int status, final String message) {
        Response resp = Response.status(status);
        if (resp != null) {
            return resp;
        }
        return Response.text(message != null ? message : "");
    }

    private void log(final String level, final String msg) {
        try {
            Class<?> logClass = Class.forName("android.util.Log");
            Method m = logClass.getMethod(level, String.class, String.class);
            m.invoke(null, TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private boolean looksLikeHtmlOrJson(final byte[] data) {
        int limit = Math.min(data.length, 32);
        String head = new String(data, 0, limit).trim().toLowerCase();
        return head.startsWith("<")
                || head.startsWith("<!doctype")
                || head.startsWith("{")
                || head.startsWith("[");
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
            return sanitizeV2Sentences(trimmed, defaultSrc);
        }

        String firstArray = extractFirstRootArray(trimmed);
        List<String[]> chunks = extractSentenceChunks(firstArray != null ? firstArray : trimmed);
        if (!chunks.isEmpty()) {
            String detectedSrc = extractDetectedLang(trimmed, defaultSrc);
            StringBuilder sb = new StringBuilder();
            sb.append("{\"sentences\":[");
            boolean wroteAny = false;
            for (int i = 0; i < chunks.size(); i++) {
                String[] item = chunks.get(i);
                String trans = cleanTranslatedText(item[0]);
                String srcText = cleanTranslatedText(item[1]);
                if (trans.isEmpty() || looksLikeTraceHash(trans)) {
                    continue;
                }
                if (wroteAny) {
                    sb.append(',');
                }
                sb.append("{\"trans\":\"").append(escapeJson(trans)).append('"')
                  .append(",\"orig\":\"").append(escapeJson(srcText)).append('"')
                  .append(",\"translit\":\"\"")
                  .append(",\"src_translit\":\"\"}");
                wroteAny = true;
            }
            if (wroteAny) {
                sb.append("],\"src\":\"").append(escapeJson(detectedSrc)).append("\"}");
                return sb.toString();
            }
        }
        return null;
    }

    private String extractFirstRootArray(final String json) {
        if (!json.startsWith("[")) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 1) {
                    return json.substring(0, i + 1);
                }
            }
        }
        return null;
    }

    private String cleanTranslatedText(final String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\?[0-9a-fA-F]{12,}$", "").trim();
    }

    private boolean looksLikeTraceHash(final String text) {
        return text.matches("^[0-9a-fA-F]{16,}$");
    }

    private String sanitizeV2Sentences(final String json, final String defaultSrc) {
        String cleaned = json.replaceAll("\\?[0-9a-fA-F]{12,}", "");
        if (!cleaned.contains("\"src\"")) {
            int lastBrace = cleaned.lastIndexOf('}');
            if (lastBrace > 0) {
                cleaned = cleaned.substring(0, lastBrace)
                        + ",\"src\":\"" + escapeJson(defaultSrc) + "\"}";
            }
        }
        return cleaned;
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
        return Response.json(200, body);
    }

    private Response audioResponse(final byte[] data) {
        if (data == null || data.length == 0) {
            log("e", "audioResponse: data null/empty");
            return null;
        }
        log("d", "audioResponse: Response.bytes len=" + data.length);
        return Response.bytes(200, "audio/mpeg", data);
    }

    private void registerLanguagesHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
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

    private String fetchGetText(final String endpoint) throws Exception {
        byte[] raw = fetchTtsBytes(endpoint, "en");
        if (raw == null || raw.length == 0) {
            return null;
        }
        return new String(raw, "UTF-8");
    }

    private byte[] fetchTtsBytes(final String endpoint, final String lang) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 4.1.2)");
            conn.setRequestProperty("Referer", "https://translate.google.com/");
            conn.setRequestProperty("Accept-Language", lang + ",en;q=0.8");
            conn.setRequestProperty("Accept", "audio/mpeg,*/*");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);

            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                log("w", "HTTP " + status + " for " + endpoint);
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
