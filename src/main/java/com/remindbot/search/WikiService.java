package com.remindbot.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 한국어 위키백과 요약·검색과 끝말잇기 단어 확인 (bot.py 의 Wiki 헬퍼 이식).
 */
public final class WikiService {
    public static final String WIKI_SUMMARY_URL = "https://ko.wikipedia.org/api/rest_v1/page/summary/";
    public static final String WIKI_API_URL = "https://ko.wikipedia.org/w/api.php";
    private static final String WIKI_USER_AGENT = "DiscordMusicBot/10.0";
    private static final int WIKI_MAX_EXTRACT_CHARS = 500;
    private static final int WIKI_WIKI_SEARCH_LIMIT = 5;
    public static final String WIKI_NOT_FOUND_MESSAGE = "위키백과에서 문서를 찾지 못했어요.";

    private static final Pattern URL_LIKE_RE = Pattern.compile(
            "^(?:https?://|www\\.)|://|\\.(?:com|net|org|kr|io|co|me|tv|app|dev|gg|wiki)(?:[/?#]|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern JAMO_ONLY_RE = Pattern.compile("^[ㄱ-ㅎㅏ-ㅣ]+$");
    private static final Pattern SENTENCE_SPLIT_RE =
            Pattern.compile("(?<=[.!?])(?:\\s+|(?=[가-힣A-Za-z]))");
    private static final Pattern HTML_TAG_RE = Pattern.compile("<[^>]+>");
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");
    private static final Pattern TITLE_PARENS_RE = Pattern.compile("\\([^)]*\\)");
    private static final Pattern TOKEN_SEP_RE = Pattern.compile("[\\s,·/\\\\|:;\\[\\]{}<>\"'“”‘’()]+");

    private static final Map<String, String> WIKI_HEADERS = Map.of("User-Agent", WIKI_USER_AGENT);

    public record WikiSummary(String title, String extract, String wikipediaUrl, String thumbnailUrl) {}

    public static class WikiException extends Exception {
        public final boolean notFound;

        public WikiException(String message, boolean notFound) {
            super(message);
            this.notFound = notFound;
        }
    }

    public static class WikiLookupException extends Exception {
        public WikiLookupException(String message) {
            super(message);
        }
    }

    public static boolean isValidShorthand(String term) {
        String text = term == null ? "" : term.strip();
        if (text.isEmpty() || text.length() < 2) {
            return false;
        }
        char first = text.charAt(0);
        if ((!Character.isLetterOrDigit(first)) || Character.isDigit(first)) {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetter(text.charAt(i))) {
                hasLetter = true;
                break;
            }
        }
        if (!hasLetter) {
            return false;
        }
        if (URL_LIKE_RE.matcher(text).find()) {
            return false;
        }
        if (JAMO_ONLY_RE.matcher(text).matches()) {
            return false;
        }
        return true;
    }

    public static String buildWikipediaSummaryUrl(String query) {
        return WIKI_SUMMARY_URL + Http.quote(query == null ? "" : query.strip());
    }

    public static String buildWikipediaOpensearchUrl(String query) {
        String q = query == null ? "" : query.strip();
        return WIKI_API_URL + "?action=opensearch&search=" + Http.quotePlus(q)
                + "&limit=1&namespace=0&format=json";
    }

    public static String buildWikipediaUrl(String title) {
        String t = title == null ? "" : title.replace(' ', '_');
        return "https://ko.wikipedia.org/wiki/" + Http.quote(t);
    }

    public static String buildNamuwikiUrl(String title) {
        return "https://namu.wiki/w/" + Http.quote(title == null ? "" : title.strip());
    }

    public static String buildNamuwikiSearchUrl(String query) {
        return "https://namu.wiki/Search?q=" + Http.quote(query == null ? "" : query.strip());
    }

    public static String buildGoogleSearchUrl(String query) {
        return "https://www.google.com/search?q=" + Http.quotePlus(query == null ? "" : query.strip()) + "&hl=ko";
    }

    public static String buildDuckDuckGoSearchUrl(String query) {
        return "https://html.duckduckgo.com/html/?q=" + Http.quotePlus(query == null ? "" : query.strip());
    }

    public static String truncateWikiExtract(String text) {
        return truncateWikiExtract(text, WIKI_MAX_EXTRACT_CHARS);
    }

    public static String truncateWikiExtract(String text, int limit) {
        String cleaned = SPACE_RE.matcher(text == null ? "" : text).replaceAll(" ").strip();
        if (cleaned.length() <= limit) {
            return cleaned;
        }
        String window = cleaned.substring(0, Math.max(1, limit - 1)).strip();
        String cut = window;
        boolean found = false;
        for (String sep : new String[]{". ", "다.", "! ", "? "}) {
            int idx = window.lastIndexOf(sep);
            if (idx >= limit / 2) {
                cut = window.substring(0, idx + sep.length()).strip();
                found = true;
                break;
            }
        }
        if (!found) {
            int idx = window.lastIndexOf(' ');
            if (idx >= limit / 2) {
                cut = window.substring(0, idx).strip();
            }
        }
        return cut + "…";
    }

