package com.remindbot.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DuckDuckGo HTML 검색 + 이미지 썸네일 + 외부 AI 없이 스니펫에서 4문장 요약을 만드는 기능.
 * (bot.py 의 웹 검색 파트를 그대로 옮겼습니다.)
 */
public final class WebSearchService {
    public static final String DDG_HTML_SEARCH_URL = "https://html.duckduckgo.com/html/";
    private static final String DDG_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    public static final int WEB_SEARCH_MAX_RESULTS = 3;
    private static final int WEB_SEARCH_TITLE_MAX_CHARS = 70;
    private static final int WEB_SEARCH_SNIPPET_MAX_CHARS = 120;
    public static final String WEB_SEARCH_RESULTS_FIELD_NAME = "웹 검색 결과";

    private static final String DDG_IMAGE_PAGE_URL = "https://duckduckgo.com/";
    private static final String DDG_IMAGE_API_URL = "https://duckduckgo.com/i.js";
    private static final String DDG_IMAGE_REFERER = "https://duckduckgo.com/";
    private static final int DDG_IMAGE_CANDIDATE_LIMIT = 5;
    private static final Pattern DDG_VQD_RE = Pattern.compile("vqd=[\"']?([0-9-]+)[\"']?");

    private static final int WEB_SUMMARY_MAX_SENTENCES = 4;
    private static final int WEB_SUMMARY_MAX_SOURCE_RESULTS = 5;
    private static final int WEB_SUMMARY_MIN_SENTENCE_CHARS = 12;
    private static final int WEB_SUMMARY_FALLBACK_MAX_CHARS = 160;

    private static final String[] WEB_EDIT_MARKERS = {"[편집]", "(편집)", "[편집하기]", "(편집하기)"};

    private static final Pattern WEB_SECTION_NUMBER_RE = Pattern.compile("^\\s*\\d+(?:\\.\\d+)+\\.?\\s*");
    private static final Pattern WEB_ELLIPSIS_RE = Pattern.compile("(?:\\.{2,}|…+|⋯+)");
    private static final Pattern WEB_NOISE_PHRASE_RE =
            Pattern.compile("(?:자세히\\s*보기|더\\s*보기|자세한\\s+내용은)");
    private static final Pattern WEB_SENTENCE_SPLIT_RE =
            Pattern.compile("(?<=[.!?])(?:\\s+|(?=[가-힣A-Za-z]))");
    private static final Pattern WEB_SENTENCE_END_RE = Pattern.compile("[.!?]$");
    private static final Pattern WEB_HANGUL_RE = Pattern.compile("[가-힣]");
    private static final Pattern WEB_LETTER_RE = Pattern.compile("[가-힣A-Za-z]");
    private static final Pattern WEB_QUERY_SPLIT_RE = Pattern.compile("[^0-9A-Za-z가-힣]+");
    private static final Pattern WEB_NORM_RE = Pattern.compile("[^0-9A-Za-z가-힣]+");
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");

    private static final Map<String, String> DDG_HEADERS = new LinkedHashMap<>();

    static {
        DDG_HEADERS.put("User-Agent", DDG_USER_AGENT);
        DDG_HEADERS.put("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.6");
    }

    public record WebSearchResult(String title, String url, String snippet) {}

    public static boolean isAdHref(String href) {
        if (href == null) {
            return false;
        }
        String raw = org.jsoup.parser.Parser.unescapeEntities(href.strip(), false).toLowerCase(Locale.ROOT);
        return raw.contains("duckduckgo.com/y.js") || raw.contains("ad_provider=");
    }

