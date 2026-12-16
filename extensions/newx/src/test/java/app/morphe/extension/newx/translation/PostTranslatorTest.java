package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.settings.BooleanSetting;

/** Guards post text selection, bilingual formatting, auto-translate rules, poll degradation, and provider attribution. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE)
public final class PostTranslatorTest {
    @Before
    public void resetCache() throws ReflectiveOperationException {
        TranslationCache.clear();
        clearTestSettings();
    }

    @After
    public void tearDownSettings() throws ReflectiveOperationException {
        clearTestSettings();
    }

    @Test
    public void noteTextIsNotClippedToTheCanonicalDisplayRange() {
        String note = "This is the complete note body, including every paragraph and its ending.";

        assertEquals(note, PostTranslator.selectVisibleText("This is the preview", note, 0, 20));
        assertEquals(note, PostTranslator.selectVisibleText(null, note, 0, 0));
    }

    @Test
    public void ordinaryPostKeepsItsCodePointRangeWhenNoteIsMissingOrBlank() {
        String text = "😀hello world";

        assertEquals("hello", PostTranslator.selectVisibleText(text, null, 1, 6));
        assertEquals("hello", PostTranslator.selectVisibleText(text, "   ", 1, 6));
    }

    @Test
    public void formatBilingualCombinesAndDeduplicatesCleanly() {
        assertEquals("Hello", PostTranslator.formatBilingual("Hello", "こんにちは", false));
        assertEquals("Hello\n\nこんにちは", PostTranslator.formatBilingual("Hello", "こんにちは", true));
        assertEquals("Hello world", PostTranslator.formatBilingual("Hello world", "  hello   world ", true));
        assertEquals("Original", PostTranslator.formatBilingual("", "Original", true));
    }

    @Test
    public void formatSheetContentIncludesPollsWhenPresent() {
        assertEquals("Post body", PostTranslator.formatSheetContent("Post body", Collections.emptyList()));
        assertEquals(
                "Post body\n\n• Option A\n• Option B",
                PostTranslator.formatSheetContent("Post body", Arrays.asList("Option A", "Option B"))
        );
        assertEquals(
                "• Yes\n• No",
                PostTranslator.formatSheetContent("", Arrays.asList("Yes", "No"))
        );
    }

    @Test
    public void shouldAutoTranslateChecksExcludedLanguagesAndUnicodeScriptFallback() {
        assertFalse(PostTranslator.shouldAutoTranslate("en", "Hello", Collections.emptyList(), "en-US", Collections.emptySet()));
        assertFalse(PostTranslator.shouldAutoTranslate("ja", "こんにちは", Collections.emptyList(), "en", Collections.singleton("ja")));
        assertTrue(PostTranslator.shouldAutoTranslate("ja", "こんにちは", Collections.emptyList(), "en", Collections.singleton("fr")));
        assertTrue(PostTranslator.shouldAutoTranslate("zh-CN", "你好", Collections.emptyList(), "zh-TW", Collections.emptySet()));

        // When X reports missing/und source language, fall back to Unicode script detection.
        assertTrue(PostTranslator.shouldAutoTranslate(null, "こんにちは世界", Collections.emptyList(), "en", Collections.emptySet()));
        assertFalse(PostTranslator.shouldAutoTranslate(null, "Hello world", Collections.emptyList(), "en", Collections.emptySet()));
        assertFalse(PostTranslator.shouldAutoTranslate(null, "こんにちは世界", Collections.emptyList(), "en", Collections.singleton("ja")));
        assertTrue(PostTranslator.shouldAutoTranslate(null, "", Arrays.asList("はい", "いいえ"), "en", Collections.emptySet()));
    }

    @Test
    public void shouldAutoTranslateOverridesMisTaggedMixedScriptReplies() {
        // X server often mis-tags short mixed CJK+Latin replies as "en".
        assertTrue(PostTranslator.shouldAutoTranslate("en", "eSIM那步最容易卡吧", Collections.emptyList(), "en", Collections.emptySet()));
        assertTrue(PostTranslator.shouldAutoTranslate("en", "1u成本真低", Collections.emptyList(), "en", Collections.emptySet()));
        assertTrue(PostTranslator.shouldAutoTranslate("en", "还要激活esim?", Collections.emptyList(), "en", Collections.emptySet()));
        assertTrue(PostTranslator.shouldAutoTranslate("en", "DeepSeek V4.1 Flash 1214 免费可用", Collections.emptyList(), "en", Collections.emptySet()));
        assertTrue(PostTranslator.shouldAutoTranslate(null, "eSIM那步最容易卡吧", Collections.emptyList(), "en", Collections.emptySet()));
        assertTrue(PostTranslator.shouldAutoTranslate(null, "还要激活esim?", Collections.emptyList(), "en", Collections.emptySet()));

        // Same-script foreign posts (missing or mis-tagged as target) also auto-translate.
        assertTrue(PostTranslator.shouldAutoTranslate(
                null,
                "¿Qué opinas sobre esta nueva actualización para todos los usuarios?",
                Collections.emptyList(),
                "en",
                Collections.emptySet()
        ));
        assertTrue(PostTranslator.shouldAutoTranslate(
                "en",
                "C'est une excellente mise à jour pour les utilisateurs de cette application.",
                Collections.emptyList(),
                "en",
                Collections.emptySet()
        ));

        // Pure-Han Chinese mis-tagged as excluded Japanese still overrides when Chinese is not excluded.
        assertTrue(PostTranslator.shouldAutoTranslate(
                "ja",
                "新用户福利：赠送 30 天 Plus 会员",
                Collections.emptyList(),
                "en",
                Collections.singleton("ja")
        ));

        // Pure target-language replies and explicitly excluded scripts remain skipped.
        assertFalse(PostTranslator.shouldAutoTranslate("en", "eSIM setup is easy", Collections.emptyList(), "en", Collections.emptySet()));
        assertFalse(PostTranslator.shouldAutoTranslate("en", "woah didn't expect ember 1.1 to be > argon", Collections.emptyList(), "en", Collections.emptySet()));
        assertFalse(PostTranslator.shouldAutoTranslate("en", "eSIM那步最容易卡吧", Collections.emptyList(), "en", Collections.singleton("zh")));
    }

    @Test
    public void effectiveSourceHintClearsMisTaggedSourceSoProvidersAutoDetect() {
        assertNull(PostTranslator.effectiveSourceHint("en", "eSIM那步最容易卡吧", Collections.emptyList(), "en", Collections.emptySet()));
        assertNull(PostTranslator.effectiveSourceHint("en", "1u成本真低", Collections.emptyList(), "en", Collections.emptySet()));
        assertNull(PostTranslator.effectiveSourceHint("en", "还要激活esim?", Collections.emptyList(), "en", Collections.emptySet()));
        // Pure-Han Chinese mis-tagged as Japanese clears hint so providers auto-detect Chinese.
        assertNull(PostTranslator.effectiveSourceHint("ja", "新用户福利：赠送 30 天 Plus 会员", Collections.emptyList(), "en", Collections.emptySet()));
        // Same-script foreign text mis-tagged as English clears hint.
        assertNull(PostTranslator.effectiveSourceHint(
                "en",
                "¿Qué opinas sobre esta nueva actualización para todos los usuarios?",
                Collections.emptyList(),
                "en",
                Collections.emptySet()
        ));

        assertEquals("en", PostTranslator.effectiveSourceHint("en", "Normal English reply", Collections.emptyList(), "en", Collections.emptySet()));
        assertEquals("ja", PostTranslator.effectiveSourceHint("ja", "こんにちは", Collections.emptyList(), "en", Collections.emptySet()));
        assertEquals("en", PostTranslator.effectiveSourceHint("en", "eSIM那步最容易卡吧", Collections.emptyList(), "en", Collections.singleton("zh")));
        assertNull(PostTranslator.effectiveSourceHint(null, "こんにちは", Collections.emptyList(), "en", Collections.emptySet()));
    }

    @Test
    public void shouldCreateTimelineTranslatorHonorsAutoAndNotificationsToggles() throws ReflectiveOperationException {
        assertFalse(PostTranslator.shouldCreateTimelineTranslator(false));
        assertTrue(PostTranslator.shouldCreateTimelineTranslator(true));

        putBooleanSetting(PostTranslator.NOTIFICATIONS_AUTO_SETTING, true);
        assertTrue(PostTranslator.shouldCreateTimelineTranslator(false));

        putBooleanSetting(PostTranslator.NOTIFICATIONS_AUTO_SETTING, false);
        putBooleanSetting(PostTranslator.AUTO_SETTING, true);
        assertTrue(PostTranslator.shouldCreateTimelineTranslator(false));
    }

    @Test
    public void formatTimelineSourceLabelOnlyTagsPikoSynthesizedInstances() {
        Object serverGrokAvailable = new String("same-value");
        Object pikoAvailable = new String("same-value");
        PostTranslator.trackAvailable(pikoAvailable, "DeepL");

        // Native server Grok instance (even with value-equal content) must stay untouched.
        assertEquals("Japanese", PostTranslator.formatTimelineSourceLabel("Japanese", serverGrokAvailable));
        assertEquals("Japanese · DeepL", PostTranslator.formatTimelineSourceLabel("Japanese", pikoAvailable));
        // Does not double-append.
        assertEquals("Japanese · DeepL", PostTranslator.formatTimelineSourceLabel("Japanese · DeepL", pikoAvailable));

        // Blank, "und", or mis-tagged target-language labels are repaired from detected source.
        java.util.Locale previousLocale = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.US);
            Object repairedAvailable = new Object();
            PostTranslator.trackAvailable(repairedAvailable, "Google", "zh-CN");
            assertEquals("Chinese · Google", PostTranslator.formatTimelineSourceLabel("", repairedAvailable));
            assertEquals("Chinese · Google", PostTranslator.formatTimelineSourceLabel("und", repairedAvailable));
            assertEquals("Chinese · Google", PostTranslator.formatTimelineSourceLabel("English", repairedAvailable));
            assertEquals("Japanese · Google", PostTranslator.formatTimelineSourceLabel("Japanese", repairedAvailable));
        } finally {
            java.util.Locale.setDefault(previousLocale);
        }
    }

    @Test
    public void fallbackProvidersChainCoversGoogleBingAndCustomProviders() throws ReflectiveOperationException {
        List<TranslationProvider> fromGoogle = PostTranslator.fallbackProvidersFor(new GoogleProvider());
        assertEquals(1, fromGoogle.size());
        assertEquals(TranslatorConfig.BING_ID, fromGoogle.get(0).id());

        List<TranslationProvider> fromBing = PostTranslator.fallbackProvidersFor(new BingProvider());
        assertEquals(1, fromBing.size());
        assertEquals(TranslatorConfig.GOOGLE_ID, fromBing.get(0).id());

        List<TranslationProvider> fromCustom = PostTranslator.fallbackProvidersFor(new FxTwitterProvider());
        assertEquals(2, fromCustom.size());
        assertEquals(TranslatorConfig.GOOGLE_ID, fromCustom.get(0).id());
        assertEquals(TranslatorConfig.BING_ID, fromCustom.get(1).id());

        putBooleanSetting(PostTranslator.FALLBACK_GOOGLE_SETTING, false);
        assertTrue(PostTranslator.fallbackProvidersFor(new GoogleProvider()).isEmpty());
        assertTrue(PostTranslator.fallbackProvidersFor(new FxTwitterProvider()).isEmpty());
    }

    @Test
    public void safeSnapshotPollChoicesDegradesGracefullyOnMalformedOrFiveOptionPolls() {
        assertEquals(
                Arrays.asList("A", "B", "C", "D"),
                PostTranslator.safeSnapshotPollChoices(Arrays.asList("A", "B", "C", "D"))
        );
        assertTrue(PostTranslator.safeSnapshotPollChoices(Arrays.asList("1", "2", "3", "4", "5")).isEmpty());
        assertTrue(PostTranslator.safeSnapshotPollChoices(Arrays.asList("A", "   ")).isEmpty());
    }

    @Test
    public void translatePostAndPollsUsesSingleNativeBatchRequestWhenSupported() throws Exception {
        AtomicInteger batchCalls = new AtomicInteger();
        AtomicInteger textCalls = new AtomicInteger();
        TranslationProvider batchProvider = new TranslationProvider() {
            @Override
            public String id() {
                return "deepl-stub";
            }

            @Override
            public String displayName() {
                return "DeepL";
            }

            @Override
            public boolean supportsText() {
                return true;
            }

            @Override
            public boolean supportsNativeBatch() {
                return true;
            }

            @Override
            public TranslationResult translateText(String text, String sourceHint, String targetLanguage) {
                textCalls.incrementAndGet();
                return new TranslationResult("SINGLE:" + text, "ja");
            }

            @Override
            public List<TranslationResult> translateBatch(List<String> texts, String sourceHint, String targetLanguage) {
                batchCalls.incrementAndGet();
                List<TranslationResult> results = new ArrayList<>(texts.size());
                for (String item : texts) {
                    results.add(new TranslationResult("BATCH:" + item, "ja"));
                }
                return results;
            }

            @Override
            public TranslationResult translatePost(String postId, String postText, String targetLanguage) {
                return translateText(postText, null, targetLanguage);
            }
        };

        PostTranslator.PostTranslationOutput output = PostTranslator.translatePostAndPolls(
                batchProvider,
                "どちらが好き？",
                Arrays.asList("猫", "犬"),
                "ja",
                "en"
        );

        assertEquals(1, batchCalls.get());
        assertEquals(0, textCalls.get());
        assertEquals("BATCH:どちらが好き？", output.translatedText);
        assertEquals(Arrays.asList("BATCH:猫", "BATCH:犬"), output.translatedPolls);
        assertEquals("DeepL", output.providerName);
    }

    private static void putBooleanSetting(String key, boolean value) throws ReflectiveOperationException {
        settings().put(key, new BooleanSetting(key, value, false));
    }

    private static void clearTestSettings() throws ReflectiveOperationException {
        Map<String, Object> map = settings();
        map.remove(PostTranslator.AUTO_SETTING);
        map.remove(PostTranslator.NOTIFICATIONS_AUTO_SETTING);
        map.remove(PostTranslator.FALLBACK_GOOGLE_SETTING);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settings() throws ReflectiveOperationException {
        Field field = SettingsRegistry.class.getDeclaredField("SETTINGS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }
}
