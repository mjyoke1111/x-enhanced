package app.morphe.extension.newx.translation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * HTTP for the translation providers. Failures name only the host, so request URLs and
 * credentials never reach exception messages.
 */
final class TranslationHttp {
    static final long MAX_RETRY_DELAY_MS = 3_000L;
    static final long DEFAULT_RETRY_DELAY_MS = 1_000L;

    private static final String UTF_8 = StandardCharsets.UTF_8.name();
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 10_000;
    // LLM-backed endpoints answer much more slowly than the translate services.
    private static final int POST_READ_TIMEOUT_MILLIS = 30_000;
    private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;
    private static final int ERROR_READ_CHARS = 1024;
    private static final int MAX_ERROR_CHARS = 200;
    private static final Pattern QUERY_KEY_PATTERN =
            Pattern.compile("([?&]key=)[^&\\s\"'<>]+", Pattern.CASE_INSENSITIVE);

    static final class HttpStatusException extends IOException {
        final int statusCode;
        final long retryAfterMs;

        HttpStatusException(int statusCode, long retryAfterMs, String message) {
            super(message);
            this.statusCode = statusCode;
            this.retryAfterMs = retryAfterMs;
        }
    }

    @FunctionalInterface
    private interface RequestAction {
        String execute() throws IOException;
    }

    private TranslationHttp() {
    }

    static String optNonNullString(JSONObject object, String key) {
        if (object == null || key == null || object.isNull(key)) return null;
        return object.optString(key, null);
    }

    static String optNonNullString(JSONObject object, String key, String fallback) {
        String value = optNonNullString(object, key);
        return value == null ? fallback : value;
    }

    static boolean isRetryableStatus(int statusCode) {
        return statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504;
    }

    static long parseRetryAfterMs(String headerValue) {
        if (headerValue == null) return -1L;
        String trimmed = headerValue.trim();
        if (trimmed.isEmpty()) return -1L;
        try {
            long seconds = Long.parseLong(trimmed);
            if (seconds < 0L) return -1L;
            long millis = seconds > (MAX_RETRY_DELAY_MS / 1000L) ? MAX_RETRY_DELAY_MS : seconds * 1000L;
            return Math.min(millis, MAX_RETRY_DELAY_MS);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    static String get(String url, Map<String, String> headers) throws IOException {
        return executeWithRetry(() -> {
            HttpURLConnection connection = open("GET", url, headers, READ_TIMEOUT_MILLIS);
            try {
                return read(connection, headers, null);
            } finally {
                connection.disconnect();
            }
        });
    }

    static String postJson(String url, Map<String, String> headers, JSONObject body) throws IOException {
        return postRawJson(url, headers, body.toString(), optNonNullString(body, "api_key"));
    }

    static String postJsonArray(String url, Map<String, String> headers, JSONArray body) throws IOException {
        return postRawJson(url, headers, body.toString(), null);
    }

    static String postRawJson(
            String url,
            Map<String, String> headers,
            String payload,
            String extraSecret
    ) throws IOException {
        return executeWithRetry(() -> post(
                url,
                headers,
                "application/json; charset=UTF-8",
                payload,
                POST_READ_TIMEOUT_MILLIS,
                extraSecret
        ));
    }

    static String postForm(String url, Map<String, String> headers, Map<String, String> form) throws IOException {
        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, String> field : form.entrySet()) {
            if (encoded.length() > 0) encoded.append('&');
            encoded.append(URLEncoder.encode(field.getKey(), UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(field.getValue(), UTF_8));
        }
        String payload = encoded.toString();
        String formApiKey = form.get("api_key");
        return executeWithRetry(() -> post(
                url,
                headers,
                "application/x-www-form-urlencoded; charset=UTF-8",
                payload,
                READ_TIMEOUT_MILLIS,
                formApiKey
        ));
    }

    private static String executeWithRetry(RequestAction action) throws IOException {
        try {
            return action.execute();
        } catch (HttpStatusException exception) {
            if (!isRetryableStatus(exception.statusCode)) throw exception;
            long delayMs = exception.retryAfterMs > 0L
                    ? Math.min(exception.retryAfterMs, MAX_RETRY_DELAY_MS)
                    : DEFAULT_RETRY_DELAY_MS;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw exception;
            }
            return action.execute();
        }
    }

    private static String post(
            String url,
            Map<String, String> headers,
            String contentType,
            String body,
            int readTimeoutMillis,
            String extraSecret
    ) throws IOException {
        HttpURLConnection connection = open("POST", url, headers, readTimeoutMillis);
        try {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", contentType);
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            return read(connection, headers, extraSecret);
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(
            String method,
            String url,
            Map<String, String> headers,
            int readTimeoutMillis
    ) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        connection.setReadTimeout(readTimeoutMillis);
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
        }
        return connection;
    }

    private static String read(
            HttpURLConnection connection,
            Map<String, String> headers,
            String extraSecret
    ) throws IOException {
        int status = connection.getResponseCode();
        if (status < HttpURLConnection.HTTP_OK || status >= HttpURLConnection.HTTP_MULT_CHOICE) {
            long retryAfterMs = parseRetryAfterMs(connection.getHeaderField("Retry-After"));
            throw new HttpStatusException(
                    status,
                    retryAfterMs,
                    connection.getURL().getHost() + " returned HTTP " + status
                            + ": " + errorBody(connection, headers, extraSecret)
            );
        }
        return readBody(connection.getInputStream());
    }

    private static String errorBody(
            HttpURLConnection connection,
            Map<String, String> headers,
            String extraSecret
    ) {
        InputStream stream = connection.getErrorStream();
        if (stream == null) return "";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[ERROR_READ_CHARS];
            int count = reader.read(buffer);
            if (count < 0) return "";
            // Redact before truncating so a credential cannot survive by straddling the cut.
            String body = redactCredentials(new String(buffer, 0, count), headers, extraSecret);
            return body.length() > MAX_ERROR_CHARS ? body.substring(0, MAX_ERROR_CHARS) : body;
        } catch (IOException exception) {
            return "";
        }
    }

    static String redactCredentials(String text, Map<String, String> headers, String extraSecret) {
        if (text == null || text.isEmpty()) return "";
        String redacted = text;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (key == null || value == null) continue;
                String trimmed = value.trim();
                if (trimmed.isEmpty()) continue;
                if ("authorization".equalsIgnoreCase(key)) {
                    String credential = trimmed.substring(trimmed.lastIndexOf(' ') + 1);
                    if (!credential.isEmpty()) {
                        redacted = redacted.replace(credential, "[redacted]");
                    }
                    if (!trimmed.equals(credential)) {
                        redacted = redacted.replace(trimmed, "[redacted]");
                    }
                } else if ("x-api-key".equalsIgnoreCase(key) || "x-goog-api-key".equalsIgnoreCase(key)) {
                    redacted = redacted.replace(trimmed, "[redacted]");
                }
            }
        }
        if (extraSecret != null && !extraSecret.isEmpty()) {
            redacted = redacted.replace(extraSecret, "[redacted]");
        }
        redacted = QUERY_KEY_PATTERN.matcher(redacted).replaceAll("$1[redacted]");
        return redacted;
    }

    private static String readBody(InputStream stream) throws IOException {
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (response.length() + count > MAX_RESPONSE_CHARS) {
                    throw new IOException("Translation response exceeded the size limit");
                }
                response.append(buffer, 0, count);
            }
        }
        return response.toString();
    }
}
