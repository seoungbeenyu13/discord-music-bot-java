package com.remindbot.opgg;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.util.Http;
import com.remindbot.util.Json;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * OP.GG 영문 챔피언·포지션·큐 이름을 한국어로 바꾸는 표와 도우미.
 * (bot.py 의 OPGG_CHAMPION_KO / POSITION / QUEUE 표를 그대로 옮겼습니다.)
 * 첫 조회 때 Riot Data Dragon ko_KR 목록을 한 번 더 불러와 최신 챔피언을 보강합니다.
 */
public final class ChampionNames {
    private static final Pattern NON_KEY_CHAR = Pattern.compile("[^0-9a-z가-힣]");
    private static final String DDRAGON_VERSIONS_URL = "https://ddragon.leagueoflegends.com/api/versions.json";
    private static final String DDRAGON_CHAMPION_URL_TEMPLATE =
            "https://ddragon.leagueoflegends.com/cdn/{version}/data/ko_KR/champion.json";

    private static final Map<String, String> CHAMPION_KO = new HashMap<>();
    private static final Map<String, String> POSITION_KO = new HashMap<>();
    private static final Map<String, String> QUEUE_KO = new HashMap<>();
    private static final Map<String, String> TIER_KO = new HashMap<>();
    private static final Set<String> APEX_TIERS = Set.of("master", "grandmaster", "challenger");

    private static final Map<String, String> CHAMPION_KO_INDEX = new HashMap<>();
    private static final Map<String, String> POSITION_KO_INDEX = new HashMap<>();
    private static final Map<String, String> QUEUE_KO_INDEX = new HashMap<>();

    /** Data Dragon 에서 런타임에 불러온 챔피언 한국어 이름(내장 매핑을 덮어쓴다). */
    private static final Map<String, String> REMOTE_CHAMPION_KO = new HashMap<>();
    private static volatile boolean ddragonAttempted = false;

