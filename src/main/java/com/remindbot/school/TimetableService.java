package com.remindbot.school;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 시간표 (?시간표 · ?시간표 내일) — kschoolinfo(1순위) → NEIS(대체) 순서로 조회한다.
 * (bot.py 의 Timetable 파트 이식)
 */
public final class TimetableService {
    private static final String KSCHOOLINFO_TIMETABLE_URL = "https://kschoolinfo.com/api/v1/timetable";
    private static final String NEIS_TIMETABLE_URL = "https://open.neis.go.kr/hub/misTimetable";
    public static final String TIMETABLE_EMPTY_MESSAGE = "등록된 시간표가 없어요. (주말·방학·휴교일)";
    public static final String TIMETABLE_ERROR_MESSAGE = "시간표를 불러오지 못했어요.";
    public static final String BRIEFING_TIMETABLE_EMPTY_MESSAGE = "등록된 시간표가 없어요.";
    public static final String BRIEFING_TIMETABLE_ERROR_MESSAGE = "시간표를 불러오지 못했어요.";

    private static final String[] HOLIDAY_SUBJECT_SUFFIXES = {"휴업일", "휴무일", "휴일"};
    private static final String[] HOLIDAY_SUBJECT_WORDS = {"방학", "개교기념일", "재량휴업", "공휴일"};
    private static final Pattern SPACE_RE = Pattern.compile("\\s+");
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    public record TimetableEntry(int period, String subject) {}

    public static class TimetableException extends Exception {
        public TimetableException(String message) {
            super(message);
        }
    }

    private final BotConfig config;

    public TimetableService(BotConfig config) {
        this.config = config;
    }

