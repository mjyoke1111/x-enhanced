package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.timeline.NewXTimelineFilter;
import app.morphe.extension.shared.settings.BooleanSetting;

/** Tests timeline prefetch priority chunking, dedupe, waiting state updates, and frame-boundary coalescing. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE)
public final class TimelinePrefetchTest {
    @Before
    public void setUp() throws ReflectiveOperationException {
        TranslationCache.clear();
        QuotedPostTranslator.clearStates();
        PostTranslator.clearProviderCooldownsForTest();
        PostTranslator.availableBuilderForTest = null;
        PostTranslator.composeBridgeForTest = null;
        PostTranslator.postDetailsBridgeForTest = null;
        QuotedPostTranslator.quotedResultBuilderForTest = null;
        clearTestSettings();
    }

    @After
    public void tearDown() throws ReflectiveOperationException {
        PostTranslator.availableBuilderForTest = null;
        PostTranslator.composeBridgeForTest = null;
        PostTranslator.postDetailsBridgeForTest = null;
        QuotedPostTranslator.quotedResultBuilderForTest = null;
        PostTranslator.clearProviderCooldownsForTest();
        QuotedPostTranslator.clearStates();
        TranslationCache.clear();
        clearTestSettings();
    }

    @Test
    public void prefetchTimelineItemsExitsFastWhenPatchDisabledOrInputInvalid() {
        assertFalse(PostTranslator.isPatchEnabled());
        PostTranslator.prefetchTimelineItems(null);
        PostTranslator.prefetchTimelineItems("not-iterable");
        PostTranslator.prefetchTimelineItems(Arrays.asList("item1", "item2"));

        List<Object> outCanonical = new ArrayList<>();
        List<Object> outQuoted = new ArrayList<>();
        NewXTimelineFilter.extractCanonicalPostsForPrefetch(null, outCanonical, outQuoted, 48);
        NewXTimelineFilter.extractCanonicalPostsForPrefetch("not-iterable", outCanonical, outQuoted, 48);
        NewXTimelineFilter.extractCanonicalPostsForPrefetch(
                Arrays.asList(new Object(), "unexpected"),
                outCanonical,
                outQuoted,
                48
        );
        assertTrue(outCanonical.isEmpty());
        assertTrue(outQuoted.isEmpty());

        List<Object> rawItems = Arrays.asList("plain-entry");
        assertSame(rawItems, NewXTimelineFilter.filterTimelineItems(rawItems));
    }

    @Test
    public void prefetchPriorityChunkingSubmitsFirstFiveThenGroupsRemainingBySourceHint() {
        List<RecordedBatch> batches = new ArrayList<>();
        TranslationProvider provider = recordingBatchProvider("google", "Google", batches);

        List<PostTranslator.PrefetchPostInput> posts = new ArrayList<>();
        // First 5 uncached text-only posts (mixed source hints: ja and ko).
        posts.add(new PostTranslator.PrefetchPostInput("1", "これは日本語一です", "ja", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("2", "これは日本語二です", "ja", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("3", "한국어삼", "ko", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("4", "これは日本語四です", "ja", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("5", "한국어오", "ko", Collections.emptyList()));
        // Remaining 10 posts: 6 ja + 4 fr -> grouped by sourceHint.
        for (int i = 6; i <= 11; i++) {
            posts.add(new PostTranslator.PrefetchPostInput(
                    String.valueOf(i), "追加の日本語テスト" + i, "ja", Collections.emptyList()
            ));
        }
        for (int i = 12; i <= 15; i++) {
            posts.add(new PostTranslator.PrefetchPostInput(
                    String.valueOf(i), "Bonjour ceci est un texte français numéro " + i, "fr", Collections.emptyList()
            ));
        }

        PostTranslator.prefetchBatchForTest(
                posts,
                Collections.emptyList(),
                provider,
                "en",
                false,
                Collections.emptySet(),
                Runnable::run
        );

        assertEquals(3, batches.size());
        // Batch 1: Priority Batch 1 has the first 5 uncached posts in scroll order.
        assertEquals(5, batches.get(0).texts.size());
        assertEquals(
                Arrays.asList("これは日本語一です", "これは日本語二です", "한국어삼", "これは日本語四です", "한국어오"),
                batches.get(0).texts
        );
        assertNull(batches.get(0).sourceHint);

        // Remaining batches are grouped by sourceHint.
        assertEquals(6, batches.get(1).texts.size());
        assertEquals("ja", batches.get(1).sourceHint);
        assertEquals(4, batches.get(2).texts.size());
        assertEquals("fr", batches.get(2).sourceHint);

        // Verify TranslationCache holds the Priority Batch 1 entries under their own sourceHints too.
        assertNotNull(TranslationCache.get(provider, "ja", "en", "これは日本語一です"));
        assertNotNull(TranslationCache.get(provider, "ko", "en", "한국어삼"));
        assertNotNull(TranslationCache.get(provider, "fr", "en", "Bonjour ceci est un texte français numéro 12"));
    }

    @Test
    public void prefetchChunksLargeRemainingGroupAtTwelveAndUpdatesWaitingTimelineState() {
        List<Object> createdInitialValues = new ArrayList<>();
        PostTranslator.composeBridgeForTest = new InMemoryComposeBridge(createdInitialValues);
        PostTranslator.availableBuilderForTest = (text, post, polls) -> "AVAIL:" + text;

        List<RecordedBatch> batches = new ArrayList<>();
        TranslationProvider provider = recordingBatchProvider("google", "Google", batches);

        // Pre-cache post 0 and register a waiting null stateHolder for post 1.
        TranslationCache.put(provider, "ja", "en", "既存キャッシュ", new TranslationResult("Already cached", "ja"));
        String waitingKey = PostTranslator.timelineStateKey(provider, "en", false, "p1", "待機中ポスト");
        Object waitingHolder = PostTranslator.getOrCreateTimelineStateForTest(waitingKey, null);

        List<PostTranslator.PrefetchPostInput> posts = new ArrayList<>();
        posts.add(new PostTranslator.PrefetchPostInput("p0", "既存キャッシュ", "ja", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("p-en", "Already English", "en", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput(
                "p-excl",
                "Das ist ein deutscher Beitrag über diese Anwendung.",
                "de",
                Collections.emptyList()
        ));
        // 5 uncached priority posts (including waiting p1 and duplicate p1).
        posts.add(new PostTranslator.PrefetchPostInput("p1", "待機中ポスト", "ja", Collections.emptyList()));
        posts.add(new PostTranslator.PrefetchPostInput("p1", "待機中ポスト", "ja", Collections.emptyList()));
        for (int i = 2; i <= 5; i++) {
            posts.add(new PostTranslator.PrefetchPostInput("p" + i, "優先" + i, "ja", Collections.emptyList()));
        }
        // 14 remaining "es" posts -> must chunk into 12 + 2.
        for (int i = 6; i <= 19; i++) {
            posts.add(new PostTranslator.PrefetchPostInput(
                    "p" + i, "¿Qué opinas sobre esta nueva actualización número " + i + "?", "es", Collections.emptyList()
            ));
        }

        PostTranslator.prefetchBatchForTest(
                posts,
                Collections.emptyList(),
                provider,
                "en",
                false,
                Collections.singleton("de"),
                Runnable::run
        );
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(3, batches.size());
        assertEquals(5, batches.get(0).texts.size());
        assertEquals(12, batches.get(1).texts.size());
        assertEquals("es", batches.get(1).sourceHint);
        assertEquals(2, batches.get(2).texts.size());
        assertEquals("es", batches.get(2).sourceHint);

        // Waiting stateHolder was updated with tracked Available when prefetch completed.
        Object published = PostTranslator.readComposeStateValue(waitingHolder);
        assertEquals("AVAIL:T:待機中ポスト", published);
        assertEquals("Google", PostTranslator.providerNameForAvailable(published));
    }

    @Test
    public void prefetchTranslatesPollsAndQuotedPostsAndUpdatesQuotedHolders() throws ReflectiveOperationException {
        putBooleanSetting(PostTranslator.AUTO_SETTING, true);
        putBooleanSetting(QuotedPostTranslator.QUOTED_AUTO_SETTING, true);

        PostTranslator.composeBridgeForTest = new InMemoryComposeBridge(new ArrayList<>());
        PostTranslator.availableBuilderForTest = (text, post, polls) -> text + "|" + polls;
        QuotedPostTranslator.quotedResultBuilderForTest = (display, origText, origRange, origEntities) ->
                new QuotedPostTranslator.QuotedResult(display, "R", "E");

        List<RecordedBatch> batches = new ArrayList<>();
        TranslationProvider stubGoogle = recordingBatchProvider("google", "Google", batches);
        PostTranslator.googleProviderForTest = stubGoogle;

        Object waitingQuotedHolder = QuotedPostTranslator.registerWaitingStateForTest(
                stubGoogle,
                "これは引用ポストです",
                "en",
                false,
                "これは引用ポストです",
                null,
                null
        );

        List<PostTranslator.PrefetchPostInput> posts = Collections.singletonList(
                new PostTranslator.PrefetchPostInput("poll-1", "どちら？", "ja", Arrays.asList("猫", "犬"))
        );
        List<String> quoted = Arrays.asList("これは引用ポストです", "English quoted text");

        PostTranslator.prefetchBatchForTest(
                posts,
                quoted,
                stubGoogle,
                "en",
                false,
                Collections.emptySet(),
                Runnable::run
        );
        shadowOf(Looper.getMainLooper()).idle();

        // Poll post translated (1 batch of 3: post + 2 choices) and cached.
        assertNotNull(TranslationCache.get(stubGoogle, "ja", "en", "どちら？"));
        assertNotNull(TranslationCache.get(stubGoogle, "ja", "en", "猫"));
        assertNotNull(TranslationCache.get(stubGoogle, "ja", "en", "犬"));

        // Foreign quoted post translated & cached under source=null; English quoted post skipped.
        assertNotNull(TranslationCache.get(stubGoogle, null, "en", "これは引用ポストです"));
        assertNull(TranslationCache.get(stubGoogle, null, "en", "English quoted text"));

        Object updatedQuoted = PostTranslator.readComposeStateValue(waitingQuotedHolder);
        assertTrue(updatedQuoted instanceof QuotedPostTranslator.QuotedResult);
        assertEquals("T:これは引用ポストです", ((QuotedPostTranslator.QuotedResult) updatedQuoted).text);
    }

    @Test
    public void frameBoundaryCoalescerGroupsChunksAndSwitchesProviderOn429() throws InterruptedException {
        List<Object> createdInitialValues = new ArrayList<>();
        PostTranslator.composeBridgeForTest = new InMemoryComposeBridge(createdInitialValues);
        PostTranslator.availableBuilderForTest = (text, post, polls) -> "AVAIL:" + text;

        List<RecordedBatch> googleBatches = Collections.synchronizedList(new ArrayList<>());
        List<RecordedBatch> bingBatches = Collections.synchronizedList(new ArrayList<>());

        TranslationProvider stubGoogle = recordingBatchProvider("google", "Google", googleBatches);
        PostTranslator.googleProviderForTest = stubGoogle;

        // 1. Test frame-boundary coalescing: 14 "ja" + 2 "es" enqueued in one frame -> 3 batches (12, 2, 2).
        List<Object> holders = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            String key = "k-ja-" + i;
            Object holder = PostTranslator.createComposeStateValue(null);
            holders.add(holder);
            keys.add(key);
            PostTranslator.enqueueOnScreenBatchItemForTest(
                    PostTranslator.createOnScreenBatchItemForTest(
                            key, holder, stubGoogle, new Object(), "投稿" + i, "ja", "en", false
                    )
            );
        }
        for (int i = 0; i < 2; i++) {
            String key = "k-es-" + i;
            Object holder = PostTranslator.createComposeStateValue(null);
            holders.add(holder);
            keys.add(key);
            PostTranslator.enqueueOnScreenBatchItemForTest(
                    PostTranslator.createOnScreenBatchItemForTest(
                            key, holder, stubGoogle, new Object(), "Hola mundo " + i, "es", "en", false
                    )
            );
        }

        // Idle Robolectric main looper to flush frame batch -> dispatches onto TIMELINE_EXECUTOR.
        shadowOf(Looper.getMainLooper()).idle();

        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            boolean anyInFlight = false;
            for (String key : keys) {
                if (PostTranslator.isTimelineInFlightForTest(key)) {
                    anyInFlight = true;
                    break;
                }
            }
            if (!anyInFlight && googleBatches.size() >= 3) break;
            Thread.sleep(5L);
        }
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(3, googleBatches.size());
        List<Integer> sizes = Arrays.asList(
                googleBatches.get(0).texts.size(),
                googleBatches.get(1).texts.size(),
                googleBatches.get(2).texts.size()
        );
        Collections.sort(sizes);
        assertEquals(Arrays.asList(2, 2, 12), sizes);
        for (Object holder : holders) {
            Object val = PostTranslator.readComposeStateValue(holder);
            assertNotNull(val);
            assertEquals("Google", PostTranslator.providerNameForAvailable(val));
        }

        // 2. Test 429 failover inside executeTimelineBatchForTest -> Bing attribution on every item.
        TranslationProvider failingGoogle = new TranslationProvider() {
            @Override public String id() { return TranslatorConfig.GOOGLE_ID; }
            @Override public String displayName() { return "Google"; }
            @Override public boolean supportsText() { return true; }
            @Override public boolean supportsNativeBatch() { return true; }
            @Override public TranslationResult translateText(String t, String s, String tg) throws IOException {
                throw new TranslationHttp.HttpStatusException(429, 3_000L, "429");
            }
            @Override public List<TranslationResult> translateBatch(List<String> ts, String s, String tg) throws IOException {
                throw new TranslationHttp.HttpStatusException(429, 3_000L, "429");
            }
            @Override public TranslationResult translatePost(String id, String t, String tg) throws IOException {
                throw new TranslationHttp.HttpStatusException(429, 3_000L, "429");
            }
        };
        TranslationProvider stubBing = recordingBatchProvider("bing", "Bing", bingBatches);
        PostTranslator.googleProviderForTest = failingGoogle;
        PostTranslator.bingProviderForTest = stubBing;

        Object h0 = PostTranslator.createComposeStateValue(null);
        Object h1 = PostTranslator.createComposeStateValue(null);
        PostTranslator.executeTimelineBatchForTest(Arrays.asList(
                PostTranslator.createOnScreenBatchItemForTest("f0", h0, failingGoogle, new Object(), "甲", "ja", "en", false),
                PostTranslator.createOnScreenBatchItemForTest("f1", h1, failingGoogle, new Object(), "乙", "ja", "en", false)
        ));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, bingBatches.size());
        assertEquals("Bing", PostTranslator.providerNameForAvailable(PostTranslator.readComposeStateValue(h0)));
        assertEquals("Bing", PostTranslator.providerNameForAvailable(PostTranslator.readComposeStateValue(h1)));
    }

    @Test
    public void resolveTimelinePostCacheHitAvoidsNullStateHolderAndClearResetsState() {
        List<Object> createdInitialValues = new ArrayList<>();
        PostTranslator.composeBridgeForTest = new InMemoryComposeBridge(createdInitialValues);
        PostTranslator.availableBuilderForTest = (text, post, polls) -> "AVAIL:" + text;

        TranslationProvider stubGoogle = new GoogleProvider();
        TranslationProvider stubBing = new BingProvider();
        PostTranslator.googleProviderForTest = stubGoogle;
        PostTranslator.bingProviderForTest = stubBing;

        TranslationCache.put(stubBing, "ja", "en", "キャッシュ済み", new TranslationResult("Cached via Bing", "ja"));

        Object resolved = PostTranslator.resolveTimelinePostForTest(
                new Object(),
                "post-99",
                "キャッシュ済み",
                "ja",
                Collections.emptyList(),
                "en",
                stubGoogle,
                false,
                Collections.emptySet(),
                "ORIGINAL"
        );

        assertEquals("AVAIL:Cached via Bing", resolved);
        assertEquals("Bing", PostTranslator.providerNameForAvailable(resolved));
        assertFalse(createdInitialValues.contains(null));
        assertTrue(createdInitialValues.contains(resolved));

        // Verify clearTimelineStates resets cooldowns and in-flight tracking.
        PostTranslator.recordProviderFailure(stubGoogle, new IOException("err"));
        assertTrue(PostTranslator.isProviderInCooldownForTest(TranslatorConfig.GOOGLE_ID));
        TranslationCache.clear();
        assertFalse(PostTranslator.isProviderInCooldownForTest(TranslatorConfig.GOOGLE_ID));
    }

    private static TranslationProvider recordingBatchProvider(
            String id,
            String displayName,
            List<RecordedBatch> recorded
    ) {
        return new TranslationProvider() {
            @Override public String id() { return id; }
            @Override public String displayName() { return displayName; }
            @Override public boolean supportsText() { return true; }
            @Override public boolean supportsNativeBatch() { return true; }

            @Override
            public TranslationResult translateText(String text, String sourceHint, String targetLanguage) {
                recorded.add(new RecordedBatch(Collections.singletonList(text), sourceHint));
                return new TranslationResult("T:" + text, sourceHint != null ? sourceHint : "ja");
            }

            @Override
            public List<TranslationResult> translateBatch(List<String> texts, String sourceHint, String targetLanguage) {
                recorded.add(new RecordedBatch(new ArrayList<>(texts), sourceHint));
                List<TranslationResult> out = new ArrayList<>(texts.size());
                for (String item : texts) {
                    out.add(new TranslationResult("T:" + item, sourceHint != null ? sourceHint : "ja"));
                }
                return out;
            }

            @Override
            public TranslationResult translatePost(String postId, String postText, String targetLanguage) {
                return translateText(postText, null, targetLanguage);
            }
        };
    }

    private static final class RecordedBatch {
        final List<String> texts;
        final String sourceHint;

        RecordedBatch(List<String> texts, String sourceHint) {
            this.texts = texts;
            this.sourceHint = sourceHint;
        }
    }

    private static final class InMemoryComposeBridge implements PostTranslator.ComposeBridgeForTest {
        private final List<Object> createdInitialValues;

        InMemoryComposeBridge(List<Object> createdInitialValues) {
            this.createdInitialValues = createdInitialValues;
        }

        @Override
        public Object createState(Object initialValue) {
            createdInitialValues.add(initialValue);
            return new AtomicReference<>(initialValue);
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object readState(Object holder) {
            return ((AtomicReference<Object>) holder).get();
        }

        @Override
        @SuppressWarnings("unchecked")
        public void writeState(Object holder, Object value) {
            ((AtomicReference<Object>) holder).set(value);
        }
    }

    private static void putBooleanSetting(String key, boolean value) throws ReflectiveOperationException {
        settings().put(key, new BooleanSetting(key, value, false));
    }

    private static void clearTestSettings() throws ReflectiveOperationException {
        Map<String, Object> map = settings();
        map.remove(PostTranslator.AUTO_SETTING);
        map.remove(PostTranslator.INLINE_SETTING);
        map.remove(PostTranslator.BILINGUAL_SETTING);
        map.remove(PostTranslator.FALLBACK_GOOGLE_SETTING);
        map.remove(QuotedPostTranslator.QUOTED_AUTO_SETTING);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settings() throws ReflectiveOperationException {
        Field field = SettingsRegistry.class.getDeclaredField("SETTINGS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }
}
