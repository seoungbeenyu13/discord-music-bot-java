package com.remindbot.briefing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.school.MealService;
import com.remindbot.school.TimetableService;
import com.remindbot.school.TimetableService.TimetableEntry;
import com.remindbot.util.Format;
import com.remindbot.util.Http;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.net.http.HttpTimeoutException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 아침 브리핑 (?브리핑 · ?브리핑설정) — 춘천 날씨·미세먼지·급식·시간표·주요 뉴스.
 * (bot.py 의 Briefing 파트 이식)
 */
public final class BriefingService {
    private static final double WEATHER_LATITUDE = 37.8813;
    private static final double WEATHER_LONGITUDE = 127.7298;
    private static final String OPEN_METEO_WEATHER_URL = "https://api.open-meteo.com/v1/forecast";
    private static final String OPEN_METEO_AIR_URL = "https://air-quality-api.open-meteo.com/v1/air-quality";
    private static final String NEWS_RSS_URL = "https://news.google.com/rss?hl=ko&gl=KR&ceid=KR:ko";
    private static final String NEWS_USER_AGENT = "Mozilla/5.0";
    private static final int MAX_BRIEFING_NEWS = 4;
    private static final int NEWS_TITLE_LIMIT = 80;
    private static final int NEWS_FIELD_CHAR_BUDGET = 1000;
    public static final int WINDOW_MINUTES = 5;
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    public static final String BRIEFING_MEAL_EMPTY_MESSAGE = "오늘은 등록된 급식이 없어요. (주말·방학·휴교일)";
    public static final String BRIEFING_WEATHER_ERROR_MESSAGE = "날씨 정보를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.";
    public static final String BRIEFING_AIR_ERROR_MESSAGE = "미세먼지 정보를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.";
    public static final String BRIEFING_MEAL_ERROR_MESSAGE = "급식 정보를 불러오지 못했어요. 잠시 후 다시 시도해 주세요.";
    public static final String BRIEFING_NEWS_ERROR_MESSAGE = "뉴스를 불러오지 못했어요.";
    public static final String BRIEFING_NEWS_EMPTY_MESSAGE = "표시할 주요 뉴스가 없어요.";
    public static final String BRIEFING_GENERIC_ERROR_MESSAGE = "브리핑을 불러오는 중 문제가 생겼어요. 잠시 후 다시 시도해 주세요.";

    private static final List<String> BRIEFING_DISABLE_WORDS =
            List.of("해제", "끄기", "삭제", "비활성화", "없음", "off", "disable");
    private static final List<String> BRIEFING_DEFAULT_WORDS =
            List.of("", "켜기", "설정", "on", "enable");

    private static final Pattern SPACE_RE = Pattern.compile("\\s+");

    private static final Map<Integer, String> WMO_WEATHER_CODES = Map.ofEntries(
            Map.entry(0, "맑음"), Map.entry(1, "대체로 맑음"), Map.entry(2, "구름 많음"), Map.entry(3, "흐림"),
            Map.entry(45, "안개"), Map.entry(48, "안개"),
            Map.entry(51, "이슬비"), Map.entry(53, "이슬비"), Map.entry(55, "이슬비"),
            Map.entry(56, "어는 이슬비"), Map.entry(57, "어는 이슬비"),
            Map.entry(61, "비"), Map.entry(63, "비"), Map.entry(65, "비"),
            Map.entry(66, "어는 비"), Map.entry(67, "어는 비"),
            Map.entry(71, "눈"), Map.entry(73, "눈"), Map.entry(75, "눈"), Map.entry(77, "눈"),
            Map.entry(80, "소나기"), Map.entry(81, "소나기"), Map.entry(82, "소나기"),
            Map.entry(85, "눈 소나기"), Map.entry(86, "눈 소나기"),
            Map.entry(95, "천둥번개"), Map.entry(96, "천둥번개"), Map.entry(99, "천둥번개"));