    /** 토요휴업일·방학·공휴일처럼 수업이 없는 날 표시만 담긴 과목인지 판단한다. */
    public static boolean isPlaceholderSubject(String subject) {
        String text = SPACE_RE.matcher(subject == null ? "" : subject).replaceAll("");
        if (text.isEmpty()) {
            return true;
        }
        for (String suffix : HOLIDAY_SUBJECT_SUFFIXES) {
            if (text.endsWith(suffix)) {
                return true;
            }
        }
        for (String word : HOLIDAY_SUBJECT_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** kschoolinfo 시간표 API(1순위) URL을 만든다. dateStr 은 YYYYMMDD. */
    public String buildTimetableUrl(String dateStr) {
        return KSCHOOLINFO_TIMETABLE_URL
                + "?eduCode=" + Http.quotePlus(config.neisOfficeCode)
                + "&schoolCode=" + Http.quotePlus(config.neisSchoolCode)
                + "&grade=" + Http.quotePlus(config.schoolGrade)
                + "&class=" + Http.quotePlus(config.schoolClass)
                + "&date=" + Http.quotePlus(dateStr);
    }

    /** NEIS 시간표 API(대체) URL을 만든다. NEIS_API_KEY 가 있으면 KEY 로 붙인다. */
    public String buildNeisTimetableUrl(String dateStr) {
        StringBuilder sb = new StringBuilder(NEIS_TIMETABLE_URL);
        sb.append("?Type=json&pIndex=1&pSize=20");
        sb.append("&ATPT_OFCDC_SC_CODE=").append(Http.quotePlus(config.neisOfficeCode));
        sb.append("&SD_SCHUL_CODE=").append(Http.quotePlus(config.neisSchoolCode));
        sb.append("&AY=").append(Http.quotePlus(dateStr.substring(0, 4)));
        sb.append("&ALL_TI_YMD=").append(Http.quotePlus(dateStr));
        sb.append("&GRADE=").append(Http.quotePlus(config.schoolGrade));
        sb.append("&CLASS_NM=").append(Http.quotePlus(config.schoolClass));
        if (config.neisApiKey != null && !config.neisApiKey.isEmpty()) {
            sb.append("&KEY=").append(Http.quotePlus(config.neisApiKey));
        }
        return sb.toString();
    }

    /** kschoolinfo 응답에서 (교시, 과목) 목록을 교시 순으로 뽑는다. */
    public static List<TimetableEntry> parseKschoolinfoTimetable(JsonObject payload) {
        List<TimetableEntry> entries = new ArrayList<>();
        if (payload == null) {
            return entries;
        }
        if (!payload.has("ok") || payload.get("ok").isJsonNull() || !payload.get("ok").getAsBoolean()) {
            return entries;
        }
        JsonArray rows = Json.array(payload, "data");
        if (rows == null) {
            return entries;
        }
        for (JsonElement rowEl : rows) {
            if (rowEl == null || !rowEl.isJsonObject()) {
                continue;
            }
            JsonObject row = rowEl.getAsJsonObject();
            String subject = Json.str(row, "subject");
            if (subject.isEmpty() || isPlaceholderSubject(subject)) {
                continue;
            }
            Long period = Json.longOrNull(row, "period");
            if (period == null) {
                continue;
            }
            entries.add(new TimetableEntry(period.intValue(), subject));
        }
        entries.sort(Comparator.comparingInt(TimetableEntry::period).thenComparing(TimetableEntry::subject));
        return entries;
    }

    private static String neisTimetableResultCode(JsonObject payload) {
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
        JsonArray sections = Json.array(payload, "misTimetable");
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

    /** NEIS misTimetable 응답에서 (교시, 과목) 목록을 교시 순으로 뽑는다. */
    public static List<TimetableEntry> parseNeisTimetable(JsonObject payload) {
        List<TimetableEntry> entries = new ArrayList<>();
        if (payload == null) {
            return entries;
        }
        JsonArray sections = Json.array(payload, "misTimetable");
        if (sections == null) {
            return entries;
        }
        for (JsonElement sectionEl : sections) {
            if (sectionEl == null || !sectionEl.isJsonObject()) {
                continue;
            }
            JsonArray rows = Json.array(sectionEl.getAsJsonObject(), "row");
            if (rows == null) {
                continue;
            }
            for (JsonElement rowEl : rows) {
                if (rowEl == null || !rowEl.isJsonObject()) {
                    continue;
                }
                JsonObject row = rowEl.getAsJsonObject();
                String subject = Json.str(row, "ITRT_CNTNT");
                if (subject.isEmpty() || isPlaceholderSubject(subject)) {
                    continue;
                }
                Long period = Json.longOrNull(row, "PERIO");
                if (period == null) {
                    period = Json.longOrNull(row, "PERIOD");
                }
                if (period == null) {
                    continue;
                }
                entries.add(new TimetableEntry(period.intValue(), subject));
            }
        }
        entries.sort(Comparator.comparingInt(TimetableEntry::period).thenComparing(TimetableEntry::subject));
        return entries;
    }

    /** 시간표 (교시, 과목) 목록을 `1교시 수학` 형태의 줄바꿈 텍스트로 만든다. */
    public static String formatTimetableLines(List<TimetableEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (TimetableEntry entry : entries) {
            if (entry == null || entry.subject() == null) {
                continue;
            }
            String subjectText = entry.subject().strip();
            if (subjectText.isEmpty()) {
                continue;
            }
            lines.add(entry.period() + "교시 " + subjectText);
        }
        return String.join("\n", lines);
    }

    /**
     * 오늘(KST) 시간표를 kschoolinfo → NEIS 순서로 가져온다.
     * 주말·방학·휴교일처럼 등록된 시간표가 없으면 빈 목록, 두 곳 모두 실패하면 TimetableException.
     */
    public List<TimetableEntry> fetchTimetable(LocalDate date) throws TimetableException {
        LocalDate target = date == null ? LocalDate.now(BotConfig.KST) : date;
        String dateStr = target.format(YMD);

        try {
            Http.Response primary = Http.get(buildTimetableUrl(dateStr), 10);
            if (primary.status() == 200) {
                JsonObject payload = Json.parseObject(primary.body());
                if (payload != null && payload.has("ok") && !payload.get("ok").isJsonNull()
                        && payload.get("ok").getAsBoolean()) {
                    return parseKschoolinfoTimetable(payload);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // NEIS 로 대체
        }

        try {
            Http.Response secondary = Http.get(buildNeisTimetableUrl(dateStr), 10);
            if (secondary.status() != 200) {
                throw new TimetableException(TIMETABLE_ERROR_MESSAGE);
            }
            JsonObject payload = Json.parseObject(secondary.body());
            if (payload == null) {
                throw new TimetableException(TIMETABLE_ERROR_MESSAGE);
            }
            String code = neisTimetableResultCode(payload);
            if (code != null && !code.equals("INFO-000") && !code.equals("INFO-200")) {
                throw new TimetableException(TIMETABLE_ERROR_MESSAGE);
            }
            return parseNeisTimetable(payload);
        } catch (TimetableException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TimetableException(TIMETABLE_ERROR_MESSAGE);
        } catch (Exception e) {
            throw new TimetableException(TIMETABLE_ERROR_MESSAGE);
        }
    }

    /** 시간표 임베드 — 이모지 없는 깔끔한 텍스트 스타일. 시간표만 담는다. */
    public EmbedBuilder buildTimetableEmbed(List<TimetableEntry> entries, LocalDate date, boolean failed) {
        LocalDate target = date == null ? LocalDate.now(BotConfig.KST) : date;
        String title = Format.formatKoreanDate(target) + " " + config.schoolName + " "
                + config.schoolGrade + "학년 " + config.schoolClass + "반 시간표";
        String description;
        if (failed) {
            description = TIMETABLE_ERROR_MESSAGE;
        } else {
            description = formatTimetableLines(entries);
            if (description.isEmpty()) {
                description = TIMETABLE_EMPTY_MESSAGE;
            }
        }
        return new EmbedBuilder()
                .setTitle(title)
                .setDescription(Format.clip(description, 4096))
                .setColor(BotConfig.COLOR_PLAYING);
    }
}
