package com.google.translate.revival;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

import net.ple.sdk.PleTweak;
import net.ple.sdk.RouteContext;
import net.ple.sdk.Response;

public class TranslateTweak extends PleTweak {

    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 3000;

    // Prioriza el contrato real del APK (client=at) y deja alternativas cortas solo si hace falta
    private static final String[] TTS_BASES = {
        "https://translate.google.com/translate_tts",
        "https://translate.googleapis.com/translate_tts"
    };

    private static final String[] TTS_CLIENTS = {
        "at",
        "tw-ob"
    };

    @Override
    public void onRegister() {
        // Mantén aquí tus rutas de traducción existentes y registra TTS con parámetros compatibles
        registerRoute("/translate_tts", this::handleTts);
    }

    private Response handleTts(RouteContext ctx) {
        Map<String, String> q = parseQuery(ctx.rawQuery());
        String text = firstNonEmpty(q.get("q"), q.get("text"));
        String lang = firstNonEmpty(q.get("tl"), q.get("lang"), "es");
        String total = firstNonEmpty(q.get("total"), "1");
        String idx = firstNonEmpty(q.get("idx"), "0");
        String prev = q.get("prev");
        String iid = q.get("iid");

        if (text == null || text.trim().isEmpty()) {
            return emptyAudioResponse();
        }

        String proxyUrl = System.getProperty("ple.tts.proxy", "");
        byte[] audio = null;

        // 1. Proxy explícito (si está configurado)
        if (proxyUrl != null && !proxyUrl.trim().isEmpty()) {
            String target = appendQuery(proxyUrl.trim(), buildTtsQuery(text, lang, total, idx, prev, iid, "at"));
            audio = fetchAudioBytes(target);
        }

        // 2. Fallback directo rápido (sin multiplicar loops largos)
        if (!isValidAudio(audio)) {
            for (String base : TTS_BASES) {
                for (String client : TTS_CLIENTS) {
                    String url = base + "?" + buildTtsQuery(text, lang, total, idx, prev, iid, client);
                    audio = fetchAudioBytes(url);
                    if (isValidAudio(audio)) {
                        break;
                    }
                }
                if (isValidAudio(audio)) {
                    break;
                }
            }
        }

        if (!isValidAudio(audio)) {
            return emptyAudioResponse();
        }

        return Response.bytes("audio/mpeg", audio);
    }

    private String buildTtsQuery(
            String text, String lang, String total, String idx, String prev, String iid, String client) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("ie=utf-8");
            sb.append("&client=").append(enc(client));
            if (iid != null && !iid.isEmpty()) {
                sb.append("&iid=").append(enc(iid));
            }
            sb.append("&q=").append(enc(text));
            sb.append("&tl=").append(enc(lang));
            sb.append("&total=").append(enc(total));
            sb.append("&idx=").append(enc(idx));
            sb.append("&textlen=").append(text.length());
            if (prev != null && !prev.isEmpty()) {
                sb.append("&prev=").append(enc(prev));
            }
            return sb.toString();
        } catch (Exception e) {
            return "ie=utf-8&client=at&q=&tl=" + lang;
        }
    }

    private byte[] fetchAudioBytes(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "AndroidTranslate/4.1.2");
            conn.setRequestProperty("Accept", "audio/mpeg,*/*");

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }

            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            in.close();
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private boolean isValidAudio(byte[] data) {
        if (data == null || data.length < 128) {
            return false;
        }
        // Evita devolver HTML/JSON de bloqueo disfrazado de 200 OK
        String head = new String(data, 0, Math.min(data.length, 32)).trim().toLowerCase();
        return !head.startsWith("<!doctype") && !head.startsWith("<html") && !head.startsWith("{");
    }

    private Response emptyAudioResponse() {
        return Response.bytes("audio/mpeg", new byte[0]);
    }

    private Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = decode(pair.substring(0, eq));
                String v = decode(pair.substring(eq + 1));
                map.put(k, v);
            }
        }
        return map;
    }

    private String appendQuery(String base, String query) {
        return base.contains("?") ? base + "&" + query : base + "?" + query;
    }

    private String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return null;
    }
}
