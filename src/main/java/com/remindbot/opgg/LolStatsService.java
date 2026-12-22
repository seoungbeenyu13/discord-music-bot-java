package com.remindbot.opgg;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.opgg.SummonerProfile.ChampionStat;
import com.remindbot.opgg.SummonerProfile.RankInfo;
import com.remindbot.opgg.SummonerProfile.RecentGame;
import com.remindbot.opgg.SummonerProfile.SummonerQuery;
import com.remindbot.opgg.SummonerProfile.SummonerRankSet;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OP.GG 소환사 전적 조회 (bot.py 의 OP.GG 파트를 그대로 옮겼습니다).
 */
public final class LolStatsService {
    public static final String OPGG_REGION = "kr";
    public static final String OPGG_DEFAULT_TAG = "KR1";
    private static final int OPGG_MAX_CHAMPIONS = 3;
    private static final int OPGG_MAX_RECENT_GAMES = 5;
    private static final String OPGG_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final String OPGG_NOT_FOUND_MESSAGE = "존재하지 않는 소환사예요. 닉네임#태그를 확인해 주세요.";
    public static final String OPGG_PARSE_ERROR_MESSAGE =
            "OP.GG 페이지에서 전적 정보를 찾지 못했어요. 잠시 후 다시 시도해 주세요.";

    private static final Map<String, String> OPGG_HEADERS = new LinkedHashMap<>();
    private static final Map<String, String> RESULT_LABELS = Map.of(
            "WIN", "**승리**",
            "LOSE", "**패배**",
            "REMAKE", "**무효**",
            "DRAW", "**무승부**");
    private static final String EMBED_SPACER = "\u200b";

    private static final Pattern FLIGHT_CHUNK_RE = Pattern.compile(
            "self\\.__next_f\\.push\\(\\[1,\\s*(\"(?:[^\"\\\\]|\\\\.)*\")\\s*\\]\\)");
    private static final Pattern PROFILE_ICON_RE = Pattern.compile(
            "https?://[^\"\\\\\\s]+/profile_icons/profileIcon\\d+\\.[A-Za-z0-9]+");
    private static final Pattern SUMMONER_OBJ_RE = Pattern.compile("\"summoner\":(\\{[^{}]*\\})");
    private static final Pattern LEVEL_RE = Pattern.compile("\"children\":(\\d+)\\}\\]");
    private static final Pattern TIER_RE = Pattern.compile("\"className\":\"text-xl\",\"children\":\"([^\"]+)\"");
    private static final Pattern LP_RE = Pattern.compile("\"children\":\\[\"([\\d,]+)\",\" LP\"\\]");
    private static final Pattern WL_RE = Pattern.compile("\"children\":\\[(\\d+),\"W\",\" \",(\\d+),\"L\"\\]");
    private static final Pattern WR_RE =
            Pattern.compile("\"children\":\\[\"Win rate\",\" \",(\\d+(?:\\.\\d+)?),\"%\"\\]");

    static {
        OPGG_HEADERS.put("User-Agent", OPGG_USER_AGENT);
        OPGG_HEADERS.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        OPGG_HEADERS.put("Accept-Language", "ko-KR,ko;q=0.9,en-US;q=0.8,en;q=0.7");
    }

    public static class OpggException extends Exception {
        public final boolean notFound;

        public OpggException(String message, boolean notFound) {
            super(message);
            this.notFound = notFound;
        }

        public OpggException(String message) {
            this(message, false);
        }
    }