    private static String parseOpensearchTitle(JsonElement payload) {
        if (payload != null && payload.isJsonArray()) {
            JsonArray arr = payload.getAsJsonArray();
            if (arr.size() >= 2 && arr.get(1).isJsonArray() && arr.get(1).getAsJsonArray().size() > 0) {
                JsonElement item = arr.get(1).getAsJsonArray().get(0);
                if (item != null && !item.isJsonNull()) {
                    String title = item.getAsString().strip();
                    return title.isEmpty() ? null : title;
                }
            }
        }
        return null;
    }

    private static WikiSummary parseWikiSummary(JsonElement payload) {
        if (payload == null || !payload.isJsonObject()) {
            return null;
        }
        JsonObject obj = payload.getAsJsonObject();
        if (Json.str(obj, "type").equalsIgnoreCase("disambiguation")) {
            return null;
        }
        String title = Json.str(obj, "title");
        String extract = truncateWikiExtract(Json.str(obj, "extract"));
        if (title.isEmpty() || extract.isEmpty()) {
            return null;
        }
        String pageUrl = "";
        JsonObject contentUrls = Json.object(obj, "content_urls");
        if (contentUrls != null) {
            JsonObject desktop = Json.object(contentUrls, "desktop");
            if (desktop != null) {
                pageUrl = Json.str(desktop, "page");
            }
        }
        if (pageUrl.isEmpty()) {
            pageUrl = buildWikipediaUrl(title);
        }
        String thumbnailUrl = "";
        JsonObject thumbnail = Json.object(obj, "thumbnail");
        if (thumbnail != null) {
            thumbnailUrl = Json.str(thumbnail, "source");
        }
        return new WikiSummary(title, extract, pageUrl, thumbnailUrl.isEmpty() ? null : thumbnailUrl);
    }

    private record JsonResponse(int status, JsonElement payload) {}

    private static JsonResponse getJson(String url, long timeoutSeconds)
            throws IOException, InterruptedException {
        Http.Response response = Http.get(url, WIKI_HEADERS, timeoutSeconds);
        JsonElement payload = Json.parse(response.body());
        return new JsonResponse(response.status(), payload);
    }

