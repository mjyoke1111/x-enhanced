package app.morphe.extension.newx.translation;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import kotlin.jvm.functions.Function0;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.crimera.theme.PikoTheme;
import app.morphe.extension.crimera.ui.ButtonView;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Utils;

/**
 * Automatically translates X Articles (title, summary, intro post text, body text blocks, markdown
 * blocks, and media captions) using the selected translation provider. Subscribes the native
 * Compose article screen to per-content and per-summary MutableState holders so translated batches
 * render progressively without mutating X's immutable models, freezing hydrated blocks, or
 * translating user drafts or fenced code blocks.
 */
public final class ArticleTranslator {
    public static final String ARTICLE_AUTO_SETTING = "newx.translation.article_auto";

    static final int MAX_BATCH_CODE_POINTS = 1_200;
    static final int MAX_BATCH_SEGMENTS = 8;
    static final long RETRY_TTL_MS = 30_000L;

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\r?\\n[ \\t\\r]*\\n+");

    private static volatile Handler mainHandler;
    private static volatile Object previewEpochState;
    private static final AtomicLong PREVIEW_EPOCH = new AtomicLong();
    private static final LinkedHashMap<String, Object> ARTICLE_STATES =
            new LinkedHashMap<String, Object>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > 32;
                }
            };
    private static final LinkedHashMap<String, Object> SUMMARY_STATES =
            new LinkedHashMap<String, Object>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > 32;
                }
            };
    private static final LinkedHashMap<String, Object> PREVIEW_STATES =
            new LinkedHashMap<String, Object>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > 128;
                }
            };
    private static final LinkedHashMap<String, Object> ARTICLE_OVERRIDES =
            new LinkedHashMap<String, Object>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > 64;
                }
            };
    private static final ConcurrentHashMap<String, Boolean> ARTICLE_OVERRIDE_VALUES =
            new ConcurrentHashMap<>();
    private static final Set<String> DISMISSED_CHIP_ARTICLES = ConcurrentHashMap.newKeySet();
    private static final Set<Object> ACTIVE_READER_COMPONENTS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Object> RESUMED_READER_COMPONENTS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static volatile String activeArticleId;
    private static volatile boolean activeShowingTranslation;
    private static volatile boolean activeTranslating;
    private static volatile boolean activeSkipped;
    private static WeakReference<ButtonView> floatingChipRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> floatingChipParentRef = new WeakReference<>(null);

    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final Map<Object, Object> ORIGINAL_CONTENTS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Object> ORIGINAL_SUMMARIES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Object ARTICLE_SKIPPED = new Object();

    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
            3,
            3,
            30L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),
            new ArticleThreadFactory(),
            new ThreadPoolExecutor.AbortPolicy()
    );

    static {
        EXECUTOR.allowCoreThreadTimeOut(true);
        TranslationCache.addClearListener(ArticleTranslator::clearStates);
    }

    private ArticleTranslator() {
    }

    private static Handler mainHandler() {
        Handler current = mainHandler;
        if (current == null) {
            current = new Handler(Looper.getMainLooper());
            mainHandler = current;
        }
        return current;
    }

    static void clearStates() {
        final List<Object> holders = new ArrayList<>();
        synchronized (ARTICLE_STATES) {
            holders.addAll(ARTICLE_STATES.values());
            ARTICLE_STATES.clear();
        }
        synchronized (SUMMARY_STATES) {
            holders.addAll(SUMMARY_STATES.values());
            SUMMARY_STATES.clear();
        }
        synchronized (PREVIEW_STATES) {
            holders.addAll(PREVIEW_STATES.values());
            PREVIEW_STATES.clear();
        }
        synchronized (ARTICLE_OVERRIDES) {
            holders.addAll(ARTICLE_OVERRIDES.values());
            ARTICLE_OVERRIDES.clear();
        }
        ARTICLE_OVERRIDE_VALUES.clear();
        DISMISSED_CHIP_ARTICLES.clear();
        IN_FLIGHT.clear();
        long nextEpoch = PREVIEW_EPOCH.incrementAndGet();
        Object epochHolder = previewEpochState;
        if (epochHolder != null) {
            PostTranslator.postWriteComposeState(epochHolder, nextEpoch);
        }
        if (!holders.isEmpty()) {
            PostTranslator.postResetComposeStates(holders);
        }
    }

    static void clearArticleOverrides() {
        final List<Object> holders;
        synchronized (ARTICLE_OVERRIDES) {
            holders = new ArrayList<>(ARTICLE_OVERRIDES.values());
            ARTICLE_OVERRIDES.clear();
        }
        ARTICLE_OVERRIDE_VALUES.clear();
        DISMISSED_CHIP_ARTICLES.clear();
        if (!holders.isEmpty()) {
            PostTranslator.postResetComposeStates(holders);
        }
    }

    public static boolean articleAutoTranslateEnabled() {
        return SettingsRegistry.getBooleanOrDefault(ARTICLE_AUTO_SETTING, false);
    }

    static boolean shouldAutoTranslatePreviewCards() {
        return articleAutoTranslateEnabled() || PostTranslator.autoTranslateEnabled();
    }

    /**
     * Effective translation state for {@code articleId}: honors any per-article user override
     * first, falling back to the global {@code newx.translation.article_auto} toggle.
     */
    static boolean shouldTranslateArticle(@Nullable String articleId) {
        if (articleId != null && !articleId.isEmpty()) {
            Boolean override = ARTICLE_OVERRIDE_VALUES.get(articleId);
            if (override != null) return override;
        }
        return articleAutoTranslateEnabled();
    }

    public static boolean isArticleShowingTranslation(@Nullable String articleId) {
        return shouldTranslateArticle(articleId);
    }

    /**
     * Flips the per-article translation override for {@code articleId} between translated and
     * original, triggering immediate Compose recomposition in the Article Reader screen.
     */
    public static boolean toggleArticleTranslation(@Nullable String articleId) {
        if (articleId == null || articleId.isEmpty()) return false;
        boolean next = !shouldTranslateArticle(articleId);
        ARTICLE_OVERRIDE_VALUES.put(articleId, next);
        DISMISSED_CHIP_ARTICLES.remove(articleId);
        publishArticleOverride(articleId, next);
        if (articleId.equals(activeArticleId)) {
            activeShowingTranslation = next;
            activeTranslating = false;
            activeSkipped = false;
            postRefreshToggleChip();
        }
        return next;
    }

    private static void readArticleOverrideState(String articleId) {
        Object holder;
        synchronized (ARTICLE_OVERRIDES) {
            holder = ARTICLE_OVERRIDES.get(articleId);
            if (holder == null) {
                holder = PostTranslator.createComposeState(ARTICLE_OVERRIDE_VALUES.get(articleId));
                ARTICLE_OVERRIDES.put(articleId, holder);
            }
        }
        PostTranslator.readComposeState(holder);
    }

    private static void publishArticleOverride(String articleId, Boolean value) {
        Object holder;
        synchronized (ARTICLE_OVERRIDES) {
            holder = ARTICLE_OVERRIDES.get(articleId);
        }
        if (holder != null) {
            PostTranslator.postWriteComposeState(holder, value);
        }
    }

    /**
     * Hooked at the end of X's ArticleComponent constructors so the floating per-article Translate /
     * Original toggle chip is strictly bound to the Article Reader screen's Essenty lifecycle.
     */
    public static void onArticleComponentCreated(@Nullable Object component) {
        if (component == null || !ACTIVE_READER_COMPONENTS.add(component)) return;
        try {
            subscribeArticleLifecycle(
                    component,
                    new Function0<Object>() {
                        @Override
                        public Object invoke() {
                            RESUMED_READER_COMPONENTS.add(component);
                            postRefreshToggleChip();
                            return null;
                        }
                    },
                    new Function0<Object>() {
                        @Override
                        public Object invoke() {
                            RESUMED_READER_COMPONENTS.remove(component);
                            if (RESUMED_READER_COMPONENTS.isEmpty()) {
                                postRemoveToggleChip();
                            }
                            return null;
                        }
                    },
                    new Function0<Object>() {
                        @Override
                        public Object invoke() {
                            RESUMED_READER_COMPONENTS.remove(component);
                            ACTIVE_READER_COMPONENTS.remove(component);
                            if (RESUMED_READER_COMPONENTS.isEmpty()) {
                                activeArticleId = null;
                                postRemoveToggleChip();
                            }
                            return null;
                        }
                    }
            );
        } catch (Throwable throwable) {
            ACTIVE_READER_COMPONENTS.remove(component);
            NewXLogger.printException(() -> "Failed to subscribe to NewX ArticleComponent lifecycle", throwable);
        }
    }

    private static void updateToggleChipState(
            String articleId,
            boolean showingTranslation,
            boolean translating,
            boolean skipped
    ) {
        boolean changed = !articleId.equals(activeArticleId)
                || activeShowingTranslation != showingTranslation
                || activeTranslating != translating
                || activeSkipped != skipped;
        activeArticleId = articleId;
        activeShowingTranslation = showingTranslation;
        activeTranslating = translating;
        activeSkipped = skipped;
        if (changed || (floatingChipRef.get() == null && !RESUMED_READER_COMPONENTS.isEmpty())) {
            postRefreshToggleChip();
        }
    }

    private static boolean shouldShowToggleChip(@Nullable String articleId, boolean skipped) {
        if (articleId == null || articleId.isEmpty()) return false;
        if (RESUMED_READER_COMPONENTS.isEmpty()) return false;
        if (DISMISSED_CHIP_ARTICLES.contains(articleId)) return false;
        boolean hasOverride = ARTICLE_OVERRIDE_VALUES.containsKey(articleId);
        if (skipped && !hasOverride) return false;
        return articleAutoTranslateEnabled()
                || PostTranslator.menuEnabled()
                || PostTranslator.inlineEnabled()
                || hasOverride;
    }

    private static void postRefreshToggleChip() {
        try {
            NewXUtils.runOnUiThread(ArticleTranslator::refreshToggleChipOnUi);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private static void postRemoveToggleChip() {
        try {
            NewXUtils.runOnUiThread(ArticleTranslator::removeToggleChipOnUi);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private static void refreshToggleChipOnUi() {
        String id = activeArticleId;
        if (!shouldShowToggleChip(id, activeSkipped)) {
            removeToggleChipOnUi();
            return;
        }
        Activity activity = NewXUtils.findUsableActivity(null);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            removeToggleChipOnUi();
            return;
        }
        Window window = activity.getWindow();
        if (window == null) return;
        View decorView = window.getDecorView();
        if (!(decorView instanceof FrameLayout decor)) return;

        String label;
        if (activeShowingTranslation) {
            label = activeTranslating
                    ? PostTranslator.strOrFallback("piko_newx_translation_article_toggle_translating", "Translating…")
                    : PostTranslator.strOrFallback("piko_newx_translation_article_toggle_original", "Original");
        } else {
            label = PostTranslator.strOrFallback("piko_newx_translation_article_toggle_translate", "Translate");
        }

        ButtonView existing = floatingChipRef.get();
        ViewGroup existingParent = floatingChipParentRef.get();
        if (existing != null && existingParent == decor && existing.getParent() == decor) {
            existing.setText(label);
            existing.setVisibility(View.VISIBLE);
            return;
        }

        removeToggleChipOnUi();

        ButtonView chip = new ButtonView(activity, ButtonView.ButtonStyle.TONAL, label);
        chip.setPill(true);
        chip.setElevation(PikoTheme.dpToPx(activity, 4f));
        chip.setOnClickListener(ignored -> {
            String currentId = activeArticleId;
            if (currentId != null && !currentId.isEmpty()) {
                toggleArticleTranslation(currentId);
            }
        });
        chip.setOnLongClickListener(ignored -> {
            String currentId = activeArticleId;
            if (currentId != null && !currentId.isEmpty()) {
                DISMISSED_CHIP_ARTICLES.add(currentId);
                removeToggleChipOnUi();
                Utils.showToastShort(PostTranslator.strOrFallback(
                        "piko_newx_translation_article_toggle_hidden",
                        "Article translation button hidden"
                ));
            }
            return true;
        });

        int navBottom = 0;
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets != null) {
            navBottom = insets.getSystemWindowInsetBottom();
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END
        );
        params.setMarginEnd(PikoTheme.dpToPx(activity, 16f));
        params.bottomMargin = PikoTheme.dpToPx(activity, 84f) + navBottom;
        decor.addView(chip, params);
        floatingChipRef = new WeakReference<>(chip);
        floatingChipParentRef = new WeakReference<>(decor);
    }

    private static void removeToggleChipOnUi() {
        ButtonView chip = floatingChipRef.get();
        if (chip != null) {
            ViewGroup parent = (ViewGroup) chip.getParent();
            if (parent != null) {
                parent.removeView(chip);
            }
        }
        floatingChipRef = new WeakReference<>(null);
        floatingChipParentRef = new WeakReference<>(null);
    }

    /**
     * Hooked inside X's native article content composable right after startRestartGroup. Reads a
     * per-article override MutableState and per-article-revision Compose MutableState so toggling
     * between translated and original or receiving translated batches recomposes immediately.
     */
    public static Object translateArticleContent(Object content) {
        if (content == null) return null;
        try {
            Object original = unwrapOriginalContent(content);
            if (isArticleDraft(original)) return original;

            String articleId = readArticleId(original);
            if (articleId == null || articleId.isEmpty()) return original;

            readArticleOverrideState(articleId);
            if (!shouldTranslateArticle(articleId)) {
                updateToggleChipState(articleId, false, false, false);
                return original;
            }

            TranslationProvider provider = PostTranslator.inlineTextProvider();
            String target = PostTranslator.resolveTargetLanguage();
            String fingerprint = computeContentFingerprint(original);
            String stateKey = contentStateKey(provider, target, articleId, fingerprint);
            Object stateHolder = getOrCreateState(ARTICLE_STATES, stateKey);
            Object current = PostTranslator.readComposeState(stateHolder);
            if (current == ARTICLE_SKIPPED) {
                updateToggleChipState(articleId, false, false, true);
                return original;
            }
            if (current instanceof FailedEntry failed) {
                if (System.currentTimeMillis() - failed.failedAtMs < RETRY_TTL_MS) {
                    updateToggleChipState(articleId, false, false, false);
                    return original;
                }
            } else if (current instanceof ArticleSnapshot snapshot && snapshot.translatedContent != null) {
                if (!snapshot.complete && snapshot.failedAtMs > 0L
                        && System.currentTimeMillis() - snapshot.failedAtMs >= RETRY_TTL_MS) {
                    startContentTranslationIfNeeded(stateKey, stateHolder, original, provider, target);
                }
                updateToggleChipState(articleId, true, !snapshot.complete && snapshot.failedAtMs == 0L, false);
                return snapshot.translatedContent;
            }

            startContentTranslationIfNeeded(stateKey, stateHolder, original, provider, target);
            updateToggleChipState(articleId, true, true, false);
            return original;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "NewX article auto-translation failed", exception);
            return content;
        }
    }

    /**
     * Hooked alongside {@link #translateArticleContent(Object)} to translate X's late-loaded Grok
     * article summary independently of the article teaser summary.
     */
    public static Object translateArticleSummary(Object content, Object summary) {
        if (summary == null) return null;
        try {
            Object originalSummary = unwrapOriginalSummary(summary);
            if (content == null) return originalSummary;

            Object originalContent = unwrapOriginalContent(content);
            if (isArticleDraft(originalContent)) return originalSummary;

            String articleId = readArticleId(originalContent);
            if (articleId == null || articleId.isEmpty()) return originalSummary;

            readArticleOverrideState(articleId);
            if (!shouldTranslateArticle(articleId)) return originalSummary;

            String origSummaryText = readSummaryText(originalSummary);
            if (!isTranslatable(origSummaryText)) return originalSummary;

            TranslationProvider provider = PostTranslator.inlineTextProvider();
            String target = PostTranslator.resolveTargetLanguage();
            String stateKey = summaryStateKey(provider, target, articleId, origSummaryText);
            Object stateHolder = getOrCreateState(SUMMARY_STATES, stateKey);
            Object current = PostTranslator.readComposeState(stateHolder);
            if (current == ARTICLE_SKIPPED) return originalSummary;
            if (current instanceof FailedEntry failed) {
                if (System.currentTimeMillis() - failed.failedAtMs < RETRY_TTL_MS) {
                    return originalSummary;
                }
            } else if (current instanceof String translatedSummaryText) {
                Object translatedSummary = copyArticleSummary(originalSummary, translatedSummaryText);
                ORIGINAL_SUMMARIES.put(translatedSummary, originalSummary);
                return translatedSummary;
            }

            startSummaryTranslationIfNeeded(stateKey, stateHolder, origSummaryText, provider, target);
            return originalSummary;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "NewX article summary auto-translation failed", exception);
            return summary;
        }
    }

    /**
     * Hooked in X's timeline and chat Article preview card presenters ({@code ArticleCardPresenter}
     * and {@code ChatArticleCardPresenter}). Translates the preview card's {@code title} and
     * {@code previewText} asynchronously and returns a shallow copy without mutating the original.
     */
    public static Object translateArticlePreviewCard(@Nullable Object article) {
        if (article == null) return null;
        if (!shouldAutoTranslatePreviewCards()) {
            Object existingEpoch = previewEpochState;
            if (existingEpoch != null) {
                try {
                    PostTranslator.readComposeState(existingEpoch);
                } catch (RuntimeException ignored) {
                }
            }
            return article;
        }
        try {
            subscribePreviewEpoch();
            long articleId = readPreviewArticleId(article);
            String title = readPreviewArticleTitle(article);
            String previewText = readPreviewArticlePreviewText(article);
            if (!isTranslatable(title) && !isTranslatable(previewText)) return article;

            TranslationProvider provider = PostTranslator.inlineTextProvider();
            String target = PostTranslator.resolveTargetLanguage();
            String stateKey = previewStateKey(provider, target, articleId, title, previewText);
            Object stateHolder = getOrCreateState(PREVIEW_STATES, stateKey);
            Object current = PostTranslator.readComposeState(stateHolder);
            if (current == ARTICLE_SKIPPED) return article;
            if (current instanceof FailedEntry failed) {
                if (System.currentTimeMillis() - failed.failedAtMs < RETRY_TTL_MS) {
                    return article;
                }
            } else if (current instanceof PreviewCardTranslation ready) {
                return copyPreviewArticle(article, ready.title, ready.previewText);
            }

            PreviewCardTranslation cached = buildCachedPreviewCardTranslation(provider, title, previewText, target);
            if (cached != null) {
                return copyPreviewArticle(article, cached.title, cached.previewText);
            }

            startPreviewCardTranslationIfNeeded(stateKey, stateHolder, title, previewText, provider, target);
            return article;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "NewX article preview card auto-translation failed", exception);
            return article;
        }
    }

    private static void subscribePreviewEpoch() {
        Object holder = previewEpochState;
        if (holder == null) {
            synchronized (PREVIEW_EPOCH) {
                holder = previewEpochState;
                if (holder == null) {
                    holder = PostTranslator.createComposeState(PREVIEW_EPOCH.get());
                    previewEpochState = holder;
                }
            }
        }
        PostTranslator.readComposeState(holder);
    }

    private static String previewStateKey(
            TranslationProvider provider,
            String target,
            long articleId,
            @Nullable String title,
            @Nullable String previewText
    ) {
        int hash = 31 * (title == null ? 0 : title.hashCode()) + (previewText == null ? 0 : previewText.hashCode());
        return "P|" + provider.id() + "|" + provider.displayName() + "|" + target
                + "|" + articleId + "|" + Integer.toHexString(hash);
    }

    @Nullable
    static PreviewCardTranslation buildCachedPreviewCardTranslation(
            TranslationProvider provider,
            @Nullable String title,
            @Nullable String previewText,
            String targetLanguage
    ) {
        boolean hasTitle = isTranslatable(title);
        boolean hasPreview = isTranslatable(previewText);
        if (!hasTitle && !hasPreview) return null;

        boolean probeIsPreview = hasPreview && (!hasTitle || previewText.length() >= title.length());
        String newTitle = title == null ? "" : title;
        String newPreview = previewText == null ? "" : previewText;

        if (probeIsPreview) {
            TranslationResult cachedPreview = TranslationCache.get(provider, null, targetLanguage, previewText);
            if (cachedPreview == null) return null;
            newPreview = cachedPreview.text;
            if (hasTitle) {
                TranslationResult cachedTitle = cachedPreview.sourceLanguage != null
                        ? TranslationCache.get(provider, cachedPreview.sourceLanguage, targetLanguage, title)
                        : null;
                if (cachedTitle == null) {
                    cachedTitle = TranslationCache.get(provider, null, targetLanguage, title);
                }
                if (cachedTitle == null) return null;
                newTitle = cachedTitle.text;
            }
        } else {
            TranslationResult cachedTitle = TranslationCache.get(provider, null, targetLanguage, title);
            if (cachedTitle == null) return null;
            newTitle = cachedTitle.text;
            if (hasPreview) {
                TranslationResult cachedPreview = cachedTitle.sourceLanguage != null
                        ? TranslationCache.get(provider, cachedTitle.sourceLanguage, targetLanguage, previewText)
                        : null;
                if (cachedPreview == null) {
                    cachedPreview = TranslationCache.get(provider, null, targetLanguage, previewText);
                }
                if (cachedPreview == null) return null;
                newPreview = cachedPreview.text;
            }
        }
        return new PreviewCardTranslation(
                newTitle == null ? "" : newTitle,
                newPreview == null ? "" : newPreview
        );
    }

    private static void startPreviewCardTranslationIfNeeded(
            String stateKey,
            Object stateHolder,
            @Nullable String title,
            @Nullable String previewText,
            TranslationProvider provider,
            String targetLanguage
    ) {
        if (!IN_FLIGHT.add(stateKey)) return;
        try {
            EXECUTOR.execute(() -> translatePreviewCardAsync(
                    stateKey,
                    stateHolder,
                    title,
                    previewText,
                    provider,
                    targetLanguage
            ));
        } catch (RejectedExecutionException exception) {
            IN_FLIGHT.remove(stateKey);
        }
    }

    private static void translatePreviewCardAsync(
            String stateKey,
            Object stateHolder,
            @Nullable String title,
            @Nullable String previewText,
            TranslationProvider provider,
            String targetLanguage
    ) {
        try {
            Set<String> excluded = TranslatorConfig.shared().excludedLanguages();
            PreviewCardTranslation translated = translatePreviewCardFields(
                    provider,
                    title,
                    previewText,
                    targetLanguage,
                    excluded
            );
            if (translated == null) {
                publishState(stateHolder, ARTICLE_SKIPPED);
                return;
            }
            publishState(stateHolder, translated);
        } catch (Exception exception) {
            NewXLogger.printException(() -> "NewX article preview card translation failed", exception);
            publishState(stateHolder, new FailedEntry(System.currentTimeMillis()));
        } finally {
            IN_FLIGHT.remove(stateKey);
        }
    }

    /**
     * Pure-JVM helper translating an article preview card's {@code title} and {@code previewText}.
     * Returns {@code null} when the card is already in {@code targetLanguage}, in an excluded
     * language, or has no translatable text.
     */
    @Nullable
    static PreviewCardTranslation translatePreviewCardFields(
            TranslationProvider provider,
            @Nullable String title,
            @Nullable String previewText,
            String targetLanguage,
            Set<String> excluded
    ) throws IOException {
        boolean hasTitle = isTranslatable(title);
        boolean hasPreview = isTranslatable(previewText);
        if (!hasTitle && !hasPreview) return null;

        boolean probeIsPreview = hasPreview && (!hasTitle || previewText.length() >= title.length());
        String probeText = probeIsPreview ? previewText : title;
        PostTranslator.ProviderTextResult probeResult = PostTranslator.translateTextCachedWithFallback(
                provider,
                probeText,
                null,
                targetLanguage
        );
        String detected = probeResult.result.sourceLanguage;
        boolean probeSameOrExcluded = detected != null
                && (TranslatorConfig.sameTranslationLanguage(detected, targetLanguage)
                || TranslatorConfig.isLanguageExcluded(detected, excluded));
        boolean probeUnchanged = detected == null && normalizedEquals(probeText, probeResult.result.text);
        if (probeSameOrExcluded || probeUnchanged) {
            String otherText = probeIsPreview ? title : previewText;
            if (!isTranslatable(otherText)
                    || !LanguageDetector.shouldAutoTranslateText(otherText, targetLanguage, excluded)) {
                return null;
            }
            PostTranslator.ProviderTextResult otherResult = PostTranslator.translateTextCachedWithFallback(
                    probeResult.provider,
                    otherText,
                    null,
                    targetLanguage
            );
            String otherDetected = otherResult.result.sourceLanguage;
            if (otherDetected != null
                    && (TranslatorConfig.sameTranslationLanguage(otherDetected, targetLanguage)
                    || TranslatorConfig.isLanguageExcluded(otherDetected, excluded))) {
                return null;
            }
            if (otherDetected == null && normalizedEquals(otherText, otherResult.result.text)) {
                return null;
            }
            String outTitle = probeIsPreview ? otherResult.result.text : (title == null ? "" : title);
            String outPreview = probeIsPreview ? (previewText == null ? "" : previewText) : otherResult.result.text;
            return new PreviewCardTranslation(
                    outTitle == null ? "" : outTitle,
                    outPreview == null ? "" : outPreview
            );
        }

        TranslationProvider activeProvider = probeResult.provider;
        String translatedTitle = title == null ? "" : title;
        String translatedPreview = previewText == null ? "" : previewText;

        if (probeIsPreview) {
            translatedPreview = probeResult.result.text;
            if (hasTitle) {
                translatedTitle = PostTranslator.translateTextCachedWithFallback(
                        activeProvider,
                        title,
                        detected,
                        targetLanguage
                ).result.text;
            }
        } else {
            translatedTitle = probeResult.result.text;
            if (hasPreview) {
                translatedPreview = PostTranslator.translateTextCachedWithFallback(
                        activeProvider,
                        previewText,
                        detected,
                        targetLanguage
                ).result.text;
            }
        }
        return new PreviewCardTranslation(
                translatedTitle == null ? "" : translatedTitle,
                translatedPreview == null ? "" : translatedPreview
        );
    }

    static boolean shouldSkipDraft(boolean isDraft, @Nullable String articleId) {
        return isDraft || articleId == null || articleId.isEmpty();
    }

    private static Object unwrapOriginalContent(Object content) {
        Object original = ORIGINAL_CONTENTS.get(content);
        return original != null ? original : content;
    }

    private static Object unwrapOriginalSummary(Object summary) {
        Object original = ORIGINAL_SUMMARIES.get(summary);
        return original != null ? original : summary;
    }

    private static String computeContentFingerprint(Object content) {
        int hash = 1;
        String title = readArticleTitle(content);
        String summary = readArticleSummary(content);
        Object postText = readArticlePostText(content);
        String postTextStr = postText == null ? null : readTextBlockString(postText);
        ArrayList<?> blocks = readArticleBlocks(content);
        hash = 31 * hash + (title == null ? 0 : title.hashCode());
        hash = 31 * hash + (summary == null ? 0 : summary.hashCode());
        hash = 31 * hash + (postTextStr == null ? 0 : postTextStr.hashCode());
        int count = blocks == null ? 0 : blocks.size();
        hash = 31 * hash + count;
        if (blocks != null) {
            for (int i = 0; i < count; i++) {
                Object block = blocks.get(i);
                int pieceHash = 0;
                if (block != null) {
                    if (isTextBlock(block)) {
                        String text = readTextBlockString(block);
                        pieceHash = text == null ? 1 : text.hashCode();
                    } else if (isMarkdownBlock(block)) {
                        String md = readMarkdownText(block);
                        pieceHash = md == null ? 2 : md.hashCode();
                    } else if (isMediaBlock(block)) {
                        String cap = readMediaCaption(block);
                        pieceHash = cap == null ? 3 : cap.hashCode();
                    }
                }
                hash = 31 * hash + pieceHash;
            }
        }
        return count + ":" + Integer.toHexString(hash);
    }

    private static String contentStateKey(
            TranslationProvider provider,
            String target,
            String articleId,
            String fingerprint
    ) {
        return "C|" + provider.id() + "|" + provider.displayName() + "|" + target
                + "|" + articleId + "|" + fingerprint;
    }

    private static String summaryStateKey(
            TranslationProvider provider,
            String target,
            String articleId,
            String summaryText
    ) {
        return "S|" + provider.id() + "|" + provider.displayName() + "|" + target
                + "|" + articleId + "|" + summaryText.length() + ":" + Integer.toHexString(summaryText.hashCode());
    }

    private static Object getOrCreateState(LinkedHashMap<String, Object> store, String stateKey) {
        synchronized (store) {
            Object existing = store.get(stateKey);
            if (existing != null) return existing;
            Object created = PostTranslator.createComposeState(null);
            store.put(stateKey, created);
            return created;
        }
    }

    private static void startContentTranslationIfNeeded(
            String stateKey,
            Object stateHolder,
            Object originalContent,
            TranslationProvider provider,
            String targetLanguage
    ) {
        if (!IN_FLIGHT.add(stateKey)) return;
        try {
            EXECUTOR.execute(() -> translateArticleAsync(
                    stateKey,
                    stateHolder,
                    originalContent,
                    provider,
                    targetLanguage
            ));
        } catch (RejectedExecutionException exception) {
            IN_FLIGHT.remove(stateKey);
        }
    }

    private static void startSummaryTranslationIfNeeded(
            String stateKey,
            Object stateHolder,
            String summaryText,
            TranslationProvider provider,
            String targetLanguage
    ) {
        if (!IN_FLIGHT.add(stateKey)) return;
        try {
            EXECUTOR.execute(() -> translateSummaryAsync(
                    stateKey,
                    stateHolder,
                    summaryText,
                    provider,
                    targetLanguage
            ));
        } catch (RejectedExecutionException exception) {
            IN_FLIGHT.remove(stateKey);
        }
    }

    private static void translateSummaryAsync(
            String stateKey,
            Object stateHolder,
            String summaryText,
            TranslationProvider provider,
            String targetLanguage
    ) {
        try {
            Set<String> excluded = TranslatorConfig.shared().excludedLanguages();
            PostTranslator.ProviderTextResult result = PostTranslator.translateTextCachedWithFallback(
                    provider,
                    summaryText,
                    null,
                    targetLanguage
            );
            String detected = result.result.sourceLanguage;
            if (detected != null
                    && (TranslatorConfig.sameTranslationLanguage(detected, targetLanguage)
                    || TranslatorConfig.isLanguageExcluded(detected, excluded))) {
                publishState(stateHolder, ARTICLE_SKIPPED);
                return;
            }
            if (detected == null && normalizedEquals(summaryText, result.result.text)) {
                publishState(stateHolder, ARTICLE_SKIPPED);
                return;
            }
            publishState(stateHolder, result.result.text);
        } catch (Exception exception) {
            NewXLogger.printException(() -> "NewX article summary translation failed", exception);
            publishState(stateHolder, new FailedEntry(System.currentTimeMillis()));
        } finally {
            IN_FLIGHT.remove(stateKey);
        }
    }

    private static void translateArticleAsync(
            String stateKey,
            Object stateHolder,
            Object originalContent,
            TranslationProvider initialProvider,
            String targetLanguage
    ) {
        Object lastPublishedContent = null;
        try {
            long startEpoch = TranslationCache.currentEpoch();
            String origTitle = readArticleTitle(originalContent);
            String origContentSummary = readArticleSummary(originalContent);
            Object origPostText = readArticlePostText(originalContent);
            String origPostTextStr = origPostText == null ? null : readTextBlockString(origPostText);
            ArrayList<?> origBlocks = readArticleBlocks(originalContent);

            List<SegmentSlot> slots = new ArrayList<>();
            if (isTranslatable(origTitle)) {
                slots.add(new SegmentSlot(SlotKind.TITLE, -1, origTitle));
            }
            if (isTranslatable(origContentSummary)) {
                slots.add(new SegmentSlot(SlotKind.CONTENT_SUMMARY, -1, origContentSummary));
            }
            if (isTranslatable(origPostTextStr)) {
                slots.add(new SegmentSlot(SlotKind.POST_TEXT, -1, origPostTextStr));
            }
            if (origBlocks != null) {
                for (int i = 0; i < origBlocks.size(); i++) {
                    Object block = origBlocks.get(i);
                    if (block == null) continue;
                    if (isTextBlock(block)) {
                        String text = readTextBlockString(block);
                        if (isTranslatable(text)) {
                            slots.add(new SegmentSlot(SlotKind.TEXT_BLOCK, i, text));
                        }
                    } else if (isMarkdownBlock(block)) {
                        String markdown = readMarkdownText(block);
                        if (hasTranslatableMarkdownProse(markdown)) {
                            slots.add(new SegmentSlot(SlotKind.MARKDOWN_BLOCK, i, markdown));
                        }
                    } else if (isMediaBlock(block)) {
                        String caption = readMediaCaption(block);
                        if (isTranslatable(caption)) {
                            slots.add(new SegmentSlot(SlotKind.MEDIA_CAPTION, i, caption));
                        }
                    }
                }
            }

            if (slots.isEmpty()) {
                publishState(stateHolder, ARTICLE_SKIPPED);
                return;
            }

            String[] translated = new String[slots.size()];
            List<String> texts = new ArrayList<>(slots.size());
            List<SlotKind> kinds = new ArrayList<>(slots.size());
            for (SegmentSlot slot : slots) {
                texts.add(slot.originalText);
                kinds.add(slot.kind);
            }

            Set<String> excluded = TranslatorConfig.shared().excludedLanguages();
            TranslationProvider activeProvider = initialProvider;

            // Probe the longest non-markdown body block (not title alone) so foreign articles
            // with English titles are never falsely skipped.
            int probeIndex = selectProbeIndex(kinds, texts);
            String probeText = texts.get(probeIndex);
            String probeTranslation;
            String detectedSource;
            if (kinds.get(probeIndex) == SlotKind.MARKDOWN_BLOCK && containsCodeFence(probeText)) {
                final TranslationProvider[] providerRef = {activeProvider};
                final String[] detectedRef = {null};
                probeTranslation = translateMarkdownPreservingCodeFences(probeText, prose -> {
                    PostTranslator.ProviderTextResult r = PostTranslator.translateTextCachedWithFallback(
                            providerRef[0], prose, null, targetLanguage
                    );
                    providerRef[0] = r.provider;
                    if (detectedRef[0] == null) detectedRef[0] = r.result.sourceLanguage;
                    return r.result;
                });
                activeProvider = providerRef[0];
                detectedSource = detectedRef[0];
            } else {
                PostTranslator.ProviderTextResult probeResult = PostTranslator.translateTextCachedWithFallback(
                        activeProvider, probeText, null, targetLanguage
                );
                activeProvider = probeResult.provider;
                probeTranslation = probeResult.result.text;
                detectedSource = probeResult.result.sourceLanguage;
            }

            if (detectedSource != null
                    && (TranslatorConfig.sameTranslationLanguage(detectedSource, targetLanguage)
                    || TranslatorConfig.isLanguageExcluded(detectedSource, excluded))) {
                publishState(stateHolder, ARTICLE_SKIPPED);
                return;
            }
            if (detectedSource == null && normalizedEquals(probeText, probeTranslation)) {
                int secondIndex = selectSecondaryProbeIndex(kinds, texts, probeIndex);
                if (secondIndex < 0) {
                    publishState(stateHolder, ARTICLE_SKIPPED);
                    return;
                }
                PostTranslator.ProviderTextResult secondProbe = PostTranslator.translateTextCachedWithFallback(
                        activeProvider, texts.get(secondIndex), null, targetLanguage
                );
                activeProvider = secondProbe.provider;
                String secondSource = secondProbe.result.sourceLanguage;
                if (secondSource != null
                        && (TranslatorConfig.sameTranslationLanguage(secondSource, targetLanguage)
                        || TranslatorConfig.isLanguageExcluded(secondSource, excluded))) {
                    publishState(stateHolder, ARTICLE_SKIPPED);
                    return;
                }
                if (secondSource == null && normalizedEquals(texts.get(secondIndex), secondProbe.result.text)) {
                    publishState(stateHolder, ARTICLE_SKIPPED);
                    return;
                }
                detectedSource = secondSource;
                translated[probeIndex] = probeTranslation;
                translated[secondIndex] = secondProbe.result.text;
            } else {
                translated[probeIndex] = probeTranslation;
            }

            final String sourceHint = detectedSource;
            // Pre-fill already cached segments before building batches.
            for (int i = 0; i < texts.size(); i++) {
                if (translated[i] != null) continue;
                if (kinds.get(i) == SlotKind.MARKDOWN_BLOCK && containsCodeFence(texts.get(i))) continue;
                TranslationResult cached = TranslationCache.get(activeProvider, sourceHint, targetLanguage, texts.get(i));
                if (cached != null) {
                    translated[i] = cached.text;
                }
            }

            List<List<Integer>> batches = buildBatches(texts, translated);
            if (batches.isEmpty()) {
                lastPublishedContent = publishTranslatedSnapshot(
                        stateHolder,
                        originalContent,
                        origTitle,
                        origContentSummary,
                        origPostText,
                        origBlocks,
                        slots,
                        translated,
                        true,
                        0L
                );
                return;
            }

            // Publish the probe/cached segments immediately when multiple batches remain.
            if (batches.size() > 1) {
                lastPublishedContent = publishTranslatedSnapshot(
                        stateHolder,
                        originalContent,
                        origTitle,
                        origContentSummary,
                        origPostText,
                        origBlocks,
                        slots,
                        translated,
                        false,
                        0L
                );
            }

            for (int batchIndex = 0; batchIndex < batches.size(); batchIndex++) {
                List<Integer> batch = batches.get(batchIndex);
                boolean isLast = (batchIndex == batches.size() - 1);

                if (batch.size() == 1
                        && kinds.get(batch.get(0)) == SlotKind.MARKDOWN_BLOCK
                        && containsCodeFence(texts.get(batch.get(0)))) {
                    int idx = batch.get(0);
                    final TranslationProvider[] providerRef = {activeProvider};
                    translated[idx] = translateMarkdownPreservingCodeFences(texts.get(idx), prose -> {
                        PostTranslator.ProviderTextResult r = PostTranslator.translateTextCachedWithFallback(
                                providerRef[0], prose, sourceHint, targetLanguage
                        );
                        providerRef[0] = r.provider;
                        return r.result;
                    });
                    activeProvider = providerRef[0];
                } else if (activeProvider.supportsNativeBatch() && batch.size() > 1) {
                    List<String> batchInputs = new ArrayList<>(batch.size());
                    for (int idx : batch) batchInputs.add(texts.get(idx));
                    PostTranslator.ProviderBatchResult batchResult = PostTranslator.translateBatchWithFallback(
                            activeProvider,
                            batchInputs,
                            sourceHint,
                            targetLanguage
                    );
                    activeProvider = batchResult.provider;
                    for (int i = 0; i < batch.size(); i++) {
                        int idx = batch.get(i);
                        TranslationResult itemRes = batchResult.results.get(i);
                        translated[idx] = itemRes.text;
                        TranslationCache.putIfEpoch(
                                startEpoch,
                                activeProvider,
                                sourceHint,
                                targetLanguage,
                                texts.get(idx),
                                itemRes
                        );
                    }
                } else {
                    final TranslationProvider[] providerRef = {activeProvider};
                    translateBatchInto(
                            batch,
                            texts,
                            translated,
                            joined -> {
                                // Bypass TranslationCache for joined multi-segment strings to avoid cache pollution.
                                PostTranslator.ProviderTextResult r = PostTranslator.translateTextDirectWithFallback(
                                        providerRef[0], joined, sourceHint, targetLanguage
                                );
                                providerRef[0] = r.provider;
                                return r.result;
                            },
                            single -> {
                                PostTranslator.ProviderTextResult r = PostTranslator.translateTextCachedWithFallback(
                                        providerRef[0], single, sourceHint, targetLanguage
                                );
                                providerRef[0] = r.provider;
                                return r.result;
                            },
                            (text, result) -> TranslationCache.putIfEpoch(
                                    startEpoch,
                                    providerRef[0],
                                    sourceHint,
                                    targetLanguage,
                                    text,
                                    result
                            )
                    );
                    activeProvider = providerRef[0];
                }

                lastPublishedContent = publishTranslatedSnapshot(
                        stateHolder,
                        originalContent,
                        origTitle,
                        origContentSummary,
                        origPostText,
                        origBlocks,
                        slots,
                        translated,
                        isLast,
                        0L
                );
            }
        } catch (Exception exception) {
            NewXLogger.printException(() -> "NewX article translation request failed", exception);
            long failedAt = System.currentTimeMillis();
            if (lastPublishedContent != null) {
                // Keep partial translation visible and allow retry after RETRY_TTL_MS.
                publishState(stateHolder, new ArticleSnapshot(lastPublishedContent, false, failedAt));
            } else {
                publishState(stateHolder, new FailedEntry(failedAt));
            }
        } finally {
            IN_FLIGHT.remove(stateKey);
        }
    }

    /**
     * Picks the best probe segment: the longest non-markdown body block ({@link SlotKind#TEXT_BLOCK}
     * or {@link SlotKind#POST_TEXT}), falling back to summary/caption, then markdown, then title.
     */
    static int selectProbeIndex(List<SlotKind> kinds, List<String> texts) {
        int bestBody = findLongestByKinds(kinds, texts, SlotKind.TEXT_BLOCK, SlotKind.POST_TEXT, -1);
        if (bestBody >= 0) return bestBody;
        int bestMeta = findLongestByKinds(kinds, texts, SlotKind.CONTENT_SUMMARY, SlotKind.MEDIA_CAPTION, -1);
        if (bestMeta >= 0) return bestMeta;
        int bestMarkdown = findLongestByKinds(kinds, texts, SlotKind.MARKDOWN_BLOCK, null, -1);
        if (bestMarkdown >= 0) return bestMarkdown;
        return 0;
    }

    private static int selectSecondaryProbeIndex(List<SlotKind> kinds, List<String> texts, int excludeIndex) {
        int secondBody = findLongestByKinds(kinds, texts, SlotKind.TEXT_BLOCK, SlotKind.POST_TEXT, excludeIndex);
        if (secondBody >= 0) return secondBody;
        for (int i = 0; i < texts.size(); i++) {
            if (i != excludeIndex && kinds.get(i) != SlotKind.MARKDOWN_BLOCK) return i;
        }
        return -1;
    }

    private static int findLongestByKinds(
            List<SlotKind> kinds,
            List<String> texts,
            SlotKind primary,
            @Nullable SlotKind secondary,
            int excludeIndex
    ) {
        int bestIndex = -1;
        int bestLength = -1;
        for (int i = 0; i < texts.size(); i++) {
            if (i == excludeIndex) continue;
            SlotKind kind = kinds.get(i);
            if (kind != primary && kind != secondary) continue;
            String text = texts.get(i);
            int length = text == null ? 0 : text.codePointCount(0, text.length());
            if (length > bestLength) {
                bestLength = length;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    @FunctionalInterface
    interface SegmentTranslator {
        TranslationResult translate(String text) throws IOException;
    }

    @FunctionalInterface
    interface SegmentCacher {
        void cache(String originalText, TranslationResult result);
    }

    /**
     * Groups remaining untranslated segments into compact batches separated by double newlines.
     * Any segment containing paragraph breaks ({@code \n\n}, {@code \r\n\r\n}, {@code \n \n}),
     * fenced code blocks, or exceeding the batch budget stays in its own single-item batch.
     */
    static List<List<Integer>> buildBatches(List<String> texts, String[] alreadyTranslated) {
        List<List<Integer>> batches = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        int currentCodePoints = 0;

        for (int index = 0; index < texts.size(); index++) {
            if (alreadyTranslated[index] != null) continue;
            String text = texts.get(index);
            int codePoints = text.codePointCount(0, text.length());
            boolean isolate = containsParagraphBreak(text)
                    || containsCodeFence(text)
                    || codePoints >= MAX_BATCH_CODE_POINTS;

            if (isolate) {
                if (!current.isEmpty()) {
                    batches.add(current);
                    current = new ArrayList<>();
                    currentCodePoints = 0;
                }
                batches.add(Collections.singletonList(index));
                continue;
            }

            if (!current.isEmpty()
                    && (current.size() >= MAX_BATCH_SEGMENTS
                    || currentCodePoints + codePoints + 2 > MAX_BATCH_CODE_POINTS)) {
                batches.add(current);
                current = new ArrayList<>();
                currentCodePoints = 0;
            }

            current.add(index);
            currentCodePoints += codePoints + 2;
        }
        if (!current.isEmpty()) batches.add(current);
        return batches;
    }

    static boolean containsParagraphBreak(@Nullable String text) {
        return text != null && PARAGRAPH_BREAK.matcher(text).find();
    }

    static boolean containsCodeFence(@Nullable String text) {
        if (text == null || !text.contains("```")) return false;
        String normalized = text.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        for (String line : lines) {
            if (leadingBacktickCount(line) >= 3) return true;
        }
        return false;
    }

    private static boolean hasTranslatableMarkdownProse(@Nullable String markdown) {
        if (!isTranslatable(markdown)) return false;
        if (!containsCodeFence(markdown)) return true;
        for (MarkdownChunk chunk : splitMarkdownCodeFences(markdown)) {
            if (!chunk.isCodeFence && isTranslatable(chunk.text)) return true;
        }
        return false;
    }

    /**
     * Translates prose outside fenced code blocks ({@code ```...```}) while preserving all fenced
     * code blocks verbatim.
     */
    static String translateMarkdownPreservingCodeFences(
            String markdown,
            SegmentTranslator translator
    ) throws IOException {
        if (markdown == null || !containsCodeFence(markdown)) {
            return translator.translate(markdown).text;
        }
        List<MarkdownChunk> chunks = splitMarkdownCodeFences(markdown);
        StringBuilder output = new StringBuilder(markdown.length());
        for (MarkdownChunk chunk : chunks) {
            if (chunk.isCodeFence || !isTranslatable(chunk.text)) {
                output.append(chunk.text);
            } else {
                int start = 0;
                while (start < chunk.text.length() && Character.isWhitespace(chunk.text.charAt(start))) {
                    start++;
                }
                int end = chunk.text.length();
                while (end > start && Character.isWhitespace(chunk.text.charAt(end - 1))) {
                    end--;
                }
                output.append(chunk.text, 0, start);
                output.append(translator.translate(chunk.text.substring(start, end)).text);
                output.append(chunk.text, end, chunk.text.length());
            }
        }
        return output.toString();
    }

    private static List<MarkdownChunk> splitMarkdownCodeFences(String markdown) {
        String normalized = markdown.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        List<MarkdownChunk> chunks = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        boolean inFence = false;
        int openFenceTicks = 0;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String suffix = (i + 1 < lines.length) ? "\n" : "";
            int ticks = leadingBacktickCount(line);

            if (!inFence) {
                if (ticks >= 3) {
                    if (buffer.length() > 0) {
                        chunks.add(new MarkdownChunk(false, buffer.toString()));
                        buffer.setLength(0);
                    }
                    inFence = true;
                    openFenceTicks = ticks;
                    buffer.append(line).append(suffix);
                } else {
                    buffer.append(line).append(suffix);
                }
            } else {
                buffer.append(line).append(suffix);
                if (ticks >= openFenceTicks && isClosingFenceLine(line, ticks)) {
                    chunks.add(new MarkdownChunk(true, buffer.toString()));
                    buffer.setLength(0);
                    inFence = false;
                    openFenceTicks = 0;
                }
            }
        }
        if (buffer.length() > 0) {
            chunks.add(new MarkdownChunk(inFence, buffer.toString()));
        }
        return chunks;
    }

    private static int leadingBacktickCount(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        int count = 0;
        while (i < line.length() && line.charAt(i) == '`') {
            count++;
            i++;
        }
        return count;
    }

    private static boolean isClosingFenceLine(String line, int ticks) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        i += ticks;
        while (i < line.length()) {
            if (!Character.isWhitespace(line.charAt(i))) return false;
            i++;
        }
        return true;
    }

    /**
     * Translates one batch of segments. If a multi-segment batch comes back with the exact same
     * paragraph count after splitting on {@code \n\n}, uses the single call and caches each
     * segment; otherwise falls back to translating each segment individually.
     */
    static void translateBatchInto(
            List<Integer> batchIndices,
            List<String> texts,
            String[] output,
            SegmentTranslator batchTranslator,
            SegmentTranslator singleTranslator,
            @Nullable SegmentCacher cacher
    ) throws IOException {
        if (batchIndices.isEmpty()) return;
        if (batchIndices.size() == 1) {
            int idx = batchIndices.get(0);
            output[idx] = singleTranslator.translate(texts.get(idx)).text;
            return;
        }

        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < batchIndices.size(); i++) {
            if (i > 0) joined.append("\n\n");
            joined.append(texts.get(batchIndices.get(i)));
        }

        TranslationResult batchResult = batchTranslator.translate(joined.toString());
        List<String> split = splitTranslatedParagraphs(batchResult.text);
        if (split.size() == batchIndices.size()) {
            for (int i = 0; i < batchIndices.size(); i++) {
                int idx = batchIndices.get(i);
                String piece = split.get(i);
                output[idx] = piece;
                if (cacher != null) {
                    cacher.cache(texts.get(idx), new TranslationResult(piece, batchResult.sourceLanguage));
                }
            }
            return;
        }

        for (int idx : batchIndices) {
            output[idx] = singleTranslator.translate(texts.get(idx)).text;
        }
    }

    static List<String> splitTranslatedParagraphs(String text) {
        if (text == null) return Collections.emptyList();
        String normalized = text.replace("\r\n", "\n").trim();
        if (normalized.isEmpty()) return Collections.emptyList();
        String[] rawParts = normalized.split("\\n\\s*\\n+");
        List<String> parts = new ArrayList<>(rawParts.length);
        for (String part : rawParts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) parts.add(trimmed);
        }
        return parts;
    }

    private static Object publishTranslatedSnapshot(
            Object stateHolder,
            Object originalContent,
            @Nullable String origTitle,
            @Nullable String origContentSummary,
            @Nullable Object origPostText,
            @Nullable ArrayList<?> origBlocks,
            List<SegmentSlot> slots,
            String[] translated,
            boolean complete,
            long failedAtMs
    ) {
        String newTitle = origTitle;
        String newContentSummary = origContentSummary;
        Object newPostText = origPostText;
        ArrayList<Object> newBlocks = origBlocks == null ? new ArrayList<>() : new ArrayList<>(origBlocks);

        for (int i = 0; i < slots.size(); i++) {
            String value = translated[i];
            if (value == null) continue;
            SegmentSlot slot = slots.get(i);
            switch (slot.kind) {
                case TITLE:
                    newTitle = value;
                    break;
                case CONTENT_SUMMARY:
                    newContentSummary = value;
                    break;
                case POST_TEXT:
                    if (origPostText != null) {
                        newPostText = copyTextBlock(origPostText, value);
                    }
                    break;
                case TEXT_BLOCK:
                    if (slot.blockIndex >= 0 && slot.blockIndex < newBlocks.size()) {
                        newBlocks.set(slot.blockIndex, copyTextBlock(newBlocks.get(slot.blockIndex), value));
                    }
                    break;
                case MARKDOWN_BLOCK:
                    if (slot.blockIndex >= 0 && slot.blockIndex < newBlocks.size()) {
                        newBlocks.set(slot.blockIndex, createMarkdownBlock(value));
                    }
                    break;
                case MEDIA_CAPTION:
                    if (slot.blockIndex >= 0 && slot.blockIndex < newBlocks.size()) {
                        newBlocks.set(slot.blockIndex, copyMediaBlock(newBlocks.get(slot.blockIndex), value));
                    }
                    break;
            }
        }

        Object translatedContent = copyArticleContent(
                originalContent,
                newTitle,
                newContentSummary,
                newPostText,
                newBlocks
        );
        ORIGINAL_CONTENTS.put(translatedContent, originalContent);
        publishState(stateHolder, new ArticleSnapshot(translatedContent, complete, failedAtMs));
        return translatedContent;
    }

    private static void publishState(Object stateHolder, Object value) {
        mainHandler().post(() -> {
            try {
                PostTranslator.writeComposeState(stateHolder, value);
            } catch (RuntimeException exception) {
                NewXLogger.printException(() -> "Failed to publish NewX article translation", exception);
            }
        });
    }

    static boolean isTranslatable(@Nullable String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return false;
        for (int i = 0; i < trimmed.length(); ) {
            int codePoint = trimmed.codePointAt(i);
            if (Character.isLetter(codePoint)) return true;
            i += Character.charCount(codePoint);
        }
        return false;
    }

    static boolean normalizedEquals(@Nullable String left, @Nullable String right) {
        if (left == null || right == null) return false;
        String a = left.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        String b = right.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return a.equals(b);
    }

    // Patch-time bridges replaced with typed field reads and model constructors.
    private static String readArticleId(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readArticleTitle(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readArticleSummary(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static boolean isArticleDraft(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object readArticlePostText(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static ArrayList<?> readArticleBlocks(Object content) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object copyArticleContent(
            Object original,
            String title,
            String summary,
            Object postText,
            ArrayList<?> blocks
    ) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readSummaryText(Object summary) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object copyArticleSummary(Object original, String text) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static boolean isTextBlock(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readTextBlockString(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object copyTextBlock(Object original, String text) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static boolean isMarkdownBlock(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readMarkdownText(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object createMarkdownBlock(String text) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static boolean isMediaBlock(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static String readMediaCaption(Object block) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static Object copyMediaBlock(Object original, String caption) {
        throw new IllegalStateException("Unpatched article translation bridge");
    }

    private static long readPreviewArticleId(Object article) {
        throw new IllegalStateException("Unpatched article preview translation bridge");
    }

    private static String readPreviewArticleTitle(Object article) {
        throw new IllegalStateException("Unpatched article preview translation bridge");
    }

    private static String readPreviewArticlePreviewText(Object article) {
        throw new IllegalStateException("Unpatched article preview translation bridge");
    }

    private static Object copyPreviewArticle(Object original, String title, String previewText) {
        throw new IllegalStateException("Unpatched article preview translation bridge");
    }

    private static void subscribeArticleLifecycle(
            Object component,
            Function0<?> onResume,
            Function0<?> onPause,
            Function0<?> onDestroy
    ) {
        throw new IllegalStateException("Unpatched article lifecycle bridge");
    }

    static final class PreviewCardTranslation {
        final String title;
        final String previewText;

        PreviewCardTranslation(String title, String previewText) {
            this.title = title;
            this.previewText = previewText;
        }
    }

    enum SlotKind {
        TITLE,
        CONTENT_SUMMARY,
        POST_TEXT,
        TEXT_BLOCK,
        MARKDOWN_BLOCK,
        MEDIA_CAPTION,
    }

    private static final class SegmentSlot {
        final SlotKind kind;
        final int blockIndex;
        final String originalText;

        SegmentSlot(SlotKind kind, int blockIndex, String originalText) {
            this.kind = kind;
            this.blockIndex = blockIndex;
            this.originalText = originalText;
        }
    }

    private static final class MarkdownChunk {
        final boolean isCodeFence;
        final String text;

        MarkdownChunk(boolean isCodeFence, String text) {
            this.isCodeFence = isCodeFence;
            this.text = text;
        }
    }

    private static final class ArticleSnapshot {
        final Object translatedContent;
        final boolean complete;
        final long failedAtMs;

        ArticleSnapshot(Object translatedContent, boolean complete, long failedAtMs) {
            this.translatedContent = translatedContent;
            this.complete = complete;
            this.failedAtMs = failedAtMs;
        }
    }

    private static final class FailedEntry {
        final long failedAtMs;

        FailedEntry(long failedAtMs) {
            this.failedAtMs = failedAtMs;
        }
    }

    private static final class ArticleThreadFactory implements ThreadFactory {
        private final AtomicLong nextId = new AtomicLong();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "Piko-ArticleTranslate-" + nextId.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
