package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import app.morphe.extension.newx.translation.TranslatorConfig.CustomProvider;
import app.morphe.extension.newx.translation.TranslatorConfig.CustomType;

public final class ProviderHelpersTest {
    @Test
    public void deeplMapsNorwegianLegacyCodesAndBuildsBatchJson() throws Exception {
        assertEquals("NB", DeepLProvider.deeplTarget("no"));
        assertEquals("NB", DeepLProvider.deeplTarget("nb"));
        assertEquals("ID", DeepLProvider.deeplTarget("in"));
        assertEquals("HE", DeepLProvider.deeplTarget("iw"));
        assertEquals("EN-US", DeepLProvider.deeplTarget("en"));
        assertEquals("EN-GB", DeepLProvider.deeplTarget("en-GB"));
        assertEquals("PT-BR", DeepLProvider.deeplTarget("pt"));
        assertEquals("PT-PT", DeepLProvider.deeplTarget("pt-PT"));
        assertEquals("ZH-HANS", DeepLProvider.deeplTarget("zh-CN"));
        assertEquals("ZH-HANT", DeepLProvider.deeplTarget("zh-TW"));
        assertEquals("ZH-HANT", DeepLProvider.deeplTarget("zh-HK"));

        assertEquals("NB", DeepLProvider.deeplSource("no"));
        assertEquals("ID", DeepLProvider.deeplSource("in-ID"));
        assertEquals("JA", DeepLProvider.deeplSource("ja"));
        assertNull(DeepLProvider.deeplSource("hi"));
        assertNull(DeepLProvider.deeplSource("tl"));
        assertNull(DeepLProvider.deeplSource("und"));
        assertNull(DeepLProvider.deeplSource(null));

        JSONObject body = DeepLProvider.buildRequestBody(Arrays.asList("Hola", "Mundo"), "ES", "en-GB");
        JSONArray texts = body.getJSONArray("text");
        assertEquals(2, texts.length());
        assertEquals("Hola", texts.getString(0));
        assertEquals("Mundo", texts.getString(1));
        assertEquals("EN-GB", body.getString("target_lang"));
        assertEquals("ES", body.getString("source_lang"));

        JSONObject autoSourceBody = DeepLProvider.buildRequestBody(Collections.singletonList("Hi"), null, "no");
        assertFalse(autoSourceBody.has("source_lang"));
        assertEquals("NB", autoSourceBody.getString("target_lang"));

        DeepLProvider provider = new DeepLProvider(
                new CustomProvider("d1", CustomType.DEEPL, "DeepL", "", "", "key:fx")
        );
        assertTrue(provider.supportsNativeBatch());
        List<TranslationResult> parsed = provider.parseBatchResponse(
                "{\"translations\":[{\"text\":\"Hello\",\"detected_source_language\":\"ES\"},"
                        + "{\"text\":\"World\",\"detected_source_language\":null}]}",
                2
        );
        assertEquals(2, parsed.size());
        assertEquals("Hello", parsed.get(0).text);
        assertEquals("es", parsed.get(0).sourceLanguage);
        assertEquals("World", parsed.get(1).text);
        assertNull(parsed.get(1).sourceLanguage);
    }

