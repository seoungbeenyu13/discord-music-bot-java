package com.remindbot;

import com.remindbot.util.Env;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.Locale;

/**
 * .env 와 기본값으로부터 읽어 들이는 봇 설정.
 */
public final class BotConfig {
    public static final String BOT_UI_NAME = "Bot UI";
    public static final String DEFAULT_VERSION = "10.0";
    public static final int COLOR_PLAYING = 0x5865F2;
    public static final int COLOR_IDLE = 0x95A5A6;
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public final Path baseDir;
    public final String token;
    public final String prefix;
    public final long botOwnerId;
    public final Long welcomeChannelId;
    public final String logLevel;
    /** YOUTUBE_OAUTH=true 일 때만 유튜브 OAuth2(TVHTML5)를 사용한다. 기본 false. */
    public final boolean youtubeOauth;
    /** YOUTUBE_OAUTH_REFRESH_TOKEN — 비어 있으면 null. 없으면 기기 인증(device code)을 시작한다. */
    public final String youtubeOauthRefreshToken;
    /**
     * YOUTUBE_REMOTE_CIPHER_URL — 원격 yt-cipher 서버 주소. 기본값은 공개 인스턴스(https://cipher.kikkia.dev/).
     * 비우거나 off/none/false 로 두면 원격 서버 없이 로컬 sig 해독(LocalSignatureCipherManager)을 쓴다.
     */
    public final String youtubeRemoteCipherUrl;
    /** YOUTUBE_REMOTE_CIPHER_PASSWORD — 선택. 비어 있으면 null(공개 서버는 비밀번호 없음). */
    public final String youtubeRemoteCipherPassword;
    /** 원격 cipher 서버를 지정하지 않았을 때 쓰는 공개 yt-cipher 인스턴스 (2026-12-23 응답 확인). */
    public static final String DEFAULT_YOUTUBE_REMOTE_CIPHER_URL = "https://cipher.kikkia.dev/";

    public final String neisOfficeCode;
    public final String neisSchoolCode;
    public final String schoolName;
    public final String schoolGrade;
    public final String schoolClass;
    public final String neisApiKey;
    public final String weatherCityName;
    public final int briefingHour;
    public final int briefingMinute;
    public final String briefingChannelId;

    private final String version;

    private BotConfig(Path baseDir) {
        this.baseDir = baseDir;
        this.token = Env.get("DISCORD_TOKEN", "");
        this.prefix = resolvePrefix();
        this.botOwnerId = Env.getLong("BOT_OWNER_ID", 0L);
        this.welcomeChannelId = coerceChannelId(Env.raw("WELCOME_CHANNEL_ID"));
        this.logLevel = Env.get("LOG_LEVEL", "INFO").toUpperCase();
        this.youtubeOauth = parseFlag(Env.get("YOUTUBE_OAUTH", "false"));
        this.youtubeOauthRefreshToken = Env.raw("YOUTUBE_OAUTH_REFRESH_TOKEN");
        this.youtubeRemoteCipherUrl = resolveRemoteCipherUrl(Env.raw("YOUTUBE_REMOTE_CIPHER_URL"));
        this.youtubeRemoteCipherPassword = blankToNull(Env.raw("YOUTUBE_REMOTE_CIPHER_PASSWORD"));

        this.neisOfficeCode = Env.get("NEIS_OFFICE_CODE", "K10");
        this.neisSchoolCode = Env.get("NEIS_SCHOOL_CODE", "7812108");
        this.schoolName = Env.get("SCHOOL_NAME", "강원중학교");
        this.schoolGrade = Env.get("SCHOOL_GRADE", "1");
        this.schoolClass = Env.get("SCHOOL_CLASS", "2");
        this.neisApiKey = Env.get("NEIS_API_KEY", "");
        this.weatherCityName = Env.get("WEATHER_CITY_NAME", "춘천");
        this.briefingHour = Env.getInt("BRIEFING_HOUR", 7, 0, 23);
        this.briefingMinute = Env.getInt("BRIEFING_MINUTE", 0, 0, 59);
        this.briefingChannelId = Env.get("BRIEFING_CHANNEL_ID", "");
        this.version = loadVersion(baseDir);
    }

