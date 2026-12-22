package com.remindbot.status;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.remindbot.BotConfig;
import com.remindbot.music.MusicService;
import com.remindbot.util.Format;
import com.remindbot.util.Json;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 봇·폰 상태 (?상태) — 업타임·이전 꺼짐 기록(.bot_status.json)·핑·음성 연결·RAM·저장공간·배터리.
 * (bot.py 의 Status 파트 이식)
 */
public final class StatusService {
    private static final String BATTERY_SYS_DIR = "/sys/class/power_supply/battery";
    private static final long HEARTBEAT_SECONDS = 30;
    private static final Pattern MEMINFO_RE =
            Pattern.compile("^\\s*(MemTotal|MemAvailable|MemFree):\\s*(\\d+)\\s*kB\\b");
    private static final Map<String, String> BATTERY_STATUS_LABELS = Map.of(
            "charging", "충전 중",
            "discharging", "사용 중",
            "full", "완충",
            "not charging", "충전 안 함");

    private final BotConfig config;
    private final long startedAtNanos = System.nanoTime();
    private final java.util.concurrent.atomic.AtomicBoolean heartbeatStarted =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile long lastOfflineAtMillis = 0L;
    private volatile Long lastDowntimeSeconds = null;
    private volatile boolean tracking = false;

    public StatusService(BotConfig config) {
        this.config = config;
    }

    public Path statusFile() {
        return config.statusFile();
    }

    /** 이전 실행 기록으로 꺼져 있던 시간을 계산하고, 새 생존 시각을 기록한다. */
    public synchronized void recordStartup() {
        long now = System.currentTimeMillis();
        JsonObject record = readStatusRecord();
        Long offlineAt = extractLastOfflineAt(record);
        if (offlineAt != null && offlineAt <= now) {
            lastOfflineAtMillis = offlineAt;
            lastDowntimeSeconds = Math.max(0L, (now - offlineAt) / 1000L);
        } else {
            lastOfflineAtMillis = 0L;
            lastDowntimeSeconds = null;
        }
        tracking = true;
        writeStatusRecord(now, null, null);
    }

    public boolean writeAliveHeartbeat() {
        return writeStatusRecord(System.currentTimeMillis(), null, null);
    }

    public boolean markCleanShutdown() {
        long now = System.currentTimeMillis();
        return writeStatusRecord(now, now, null);
    }