    static {
        CHAMPION_KO.put("Aatrox", "아트록스");
        CHAMPION_KO.put("Ahri", "아리");
        CHAMPION_KO.put("Akali", "아칼리");
        CHAMPION_KO.put("Akshan", "아크샨");
        CHAMPION_KO.put("Alistar", "알리스타");
        CHAMPION_KO.put("Ambessa", "암베사");
        CHAMPION_KO.put("Amumu", "아무무");
        CHAMPION_KO.put("Anivia", "애니비아");
        CHAMPION_KO.put("Annie", "애니");
        CHAMPION_KO.put("Aphelios", "아펠리오스");
        CHAMPION_KO.put("Ashe", "애쉬");
        CHAMPION_KO.put("Aurelion Sol", "아우렐리온 솔");
        CHAMPION_KO.put("Aurora", "오로라");
        CHAMPION_KO.put("Azir", "아지르");
        CHAMPION_KO.put("Bard", "바드");
        CHAMPION_KO.put("Bel'Veth", "벨베스");
        CHAMPION_KO.put("Blitzcrank", "블리츠크랭크");
        CHAMPION_KO.put("Brand", "브랜드");
        CHAMPION_KO.put("Braum", "브라움");
        CHAMPION_KO.put("Briar", "브라이어");
        CHAMPION_KO.put("Caitlyn", "케이틀린");
        CHAMPION_KO.put("Camille", "카밀");
        CHAMPION_KO.put("Cassiopeia", "카시오페아");
        CHAMPION_KO.put("Cho'Gath", "초가스");
        CHAMPION_KO.put("Corki", "코르키");
        CHAMPION_KO.put("Darius", "다리우스");
        CHAMPION_KO.put("Diana", "다이애나");
        CHAMPION_KO.put("Dr. Mundo", "문도 박사");
        CHAMPION_KO.put("Draven", "드레이븐");
        CHAMPION_KO.put("Ekko", "에코");
        CHAMPION_KO.put("Elise", "엘리스");
        CHAMPION_KO.put("Evelynn", "이블린");
        CHAMPION_KO.put("Ezreal", "이즈리얼");
        CHAMPION_KO.put("Fiddlesticks", "피들스틱");
        CHAMPION_KO.put("Fiora", "피오라");
        CHAMPION_KO.put("Fizz", "피즈");
        CHAMPION_KO.put("Galio", "갈리오");
        CHAMPION_KO.put("Gangplank", "갱플랭크");
        CHAMPION_KO.put("Garen", "가렌");
        CHAMPION_KO.put("Gnar", "나르");
        CHAMPION_KO.put("Gragas", "그라가스");
        CHAMPION_KO.put("Graves", "그레이브즈");
        CHAMPION_KO.put("Gwen", "그웬");
        CHAMPION_KO.put("Hecarim", "헤카림");
        CHAMPION_KO.put("Heimerdinger", "하이머딩거");
        CHAMPION_KO.put("Hwei", "흐웨이");
        CHAMPION_KO.put("Illaoi", "일라오이");
        CHAMPION_KO.put("Irelia", "이렐리아");
        CHAMPION_KO.put("Ivern", "아이번");
        CHAMPION_KO.put("Janna", "잔나");
        CHAMPION_KO.put("Jarvan IV", "자르반 4세");
        CHAMPION_KO.put("Jax", "잭스");
        CHAMPION_KO.put("Jayce", "제이스");
        CHAMPION_KO.put("Jhin", "진");
        CHAMPION_KO.put("Jinx", "징크스");
        CHAMPION_KO.put("K'Sante", "크산테");
        CHAMPION_KO.put("Kai'Sa", "카이사");
        CHAMPION_KO.put("Kalista", "칼리스타");
        CHAMPION_KO.put("Karma", "카르마");
        CHAMPION_KO.put("Karthus", "카서스");
        CHAMPION_KO.put("Kassadin", "카사딘");
        CHAMPION_KO.put("Katarina", "카타리나");
        CHAMPION_KO.put("Kayle", "케일");
        CHAMPION_KO.put("Kayn", "케인");
        CHAMPION_KO.put("Kennen", "케넨");
        CHAMPION_KO.put("Kha'Zix", "카직스");
        CHAMPION_KO.put("Kindred", "킨드레드");
        CHAMPION_KO.put("Kled", "클레드");
        CHAMPION_KO.put("Kog'Maw", "코그모");
        CHAMPION_KO.put("LeBlanc", "르블랑");
        CHAMPION_KO.put("Lee Sin", "리 신");
        CHAMPION_KO.put("Leona", "레오나");
        CHAMPION_KO.put("Lillia", "릴리아");
        CHAMPION_KO.put("Lissandra", "리산드라");
        CHAMPION_KO.put("Locke", "로크");
        CHAMPION_KO.put("Lucian", "루시안");
        CHAMPION_KO.put("Lulu", "룰루");
        CHAMPION_KO.put("Lux", "럭스");
        CHAMPION_KO.put("Malphite", "말파이트");
        CHAMPION_KO.put("Malzahar", "말자하");
        CHAMPION_KO.put("Maokai", "마오카이");
        CHAMPION_KO.put("Master Yi", "마스터 이");
        CHAMPION_KO.put("Mel", "멜");
        CHAMPION_KO.put("Milio", "밀리오");
        CHAMPION_KO.put("Miss Fortune", "미스 포츈");
        CHAMPION_KO.put("Mordekaiser", "모데카이저");
        CHAMPION_KO.put("Morgana", "모르가나");
        CHAMPION_KO.put("Naafiri", "나피리");
        CHAMPION_KO.put("Nami", "나미");
        CHAMPION_KO.put("Nasus", "나서스");
        CHAMPION_KO.put("Nautilus", "노틸러스");
        CHAMPION_KO.put("Neeko", "니코");
        CHAMPION_KO.put("Nidalee", "니달리");
        CHAMPION_KO.put("Nilah", "닐라");
        CHAMPION_KO.put("Nocturne", "녹턴");
        CHAMPION_KO.put("Nunu & Willump", "누누와 윌럼프");
        CHAMPION_KO.put("Olaf", "올라프");
        CHAMPION_KO.put("Orianna", "오리아나");
        CHAMPION_KO.put("Ornn", "오른");
        CHAMPION_KO.put("Pantheon", "판테온");
        CHAMPION_KO.put("Poppy", "뽀삐");
        CHAMPION_KO.put("Pyke", "파이크");
        CHAMPION_KO.put("Qiyana", "키아나");
        CHAMPION_KO.put("Quinn", "퀸");
        CHAMPION_KO.put("Rakan", "라칸");
        CHAMPION_KO.put("Rammus", "람머스");
        CHAMPION_KO.put("Rek'Sai", "렉사이");
        CHAMPION_KO.put("Rell", "렐");
        CHAMPION_KO.put("Renata Glasc", "레나타 글라스크");
        CHAMPION_KO.put("Renekton", "레넥톤");
        CHAMPION_KO.put("Rengar", "렝가");
        CHAMPION_KO.put("Riven", "리븐");
        CHAMPION_KO.put("Rumble", "럼블");
        CHAMPION_KO.put("Ryze", "라이즈");
        CHAMPION_KO.put("Samira", "사미라");
        CHAMPION_KO.put("Sejuani", "세주아니");
        CHAMPION_KO.put("Senna", "세나");
        CHAMPION_KO.put("Seraphine", "세라핀");
        CHAMPION_KO.put("Sett", "세트");
        CHAMPION_KO.put("Shaco", "샤코");
        CHAMPION_KO.put("Shen", "쉔");
        CHAMPION_KO.put("Shyvana", "쉬바나");
        CHAMPION_KO.put("Singed", "신지드");
        CHAMPION_KO.put("Sion", "사이온");
        CHAMPION_KO.put("Sivir", "시비르");
        CHAMPION_KO.put("Skarner", "스카너");
        CHAMPION_KO.put("Smolder", "스몰더");
        CHAMPION_KO.put("Sona", "소나");
        CHAMPION_KO.put("Soraka", "소라카");
        CHAMPION_KO.put("Swain", "스웨인");
        CHAMPION_KO.put("Sylas", "사일러스");
        CHAMPION_KO.put("Syndra", "신드라");
        CHAMPION_KO.put("Tahm Kench", "탐 켄치");
        CHAMPION_KO.put("Taliyah", "탈리야");
        CHAMPION_KO.put("Talon", "탈론");
        CHAMPION_KO.put("Taric", "타릭");
        CHAMPION_KO.put("Teemo", "티모");
        CHAMPION_KO.put("Thresh", "쓰레쉬");
        CHAMPION_KO.put("Tristana", "트리스타나");
        CHAMPION_KO.put("Trundle", "트런들");
        CHAMPION_KO.put("Tryndamere", "트린다미어");
        CHAMPION_KO.put("Twisted Fate", "트위스티드 페이트");
        CHAMPION_KO.put("Twitch", "트위치");
        CHAMPION_KO.put("Udyr", "우디르");
        CHAMPION_KO.put("Urgot", "우르곳");
        CHAMPION_KO.put("Varus", "바루스");
        CHAMPION_KO.put("Vayne", "베인");
        CHAMPION_KO.put("Veigar", "베이가");
        CHAMPION_KO.put("Vel'Koz", "벨코즈");
        CHAMPION_KO.put("Vex", "벡스");
        CHAMPION_KO.put("Vi", "바이");
        CHAMPION_KO.put("Viego", "비에고");
        CHAMPION_KO.put("Viktor", "빅토르");
        CHAMPION_KO.put("Vladimir", "블라디미르");
        CHAMPION_KO.put("Volibear", "볼리베어");
        CHAMPION_KO.put("Warwick", "워윅");
        CHAMPION_KO.put("Wukong", "오공");
        CHAMPION_KO.put("Xayah", "자야");
        CHAMPION_KO.put("Xerath", "제라스");
        CHAMPION_KO.put("Xin Zhao", "신 짜오");
        CHAMPION_KO.put("Yasuo", "야스오");
        CHAMPION_KO.put("Yone", "요네");
        CHAMPION_KO.put("Yorick", "요릭");
        CHAMPION_KO.put("Yunara", "유나라");
        CHAMPION_KO.put("Yuumi", "유미");
        CHAMPION_KO.put("Zaahen", "자헨");
        CHAMPION_KO.put("Zac", "자크");
        CHAMPION_KO.put("Zed", "제드");
        CHAMPION_KO.put("Zeri", "제리");
        CHAMPION_KO.put("Ziggs", "직스");
        CHAMPION_KO.put("Zilean", "질리언");
        CHAMPION_KO.put("Zoe", "조이");
        CHAMPION_KO.put("Zyra", "자이라");
        CHAMPION_KO.put("MonkeyKing", "오공");
        CHAMPION_KO.put("Nunu", "누누와 윌럼프");
        CHAMPION_KO.put("Renata", "레나타 글라스크");
        POSITION_KO.put("TOP", "탑");
        POSITION_KO.put("JUNGLE", "정글");
        POSITION_KO.put("JNG", "정글");
        POSITION_KO.put("MID", "미드");
        POSITION_KO.put("MIDDLE", "미드");
        POSITION_KO.put("ADC", "원딜");
        POSITION_KO.put("BOT", "원딜");
        POSITION_KO.put("BOTTOM", "원딜");
        POSITION_KO.put("DUO_CARRY", "원딜");
        POSITION_KO.put("SUPPORT", "서폿");
        POSITION_KO.put("SUP", "서폿");
        POSITION_KO.put("UTILITY", "서폿");
        POSITION_KO.put("DUO_SUPPORT", "서폿");
        POSITION_KO.put("NONE", "");
        QUEUE_KO.put("Ranked Solo/Duo", "솔로랭크");
        QUEUE_KO.put("Ranked Solo", "솔로랭크");
        QUEUE_KO.put("Solo/Duo", "솔로랭크");
        QUEUE_KO.put("Solo Ranked", "솔로랭크");
        QUEUE_KO.put("Ranked Flex", "자유랭크");
        QUEUE_KO.put("Ranked Flex 5v5", "자유랭크");
        QUEUE_KO.put("Flex Ranked", "자유랭크");
        QUEUE_KO.put("Flex", "자유랭크");
        QUEUE_KO.put("Swiftplay", "신속 대전");
        QUEUE_KO.put("Normal", "일반");
        QUEUE_KO.put("Quickplay", "일반");
        QUEUE_KO.put("Normal Draft", "일반");
        QUEUE_KO.put("Normal Blind", "일반");
        QUEUE_KO.put("Draft Pick", "일반");
        QUEUE_KO.put("Blind Pick", "일반");
        QUEUE_KO.put("ARAM", "무작위 총력전");
        QUEUE_KO.put("ARAM 5v5", "무작위 총력전");
        QUEUE_KO.put("Intermediate", "AI 상대 대전");
        QUEUE_KO.put("Intro", "AI 상대 대전");
        QUEUE_KO.put("Beginner", "AI 상대 대전");
        QUEUE_KO.put("Bot", "AI 상대 대전");
        QUEUE_KO.put("Co-op vs AI", "AI 상대 대전");
        QUEUE_KO.put("Coop vs AI", "AI 상대 대전");
        QUEUE_KO.put("Arena", "아레나");
        QUEUE_KO.put("URF", "우르프");
        QUEUE_KO.put("ARURF", "우르프");
        QUEUE_KO.put("Custom", "사용자 설정");
        QUEUE_KO.put("Custom Game", "사용자 설정");
        QUEUE_KO.put("One for All", "원 포 올");
        QUEUE_KO.put("Ultimate Spellbook", "궁극기 주문서");
        QUEUE_KO.put("Clash", "격전");
        TIER_KO.put("iron", "아이언");
        TIER_KO.put("bronze", "브론즈");
        TIER_KO.put("silver", "실버");
        TIER_KO.put("gold", "골드");
        TIER_KO.put("platinum", "플래티넘");
        TIER_KO.put("emerald", "에메랄드");
        TIER_KO.put("diamond", "다이아몬드");
        TIER_KO.put("master", "마스터");
        TIER_KO.put("grandmaster", "그랜드마스터");
        TIER_KO.put("challenger", "챌린저");
        TIER_KO.put("unranked", "언랭크");
        for (Map.Entry<String, String> e : CHAMPION_KO.entrySet()) {
            CHAMPION_KO_INDEX.put(normalizeKey(e.getKey()), e.getValue());
        }
        for (Map.Entry<String, String> e : POSITION_KO.entrySet()) {
            POSITION_KO_INDEX.put(normalizeKey(e.getKey()), e.getValue());
        }
        for (Map.Entry<String, String> e : QUEUE_KO.entrySet()) {
            QUEUE_KO_INDEX.put(normalizeKey(e.getKey()), e.getValue());
        }
    }