    /** `닉네임#태그` 입력을 닉네임/태그로 나눈다. 태그를 빼면 KR1로 본다. */
    public static SummonerQuery parseSummonerQuery(String raw) {
        String text = (raw == null ? "" : raw).strip().replace("＃", "#");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("소환사 닉네임을 입력해 주세요.");
        }
        String name;
        String tag;
        int hash = text.lastIndexOf('#');
        if (hash >= 0) {
            name = text.substring(0, hash).strip();
            tag = text.substring(hash + 1).strip();
        } else {
            name = text;
            tag = "";
        }
        if (name.isEmpty()) {
            throw new IllegalArgumentException("소환사 닉네임을 입력해 주세요.");
        }
        if (tag.isEmpty()) {
            tag = OPGG_DEFAULT_TAG;
        }
        return new SummonerQuery(name, tag);
    }

    public static String buildOpggUrl(String name, String tag) {
        return "https://op.gg/lol/summoners/" + OPGG_REGION + "/"
                + Http.quote(name) + "-" + Http.quote(tag);
    }

    public static String buildOpggAiUrl(String name, String tag) {
        return buildOpggUrl(name, tag) + "/ai.json";
    }

    /**
     * OP.GG 페이지(Next.js App Router)의 self.__next_f.push RSC 페이로드를 합친다.
     * 정규식 대신 문자열을 직접 스캔해 JSON 문자열 리터럴을 디코드한다(긴 HTML 에서 정규식 스택 오버플로 방지).
     */
    public static String extractOpggFlight(String htmlText) {
        StringBuilder sb = new StringBuilder();
        if (htmlText == null || htmlText.isEmpty()) {
            return "";
        }
        final String marker = "self.__next_f.push([1,";
        int len = htmlText.length();
        int from = 0;
        while (true) {
            int idx = htmlText.indexOf(marker, from);
            if (idx == -1) {
                break;
            }
            int p = idx + marker.length();
            while (p < len && Character.isWhitespace(htmlText.charAt(p))) {
                p++;
            }
            if (p >= len || htmlText.charAt(p) != '"') {
                from = idx + marker.length();
                continue;
            }
            int start = p;
            p++;
            boolean closed = false;
            while (p < len) {
                char ch = htmlText.charAt(p);
                if (ch == '\\') {
                    p += 2;
                    continue;
                }
                if (ch == '"') {
                    closed = true;
                    break;
                }
                p++;
            }
            if (!closed || p + 1 > len) {
                break;
            }
            String literal = htmlText.substring(start, p + 1);
            JsonElement chunk = Json.parse(literal);
            if (chunk != null && chunk.isJsonPrimitive()) {
                try {
                    sb.append(chunk.getAsString());
                } catch (Exception ignored) {
                    // 건너뜀
                }
            }
            from = p + 1;
        }
        return sb.toString();
    }

    private static int coerceInt(String raw, int defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.replace(",", "").strip());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static String[] extractSummonerIdentity(String flight) {
        String name = null;
        String tag = null;
        Matcher matcher = SUMMONER_OBJ_RE.matcher(flight == null ? "" : flight);
        if (!matcher.find()) {
            return new String[]{null, null};
        }
        JsonElement parsed = Json.parse(matcher.group(1));
        if (parsed == null || !parsed.isJsonObject()) {
            return new String[]{null, null};
        }
        JsonObject data = parsed.getAsJsonObject();
        String n = Json.str(data, "summonerName");
        if (n.isEmpty()) {
            n = Json.str(data, "gameName");
        }
        String t = Json.str(data, "tagline");
        name = n.isEmpty() ? null : n;
        tag = t.isEmpty() ? null : t;
        return new String[]{name, tag};
    }

    private static final class IconLevel {
        final String icon;
        final Integer level;

        IconLevel(String icon, Integer level) {
            this.icon = icon;
            this.level = level;
        }
    }

    private static IconLevel extractProfileIconAndLevel(String flight) {
        String text = flight == null ? "" : flight;
        Matcher matcher = PROFILE_ICON_RE.matcher(text);
        if (!matcher.find()) {
            return new IconLevel(null, null);
        }
        String iconUrl = matcher.group();
        int end = Math.min(text.length(), matcher.end() + 1200);
        String window = text.substring(matcher.end(), end);
        Matcher levelMatch = LEVEL_RE.matcher(window);
        Integer level = null;
        if (levelMatch.find()) {
            try {
                level = Integer.parseInt(levelMatch.group(1));
            } catch (NumberFormatException ignored) {
                level = null;
            }
        }
        return new IconLevel(iconUrl, level);
    }

    private static String sliceRankSection(String flight, String label, String... nextLabels) {
        String marker = "\"children\":\"" + label + "\"";
        int idx = flight.indexOf(marker);
        if (idx == -1) {
            return null;
        }
        int end = flight.length();
        for (String nextLabel : nextLabels) {
            int nextIdx = flight.indexOf("\"children\":\"" + nextLabel + "\"", idx + marker.length());
            if (nextIdx != -1) {
                end = Math.min(end, nextIdx);
            }
        }
        return flight.substring(idx, Math.min(end, idx + 15000));
    }

    private static RankInfo parseRankSection(String section) {
        if (section == null || section.isEmpty()) {
            return null;
        }
        Matcher tierMatch = TIER_RE.matcher(section);
        if (!tierMatch.find()) {
            if (section.contains("\"children\":\"Unranked\"")) {
                return new RankInfo("", 0, 0, 0, 0.0);
            }
            return null;
        }
        String tier = tierMatch.group(1).strip();
        int lp = 0;
        Matcher lpMatch = LP_RE.matcher(section);
        if (lpMatch.find()) {
            lp = coerceInt(lpMatch.group(1), 0);
        }
        int wins = 0;
        int losses = 0;
        Matcher wlMatch = WL_RE.matcher(section);
        if (wlMatch.find()) {
            wins = coerceInt(wlMatch.group(1), 0);
            losses = coerceInt(wlMatch.group(2), 0);
        }
        double winRate = 0.0;
        Matcher wrMatch = WR_RE.matcher(section);
        if (wrMatch.find()) {
            try {
                winRate = Double.parseDouble(wrMatch.group(1));
            } catch (NumberFormatException ignored) {
                winRate = 0.0;
            }
        }
        return new RankInfo(tier, lp, wins, losses, winRate);
    }

    private static boolean boolOr(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key)) {
            return defaultValue;
        }
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return defaultValue;
        }
        try {
            return el.getAsBoolean();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static List<ChampionStat> parseChampionStats(String flight) {
        List<ChampionStat> stats = new ArrayList<>();
        String marker = "\"initialChampionStats\":";
        int idx = (flight == null ? "" : flight).indexOf(marker);
        if (idx == -1) {
            return stats;
        }
        JsonElement data = Json.parsePrefix(flight.substring(idx + marker.length()));
        if (data == null || !data.isJsonArray()) {
            return stats;
        }
        for (JsonElement element : data.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            if (boolOr(item, "is_all_champions", false)) {
                continue;
            }
            String name = Json.str(item, "name");
            if (name.isEmpty() || name.matches("\\d+")) {
                continue;
            }
            int wins = (int) Json.longOr(item, "win", 0);
            int losses = (int) Json.longOr(item, "lose", 0);
            int games = (int) Json.longOr(item, "play", 0);
            if (games <= 0) {
                games = wins + losses;
            }
            if (games <= 0) {
                continue;
            }
            double winRate;
            Double rawRate = Json.doubleOrNull(item, "win_rate");
            if (rawRate != null) {
                winRate = rawRate;
            } else {
                winRate = wins * 100.0 / games;
            }
            Double kda = null;
            JsonObject kdaObj = Json.object(item, "kda");
            if (kdaObj != null) {
                kda = Json.doubleOrNull(kdaObj, "kda");
            }
            ChampionStat stat = new ChampionStat(name);
            stat.games = games;
            stat.wins = wins;
            stat.losses = losses;
            stat.winRate = winRate;
            stat.kda = kda;
            stats.add(stat);
        }
        stats.sort(Comparator.comparingInt((ChampionStat c) -> c.games)
                .thenComparingDouble(c -> c.winRate).reversed());
        return stats;
    }

    private static SummonerRankSet parseAiRanks(JsonObject aiData) {
        RankInfo solo = null;
        RankInfo flex = null;
        JsonObject rankData = Json.object(aiData, "rank");
        if (rankData == null) {
            return new SummonerRankSet(null, null);
        }
        JsonArray entries = Json.array(rankData, "entries");
        if (entries == null) {
            return new SummonerRankSet(null, null);
        }
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            String queueType = Json.str(entry, "queueType").toUpperCase(Locale.ROOT);
            String rawTier = Json.str(entry, "tier");
            if (rawTier.isEmpty()) {
                continue;
            }
            String[] parts = rawTier.split("\\s+");
            StringBuilder tierBuilder = new StringBuilder();
            for (String part : parts) {
                if (tierBuilder.length() > 0) {
                    tierBuilder.append(' ');
                }
                if (!part.isEmpty() && part.chars().allMatch(Character::isLetter)) {
                    tierBuilder.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
                } else {
                    tierBuilder.append(part);
                }
            }
            RankInfo rank = new RankInfo(
                    tierBuilder.toString(),
                    (int) Json.longOr(entry, "lp", 0),
                    (int) Json.longOr(entry, "wins", 0),
                    (int) Json.longOr(entry, "losses", 0),
                    Json.doubleOr(entry, "winRate", 0.0));
            if (queueType.contains("SOLO") && solo == null) {
                solo = rank;
            } else if (queueType.contains("FLEX") && flex == null) {
                flex = rank;
            }
        }
        return new SummonerRankSet(solo, flex);
    }

    private static List<ChampionStat> parseAiRecentChampions(JsonObject aiData) {
        List<ChampionStat> stats = new ArrayList<>();
        JsonArray items = Json.array(aiData, "recentChampions");
        if (items == null) {
            return stats;
        }
        for (JsonElement element : items) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            String name = Json.str(item, "name");
            if (name.isEmpty() || name.matches("\\d+")) {
                continue;
            }
            int wins = (int) Json.longOr(item, "wins", 0);
            int losses = (int) Json.longOr(item, "losses", 0);
            int games = wins + losses;
            if (games <= 0) {
                continue;
            }
            Double rawRate = Json.doubleOrNull(item, "winRate");
            double winRate = rawRate != null ? rawRate : (wins * 100.0 / games);
            ChampionStat stat = new ChampionStat(name);
            stat.games = games;
            stat.wins = wins;
            stat.losses = losses;
            stat.winRate = winRate;
            stats.add(stat);
        }
        stats.sort(Comparator.comparingInt((ChampionStat c) -> c.games)
                .thenComparingDouble(c -> c.winRate).reversed());
        return stats;
    }

    private static List<RecentGame> parseAiRecentGames(JsonObject aiData) {
        List<RecentGame> games = new ArrayList<>();
        JsonArray items = Json.array(aiData, "recentGames");
        if (items == null) {
            return games;
        }
        for (JsonElement element : items) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            String champion = Json.str(item, "champion");
            if (champion.isEmpty()) {
                continue;
            }
            RecentGame game = new RecentGame();
            game.champion = champion;
            game.kills = (int) Json.longOr(item, "kills", 0);
            game.deaths = (int) Json.longOr(item, "deaths", 0);
            game.assists = (int) Json.longOr(item, "assists", 0);
            String kdaText = Json.str(item, "kda");
            if (kdaText.isEmpty()) {
                kdaText = String.format(Locale.ROOT, "%.2f:1",
                        (game.kills + game.assists) / Math.max(game.deaths, 1.0));
            }
            game.kdaText = kdaText;
            game.result = Json.str(item, "result").toUpperCase(Locale.ROOT);
            game.queueName = Json.str(item, "queueName");
            game.position = Json.str(item, "position");
            games.add(game);
            if (games.size() >= OPGG_MAX_RECENT_GAMES) {
                break;
            }
        }
        return games;
    }

    /** OP.GG 소환사 페이지 HTML(+선택적 ai.json)에서 전적 정보를 뽑는다. */
    public static SummonerProfile parseOpggPage(String htmlText, SummonerQuery query, JsonObject aiData) {
        String flight = extractOpggFlight(htmlText);
        String[] identity = extractSummonerIdentity(flight);
        String name = identity[0];
        String tag = identity[1];
        IconLevel iconLevel = extractProfileIconAndLevel(flight);
        String icon = iconLevel.icon;
        Integer level = iconLevel.level;
        RankInfo solo = parseRankSection(sliceRankSection(flight, "Ranked Solo/Duo", "Ranked Flex", "Ranked 5s"));
        RankInfo flex = parseRankSection(sliceRankSection(flight, "Ranked Flex",
                "Ranked 5s", "Activity time overview", "S2026 play style", "Performance"));
        List<ChampionStat> champions = parseChampionStats(flight);
        List<RecentGame> recentGames = new ArrayList<>();

        if (aiData != null) {
            JsonObject aiIdentity = Json.object(aiData, "identity");
            if (aiIdentity != null) {
                String aiName = Json.str(aiIdentity, "gameName");
                String aiTag = Json.str(aiIdentity, "tagline");
                Long aiLevel = Json.longOrNull(aiIdentity, "level");
                String aiIcon = Json.strOrNull(aiIdentity, "profileImageUrl");
                if (name == null && !aiName.isEmpty()) {
                    name = aiName;
                }
                if (tag == null && !aiTag.isEmpty()) {
                    tag = aiTag;
                }
                if (level == null && aiLevel != null) {
                    level = aiLevel.intValue();
                }
                if (icon == null && aiIcon != null) {
                    icon = aiIcon;
                }
            }
            SummonerRankSet aiRanks = parseAiRanks(aiData);
            if (solo == null) {
                solo = aiRanks.solo();
            }
            if (flex == null) {
                flex = aiRanks.flex();
            }
            if (champions.isEmpty()) {
                champions = parseAiRecentChampions(aiData);
            }
            recentGames = parseAiRecentGames(aiData);
        }

        if (query != null) {
            if (name == null) {
                name = query.name;
            }
            if (tag == null) {
                tag = query.tag;
            }
        }
        if (name == null) {
            name = "";
        }
        if (tag == null) {
            tag = OPGG_DEFAULT_TAG;
        }

        SummonerProfile profile = new SummonerProfile();
        profile.name = name;
        profile.tag = tag;
        profile.level = level;
        profile.profileIconUrl = icon;
        profile.soloRank = solo;
        profile.flexRank = flex;
        profile.champions = champions.size() > OPGG_MAX_CHAMPIONS
                ? new ArrayList<>(champions.subList(0, OPGG_MAX_CHAMPIONS)) : champions;
        profile.recentGames = recentGames.size() > OPGG_MAX_RECENT_GAMES
                ? new ArrayList<>(recentGames.subList(0, OPGG_MAX_RECENT_GAMES)) : recentGames;
        profile.url = buildOpggUrl(name, tag);
        return profile;
    }

    private static boolean flightLooksLikeSummoner(String flight) {
        return flight.contains("\"summoner\":")
                || flight.contains("\"children\":\"Ranked Solo/Duo\"")
                || flight.contains("\"initialChampionStats\":");
    }

    private record PageResult(int pageStatus, String pageText, int aiStatus, String aiText) {}

    public SummonerProfile fetchOpggSummoner(SummonerQuery query) throws OpggException {
        String pageUrl = buildOpggUrl(query.name, query.tag);
        String aiUrl = buildOpggAiUrl(query.name, query.tag);
        ChampionNames.ensureRemoteChampionNames();

        PageResult result = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                Http.Response pageRes = Http.get(pageUrl, OPGG_HEADERS, 20);
                int aiStatus = 0;
                String aiText = "";
                try {
                    Http.Response aiRes = Http.get(aiUrl, OPGG_HEADERS, 20);
                    aiStatus = aiRes.status();
                    aiText = aiRes.body();
                } catch (Exception ignored) {
                    // ai.json 은 보조 소스라 실패해도 HTML 만으로 계속 진행
                }
                result = new PageResult(pageRes.status(), pageRes.body(), aiStatus, aiText);
                break;
            } catch (HttpTimeoutException e) {
                if (attempt < 2) {
                    continue;
                }
                throw new OpggException("OP.GG 응답이 너무 늦어요. 인터넷 연결을 확인하고 다시 시도해 주세요.");
            } catch (IOException e) {
                if (attempt < 2) {
                    continue;
                }
                throw new OpggException("OP.GG에 연결하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OpggException("OP.GG 전적을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.");
            } catch (Exception e) {
                throw new OpggException("OP.GG 전적을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.");
            }
        }
        if (result == null) {
            throw new OpggException("OP.GG 전적을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.");
        }

        if (result.pageStatus == 404) {
            throw new OpggException(OPGG_NOT_FOUND_MESSAGE, true);
        }
        if (result.pageStatus != 200) {
            throw new OpggException("OP.GG에서 정보를 가져오지 못했어요 (HTTP " + result.pageStatus + "). "
                    + "잠시 후 다시 시도해 주세요.");
        }

        JsonObject aiData = null;
        if (result.aiStatus == 200 && !result.aiText.isBlank()) {
            JsonObject parsedAi = Json.parseObject(result.aiText);
            if (parsedAi != null && (!parsedAi.has("error") || parsedAi.get("error").isJsonNull())) {
                aiData = parsedAi;
            }
        }

        String flight = extractOpggFlight(result.pageText);
        if (!flightLooksLikeSummoner(flight)) {
            if (result.pageText.contains("Not found") || result.pageText.contains("Couldn't find")) {
                throw new OpggException(OPGG_NOT_FOUND_MESSAGE, true);
            }
            throw new OpggException(OPGG_PARSE_ERROR_MESSAGE);
        }

        SummonerProfile profile = parseOpggPage(result.pageText, query, aiData);
        if (profile.name == null || profile.name.isEmpty()) {
            profile.name = query.name;
        }
        if (profile.tag == null || profile.tag.isEmpty()) {
            profile.tag = query.tag;
        }
        if (profile.url == null || profile.url.isEmpty()) {
            profile.url = pageUrl;
        }
        return profile;
    }

    // ----- 표시 포매팅 -----

    public static String formatWinRate(double value) {
        if (Math.abs(value - Math.round(value)) < 0.05) {
            return String.valueOf(Math.round(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    public static String formatRankValue(RankInfo rank) {
        if (rank == null || rank.isUnranked()) {
            return "언랭크";
        }
        String tier = ChampionNames.formatTierName(rank.tier);
        return "**" + tier + "** · " + String.format(Locale.ROOT, "%,d", rank.lp) + " LP\n"
                + rank.wins + "승 " + rank.losses + "패 · 승률 " + formatWinRate(rank.winRate) + "%";
    }

    public static String formatChampionLine(ChampionStat champ) {
        String name = Format.safePlainText(ChampionNames.translateChampionName(champ.name), 30);
        StringBuilder line = new StringBuilder();
        line.append("**").append(name).append("**")
                .append(" · ").append(champ.games).append("판")
                .append(" · 승률 ").append(formatWinRate(champ.winRate)).append("%");
        if (champ.kda != null) {
            line.append(" · KDA ").append(String.format(Locale.ROOT, "%.2f", champ.kda));
        }
        return line.toString();
    }

    /** 최근 게임 KDA 문자열. 퍼펙트 KDA는 굵게 강조한다. */
    public static String formatRecentGameKda(RecentGame game) {
        String raw = game.kdaText == null ? "" : game.kdaText.strip();
        if (!raw.isEmpty()) {
            String bare = raw.replaceFirst("(?i)^kda\\s*", "").strip();
            if (bare.equalsIgnoreCase("perfect")) {
                return "**KDA Perfect**";
            }
            return "KDA " + bare;
        }
        if (game.deaths <= 0 && (game.kills + game.assists) > 0) {
            return "**KDA Perfect**";
        }
        double ratio = (game.kills + game.assists) / Math.max(game.deaths, 1.0);
        return String.format(Locale.ROOT, "KDA %.2f:1", ratio);
    }

    public static String formatRecentGameLine(RecentGame game) {
        String result = game.result == null ? "" : game.result.strip();
        String label = RESULT_LABELS.get(result.toUpperCase(Locale.ROOT));
        if (label == null) {
            label = "**" + Format.safePlainText(result.isEmpty() ? "결과 없음" : result, 12) + "**";
        }
        String champion = Format.safePlainText(ChampionNames.translateChampionName(game.champion), 30);
        String position = ChampionNames.translatePosition(game.position);
        String positionText = position.isEmpty() ? "" : " (" + Format.safePlainText(position, 12) + ")";
        String queueName = ChampionNames.translateQueueName(game.queueName);
        StringBuilder line = new StringBuilder();
        line.append(label).append(" · **").append(champion).append("**").append(positionText)
                .append(" · ").append(game.kills).append('/').append(game.deaths).append('/')
                .append(game.assists).append(" · ").append(formatRecentGameKda(game));
        if (!queueName.isEmpty()) {
            line.append(" · ").append(Format.safePlainText(queueName, 30));
        }
        return line.toString();
    }

    /** 임베드용 OP.GG 전적 임베드 — 이모지 없는 깔끔한 텍스트 스타일. */
    public EmbedBuilder buildRecordEmbed(SummonerProfile profile) {
        String displayName = Format.safePlainText(profile.name, 40);
        String displayTag = Format.safePlainText(profile.tag, 20);
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(displayName + "#" + displayTag + " 전적")
                .setColor(BotConfig.COLOR_PLAYING);
        if (profile.url != null && !profile.url.isEmpty()) {
            embed.setUrl(profile.url);
        }
        String levelText = profile.level != null
                ? "**Lv. " + profile.level + "**"
                : "**Lv. 정보 없음**";
        embed.setDescription(levelText + "\n" + EMBED_SPACER);
        if (profile.profileIconUrl != null && !profile.profileIconUrl.isEmpty()) {
            embed.setThumbnail(profile.profileIconUrl);
        }
        embed.addField("솔로/듀오", Format.clipEmbedValue(formatRankValue(profile.soloRank)), true);
        embed.addField("자유랭크", Format.clipEmbedValue(formatRankValue(profile.flexRank)), true);

        String champValue;
        if (profile.champions != null && !profile.champions.isEmpty()) {
            List<String> lines = new ArrayList<>();
            int idx = 1;
            for (ChampionStat champ : profile.champions) {
                if (idx > OPGG_MAX_CHAMPIONS) {
                    break;
                }
                lines.add(idx + ". " + formatChampionLine(champ));
                idx++;
            }
            champValue = String.join("\n\n", lines);
        } else {
            champValue = "챔피언 기록이 없어요.";
        }
        embed.addField("모스트 챔피언", Format.clipEmbedValue(champValue), false);

        String recentValue;
        if (profile.recentGames != null && !profile.recentGames.isEmpty()) {
            List<String> lines = new ArrayList<>();
            int idx = 0;
            for (RecentGame game : profile.recentGames) {
                if (idx >= OPGG_MAX_RECENT_GAMES) {
                    break;
                }
                lines.add(formatRecentGameLine(game));
                idx++;
            }
            recentValue = String.join("\n\n", lines);
        } else {
            recentValue = "최근 게임 기록이 없어요.";
        }
        embed.addField("최근 게임", Format.clipEmbedValue(recentValue), false);
        return embed;
    }
}
