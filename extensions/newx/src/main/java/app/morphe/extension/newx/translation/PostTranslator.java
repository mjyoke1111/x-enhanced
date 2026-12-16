package app.morphe.extension.newx.translation;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.crimera.theme.PikoTheme;
import app.morphe.extension.crimera.ui.ButtonView;
import app.morphe.extension.crimera.ui.TrayView;
import app.morphe.extension.newx.misc.NewXPostOptionActions;
import app.morphe.extension.newx.misc.NewXPostOptions;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.StringRef;
import app.morphe.extension.shared.Utils;

/**
 * Runs the selected translation provider for NewX's "Translate" post-menu option, inline translate
 * button, and automatic post/reply translation across timelines, stacked comment lists,
 * notifications, and focused post details.
 */
public final class PostTranslator {
    public static final String MENU_SETTING = "newx.translation.menu_option";
    public static final String FORCE_BUTTON_SETTING = "newx.translation.force_button";
    public static final String INLINE_SETTING = "newx.translation.inline";
    public static final String AUTO_SETTING = "newx.translation.auto";
    public static final String FALLBACK_GOOGLE_SETTING = "newx.translation.fallback_google";
    public static final String BILINGUAL_SETTING = "newx.translation.bilingual";
    public static final String COMMUNITY_NOTES_AUTO_SETTING = "newx.translation.community_notes_auto";
    public static final String BIO_AUTO_SETTING = "newx.translation.bio_auto";
    public static final String NOTIFICATIONS_AUTO_SETTING = "newx.translation.notifications_auto";

    static final long RETRY_TTL_MS = 30_000L;

    private static final String OPTION_NAME = NewXPostOptionActions.TRANSLATE_ACTION;
    private static final String URT_POST_CLASS = "com.x.models.timelines.items.UrtTimelinePost";
    private static final String COMMUNITY_NOTE_AUTO_FLAG =
            "grok_translations_community_note_auto_translation_is_enabled";
    private static final String COMMUNITY_NOTE_TRANSLATION_FLAG =
            "grok_translations_community_note_translation_is_enabled";
    private static final String ANDROID_BIO_AUTO_FLAG =
            "grok_translations_android_bio_auto_translation_is_enabled";
    private static final int MAX_POLL_CHOICES = 4;
    private static final int TIMELINE_QUEUE_CAPACITY = 128;

