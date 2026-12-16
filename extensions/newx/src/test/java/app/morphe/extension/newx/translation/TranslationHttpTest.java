package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class TranslationHttpTest {
    @Test
    public void redactCredentialsMasksAuthorizationApiKeyHeadersExtraSecretAndQueryKeys() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("authorization", "Bearer bearer-secret-123");
        headers.put("X-API-KEY", "sk-ant-secret-456");
        headers.put("X-Goog-Api-Key", "AIzaSySecret789");

        String raw = "Auth failed for bearer-secret-123, x-api-key=sk-ant-secret-456, "
                + "goog=AIzaSySecret789, extra=lt-secret-000, "
                + "url=https://generativelanguage.googleapis.com/v1beta/models/x?key=querySecretA&alt=json "
                + "and https://example.com/api?foo=1&KEY=querySecretB";

        String redacted = TranslationHttp.redactCredentials(raw, headers, "lt-secret-000");

        assertFalse(redacted.contains("bearer-secret-123"));
        assertFalse(redacted.contains("sk-ant-secret-456"));
        assertFalse(redacted.contains("AIzaSySecret789"));
        assertFalse(redacted.contains("lt-secret-000"));
        assertFalse(redacted.contains("querySecretA"));
        assertFalse(redacted.contains("querySecretB"));
        assertTrue(redacted.contains("?key=[redacted]&alt=json"));
        assertTrue(redacted.contains("&KEY=[redacted]"));
    }

    @Test
    public void redactCredentialsHandlesLowercaseHeadersAndNullOrEmptyInputs() {
        assertEquals("", TranslationHttp.redactCredentials(null, Collections.emptyMap(), null));
        assertEquals("", TranslationHttp.redactCredentials("", Collections.emptyMap(), "secret"));

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-api-key", "ant-lower-key");
        headers.put("x-goog-api-key", "goog-lower-key");
        String redacted = TranslationHttp.redactCredentials(
                "Invalid keys ant-lower-key and goog-lower-key",
                headers,
                null
        );
        assertEquals("Invalid keys [redacted] and [redacted]", redacted);
    }

    @Test
    public void optNonNullStringAndRetryHelpersBehaveSafely() throws Exception {
        JSONObject json = new JSONObject("{\"empty\":null,\"value\":\"ok\"}");
        assertNull(TranslationHttp.optNonNullString(json, "empty"));
        assertEquals("default", TranslationHttp.optNonNullString(json, "empty", "default"));
        assertEquals("ok", TranslationHttp.optNonNullString(json, "value"));
        assertNull(TranslationHttp.optNonNullString(null, "value"));

        assertEquals(2000L, TranslationHttp.parseRetryAfterMs("2"));
        assertEquals(TranslationHttp.MAX_RETRY_DELAY_MS, TranslationHttp.parseRetryAfterMs("60"));
        assertEquals(-1L, TranslationHttp.parseRetryAfterMs("-5"));
        assertEquals(-1L, TranslationHttp.parseRetryAfterMs("abc"));

        assertTrue(TranslationHttp.isRetryableStatus(429));
        assertTrue(TranslationHttp.isRetryableStatus(503));
        assertFalse(TranslationHttp.isRetryableStatus(401));
        assertFalse(TranslationHttp.isRetryableStatus(403));
    }
}