    private ChampionNames() {}

    /** 챔피언/포지션/큐 이름 비교용 키: 소문자로 만들고 공백·기호를 제거한다. */
    public static String normalizeKey(String text) {
        if (text == null) {
            return "";
        }
        return NON_KEY_CHAR.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    public static String translateChampionName(String name) {
        String text = name == null ? "" : name.strip();
        if (text.isEmpty()) {
            return "";
        }
        String key = normalizeKey(text);
        String remote = REMOTE_CHAMPION_KO.get(key);
        if (remote != null) {
            return remote;
        }
        String korean = CHAMPION_KO_INDEX.get(key);
        return korean != null ? korean : text;
    }

    public static String translatePosition(String position) {
        String text = position == null ? "" : position.strip();
        if (text.isEmpty()) {
            return "";
        }
        String korean = POSITION_KO_INDEX.get(normalizeKey(text));
        return korean != null ? korean : text;
    }

    public static String translateQueueName(String queueName) {
        String text = queueName == null ? "" : queueName.strip();
        if (text.isEmpty()) {
            return "";
        }
        String key = normalizeKey(text);
        String korean = QUEUE_KO_INDEX.get(key);
        if (korean != null) {
            return korean;
        }
        if (key.contains("swift")) {
            return "신속 대전";
        }
        if (key.contains("aram")) {
            return "무작위 총력전";
        }
        if (key.contains("urf")) {
            return "우르프";
        }
        if (key.contains("arena")) {
            return "아레나";
        }
        if (key.contains("custom")) {
            return "사용자 설정";
        }
        if (key.contains("flex")) {
            return "자유랭크";
        }
        if (key.contains("solo")) {
            return "솔로랭크";
        }
        for (String word : new String[]{"coop", "intermediate", "beginner", "intro", "bot"}) {
            if (key.contains(word)) {
                return "AI 상대 대전";
            }
        }
        for (String word : new String[]{"normal", "quick", "draft", "blind"}) {
            if (key.contains(word)) {
                return "일반";
            }
        }
        return text;
    }

    /** OP.GG 티어 문자열(예: "Diamond 1")을 한국어 표시로 바꾼다. */
    public static String formatTierName(String tier) {
        String text = tier == null ? "" : tier.strip();
        if (text.isEmpty()) {
            return "언랭크";
        }
        String[] parts = text.split("\\s+");
        String key = parts[0].toLowerCase(Locale.ROOT);
        String korean = TIER_KO.getOrDefault(key, parts[0]);
        if (APEX_TIERS.contains(key)) {
            return korean;
        }
        if (parts.length > 1) {
            return korean + " " + parts[1];
        }
        return korean;
    }

    /** Riot Data Dragon 의 ko_KR 챔피언 목록을 프로세스당 한 번만 불러와 캐시한다. 실패해도 내장 매핑 사용. */
    public static synchronized void ensureRemoteChampionNames() {
        if (ddragonAttempted) {
            return;
        }
        ddragonAttempted = true;
        try {
            Http.Response versionsRes = Http.get(DDRAGON_VERSIONS_URL, 3);
            if (versionsRes.status() != 200) {
                return;
            }
            JsonElement versions = Json.parse(versionsRes.body());
            if (versions == null || !versions.isJsonArray() || versions.getAsJsonArray().size() == 0) {
                return;
            }
            String version = versions.getAsJsonArray().get(0).getAsString().strip();
            if (version.isEmpty()) {
                return;
            }
            String url = DDRAGON_CHAMPION_URL_TEMPLATE.replace("{version}", version);
            Http.Response champRes = Http.get(url, 3);
            if (champRes.status() != 200) {
                return;
            }
            JsonElement payload = Json.parse(champRes.body());
            if (payload == null || !payload.isJsonObject()) {
                return;
            }
            JsonObject data = Json.object(payload.getAsJsonObject(), "data");
            if (data == null) {
                return;
            }
            for (String key : data.keySet()) {
                JsonElement element = data.get(key);
                if (element == null || !element.isJsonObject()) {
                    continue;
                }
                JsonObject champ = element.getAsJsonObject();
                String champId = Json.str(champ, "id");
                String korean = Json.str(champ, "name");
                if (!champId.isEmpty() && !korean.isEmpty()) {
                    REMOTE_CHAMPION_KO.put(normalizeKey(champId), korean);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // 내장 매핑으로 계속
        }
    }
}
