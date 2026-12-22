package com.remindbot.music;

import java.util.Locale;

/**
 * 반복 모드: 꺼짐 → 한 곡 → 전체 순으로 순환한다.
 */
public enum RepeatMode {
    OFF("꺼짐"),
    ONE("한 곡 🔂"),
    ALL("전체 🔁");

    private final String label;

    RepeatMode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public RepeatMode nextMode() {
        return switch (this) {
            case OFF -> ONE;
            case ONE -> ALL;
            case ALL -> OFF;
        };
    }

    /** 꺼짐/한곡/전체 또는 off/one/all 등. 알 수 없는 값이면 null. */
    public static RepeatMode parse(String value) {
        if (value == null) {
            return null;
        }
        String key = value.strip().toLowerCase(Locale.ROOT).replace(" ", "");
        return switch (key) {
            case "off", "꺼짐", "없음", "none", "0" -> OFF;
            case "one", "한곡", "single", "1" -> ONE;
            case "all", "전체", "queue", "2" -> ALL;
            default -> null;
        };
    }
}
