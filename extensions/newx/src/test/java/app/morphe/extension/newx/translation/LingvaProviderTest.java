package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.List;

import app.morphe.extension.newx.translation.TranslatorConfig.CustomProvider;
import app.morphe.extension.newx.translation.TranslatorConfig.CustomType;

public final class LingvaProviderTest {
    @Test
    public void builtInAndCustomConstructorsMapLanguagesAndEncodeUrls() throws Exception {
        LingvaProvider builtIn = new LingvaProvider();
        assertEquals(TranslatorConfig.LINGVA_ID, builtIn.id());
        assertEquals("Lingva", builtIn.displayName());
        assertTrue(builtIn.supportsText());
        assertFalse(builtIn.supportsNativeBatch());

        LingvaProvider custom = new LingvaProvider(new CustomProvider(
                "lv1", CustomType.LINGVA, "My Lingva", "https://lingva.example.com/api/v1/", "", "secret"
        ));
        assertEquals("lv1", custom.id());
        assertEquals("My Lingva", custom.displayName());
        assertEquals("Bearer secret", custom.buildHeaders().get("Authorization"));

        assertEquals("zh", LingvaProvider.lingvaLanguage("zh-CN"));
        assertEquals("zh", LingvaProvider.lingvaLanguage("zh-Hans"));
        assertEquals("zh_HANT", LingvaProvider.lingvaLanguage("zh-TW"));
        assertEquals("zh_HANT", LingvaProvider.lingvaLanguage("zh-HK"));
        assertEquals("zh_HANT", LingvaProvider.lingvaLanguage("zh-Hant"));
        assertEquals("en", LingvaProvider.lingvaLanguage("en-US"));
        assertEquals("id", LingvaProvider.lingvaLanguage("in-ID"));
        assertEquals("auto", LingvaProvider.lingvaLanguage(null));

        assertEquals("hello%20world", LingvaProvider.encodePathSegment("hello world"));
        assertEquals("a%2Fb%2Bc", LingvaProvider.encodePathSegment("a/b+c"));

        String url = LingvaProvider.buildEndpointUrl(
                "https://lingva.ml/api/v1/",
                null,
                "zh-TW",
                "hello world/test"
        );
        assertEquals("https://lingva.ml/api/v1/auto/zh_HANT/hello%20world%2Ftest", url);
    }

    @Test
    public void longTextSplitsIntoBoundedChunksAndParseResponseValidatesJson() throws Exception {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            longText.append("This is sentence number ").append(i).append(" in a very long message. ");
        }
        List<String> chunks = LingvaProvider.splitChunkTextsForTest(longText.toString());
        assertTrue(chunks.size() >= 2);
        for (String chunk : chunks) {
            assertTrue(chunk.codePointCount(0, chunk.length()) <= 1500);
        }

        LingvaProvider provider = new LingvaProvider();
        TranslationResult parsed = provider.parseResponse(
                "{\"translation\":\"Hello world\",\"info\":{\"detectedSource\":\"ja\"}}"
        );
        assertEquals("Hello world", parsed.text);
        assertEquals("ja", parsed.sourceLanguage);

        TranslationResult nullSource = provider.parseResponse(
                "{\"translation\":\"Hello\",\"info\":{\"detectedSource\":null}}"
        );
        assertEquals("Hello", nullSource.text);
        assertNull(nullSource.sourceLanguage);

        IOException error = assertThrows(IOException.class, () -> provider.parseResponse(
                "{\"error\":\"Invalid target language\"}"
        ));
        assertTrue(error.getMessage().contains("Invalid target language"));
        assertThrows(IOException.class, () -> provider.parseResponse("<html>rate limited</html>"));
        assertThrows(IOException.class, () -> provider.parseResponse("{\"translation\":\"\"}"));
    }
}