    public void startHeartbeat() {
        if (!heartbeatStarted.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "status-heartbeat");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                writeAliveHeartbeat();
            } catch (Exception ignored) {
                // 하트비트 실패 무시
            }
        }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    public boolean isTracking() {
        return tracking;
    }

    // ----- .bot_status.json -----

    public JsonObject readStatusRecord() {
        JsonObject data = Json.readFile(statusFile());
        return data == null ? new JsonObject() : data;
    }

    public static Long coerceChannelId(JsonElement value) {
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return null;
        }
        try {
            String text = value.getAsString().strip();
            if (!text.matches("\\d+")) {
                return null;
            }
            long id = Long.parseLong(text);
            return id > 0 ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static Long extractStartupChannelId(JsonObject record) {
        if (record == null) {
            return null;
        }
        return coerceChannelId(record.get("startup_channel_id"));
    }

    private static Double coerceEpoch(JsonElement value) {
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return null;
        }
        try {
            double epoch = value.getAsDouble();
            if (!Double.isFinite(epoch) || epoch <= 0) {
                return null;
            }
            return epoch;
        } catch (Exception e) {
            return null;
        }
    }

    /** 이전 실행이 마지막으로 살아 있던/꺼진 시각(에포크 밀리초)을 고른다. */
    public static Long extractLastOfflineAt(JsonObject record) {
        if (record == null) {
            return null;
        }
        Double stoppedAt = coerceEpoch(record.get("stopped_at"));
        Double lastAliveAt = coerceEpoch(record.get("last_alive_at"));
        Double chosen;
        if (stoppedAt != null && (lastAliveAt == null || stoppedAt >= lastAliveAt)) {
            chosen = stoppedAt;
        } else {
            chosen = lastAliveAt;
        }
        return chosen == null ? null : Math.round(chosen * 1000.0);
    }

    /** `.bot_status.json` 에 생존(또는 정상 종료) 시각을 원자적으로 기록한다. */
    public synchronized boolean writeStatusRecord(long lastAliveAt, Long stoppedAt, Long startupChannelId) {
        JsonObject existing = readStatusRecord();
        JsonObject payload = new JsonObject();
        payload.addProperty("last_alive_at", lastAliveAt / 1000.0);
        if (stoppedAt != null) {
            payload.addProperty("stopped_at", stoppedAt / 1000.0);
        }
        Long resolved = startupChannelId != null ? startupChannelId : extractStartupChannelId(existing);
        if (resolved != null) {
            payload.addProperty("startup_channel_id", resolved);
        }
        return Json.writeFile(statusFile(), payload);
    }

    /** `?업데이트` 를 실행한 채널 ID를 `.bot_status.json` 에 저장한다. */
    public synchronized boolean saveStartupChannelId(long channelId) {
        if (channelId <= 0) {
            return false;
        }
        JsonObject existing = readStatusRecord();
        existing.addProperty("startup_channel_id", channelId);
        return Json.writeFile(statusFile(), existing);
    }

    // ----- 폰 상태 읽기 -----

    /** `/proc/meminfo` 에서 (전체 바이트, 사용 가능 바이트)를 뽑는다. */
    public static long[] parseMeminfo(String text) {
        if (text == null) {
            return null;
        }
        Long totalKb = null;
        Long availableKb = null;
        Long freeKb = null;
        for (String line : text.split("\n")) {
            Matcher m = MEMINFO_RE.matcher(line);
            if (!m.find()) {
                continue;
            }
            long kb;
            try {
                kb = Long.parseLong(m.group(2));
            } catch (NumberFormatException e) {
                continue;
            }
            switch (m.group(1)) {
                case "MemTotal" -> {
                    if (totalKb == null) {
                        totalKb = kb;
                    }
                }
                case "MemAvailable" -> {
                    if (availableKb == null) {
                        availableKb = kb;
                    }
                }
                case "MemFree" -> {
                    if (freeKb == null) {
                        freeKb = kb;
                    }
                }
                default -> {
                }
            }
        }
        Long available = availableKb != null ? availableKb : freeKb;
        if (totalKb == null || totalKb <= 0 || available == null) {
            return null;
        }
        return new long[]{totalKb * 1024L, Math.max(0L, available) * 1024L};
    }

    public static String formatMemoryText(long[] memory) {
        if (memory == null || memory.length < 2 || memory[0] <= 0) {
            return null;
        }
        long total = memory[0];
        long available = Math.max(0, memory[1]);
        long used = Math.max(0, total - available);
        long percent = Math.round(used * 100.0 / total);
        return String.format(Locale.ROOT, "사용 %.1f GB / 전체 %.1f GB (%d%%)",
                used / (double) Format.GIB, total / (double) Format.GIB, percent);
    }

    public String formatDiskText() {
        try {
            FileStore store = Files.getFileStore(config.baseDir);
            long total = store.getTotalSpace();
            long free = store.getUsableSpace();
            if (total <= 0) {
                return null;
            }
            return String.format(Locale.ROOT, "여유 %.1f GB / 전체 %.1f GB",
                    Math.max(0, free) / (double) Format.GIB, total / (double) Format.GIB);
        } catch (IOException e) {
            return null;
        }
    }

    private static String readSysFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8).strip();
        } catch (Exception e) {
            return null;
        }
    }

    public static String formatBatteryText() {
        Path base = Path.of(BATTERY_SYS_DIR);
        Integer capacity = null;
        String capacityRaw = readSysFile(base.resolve("capacity"));
        if (capacityRaw != null && capacityRaw.matches("\\d+")) {
            int value = Integer.parseInt(capacityRaw);
            if (value >= 0 && value <= 100) {
                capacity = value;
            }
        }
        String status = readSysFile(base.resolve("status"));
        Double tempC = null;
        String tempRaw = readSysFile(base.resolve("temp"));
        if (tempRaw != null) {
            try {
                double tenths = Double.parseDouble(tempRaw);
                if (Double.isFinite(tenths) && tenths >= -500 && tenths <= 1500) {
                    tempC = tenths / 10.0;
                }
            } catch (NumberFormatException ignored) {
                // 온도 없음
            }
        }
        if (capacity == null && tempC == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        if (capacity != null) {
            String label = status == null ? null
                    : BATTERY_STATUS_LABELS.get(status.strip().toLowerCase(Locale.ROOT));
            sb.append(capacity).append('%');
            if (label != null) {
                sb.append(" (").append(label).append(')');
            }
        }
        if (tempC != null) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(String.format(Locale.ROOT, "%.1f°C", tempC));
        }
        return sb.toString();
    }

    // ----- 임베드 -----

    public EmbedBuilder buildStatusEmbed(JDA jda, MusicService music) {
        String userName = jda.getSelfUser().getName();
        String title = (userName == null || userName.isEmpty()) ? "리마인 봇 상태" : userName + " 상태";
        EmbedBuilder embed = new EmbedBuilder().setTitle(title).setColor(BotConfig.COLOR_PLAYING);

        embed.addField("디스코드 핑", Format.formatPing(jda.getGatewayPing()), true);
        long uptimeSeconds = (System.nanoTime() - startedAtNanos) / 1_000_000_000L;
        embed.addField("켜진 시간", Format.formatUptime(uptimeSeconds), true);

        String offlineText;
        if (lastOfflineAtMillis > 0 && lastDowntimeSeconds != null) {
            offlineText = Format.formatKstTimestamp(lastOfflineAtMillis)
                    + " (" + Format.formatDowntime(lastDowntimeSeconds) + " 동안 꺼짐)";
        } else {
            offlineText = "기록 없음 (첫 실행)";
        }
        embed.addField("이전 꺼짐", offlineText, false);

        String voiceText = (music == null ? "0개 채널 연결 중 (0개 재생 중) · " + jda.getGuilds().size() + "개 서버"
                : music.formatVoiceText(jda));
        embed.addField("음성 연결", voiceText, false);

        String memoryText = null;
        try {
            memoryText = formatMemoryText(parseMeminfo(Files.readString(Path.of("/proc/meminfo"))));
        } catch (Exception ignored) {
            memoryText = null;
        }
        if (memoryText != null) {
            embed.addField("메모리 (RAM)", memoryText, true);
        }

        String diskText = formatDiskText();
        if (diskText != null) {
            embed.addField("저장공간", diskText, true);
        }

        String batteryText = formatBatteryText();
        if (batteryText != null) {
            embed.addField("배터리", batteryText, true);
        }

        String environment = "Java " + System.getProperty("java.version")
                + " · JDA 6.8.0 · Lavaplayer 2.2.7 · libdave-jvm 0.2.1";
        embed.addField("환경", environment, false);
        embed.addField("버전", config.versionLabel(), false);
        return embed;
    }
}
