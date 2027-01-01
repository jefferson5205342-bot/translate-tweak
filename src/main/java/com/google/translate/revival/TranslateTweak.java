package com.google.translate.revival;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import net.ple.sdk.AbstractTweak;
import net.ple.sdk.Handler;
import net.ple.sdk.Request;
import net.ple.sdk.Response;
import net.ple.sdk.TweakContext;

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
            if (value instanceof String && !((String) value).trim().isEmpty()) {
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
                if (query == null || query.trim().isEmpty()) {
                    return Response.text(fallbackLegacy ? "[]" : "");
                }

                String sourceLang = defaultIfEmpty(request.queryParam("sl"), "auto");
                String targetLang = defaultIfEmpty(request.queryParam("tl"), "es");

                try {
                    String base = (proxyUrl != null && !proxyUrl.isEmpty())
                            ? proxyUrl
                            : DEFAULT_TRANSLATE_BASE;
                    String separator = base.contains("?") ? "&" : "?";
                    String endpoint = base + separator
                            + "client=gtx"
                            + "&sl=" + encode(sourceLang)
                            + "&tl=" + encode(targetLang)
                            + "&dt=t"
                            + "&q=" + encode(query);

                    String body = fetchGet(endpoint);
                    if (body == null || body.isEmpty()) {
                        return Response.text(fallbackLegacy ? "[]" : "");
                    }
                    return Response.text(body);
                } catch (Exception e) {
                    return Response.text(fallbackLegacy ? "[]" : "");
                }
            }
        });
    }

    private void registerLanguagesHandler(final TweakContext ctx, final String host, final String path) {
        ctx.router().get(host, path, new Handler() {
            @Override
            public Response handle(Request request) {
                return Response.text("{\"sl\":{},\"tl\":{}}");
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
