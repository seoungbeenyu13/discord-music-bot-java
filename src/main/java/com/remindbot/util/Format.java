package com.remindbot.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Python 판 bot.py 의 포매팅 유틸(format_duration, safe_title, format_uptime 등)을 그대로 옮긴 것.
 */
public final class Format {
    public static final long GIB = 1024L * 1024L * 1024L;
    private static final DateTimeFormatter KST_STAMP =
            DateTimeFormatter.ofPattern("MM/dd HH:mm:ss").withZone(ZoneId.of("Asia/Seoul"));

    private Format() {}

    /** discord.py 의 escape_markdown 과 같은 느낌으로 마크다운 기호를 이스케이프한다. */
    public static String escapeMarkdown(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '\\', '*', '_', '`', '~', '|', '>' -> sb.append('\\').append(ch);
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    public static String truncate(String text, int limit) {
        if (text == null) {
            return "";
        }
        if (text.length() <= limit) {
            return text;
        }
        if (limit <= 1) {
            return "…";
        }
        return text.substring(0, limit - 1) + "…";
    }

    /** 마크다운 링크를 깨뜨리지 않도록 제목을 안전하게 다듬는다. */
    public static String safeTitle(String text) {
        return safeTitle(text, 80);
    }

    public static String safeTitle(String text, int limit) {
        String title = (text == null || text.isEmpty()) ? "제목 없음" : text;
        title = title.replace("[", "(").replace("]", ")");
        title = escapeMarkdown(title);
        return truncate(title, limit);
    }

    /** 링크 없이 임베드 설명에 표시할 일반 텍스트를 안전하게 다듬는다. (대괄호는 유지) */
    public static String safePlainText(String text, int limit) {
        String value = escapeMarkdown((text == null || text.isEmpty()) ? "제목 없음" : text);
        return truncate(value, limit);
    }

    public static String safePlainText(String text) {
        return safePlainText(text, 80);
    }

    public static String clip(String text, int limit) {
        if (text == null) {
            return "";
        }
        if (text.length() <= limit) {
            return text;
        }
        return text.substring(0, limit - 1) + "…";
    }

    public static String clipEmbedValue(String text) {
        return clip(text, 1024);
    }

    /** 밀리초 길이를 `1:23` 또는 `1:02:03` 로 표시한다. */
    public static String formatDuration(long millis, boolean isStream) {
        if (isStream) {
            return "🔴 LIVE";
        }
        if (millis <= 0) {
            return "알 수 없음";
        }
        long total = Math.max(0, Math.round(millis / 1000.0));
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long secs = total % 60;
        if (hours > 0) {
            return String.format("%d:%02d:%02d", hours, minutes, secs);
        }
        return String.format("%d:%02d", minutes, secs);
    }

    public static String formatUptime(long seconds) {
        long total = Math.max(0, seconds);
        long days = total / 86400;
        long rem = total % 86400;
        long hours = rem / 3600;
        rem %= 3600;
        long minutes = rem / 60;
        long secs = rem % 60;
        if (days > 0) {
            return hours > 0 ? days + "일 " + hours + "시간" : days + "일";
        }
        if (hours > 0) {
            return minutes > 0 ? hours + "시간 " + minutes + "분" : hours + "시간";
        }
        if (minutes > 0) {
            return secs > 0 ? minutes + "분 " + secs + "초" : minutes + "분";
        }
        return secs + "초";
    }

    public static String formatDowntime(long seconds) {
        long total = Math.max(0, seconds);
        if (total < 60) {
            return "1분 미만";
        }
        long days = total / 86400;
        long rem = total % 86400;
        long hours = rem / 3600;
        rem %= 3600;
        long minutes = rem / 60;
        long secs = rem % 60;
        if (days > 0) {
            return hours > 0 ? days + "일 " + hours + "시간" : days + "일";
        }
        if (hours > 0) {
            return minutes > 0 ? hours + "시간 " + minutes + "분" : hours + "시간";
        }
        return secs > 0 ? minutes + "분 " + secs + "초" : minutes + "분";
    }

    public static String formatKstTimestamp(long epochMillis) {
        if (epochMillis <= 0) {
            return "";
        }
        try {
            return KST_STAMP.format(Instant.ofEpochMilli(epochMillis));
        } catch (Exception e) {
            return "";
        }
    }

    public static String formatPing(long latencyMillis) {
        if (latencyMillis < 0) {
            return "측정 중";
        }
        return latencyMillis + " ms";
    }

    public static int volumePercent(int volumePercent) {
        return Math.max(0, Math.min(100, volumePercent));
    }

    /** 0~100 진행률을 `[███░░░░░] 40%` 같은 이모지 없는 텍스트 바로 만든다. */
    public static String formatProgressBar(int percent, int width) {
        int value = Math.max(0, Math.min(100, percent));
        int barWidth = Math.max(1, width);
        int filled = value * barWidth / 100;
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < barWidth; i++) {
            sb.append(i < filled ? '█' : '░');
        }
        sb.append("] ").append(value).append('%');
        return sb.toString();
    }

    private static final String[] KOREAN_WEEKDAYS = {"월요일", "화요일", "수요일", "목요일", "금요일", "토요일", "일요일"};

    public static String koreanWeekday(java.time.LocalDate date) {
        return KOREAN_WEEKDAYS[date.getDayOfWeek().getValue() - 1];
    }

    /** `2026년 12월 23일 (수요일)` */
    public static String formatKoreanDate(java.time.LocalDate date) {
        return String.format("%d년 %02d월 %02d일 (%s)",
                date.getYear(), date.getMonthValue(), date.getDayOfMonth(), koreanWeekday(date));
    }

    public static String escapeMentions(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("@", "@\u200b");
    }

    /** 공백을 한 칸으로 정리하고, 길면 단어 경계에서 자른 뒤 마크다운 이스케이프·멘션 차단. */
    public static String cleanUpdateText(String text, int limit) {
        if (text == null) {
            return "";
        }
        String line = text.strip().replaceAll("\\s+", " ");
        if (line.isEmpty()) {
            return "";
        }
        if (line.length() > limit) {
            String cut = line.substring(0, limit - 1).strip();
            int lastSpace = cut.lastIndexOf(' ');
            if (lastSpace >= limit / 2) {
                cut = cut.substring(0, lastSpace).strip();
            }
            line = cut + "…";
        }
        return escapeMentions(escapeMarkdown(line));
    }

    /** 마크다운 링크 `[제목](URL)` 안에서 깨지지 않게 URL을 다듬는다. */
    public static String safeWebUrl(String url) {
        if (url == null) {
            return "";
        }
        return url.strip()
                .replace(" ", "%20")
                .replace("(", "%28")
                .replace(")", "%29")
                .replace("<", "%3C")
                .replace(">", "%3E");
    }

    /** `[제목](링크)` 마크다운을 깨뜨리는 문자를 링크에서 제거한다. */
    public static String sanitizeNewsLink(String link) {
        if (link == null) {
            return "";
        }
        String url = link.strip();
        if (url.isEmpty() || !url.toLowerCase().matches("^https?://.*")) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < url.length(); i++) {
            char ch = url.charAt(i);
            switch (ch) {
                case '<' -> sb.append("%3C");
                case '>' -> sb.append("%3E");
                case '(' -> sb.append("%28");
                case ')' -> sb.append("%29");
                default -> {
                    if (Character.isWhitespace(ch)) {
                        sb.append("%20");
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }
}