    private final BotConfig config;
    private final MealService mealService;
    private final TimetableService timetableService;
    private final ExecutorService pool = Executors.newFixedThreadPool(5, r -> {
        Thread t = new Thread(r, "briefing-worker");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean schedulerStarted = new AtomicBoolean(false);

    public BriefingService(BotConfig config, MealService mealService, TimetableService timetableService) {
        this.config = config;
        this.mealService = mealService;
        this.timetableService = timetableService;
    }

    // ----- 데이터 모델 -----

    public static class WeatherInfo {
        public Double temperature;
        public Double apparentTemperature;
        public Integer weatherCode;
        public Double tempMax;
        public Double tempMin;
        public Double precipitationProbability;
    }

    public static class AirQualityInfo {
        public Double pm10;
        public Double pm2_5;
    }

    public record NewsItem(String title, String link) {}

    public static class BriefingData {
        public WeatherInfo weather = null;
        public AirQualityInfo airQuality = null;
        public List<String> mealMenu = null;
        public List<TimetableEntry> timetable = null;
        public List<NewsItem> news = new ArrayList<>();
        public boolean weatherFailed = false;
        public boolean airFailed = false;
        public boolean mealFailed = false;
        public boolean timetableFailed = false;
        public boolean newsFailed = false;
    }

    public record BriefingTimeOption(String action, Integer hour, Integer minute, String error) {
        public boolean isSet() {
            return "set".equals(action);
        }

        public boolean isOff() {
            return "off".equals(action);
        }

        public boolean isError() {
            return "error".equals(action);
        }
    }

    // ----- 파싱/포매팅 도우미 -----

    public static String weatherCodeToKorean(Integer code) {
        if (code == null) {
            return "알 수 없음";
        }
        return WMO_WEATHER_CODES.getOrDefault(code, "알 수 없음");
    }

    public static String pm10Grade(Double value) {
        if (value == null) {
            return "정보 없음";
        }
        if (value <= 30) {
            return "좋음";
        }
        if (value <= 80) {
            return "보통";
        }
        if (value <= 150) {
            return "나쁨";
        }
        return "매우 나쁨";
    }

    public static String pm2_5Grade(Double value) {
        if (value == null) {
            return "정보 없음";
        }
        if (value <= 15) {
            return "좋음";
        }
        if (value <= 35) {
            return "보통";
        }
        if (value <= 75) {
            return "나쁨";
        }
        return "매우 나쁨";
    }

    private static Double firstDailyValue(JsonObject daily, String key) {
        if (daily == null || !daily.has(key)) {
            return null;
        }
        JsonElement el = daily.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() == 0) {
                return null;
            }
            return Json.coerceDouble(arr.get(0));
        }
        return Json.coerceDouble(el);
    }

    public static WeatherInfo parseWeatherPayload(JsonObject payload) {
        if (payload == null) {
            return null;
        }
        JsonObject current = Json.object(payload, "current");
        JsonObject daily = Json.object(payload, "daily");
        if (current == null || daily == null) {
            return null;
        }
        Double temperature = Json.doubleOrNull(current, "temperature_2m");
        Double apparent = Json.doubleOrNull(current, "apparent_temperature");
        Double codeNum = Json.doubleOrNull(current, "weather_code");
        if (temperature == null && apparent == null && codeNum == null) {
            return null;
        }
        WeatherInfo info = new WeatherInfo();
        info.temperature = temperature;
        info.apparentTemperature = apparent;
        info.weatherCode = codeNum == null ? null : (int) Math.round(codeNum);
        info.tempMax = firstDailyValue(daily, "temperature_2m_max");
        info.tempMin = firstDailyValue(daily, "temperature_2m_min");
        info.precipitationProbability = firstDailyValue(daily, "precipitation_probability_max");
        return info;
    }