    /** DDG 결과 링크(`//duckduckgo.com/l/?uddg=...`)에서 실제 대상 URL을 꺼낸다. */
    public static String unwrapDuckDuckGoUrl(String href) {
        if (href == null) {
            return "";
        }
        String raw = org.jsoup.parser.Parser.unescapeEntities(href.strip(), false);
        if (raw.isEmpty()) {
            return "";
        }
        String normalized = raw.startsWith("//") ? "https:" + raw : raw;
        try {
            URI parsed = URI.create(normalized);
            String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
            String path = parsed.getPath() == null ? "" : parsed.getPath();
            if (host.endsWith("duckduckgo.com") && path.startsWith("/l/")) {
                String query = parsed.getRawQuery() == null ? "" : parsed.getRawQuery();
                String target = "";
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0 && pair.substring(0, eq).equals("uddg")) {
                        target = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8).strip();
                        break;
                    }
                }
                if (target.isEmpty()) {
                    return "";
                }
                normalized = target;
                parsed = URI.create(normalized);
            }
            String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
            if ((!scheme.equals("http") && !scheme.equals("https")) || parsed.getHost() == null) {
                return "";
            }
            return normalized;
        } catch (Exception e) {
            return "";
        }
    }

    /** 검색 결과 HTML 조각에서 태그를 지우고 엔티티를 풀어 한 줄로 다듬는다. */
    public static String cleanWebSearchText(String text) {
        if (text == null) {
            return "";
        }
        String withoutTags = Jsoup.parse(text).text();
        return SPACE_RE.matcher(withoutTags).replaceAll(" ").strip();
    }

    public static List<WebSearchResult> parseDuckDuckGoHtml(String htmlText, int limit) {
        List<WebSearchResult> results = new ArrayList<>();
        if (htmlText == null || htmlText.isEmpty() || limit <= 0) {
            return results;
        }
        Document doc = Jsoup.parse(htmlText);
        for (Element container : doc.select("div.result")) {
            if (container.hasClass("result--ad") || container.hasClass("results_links_deep result--ad")) {
                continue;
            }
            Element anchor = container.selectFirst("a.result__a");
            if (anchor == null) {
                continue;
            }
            String href = anchor.attr("href");
            if (isAdHref(href)) {
                continue;
            }
            String title = cleanWebSearchText(anchor.text());
            String targetUrl = unwrapDuckDuckGoUrl(href);
            if (title.isEmpty() || targetUrl.isEmpty()) {
                continue;
            }
            Element snippetEl = container.selectFirst(".result__snippet");
            String snippet = snippetEl == null ? "" : cleanWebSearchText(snippetEl.text());
            results.add(new WebSearchResult(title, targetUrl, snippet));
            if (results.size() >= limit) {
                break;
            }
        }
        return results;
    }

    /** DuckDuckGo HTML 에서 웹 검색 결과를 가져온다. 실패·시간 초과는 조용히 빈 목록. */
    public List<WebSearchResult> fetchWebSearchResults(String query, int limit, long timeoutSeconds) {
        String cleaned = query == null ? "" : query.strip();
        if (cleaned.isEmpty() || limit <= 0) {
            return List.of();
        }
        String url = WikiService.buildDuckDuckGoSearchUrl(cleaned);
        try {
            Http.Response response = Http.get(url, DDG_HEADERS, timeoutSeconds);
            if (response.status() != 200) {
                return List.of();
            }
            return parseDuckDuckGoHtml(response.body(), limit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public static String buildDuckDuckGoVqdUrl(String query) {
        return DDG_IMAGE_PAGE_URL + "?q=" + Http.quotePlus(query == null ? "" : query.strip());
    }

    public static String buildDuckDuckGoImageApiUrl(String query, String vqd) {
        String cleaned = query == null ? "" : query.strip();
        String token = vqd == null ? "" : vqd.strip();
        return DDG_IMAGE_API_URL + "?l=kr-kr&o=json&q=" + Http.quotePlus(cleaned)
                + "&vqd=" + Http.quote(token) + "&p=1";
    }

    public static String extractDdgVqd(String htmlText) {
        if (htmlText == null || htmlText.isEmpty()) {
            return null;
        }
        Matcher matcher = DDG_VQD_RE.matcher(htmlText);
        if (!matcher.find()) {
            return null;
        }
        String token = matcher.group(1).strip();
        return token.isEmpty() ? null : token;
    }

    public static boolean isValidImageThumbnailUrl(String url, boolean requireHttps) {
        if (url == null) {
            return false;
        }
        String candidate = url.strip();
        if (candidate.isEmpty() || candidate.toLowerCase(Locale.ROOT).startsWith("data:")) {
            return false;
        }
        try {
            URI parsed = URI.create(candidate);
            String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
            if (requireHttps) {
                if (!scheme.equals("https")) {
                    return false;
                }
            } else if (!scheme.equals("http") && !scheme.equals("https")) {
                return false;
            }
            if (parsed.getHost() == null || parsed.getHost().isEmpty()) {
                return false;
            }
            String path = parsed.getPath() == null ? "" : parsed.getPath().toLowerCase(Locale.ROOT);
            return !path.endsWith(".svg");
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isValidImageThumbnailUrl(String url) {
        return isValidImageThumbnailUrl(url, false);
    }

    public static String pickDdgImageUrl(JsonElement payload) {
        if (payload == null || !payload.isJsonObject()) {
            return null;
        }
        JsonArray results = Json.array(payload.getAsJsonObject(), "results");
        if (results == null) {
            return null;
        }
        String fallback = null;
        int examined = 0;
        for (JsonElement element : results) {
            if (examined >= DDG_IMAGE_CANDIDATE_LIMIT) {
                break;
            }
            examined++;
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            for (String key : new String[]{"thumbnail", "image"}) {
                if (!entry.has(key) || !entry.get(key).isJsonPrimitive()) {
                    continue;
                }
                String candidate = entry.get(key).getAsString().strip();
                if (!isValidImageThumbnailUrl(candidate, true)) {
                    continue;
                }
                if (candidate.toLowerCase(Locale.ROOT).contains("bannerpop")) {
                    if (fallback == null) {
                        fallback = candidate;
                    }
                    continue;
                }
                return candidate;
            }
        }
        return fallback;
    }

    /** DuckDuckGo 이미지 검색에서 웹 검색 결과용 대표 사진 URL을 가져온다. 실패하면 null. */
    public String fetchWebImageUrl(String query, long timeoutSeconds) {
        String cleaned = query == null ? "" : query.strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            Map<String, String> headers = new LinkedHashMap<>(DDG_HEADERS);
            headers.put("Referer", DDG_IMAGE_REFERER);
            Http.Response pageRes = Http.get(buildDuckDuckGoVqdUrl(cleaned), headers, timeoutSeconds);
            if (pageRes.status() != 200) {
                return null;
            }
            String vqd = extractDdgVqd(pageRes.body());
            if (vqd == null) {
                return null;
            }
            Map<String, String> imageHeaders = new LinkedHashMap<>(DDG_HEADERS);
            imageHeaders.put("Accept", "*/*");
            imageHeaders.put("Referer", DDG_IMAGE_REFERER);
            imageHeaders.put("Sec-Fetch-Dest", "empty");
            imageHeaders.put("Sec-Fetch-Mode", "cors");
            imageHeaders.put("Sec-Fetch-Site", "same-origin");
            imageHeaders.put("sec-ch-ua-mobile", "?1");
            imageHeaders.put("sec-ch-ua-platform", "\"Android\"");
            Http.Response imageRes = Http.get(
                    buildDuckDuckGoImageApiUrl(cleaned, vqd), imageHeaders, timeoutSeconds);
            if (imageRes.status() != 200) {
                return null;
            }
            JsonElement payload = Json.parse(imageRes.body());
            return pickDdgImageUrl(payload);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    // ----- 웹 검색 결과 요약 -----

    private static String cleanSnippetText(String text) {
        String cleaned = cleanWebSearchText(text);
        for (String marker : WEB_EDIT_MARKERS) {
            cleaned = cleaned.replace(marker, " ");
        }
        cleaned = WEB_NOISE_PHRASE_RE.matcher(cleaned).replaceAll(" ");
        cleaned = WEB_SECTION_NUMBER_RE.matcher(cleaned).replaceFirst("");
        return SPACE_RE.matcher(cleaned).replaceAll(" ").strip();
    }

    private static String stripEdges(String piece) {
        int start = 0;
        int end = piece.length();
        String edgeChars = " ·-—";
        while (start < end && edgeChars.indexOf(piece.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && edgeChars.indexOf(piece.charAt(end - 1)) >= 0) {
            end--;
        }
        return piece.substring(start, end);
    }

    private static List<String> splitWebSnippetSentences(String text) {
        String cleaned = cleanSnippetText(text);
        List<String> sentences = new ArrayList<>();
        if (cleaned.isEmpty()) {
            return sentences;
        }
        List<String> chunkTexts = new ArrayList<>();
        List<Boolean> cutAtEnd = new ArrayList<>();
        List<Boolean> startsMidWord = new ArrayList<>();

        int pos = 0;
        boolean midWordStart = false;
        Matcher matcher = WEB_ELLIPSIS_RE.matcher(cleaned);
        while (matcher.find()) {
            char before = matcher.start() > 0 ? cleaned.charAt(matcher.start() - 1) : ' ';
            char after = matcher.end() < cleaned.length() ? cleaned.charAt(matcher.end()) : ' ';
            chunkTexts.add(cleaned.substring(pos, matcher.start()));
            cutAtEnd.add(true);
            startsMidWord.add(midWordStart);
            midWordStart = Character.isLetterOrDigit(before) && Character.isLetterOrDigit(after);
            pos = matcher.end();
        }
        chunkTexts.add(cleaned.substring(pos));
        cutAtEnd.add(false);
        startsMidWord.add(midWordStart);

        for (int i = 0; i < chunkTexts.size(); i++) {
            String chunk = WEB_SECTION_NUMBER_RE.matcher(chunkTexts.get(i)).replaceFirst("").strip();
            if (chunk.isEmpty()) {
                continue;
            }
            List<String> pieces = new ArrayList<>();
            for (String piece : WEB_SENTENCE_SPLIT_RE.split(chunk)) {
                String trimmed = piece.strip();
                if (!trimmed.isEmpty()) {
                    pieces.add(trimmed);
                }
            }
            if (startsMidWord.get(i) && !pieces.isEmpty()) {
                if (!WEB_SENTENCE_END_RE.matcher(pieces.get(0)).find()) {
                    pieces.remove(0);
                }
            }
            if (cutAtEnd.get(i) && !pieces.isEmpty()
                    && !WEB_SENTENCE_END_RE.matcher(pieces.get(pieces.size() - 1)).find()) {
                pieces.remove(pieces.size() - 1);
            }
            for (String piece : pieces) {
                String candidate = stripEdges(piece.strip());
                if (candidate.length() < WEB_SUMMARY_MIN_SENTENCE_CHARS) {
                    continue;
                }
                if (!WEB_SENTENCE_END_RE.matcher(candidate).find()) {
                    continue;
                }
                if (WEB_ELLIPSIS_RE.matcher(candidate).find()) {
                    continue;
                }
                if (!WEB_LETTER_RE.matcher(candidate).find()) {
                    continue;
                }
                sentences.add(candidate);
            }
        }
        return sentences;
    }

    private static List<String> webQueryTokens(String query) {
        List<String> tokens = new ArrayList<>();
        if (query == null) {
            return tokens;
        }
        for (String raw : WEB_QUERY_SPLIT_RE.split(query)) {
            String token = raw.strip().toLowerCase(Locale.ROOT);
            if (token.length() >= 2 && !tokens.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static String normWebSentence(String text) {
        return WEB_NORM_RE.matcher(text == null ? "" : text).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static double bigramSimilarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        if (a.length() < 2 || b.length() < 2) {
            return a.equals(b) ? 1.0 : 0.0;
        }
        Map<String, Integer> bigrams = new LinkedHashMap<>();
        for (int i = 0; i < a.length() - 1; i++) {
            String g = a.substring(i, i + 2);
            bigrams.merge(g, 1, Integer::sum);
        }
        int matches = 0;
        for (int i = 0; i < b.length() - 1; i++) {
            String g = b.substring(i, i + 2);
            Integer count = bigrams.get(g);
            if (count != null && count > 0) {
                matches++;
                bigrams.put(g, count - 1);
            }
        }
        return (2.0 * matches) / ((a.length() - 1) + (b.length() - 1));
    }

    private static boolean isNearDuplicateSentence(String norm, List<String> seen) {
        if (norm.isEmpty()) {
            return true;
        }
        for (String other : seen) {
            if (norm.equals(other) || norm.contains(other) || other.contains(norm)) {
                return true;
            }
            if (Math.abs(norm.length() - other.length()) <= Math.max(4, norm.length() / 5)) {
                if (bigramSimilarity(norm, other) >= 0.85) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String trimWebSummaryFallback(String text) {
        String fallback = WEB_ELLIPSIS_RE.matcher(text == null ? "" : text).replaceAll(" ");
        fallback = WEB_SECTION_NUMBER_RE.matcher(fallback).replaceFirst("");
        fallback = SPACE_RE.matcher(fallback).replaceAll(" ");
        fallback = stripEdges(fallback.strip());
        int s = 0;
        int e = fallback.length();
        String cutChars = " ·-—,";
        while (s < e && cutChars.indexOf(fallback.charAt(s)) >= 0) {
            s++;
        }
        while (e > s && cutChars.indexOf(fallback.charAt(e - 1)) >= 0) {
            e--;
        }
        fallback = fallback.substring(s, e);
        if (!WEB_LETTER_RE.matcher(fallback).find()) {
            return "";
        }
        if (fallback.length() > WEB_SUMMARY_FALLBACK_MAX_CHARS) {
            String cut = fallback.substring(0, WEB_SUMMARY_FALLBACK_MAX_CHARS).strip();
            int space = cut.lastIndexOf(' ');
            if (space >= WEB_SUMMARY_FALLBACK_MAX_CHARS / 2) {
                cut = cut.substring(0, space);
            }
            String trimmed = cut.strip();
            while (trimmed.endsWith(",") || trimmed.endsWith(".") || trimmed.endsWith(";") || trimmed.endsWith(":")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            fallback = trimmed.strip() + "…";
        }
        return fallback;
    }

    public static String summarizeWebResults(List<WebSearchResult> results, String query, int maxSentences) {
        if (maxSentences <= 0) {
            return "";
        }
        List<String> tokens = webQueryTokens(query);
        List<String> sentences = new ArrayList<>();
        List<Boolean> koreanFlags = new ArrayList<>();
        List<Boolean> relevantFlags = new ArrayList<>();
        List<String> fallbackSnippets = new ArrayList<>();

        int sourceCount = 0;
        for (WebSearchResult item : results == null ? List.<WebSearchResult>of() : results) {
            if (sourceCount >= WEB_SUMMARY_MAX_SOURCE_RESULTS) {
                break;
            }
            sourceCount++;
            String snippet = item.snippet() == null ? "" : item.snippet();
            String cleaned = cleanSnippetText(snippet);
            if (!cleaned.isEmpty()) {
                fallbackSnippets.add(cleaned);
            }
            for (String sentence : splitWebSnippetSentences(snippet)) {
                String lowered = sentence.toLowerCase(Locale.ROOT);
                boolean relevant = false;
                for (String token : tokens) {
                    if (lowered.contains(token)) {
                        relevant = true;
                        break;
                    }
                }
                boolean isKorean = WEB_HANGUL_RE.matcher(sentence).find();
                sentences.add(sentence);
                koreanFlags.add(isKorean);
                relevantFlags.add(relevant);
            }
        }

        if (sentences.isEmpty()) {
            for (String cleaned : fallbackSnippets) {
                String fallback = trimWebSummaryFallback(cleaned);
                if (!fallback.isEmpty()) {
                    return fallback;
                }
            }
            return "";
        }

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < sentences.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator
                .comparingInt((Integer i) -> koreanFlags.get(i) ? 0 : 1)
                .thenComparingInt(i -> relevantFlags.get(i) ? 0 : 1)
                .thenComparingInt(i -> i));

        List<String> picked = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Integer index : order) {
            String sentence = sentences.get(index);
            String norm = normWebSentence(sentence);
            if (isNearDuplicateSentence(norm, seen)) {
                continue;
            }
            seen.add(norm);
            picked.add(sentence);
            if (picked.size() >= maxSentences) {
                break;
            }
        }
        return String.join(" ", picked).strip();
    }

    private static String safeWebSummary(String text) {
        String summary = SPACE_RE.matcher(text == null ? "" : text).replaceAll(" ").strip();
        if (summary.isEmpty()) {
            return "";
        }
        summary = summary.replace("[", "(").replace("]", ")");
        return Format.escapeMentions(Format.escapeMarkdown(summary));
    }

    private static String safeWebLinkLabel(String text, int limit) {
        String label = cleanWebSearchText(text == null ? "" : text);
        label = label.replace("[", "(").replace("]", ")");
        label = Format.escapeMentions(Format.escapeMarkdown(label));
        return Format.truncate(label, limit);
    }

    private static String safeWebSnippet(String text, int limit) {
        String snippet = cleanWebSearchText(text == null ? "" : text);
        snippet = snippet.replace("[", "(").replace("]", ")");
        snippet = Format.escapeMentions(Format.escapeMarkdown(snippet));
        return Format.truncate(snippet, limit);
    }

    /** 웹 검색 결과를 임베드 필드용 컴팩트한 줄 목록으로 다듬는다. */
    public static String formatWebSearchLines(List<WebSearchResult> results, int limit) {
        List<String> items = new ArrayList<>();
        int count = 0;
        for (WebSearchResult item : results == null ? List.<WebSearchResult>of() : results) {
            if (count >= limit) {
                break;
            }
            count++;
            String title = safeWebLinkLabel(item.title(), WEB_SEARCH_TITLE_MAX_CHARS);
            String url = Format.safeWebUrl(item.url());
            if (title.isEmpty() || url.isEmpty()) {
                continue;
            }
            String snippet = safeWebSnippet(item.snippet(), WEB_SEARCH_SNIPPET_MAX_CHARS);
            String line = "[" + title + "](" + url + ")";
            if (!snippet.isEmpty()) {
                line += "\n" + snippet;
            }
            items.add(line);
        }
        return String.join("\n\n", items);
    }

    /** 위키백과 문서가 없을 때 보여 줄 웹 검색 결과 임베드(최대 4문장 요약). */
    public EmbedBuilder buildWebSearchEmbed(String query, List<WebSearchResult> webResults, String thumbnailUrl) {
        String cleaned = query == null ? "" : query.strip();
        String titleText = cleaned.length() <= 80 ? cleaned : cleaned.substring(0, 79) + "…";
        String summary = summarizeWebResults(webResults, cleaned, WEB_SUMMARY_MAX_SENTENCES);
        String description = safeWebSummary(summary);
        if (description.isEmpty()) {
            description = "웹 검색 결과가 없어요.";
        }
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("검색 결과: " + titleText)
                .setDescription(Format.clip(description, 4096))
                .setColor(BotConfig.COLOR_PLAYING);
        String links = "[나무위키에서 검색](" + WikiService.buildNamuwikiSearchUrl(cleaned)
                + ")  ·  [구글에서 검색](" + WikiService.buildGoogleSearchUrl(cleaned) + ")";
        embed.addField("더 보기", Format.clipEmbedValue(links), false);
        if (isValidImageThumbnailUrl(thumbnailUrl)) {
            embed.setThumbnail(thumbnailUrl.strip());
        }
        return embed;
    }
}
