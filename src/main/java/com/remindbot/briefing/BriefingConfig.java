package com.remindbot.briefing;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.util.Json;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * `.briefing_config.json` — 서버별 아침 브리핑 채널·시각과 마지막 발송 날짜를 저장한다.
 * 구조: {"guilds": {"<guildId>": {"channel_id": 123, "hour": 7, "minute": 0}}, "last_sent": {"<channelId>": "20261223"}}
 */
public final class BriefingConfig {
    public record Target(long channelId, int hour, int minute) {}

    private BriefingConfig() {}

    /** `.briefing_config.json` 을 읽는다. 없거나 깨져 있으면 빈 설정으로 시작한다. */
    public static JsonObject read(Path path) {
        JsonObject data = Json.readFile(path);
        if (data == null) {
            data = new JsonObject();
        }
        if (Json.object(data, "guilds") == null) {
            data.add("guilds", new JsonObject());
        }
        if (Json.object(data, "last_sent") == null) {
            data.add("last_sent", new JsonObject());
        }
        return data;
    }

    public static boolean write(Path path, JsonObject config) {
        JsonObject payload = new JsonObject();
        JsonObject guilds = Json.object(config, "guilds");
        JsonObject lastSent = Json.object(config, "last_sent");
        payload.add("guilds", guilds != null ? guilds : new JsonObject());
        payload.add("last_sent", lastSent != null ? lastSent : new JsonObject());
        return Json.writeFile(path, payload);
    }

    private static int coerceHour(JsonElement value, int defaultValue) {
        if (value == null || value.isJsonNull()) {
            return defaultValue;
        }
        try {
            int hour = Integer.parseInt(value.getAsString().strip());
            return (hour >= 0 && hour <= 23) ? hour : defaultValue;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static int coerceMinute(JsonElement value, int defaultValue) {
        if (value == null || value.isJsonNull()) {
            return defaultValue;
        }
        try {
            int minute = Integer.parseInt(value.getAsString().strip());
            return (minute >= 0 && minute <= 59) ? minute : defaultValue;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static Long coerceChannelId(JsonElement value) {
        if (value == null || value.isJsonNull()) {
            return null;
        }
        try {
            String text = value.getAsString().strip();
            long id = Long.parseLong(text);
            return id > 0 ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * `.env` 기본 채널과 서버별 설정 채널을 `(channel_id, hour, minute)` 목록으로 중복 없이 모은다.
     * hour/minute 이 없는 예전 설정 항목은 기본 시각으로 본다.
     */
    public static List<Target> configuredTargets(JsonObject config, BotConfig cfg) {
        List<Target> targets = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();

        Long envChannel = BotConfig.coerceChannelId(cfg.briefingChannelId);
        if (envChannel != null && seen.add(envChannel)) {
            targets.add(new Target(envChannel, cfg.briefingHour, cfg.briefingMinute));
        }

        JsonObject guilds = Json.object(config, "guilds");
        if (guilds != null) {
            for (String key : guilds.keySet()) {
                JsonElement entry = guilds.get(key);
                if (entry == null || entry.isJsonNull()) {
                    continue;
                }
                if (entry.isJsonObject()) {
                    JsonObject obj = entry.getAsJsonObject();
                    Long channelId = coerceChannelId(obj.get("channel_id"));
                    if (channelId == null || !seen.add(channelId)) {
                        continue;
                    }
                    int hour = coerceHour(obj.get("hour"), cfg.briefingHour);
                    int minute = coerceMinute(obj.get("minute"), cfg.briefingMinute);
                    targets.add(new Target(channelId, hour, minute));
                } else if (entry.isJsonPrimitive()) {
                    Long channelId = coerceChannelId(entry);
                    if (channelId == null || !seen.add(channelId)) {
                        continue;
                    }
                    targets.add(new Target(channelId, cfg.briefingHour, cfg.briefingMinute));
                }
            }
        }
        return targets;
    }

    public static List<Long> configuredChannelIds(JsonObject config, BotConfig cfg) {
        List<Long> ids = new ArrayList<>();
        for (Target target : configuredTargets(config, cfg)) {
            ids.add(target.channelId());
        }
        return ids;
    }
}
