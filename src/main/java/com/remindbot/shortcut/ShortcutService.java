package com.remindbot.shortcut;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 노래 단축어 (?단축어) — 사용자별 개인 단축어 저장소(.shortcuts.json)와 규칙.
 * (bot.py 의 Shortcut 파트 이식)
 */
public final class ShortcutService {
    public static final int SHORTCUT_NAME_MAX_LENGTH = 20;
    public static final String SHORTCUT_EMPTY_MESSAGE = "저장된 단축어가 없어요.";
    public static final String SHORTCUT_ADMIN_ONLY_MESSAGE = "관리자만 사용할 수 있어요.";
    public static final String SHORTCUT_ADMIN_TARGET_MESSAGE = "관리자만 다른 사람의 단축어를 관리할 수 있어요.";

    public static final Set<String> LIST_ACTIONS = Set.of("목록", "list", "보기");
    public static final Set<String> ADD_ACTIONS = Set.of("추가", "설정", "add", "set");
    public static final Set<String> DELETE_ACTIONS = Set.of("삭제", "제거", "del", "rm");
    public static final Set<String> ALL_ACTIONS = Set.of("전체", "all");

    private static final Pattern TARGET_MENTION_RE = Pattern.compile("^<@!?(\\d+)>");
    private static final Pattern TARGET_ID_RE = Pattern.compile("^(\\d{15,22})(?:\\s+|$)");

    private static final Set<String> RESERVED_DEFAULT_NAMES = Set.of(
            "p", "play", "플레이", "v", "vol", "volume", "재생", "버전", "version", "ver",
            "상태", "핑", "ping", "status", "검색", "위키", "사전", "wiki", "급식", "점심", "메뉴",
            "시간표", "수업", "브리핑", "아침브리핑", "날씨", "업데이트", "업뎃", "update",
            "최근업데이트", "업데이트내용", "패치노트", "changelog", "도움말", "help", "h",
            "명령어", "단축어", "shortcut", "단축");

    private static final List<String> ALL_COMMAND_WORDS = List.of(
            "재생", "p", "play", "플레이", "스킵", "s", "skip", "next", "다음곡",
            "일시정지", "pause", "멈춤", "재개", "resume", "unpause", "다시재생",
            "정지", "stop", "멈춰", "대기열", "queue", "q", "목록", "현재곡", "nowplaying", "np",
            "지금곡", "반복", "loop", "repeat", "볼륨", "volume", "vol", "v", "셔플", "shuffle", "섞기",
            "나가기", "leave", "disconnect", "나감", "단축어", "shortcut", "단축", "전적", "lol", "롤", "opgg",
            "끝말잇기", "끝말", "wordchain", "참가", "참여", "join", "검색", "위키", "사전", "wiki",
            "상태", "핑", "ping", "status", "버전", "version", "ver", "최근업데이트", "패치노트",
            "업데이트내용", "changelog", "급식", "점심", "메뉴", "시간표", "수업", "브리핑",
            "아침브리핑", "날씨", "브리핑설정", "브리핑채널", "업데이트", "업뎃", "update",
            "도움말", "help", "h", "명령어");

    public record TargetResult(String userId, String rest) {}

    public ShortcutService() {}

    public String usageLines(String prefix) {
        return "`" + prefix + "단축어 설정 N 엔믹스 노래` 처럼 저장하면 `" + prefix
                + "N` 한 글자로 바로 재생돼요. 목록은 `" + prefix + "단축어`, 삭제는 `" + prefix
                + "단축어 삭제 N`";
    }

    /** 단축어 이름 앞의 접두사(? 등)와 앞뒤 공백을 떼어 낸다. (대소문자는 유지) */
    public static String stripShortcutPrefix(String name, String prefix) {
        String text = name == null ? "" : name.strip();
        List<String> prefixes = new ArrayList<>();
        if (prefix != null && !prefix.isEmpty()) {
            prefixes.add(prefix);
        }
        if (!"?".equals(prefix)) {
            prefixes.add("?");
        }
        boolean stripped = true;
        while (!text.isEmpty() && stripped) {
            stripped = false;
            for (String p : prefixes) {
                if (!p.isEmpty() && text.startsWith(p)) {
                    text = text.substring(p.length()).strip();
                    stripped = true;
                    break;
                }
            }
        }
        return text;
    }

