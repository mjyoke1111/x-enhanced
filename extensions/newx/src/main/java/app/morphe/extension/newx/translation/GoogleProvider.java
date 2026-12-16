package app.morphe.extension.newx.translation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GoogleProvider implements TranslationProvider {
    private static final String TRANSLATE_ENDPOINT =
            "https://translate.googleapis.com/translate_a/single";
    // Same request headers as the legacy Twitter GTranslate provider.
    private static final String USER_AGENT =
            "Mozilla/5.0 (X11; Ubuntu; Linux i686; rv:56.0) Gecko/20100101 Firefox/56.0";
    private static final String ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final int MAX_TRANSLATION_CHUNK_CODE_POINTS = 1_500;
    private static final int MAX_INDIVIDUAL_REPAIRS = 6;
    private static final Pattern NON_CONTENT_TOKENS =
            Pattern.compile("https?://\\S+|@[A-Za-z0-9_]+");
    private static final Pattern NUMBERED_LIST_PREFIX =
            Pattern.compile("^(?:\\d{1,3}(?:[.)\\uFF09:]\\s+|[\\u3001)）]\\s*)|[(\\uFF08\\[]\\d{1,3}[)\\uFF09\\]]\\s*)");
    private static final Pattern PARAGRAPH_SPLIT =
            Pattern.compile("\\r?\\n[ \\t\\r]*\\n+");
    private static final Pattern LINE_SPLIT =
            Pattern.compile("\\r?\\n");

    @FunctionalInterface
    interface RequestExecutor {
        String postForm(String url, Map<String, String> headers, Map<String, String> form) throws IOException;
    }

    private final RequestExecutor requestExecutor;

    public GoogleProvider() {
        this(TranslationHttp::postForm);
    }

    GoogleProvider(RequestExecutor requestExecutor) {
        this.requestExecutor = requestExecutor;
    }

    @Override
    public String id() {
        return TranslatorConfig.GOOGLE_ID;
    }

    @Override
    public String displayName() {
        return "Google";
    }

    @Override
    public boolean supportsText() {
        return true;
    }

    @Override
    public TranslationResult translateText(
            String text,
            String sourceHint,
            String targetLanguage
    ) throws IOException {
        if (googleTarget(targetLanguage).isEmpty()) {
            throw new IOException("Unsupported Google target language: " + targetLanguage);
        }
        SegmentedText segmented = splitIntoChunks(text);
        StringBuilder translated = new StringBuilder();
        String detectedSource = null;
        translated.append(segmented.prefix);
        for (TranslationChunk chunk : segmented.chunks) {
            if (chunk.text.trim().isEmpty()) {
                translated.append(chunk.text).append(chunk.separator);
                continue;
            }
            TranslationResult result = translateChunk(chunk.text, targetLanguage, sourceHint);
            translated.append(result.text);
            translated.append(chunk.separator);
            if (detectedSource == null && result.sourceLanguage != null) {
                detectedSource = result.sourceLanguage;
            }
        }
        translated.append(segmented.suffix);
        return new TranslationResult(translated.toString(), detectedSource);
    }

    @Override
    public TranslationResult translatePost(String postId, String postText, String targetLanguage) throws IOException {
        return translateText(postText, null, targetLanguage);
    }

    private TranslationResult translateChunk(
            String text,
            String targetLanguage,
            String sourceLanguageHint
    ) throws IOException {
        String sourceLanguage = googleSource(sourceLanguageHint);
        ParsedResponse parsed = requestChunkDetailed(text, targetLanguage, sourceLanguage);
        return repairMissedLines(text, parsed, targetLanguage, sourceLanguageHint);
    }

    static String googleLanguage(String languageTag) {
        if (languageTag == null) return "";
        String trimmed = languageTag.trim();
        if (trimmed.isEmpty()) return "";
        if ("auto".equalsIgnoreCase(trimmed)) return "auto";
        String primary = TranslatorConfig.primaryLanguage(trimmed);
        if (primary.isEmpty()) return "";
        Locale locale = Locale.forLanguageTag(trimmed.replace('_', '-'));
        String country = locale.getCountry();
        String script = locale.getScript();
        if ("zh".equals(primary)) {
            boolean traditional = "Hant".equalsIgnoreCase(script)
                    || (script.isEmpty() && ("TW".equalsIgnoreCase(country)
                    || "HK".equalsIgnoreCase(country)
                    || "MO".equalsIgnoreCase(country)));
            return traditional ? "zh-TW" : "zh-CN";
        }
        if ("nb".equals(primary) || "nn".equals(primary)) {
            return "no";
        }
        if ("fil".equals(primary)) {
            return "tl";
        }
        return primary;
    }

    static String googleSource(String sourceHint) {
        if (sourceHint == null || sourceHint.trim().isEmpty()) return "auto";
        String mapped = googleLanguage(sourceHint);
        return mapped.isEmpty() ? "auto" : mapped;
    }

    static String googleTarget(String targetLanguage) {
        String mapped = googleLanguage(targetLanguage);
        if (mapped.isEmpty() || "auto".equals(mapped)) {
            return targetLanguage == null ? "" : targetLanguage.trim();
        }
        return mapped;
    }

    static String buildEndpointUrl(String sourceLanguage, String targetLanguage) throws IOException {
        String normalizedSource = googleSource(sourceLanguage);
        String normalizedTarget = googleTarget(targetLanguage);
        String encodedTarget = URLEncoder.encode(normalizedTarget, StandardCharsets.UTF_8.name());
        String encodedSource = URLEncoder.encode(normalizedSource, StandardCharsets.UTF_8.name());
        return TRANSLATE_ENDPOINT
                + "?client=gtx&sl=" + encodedSource
                + "&tl=" + encodedTarget
                + "&dj=1&dt=t";
    }

    private ParsedResponse requestChunkDetailed(
            String text,
            String targetLanguage,
            String sourceLanguage
    ) throws IOException {
        String url = buildEndpointUrl(sourceLanguage, targetLanguage);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", USER_AGENT);
        headers.put("Accept", ACCEPT);
        String response = requestExecutor.postForm(
                url,
                headers,
                Collections.singletonMap("q", text)
        );
        return parseResponseDetailed(response);
    }

    static TranslationResult parseResponse(String response) throws IOException {
        ParsedResponse parsed = parseResponseDetailed(response);
        return new TranslationResult(parsed.joinedTranslation(), parsed.sourceLanguage);
    }

    static ParsedResponse parseResponseDetailed(String response) throws IOException {
        try {
            JSONObject json = new JSONObject(response);
            JSONArray sentences = json.optJSONArray("sentences");
            if (sentences == null) throw new IOException("Google Translate response has no sentences");

            List<SentenceSegment> segments = new ArrayList<>(sentences.length());
            int translatedLength = 0;
            for (int index = 0; index < sentences.length(); index++) {
                JSONObject sentence = sentences.optJSONObject(index);
                if (sentence == null) continue;
                String trans = TranslationHttp.optNonNullString(sentence, "trans", "");
                if (trans.isEmpty()) continue;
                String orig = TranslationHttp.optNonNullString(sentence, "orig", "");
                boolean untranslatable = sentence.optBoolean("has_untranslatable_chunk", false);
                segments.add(new SentenceSegment(orig, trans, untranslatable));
                translatedLength += trans.length();
            }
            if (translatedLength == 0) throw new IOException("Google Translate returned empty text");

            String source = TranslationHttp.optNonNullString(json, "src");
            return new ParsedResponse(segments, TranslatorConfig.normalizeLanguage(source));
        } catch (IOException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IOException("Malformed Google Translate response", exception);
        }
    }

    /**
     * Google's `gtx` endpoint occasionally drops translation on bulleted, emoji-prefixed, or
     * mixed-script lines (`trans == orig`, often flagged `has_untranslatable_chunk`) even while
     * translating surrounding paragraphs. Detects verbatim untranslated lines, strips leading
     * bullet/emoji markers, and repairs them in one batched call (plus bounded per-line fallback).
     */
    private TranslationResult repairMissedLines(
            String chunkText,
            ParsedResponse parsed,
            String targetLanguage,
            String sourceLanguageHint
    ) {
        String detectedSource = parsed.sourceLanguage;
        boolean targetMatchesDetected = detectedSource != null
                && TranslatorConfig.sameTranslationLanguage(detectedSource, targetLanguage);
        if (targetMatchesDetected
                && !LanguageDetector.shouldAutoTranslateText(chunkText, targetLanguage, Collections.emptySet())) {
            return new TranslationResult(parsed.joinedTranslation(), detectedSource);
        }

        boolean anyTranslated = false;
        for (SentenceSegment segment : parsed.segments) {
            if (!segment.orig.isEmpty() && !segment.orig.trim().equals(segment.trans.trim())) {
                anyTranslated = true;
                break;
            }
        }

        List<String> pieces = new ArrayList<>();
        List<MissedLine> missed = new ArrayList<>();
        for (SentenceSegment segment : parsed.segments) {
            if (segment.orig.isEmpty()) {
                pieces.add(segment.trans);
                continue;
            }
            boolean verbatimSegment = segment.orig.trim().equals(segment.trans.trim());
            if (!verbatimSegment) {
                if (segment.orig.indexOf('\n') < 0 || segment.trans.indexOf('\n') < 0) {
                    pieces.add(segment.trans);
                    continue;
                }
                Set<String> origLines = new HashSet<>();
                for (String origLine : splitPreservingLines(segment.orig)) {
                    String trimmed = origLine.trim();
                    if (!trimmed.isEmpty()) origLines.add(trimmed);
                }
                for (String line : splitPreservingLines(segment.trans)) {
                    int pieceIndex = pieces.size();
                    pieces.add(line);
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty() && origLines.contains(trimmed)) {
                        maybeQueueMissedLine(
                                pieceIndex,
                                line,
                                segment.hasUntranslatableChunk,
                                true,
                                targetLanguage,
                                missed
                        );
                    }
                }
                continue;
            }

            for (String line : splitPreservingLines(segment.trans)) {
                int pieceIndex = pieces.size();
                pieces.add(line);
                maybeQueueMissedLine(
                        pieceIndex,
                        line,
                        segment.hasUntranslatableChunk,
                        anyTranslated,
                        targetLanguage,
                        missed
                );
            }
        }

        if (missed.isEmpty()) {
            return new TranslationResult(parsed.joinedTranslation(), detectedSource);
        }

        StringBuilder sampleCores = new StringBuilder();
        for (MissedLine item : missed) {
            if (sampleCores.length() > 0) sampleCores.append('\n');
            sampleCores.append(item.affixes.core);
        }
        String repairSource = chooseRepairSource(
                detectedSource,
                sourceLanguageHint,
                targetLanguage,
                sampleCores.toString()
        );

        String[] repaired = new String[missed.size()];
        if (missed.size() > 1) {
            StringBuilder batchBuilder = new StringBuilder();
            for (int index = 0; index < missed.size(); index++) {
                if (index > 0) batchBuilder.append("\n\n");
                batchBuilder.append(missed.get(index).affixes.core);
            }
            try {
                ParsedResponse batchResponse = requestChunkDetailed(
                        batchBuilder.toString(),
                        targetLanguage,
                        repairSource
                );
                if (detectedSource == null && batchResponse.sourceLanguage != null) {
                    detectedSource = batchResponse.sourceLanguage;
                }
                List<String> parts = splitBatchRepairParts(batchResponse.joinedTranslation(), missed.size());
                if (parts != null) {
                    for (int index = 0; index < missed.size(); index++) {
                        String candidate = parts.get(index).trim();
                        MissedLine item = missed.get(index);
                        if (isAcceptedRepair(candidate, item.affixes.core, targetLanguage)) {
                            repaired[index] = candidate;
                        }
                    }
                }
            } catch (IOException ignored) {
                // Keep initial translation and fall through only if single-line repair is warranted.
                if (ignored instanceof TranslationHttp.HttpStatusException
                        && ((TranslationHttp.HttpStatusException) ignored).statusCode == 429) {
                    return new TranslationResult(parsed.joinedTranslation(), detectedSource);
                }
            }
        }

        int individualAttempts = 0;
        for (int index = 0; index < missed.size() && individualAttempts < MAX_INDIVIDUAL_REPAIRS; index++) {
            if (repaired[index] != null) continue;
            individualAttempts++;
            MissedLine item = missed.get(index);
            try {
                ParsedResponse single = requestChunkDetailed(item.affixes.core, targetLanguage, repairSource);
                if (detectedSource == null && single.sourceLanguage != null) {
                    detectedSource = single.sourceLanguage;
                }
                String candidate = single.joinedTranslation().trim();
                if (!candidate.isEmpty() && !candidate.equalsIgnoreCase(item.affixes.core)) {
                    repaired[index] = candidate;
                }
            } catch (IOException exception) {
                // Stop retrying further lines on rate limits or transient network failure so partial
                // progress and already-translated paragraphs are preserved.
                break;
            }
        }

        for (int index = 0; index < missed.size(); index++) {
            if (repaired[index] == null) continue;
            MissedLine item = missed.get(index);
            pieces.set(item.pieceIndex, item.affixes.prefix + repaired[index] + item.affixes.suffix);
        }

        StringBuilder rebuilt = new StringBuilder();
        for (String piece : pieces) {
            rebuilt.append(piece);
        }
        return new TranslationResult(rebuilt.toString(), detectedSource);
    }

    private static void maybeQueueMissedLine(
            int pieceIndex,
            String line,
            boolean hasUntranslatableChunk,
            boolean anyTranslatedInChunk,
            String targetLanguage,
            List<MissedLine> missed
    ) {
        LineAffixes affixes = peelLineAffixes(line);
        if (affixes.core.isEmpty()) return;
        if (needsLineRepair(affixes.core, targetLanguage, hasUntranslatableChunk, anyTranslatedInChunk)) {
            missed.add(new MissedLine(pieceIndex, affixes));
        }
    }

    private static boolean isAcceptedRepair(String candidate, String originalCore, String targetLanguage) {
        if (candidate == null || candidate.isEmpty()) return false;
        if (candidate.equalsIgnoreCase(originalCore)) return false;
        return !containsUntranslatedForeignScript(candidate, targetLanguage);
    }

    private static String chooseRepairSource(
            String detectedSource,
            String sourceLanguageHint,
            String targetLanguage,
            String missedText
    ) {
        if (isUsableRepairSource(detectedSource, targetLanguage, missedText)) {
            return googleSource(detectedSource);
        }
        if (isUsableRepairSource(sourceLanguageHint, targetLanguage, missedText)) {
            return googleSource(sourceLanguageHint);
        }
        return "auto";
    }

    private static boolean isUsableRepairSource(
            String candidate,
            String targetLanguage,
            String missedText
    ) {
        if (candidate == null || candidate.trim().isEmpty()) return false;
        if ("auto".equalsIgnoreCase(candidate.trim())) return false;
        if (TranslatorConfig.sameTranslationLanguage(candidate, targetLanguage)) return false;
        return !LanguageDetector.conflictsWithTextScript(candidate, missedText);
    }

    private static List<String> splitBatchRepairParts(String batchResponse, int expectedCount) {
        if (batchResponse == null || batchResponse.trim().isEmpty()) return null;
        String[] paragraphParts = PARAGRAPH_SPLIT.split(batchResponse.trim(), -1);
        if (paragraphParts.length == expectedCount) {
            List<String> list = new ArrayList<>(expectedCount);
            Collections.addAll(list, paragraphParts);
            return list;
        }
        String[] rawLines = LINE_SPLIT.split(batchResponse.trim(), -1);
        List<String> nonBlank = new ArrayList<>(rawLines.length);
        for (String line : rawLines) {
            if (!line.trim().isEmpty()) nonBlank.add(line);
        }
        return nonBlank.size() == expectedCount ? nonBlank : null;
    }

    static boolean needsLineRepair(
            String core,
            String targetLanguage,
            boolean hasUntranslatableChunk,
            boolean anyTranslatedInChunk
    ) {
        if (core == null || core.trim().isEmpty()) return false;
        if (containsUntranslatedForeignScript(core, targetLanguage)) return true;
        if (LanguageDetector.shouldAutoTranslateText(core, targetLanguage, Collections.emptySet())) return true;
        return hasUntranslatableChunk && anyTranslatedInChunk && countTranslatableLetters(core) >= 2;
    }

    static boolean containsUntranslatedForeignScript(String text, String targetLanguage) {
        if (text == null || text.trim().isEmpty() || targetLanguage == null) return false;
        Set<Character.UnicodeScript> targetScripts = TranslatorConfig.scriptsForLanguage(targetLanguage);
        if (targetScripts == null || targetScripts.isEmpty()) return false;
        String cleaned = NON_CONTENT_TOKENS.matcher(text).replaceAll(" ");
        int compactForeign = 0;
        int otherForeign = 0;
        for (int index = 0; index < cleaned.length(); ) {
            int codePoint = cleaned.codePointAt(index);
            index += Character.charCount(codePoint);
            if (!Character.isLetter(codePoint)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.COMMON
                    || script == Character.UnicodeScript.INHERITED
                    || script == Character.UnicodeScript.UNKNOWN) {
                continue;
            }
            if (!targetScripts.contains(script)) {
                if (isCompactScript(script)) {
                    compactForeign++;
                } else {
                    otherForeign++;
                }
            }
        }
        return compactForeign >= 1 || otherForeign >= 2;
    }

    private static boolean isCompactScript(Character.UnicodeScript script) {
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL
                || script == Character.UnicodeScript.THAI
                || script == Character.UnicodeScript.LAO
                || script == Character.UnicodeScript.KHMER
                || script == Character.UnicodeScript.MYANMAR
                || script == Character.UnicodeScript.TIBETAN;
    }

    private static int countTranslatableLetters(String text) {
        String cleaned = NON_CONTENT_TOKENS.matcher(text).replaceAll(" ");
        int letters = 0;
        for (int index = 0; index < cleaned.length(); ) {
            int codePoint = cleaned.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isLetter(codePoint)) letters++;
        }
        return letters;
    }

    static List<String> splitPreservingLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int length = text.length();
        for (int index = 0; index < length; index++) {
            if (text.charAt(index) == '\n') {
                lines.add(text.substring(start, index + 1));
                start = index + 1;
            }
        }
        if (start < length) {
            lines.add(text.substring(start));
        }
        return lines;
    }

    static LineAffixes peelLineAffixes(String line) {
        int end = line.length();
        while (end > 0) {
            int codePoint = line.codePointBefore(end);
            if (!Character.isWhitespace(codePoint)) break;
            end -= Character.charCount(codePoint);
        }

        int start = 0;
        while (start < end) {
            int previousStart = start;
            int codePoint = line.codePointAt(start);
            int charCount = Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                start += charCount;
                continue;
            }
            int keycapEnd = consumeKeycapSequence(line, start, end);
            if (keycapEnd > start) {
                start = keycapEnd;
                continue;
            }
            if (isDecorationBulletCodePoint(codePoint)) {
                start += charCount;
                continue;
            }
            if ((codePoint == '-' || codePoint == '*' || codePoint == '+' || codePoint == '>')
                    && start + charCount < end
                    && Character.isWhitespace(line.codePointAt(start + charCount))) {
                start += charCount;
                continue;
            }
            Matcher numbered = NUMBERED_LIST_PREFIX.matcher(line.substring(start, end));
            if (numbered.find()) {
                start += numbered.end();
                continue;
            }
            if (start == previousStart) break;
        }
        return new LineAffixes(
                line.substring(0, start),
                line.substring(start, end),
                line.substring(end)
        );
    }

    private static int consumeKeycapSequence(String text, int start, int end) {
        int cp = text.codePointAt(start);
        if (!((cp >= '0' && cp <= '9') || cp == '#' || cp == '*')) return start;
        int next = start + Character.charCount(cp);
        if (next < end && text.codePointAt(next) == 0xFE0F) {
            next += Character.charCount(0xFE0F);
        }
        if (next < end && text.codePointAt(next) == 0x20E3) {
            return next + Character.charCount(0x20E3);
        }
        return start;
    }

    private static boolean isDecorationBulletCodePoint(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.OTHER_SYMBOL
                || type == Character.OTHER_NUMBER
                || type == Character.FORMAT
                || type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || codePoint == '\u2022'
                || codePoint == '\u00B7'
                || codePoint == '\u2023'
                || codePoint == '\u2192'
                || codePoint == '\u21D2';
    }

    static List<String> splitChunkTextsForTest(String text) {
        SegmentedText segmented = splitIntoChunks(text);
        List<String> result = new ArrayList<>(segmented.chunks.size());
        for (TranslationChunk chunk : segmented.chunks) {
            result.add(chunk.text);
        }
        return result;
    }

    private static SegmentedText splitIntoChunks(String text) {
        int contentStart = 0;
        while (contentStart < text.length()) {
            int codePoint = text.codePointAt(contentStart);
            if (!Character.isWhitespace(codePoint)) break;
            contentStart += Character.charCount(codePoint);
        }

        int contentEnd = text.length();
        while (contentEnd > contentStart) {
            int codePoint = text.codePointBefore(contentEnd);
            if (!Character.isWhitespace(codePoint)) break;
            contentEnd -= Character.charCount(codePoint);
        }

        String prefix = text.substring(0, contentStart);
        String suffix = text.substring(contentEnd);
        List<TranslationChunk> chunks = new ArrayList<>();
        int start = contentStart;
        while (start < contentEnd) {
            int remainingCodePoints = text.codePointCount(start, contentEnd);
            if (remainingCodePoints <= MAX_TRANSLATION_CHUNK_CODE_POINTS) {
                chunks.add(new TranslationChunk(text.substring(start, contentEnd), ""));
                break;
            }

            int limit = text.offsetByCodePoints(start, MAX_TRANSLATION_CHUNK_CODE_POINTS);
            if (limit > contentEnd) limit = contentEnd;
            int split = findSentenceBoundary(text, start, limit);
            if (split <= start) split = findWhitespaceBoundary(text, start, limit);
            if (split <= start) split = limit;

            int separatorEnd = split;
            while (separatorEnd < contentEnd && Character.isWhitespace(text.charAt(separatorEnd))) {
                separatorEnd++;
            }
            chunks.add(new TranslationChunk(
                    text.substring(start, split),
                    text.substring(split, separatorEnd)
            ));
            start = separatorEnd;
        }
        return new SegmentedText(prefix, chunks, suffix);
    }

    static int findSentenceBoundary(String text, int start, int limit) {
        for (int index = limit - 1; index > start; index--) {
            char character = text.charAt(index);
            if (character == '\u3002' || character == '\uFF01' || character == '\uFF1F') {
                return index + 1;
            }
            if (character == '\n') {
                return index;
            }
            if ((character == '.' || character == '!' || character == '?') &&
                    index + 1 < text.length() && Character.isWhitespace(text.charAt(index + 1))) {
                return index + 1;
            }
        }
        return -1;
    }

    private static int findWhitespaceBoundary(String text, int start, int limit) {
        for (int index = limit - 1; index > start; index--) {
            if (Character.isWhitespace(text.charAt(index))) return index;
        }
        return -1;
    }

    static final class SentenceSegment {
        final String orig;
        final String trans;
        final boolean hasUntranslatableChunk;

        SentenceSegment(String orig, String trans, boolean hasUntranslatableChunk) {
            this.orig = orig;
            this.trans = trans;
            this.hasUntranslatableChunk = hasUntranslatableChunk;
        }
    }

    static final class ParsedResponse {
        final List<SentenceSegment> segments;
        final String sourceLanguage;

        ParsedResponse(List<SentenceSegment> segments, String sourceLanguage) {
            this.segments = segments;
            this.sourceLanguage = sourceLanguage;
        }

        String joinedTranslation() {
            StringBuilder builder = new StringBuilder();
            for (SentenceSegment segment : segments) {
                builder.append(segment.trans);
            }
            return builder.toString();
        }
    }

    static final class LineAffixes {
        final String prefix;
        final String core;
        final String suffix;

        LineAffixes(String prefix, String core, String suffix) {
            this.prefix = prefix;
            this.core = core;
            this.suffix = suffix;
        }
    }

    private static final class MissedLine {
        final int pieceIndex;
        final LineAffixes affixes;

        MissedLine(int pieceIndex, LineAffixes affixes) {
            this.pieceIndex = pieceIndex;
            this.affixes = affixes;
        }
    }

    private static final class SegmentedText {
        final String prefix;
        final List<TranslationChunk> chunks;
        final String suffix;

        SegmentedText(String prefix, List<TranslationChunk> chunks, String suffix) {
            this.prefix = prefix;
            this.chunks = chunks;
            this.suffix = suffix;
        }
    }

    private static final class TranslationChunk {
        final String text;
        final String separator;

        TranslationChunk(String text, String separator) {
            this.text = text;
            this.separator = separator;
        }
    }
}
