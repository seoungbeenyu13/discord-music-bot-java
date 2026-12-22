package com.remindbot.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 의존성 없는 아주 작은 .env 리더.
 *
 * KEY=VALUE 형식, # 주석, 앞뒤 공백, 따옴표("..." 또는 '...'), 앞의 export 키워드를 지원합니다.
 * 같은 이름이 프로세스 환경변수(System.getenv)에 있으면 .env 값보다 환경변수를 우선합니다.
 */
public final class Env {
    private static final Map<String, String> FILE_VALUES = new LinkedHashMap<>();
    private static volatile boolean loaded = false;

    private Env() {}

    public static synchronized void load(Path dotenvPath) {
        loaded = true;
        if (dotenvPath == null || !Files.isReadable(dotenvPath)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(dotenvPath, StandardCharsets.UTF_8);
            for (String rawLine : lines) {
                parseLine(rawLine);
            }
        } catch (IOException e) {
            System.err.println("[env] .env 파일을 읽지 못했어요: " + e.getMessage());
        }
    }

    private static void parseLine(String rawLine) {
        if (rawLine == null) {
            return;
        }
        String line = rawLine.strip();
        if (line.startsWith("\uFEFF")) {
            line = line.substring(1).strip();
        }
        if (line.isEmpty() || line.startsWith("#")) {
            return;
        }
        if (line.startsWith("export ")) {
            line = line.substring("export ".length()).strip();
        }
        int eq = line.indexOf('=');
        if (eq <= 0) {
            return;
        }
        String key = line.substring(0, eq).strip();
        String value = line.substring(eq + 1).strip();
        if (key.isEmpty()) {
            return;
        }
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                value = value.substring(1, value.length() - 1);
            }
        }
        FILE_VALUES.put(key, value);
    }

    /** 환경변수(우선) → .env 파일 값 순서로 읽는다. 없으면 null. */
    public static String raw(String key) {
        if (!loaded) {
            loaded = true;
        }
        String proc = System.getenv(key);
        if (proc != null && !proc.trim().isEmpty()) {
            return proc.trim();
        }
        String file = FILE_VALUES.get(key);
        if (file != null && !file.trim().isEmpty()) {
            return file.trim();
        }
        return null;
    }

    public static String get(String key, String defaultValue) {
        String value = raw(key);
        if (value == null) {
            return defaultValue;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? defaultValue : trimmed;
    }

    public static int getInt(String key, int defaultValue, int min, int max) {
        String value = raw(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < min || parsed > max) {
                return defaultValue;
            }
            return parsed;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static long getLong(String key, long defaultValue) {
        String value = raw(key);
        if (value == null) {
            return defaultValue;
        }
        String text = value.trim();
        if (!text.matches("\\d+")) {
            return defaultValue;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