    public static String normalizeShortcutName(String name, String prefix) {
        return stripShortcutPrefix(name, prefix).toLowerCase(Locale.ROOT);
    }

    public static Set<String> reservedNames(String prefix) {
        Set<String> names = new LinkedHashSet<>(RESERVED_DEFAULT_NAMES);
        for (String word : ALL_COMMAND_WORDS) {
            names.add(normalizeShortcutName(word, prefix));
        }
        names.remove("");
        return names;
    }

    /** 검증 성공 시 null, 실패 시 사용자에게 보여 줄 오류 메시지. */
    public static String validateShortcutName(String name, BotConfig cfg) {
        String display = stripShortcutPrefix(name, cfg.prefix);
        if (display.isEmpty() || normalizeShortcutName(display, cfg.prefix).isEmpty()) {
            return "단축어 이름을 입력해 주세요. 예: `" + cfg.prefix + "단축어 설정 N 엔믹스 노래`";
        }
        for (int i = 0; i < display.length(); i++) {
            if (Character.isWhitespace(display.charAt(i))) {
                return "단축어 이름에는 공백을 넣을 수 없어요. (" + SHORTCUT_NAME_MAX_LENGTH + "자 이내 한 단어)";
            }
        }
        if (display.length() > SHORTCUT_NAME_MAX_LENGTH) {
            return "단축어 이름은 " + SHORTCUT_NAME_MAX_LENGTH + "자 이내로 입력해 주세요.";
        }
        if (reservedNames(cfg.prefix).contains(normalizeShortcutName(display, cfg.prefix))) {
            return "`" + display + "` 은(는) 이미 있는 명령어라 단축어 이름으로 쓸 수 없어요.";
        }
        return null;
    }

