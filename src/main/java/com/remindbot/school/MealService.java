package com.remindbot.school;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;

import java.net.http.HttpTimeoutException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 급식 (?급식) — NEIS 급식 API 로 오늘의 중식 메뉴만 조회한다. (bot.py 의 Meal 파트 이식)
 */
public final class MealService {
    private static final String NEIS_MEAL_URL = "https://open.neis.go.kr/hub/mealServiceDietInfo";
    public static final String MEAL_EMPTY_MESSAGE = "오늘은 등록된 급식이 없어요. (주말·방학·휴교일)";
    public static final String MEAL_ERROR_MESSAGE = "급식 정보를 불러오지 못했어요.";
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private static final Pattern ALLERGY_NUMBER_RE = Pattern.compile("\\s*\\(\\s*(?:\\d+\\s*\\.\\s*)*\\d+\\s*\\.?\\s*\\)");
    private static final Pattern BR_TAG_RE = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");

    /** 중1이 좋아할 만한 급식 메뉴 키워드 (이모지 대신 ★ 표시를 붙인다) */
    private static final String[] FAVORITE_MEAL_KEYWORDS = {
        "돈까스", "돈가스", "치즈까스", "치킨", "닭강정", "탕수육", "깐풍기", "유린기", "제육", "불고기", "삼겹", "오겹", "갈비", "떡갈비", "함박",
        "스테이크", "소시지", "소세지", "비엔나", "핫도그", "치즈", "샤브", "한우", "너겟", "텐더", "카츠", "타코야키", "타코야끼", "규동", "덮밥",
        "폭립", "보쌈", "훈제오리", "떡볶이", "라볶이", "짜장", "짬뽕", "우동", "볶음우동", "스파게티", "파스타", "라면", "피자", "햄버거", "버거",
        "샌드위치", "토스트", "브리또", "만두", "군만두", "물만두", "튀김", "김말이", "감자튀김", "포테이토", "웨지", "핫바", "어묵바", "볶음밥",
        "오므라이스", "카레", "맛탕", "케이크", "케익", "초코", "브라우니", "쿠키", "마카롱", "와플", "크로플", "도넛", "츄러스", "푸딩", "젤리",
        "아이스크림", "빙수", "요거트", "요구르트", "에이드", "스무디", "주스", "딸기우유", "바나나우유", "커피우유", "맛우유",
    };
    private static final String[] FAVORITE_MEAL_EXCLUDE_KEYWORDS = {
        "김치", "깍두기", "석박지", "무침", "나물", "흰우유", "두유",
    };

    public static class MealException extends Exception {
        public MealException(String message) {
            super(message);
        }
    }

    private final BotConfig config;

    public MealService(BotConfig config) {
        this.config = config;
    }

    public String buildMealUrl(String ymd) {
        String target = (ymd == null || ymd.isEmpty()) ? LocalDate.now(BotConfig.KST).format(YMD) : ymd;
        return NEIS_MEAL_URL + "?Type=json"
                + "&ATPT_OFCDC_SC_CODE=" + Http.quotePlus(config.neisOfficeCode)
                + "&SD_SCHUL_CODE=" + Http.quotePlus(config.neisSchoolCode)
                + "&MLSV_YMD=" + Http.quotePlus(target);
    }

    /** NEIS 메뉴의 알레르기 번호 표시(예: `(1.2.5.6.)`)를 떼어 낸다. */
    public static String stripAllergyNumbers(String text) {
        String cleaned = ALLERGY_NUMBER_RE.matcher(text == null ? "" : text).replaceAll("");
        return SPACE_RE.matcher(cleaned).replaceAll(" ").strip();
    }