    private static volatile Handler mainHandler;
    private static volatile Object timelineEpochState;
    private static final AtomicLong TIMELINE_EPOCH = new AtomicLong();
    private static final AtomicLong NEXT_GENERATION = new AtomicLong();
    private static final Map<Object, Long> LATEST_GENERATION =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<Object> AUTO_TRANSLATION_STARTED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Object> NOTIFICATION_PRESENTERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ReferenceQueue<Object> AVAILABLE_REF_QUEUE = new ReferenceQueue<>();
    private static final ConcurrentHashMap<IdentityWeakRef, AvailableMeta> PIKO_AVAILABLE_META =
            new ConcurrentHashMap<>();
    private static final LinkedHashMap<String, Object> TIMELINE_STATES =
            new LinkedHashMap<String, Object>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > 512;
                }
            };
    private static final Set<String> TIMELINE_IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final Set<String> TIMELINE_AUTO_RETRIED = ConcurrentHashMap.newKeySet();

    // Priority executor for user-initiated taps (inline translate button, post details, post-menu sheet).
    private static final ThreadPoolExecutor MANUAL_EXECUTOR = new ThreadPoolExecutor(
            2,
            2,
            30L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            new TranslationThreadFactory("Piko-Translate-Manual-")
    );

    // Bounded LIFO executor for background timeline scrolling; drops oldest queued items cleanly.
    private static final ThreadPoolExecutor TIMELINE_EXECUTOR = new ThreadPoolExecutor(
            4,
            4,
            30L,
            TimeUnit.SECONDS,
            new BoundedLifoBlockingQueue(TIMELINE_QUEUE_CAPACITY),
            new TranslationThreadFactory("Piko-Translate-Timeline-"),
            (runnable, executor) -> {
                if (runnable instanceof TimelineTask task) {
                    task.onDropped();
                }
            }
    );

    static {
        MANUAL_EXECUTOR.allowCoreThreadTimeOut(true);
        TIMELINE_EXECUTOR.allowCoreThreadTimeOut(true);
        TranslationCache.addClearListener(PostTranslator::clearTimelineStates);
    }

    private PostTranslator() {
    }

    private static Handler mainHandler() {
        Handler current = mainHandler;
        if (current == null) {
            current = new Handler(Looper.getMainLooper());
            mainHandler = current;
        }
        return current;
    }

    static void clearTimelineStates() {
        final List<Object> holders;
        synchronized (TIMELINE_STATES) {
            holders = new ArrayList<>(TIMELINE_STATES.values());
            TIMELINE_STATES.clear();
        }
        TIMELINE_IN_FLIGHT.clear();
        TIMELINE_AUTO_RETRIED.clear();
        AUTO_TRANSLATION_STARTED.clear();
        long nextEpoch = TIMELINE_EPOCH.incrementAndGet();
        Object epochHolder = timelineEpochState;
        if (epochHolder != null) {
            postWriteComposeState(epochHolder, nextEpoch);
        }
        if (!holders.isEmpty()) {
            postResetComposeStates(holders);
        }
    }

    static void postWriteComposeState(Object holder, @Nullable Object value) {
        if (holder == null) return;
        try {
            mainHandler().post(() -> {
                try {
                    writeComposeState(holder, value);
                } catch (RuntimeException ignored) {
                }
            });
        } catch (RuntimeException | LinkageError ignored) {
            // Pure-JVM unit tests have no Android Looper; live holders only exist on device.
        }
    }

    private static void subscribeTimelineEpoch() {
        Object holder = timelineEpochState;
        if (holder == null) {
            synchronized (TIMELINE_EPOCH) {
                holder = timelineEpochState;
                if (holder == null) {
                    holder = createComposeState(TIMELINE_EPOCH.get());
                    timelineEpochState = holder;
                }
            }
        }
        readComposeState(holder);
    }

    static void postResetComposeStates(List<Object> holders) {
        if (holders == null || holders.isEmpty()) return;
        try {
            mainHandler().post(() -> {
                for (Object holder : holders) {
                    try {
                        writeComposeState(holder, null);
                    } catch (RuntimeException ignored) {
                    }
                }
            });
        } catch (RuntimeException | LinkageError ignored) {
            // Pure-JVM unit tests have no Android Looper; live holders only exist on device.
        }
    }

    public static List<?> addOption(List<?> groups) {
        return NewXPostOptions.addOption(groups, OPTION_NAME, menuEnabled());
    }

    public static String labelFor(Object action, Object originalLabel) {
        if (isTranslateAction(action)) {
            return strOrFallback("piko_newx_translation_menu_action", "Translate");
        }
        return originalLabel instanceof String ? (String) originalLabel : null;
    }

    public static boolean usesIcon(Object action) {
        return isTranslateAction(action);
    }

    public static boolean handleOptionAction(Object presenter, Object action) {
        if (!isTranslateAction(action)) return false;

        try {
            NewXUtils.PresenterData presenterData = NewXUtils.findPresenterData(presenter, URT_POST_CLASS);
            Context context = presenterData.getContext();
            Object post = presenterData.getValue();
            if (context == null || post == null) {
                Utils.showToastShort(strOrFallback(
                        "piko_newx_translation_error_no_post",
                        "Could not find the selected post"
                ));
                return true;
            }

            Activity activity = NewXUtils.findUsableActivity(context);
            if (activity == null) {
                Utils.showToastShort(strOrFallback(
                        "piko_newx_translation_error_no_screen",
                        "Could not find the active screen"
                ));
                return true;
            }

            Object canonicalPost = readCanonicalPostOrNull(post);
            String rawText = canonicalPost != null ? readModelTextOrNull(canonicalPost) : null;
            if (rawText == null || rawText.trim().isEmpty()) {
                rawText = readPostTextOrNull(post);
            }
            String text = visibleText(canonicalPost, rawText);
            List<String> pollChoices = canonicalPost == null
                    ? Collections.emptyList()
                    : safeSnapshotPollChoices(readModelPollChoicesOrNull(canonicalPost));
            if ((text == null || text.trim().isEmpty()) && pollChoices.isEmpty()) {
                Utils.showToastShort(strOrFallback(
                        "piko_newx_translation_error_no_text",
                        "This post has no text to translate"
                ));
                return true;
            }
            Object idObject = canonicalPost != null ? readModelIdOrNull(canonicalPost) : null;
            if (idObject == null) idObject = readPostIdOrNull(post);
            String postId = NewXUtils.identifierToString(idObject);
            String sourceLanguage = canonicalPost == null
                    ? null
                    : normalizeLanguage(readModelSourceLanguageOrNull(canonicalPost));

            String finalText = text == null ? "" : text;
            NewXUtils.runOnUiThread(() -> showSheet(activity, finalText, pollChoices, postId, sourceLanguage));
            return true;
        } catch (IllegalAccessException | RuntimeException exception) {
            NewXLogger.printException(() -> "Failed to open NewX translation", exception);
            Utils.showToastShort(strOrFallback(
                    "piko_newx_translation_error_generic",
                    "Could not translate this post"
            ));
            return true;
        }
    }

    /** Returns true when this request was accepted in place of NewX's original Grok request. */
    public static boolean translate(Object presenter, Object callback) {
        if (!inlineEnabled()) return false;
        // A malformed caller should not silently route the action back to Grok.
        if (presenter == null || callback == null) return true;
        long generation = NEXT_GENERATION.incrementAndGet();
        LATEST_GENERATION.put(presenter, generation);
        try {
            publishLoading(callback);

            Object postModel = readPostModel(presenter);
            String text = visibleText(postModel, readText(presenter));
            String sourceLanguage = normalizeLanguage(readSourceLanguage(presenter));
            List<String> pollChoices = safeSnapshotPollChoices(readPollChoicesOrEmpty(presenter));
            if ((text == null || text.trim().isEmpty()) && pollChoices.isEmpty()) {
                throw new IOException("No translatable post text or poll choices");
            }

            final TranslationProvider provider = inlineTextProvider();
            final String postText = text == null ? "" : text;
            final String target = resolveTargetLanguage();
            final String source = effectiveSourceHint(
                    sourceLanguage,
                    postText,
                    pollChoices,
                    target,
                    Collections.emptySet()
            );
            final List<String> choices = pollChoices;
            final Object originalPostModel = postModel;
            MANUAL_EXECUTOR.execute(() -> translateRequest(
                    presenter,
                    callback,
                    generation,
                    provider,
                    originalPostModel,
                    postText,
                    choices,
                    target,
                    source
            ));
        } catch (Exception exception) {
            finishWithError(presenter, callback, generation, exception);
        }
        return true;
    }

    /** Keeps NewX's native eligibility result unless force-show or auto-translate is enabled. */
    public static boolean shouldShowButton(boolean original) {
        return original || forceButtonEnabled() || autoTranslateEnabled();
    }

    /** Keeps NewX's Grok UI enabled when its original flag is set or a forced or inline translation is active. */
    public static boolean shouldEnableFeature(boolean original) {
        return original || forceButtonEnabled() || inlineEnabled();
    }

    /** Keeps NewX's poll translation enabled when its original flag is set or inline translation is active. */
    public static boolean shouldEnablePollTranslation(boolean original) {
        return original || inlineEnabled();
    }

    /** Hides X's remote Grok settings gear on post details while inline/auto translation replaces it. */
    public static boolean useOriginalSettings(boolean original) {
        return original && !inlineEnabled();
    }

    /** Hides X's remote Grok auto-translate settings gear on timeline/comment cards when replaced. */
    public static boolean useTimelineOriginalSettings(boolean original) {
        return original && !inlineEnabled();
    }

    /** Ensures X 12.51's off-composition timeline fast-path still creates grok/c when auto-translate is on. */
    public static boolean shouldCreateTimelineTranslator(boolean original) {
        return original || autoTranslateEnabled() || notificationsAutoTranslateEnabled();
    }

    /** Prevents grok/r from locking into server Grok's pre-translated Available when inline/auto is active. */
    public static boolean shouldUseServerAvailable(boolean original) {
        return original && !inlineEnabled();
    }

    /** Forces GraphQL translation flags on when the corresponding surface auto-translate toggle is on. */
    public static boolean overrideSurfaceFeatureFlag(String key, boolean original) {
        if (original || key == null) return original;
        if (COMMUNITY_NOTE_AUTO_FLAG.equals(key) || COMMUNITY_NOTE_TRANSLATION_FLAG.equals(key)) {
            return communityNotesAutoTranslateEnabled();
        }
        if (ANDROID_BIO_AUTO_FLAG.equals(key)) {
            return bioAutoTranslateEnabled();
        }
        return false;
    }

    public static boolean shouldEnableCommunityNoteAutoTranslate(boolean original) {
        return original || communityNotesAutoTranslateEnabled();
    }

    public static boolean shouldEnableBioAutoTranslate(boolean original) {
        return original || bioAutoTranslateEnabled();
    }

    public static boolean shouldEnableNotificationsAutoTranslate(boolean original) {
        return original || notificationsAutoTranslateEnabled();
    }

    /** Marks a grok/c presenter constructed for a notification item so notifications_auto can drive it independently. */
    public static void markNotificationPresenter(Object presenter) {
        if (presenter != null) NOTIFICATION_PRESENTERS.add(presenter);
    }

    /** True when the user asked for every non-target-language post to be translated automatically. */
    public static boolean autoTranslateEnabled() {
        return SettingsRegistry.getBooleanOrDefault(AUTO_SETTING, false);
    }

    static boolean fallbackGoogleEnabled() {
        return SettingsRegistry.getBooleanOrDefault(FALLBACK_GOOGLE_SETTING, true);
    }

    static boolean bilingualEnabled() {
        return SettingsRegistry.getBooleanOrDefault(BILINGUAL_SETTING, false);
    }

    public static boolean communityNotesAutoTranslateEnabled() {
        return SettingsRegistry.getBooleanOrDefault(COMMUNITY_NOTES_AUTO_SETTING, false);
    }

    public static boolean bioAutoTranslateEnabled() {
        return SettingsRegistry.getBooleanOrDefault(BIO_AUTO_SETTING, false);
    }

    public static boolean notificationsAutoTranslateEnabled() {
        return SettingsRegistry.getBooleanOrDefault(NOTIFICATIONS_AUTO_SETTING, false);
    }

    /**
     * Resolves provider-backed automatic translation for X's timeline, stacked comment-list, and
     * notification translation presenter (`grok/c`). When active and the post language differs from
     * the target (or has a distinct foreign script when X reports `und`/`qst`), subscribes the
     * composable to a per-post Compose MutableState and returns a synthesized Available model as
     * soon as the selected provider completes (or synchronously on cache hit).
     */
    public static Object resolveTimelineTranslation(Object timelinePresenter, Object originalTranslation) {
        if (timelinePresenter == null) return originalTranslation;
        boolean active = autoTranslateEnabled()
                || (notificationsAutoTranslateEnabled() && NOTIFICATION_PRESENTERS.contains(timelinePresenter));
        if (!active) {
            // If this presenter previously subscribed to timeline epochs, stay subscribed so toggling
            // auto-translate back on or off invalidates cleanly.
            Object existingEpoch = timelineEpochState;
            if (existingEpoch != null) {
                try {
                    readComposeState(existingEpoch);
                } catch (RuntimeException ignored) {
                }
            }
            return originalTranslation;
        }
        try {
            subscribeTimelineEpoch();
            Object post = readTimelinePostModel(timelinePresenter);
            if (post == null) return originalTranslation;

            String source = normalizeLanguage(readModelSourceLanguageOrNull(post));
            String target = resolveTargetLanguage();
            String text = visibleText(post, readModelTextOrNull(post));
            List<String> pollChoices = safeSnapshotPollChoices(readModelPollChoicesOrNull(post));
            if ((text == null || text.trim().isEmpty()) && pollChoices.isEmpty()) {
                return originalTranslation;
            }

            Set<String> excluded = TranslatorConfig.shared().excludedLanguages();
            String postText = text == null ? "" : text;
            if (!shouldAutoTranslate(source, postText, pollChoices, target, excluded)) {
                return originalTranslation;
            }
            String sourceHint = effectiveSourceHint(source, postText, pollChoices, target, excluded);

            TranslationProvider provider = inlineTextProvider();
            boolean bilingual = bilingualEnabled();
            String postId = NewXUtils.identifierToString(readModelIdOrNull(post));
            String stateKey = timelineStateKey(provider, target, bilingual, postId, postText);
            Object stateHolder = getOrCreateTimelineState(stateKey);
            Object current = readComposeState(stateHolder);
            if (current instanceof FailedEntry failed) {
                if (System.currentTimeMillis() - failed.failedAtMs < RETRY_TTL_MS) {
                    return originalTranslation;
                }
            } else if (current != null) {
                return current;
            }

            Object cachedAvailable = buildCachedTimelineAvailable(
                    provider,
                    post,
                    postText,
                    pollChoices,
                    sourceHint,
                    target,
                    bilingual
            );
            if (cachedAvailable != null) {
                return cachedAvailable;
            }

            if (TIMELINE_IN_FLIGHT.add(stateKey)) {
                TIMELINE_EXECUTOR.execute(new TimelineTask(stateKey, () -> runTimelineTranslation(
                        stateKey,
                        stateHolder,
                        provider,
                        post,
                        postText,
                        pollChoices,
                        sourceHint,
                        target,
                        bilingual
                )));
            }
            return null;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "NewX timeline auto-translation failed", exception);
            return originalTranslation;
        }
    }

    /**
     * Appends the producing provider name ONLY to Piko-synthesized Available translations, leaving
     * native server Grok attribution labels untouched. Also repairs blank, {@code und}, or
     * mis-tagged target-language labels using the provider's detected source language.
     */
    public static String formatTimelineSourceLabel(String localizedLanguage, Object available) {
        AvailableMeta meta = availableMetaFor(available);
        if (meta == null) return localizedLanguage;
        String providerName = meta.providerName;
        String effectiveLabel = localizedLanguage;
        if (meta.detectedSource != null) {
            String targetDisplay = displayLanguage(resolveTargetLanguage());
            boolean labelMissingOrWrong = effectiveLabel == null
                    || effectiveLabel.trim().isEmpty()
                    || "und".equalsIgnoreCase(effectiveLabel.trim())
                    || (!TranslatorConfig.sameTranslationLanguage(meta.detectedSource, resolveTargetLanguage())
                    && targetDisplay.equalsIgnoreCase(effectiveLabel.trim()));
            if (labelMissingOrWrong) {
                effectiveLabel = displayLanguage(meta.detectedSource);
            }
        }
        if (effectiveLabel == null || effectiveLabel.isEmpty()) return providerName;
        String suffix = " · " + providerName;
        if (effectiveLabel.endsWith(suffix)) return effectiveLabel;
        return effectiveLabel + suffix;
    }

    static boolean shouldAutoTranslate(
            String source,
            String text,
            List<String> pollChoices,
            String target,
            Set<String> excluded
    ) {
        if (target == null || target.isEmpty()) return false;
        if (source != null) {
            if (TranslatorConfig.sameTranslationLanguage(source, target)) {
                // X frequently mis-tags short mixed-script or same-script foreign replies (e.g.,
                // "eSIM那步最容易卡吧", "DeepSeek V4.1 Flash 1214 免费可用", or Spanish/French replies)
                // as the target language. Override when foreign text is detected and not excluded.
                String combined = combinePostAndPolls(text, pollChoices);
                return LanguageDetector.shouldAutoTranslateText(combined, target, excluded);
            }
            if (!TranslatorConfig.isLanguageExcluded(source, excluded)) {
                return true;
            }
            // If X mis-tagged a Chinese post as excluded Japanese (or vice versa), override when
            // the declared source contradicts the actual text script.
            String combined = combinePostAndPolls(text, pollChoices);
            return LanguageDetector.conflictsWithTextScript(source, combined)
                    && LanguageDetector.shouldAutoTranslateText(combined, target, excluded);
        }
        String combined = combinePostAndPolls(text, pollChoices);
        return LanguageDetector.shouldAutoTranslateText(combined, target, excluded);
    }

    /**
     * Returns {@code null} (auto-detect) when X's declared source language matches the target
     * language despite foreign text, or contradicts the text's actual script (e.g. X tagging
     * pure-Han Chinese as {@code ja}), so providers are never misled by a bad language code.
     */
    @Nullable
    static String effectiveSourceHint(
            @Nullable String source,
            @Nullable String text,
            @Nullable List<String> pollChoices,
            @Nullable String target,
            Set<String> excluded
    ) {
        if (source == null || target == null || target.isEmpty()) return source;
        String combined = combinePostAndPolls(text, pollChoices);
        if (TranslatorConfig.sameTranslationLanguage(source, target)) {
            if (LanguageDetector.shouldAutoTranslateText(combined, target, excluded)) {
                return null;
            }
        } else if (LanguageDetector.conflictsWithTextScript(source, combined)) {
            return null;
        }
        return source;
    }

    private static String combinePostAndPolls(String text, List<String> pollChoices) {
        if (pollChoices == null || pollChoices.isEmpty()) return text == null ? "" : text;
        StringBuilder sb = new StringBuilder();
        if (text != null && !text.isEmpty()) sb.append(text);
        for (String choice : pollChoices) {
            if (choice != null && !choice.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(choice);
            }
        }
        return sb.toString();
    }

    static String formatBilingual(String translated, String original, boolean bilingual) {
        if (!bilingual) return translated == null ? "" : translated;
        if (translated == null || translated.trim().isEmpty()) return original == null ? "" : original;
        if (original == null || original.trim().isEmpty()) return translated;
        if (ArticleTranslator.normalizedEquals(translated, original)) return translated;
        return translated + "\n\n" + original;
    }

    static String formatSheetContent(String text, List<String> pollChoices) {
        if (pollChoices == null || pollChoices.isEmpty()) return text == null ? "" : text;
        StringBuilder sb = new StringBuilder();
        if (text != null && !text.isEmpty()) {
            sb.append(text).append("\n\n");
        }
        for (int index = 0; index < pollChoices.size(); index++) {
            if (index > 0) sb.append('\n');
            sb.append("• ").append(pollChoices.get(index));
        }
        return sb.toString();
    }

    private static Object createTrackedAvailableTranslation(
            String translatedText,
            @Nullable Object originalPost,
            List<String> translatedPolls,
            String providerName,
            @Nullable String detectedSource
    ) {
        Object entityList = PostEntitySpanner.buildEntityList(translatedText, originalPost);
        Object available = createAvailableTranslation(translatedText, entityList, translatedPolls);
        trackAvailable(available, providerName, detectedSource);
        return available;
    }

    static void trackAvailable(Object available, String providerName) {
        trackAvailable(available, providerName, null);
    }

    static void trackAvailable(Object available, String providerName, @Nullable String detectedSource) {
        if (available == null || providerName == null) return;
        drainAvailableRefs();
        PIKO_AVAILABLE_META.put(
                new IdentityWeakRef(available, AVAILABLE_REF_QUEUE),
                new AvailableMeta(providerName, detectedSource)
        );
    }

    static String providerNameForAvailable(Object available) {
        AvailableMeta meta = availableMetaFor(available);
        return meta == null ? null : meta.providerName;
    }

    @Nullable
    private static AvailableMeta availableMetaFor(Object available) {
        if (available == null) return null;
        drainAvailableRefs();
        return PIKO_AVAILABLE_META.get(new IdentityWeakRef(available, null));
    }

    private static void drainAvailableRefs() {
        Reference<?> ref;
        while ((ref = AVAILABLE_REF_QUEUE.poll()) != null) {
            PIKO_AVAILABLE_META.remove(ref);
        }
    }

    private static String timelineStateKey(
            TranslationProvider provider,
            String targetLanguage,
            boolean bilingual,
            String postId,
            String postText
    ) {
        String textSig = postText.length() + ":" + Integer.toHexString(postText.hashCode());
        String identity = (postId != null && !postId.isEmpty()) ? postId + "|" + textSig : textSig;
        return provider.id() + "|" + provider.displayName() + "|" + targetLanguage
                + "|" + (bilingual ? "B" : "S") + "|" + identity;
    }

    private static Object getOrCreateTimelineState(String stateKey) {
        synchronized (TIMELINE_STATES) {
            Object existing = TIMELINE_STATES.get(stateKey);
            if (existing != null) return existing;
            Object created = createComposeState(null);
            TIMELINE_STATES.put(stateKey, created);
            return created;
        }
    }

    private static Object buildCachedTimelineAvailable(
            TranslationProvider provider,
            @Nullable Object originalPost,
            String text,
            List<String> pollChoices,
            String sourceLanguage,
            String targetLanguage,
            boolean bilingual
    ) {
        String translatedText = "";
        String detectedSource = sourceLanguage;
        if (!text.trim().isEmpty()) {
            TranslationResult cachedText = TranslationCache.get(provider, sourceLanguage, targetLanguage, text);
            if (cachedText == null) return null;
            translatedText = cachedText.text;
            if (detectedSource == null) detectedSource = cachedText.sourceLanguage;
        }
        List<String> translatedPolls = new ArrayList<>(pollChoices.size());
        for (String choice : pollChoices) {
            TranslationResult cachedPoll = TranslationCache.get(provider, detectedSource, targetLanguage, choice);
            if (cachedPoll == null) return null;
            translatedPolls.add(cachedPoll.text);
        }
        String displayText = formatBilingual(translatedText, text, bilingual);
        return createTrackedAvailableTranslation(
                displayText,
                originalPost,
                translatedPolls,
                provider.displayName(),
                detectedSource
        );
    }

    private static void runTimelineTranslation(
            String stateKey,
            Object stateHolder,
            TranslationProvider provider,
            @Nullable Object originalPost,
            String text,
            List<String> pollChoices,
            String sourceLanguage,
            String targetLanguage,
            boolean bilingual
    ) {
        try {
            PostTranslationOutput output = translatePostAndPolls(
                    provider,
                    text,
                    pollChoices,
                    sourceLanguage,
                    targetLanguage
            );
            String displayText = formatBilingual(output.translatedText, text, bilingual);
            Object available = createTrackedAvailableTranslation(
                    displayText,
                    originalPost,
                    output.translatedPolls,
                    output.providerName,
                    output.detectedSource != null ? output.detectedSource : sourceLanguage
            );
            TIMELINE_AUTO_RETRIED.remove(stateKey);
            mainHandler().post(() -> {
                try {
                    writeComposeState(stateHolder, available);
                } catch (RuntimeException exception) {
                    NewXLogger.printException(() -> "Failed to publish NewX timeline translation", exception);
                }
            });
        } catch (Exception exception) {
            NewXLogger.printException(() -> "NewX timeline translation request failed", exception);
            FailedEntry failure = new FailedEntry(System.currentTimeMillis());
            mainHandler().post(() -> {
                try {
                    writeComposeState(stateHolder, failure);
                } catch (RuntimeException ignored) {
                }
            });
            // Schedule one automatic recovery pass so visible cards heal after transient rate limits.
            if (TIMELINE_AUTO_RETRIED.add(stateKey)) {
                try {
                    mainHandler().postDelayed(() -> {
                        try {
                            Object current = readComposeState(stateHolder);
                            if (current == failure) {
                                writeComposeState(stateHolder, null);
                            }
                        } catch (RuntimeException ignored) {
                        }
                    }, RETRY_TTL_MS);
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
        } finally {
            TIMELINE_IN_FLIGHT.remove(stateKey);
        }
    }

    /**
     * Starts a translation for an idle focused post whenever auto-translate is on and the post
     * language differs from the target (or has foreign text when language is und/qst or mis-tagged
     * as the target/excluded language). The request is posted so Compose state is not mutated
     * during composition.
     */
    public static void maybeAutoTranslate(Object presenter, Object state) {
        if (!autoTranslateEnabled() || presenter == null || state == null) return;
        try {
            if (!isIdleAutoState(readAutoTranslateState(state))) return;
            String source = normalizeLanguage(readSourceLanguage(presenter));
            String target = normalizeLanguage(resolveTargetLanguage());
            if (target == null) return;
            Set<String> excluded = TranslatorConfig.shared().excludedLanguages();
            boolean needTextInspection = source == null
                    || TranslatorConfig.sameTranslationLanguage(source, target)
                    || TranslatorConfig.isLanguageExcluded(source, excluded);
            String text = needTextInspection ? visibleText(readPostModel(presenter), readText(presenter)) : "";
            List<String> polls = needTextInspection
                    ? safeSnapshotPollChoices(readPollChoicesOrEmpty(presenter))
                    : Collections.emptyList();
            if (!shouldAutoTranslate(source, text, polls, target, excluded)) return;

            Object handler = readAutoEventHandler(state);
            if (handler == null || !AUTO_TRANSLATION_STARTED.add(handler)) return;
            mainHandler().post(() -> {
                try {
                    Object event = autoTranslationRequestEvent(state);
                    invokeEventHandler(handler, event);
                } catch (Throwable exception) {
                    AUTO_TRANSLATION_STARTED.remove(handler);
                    NewXLogger.printException(() -> "NewX automatic translation could not start", exception);
                }
            });
        } catch (Exception exception) {
            NewXLogger.printException(() -> "NewX automatic translation state was unreadable", exception);
        }
    }

    // Replaced at patch time with typed reads from X's translation state holder.
    private static Object readAutoTranslateState(Object state) {
        throw new IllegalStateException("Unpatched auto-translation bridge");
    }

    private static Object readAutoEventHandler(Object state) {
        throw new IllegalStateException("Unpatched auto-translation bridge");
    }

    private static Object autoTranslationRequestEvent(Object state) {
        throw new IllegalStateException("Unpatched auto-translation bridge");
    }

    private static boolean isIdleAutoState(Object translationState) {
        throw new IllegalStateException("Unpatched auto-translation bridge");
    }

    private static void invokeEventHandler(Object handler, Object event) {
        throw new IllegalStateException("Unpatched auto-translation bridge");
    }

    // Replaced at patch time with X's Compose MutableState (ParcelableSnapshotMutableState) calls.
    static Object createComposeState(Object initialValue) {
        throw new IllegalStateException("Unpatched Compose state bridge");
    }

    static Object readComposeState(Object stateHolder) {
        throw new IllegalStateException("Unpatched Compose state bridge");
    }

    static void writeComposeState(Object stateHolder, Object newValue) {
        throw new IllegalStateException("Unpatched Compose state bridge");
    }

    // Replaced at patch time for timeline/comment-card presenter (grok/c) and Available model (l3).
    private static Object readTimelinePostModel(Object timelinePresenter) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static String readModelText(Object postModel) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static String readModelSourceLanguage(Object postModel) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static List<String> readModelPollChoices(Object postModel) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static Object readModelId(Object postModel) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static Object createAvailableTranslation(
            String translatedText,
            Object entityList,
            List<String> translatedPolls
    ) {
        throw new IllegalStateException("Unpatched timeline translation bridge");
    }

    private static String readModelTextOrNull(Object postModel) {
        try {
            return readModelText(postModel);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    private static String readModelSourceLanguageOrNull(Object postModel) {
        try {
            return readModelSourceLanguage(postModel);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    private static List<String> readModelPollChoicesOrNull(Object postModel) {
        try {
            return readModelPollChoices(postModel);
        } catch (ClassCastException | IllegalArgumentException exception) {
            NewXLogger.printException(() -> "Skipping malformed NewX model poll choices", exception);
            return Collections.emptyList();
        }
    }

    private static List<String> readPollChoicesOrEmpty(Object presenter) {
        try {
            return readPollChoices(presenter);
        } catch (ClassCastException | IllegalArgumentException exception) {
            NewXLogger.printException(() -> "Skipping malformed NewX presenter poll choices", exception);
            return Collections.emptyList();
        }
    }

    private static Object readModelIdOrNull(Object postModel) {
        try {
            return readModelId(postModel);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    /** Resolves ordered poll labels from NewX's stable card-binding map through patch-time accessors. */
    public static List<String> pollChoicesFromBindings(Map<?, ?> bindings) {
        if (bindings == null) return Collections.emptyList();

        try {
            String firstLabel = bindings.containsKey("choice1_label")
                    ? readBindingString(bindings.get("choice1_label"))
                    : null;
            if (firstLabel == null || firstLabel.trim().isEmpty()) {
                if (hasPollLabelAfter(bindings, 1)) {
                    throw new IllegalArgumentException("NewX poll choices do not start with choice1_label");
                }
                return Collections.emptyList();
            }

            List<String> choices = new ArrayList<>(MAX_POLL_CHOICES);
            choices.add(firstLabel);
            boolean missingChoice = false;
            for (int index = 2; index <= MAX_POLL_CHOICES; index++) {
                String key = "choice" + index + "_label";
                if (!bindings.containsKey(key)) {
                    missingChoice = true;
                    continue;
                }
                if (missingChoice) {
                    throw new IllegalArgumentException("NewX poll choice labels are not contiguous");
                }
                String label = readBindingString(bindings.get(key));
                if (label == null || label.trim().isEmpty()) {
                    throw new IllegalArgumentException("NewX poll contains an empty choice label");
                }
                choices.add(label);
            }
            if (bindings.containsKey("choice5_label")) {
                throw new IllegalArgumentException("NewX poll has more than four choice labels");
            }
            if (choices.size() < 2) {
                throw new IllegalArgumentException("NewX poll has fewer than two choice labels");
            }
            return Collections.unmodifiableList(choices);
        } catch (IllegalArgumentException | ClassCastException exception) {
            NewXLogger.printException(() -> "Degrading gracefully on malformed NewX poll bindings", exception);
            return Collections.emptyList();
        }
    }

    static TranslationResult translateTextCached(
            TranslationProvider provider,
            String text,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        return TranslationCache.getOrLoadText(provider, sourceLanguage, targetLanguage, text);
    }

    static ProviderTextResult translateTextCachedWithFallback(
            TranslationProvider provider,
            String text,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        try {
            TranslationResult result = TranslationCache.getOrLoadText(provider, sourceLanguage, targetLanguage, text);
            return new ProviderTextResult(result, provider);
        } catch (IOException primaryFailure) {
            List<TranslationProvider> fallbacks = fallbackProvidersFor(provider);
            if (fallbacks.isEmpty()) throw primaryFailure;
            IOException lastFailure = primaryFailure;
            for (TranslationProvider fallback : fallbacks) {
                NewXLogger.printException(
                        () -> "Translator " + provider.displayName() + " failed; falling back to "
                                + fallback.displayName(),
                        lastFailure
                );
                try {
                    TranslationResult result = TranslationCache.getOrLoadText(
                            fallback, sourceLanguage, targetLanguage, text
                    );
                    return new ProviderTextResult(result, fallback);
                } catch (IOException fallbackFailure) {
                    lastFailure = fallbackFailure;
                }
            }
            throw lastFailure;
        }
    }

    static ProviderTextResult translateTextDirectWithFallback(
            TranslationProvider provider,
            String text,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        try {
            TranslationResult result = provider.translateText(text, sourceLanguage, targetLanguage);
            return new ProviderTextResult(result, provider);
        } catch (IOException primaryFailure) {
            List<TranslationProvider> fallbacks = fallbackProvidersFor(provider);
            if (fallbacks.isEmpty()) throw primaryFailure;
            IOException lastFailure = primaryFailure;
            for (TranslationProvider fallback : fallbacks) {
                NewXLogger.printException(
                        () -> "Translator " + provider.displayName() + " batch failed; falling back to "
                                + fallback.displayName(),
                        lastFailure
                );
                try {
                    TranslationResult result = fallback.translateText(text, sourceLanguage, targetLanguage);
                    return new ProviderTextResult(result, fallback);
                } catch (IOException fallbackFailure) {
                    lastFailure = fallbackFailure;
                }
            }
            throw lastFailure;
        }
    }

    static ProviderBatchResult translateBatchWithFallback(
            TranslationProvider provider,
            List<String> texts,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        try {
            List<TranslationResult> results = provider.translateBatch(texts, sourceLanguage, targetLanguage);
            return new ProviderBatchResult(results, provider);
        } catch (IOException primaryFailure) {
            List<TranslationProvider> fallbacks = fallbackProvidersFor(provider);
            if (fallbacks.isEmpty()) throw primaryFailure;
            IOException lastFailure = primaryFailure;
            for (TranslationProvider fallback : fallbacks) {
                NewXLogger.printException(
                        () -> "Translator " + provider.displayName() + " batch failed; falling back to "
                                + fallback.displayName(),
                        lastFailure
                );
                try {
                    List<TranslationResult> results = fallback.translateBatch(texts, sourceLanguage, targetLanguage);
                    return new ProviderBatchResult(results, fallback);
                } catch (IOException fallbackFailure) {
                    lastFailure = fallbackFailure;
                }
            }
            throw lastFailure;
        }
    }

    static List<TranslationProvider> fallbackProvidersFor(@Nullable TranslationProvider primary) {
        if (primary == null || !fallbackGoogleEnabled()) return Collections.emptyList();
        List<TranslationProvider> chain = new ArrayList<>(2);
        String id = primary.id();
        if (!TranslatorConfig.GOOGLE_ID.equals(id)) {
            chain.add(googleProvider());
        }
        if (!TranslatorConfig.BING_ID.equals(id)) {
            chain.add(bingProvider());
        }
        return chain;
    }

    static PostTranslationOutput translatePostAndPolls(
            TranslationProvider provider,
            String text,
            List<String> pollChoices,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        boolean hasText = text != null && !text.trim().isEmpty();
        List<String> choices = pollChoices == null ? Collections.emptyList() : pollChoices;
        if (!choices.isEmpty() && provider.supportsNativeBatch()) {
            try {
                return translatePostAndPollsBatched(provider, hasText ? text : null, choices, sourceLanguage, targetLanguage);
            } catch (IOException primaryFailure) {
                List<TranslationProvider> fallbacks = fallbackProvidersFor(provider);
                if (fallbacks.isEmpty()) throw primaryFailure;
                IOException lastFailure = primaryFailure;
                for (TranslationProvider fallback : fallbacks) {
                    NewXLogger.printException(
                            () -> "Translator " + provider.displayName()
                                    + " failed on post+polls; falling back to " + fallback.displayName(),
                            lastFailure
                    );
                    try {
                        if (fallback.supportsNativeBatch()) {
                            return translatePostAndPollsBatched(
                                    fallback, hasText ? text : null, choices, sourceLanguage, targetLanguage
                            );
                        }
                        return translatePostAndPollsSequential(
                                fallback, hasText ? text : null, choices, sourceLanguage, targetLanguage
                        );
                    } catch (IOException fallbackFailure) {
                        lastFailure = fallbackFailure;
                    }
                }
                throw lastFailure;
            }
        }
        return translatePostAndPollsSequential(provider, hasText ? text : null, choices, sourceLanguage, targetLanguage);
    }

    private static PostTranslationOutput translatePostAndPollsBatched(
            TranslationProvider provider,
            String text,
            List<String> choices,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        long startEpoch = TranslationCache.currentEpoch();
        List<String> allInputs = new ArrayList<>((text != null ? 1 : 0) + choices.size());
        if (text != null) allInputs.add(text);
        allInputs.addAll(choices);

        TranslationResult[] resolved = new TranslationResult[allInputs.size()];
        List<Integer> missIndices = new ArrayList<>();
        List<String> missTexts = new ArrayList<>();
        for (int index = 0; index < allInputs.size(); index++) {
            String item = allInputs.get(index);
            TranslationResult cached = TranslationCache.get(provider, sourceLanguage, targetLanguage, item);
            if (cached != null) {
                resolved[index] = cached;
            } else {
                missIndices.add(index);
                missTexts.add(item);
            }
        }

        if (!missTexts.isEmpty()) {
            List<TranslationResult> fetched = provider.translateBatch(missTexts, sourceLanguage, targetLanguage);
            for (int i = 0; i < missIndices.size(); i++) {
                int targetIdx = missIndices.get(i);
                TranslationResult itemResult = fetched.get(i);
                resolved[targetIdx] = itemResult;
                TranslationCache.putIfEpoch(
                        startEpoch,
                        provider,
                        sourceLanguage,
                        targetLanguage,
                        allInputs.get(targetIdx),
                        itemResult
                );
            }
        }

        int cursor = 0;
        String translatedText = "";
        String detectedSource = null;
        if (text != null) {
            translatedText = resolved[cursor].text;
            detectedSource = resolved[cursor].sourceLanguage;
            cursor++;
        }
        List<String> translatedPolls = new ArrayList<>(choices.size());
        for (int i = 0; i < choices.size(); i++) {
            TranslationResult pollResult = resolved[cursor++];
            translatedPolls.add(pollResult.text);
            if (detectedSource == null) detectedSource = pollResult.sourceLanguage;
        }
        return new PostTranslationOutput(translatedText, translatedPolls, detectedSource, provider.displayName());
    }

    private static PostTranslationOutput translatePostAndPollsSequential(
            TranslationProvider provider,
            String text,
            List<String> choices,
            String sourceLanguage,
            String targetLanguage
    ) throws IOException {
        TranslationProvider activeProvider = provider;
        String translatedText = "";
        String detectedSource = null;
        if (text != null) {
            ProviderTextResult postResult = translateTextCachedWithFallback(
                    activeProvider,
                    text,
                    sourceLanguage,
                    targetLanguage
            );
            activeProvider = postResult.provider;
            translatedText = postResult.result.text;
            detectedSource = postResult.result.sourceLanguage;
        }
        List<String> translatedPolls = new ArrayList<>(choices.size());
        for (String choice : choices) {
            String sourceHint = sourceLanguage == null ? detectedSource : sourceLanguage;
            ProviderTextResult pollResult = translateTextCachedWithFallback(
                    activeProvider,
                    choice,
                    sourceHint,
                    targetLanguage
            );
            activeProvider = pollResult.provider;
            translatedPolls.add(pollResult.result.text);
            if (detectedSource == null) detectedSource = pollResult.result.sourceLanguage;
        }
        return new PostTranslationOutput(translatedText, translatedPolls, detectedSource, activeProvider.displayName());
    }

    private static void translateRequest(
            Object presenter,
            Object callback,
            long generation,
            TranslationProvider provider,
            @Nullable Object originalPostModel,
            String text,
            List<String> pollChoices,
            String targetLanguage,
            String sourceLanguage
    ) {
        try {
            PostTranslationOutput output = translatePostAndPolls(
                    provider,
                    text,
                    pollChoices,
                    sourceLanguage,
                    targetLanguage
            );
            String displayText = formatBilingual(output.translatedText, text, bilingualEnabled());
            Object entityList = PostEntitySpanner.buildEntityList(displayText, originalPostModel);
            String localizedSource = localizeSourceLanguage(
                    sourceLanguage == null ? output.detectedSource : sourceLanguage,
                    targetLanguage,
                    output.providerName
            );
            postIfCurrent(presenter, generation, () -> {
                publishCompleted(callback, displayText, entityList, output.translatedPolls, localizedSource);
            });
        } catch (Exception exception) {
            finishWithError(presenter, callback, generation, exception);
        }
    }

    static List<String> safeSnapshotPollChoices(List<String> choices) {
        try {
            return snapshotPollChoices(choices);
        } catch (IllegalArgumentException exception) {
            NewXLogger.printException(() -> "Skipping invalid NewX poll choices", exception);
            return Collections.emptyList();
        }
    }

    private static List<String> snapshotPollChoices(List<String> choices) {
        if (choices == null || choices.isEmpty()) return Collections.emptyList();
        if (choices.size() > MAX_POLL_CHOICES) {
            throw new IllegalArgumentException("NewX poll has more than four choices");
        }
        List<String> snapshot = new ArrayList<>(choices.size());
        for (String choice : choices) {
            if (choice == null || choice.trim().isEmpty()) {
                throw new IllegalArgumentException("NewX poll contains an empty choice");
            }
            snapshot.add(choice);
        }
        return Collections.unmodifiableList(snapshot);
    }

    private static boolean hasPollLabelAfter(Map<?, ?> bindings, int index) {
        for (int choice = index + 1; choice <= MAX_POLL_CHOICES; choice++) {
            if (bindings.containsKey("choice" + choice + "_label")) return true;
        }
        return bindings.containsKey("choice5_label");
    }

    static String normalizeLanguage(String language) {
        return TranslatorConfig.normalizeLanguage(language);
    }

    private static String localizeSourceLanguage(
            String sourceLanguage,
            String targetLanguage,
            String providerName
    ) {
        String language = sourceLanguage == null ? targetLanguage : sourceLanguage;
        Locale source = Locale.forLanguageTag(language);
        Locale display = Locale.getDefault();
        String localized = source.getDisplayLanguage(display);
        if (localized == null || localized.isEmpty()) localized = language;
        if (localized == null || localized.isEmpty()) return providerName;
        return localized + " · " + providerName;
    }

    private static void finishWithError(
            Object presenter,
            Object callback,
            long generation,
            Exception exception
    ) {
        NewXLogger.printException(() -> "NewX translation request failed", exception);
        postIfCurrent(presenter, generation, () -> publishError(callback));
    }

    private static void postIfCurrent(Object presenter, long generation, Runnable action) {
        boolean posted = mainHandler().post(() -> {
            Long current = LATEST_GENERATION.get(presenter);
            if (current == null || current != generation) return;
            try {
                action.run();
            } catch (RuntimeException exception) {
                NewXLogger.printException(() -> "Failed to publish NewX translation state", exception);
            } finally {
                clearGeneration(presenter, generation);
            }
        });
        if (!posted) clearGeneration(presenter, generation);
    }

    private static void clearGeneration(Object presenter, long generation) {
        Long current = LATEST_GENERATION.get(presenter);
        if (current != null && current == generation) LATEST_GENERATION.remove(presenter);
    }

    /** Uses the selected provider when it can translate arbitrary text, otherwise Google. */
    static TranslationProvider inlineTextProvider() {
        TranslationProvider selected = TranslatorConfig.shared().selected();
        if (selected.supportsText()) return selected;
        return googleProvider();
    }

    static TranslationProvider googleProvider() {
        for (TranslationProvider provider : TranslatorConfig.shared().providers()) {
            if (TranslatorConfig.GOOGLE_ID.equals(provider.id())) return provider;
        }
        throw new IllegalStateException("Google translation provider is not registered");
    }

    static TranslationProvider bingProvider() {
        for (TranslationProvider provider : TranslatorConfig.shared().providers()) {
            if (TranslatorConfig.BING_ID.equals(provider.id())) return provider;
        }
        throw new IllegalStateException("Bing translation provider is not registered");
    }

    static String resolveTargetLanguage() {
        String target = normalizeLanguage(TranslatorConfig.shared().resolvedTargetLanguage());
        return target == null ? Locale.getDefault().toLanguageTag() : target;
    }

    static boolean menuEnabled() {
        return SettingsRegistry.getBooleanOrDefault(MENU_SETTING, true);
    }

    private static boolean forceButtonEnabled() {
        return SettingsRegistry.getBooleanOrDefault(FORCE_BUTTON_SETTING, false);
    }

    static boolean inlineEnabled() {
        // Auto-translation is driven through the same request hook, so it implies the inline
        // translator even when that switch on its own is off.
        return SettingsRegistry.getBooleanOrDefault(INLINE_SETTING, false) || autoTranslateEnabled();
    }

    private static String subtitleFor(String providerName, String sourceLanguage, String targetLanguage) {
        if (sourceLanguage == null) {
            return strOrFallback("piko_newx_translation_sheet_by", "Translated by %1$s", providerName);
        }
        if (TranslatorConfig.sameTranslationLanguage(sourceLanguage, targetLanguage)) {
            return strOrFallback(
                    "piko_newx_translation_sheet_already_in",
                    "Already in %1$s · %2$s",
                    displayLanguage(targetLanguage),
                    providerName
            );
        }
        return displayLanguage(sourceLanguage) + " → " + displayLanguage(targetLanguage) + " · " + providerName;
    }

    private static String displayLanguage(String languageTag) {
        String displayName = Locale.forLanguageTag(languageTag).getDisplayLanguage(Locale.getDefault());
        return displayName == null || displayName.isEmpty() ? languageTag : displayName;
    }

    private static void showSheet(
            Activity activity,
            String text,
            List<String> pollChoices,
            String postId,
            String sourceLanguage
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        TranslationProvider provider = TranslatorConfig.shared().selected();
        String providerName = provider.displayName();
        String target = resolveTargetLanguage();
        String originalDisplay = formatSheetContent(text, pollChoices);

        TrayView sheet = new TrayView(activity);
        sheet.setTitle(strOrFallback("piko_newx_translation_sheet_title", "Translation"));

        // The original text stays visible until the provider answers.
        TextView body = SettingsUi.titleText(activity);
        body.setText(originalDisplay);
        body.setTextIsSelectable(true);
        // Align with the tray header's 24dp inset.
        int inset = PikoTheme.dpToPx(activity, 24f);
        body.setPadding(inset, PikoTheme.dpToPx(activity, 12f), inset, 0);
        // Measure selectable text at its full content height rather than letting it
        // consume the ScrollView's viewport hint and scroll internally.
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(body, new LinearLayout.LayoutParams(-1, -2));
        sheet.setScrollableBodyView(content);

        // Only read and written on the UI thread.
        String[] translatedDisplay = new String[1];
        boolean[] showingOriginal = new boolean[1];

        ButtonView copy = SettingsUi.sheetButton(
                activity,
                strOrFallback("piko_newx_translation_sheet_copy", "Copy translation")
        );
        copy.setEnabled(false);
        copy.setOnClickListener(ignored -> {
            String value = showingOriginal[0] ? originalDisplay : translatedDisplay[0];
            if (value == null) return;
            ClipboardManager clipboard =
                    (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    strOrFallback("piko_newx_translation_sheet_title", "Translation"),
                    value
            ));
            Utils.showToastShort(strOrFallback("piko_newx_translation_sheet_copied", "Copied translation"));
        });
        sheet.addButton(copy);

        ButtonView toggle = new ButtonView(
                activity,
                ButtonView.ButtonStyle.TONAL,
                strOrFallback("piko_newx_translation_sheet_show_original", "Show original")
        );
        toggle.setPill(true);
        toggle.setVisibility(View.GONE);
        toggle.setOnClickListener(ignored -> {
            if (translatedDisplay[0] == null) return;
            showingOriginal[0] = !showingOriginal[0];
            if (showingOriginal[0]) {
                body.setText(originalDisplay);
                toggle.setText(strOrFallback("piko_newx_translation_sheet_show_translation", "Show translation"));
            } else {
                body.setText(translatedDisplay[0]);
                toggle.setText(strOrFallback("piko_newx_translation_sheet_show_original", "Show original"));
            }
        });
        sheet.addButton(toggle);

        ButtonView retry = new ButtonView(
                activity,
                ButtonView.ButtonStyle.TONAL,
                strOrFallback("piko_newx_translation_sheet_retry", "Retry")
        );
        retry.setPill(true);
        retry.setVisibility(View.GONE);
        sheet.addButton(retry);

        String effectiveSource = effectiveSourceHint(
                sourceLanguage,
                text,
                pollChoices,
                target,
                Collections.emptySet()
        );
        // Skip network request when the post is already in the target language.
        if (effectiveSource != null && TranslatorConfig.sameTranslationLanguage(effectiveSource, target)) {
            translatedDisplay[0] = originalDisplay;
            sheet.setSubtitle(subtitleFor(providerName, effectiveSource, target));
            copy.setEnabled(true);
            sheet.show();
            return;
        }

        Runnable startRequest = () -> {
            retry.setVisibility(View.GONE);
            toggle.setVisibility(View.GONE);
            copy.setEnabled(false);
            showingOriginal[0] = false;
            sheet.setSubtitle(strOrFallback("piko_newx_translation_sheet_translating", "Translating…"));

            MANUAL_EXECUTOR.execute(() -> {
                try {
                    PostTranslationOutput output = translateSheetContent(
                            provider,
                            postId,
                            text,
                            pollChoices,
                            effectiveSource,
                            target
                    );
                    String resolvedSource = output.detectedSource != null ? output.detectedSource : effectiveSource;
                    String formattedText = formatBilingual(output.translatedText, text, bilingualEnabled());
                    String rendered = formatSheetContent(formattedText, output.translatedPolls);
                    NewXUtils.runOnUiThread(() -> {
                        if (!sheet.isShowing()) return;
                        translatedDisplay[0] = rendered;
                        showingOriginal[0] = false;
                        body.setText(rendered);
                        sheet.setSubtitle(subtitleFor(output.providerName, resolvedSource, target));
                        copy.setEnabled(true);
                        toggle.setText(strOrFallback("piko_newx_translation_sheet_show_original", "Show original"));
                        toggle.setVisibility(View.VISIBLE);
                        retry.setVisibility(View.GONE);
                    });
                } catch (Exception exception) {
                    showTranslationFailure(sheet, retry, exception);
                }
            });
        };

        retry.setOnClickListener(ignored -> startRequest.run());
        sheet.show();
        startRequest.run();
    }

    private static PostTranslationOutput translateSheetContent(
            TranslationProvider provider,
            String postId,
            String text,
            List<String> pollChoices,
            String sourceLanguage,
            String target
    ) throws IOException {
        if (provider.supportsText()) {
            return translatePostAndPolls(provider, text, pollChoices, sourceLanguage, target);
        }
        try {
            TranslationResult postResult = TranslationCache.getOrLoadPost(provider, postId, text, target);
            List<String> translatedPolls = new ArrayList<>(pollChoices.size());
            if (!pollChoices.isEmpty()) {
                TranslationProvider google = googleProvider();
                String pollSource = postResult.sourceLanguage != null ? postResult.sourceLanguage : sourceLanguage;
                for (String choice : pollChoices) {
                    translatedPolls.add(TranslationCache.getOrLoadText(google, pollSource, target, choice).text);
                }
            }
            return new PostTranslationOutput(
                    postResult.text,
                    translatedPolls,
                    postResult.sourceLanguage,
                    provider.displayName()
            );
        } catch (IOException primaryFailure) {
            List<TranslationProvider> fallbacks = fallbackProvidersFor(provider);
            if (fallbacks.isEmpty()) throw primaryFailure;
            NewXLogger.printException(
                    () -> "Primary post translator " + provider.displayName() + " failed; falling back",
                    primaryFailure
            );
            return translatePostAndPolls(fallbacks.get(0), text, pollChoices, sourceLanguage, target);
        }
    }

    private static void showTranslationFailure(TrayView sheet, ButtonView retryButton, Exception exception) {
        NewXLogger.printException(() -> "NewX translation request failed", exception);
        NewXUtils.runOnUiThread(() -> {
            if (sheet.isShowing()) {
                sheet.setSubtitle(strOrFallback(
                        "piko_newx_translation_sheet_failed",
                        "Could not translate this post. Check your connection and try again."
                ));
                retryButton.setVisibility(View.VISIBLE);
            }
        });
    }

    static String strOrFallback(String key, String fallback, Object... args) {
        try {
            String value = args.length == 0 ? StringRef.str(key) : StringRef.str(key, args);
            if (value != null && !value.isEmpty() && !value.equals(key)) return value;
        } catch (RuntimeException ignored) {
        }
        return args.length == 0 ? fallback : String.format(Locale.getDefault(), fallback, args);
    }

    private static boolean isTranslateAction(Object action) {
        return NewXPostOptions.isAction(action, OPTION_NAME);
    }

    private static String readPostTextOrNull(Object post) {
        try {
            return readPostText(post);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    private static Object readCanonicalPostOrNull(Object post) {
        try {
            return readCanonicalPost(post);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    /** Uses the complete note body when available, otherwise the post's displayed text range. */
    static String visibleText(Object post, String text) {
        if (post == null) return text;
        try {
            String noteText = readNoteText(post);
            boolean hasNoteText = noteText != null && !noteText.trim().isEmpty();
            int start = 0;
            int end = text == null ? 0 : text.codePointCount(0, text.length());
            Object entityList;
            if (hasNoteText) {
                entityList = readNoteEntityList(post);
            } else {
                if (text == null || text.isEmpty()) return text;
                Object range = readDisplayTextRange(post);
                if (range != null) {
                    start = readRangeStart(range);
                    end = readRangeEnd(range);
                }
                entityList = readEntityList(post);
            }

            String visible = selectVisibleText(text, noteText, start, end);
            return replaceUrlEntitiesWithDisplayUrls(visible, entityList);
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Failed to read the visible NewX post text", exception);
            return text;
        }
    }

    /** Replaces t.co short URLs with their display URLs using a post's PostEntityList. */
    static String replaceUrlEntitiesWithDisplayUrls(String visible, @Nullable Object entityList) {
        if (visible == null) return null;
        if (entityList != null) {
            List<?> urls = readUrlEntities(entityList);
            if (urls != null) {
                for (Object entity : urls) {
                    String url = readUrlEntityUrl(entity);
                    String displayUrl = readUrlEntityDisplayUrl(entity);
                    if (url != null && !url.isEmpty() && displayUrl != null && !displayUrl.isEmpty()) {
                        visible = visible.replace(url, displayUrl);
                    }
                }
            }
        }
        return visible.trim();
    }

    /** Reads the effective PostEntityList for a post model (note entity list for note posts). */
    @Nullable
    static Object readOriginalEntityList(@Nullable Object post) {
        if (post == null) return null;
        try {
            String noteText = readNoteText(post);
            if (noteText != null && !noteText.trim().isEmpty()) {
                Object noteEntities = readNoteEntityList(post);
                if (noteEntities != null) return noteEntities;
            }
            return readEntityList(post);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** Uses a note's full body; ordinary posts continue to honor X's code-point display range. */
    static String selectVisibleText(String text, String noteText, int start, int end) {
        if (noteText != null && !noteText.trim().isEmpty()) return noteText.trim();
        if (text == null || text.isEmpty()) return text;

        int count = text.codePointCount(0, text.length());
        start = Math.max(0, Math.min(start, count));
        end = Math.max(start, Math.min(end, count));
        if (end > start) {
            return text.substring(text.offsetByCodePoints(0, start), text.offsetByCodePoints(0, end)).trim();
        }
        return text.trim();
    }

    private static Object readPostIdOrNull(Object post) {
        try {
            return readPostId(post);
        } catch (ClassCastException exception) {
            return null;
        }
    }

    // Replaced at patch time with a typed read of the timeline post's text getter.
    private static String readPostText(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    // Replaced at patch time with a typed read of the timeline post's id getter.
    private static Object readPostId(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    // Display-text bridges, replaced at patch time with typed post-model reads.
    private static Object readCanonicalPost(Object timelinePost) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static Object readPostModel(Object presenter) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static String readNoteText(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static Object readNoteEntityList(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static Object readDisplayTextRange(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static int readRangeStart(Object range) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static int readRangeEnd(Object range) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static Object readEntityList(Object post) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static List<?> readUrlEntities(Object entityList) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static String readUrlEntityUrl(Object entity) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static String readUrlEntityDisplayUrl(Object entity) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static String readText(Object presenter) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static String readSourceLanguage(Object presenter) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static List<String> readPollChoices(Object presenter) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static String readBindingString(Object value) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static void publishLoading(Object callback) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static void publishCompleted(
            Object callback,
            String translatedText,
            Object entityList,
            List<String> translatedPolls,
            String localizedSourceLanguage
    ) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    private static void publishError(Object callback) {
        throw new IllegalStateException("Unpatched translation bridge");
    }

    static final class ProviderTextResult {
        final TranslationResult result;
        final TranslationProvider provider;

        ProviderTextResult(TranslationResult result, TranslationProvider provider) {
            this.result = result;
            this.provider = provider;
        }
    }

    static final class ProviderBatchResult {
        final List<TranslationResult> results;
        final TranslationProvider provider;

        ProviderBatchResult(List<TranslationResult> results, TranslationProvider provider) {
            this.results = results;
            this.provider = provider;
        }
    }

    static final class PostTranslationOutput {
        final String translatedText;
        final List<String> translatedPolls;
        final String detectedSource;
        final String providerName;

        PostTranslationOutput(
                String translatedText,
                List<String> translatedPolls,
                String detectedSource,
                String providerName
        ) {
            this.translatedText = translatedText;
            this.translatedPolls = translatedPolls;
            this.detectedSource = detectedSource;
            this.providerName = providerName;
        }
    }

    private static final class AvailableMeta {
        final String providerName;
        @Nullable
        final String detectedSource;

        AvailableMeta(String providerName, @Nullable String detectedSource) {
            this.providerName = providerName;
            this.detectedSource = detectedSource;
        }
    }

    private static final class FailedEntry {
        final long failedAtMs;

        FailedEntry(long failedAtMs) {
            this.failedAtMs = failedAtMs;
        }
    }

    private static final class IdentityWeakRef extends WeakReference<Object> {
        private final int identityHash;

        IdentityWeakRef(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.identityHash = System.identityHashCode(referent);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof IdentityWeakRef ref)) return false;
            Object mine = get();
            return mine != null && mine == ref.get();
        }

        @Override
        public int hashCode() {
            return identityHash;
        }
    }

    private static final class TimelineTask implements Runnable {
        private final String stateKey;
        private final Runnable delegate;

        TimelineTask(String stateKey, Runnable delegate) {
            this.stateKey = stateKey;
            this.delegate = delegate;
        }

        void onDropped() {
            TIMELINE_IN_FLIGHT.remove(stateKey);
        }

        @Override
        public void run() {
            delegate.run();
        }
    }

    private static final class BoundedLifoBlockingQueue extends LinkedBlockingDeque<Runnable> {
        private static final long serialVersionUID = 1L;

        BoundedLifoBlockingQueue(int capacity) {
            super(capacity);
        }

        @Override
        public boolean offer(Runnable runnable) {
            for (int attempts = 0; attempts < 8; attempts++) {
                if (offerFirst(runnable)) return true;
                Runnable dropped = pollLast();
                if (dropped instanceof TimelineTask task) {
                    task.onDropped();
                }
            }
            return offerFirst(runnable);
        }
    }

    private static final class TranslationThreadFactory implements ThreadFactory {
        private final String prefix;
        private final AtomicLong nextId = new AtomicLong();

        TranslationThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, prefix + nextId.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