    /** `.shortcuts.json` 을 읽는다. 없거나 깨져 있으면 빈 저장소로 시작한다. */
    public static JsonObject read(Path path) {
        JsonObject data = Json.readFile(path);
        if (data == null) {
            data = new JsonObject();
        }
        JsonObject usersIn = Json.object(data, "users");
        JsonObject usersOut = new JsonObject();
        if (usersIn != null) {
            for (String userKey : usersIn.keySet()) {
                JsonElement entriesEl = usersIn.get(userKey);
                if (entriesEl == null || !entriesEl.isJsonObject()) {
                    continue;
                }
                JsonObject entriesIn = entriesEl.getAsJsonObject();
                JsonObject entriesOut = new JsonObject();
                for (String key : entriesIn.keySet()) {
                    JsonElement entryEl = entriesIn.get(key);
                    if (entryEl == null || !entryEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject entry = entryEl.getAsJsonObject();
                    String display = Json.str(entry, "name");
                    String query = Json.str(entry, "query");
                    if (key.strip().isEmpty() || display.isEmpty() || query.isEmpty()) {
                        continue;
                    }
                    JsonObject cleaned = new JsonObject();
                    cleaned.addProperty("name", display);
                    cleaned.addProperty("query", query);
                    entriesOut.add(key, cleaned);
                }
                if (entriesOut.size() > 0) {
                    usersOut.add(userKey, entriesOut);
                }
            }
        }
        JsonObject result = new JsonObject();
        result.add("users", usersOut);
        return result;
    }

    public static boolean write(Path path, JsonObject data) {
        JsonObject payload = new JsonObject();
        JsonObject users = Json.object(data, "users");
        payload.add("users", users != null ? users : new JsonObject());
        return Json.writeFile(path, payload);
    }

    public static JsonObject getUserShortcuts(JsonObject data, String userId) {
        JsonObject users = Json.object(data, "users");
        if (users == null || userId == null || !users.has(userId) || !users.get(userId).isJsonObject()) {
            return new JsonObject();
        }
        return users.getAsJsonObject(userId);
    }

    /** 사용자 단축어에서 이름으로 검색어를 찾는다. 없으면 null. 반환: {"name","query"} */
    public static JsonObject lookup(JsonObject data, String userId, String name, String prefix) {
        String key = normalizeShortcutName(name, prefix);
        if (key.isEmpty()) {
            return null;
        }
        JsonObject entries = getUserShortcuts(data, userId);
        if (!entries.has(key) || !entries.get(key).isJsonObject()) {
            return null;
        }
        JsonObject entry = entries.getAsJsonObject(key);
        String query = Json.str(entry, "query");
        if (query.isEmpty()) {
            return null;
        }
        JsonObject result = new JsonObject();
        String display = Json.str(entry, "name");
        result.addProperty("name", display.isEmpty() ? key : display);
        result.addProperty("query", query);
        return result;
    }

    /**
     * 단축어 관리 대상 앞부분에서 사용자 ID 를 떼어 낸다.
     * `<@123...>`·`<@!123...>` 멘션 또는 공백/끝으로 구분된 15~22자리 숫자만 사용자 ID 로 본다.
     */
    public static TargetResult extractShortcutTarget(String text) {
        String raw = text == null ? "" : text.strip();
        Matcher mention = TARGET_MENTION_RE.matcher(raw);
        if (mention.find() && mention.start() == 0) {
            return new TargetResult(mention.group(1), raw.substring(mention.end()).strip());
        }
        Matcher numeric = TARGET_ID_RE.matcher(raw);
        if (numeric.find() && numeric.start() == 0) {
            return new TargetResult(numeric.group(1), raw.substring(numeric.end()).strip());
        }
        return new TargetResult(null, raw);
    }

    /** 서버에서 administrator · manage_guild 권한이 있는지 */
    public static boolean isGuildManager(Member member) {
        if (member == null) {
            return false;
        }
        Set<Permission> perms = member.getPermissions();
        return perms.contains(Permission.ADMINISTRATOR) || perms.contains(Permission.MANAGE_SERVER);
    }

    private static List<JsonObject> sortedEntries(JsonObject entries) {
        List<JsonObject> list = new ArrayList<>();
        if (entries != null) {
            for (String key : entries.keySet()) {
                JsonElement el = entries.get(key);
                if (el != null && el.isJsonObject()) {
                    list.add(el.getAsJsonObject());
                }
            }
        }
        list.sort(Comparator.comparing(e -> Json.str(e, "name").toLowerCase(Locale.ROOT)));
        return list;
    }

    public EmbedBuilder buildListEmbed(String ownerLabel, JsonObject entries, boolean withUsage, BotConfig cfg) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(ownerLabel + "님의 단축어")
                .setColor(BotConfig.COLOR_PLAYING);
        List<String> lines = new ArrayList<>();
        for (JsonObject entry : sortedEntries(entries)) {
            String display = Format.safePlainText(Json.str(entry, "name"), 40);
            String query = Format.safePlainText(Json.str(entry, "query"), 100);
            lines.add("`" + cfg.prefix + display + "` -> " + query);
        }
        String description = lines.isEmpty() ? SHORTCUT_EMPTY_MESSAGE : String.join("\n", lines);
        embed.setDescription(Format.clip(description, 4000));
        if (withUsage) {
            embed.addField("사용법", Format.clipEmbedValue(usageLines(cfg.prefix)), false);
        }
        return embed;
    }

    /** 저장된 모든 사용자의 단축어를 모아 보여 주는 임베드. */
    public EmbedBuilder buildAllShortcutsEmbed(JsonObject data, java.util.function.Function<String, String> labelResolver,
                                               BotConfig cfg) {
        EmbedBuilder embed = new EmbedBuilder().setTitle("전체 단축어").setColor(BotConfig.COLOR_PLAYING);
        List<String> blocks = new ArrayList<>();
        JsonObject users = Json.object(data, "users");
        if (users != null) {
            List<String> ids = new ArrayList<>(users.keySet());
            ids.sort(String::compareTo);
            for (String rawId : ids) {
                JsonObject entries = getUserShortcuts(data, rawId);
                if (entries.size() == 0) {
                    continue;
                }
                List<String> lines = new ArrayList<>();
                lines.add("**" + labelResolver.apply(rawId) + "**");
                for (JsonObject entry : sortedEntries(entries)) {
                    String display = Format.safePlainText(Json.str(entry, "name"), 40);
                    String query = Format.safePlainText(Json.str(entry, "query"), 100);
                    lines.add("`" + cfg.prefix + display + "` -> " + query);
                }
                blocks.add(String.join("\n", lines));
            }
        }
        String description = blocks.isEmpty() ? SHORTCUT_EMPTY_MESSAGE : String.join("\n\n", blocks);
        embed.setDescription(Format.clip(description, 4000));
        return embed;
    }
}