    /** 한국어 위키백과 REST summary 를 조회한다. 실패 시 opensearch 로 제목을 보정한다. */
    public WikiSummary fetchSummary(String query) throws WikiException {
        String cleaned = query == null ? "" : query.strip();
        if (cleaned.isEmpty()) {
            throw new WikiException(WIKI_NOT_FOUND_MESSAGE, true);
        }
        int status = 0;
        WikiSummary summary = null;
        try {
            JsonResponse summaryRes = getJson(buildWikipediaSummaryUrl(cleaned), 8);
            status = summaryRes.status;
            if (status == 200) {
                summary = parseWikiSummary(summaryRes.payload);
            }
            if (summary == null && (status == 200 || status == 404)) {
                JsonResponse osRes = getJson(buildWikipediaOpensearchUrl(cleaned), 8);
                if (osRes.status == 200) {
                    String resolvedTitle = parseOpensearchTitle(osRes.payload);
                    if (resolvedTitle != null && !resolvedTitle.equals(cleaned)) {
                        JsonResponse resolvedRes = getJson(buildWikipediaSummaryUrl(resolvedTitle), 8);
                        if (resolvedRes.status == 200) {
                            summary = parseWikiSummary(resolvedRes.payload);
                        }
                    }
                }
            }
        } catch (java.net.http.HttpTimeoutException e) {
            throw new WikiException("위키백과 응답이 너무 늦어요. 잠시 후 다시 시도해 주세요.", false);
        } catch (IOException e) {
            throw new WikiException("위키백과에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.", false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WikiException("위키백과 문서를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.", false);
        } catch (Exception e) {
            throw new WikiException("위키백과 문서를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.", false);
        }

        if (summary != null) {
            return summary;
        }
        if (status == 200 || status == 404) {
            throw new WikiException(WIKI_NOT_FOUND_MESSAGE, true);
        }
        throw new WikiException("위키백과에서 정보를 가져오지 못했어요 (HTTP " + status + "). 잠시 후 다시 시도해 주세요.", false);
    }

    public String buildWikiNotFoundMessage(String query) {
        String cleaned = query == null ? "" : query.strip();
        return "'" + Format.safePlainText(cleaned, 60) + "'에 대한 검색 결과를 찾지 못했어요.\n"
                + "[나무위키에서 검색](" + buildNamuwikiSearchUrl(cleaned) + ")  ·  "
                + "[구글에서 검색](" + buildGoogleSearchUrl(cleaned) + ")";
    }

    /** 요약 글에서 앞쪽 최대 maxSentences 개의 문장만 남긴다. */
    public static String limitSummarySentences(String text, int maxSentences) {
        String cleaned = SPACE_RE.matcher(text == null ? "" : text).replaceAll(" ").strip();
        if (cleaned.isEmpty() || maxSentences <= 0) {
            return "";
        }
        String[] pieces = SENTENCE_SPLIT_RE.split(cleaned);
        List<String> kept = new ArrayList<>();
        for (String piece : pieces) {
            String trimmed = piece.strip();
            if (!trimmed.isEmpty()) {
                kept.add(trimmed);
            }
        }
        if (kept.size() <= maxSentences) {
            return cleaned;
        }
        return String.join(" ", kept.subList(0, maxSentences)).strip();
    }

    // ----- 끝말잇기 단어 확인 -----

    private static boolean parseWordchainWikiSummary(int status, JsonElement payload) throws WikiLookupException {
        if (status == 404) {
            return false;
        }
        if (status != 200) {
            throw new WikiLookupException("HTTP " + status);
        }
        if (payload == null || !payload.isJsonObject()) {
            return false;
        }
        JsonObject obj = payload.getAsJsonObject();
        return !Json.str(obj, "title").isEmpty() || !Json.str(obj, "extract").isEmpty();
    }

    private static String normalizeSearchText(String text) {
        return SPACE_RE.matcher(text == null ? "" : text).replaceAll("");
    }

    private static String stripHtmlSnippet(String snippet) {
        String withoutTags = HTML_TAG_RE.matcher(snippet == null ? "" : snippet).replaceAll("");
        return org.jsoup.parser.Parser.unescapeEntities(withoutTags, false);
    }

    public static boolean parseWordchainWikiSearch(JsonElement payload, String word) {
        String target = normalizeSearchText(word == null ? "" : word.strip());
        if (target.isEmpty() || payload == null || !payload.isJsonObject()) {
            return false;
        }
        JsonObject query = Json.object(payload.getAsJsonObject(), "query");
        if (query == null) {
            return false;
        }
        JsonArray items = Json.array(query, "search");
        if (items == null) {
            return false;
        }
        int examined = 0;
        for (JsonElement element : items) {
            if (examined >= WIKI_WIKI_SEARCH_LIMIT) {
                break;
            }
            examined++;
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            String title = Json.str(item, "title");
            if (!title.isEmpty()) {
                if (normalizeSearchText(title).equals(target)) {
                    return true;
                }
                String titleNoParens = TITLE_PARENS_RE.matcher(title).replaceAll(" ");
                for (String token : TOKEN_SEP_RE.split(titleNoParens)) {
                    if (normalizeSearchText(token).equals(target)) {
                        return true;
                    }
                }
            }
            String snippet = stripHtmlSnippet(Json.str(item, "snippet"));
            if (normalizeSearchText(snippet).contains(target)) {
                return true;
            }
        }
        return false;
    }

    /** 한국어 위키백과 REST summary 로 확인하고, 404 면 검색 API 로 한 번 더 확인한다. */
    public boolean fetchWikiWord(String word) throws WikiLookupException {
        String cleaned = word == null ? "" : word.strip();
        JsonResponse summaryRes;
        try {
            summaryRes = getJson(buildWikipediaSummaryUrl(cleaned), 5);
        } catch (java.net.http.HttpTimeoutException e) {
            throw new WikiLookupException("위키백과 응답 시간 초과");
        } catch (IOException e) {
            throw new WikiLookupException(String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WikiLookupException("interrupted");
        }
        if (summaryRes.status != 404) {
            return parseWordchainWikiSummary(summaryRes.status, summaryRes.payload);
        }
        String searchUrl = WIKI_API_URL + "?action=query&list=search&srsearch=" + Http.quotePlus(cleaned)
                + "&srlimit=" + WIKI_WIKI_SEARCH_LIMIT + "&format=json";
        JsonResponse searchRes;
        try {
            searchRes = getJson(searchUrl, 4);
        } catch (java.net.http.HttpTimeoutException e) {
            throw new WikiLookupException("위키백과 검색 응답 시간 초과");
        } catch (IOException e) {
            throw new WikiLookupException(String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WikiLookupException("interrupted");
        }
        if (searchRes.status != 200) {
            throw new WikiLookupException("HTTP " + searchRes.status);
        }
        return parseWordchainWikiSearch(searchRes.payload, cleaned);
    }
}
