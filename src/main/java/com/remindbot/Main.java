package com.remindbot;

import club.minnced.opus.util.OpusLibrary;
import com.remindbot.briefing.BriefingService;
import com.remindbot.game.WordChainManager;
import com.remindbot.help.HelpService;
import com.remindbot.music.MusicService;
import com.remindbot.opgg.LolStatsService;
import com.remindbot.school.MealService;
import com.remindbot.school.TimetableService;
import com.remindbot.search.WebSearchService;
import com.remindbot.search.WikiService;
import com.remindbot.status.StatusService;
import com.remindbot.update.UpdateService;
import com.remindbot.util.Env;
import moe.kyokobot.libdave.NativeDaveFactory;
import moe.kyokobot.libdave.jda.LDJDADaveSessionFactory;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.audio.dave.DaveSessionFactory;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bot UI Java 10.0 — JDA 6 + Lavaplayer(dev.lavalink.youtube v2) + libdave-jvm(DAVE) 디스코드 뮤직·유틸리티 봇.
 *
 * JDA 6.3+ 부터 음성 채널 연결에는 DAVE(종단간 암호화) 구현체가 필수다.
 * (DAVE 없이 연결하면 디스코드가 close code 4017 로 거부해 연결/끊김 루프가 반복된다.)
 * 여기서는 JNI 기반 libdave-jvm 을 쓴다 — Java 8+ 이고, Termux(안드로이드 bionic aarch64)
 * 네이티브를 0.2.1 부터 제공한다. (JDAVE 는 Java 25 + glibc 전용이라 Termux 에서 못 쓴다.)
 *
 * 실행: java -Xms256m -Xmx768m -jar build/libs/discord-music-bot-java-10.0-all.jar
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        Path baseDir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        Env.load(baseDir.resolve(".env"));
        BotConfig config = BotConfig.load(baseDir);
        setupLogging(config);

        if (config.token == null || config.token.isBlank() || config.token.startsWith("여기에")) {
            System.out.println("❌ DISCORD_TOKEN이 아직 설정되지 않았어요.");
            System.out.println("   1) cp .env.example .env");
            System.out.println("   2) .env 파일을 열어 DISCORD_TOKEN= 뒤에 봇 토큰을 붙여넣으세요.");
            System.exit(1);
        }

        // Termux 의 시스템 libopus($PREFIX/lib/libopus.so)를 JDA 의 opus-java 보다 먼저 연결한다.
        tryLoadSystemOpus();

        StatusService statusService = new StatusService(config);
        statusService.recordStartup();

        MusicService music = new MusicService(config);
        WikiService wikiService = new WikiService();
        WebSearchService webSearch = new WebSearchService();
        LolStatsService lolStats = new LolStatsService();
        MealService mealService = new MealService(config);
        TimetableService timetableService = new TimetableService(config);
        BriefingService briefingService = new BriefingService(config, mealService, timetableService);
        UpdateService updateService = new UpdateService(config);
        HelpService helpService = new HelpService();
        WordChainManager wordChainManager = new WordChainManager(config, wikiService);

        BotListener listener = new BotListener(
                config, music, wordChainManager, wikiService, webSearch, lolStats,
                mealService, timetableService, briefingService, statusService, updateService, helpService);

        // DAVE(음성 종단간 암호화) 세션 팩토리 — 네이티브 libdave 로드에 실패하면 null (JDA 기본 passthrough)
        DaveSessionFactory daveSessionFactory = configureDave();

        JDA jda;
        try {
            JDABuilder builder = JDABuilder.createDefault(config.token)
                    .enableIntents(GatewayIntent.MESSAGE_CONTENT)
                    .setActivity(Activity.listening("/재생"))
                    .addEventListeners(listener);
            if (daveSessionFactory != null) {
                builder.setAudioModuleConfig(new AudioModuleConfig()
                        .withDaveSessionFactory(daveSessionFactory));
            }
            jda = builder.build();
        } catch (Exception e) {
            System.out.println("❌ 봇을 시작하지 못했어요: " + e.getMessage());
            System.exit(1);
            return;
        }
        music.setJda(jda);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("[main] 종료 정리 중...");
            try {
                if (statusService.isTracking()) {
                    statusService.markCleanShutdown();
                }
            } catch (Exception ignored) {
                // 무시
            }
            try {
                music.shutdown();
            } catch (Exception ignored) {
                // 무시
            }
            try {
                wordChainManager.shutdown();
            } catch (Exception ignored) {
                // 무시
            }
            try {
                listener.shutdown();
            } catch (Exception ignored) {
                // 무시
            }
        }, "shutdown-hook"));

        // 로그인 실패로 JDA 가 종료되면 안내 메시지를 남기고 빠져나온다.
        long loginDeadline = System.currentTimeMillis() + 60_000L;
        while (jda.getStatus() != JDA.Status.CONNECTED) {
            if (jda.getStatus() == JDA.Status.SHUTTING_DOWN || jda.getStatus() == JDA.Status.SHUTDOWN) {
                System.out.println("❌ 봇 로그인에 실패했어요. DISCORD_TOKEN과 Message Content Intent 설정을 확인해 주세요.");
                System.exit(1);
            }
            if (System.currentTimeMillis() > loginDeadline) {
                System.out.println("⚠️ 로그인이 60초 안에 끝나지 않았어요. 계속 기다립니다...");
                loginDeadline = Long.MAX_VALUE;
            }
            Thread.sleep(300);
        }
        System.out.println("[main] " + config.greeting() + " 준비 완료!");
        jda.awaitShutdown();
    }

    /**
     * DAVE 세션 팩토리(libdave-jvm)를 준비한다.
     *
     * libdave-jvm 은 lava-common 의 NativeLibraryLoader 로 `/natives/<os>-<arch>/libdave-jvm.so` 를
     * 찾는다. 이 로더는 안드로이드 bionic 을 자동으로 구분하지 못해(리눅스면 linux-aarch64 로 인식)
     * Termux 에서는 `lava.native.dave-jvm.system=linux-bionic-aarch64` 를 지정해 줘야 한다.
     * (공통 `lava.native.system` 은 Lavaplayer 의 libconnector 네이티브에도 적용되므로 쓰지 않는다.)
     *
     * @return DAVE 팩토리, 실패하면 null (JDA 기본 passthrough 로 동작 — 음성 연결은 4017 로 거부됨)
     */
    private static DaveSessionFactory configureDave() {
        try {
            String systemProp = "lava.native.dave-jvm.system";
            if (isAndroidBionic() && System.getProperty(systemProp) == null) {
                System.setProperty(systemProp, "linux-bionic-aarch64");
                System.out.println("[dave] 안드로이드 bionic 환경 감지 → " + systemProp + "=linux-bionic-aarch64");
            }
            NativeDaveFactory.ensureAvailable();
            NativeDaveFactory factory = new NativeDaveFactory();
            int maxVersion = factory.maxSupportedProtocolVersion();
            System.out.println("[dave] libdave-jvm 준비 완료 (DAVE 프로토콜 최대 v" + maxVersion + ")");
            return new LDJDADaveSessionFactory(factory);
        } catch (Throwable t) {
            System.out.println("[dave] ⚠️ libdave-jvm 네이티브를 불러오지 못했어요: " + t.getMessage());
            System.out.println("[dave]    이대로 두면 음성 채널 연결이 close code 4017 로 거부돼요.");
            System.out.println("[dave]    Termux: pkg install libopus · java -Dlava.native.dave-jvm.system=linux-bionic-aarch64 로 실행되는지 확인해 주세요.");
            return null;
        }
    }

    /** Termux(안드로이드) 에서 자바가 돌고 있는지 판별한다. */
    private static boolean isAndroidBionic() {
        String osName = System.getProperty("os.name", "");
        if (!osName.toLowerCase(Locale.ROOT).startsWith("linux")) {
            return false;
        }
        String termuxVersion = System.getenv("TERMUX_VERSION");
        if (termuxVersion != null && !termuxVersion.isBlank()) {
            return true;
        }
        String prefix = System.getenv("PREFIX");
        if (prefix != null && prefix.contains("com.termux")) {
            return true;
        }
        if (new File("/system/build.prop").isFile()) {
            return true;
        }
        return new File("/system/bin/linker64").isFile();
    }

    private static void setupLogging(BotConfig config) {
        String level = config.logLevel == null ? "info" : config.logLevel.toLowerCase(Locale.ROOT);
        if (!List.of("trace", "debug", "info", "warn", "error", "off").contains(level)) {
            level = "info";
        }
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", level);
        System.setProperty("org.slf4j.simpleLogger.showDateTime", "true");
        System.setProperty("org.slf4j.simpleLogger.dateTimeFormat", "HH:mm:ss");
        System.setProperty("org.slf4j.simpleLogger.showThreadName", "false");
        System.setProperty("org.slf4j.simpleLogger.levelInBrackets", "true");
        System.setProperty("org.slf4j.simpleLogger.log.net.dv8tion.jda", "warn");
        System.setProperty("org.slf4j.simpleLogger.log.okhttp3", "warn");
        System.setProperty("org.slf4j.simpleLogger.log.com.sedmelluq.discord.lavaplayer", "warn");
        if (config.youtubeOauth) {
            // YOUTUBE_OAUTH=true: 기기 인증 주소·코드와 리프레시 토큰 안내가 LOG_LEVEL 과 관계없이 보이도록 INFO 로 고정
            System.setProperty("org.slf4j.simpleLogger.log.dev.lavalink.youtube.http.YoutubeOauth2Handler", "info");
        }
    }

    /**
     * Termux(안드로이드)에서는 opus-java 가 동봉한 glibc 용 libopus 가 동작하지 않을 수 있다.
     * 그래서 시스템에 설치된 libopus.so 를 먼저 불러 JDA 가 그대로 쓰게 한다.
     * (예: Termux `pkg install libopus` → $PREFIX/lib/libopus.so)
     */
    private static void tryLoadSystemOpus() {
        try {
            if (OpusLibrary.isInitialized()) {
                return;
            }
            List<String> candidates = new ArrayList<>();
            String envPath = System.getenv("OPUS_LIB_PATH");
            if (envPath != null && !envPath.isBlank()) {
                candidates.add(envPath.trim());
            }
            String prefix = System.getenv("PREFIX");
            if (prefix != null && !prefix.isBlank()) {
                candidates.add(prefix + "/lib/libopus.so");
            }
            candidates.add("/data/data/com.termux/files/usr/lib/libopus.so");
            candidates.add("/system/lib64/libopus.so");
            for (String candidate : candidates) {
                try {
                    File file = new File(candidate);
                    if (!file.isAbsolute() || !file.isFile()) {
                        continue;
                    }
                    OpusLibrary.loadFrom(file.getAbsolutePath());
                    if (OpusLibrary.isInitialized()) {
                        System.out.println("[audio] 시스템 libopus 를 불러왔어요: " + file.getAbsolutePath());
                        return;
                    }
                } catch (Throwable ignored) {
                    // 다음 후보 시도
                }
            }
            System.out.println("[audio] 시스템 libopus 를 찾지 못해 JDA 기본(opus-java) 방식을 씁니다.");
        } catch (Throwable ignored) {
            // 전체 실패 무시 — JDA 가 알아서 시도한다
        }
    }
}
