package com.remindbot.util;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * java.net.http.HttpClient 기반의 얇은 HTTP 래퍼.
 */
public final class Http {
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            // DuckDuckGo(vqd → 이미지 API) 처럼 요청 사이에 쿠키가 필요한 곳을 위해 쿠키를 기억한다.
            .cookieHandler(new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_ALL))
            .build();

    private Http() {}

    public record Response(int status, String body) {
        public boolean ok() {
            return status == 200;
        }
    }

    public static Response get(String url, long timeoutSeconds) throws IOException, InterruptedException {
        return get(url, Map.of(), timeoutSeconds);
    }

    public static Response get(String url, Map<String, String> headers, long timeoutSeconds)
            throws IOException, InterruptedException {
        String userAgent = DEFAULT_USER_AGENT;
        if (headers != null && headers.get("User-Agent") != null && !headers.get("User-Agent").isBlank()) {
            userAgent = headers.get("User-Agent");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                .header("User-Agent", userAgent)
                .GET();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                String name = entry.getKey();
                if (name.equalsIgnoreCase("User-Agent")
                        || name.equalsIgnoreCase("Content-Length")
                        || name.equalsIgnoreCase("Host")
                        || name.equalsIgnoreCase("Connection")) {
                    continue;
                }
                try {
                    builder.header(name, entry.getValue());
                } catch (IllegalArgumentException ignored) {
                    // HttpClient 가 제한하는 헤더는 건너뛴다
                }
            }
        }
        HttpResponse<String> response = CLIENT.send(
                builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(), response.body() == null ? "" : response.body());
    }

    /** URL 경로 한 조각(urllib.parse.quote 와 같은 방식: 공백을 %20 으로) */
    public static String quote(String text) {
        if (text == null) {
            return "";
        }
        return URLEncoder.encode(text, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("%7E", "~");
    }

    /** 쿼리 값(urllib.parse.quote_plus 와 같은 방식) */
    public static String quotePlus(String text) {
        if (text == null) {
            return "";
        }
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