    /** 급식 메뉴 한 줄이 중1이 좋아할 만한 메뉴인지 판단한다. */
    public static boolean isFavoriteMealItem(String item) {
        String text = SPACE_RE.matcher(item == null ? "" : item).replaceAll("");
        if (text.isEmpty()) {
            return false;
        }
        for (String word : FAVORITE_MEAL_EXCLUDE_KEYWORDS) {
            if (text.contains(word)) {
                return false;
            }
        }
        for (String word : FAVORITE_MEAL_KEYWORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** 좋아할 만한 급식 메뉴면 ★ 표시를 붙인 굵은 글씨로 돌려준다. */
    public static String highlightFavoriteMealItem(String item) {
        String cleaned = item == null ? "" : item.strip();
        if (cleaned.isEmpty()) {
            return cleaned;
        }
        if (isFavoriteMealItem(cleaned)) {
            return "★ **" + cleaned + "**";
        }
        return cleaned;
    }

    public static String formatMealLines(List<String> menu) {
        if (menu == null || menu.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (String item : menu) {
            if (item != null && !item.strip().isEmpty()) {
                lines.add(highlightFavoriteMealItem(item));
            }
        }
        return String.join("\n", lines);
    }

    private static String neisResultCode(JsonObject payload) {
        if (payload == null) {
            return null;
        }
        JsonObject topResult = Json.object(payload, "RESULT");
        if (topResult != null) {
            String code = Json.str(topResult, "CODE");
            if (!code.isEmpty()) {
                return code.toUpperCase();
            }
        }
        JsonArray sections = Json.array(payload, "mealServiceDietInfo");
        if (sections != null) {
            for (JsonElement sectionEl : sections) {
                if (sectionEl == null || !sectionEl.isJsonObject()) {
                    continue;
                }
                JsonArray head = Json.array(sectionEl.getAsJsonObject(), "head");
                if (head == null) {
                    continue;
                }
                for (JsonElement itemEl : head) {
                    if (itemEl == null || !itemEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject result = Json.object(itemEl.getAsJsonObject(), "RESULT");
                    if (result != null) {
                        String code = Json.str(result, "CODE");
                        if (!code.isEmpty()) {
                            return code.toUpperCase();
                        }
                    }
                }
            }
        }
        return null;
    }

    /** NEIS 급식 응답에서 오늘의 중식 메뉴를 뽑는다. 급식이 없으면(INFO-200) null. */
    public static List<String> parseMealPayload(JsonObject payload) {
        if (payload == null) {
            return null;
        }
        JsonObject topResult = Json.object(payload, "RESULT");
        if (topResult != null && Json.str(topResult, "CODE").equalsIgnoreCase("INFO-200")) {
            return null;
        }
        JsonArray sections = Json.array(payload, "mealServiceDietInfo");
        if (sections == null) {
            return null;
        }
        List<JsonObject> rows = new ArrayList<>();
        for (JsonElement sectionEl : sections) {
            if (sectionEl == null || !sectionEl.isJsonObject()) {
                continue;
            }
            JsonObject section = sectionEl.getAsJsonObject();
            JsonArray head = Json.array(section, "head");
            if (head != null) {
                for (JsonElement itemEl : head) {
                    if (itemEl == null || !itemEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject result = Json.object(itemEl.getAsJsonObject(), "RESULT");
                    if (result != null && Json.str(result, "CODE").equalsIgnoreCase("INFO-200")) {
                        return null;
                    }
                }
            }
            JsonArray row = Json.array(section, "row");
            if (row != null) {
                for (JsonElement r : row) {
                    if (r != null && r.isJsonObject()) {
                        rows.add(r.getAsJsonObject());
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            return null;
        }
        JsonObject chosen = null;
        for (JsonObject row : rows) {
            if (Json.str(row, "MMEAL_SC_CODE").equals("2")) {
                chosen = row;
                break;
            }
        }
        if (chosen == null) {
            chosen = rows.get(0);
        }
        String dishText = Json.str(chosen, "DDISH_NM");
        List<String> lines = new ArrayList<>();
        for (String part : BR_TAG_RE.split(dishText)) {
            String item = stripAllergyNumbers(part);
            if (!item.isEmpty()) {
                lines.add(item);
            }
        }
        return lines.isEmpty() ? null : lines;
    }

    /**
     * 오늘(KST) 급식 메뉴만 NEIS API 에서 가져온다.
     * 급식이 없으면 null, 요청·응답이 실패하면 MealException.
     */
    public List<String> fetchNeisMeal(LocalDate date) throws MealException {
        String target = (date == null ? LocalDate.now(BotConfig.KST) : date).format(YMD);
        Http.Response response;
        try {
            response = Http.get(buildMealUrl(target), 15);
        } catch (HttpTimeoutException e) {
            throw new MealException(MEAL_ERROR_MESSAGE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MealException(MEAL_ERROR_MESSAGE);
        } catch (Exception e) {
            throw new MealException(MEAL_ERROR_MESSAGE);
        }
        if (response.status() != 200) {
            throw new MealException(MEAL_ERROR_MESSAGE);
        }
        JsonObject payload = Json.parseObject(response.body());
        if (payload == null) {
            throw new MealException(MEAL_ERROR_MESSAGE);
        }
        String code = neisResultCode(payload);
        if (code != null && !code.equals("INFO-000") && !code.equals("INFO-200")) {
            throw new MealException(MEAL_ERROR_MESSAGE);
        }
        return parseMealPayload(payload);
    }

    /** 급식 메뉴 임베드 — 이모지 없는 깔끔한 텍스트 스타일. 급식 메뉴만 담는다. */
    public EmbedBuilder buildMealEmbed(List<String> menu, LocalDate date, boolean failed) {
        LocalDate target = date == null ? LocalDate.now(BotConfig.KST) : date;
        String title = Format.formatKoreanDate(target) + " " + config.schoolName + " 급식";
        String description;
        if (failed) {
            description = MEAL_ERROR_MESSAGE;
        } else {
            description = formatMealLines(menu);
            if (description.isEmpty()) {
                description = MEAL_EMPTY_MESSAGE;
            }
        }
        return new EmbedBuilder()
                .setTitle(title)
                .setDescription(Format.clip(description, 4096))
                .setColor(BotConfig.COLOR_PLAYING);
    }
}