    @Test
    public void openAiOmitsTemperatureForReasoningModelsAndStripsThinkTags() throws Exception {
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("o1"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("o1-mini"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("o3"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("o3-mini"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("o4-mini"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("gpt-5"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("gpt-5-mini"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("openai/o3-mini"));
        assertTrue(OpenAiCompatibleProvider.isReasoningModel("openai/gpt-5"));

        assertFalse(OpenAiCompatibleProvider.isReasoningModel("gpt-4o-mini"));
        assertFalse(OpenAiCompatibleProvider.isReasoningModel("deepseek-chat"));
        assertFalse(OpenAiCompatibleProvider.isReasoningModel("qwen2.5:7b"));
        assertFalse(OpenAiCompatibleProvider.isReasoningModel("o100-custom"));

        OpenAiCompatibleProvider reasoning = new OpenAiCompatibleProvider(new CustomProvider(
                "r1",
                CustomType.OPENAI,
                "Reasoning",
                "https://api.openai.com/v1",
                "o3-mini",
                "sk-test",
                "Translate cleanly from {source} into {target}."
        ));
        JSONObject reasoningBody = reasoning.buildRequestBody("こんにちは", "ja", "en");
        assertFalse(reasoningBody.has("temperature"));
        String systemContent = reasoningBody.getJSONArray("messages").getJSONObject(0).getString("content");
        assertEquals("Translate cleanly from Japanese into English.", systemContent);

        OpenAiCompatibleProvider standard = new OpenAiCompatibleProvider(new CustomProvider(
                "s1",
                CustomType.OPENAI,
                "Standard",
                "https://api.openai.com/v1",
                "gpt-4o-mini",
                "sk-test"
        ));
        JSONObject standardBody = standard.buildRequestBody("こんにちは", "ja", "en");
        assertTrue(standardBody.has("temperature"));
        assertEquals(0, standardBody.getInt("temperature"));

        assertEquals(
                "Hello world",
                OpenAiCompatibleProvider.stripReasoningTags("<think>\nstep 1\nstep 2\n</think>\n\nHello world")
        );
        assertEquals(
                "Final answer",
                OpenAiCompatibleProvider.stripReasoningTags("<think>a</think> <think>b</think> Final answer")
        );

        TranslationResult parsed = standard.parseResponse(
                "{\"choices\":[{\"message\":{\"content\":\"<think>thinking</think>\\nHello!\"}}]}"
        );
        assertEquals("Hello!", parsed.text);

        assertThrows(IOException.class, () -> standard.parseResponse(
                "{\"choices\":[{\"message\":{\"content\":null}}]}"
        ));
    }

    @Test
    public void googleUsesPostEndpointCjkSentenceBoundariesAndNullSafeJson() throws Exception {
        String url = GoogleProvider.buildEndpointUrl("auto", "en");
        assertTrue(url.contains("dt=t"));
        assertFalse(url.contains("dt=bd"));
        assertFalse(url.contains("q="));
        assertFalse(url.contains("source=popup5"));

        assertEquals("zh-CN", GoogleProvider.googleLanguage("zh"));
        assertEquals("zh-CN", GoogleProvider.googleLanguage("zh-Hans"));
        assertEquals("zh-TW", GoogleProvider.googleLanguage("zh-TW"));
        assertEquals("zh-TW", GoogleProvider.googleLanguage("zh-HK"));
        assertEquals("zh-TW", GoogleProvider.googleLanguage("zh-Hant"));
        assertEquals("no", GoogleProvider.googleLanguage("nb"));
        assertEquals("no", GoogleProvider.googleLanguage("nn"));
        assertEquals("tl", GoogleProvider.googleLanguage("fil"));
        assertEquals("sr", GoogleProvider.googleLanguage("sr-Latn"));
        assertEquals("en", GoogleProvider.googleLanguage("en-GB"));
        assertEquals("es", GoogleProvider.googleLanguage("es-419"));
        assertEquals("pt", GoogleProvider.googleLanguage("pt-PT"));
        assertEquals("id", GoogleProvider.googleLanguage("in-ID"));
        assertEquals("he", GoogleProvider.googleLanguage("iw"));
        assertTrue(GoogleProvider.buildEndpointUrl("auto", "zh-HK").contains("tl=zh-TW"));

        String cjk = "これは最初の文です。これは二番目の文です！質問ですか？";
        int firstSplit = GoogleProvider.findSentenceBoundary(cjk, 0, 12);
        assertEquals(10, firstSplit);
        assertEquals("これは最初の文です。", cjk.substring(0, firstSplit));

        String multiline = "First line\nSecond line";
        int newlineSplit = GoogleProvider.findSentenceBoundary(multiline, 0, 14);
        assertEquals(10, newlineSplit);

        TranslationResult parsed = GoogleProvider.parseResponse(
                "{\"sentences\":[{\"trans\":\"Hello \"},{\"trans\":\"world\"}],\"src\":null}"
        );
        assertEquals("Hello world", parsed.text);
        assertNull(parsed.sourceLanguage);
    }

    @Test
    public void googleRepairsMissedEmojiAndBulletLinesInSingleBatchCall() throws Exception {
        java.util.List<String> requestedUrls = new java.util.ArrayList<>();
        java.util.List<String> requestedQueries = new java.util.ArrayList<>();

        String partialResponse = new JSONObject()
                .put("src", "zh-CN")
                .put("sentences", new JSONArray()
                        .put(new JSONObject()
                                .put("orig", "DeepSeek 1214 刚刚发布，玻尔科学空间免费 API 可用！\n")
                                .put("trans", "DeepSeek 1214 has just been released, and Bohr Science Space has a free API available!\n"))
                        .put(new JSONObject().put("orig", "🤣\n\n").put("trans", "🤣\n\n"))
                        .put(new JSONObject().put("orig", "新用户福利:\n\n").put("trans", "新用户福利:\n\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "✅ 赠送 30 天 Plus 会员\n").put("trans", "✅ 赠送 30 天 Plus 会员\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "✅ 支持 DeepSeek V4.1 Flash 1214\n").put("trans", "✅ 支持 DeepSeek V4.1 Flash 1214\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "✅ 邀请活动可领光子积分\n").put("trans", "✅ 邀请活动可领光子积分\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "✅ 支持创建 API Key\n\n").put("trans", "✅ 支持创建 API Key\n\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "操作非常简单:\n").put("trans", "操作非常简单:\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject().put("orig", "① 注册玻尔科学空间。\n").put("trans", "① 注册玻尔科学空间。\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject()
                                .put("orig", "② 参与邀请活动，完成对话任务即可获得积分。\n")
                                .put("trans", "② Participate in invitation activities and complete dialogue tasks to receive points.\n"))
                        .put(new JSONObject().put("orig", "③ 打开模型网关，创建 API Key。\n\n").put("trans", "③ 打开模型网关，创建 API Key。\n\n").put("has_untranslatable_chunk", true))
                        .put(new JSONObject()
                                .put("orig", "实测网页响应速度非常快。")
                                .put("trans", "The measured response speed of the web page is very fast.")))
                .toString();

        String batchRepairResponse = new JSONObject()
                .put("src", "zh-CN")
                .put("sentences", new JSONArray()
                        .put(new JSONObject().put("trans",
                                "New user benefits:\n\n"
                                        + "Get 30 days of Plus membership\n\n"
                                        + "Supports DeepSeek V4.1 Flash 1214\n\n"
                                        + "Earn Photon Points from invite events\n\n"
                                        + "Supports creating API Keys\n\n"
                                        + "Very easy to use:\n\n"
                                        + "Register for Bohr Science Space.\n\n"
                                        + "Open the Model Gateway and create an API Key.")))
                .toString();

        GoogleProvider provider = new GoogleProvider((url, headers, form) -> {
            requestedUrls.add(url);
            requestedQueries.add(form.get("q"));
            return requestedUrls.size() == 1 ? partialResponse : batchRepairResponse;
        });

        TranslationResult result = provider.translateText("dummy-full-post", null, "en");
        assertEquals(2, requestedUrls.size());
        assertTrue(requestedUrls.get(1).contains("sl=zh-CN"));
        assertFalse(requestedQueries.get(1).contains("✅"));
        assertFalse(requestedQueries.get(1).contains("①"));
        assertFalse(requestedQueries.get(1).contains("③"));
        assertEquals("zh-CN", result.sourceLanguage);
        assertEquals(
                "DeepSeek 1214 has just been released, and Bohr Science Space has a free API available!\n"
                        + "🤣\n\n"
                        + "New user benefits:\n\n"
                        + "✅ Get 30 days of Plus membership\n"
                        + "✅ Supports DeepSeek V4.1 Flash 1214\n"
                        + "✅ Earn Photon Points from invite events\n"
                        + "✅ Supports creating API Keys\n\n"
                        + "Very easy to use:\n"
                        + "① Register for Bohr Science Space.\n"
                        + "② Participate in invitation activities and complete dialogue tasks to receive points.\n"
                        + "③ Open the Model Gateway and create an API Key.\n\n"
                        + "The measured response speed of the web page is very fast.",
                result.text
        );
    }

    @Test
    public void googleSkipsRepairWhenCompleteAndFallsBackPerLineForStubbornLines() throws Exception {
        java.util.concurrent.atomic.AtomicInteger cleanCalls = new java.util.concurrent.atomic.AtomicInteger();
        GoogleProvider cleanProvider = new GoogleProvider((url, headers, form) -> {
            cleanCalls.incrementAndGet();
            return "{\"src\":\"ja\",\"sentences\":[{\"orig\":\"こんにちは\",\"trans\":\"Hello\"}]}";
        });
        assertEquals("Hello", cleanProvider.translateText("こんにちは", null, "en").text);
        assertEquals(1, cleanCalls.get());

        // When batch repair leaves one stubborn line untranslated, retry that single line individually.
        java.util.List<String> queries = new java.util.ArrayList<>();
        GoogleProvider stubbornProvider = new GoogleProvider((url, headers, form) -> {
            String q = form.get("q");
            queries.add(q);
            if (queries.size() == 1) {
                return "{\"src\":\"zh-CN\",\"sentences\":["
                        + "{\"orig\":\"✅ 免费使用\\n\",\"trans\":\"✅ 免费使用\\n\"},"
                        + "{\"orig\":\"✅ 支持 API Key\",\"trans\":\"✅ 支持 API Key\"}]}";
            }
            if (queries.size() == 2) {
                return "{\"src\":\"zh-CN\",\"sentences\":[{\"trans\":\"Free to use\\n\\n支持 API Key\"}]}";
            }
            return "{\"src\":\"zh-CN\",\"sentences\":[{\"trans\":\"Supports API Key\"}]}";
        });
        TranslationResult repaired = stubbornProvider.translateText("✅ 免费使用\n✅ 支持 API Key", null, "en");
        assertEquals(3, queries.size());
        assertEquals("支持 API Key", queries.get(2));
        assertEquals("✅ Free to use\n✅ Supports API Key", repaired.text);

        // Verify affix peeling strips bullets/emojis/numbered prefixes without eating real content.
        GoogleProvider.LineAffixes check = GoogleProvider.peelLineAffixes("✅ 支持 DeepSeek\n");
        assertEquals("✅ ", check.prefix);
        assertEquals("支持 DeepSeek", check.core);
        assertEquals("\n", check.suffix);

        GoogleProvider.LineAffixes numbered = GoogleProvider.peelLineAffixes("1. 注册账号\n");
        assertEquals("1. ", numbered.prefix);
        assertEquals("注册账号", numbered.core);

        GoogleProvider.LineAffixes keycap = GoogleProvider.peelLineAffixes("1️⃣ 第一步");
        assertEquals("1️⃣ ", keycap.prefix);
        assertEquals("第一步", keycap.core);

        assertEquals("1u成本真低", GoogleProvider.peelLineAffixes("1u成本真低").core);
        assertEquals("1.5倍速度", GoogleProvider.peelLineAffixes("1.5倍速度").core);
        assertEquals("30 天 Plus 会员", GoogleProvider.peelLineAffixes("30 天 Plus 会员").core);
        assertEquals("-5°C 很冷", GoogleProvider.peelLineAffixes("-5°C 很冷").core);
    }

    @Test
    public void libreTranslateAndFxTwitterAvoidLiteralNullStrings() throws Exception {
        LibreTranslateProvider libre = new LibreTranslateProvider(new CustomProvider(
                "l1", CustomType.LIBRETRANSLATE, "Libre", "http://localhost:5000", "", ""
        ));
        TranslationResult libreResult = libre.parseResponse(
                "{\"translatedText\":\"Hello\",\"detectedLanguage\":{\"language\":null}}"
        );
        assertEquals("Hello", libreResult.text);
        assertNull(libreResult.sourceLanguage);

        TranslationResult fxResult = FxTwitterProvider.parseResponse(
                "{\"tweet\":{\"translation\":{\"text\":\"Hello\",\"source_lang\":null}}}"
        );
        assertEquals("Hello", fxResult.text);
        assertNull(fxResult.sourceLanguage);
    }

    @Test
    public void translationHttpHandlesNullJsonRedactionAndRetryMetadata() throws Exception {
        JSONObject json = new JSONObject("{\"a\":null,\"b\":\"ok\"}");
        assertNull(TranslationHttp.optNonNullString(json, "a"));
        assertEquals("fallback", TranslationHttp.optNonNullString(json, "a", "fallback"));
        assertEquals("ok", TranslationHttp.optNonNullString(json, "b"));

        String redacted = TranslationHttp.redactCredentials(
                "bad auth secret-bearer and api_key=lt-secret-key",
                Collections.singletonMap("Authorization", "Bearer secret-bearer"),
                "lt-secret-key"
        );
        assertFalse(redacted.contains("secret-bearer"));
        assertFalse(redacted.contains("lt-secret-key"));
        assertTrue(redacted.contains("[redacted]"));

        assertEquals(2000L, TranslationHttp.parseRetryAfterMs("2"));
        assertEquals(TranslationHttp.MAX_RETRY_DELAY_MS, TranslationHttp.parseRetryAfterMs("120"));
        assertEquals(-1L, TranslationHttp.parseRetryAfterMs("not-a-number"));
        assertEquals(-1L, TranslationHttp.parseRetryAfterMs(null));

        assertTrue(TranslationHttp.isRetryableStatus(429));
        assertTrue(TranslationHttp.isRetryableStatus(502));
        assertTrue(TranslationHttp.isRetryableStatus(503));
        assertTrue(TranslationHttp.isRetryableStatus(504));
        assertFalse(TranslationHttp.isRetryableStatus(400));
        assertFalse(TranslationHttp.isRetryableStatus(401));
        assertFalse(TranslationHttp.isRetryableStatus(500));
    }
}
