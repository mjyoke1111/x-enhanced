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
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.settings.BooleanSetting;

/** Guards quoted-post auto-translation enablement, script gating, caching, and bilingual mode. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE)
public final class QuotedPostTranslatorTest {
    @Before
    public void setUp() throws ReflectiveOperationException {
        TranslationCache.clear();
        clearTestSettings();
    }

    @After
    public void tearDown() throws ReflectiveOperationException {
        clearTestSettings();
    }

    @Test
    public void isEnabledRequiresMainAutoTranslateAndHonorsQuotedToggle() throws ReflectiveOperationException {
        // Off by default when main auto-translate is off.
        assertFalse(QuotedPostTranslator.isEnabled());

        // Enabled automatically when main auto-translate turns on (quoted_auto defaults true).
        putBooleanSetting(PostTranslator.AUTO_SETTING, true);
        assertTrue(QuotedPostTranslator.isEnabled());

        // Can be disabled independently while main auto-translate remains on.
        putBooleanSetting(QuotedPostTranslator.QUOTED_AUTO_SETTING, false);
        assertFalse(QuotedPostTranslator.isEnabled());

        // Turning quoted_auto on without main auto-translate still stays off.
        putBooleanSetting(PostTranslator.AUTO_SETTING, false);
        putBooleanSetting(QuotedPostTranslator.QUOTED_AUTO_SETTING, true);
        assertFalse(QuotedPostTranslator.isEnabled());
    }

    @Test
    public void shouldAutoTranslateQuotedTextSkipsEmptyAndTargetLanguage() {
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText(null, "en", Collections.emptySet()));
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText("   ", "en", Collections.emptySet()));
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText("Just an English quote", "en", Collections.emptySet()));
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText("woah didn't expect ember 1.1 to be > argon", "en", Collections.emptySet()));

        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText("これは引用ポストです", "en", Collections.emptySet()));
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText("これは引用ポストです", "en", Collections.singleton("ja")));
        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText("eSIM那步最容易卡吧", "en", Collections.emptySet()));
        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText("DeepSeek V4.1 Flash 1214 免费可用", "en", Collections.emptySet()));

        // Same-script foreign quoted posts (Spanish, French, Traditional Chinese -> Simplified).
        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText(
                "¿Qué opinas sobre esta nueva actualización para todos los usuarios?",
                "en",
                Collections.emptySet()
        ));
        assertFalse(QuotedPostTranslator.shouldAutoTranslateQuotedText(
                "¿Qué opinas sobre esta nueva actualización para todos los usuarios?",
                "en",
                Collections.singleton("es")
        ));
        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText(
                "C'est une excellente mise à jour pour les utilisateurs de cette application.",
                "en",
                Collections.emptySet()
        ));
        assertTrue(QuotedPostTranslator.shouldAutoTranslateQuotedText(
                "這個軟件開發團隊非常關注用戶體驗與質量",
                "zh-CN",
                Collections.emptySet()
        ));
    }

    @Test
    public void translateQuotedTextCachesAndSupportsBilingualMode() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        TranslationProvider provider = stubProvider("quoted-stub", "ja", calls, text -> "This is a quoted post");

        String single = QuotedPostTranslator.translateQuotedText(
                provider,
                "これは引用ポストです",
                "en",
                Collections.emptySet(),
                false
        );
        assertEquals("This is a quoted post", single);
        assertEquals(1, calls.get());

        // Cached synchronous lookup should return both single and bilingual forms without extra calls.
        assertEquals(
                "This is a quoted post",
                QuotedPostTranslator.lookupCachedQuotedText(provider, "これは引用ポストです", "en", false)
        );
        assertEquals(
                "This is a quoted post\n\nこれは引用ポストです",
                QuotedPostTranslator.lookupCachedQuotedText(provider, "これは引用ポストです", "en", true)
        );

        String bilingual = QuotedPostTranslator.translateQuotedText(
                provider,
                "これは引用ポストです",
                "en",
                Collections.emptySet(),
                true
        );
        assertEquals("This is a quoted post\n\nこれは引用ポストです", bilingual);
        assertEquals(1, calls.get());
    }

    @Test
    public void translateQuotedTextSkipsTargetExcludedOrIdenticalResponses() throws Exception {
        AtomicInteger sameLangCalls = new AtomicInteger();
        TranslationProvider sameLangProvider = stubProvider("quoted-en", "en", sameLangCalls, text -> "Same");
        assertNull(QuotedPostTranslator.translateQuotedText(
                sameLangProvider,
                "これはテスト",
                "en",
                Collections.emptySet(),
                false
        ));
        assertEquals(1, sameLangCalls.get());

        AtomicInteger identicalCalls = new AtomicInteger();
        TranslationProvider identicalProvider = stubProvider("quoted-same", "ja", identicalCalls, text -> text);
        assertNull(QuotedPostTranslator.translateQuotedText(
                identicalProvider,
                "これはテスト",
                "en",
                Collections.emptySet(),
                false
        ));
        assertEquals(1, identicalCalls.get());

        // Excluded script is skipped before hitting the provider.
        AtomicInteger excludedCalls = new AtomicInteger();
        TranslationProvider excludedProvider = stubProvider("quoted-excl", "ja", excludedCalls, text -> "Translated");
        assertNull(QuotedPostTranslator.translateQuotedText(
                excludedProvider,
                "これはテスト",
                "en",
                Collections.singleton("ja"),
                false
        ));
        assertEquals(0, excludedCalls.get());
    }

    @Test
    public void extractQuotedVisibleTextHandlesNullRangeAndEntities() {
        assertNull(QuotedPostTranslator.extractQuotedVisibleText(null, null, null));
        assertEquals("", QuotedPostTranslator.extractQuotedVisibleText("", null, null));
        assertEquals(
                "Quoted body",
                QuotedPostTranslator.extractQuotedVisibleText("  Quoted body  ", null, null)
        );
    }

    private interface TextMapper {
        String map(String input);
    }

    private static TranslationProvider stubProvider(
            String id,
            String detectedSource,
            AtomicInteger calls,
            TextMapper mapper
    ) {
        return new TranslationProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String displayName() {
                return id;
            }

            @Override
            public boolean supportsText() {
                return true;
            }

            @Override
            public TranslationResult translateText(String text, String sourceHint, String targetLanguage) {
                calls.incrementAndGet();
                return new TranslationResult(mapper.map(text), detectedSource);
            }

            @Override
            public TranslationResult translatePost(String postId, String postText, String targetLanguage) {
                return translateText(postText, null, targetLanguage);
            }
        };
    }

    private static void putBooleanSetting(String key, boolean value) throws ReflectiveOperationException {
        settings().put(key, new BooleanSetting(key, value, false));
    }

    private static void clearTestSettings() throws ReflectiveOperationException {
        Map<String, Object> map = settings();
        map.remove(PostTranslator.AUTO_SETTING);
        map.remove(QuotedPostTranslator.QUOTED_AUTO_SETTING);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settings() throws ReflectiveOperationException {
        Field field = SettingsRegistry.class.getDeclaredField("SETTINGS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }
}