    public static AirQualityInfo parseAirQualityPayload(JsonObject payload) {
        if (payload == null) {
            return null;
        }
        JsonObject current = Json.object(payload, "current");
        if (current == null) {
            return null;
        }
        Double pm10 = Json.doubleOrNull(current, "pm10");
        Double pm2_5 = Json.doubleOrNull(current, "pm2_5");
        if (pm10 == null && pm2_5 == null) {
            return null;
        }
        AirQualityInfo info = new AirQualityInfo();
        info.pm10 = pm10;
        info.pm2_5 = pm2_5;
        return info;
    }

    /** Google News 한국 RSS XML 에서 상위 기사(제목·링크)를 뽑는다. XML 이 깨져 있으면 null. */
    public static List<NewsItem> parseNewsRss(String xmlText, int limit) {
        if (xmlText == null || xmlText.strip().isEmpty()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            Document doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xmlText)));
            NodeList channels = doc.getElementsByTagName("channel");
            if (channels.getLength() == 0) {
                return null;
            }
            Element channel = (Element) channels.item(0);
            NodeList items = channel.getElementsByTagName("item");
            List<NewsItem> result = new ArrayList<>();
            for (int i = 0; i < items.getLength() && result.size() < limit; i++) {
                Node node = items.item(i);
                if (node.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                Element item = (Element) node;
                String title = SPACE_RE.matcher(childText(item, "title")).replaceAll(" ").strip();
                if (title.isEmpty()) {
                    continue;
                }
                String link = childText(item, "link").strip();
                result.add(new NewsItem(title, link));
            }
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    private static String childText(Element parent, String tagName) {
        NodeList list = parent.getElementsByTagName(tagName);
        if (list.getLength() == 0) {
            return "";
        }
        String text = list.item(0).getTextContent();
        return text == null ? "" : text;
    }

    /** 주요 뉴스 목록을 임베드 필드용 텍스트로 만든다. (글자 예산 1000자) */
    public static String formatNewsText(List<NewsItem> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        List<NewsItem> selected = new ArrayList<>();
        for (NewsItem item : items) {
            if (item == null || item.title() == null) {
                continue;
            }
            String clean = SPACE_RE.matcher(item.title()).replaceAll(" ").strip();
            if (clean.isEmpty()) {
                continue;
            }
            selected.add(item);
            if (selected.size() >= MAX_BRIEFING_NEWS) {
                break;
            }
        }
        if (selected.isEmpty()) {
            return "";
        }
        List<String> plainLines = new ArrayList<>();
        List<String> linkedLines = new ArrayList<>();
        for (int i = 0; i < selected.size(); i++) {
            NewsItem item = selected.get(i);
            int index = i + 1;
            String title = Format.safeTitle(item.title(), NEWS_TITLE_LIMIT);
            String plainLine = index + ". " + title;
            String link = Format.sanitizeNewsLink(item.link());
            plainLines.add(plainLine);
            linkedLines.add(link.isEmpty() ? null : index + ". [" + title + "](" + link + ")");
        }
        while (plainLines.size() > 1 && String.join("\n", plainLines).length() > NEWS_FIELD_CHAR_BUDGET) {
            plainLines.remove(plainLines.size() - 1);
            linkedLines.remove(linkedLines.size() - 1);
        }
        List<String> lines = new ArrayList<>(plainLines);
        for (int i = 0; i < linkedLines.size(); i++) {
            String linked = linkedLines.get(i);
            if (linked == null) {
                continue;
            }
            List<String> candidate = new ArrayList<>(lines);
            candidate.set(i, linked);
            if (String.join("\n", candidate).length() <= NEWS_FIELD_CHAR_BUDGET) {
                lines = candidate;
            }
        }
        String joined = String.join("\n", lines);
        return joined.length() > NEWS_FIELD_CHAR_BUDGET ? joined.substring(0, NEWS_FIELD_CHAR_BUDGET) : joined;
    }

    public String buildWeatherUrl() {
        return OPEN_METEO_WEATHER_URL
                + "?latitude=" + WEATHER_LATITUDE
                + "&longitude=" + WEATHER_LONGITUDE
                + "&current=temperature_2m,apparent_temperature,weather_code"
                + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                + "&timezone=Asia/Seoul"
                + "&forecast_days=1";
    }

    public String buildAirQualityUrl() {
        return OPEN_METEO_AIR_URL
                + "?latitude=" + WEATHER_LATITUDE
                + "&longitude=" + WEATHER_LONGITUDE
                + "&current=pm10,pm2_5"
                + "&timezone=Asia/Seoul";
    }

    public static String formatTemperature(Double value) {
        return value == null ? "-" : String.format(java.util.Locale.ROOT, "%.1f°C", value);
    }

    public static String formatWeatherText(WeatherInfo weather) {
        String status = weatherCodeToKorean(weather.weatherCode);
        String currentLine = "현재 " + formatTemperature(weather.temperature)
                + " · 체감 " + formatTemperature(weather.apparentTemperature)
                + " · " + status;
        String probText = weather.precipitationProbability == null
                ? "-" : Math.round(weather.precipitationProbability) + "%";
        String dailyLine = "최저 " + formatTemperature(weather.tempMin)
                + " / 최고 " + formatTemperature(weather.tempMax)
                + " · 강수확률 " + probText;
        return currentLine + "\n" + dailyLine;
    }

    public static String formatAirQualityText(AirQualityInfo air) {
        String pm10Text = air.pm10 == null
                ? "정보 없음"
                : Math.round(air.pm10) + " (" + pm10Grade(air.pm10) + ")";
        String pm25Text = air.pm2_5 == null
                ? "정보 없음"
                : Math.round(air.pm2_5) + " (" + pm2_5Grade(air.pm2_5) + ")";
        return "미세먼지(PM10) " + pm10Text + " · 초미세먼지(PM2.5) " + pm25Text;
    }

    // ----- 조회 -----

    private List<NewsItem> fetchNewsRss() {
        try {
            Http.Response response = Http.get(NEWS_RSS_URL, Map.of("User-Agent", NEWS_USER_AGENT), 8);
            if (response.status() != 200 || response.body().strip().isEmpty()) {
                return null;
            }
            return parseNewsRss(response.body(), MAX_BRIEFING_NEWS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 춘천 날씨·미세먼지·강원중 급식·시간표·주요 뉴스를 한 번에 조회한다.
     * 실패한 항목은 플래그만 세운다.
     */
    public BriefingData fetchBriefingData(LocalDate date) {
        LocalDate target = date == null ? LocalDate.now(BotConfig.KST) : date;
        BriefingData data = new BriefingData();

        Future<Http.Response> weatherFuture = pool.submit(() -> Http.get(buildWeatherUrl(), 15));
        Future<Http.Response> airFuture = pool.submit(() -> Http.get(buildAirQualityUrl(), 15));
        Future<List<String>> mealFuture = pool.submit(() -> {
            try {
                return mealService.fetchNeisMeal(target);
            } catch (MealService.MealException e) {
                throw new RuntimeException(e);
            }
        });
        Future<List<TimetableEntry>> timetableFuture = pool.submit(() -> {
            try {
                return timetableService.fetchTimetable(target);
            } catch (TimetableService.TimetableException e) {
                throw new RuntimeException(e);
            }
        });
        Future<List<NewsItem>> newsFuture = pool.submit(this::fetchNewsRss);

        try {
            try {
                Http.Response res = weatherFuture.get(20, TimeUnit.SECONDS);
                if (res.status() != 200) {
                    data.weatherFailed = true;
                } else {
                    data.weather = parseWeatherPayload(Json.parseObject(res.body()));
                    if (data.weather == null) {
                        data.weatherFailed = true;
                    }
                }
            } catch (Exception e) {
                data.weatherFailed = true;
            }

            try {
                Http.Response res = airFuture.get(20, TimeUnit.SECONDS);
                if (res.status() != 200) {
                    data.airFailed = true;
                } else {
                    data.airQuality = parseAirQualityPayload(Json.parseObject(res.body()));
                    if (data.airQuality == null) {
                        data.airFailed = true;
                    }
                }
            } catch (Exception e) {
                data.airFailed = true;
            }

            try {
                data.mealMenu = mealFuture.get(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                data.mealFailed = true;
            }

            try {
                data.timetable = timetableFuture.get(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                data.timetableFailed = true;
            }

            try {
                List<NewsItem> news = newsFuture.get(20, TimeUnit.SECONDS);
                if (news == null) {
                    data.newsFailed = true;
                } else {
                    data.news = news;
                }
            } catch (Exception e) {
                data.newsFailed = true;
            }
        } finally {
            weatherFuture.cancel(true);
            airFuture.cancel(true);
            mealFuture.cancel(true);
            timetableFuture.cancel(true);
            newsFuture.cancel(true);
        }
        return data;
    }

    /** 아침 브리핑 임베드 — 이모지 없는 깔끔한 텍스트 스타일. */
    public EmbedBuilder buildBriefingEmbed(BriefingData data, LocalDate date) {
        LocalDate target = date == null ? LocalDate.now(BotConfig.KST) : date;
        String title = Format.formatKoreanDate(target) + " 아침 브리핑";
        EmbedBuilder embed = new EmbedBuilder().setTitle(title).setColor(BotConfig.COLOR_PLAYING);

        String weatherValue = (data.weatherFailed || data.weather == null)
                ? BRIEFING_WEATHER_ERROR_MESSAGE : formatWeatherText(data.weather);
        String airValue = (data.airFailed || data.airQuality == null)
                ? BRIEFING_AIR_ERROR_MESSAGE : formatAirQualityText(data.airQuality);

        String mealValue;
        if (data.mealFailed) {
            mealValue = BRIEFING_MEAL_ERROR_MESSAGE;
        } else if (data.mealMenu != null && !data.mealMenu.isEmpty()) {
            mealValue = MealService.formatMealLines(data.mealMenu);
        } else {
            mealValue = BRIEFING_MEAL_EMPTY_MESSAGE;
        }

        String timetableValue;
        if (data.timetableFailed) {
            timetableValue = TimetableService.BRIEFING_TIMETABLE_ERROR_MESSAGE;
        } else if (data.timetable != null && !data.timetable.isEmpty()) {
            String lines = TimetableService.formatTimetableLines(data.timetable);
            timetableValue = lines.isEmpty() ? TimetableService.BRIEFING_TIMETABLE_EMPTY_MESSAGE : lines;
        } else {
            timetableValue = TimetableService.BRIEFING_TIMETABLE_EMPTY_MESSAGE;
        }

        String newsValue;
        if (data.newsFailed) {
            newsValue = BRIEFING_NEWS_ERROR_MESSAGE;
        } else if (data.news != null && !data.news.isEmpty()) {
            newsValue = formatNewsText(data.news);
            if (newsValue.isEmpty()) {
                newsValue = BRIEFING_NEWS_EMPTY_MESSAGE;
            }
        } else {
            newsValue = BRIEFING_NEWS_EMPTY_MESSAGE;
        }

        embed.addField(config.weatherCityName + " 날씨", Format.clipEmbedValue(weatherValue), false);
        embed.addField("미세먼지", Format.clipEmbedValue(airValue), false);
        embed.addField(config.schoolName + " 급식", Format.clipEmbedValue(mealValue), false);
        embed.addField("오늘 시간표 (" + config.schoolGrade + "학년 " + config.schoolClass + "반)",
                Format.clipEmbedValue(timetableValue), false);
        embed.addField("주요 뉴스", Format.clipEmbedValue(newsValue), false);
        return embed;
    }

    // ----- ?브리핑설정 시각 해석 -----

    public String buildBriefingTimeErrorMessage() {
        String p = config.prefix;
        return "시간을 이해하지 못했어요. 예: `" + p + "브리핑설정 6시`, `" + p + "브리핑설정 6시 30분`, `"
                + p + "브리핑설정 07:20`, `" + p + "브리핑설정 해제`";
    }

    /** (6, 0) -> '오전 6시 00분', (13, 30) -> '오후 1시 30분' */
    public static String formatBriefingTimeKorean(int hour, int minute) {
        String period = hour < 12 ? "오전" : "오후";
        int displayHour = hour % 12 == 0 ? 12 : hour % 12;
        return period + " " + displayHour + "시 " + String.format("%02d", minute) + "분";
    }

    private static final Pattern COLON_RE = Pattern.compile("^(\\d{1,2})\\s*[:：]\\s*(\\d{1,2})$");
    private static final Pattern KOREAN_RE =
            Pattern.compile("^(\\d{1,2})\\s*시(?:\\s*(?:(\\d{1,2})\\s*(?:분)?|(반)))?$");
    private static final Pattern PLAIN_RE = Pattern.compile("^(\\d{1,2})$");

    /**
     * `?브리핑설정` 뒤에 붙은 글자를 시각(시/분) 또는 해제 동작으로 해석한다.
     * - "", "켜기", "설정", "on" -> 기본 시각
     * - "해제", "끄기", "삭제", "off" -> 해제
     * - "6시", "6시 30분", "6시 반", "07:20", "오전 6시", "오후 1시 30분", "6" -> 시각
     */
    public BriefingTimeOption parseBriefingTimeAndMode(String text) {
        String raw = text == null ? "" : text.strip();
        String normalized = SPACE_RE.matcher(raw).replaceAll(" ").toLowerCase();

        if (BRIEFING_DISABLE_WORDS.contains(normalized)) {
            return new BriefingTimeOption("off", null, null, null);
        }
        if (BRIEFING_DEFAULT_WORDS.contains(normalized)) {
            return new BriefingTimeOption("set", config.briefingHour, config.briefingMinute, null);
        }

        String meridiem = null;
        String body = normalized;
        String[][] prefixes = {{"오전", "am"}, {"오후", "pm"}, {"am", "am"}, {"pm", "pm"}};
        for (String[] pair : prefixes) {
            if (body.startsWith(pair[0]) && !pair[0].isEmpty()) {
                meridiem = pair[1];
                body = body.substring(pair[0].length()).strip();
                break;
            }
        }
        if (body.isEmpty()) {
            return new BriefingTimeOption("error", null, null, buildBriefingTimeErrorMessage());
        }

        Integer hour = null;
        Integer minute = null;
        java.util.regex.Matcher colon = COLON_RE.matcher(body);
        if (colon.matches()) {
            hour = Integer.parseInt(colon.group(1));
            minute = Integer.parseInt(colon.group(2));
        } else {
            java.util.regex.Matcher korean = KOREAN_RE.matcher(body);
            if (korean.matches()) {
                hour = Integer.parseInt(korean.group(1));
                if (korean.group(3) != null) {
                    minute = 30;
                } else if (korean.group(2) != null) {
                    minute = Integer.parseInt(korean.group(2));
                } else {
                    minute = 0;
                }
            } else {
                java.util.regex.Matcher plain = PLAIN_RE.matcher(body);
                if (plain.matches()) {
                    hour = Integer.parseInt(plain.group(1));
                    minute = 0;
                }
            }
        }

        if (hour == null || minute == null) {
            return new BriefingTimeOption("error", null, null, buildBriefingTimeErrorMessage());
        }

        if (meridiem != null) {
            if (hour < 0 || hour > 12) {
                return new BriefingTimeOption("error", null, null, buildBriefingTimeErrorMessage());
            }
            if (meridiem.equals("am")) {
                hour = (hour == 12) ? 0 : hour;
            } else {
                hour = (hour == 12) ? 12 : hour + 12;
            }
        }

        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return new BriefingTimeOption("error", null, null, buildBriefingTimeErrorMessage());
        }
        return new BriefingTimeOption("set", hour, minute, null);
    }

    /** 지정한 시각(기본 매일 07:00 KST)과 놓침 보정 창(5분) 안인지 확인한다. */
    public static boolean isBriefingWindow(LocalDateTime nowKst, int hour, int minute) {
        int nowMinutes = nowKst.getHour() * 60 + nowKst.getMinute();
        int startMinutes = hour * 60 + minute;
        int elapsed = ((nowMinutes - startMinutes) % 1440 + 1440) % 1440;
        return elapsed < WINDOW_MINUTES;
    }

    // ----- 스케줄러 -----

    public void startScheduler(JDA jda) {
        if (!schedulerStarted.compareAndSet(false, true)) {
            return;
        }
        java.util.concurrent.ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "briefing-scheduler");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                tick(jda);
            } catch (Exception e) {
                System.err.println("[briefing] 스케줄 처리 오류: " + e.getMessage());
            }
        }, 15, 30, TimeUnit.SECONDS);
    }

    /** 채널별 설정 시각이면 그 채널에 하루 한 번만 브리핑을 보낸다. */
    public List<Long> tick(JDA jda) {
        LocalDateTime now = LocalDateTime.now(BotConfig.KST);
        String todayYmd = now.format(YMD);
        JsonObject cfgJson = BriefingConfig.read(config.briefingConfigFile());
        JsonObject lastSent = Json.object(cfgJson, "last_sent");
        if (lastSent == null) {
            lastSent = new JsonObject();
            cfgJson.add("last_sent", lastSent);
        }
        List<BriefingConfig.Target> pending = new ArrayList<>();
        for (BriefingConfig.Target target : BriefingConfig.configuredTargets(cfgJson, config)) {
            String last = Json.str(lastSent, String.valueOf(target.channelId()));
            if (!todayYmd.equals(last) && isBriefingWindow(now, target.hour(), target.minute())) {
                pending.add(target);
            }
        }
        if (pending.isEmpty()) {
            return List.of();
        }

        List<Map.Entry<BriefingConfig.Target, TextChannel>> channels = new ArrayList<>();
        for (BriefingConfig.Target target : pending) {
            TextChannel tc = jda.getTextChannelById(target.channelId());
            if (tc == null) {
                System.err.println("[briefing] 대상 채널을 찾지 못했어요: " + target.channelId());
                continue;
            }
            channels.add(Map.entry(target, tc));
        }
        if (channels.isEmpty()) {
            return List.of();
        }

        BriefingData data = fetchBriefingData(now.toLocalDate());
        EmbedBuilder embed = buildBriefingEmbed(data, now.toLocalDate());
        List<Long> sent = new ArrayList<>();
        for (Map.Entry<BriefingConfig.Target, TextChannel> entry : channels) {
            long channelId = entry.getKey().channelId();
            try {
                entry.getValue().sendMessageEmbeds(embed.build()).complete();
                lastSent.addProperty(String.valueOf(channelId), todayYmd);
                sent.add(channelId);
            } catch (Exception e) {
                System.err.println("[briefing] 브리핑 전송 실패(" + channelId + "): " + e.getMessage());
            }
        }
        if (!sent.isEmpty()) {
            BriefingConfig.write(config.briefingConfigFile(), cfgJson);
        }
        return sent;
    }

    /** 테스트/디버깅용: 남은 시간 계산에 쓰이지 않지만, 임의 시각의 창 여부를 확인한다. */
    public static boolean isBriefingWindow(LocalDateTime nowKst, BriefingConfig.Target target) {
        return isBriefingWindow(nowKst, target.hour(), target.minute());
    }

    /** 두 시각의 분 차이 (now - target) */
    public static long diffMinutes(LocalDateTime nowKst, int hour, int minute) {
        LocalDateTime targetTime = nowKst.toLocalDate().atTime(hour, minute);
        return ChronoUnit.MINUTES.between(targetTime, nowKst);
    }
}