    public static BotConfig load(Path baseDir) {
        return new BotConfig(baseDir);
    }

    /** true / 1 / yes / on / y (대소문자 무관) 를 켜짐으로 본다. */
    private static boolean parseFlag(String value) {
        if (value == null) {
            return false;
        }
        String text = value.trim().toLowerCase(Locale.ROOT);
        return text.equals("true") || text.equals("1") || text.equals("yes") || text.equals("on") || text.equals("y");
    }

    /**
     * YOUTUBE_REMOTE_CIPHER_URL 해석.
     * - 설정 없음 → 기본 공개 인스턴스(DEFAULT_YOUTUBE_REMOTE_CIPHER_URL)
     * - off / none / false / 0 / disabled → null (원격 cipher 끄고 로컬 sig 해독 사용)
     * - 그 외 → 입력한 주소
     */
    private static String resolveRemoteCipherUrl(String value) {
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_YOUTUBE_REMOTE_CIPHER_URL;
        }
        String text = value.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.equals("off") || lower.equals("none") || lower.equals("false")
                || lower.equals("0") || lower.equals("no") || lower.equals("disabled")) {
            return null;
        }
        return text;
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    /** Termux 의 PREFIX 환경변수와 겹치지 않도록 접두사는 BOT_PREFIX 에서만 읽는다. (기본: ?) */
    private static String resolvePrefix() {
        String value = Env.raw("BOT_PREFIX");
        if (value == null || value.trim().isEmpty()) {
            return "?";
        }
        return value.trim();
    }

    private static String loadVersion(Path baseDir) {
        try {
            Path file = baseDir.resolve("VERSION");
            if (Files.isReadable(file)) {
                String text = Files.readString(file, StandardCharsets.UTF_8).strip();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        } catch (IOException ignored) {
            // 기본 버전 사용
        }
        return DEFAULT_VERSION;
    }

    public static Long coerceChannelId(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (!text.matches("\\d+")) {
            return null;
        }
        try {
            long value = Long.parseLong(text);
            return value > 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** ASCII 영문자를 수학 볼드 스크립트(𝓑𝓸𝓽)로 바꾼다. 한글·공백·기호는 그대로 둔다. */
    public static String toScriptText(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                sb.appendCodePoint(0x1D4D0 + (ch - 'A'));
            } else if (ch >= 'a' && ch <= 'z') {
                sb.appendCodePoint(0x1D4EA + (ch - 'a'));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** ASCII 숫자 0~9를 수학 볼드 숫자(𝟎~𝟗)로 바꾼다. 점·공백 등은 그대로 둔다. */
    public static String toBoldDigits(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '0' && ch <= '9') {
                sb.appendCodePoint(0x1D7CE + (ch - '0'));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    public String version() {
        return version;
    }

    /** `Bot UI 10.0` */
    public String versionLabel() {
        return BOT_UI_NAME + " " + version;
    }

    /** `𝓑𝓸𝓽 𝓤𝓘 *𝟏𝟎.𝟎*` */
    public String brand() {
        return toScriptText(BOT_UI_NAME) + " *" + toBoldDigits(version) + "*";
    }

    /** `환영합니다 𝓑𝓸𝓽 𝓤𝓘 *𝟏𝟎.𝟎*` */
    public String greeting() {
        return "환영합니다 " + brand();
    }

    public Path statusFile() {
        return baseDir.resolve(".bot_status.json");
    }

    public Path briefingConfigFile() {
        return baseDir.resolve(".briefing_config.json");
    }

    public Path shortcutsFile() {
        return baseDir.resolve(".shortcuts.json");
    }
}
