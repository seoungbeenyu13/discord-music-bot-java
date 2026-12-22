package com.remindbot;

import com.remindbot.briefing.BriefingConfig;
import com.remindbot.briefing.BriefingService;
import com.remindbot.game.WordChainManager;
import com.remindbot.help.HelpService;
import com.remindbot.music.GuildMusicManager;
import com.remindbot.music.MusicService;
import com.remindbot.opgg.LolStatsService;
import com.remindbot.opgg.SummonerProfile;
import com.remindbot.search.WebSearchService;
import com.remindbot.search.WikiService;
import com.remindbot.shortcut.ShortcutService;
import com.remindbot.status.StatusService;
import com.remindbot.update.UpdateService;
import com.remindbot.util.Format;
import com.remindbot.util.Hangul;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.ApplicationInfo;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.managers.AudioManager;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 접두사(기본 `?`) 명령어·끝말잇기 단어·버튼 상호작용을 처리하는 JDA 리스너.
 * bot.py 의 MusicBot 명령 핸들러 전체를 옮겼습니다.
 */
public class BotListener extends ListenerAdapter {
    private static final String SERVER_ONLY = "서버에서만 사용할 수 있는 명령어예요.";
    private static final String GUILD_ONLY = "서버(길드)에서만 사용할 수 있는 명령어예요.";

    private final BotConfig config;
    private final MusicService music;
    private final WordChainManager wordChain;
    private final WikiService wikiService;
    private final WebSearchService webSearch;
    private final LolStatsService lolStats;
    private final com.remindbot.school.MealService mealService;
    private final com.remindbot.school.TimetableService timetableService;
    private final BriefingService briefingService;
    private final StatusService statusService;
    private final UpdateService updateService;
    private final HelpService helpService;

    private final AtomicBoolean greetingSent = new AtomicBoolean(false);
    private final AtomicLong applicationOwnerId = new AtomicLong(0);

    private final ExecutorService commandPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "command-worker");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService helperPool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "fetch-worker");
        t.setDaemon(true);
        return t;
    });

    public BotListener(BotConfig config,
                       MusicService music,
                       WordChainManager wordChain,
                       WikiService wikiService,
                       WebSearchService webSearch,
                       LolStatsService lolStats,
                       com.remindbot.school.MealService mealService,
                       com.remindbot.school.TimetableService timetableService,
                       BriefingService briefingService,
                       StatusService statusService,
                       UpdateService updateService,
                       HelpService helpService) {
        this.config = config;
        this.music = music;
        this.wordChain = wordChain;
        this.wikiService = wikiService;
        this.webSearch = webSearch;
        this.lolStats = lolStats;
        this.mealService = mealService;
        this.timetableService = timetableService;
        this.briefingService = briefingService;
        this.statusService = statusService;
        this.updateService = updateService;
        this.helpService = helpService;
    }

    public void shutdown() {
        commandPool.shutdownNow();
        helperPool.shutdownNow();
    }

    // ----- 기본 보내기 도우미 -----

    private void send(MessageChannel channel, String text) {
        if (channel == null || text == null || text.isBlank()) {
            return;
        }
        channel.sendMessage(MusicService.clipForDiscord(text)).queue(null, err -> { });
    }

    private void sendEmbed(MessageChannel channel, MessageEmbed embed) {
        if (channel == null) {
            return;
        }
        channel.sendMessageEmbeds(embed).queue(null, err -> { });
    }

    private void sendEmbed(MessageChannel channel, EmbedBuilder embed) {
        sendEmbed(channel, embed.build());
    }

    private void react(Message message, String emoji) {
        if (message == null) {
            return;
        }
        try {
            message.addReaction(Emoji.fromUnicode(emoji)).queue(null, err -> { });
        } catch (Exception ignored) {
            // 반응 실패는 무시
        }
    }

    private static String[] splitFirst(String text) {
        String s = text == null ? "" : text.strip();
        if (s.isEmpty()) {
            return new String[]{"", ""};
        }
        int idx = -1;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                idx = i;
                break;
            }
        }
        if (idx == -1) {
            return new String[]{s, ""};
        }
        return new String[]{s.substring(0, idx), s.substring(idx + 1).strip()};
    }

    private static boolean isAlias(String token, String... aliases) {
        if (token == null) {
            return false;
        }
        String lower = token.toLowerCase(Locale.ROOT);
        for (String alias : aliases) {
            if (alias.equals(lower)) {
                return true;
            }
        }
        return false;
    }

    // ----- Ready -----

    @Override
    public void onReady(ReadyEvent event) {
        JDA jda = event.getJDA();
        System.out.println("[ready] 로그인 완료: " + jda.getSelfUser().getName()
                + " (ID: " + jda.getSelfUser().getId() + ") · 서버 " + jda.getGuilds().size() + "개");
        try {
            ApplicationInfo info = jda.retrieveApplicationInfo().complete();
            if (info != null && info.getOwner() != null) {
                applicationOwnerId.set(info.getOwner().getIdLong());
            }
        } catch (Exception e) {
            System.err.println("[ready] 앱 소유자 확인 실패(무시): " + e.getMessage());
        }
        sendStartupGreeting(jda);
        statusService.startHeartbeat();
        briefingService.startScheduler(jda);
    }

    private void sendStartupGreeting(JDA jda) {
        if (!greetingSent.compareAndSet(false, true)) {
            return;
        }
        Long channelId = resolveStartupGreetingChannelId();
        if (channelId == null) {
            System.out.println("[ready] 시작 환영 메시지를 보낼 채널이 없어 건너뜁니다.");
            return;
        }
        TextChannel channel = jda.getTextChannelById(channelId);
        if (channel == null) {
            System.err.println("[ready] 시작 환영 메시지 채널을 찾지 못했어요: " + channelId);
            return;
        }
        try {
            channel.sendMessage(config.greeting()).queue(null, err -> { });
        } catch (Exception e) {
            System.err.println("[ready] 시작 환영 메시지 전송 실패: " + e.getMessage());
        }
    }

    /** 우선순위: WELCOME_CHANNEL_ID > 마지막 ?업데이트 채널 > 브리핑 채널 > 없음 */
    private Long resolveStartupGreetingChannelId() {
        if (config.welcomeChannelId != null) {
            return config.welcomeChannelId;
        }
        Long saved = StatusService.extractStartupChannelId(statusService.readStatusRecord());
        if (saved != null) {
            return saved;
        }
        var briefingConfig = BriefingConfig.read(config.briefingConfigFile());
        List<Long> ids = BriefingConfig.configuredChannelIds(briefingConfig, config);
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        return null;
    }

    // ----- 메시지 라우팅 -----

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) {
            return;
        }
        String content = event.getMessage().getContentRaw();
        if (content == null || content.isEmpty()) {
            return;
        }
        commandPool.submit(() -> {
            try {
                routeMessage(event, content);
            } catch (Exception e) {
                System.err.println("[command] 처리 중 오류: " + e);
                e.printStackTrace();
                send(event.getChannel(), "❌ 명령어 처리 중 문제가 생겼어요. 터미널 로그를 확인해 주세요.");
            }
        });
    }

    private void routeMessage(MessageReceivedEvent event, String content) {
        String prefix = config.prefix;
        String contentStripped = content.strip();
        if (!content.startsWith(prefix) && content.equals(contentStripped) && Hangul.isValidWordFormat(contentStripped)) {
            if (wordChain.handleWordMessage(event)) {
                return;
            }
        }
        if (!content.startsWith(prefix)) {
            return;
        }
        String trimmed = content.substring(prefix.length()).strip();
        if (trimmed.isEmpty()) {
            return;
        }
        if (UpdateService.isRecentUpdateTerm(trimmed)) {
            handleRecentUpdates(event);
            return;
        }
        String[] parts = splitFirst(trimmed);
        String token = parts[0].toLowerCase(Locale.ROOT);
        String args = parts[1];

        if (isAlias(token, "재생", "p", "play", "플레이")) {
            handlePlay(event, args);
        } else if (isAlias(token, "스킵", "s", "skip", "next", "다음곡")) {
            handleSkip(event);
        } else if (isAlias(token, "일시정지", "pause", "멈춤")) {
            handlePause(event);
        } else if (isAlias(token, "재개", "resume", "unpause", "다시재생")) {
            handleResume(event);
        } else if (isAlias(token, "정지", "stop", "멈춰")) {
            handleStop(event);
        } else if (isAlias(token, "대기열", "queue", "q", "목록")) {
            handleQueue(event);
        } else if (isAlias(token, "현재곡", "nowplaying", "np", "지금곡")) {
            handleNowPlaying(event);
        } else if (isAlias(token, "반복", "loop", "repeat")) {
            handleRepeat(event, args);
        } else if (isAlias(token, "볼륨", "volume", "vol", "v")) {
            handleVolume(event, args);
        } else if (isAlias(token, "셔플", "shuffle", "섞기")) {
            handleShuffle(event);
        } else if (isAlias(token, "나가기", "leave", "disconnect", "나감")) {
            handleLeave(event);
        } else if (isAlias(token, "단축어", "shortcut", "단축")) {
            handleShortcut(event, args);
        } else if (isAlias(token, "전적", "lol", "롤", "opgg")) {
            handleRecord(event, args);
        } else if (isAlias(token, "끝말잇기", "끝말", "wordchain")) {
            wordChain.handleCommand(event, args);
        } else if (isAlias(token, "참가", "참여", "join")) {
            wordChain.handleJoin(event);
        } else if (isAlias(token, "검색", "위키", "사전", "wiki")) {
            handleSearch(event, args);
        } else if (isAlias(token, "상태", "핑", "ping", "status")) {
            handleStatus(event);
        } else if (isAlias(token, "버전", "version", "ver")) {
            send(event.getChannel(), config.brand());
        } else if (isAlias(token, "최근업데이트", "패치노트", "업데이트내용", "changelog")) {
            handleRecentUpdates(event);
        } else if (isAlias(token, "급식", "점심", "메뉴")) {
            handleMeal(event);
        } else if (isAlias(token, "시간표", "수업")) {
            handleTimetable(event, args);
        } else if (isAlias(token, "브리핑", "아침브리핑", "날씨")) {
            if (args.startsWith("설정")) {
                handleBriefingConfig(event, args.substring("설정".length()).strip());
            } else {
                handleBriefing(event);
            }
        } else if (isAlias(token, "브리핑설정", "브리핑채널")) {
            handleBriefingConfig(event, args);
        } else if (isAlias(token, "업데이트", "업뎃", "update")) {
            handleUpdate(event);
        } else if (isAlias(token, "도움말", "help", "h", "명령어")) {
            handleHelp(event, args);
        } else {
            handleCommandNotFound(event, trimmed);
        }
    }

    private void handleCommandNotFound(MessageReceivedEvent event, String term) {
        if (UpdateService.isRecentUpdateTerm(term)) {
            handleRecentUpdates(event);
            return;
        }
        if (handleShortcutInvocation(event, term)) {
            return;
        }
        handleWikiShorthand(event, term);
    }

    // ----- 음악 명령 -----

    private void handlePlay(MessageReceivedEvent event, String query) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, GUILD_ONLY);
            return;
        }
        String q = query == null ? "" : query.strip();
        if (q.isEmpty()) {
            send(channel, "❌ 검색어나 유튜브 URL을 입력해 주세요. 예: `" + config.prefix + "재생 아이유 좋은날`");
            return;
        }
        react(event.getMessage(), "🔎");
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        if (!music.ensureVoiceConnected(guild, event.getMember(), channel, mgr)) {
            return;
        }
        mgr.textChannelId = channel.getIdLong();
        String requester = event.getAuthor().getName();
        music.loadAndQueue(mgr, q, requester, new MusicService.LoadCallback() {
            @Override
            public void onTracks(List<AudioTrack> tracks, boolean playlist) {
                boolean wasIdle;
                synchronized (mgr.scheduler) {
                    wasIdle = mgr.scheduler.isEmpty()
                            && mgr.player.getPlayingTrack() == null
                            && !mgr.player.isPaused();
                    mgr.scheduler.enqueueAll(tracks);
                }
                if (playlist) {
                    send(channel, "🎶 플레이리스트에서 **" + tracks.size() + "곡**을 대기열에 추가했어요!");
                } else if (wasIdle) {
                    send(channel, "▶️ **" + Format.safeTitle(tracks.get(0).getInfo().title, 60) + "** 재생을 시작할게요!");
                } else if (tracks.size() == 1) {
                    send(channel, "➕ 대기열에 추가: **" + Format.safeTitle(tracks.get(0).getInfo().title, 60)
                            + "** (대기열 " + mgr.scheduler.queueSize() + "곡)");
                } else {
                    send(channel, "➕ 대기열에 " + tracks.size() + "곡을 추가했어요.");
                }
                music.startNextIfIdle(mgr);
            }

            @Override
            public void onError(String message) {
                send(channel, "❌ " + message);
            }
        });
    }

    private void handleSkip(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        GuildMusicManager mgr = music.getExistingManager(guild.getIdLong());
        AudioManager am = guild.getAudioManager();
        if (mgr == null || am == null || !am.isConnected() || mgr.player.getPlayingTrack() == null) {
            send(channel, "⏭️ 지금 재생 중인 곡이 없어요.");
            return;
        }
        String title = mgr.player.getPlayingTrack().getInfo().title;
        music.skip(mgr);
        send(channel, "⏭️ 건너뛰었어요: **" + Format.safeTitle(title, 60) + "**");
    }

    private void handlePause(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        AudioManager am = guild == null ? null : guild.getAudioManager();
        if (guild == null || am == null || !am.isConnected()) {
            send(channel, "⏸️ 봇이 음성 채널에 없어요.");
            return;
        }
        GuildMusicManager mgr = music.getExistingManager(guild.getIdLong());
        if (mgr == null || mgr.player.getPlayingTrack() == null) {
            send(channel, "지금 재생 중인 곡이 없어요.");
            return;
        }
        if (mgr.player.isPaused()) {
            send(channel, "⏸️ 이미 일시정지 상태예요. `/재개`를 사용해 주세요.");
        } else {
            mgr.player.setPaused(true);
            send(channel, "⏸️ 일시정지했어요. `/재개`로 다시 재생할 수 있어요.");
        }
    }

    private void handleResume(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        AudioManager am = guild == null ? null : guild.getAudioManager();
        if (guild == null || am == null || !am.isConnected()) {
            send(channel, "▶️ 봇이 음성 채널에 없어요.");
            return;
        }
        GuildMusicManager mgr = music.getExistingManager(guild.getIdLong());
        if (mgr != null && mgr.player.isPaused()) {
            mgr.player.setPaused(false);
            send(channel, "▶️ 다시 재생할게요!");
        } else if (mgr != null && mgr.player.getPlayingTrack() != null) {
            send(channel, "▶️ 이미 재생 중이에요.");
        } else {
            send(channel, "재생 중인 곡이 없어요. `/재생`으로 노래를 틀어 보세요.");
        }
    }

    private void handleStop(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        AudioManager am = guild.getAudioManager();
        if (am == null || !am.isConnected()) {
            send(channel, "⏹️ 봇이 음성 채널에 없어요.");
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        music.stop(mgr);
        send(channel, "⏹️ 재생을 멈추고 대기열을 비웠어요. (봇은 채널에 그대로 있어요)");
    }

    private void handleLeave(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        AudioManager am = guild.getAudioManager();
        if (am == null || !am.isConnected()) {
            send(channel, "👋 봇이 이미 음성 채널에 없어요.");
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        music.leave(guild, mgr);
        send(channel, "👋 음성 채널에서 나왔어요.");
    }

    private void handleQueue(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        sendEmbed(channel, music.buildQueueEmbed(music.getManager(guild.getIdLong())));
    }

    private void handleNowPlaying(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        channel.sendMessageEmbeds(music.buildNowPlayingEmbed(mgr).build())
                .setComponents(music.buildPlayerComponents(guild.getIdLong()))
                .queue(null, err -> { });
    }

    private void handleRepeat(MessageReceivedEvent event, String mode) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        if (mode == null || mode.isBlank()) {
            mgr.scheduler.repeatMode = mgr.scheduler.repeatMode.nextMode();
        } else {
            com.remindbot.music.RepeatMode parsed = com.remindbot.music.RepeatMode.parse(mode);
            if (parsed == null) {
                send(channel, "❌ 반복 모드는 `꺼짐`, `한곡`, `전체` 중 하나로 입력해 주세요.");
                return;
            }
            mgr.scheduler.repeatMode = parsed;
        }
        music.requestPlayerUpdate(mgr, false);
        send(channel, "🔁 반복 모드: **" + mgr.scheduler.repeatMode.label() + "**");
    }

    private void handleVolume(MessageReceivedEvent event, String levelArg) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, GUILD_ONLY);
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        String raw = levelArg == null ? "" : levelArg.strip();
        if (raw.isEmpty()) {
            send(channel, "🔊 현재 볼륨: **" + mgr.scheduler.volumePercent() + "%**");
            return;
        }
        int level;
        try {
            level = Integer.parseInt(raw.split("\\s+")[0]);
        } catch (NumberFormatException e) {
            send(channel, "❌ " + MusicService.VOLUME_RANGE_ERROR);
            return;
        }
        if (!MusicService.isValidVolume(level)) {
            send(channel, "❌ " + MusicService.VOLUME_RANGE_ERROR);
            return;
        }
        if (!MusicService.isVolumeAdjustable()) {
            music.changeVolume(mgr, MusicService.FIXED_VOLUME);
            music.requestPlayerUpdate(mgr, false);
            send(channel, "🔊 이 버전은 오디오를 다시 인코딩하지 않고 그대로 전달하는 **Opus 패스스루** 방식이라 "
                    + "안드로이드(Termux)에서는 볼륨 조절을 쓸 수 없어요. 볼륨은 **"
                    + MusicService.FIXED_VOLUME + "%** 로 고정돼요.\n음량은 디스코드나 기기 볼륨으로 조절해 주세요.");
            return;
        }
        int applied = music.changeVolume(mgr, level);
        music.requestPlayerUpdate(mgr, false);
        send(channel, "🔊 볼륨을 **" + applied + "%**로 설정했어요.");
    }

    private void handleShuffle(MessageReceivedEvent event) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, SERVER_ONLY);
            return;
        }
        GuildMusicManager mgr = music.getManager(guild.getIdLong());
        int size = mgr.scheduler.queueSize();
        if (size < 2) {
            send(channel, "🔀 대기열에 2곡 이상 있어야 순서를 섞을 수 있어요.");
            return;
        }
        mgr.scheduler.shuffle(new java.util.Random());
        music.requestPlayerUpdate(mgr, false);
        send(channel, "🔀 대기열 " + size + "곡의 순서를 섞었어요!");
    }

    // ----- OP.GG 전적 -----

    private void handleRecord(MessageReceivedEvent event, String rawQuery) {
        MessageChannel channel = event.getChannel();
        SummonerProfile.SummonerQuery query;
        try {
            query = LolStatsService.parseSummonerQuery(rawQuery);
        } catch (IllegalArgumentException e) {
            send(channel, "❌ 소환사 닉네임을 입력해 주세요. 예: `" + config.prefix + "전적 Hide on bush#KR1`");
            return;
        }
        try {
            SummonerProfile profile = lolStats.fetchOpggSummoner(query);
            sendEmbed(channel, lolStats.buildRecordEmbed(profile));
        } catch (LolStatsService.OpggException e) {
            send(channel, "❌ " + e.getMessage());
        } catch (Exception e) {
            System.err.println("[opgg] 전적 조회 중 예외: " + e);
            send(channel, "❌ 전적을 불러오는 중 문제가 생겼어요. 잠시 후 다시 시도해 주세요.");
        }
    }

    // ----- 위키백과·웹 검색 -----

    private EmbedBuilder buildWikiEmbed(WikiService.WikiSummary summary,
                                        List<WebSearchService.WebSearchResult> webResults) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(Format.safePlainText(summary.title(), 100))
                .setColor(BotConfig.COLOR_PLAYING);
        if (summary.wikipediaUrl() != null && !summary.wikipediaUrl().isEmpty()) {
            embed.setUrl(summary.wikipediaUrl());
        }
        embed.setDescription(Format.clip(WikiService.limitSummarySentences(summary.extract(), 4), 4096));
        if (summary.thumbnailUrl() != null && !summary.thumbnailUrl().isEmpty()) {
            embed.setThumbnail(summary.thumbnailUrl());
        }
        String links = "[위키백과에서 보기](" + summary.wikipediaUrl() + ")  ·  "
                + "[나무위키에서 보기](" + WikiService.buildNamuwikiUrl(summary.title()) + ")  ·  "
                + "[구글에서 보기](" + WikiService.buildGoogleSearchUrl(summary.title()) + ")";
        if (webResults != null && !webResults.isEmpty()) {
            String webValue = WebSearchService.formatWebSearchLines(webResults, WebSearchService.WEB_SEARCH_MAX_RESULTS);
            if (!webValue.isEmpty()) {
                embed.addField(WebSearchService.WEB_SEARCH_RESULTS_FIELD_NAME,
                        Format.clipEmbedValue(webValue), false);
            }
        }
        embed.addField("더 보기", Format.clipEmbedValue(links), false);
        return embed;
    }

    private void handleSearch(MessageReceivedEvent event, String rawQuery) {
        MessageChannel channel = event.getChannel();
        String query = rawQuery == null ? "" : rawQuery.strip();
        if (query.isEmpty()) {
            send(channel, "검색어를 입력해 주세요. 예: `" + config.prefix + "검색 아이유`");
            return;
        }
        CompletableFuture<Object> wikiFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return wikiService.fetchSummary(query);
            } catch (Exception e) {
                return e;
            }
        }, helperPool);
        CompletableFuture<List<WebSearchService.WebSearchResult>> webFuture = CompletableFuture.supplyAsync(
                () -> webSearch.fetchWebSearchResults(query, WebSearchService.WEB_SEARCH_MAX_RESULTS, 8), helperPool);

        Object wikiResult;
        try {
            wikiResult = wikiFuture.get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            wikiResult = e;
        }
        List<WebSearchService.WebSearchResult> webResults = new ArrayList<>();
        try {
            List<WebSearchService.WebSearchResult> fetched = webFuture.get(15, TimeUnit.SECONDS);
            if (fetched != null) {
                webResults = fetched;
            }
        } catch (Exception ignored) {
            // 웹 검색 실패는 빈 목록으로 흡수
        }

        if (wikiResult instanceof WikiService.WikiSummary summary) {
            sendEmbed(channel, buildWikiEmbed(summary, webResults));
            return;
        }
        if (wikiResult instanceof WikiService.WikiException wikiException) {
            if (!wikiException.notFound) {
                send(channel, "❌ " + wikiException.getMessage());
            } else if (!webResults.isEmpty()) {
                String thumbnailUrl = webSearch.fetchWebImageUrl(query, 6);
                sendEmbed(channel, webSearch.buildWebSearchEmbed(query, webResults, thumbnailUrl));
            } else {
                send(channel, wikiService.buildWikiNotFoundMessage(query));
            }
            return;
        }
        if (wikiResult instanceof Exception) {
            System.err.println("[search] 위키백과 검색 중 예외: " + wikiResult);
            send(channel, "❌ 위키백과 문서를 불러오는 중 문제가 생겼어요. 잠시 후 다시 시도해 주세요.");
            return;
        }
        send(channel, wikiService.buildWikiNotFoundMessage(query));
    }

    /** `?리센느` 처럼 명령어가 아닌 단축 입력을 위키백과(없으면 웹 검색)에서 찾는다. */
    private boolean handleWikiShorthand(MessageReceivedEvent event, String term) {
        MessageChannel channel = event.getChannel();
        String cleaned = term == null ? "" : term.strip();
        if (!WikiService.isValidShorthand(cleaned)) {
            return false;
        }
        WikiService.WikiSummary summary;
        try {
            summary = wikiService.fetchSummary(cleaned);
        } catch (WikiService.WikiException e) {
            if (!e.notFound) {
                return false;
            }
            CompletableFuture<List<WebSearchService.WebSearchResult>> webFuture = CompletableFuture.supplyAsync(
                    () -> webSearch.fetchWebSearchResults(cleaned, 3, 8), helperPool);
            CompletableFuture<String> imageFuture = CompletableFuture.supplyAsync(
                    () -> webSearch.fetchWebImageUrl(cleaned, 6), helperPool);
            List<WebSearchService.WebSearchResult> webResults = new ArrayList<>();
            try {
                List<WebSearchService.WebSearchResult> fetched = webFuture.get(15, TimeUnit.SECONDS);
                if (fetched != null) {
                    webResults = fetched;
                }
            } catch (Exception ignored) {
                return false;
            }
            if (webResults.isEmpty()) {
                return false;
            }
            String thumbnailUrl = null;
            try {
                thumbnailUrl = imageFuture.get(10, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                thumbnailUrl = null;
            }
            sendEmbed(channel, webSearch.buildWebSearchEmbed(cleaned, webResults, thumbnailUrl));
            return true;
        } catch (Exception e) {
            return false;
        }
        sendEmbed(channel, buildWikiEmbed(summary, List.of()));
        return true;
    }

    // ----- 단축어 호출 (?N) -----

    private boolean handleShortcutInvocation(MessageReceivedEvent event, String term) {
        String[] tokens = splitFirst(term);
        if (tokens[0].isEmpty()) {
            return false;
        }
        var data = ShortcutService.read(config.shortcutsFile());
        var shortcut = ShortcutService.lookup(data, String.valueOf(event.getAuthor().getIdLong()), tokens[0], config.prefix);
        if (shortcut == null) {
            return false;
        }
        handlePlay(event, com.remindbot.util.Json.str(shortcut, "query"));
        return true;
    }

    // ----- 상태 / 업데이트 / 도움말 -----

    private void handleStatus(MessageReceivedEvent event) {
        sendEmbed(event.getChannel(), statusService.buildStatusEmbed(event.getJDA(), music));
    }

    private void handleRecentUpdates(MessageReceivedEvent event) {
        List<String> lines = updateService.fetchRecentUpdateLines(3);
        sendEmbed(event.getChannel(), updateService.buildRecentUpdatesEmbed(lines));
    }

    private boolean isBotOwner(User user) {
        if (user == null) {
            return false;
        }
        if (config.botOwnerId != 0L) {
            return user.getIdLong() == config.botOwnerId;
        }
        long ownerId = applicationOwnerId.get();
        return ownerId != 0L && user.getIdLong() == ownerId;
    }

    private void handleUpdate(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        if (!isBotOwner(event.getAuthor())) {
            send(channel, UpdateService.UPDATE_OWNER_ONLY_MESSAGE);
            return;
        }
        Message statusMsg;
        try {
            statusMsg = channel.sendMessage(UpdateService.formatUpdateProgressMessage(10, "확인 중")).complete();
        } catch (Exception e) {
            statusMsg = null;
        }
        final Message messageRef = statusMsg;
        java.util.function.Consumer<String> edit = text -> {
            if (messageRef != null) {
                try {
                    messageRef.editMessage(text).queue(null, err -> { });
                } catch (Exception ignored) {
                    // 무시
                }
            }
        };
        UpdateService.UpdateReporter reporter = new UpdateService.UpdateReporter() {
            @Override
            public void showStage(int percent, String label) {
                edit.accept(UpdateService.formatUpdateProgressMessage(percent, label));
            }

            @Override
            public void showMessage(String text) {
                edit.accept(text);
            }

            @Override
            public void showComplete(List<String> subjects) {
                List<String> lines = new ArrayList<>();
                lines.add("업데이트를 진행합니다.");
                lines.add(Format.formatProgressBar(100, 8) + " 완료");
                List<String> noteLines = UpdateService.formatUpdateNotes(subjects);
                if (!noteLines.isEmpty()) {
                    lines.addAll(noteLines);
                }
                lines.add("봇을 재시작할게요.");
                String finalText = String.join("\n", lines);
                if (messageRef != null) {
                    try {
                        messageRef.editMessage(finalText).complete();
                    } catch (Exception ignored) {
                        // 무시
                    }
                }
            }

            @Override
            public void showError(String text) {
                edit.accept(text);
            }
        };

        boolean applied = updateService.performUpdate(reporter);
        if (!applied) {
            return;
        }
        statusService.saveStartupChannelId(channel.getIdLong());
        statusService.markCleanShutdown();
        System.out.println("[update] 업데이트 적용 완료 — 재시작을 위해 정상 종료합니다.");
        try {
            Thread.sleep(400);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        System.exit(0);
    }

    private void handleHelp(MessageReceivedEvent event, String category) {
        String resolved = HelpService.normalizeCategory(category);
        MessageChannel channel = event.getChannel();
        channel.sendMessageEmbeds(helpService.buildHelpEmbed(resolved, config).build())
                .setComponents(helpService.buildComponents(resolved))
                .queue(null, err -> { });
    }

    // ----- 급식 / 시간표 / 브리핑 -----

    private void handleMeal(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        LocalDate today = LocalDate.now(BotConfig.KST);
        try {
            List<String> menu = mealService.fetchNeisMeal(today);
            sendEmbed(channel, mealService.buildMealEmbed(menu, today, false));
        } catch (Exception e) {
            sendEmbed(channel, mealService.buildMealEmbed(null, today, true));
        }
    }

    private void handleTimetable(MessageReceivedEvent event, String option) {
        MessageChannel channel = event.getChannel();
        LocalDate target = LocalDate.now(BotConfig.KST);
        if (option != null && option.contains("내일")) {
            target = target.plusDays(1);
        }
        try {
            var entries = timetableService.fetchTimetable(target);
            sendEmbed(channel, timetableService.buildTimetableEmbed(entries, target, false));
        } catch (Exception e) {
            sendEmbed(channel, timetableService.buildTimetableEmbed(null, target, true));
        }
    }

    private void handleBriefing(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        try {
            LocalDate today = LocalDate.now(BotConfig.KST);
            BriefingService.BriefingData data = briefingService.fetchBriefingData(today);
            sendEmbed(channel, briefingService.buildBriefingEmbed(data, today));
        } catch (Exception e) {
            System.err.println("[briefing] 브리핑 조회 중 예외: " + e);
            send(channel, BriefingService.BRIEFING_GENERIC_ERROR_MESSAGE);
        }
    }

    private void handleBriefingConfig(MessageReceivedEvent event, String option) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, "이 명령어는 서버 채널에서만 사용할 수 있어요.");
            return;
        }
        BriefingService.BriefingTimeOption parsed = briefingService.parseBriefingTimeAndMode(option == null ? "" : option);
        if (parsed.isError()) {
            send(channel, parsed.error() == null ? briefingService.buildBriefingTimeErrorMessage() : parsed.error());
            return;
        }
        var configJson = BriefingConfig.read(config.briefingConfigFile());
        var guilds = com.remindbot.util.Json.object(configJson, "guilds");
        if (guilds == null) {
            guilds = new com.google.gson.JsonObject();
            configJson.add("guilds", guilds);
        }
        String guildKey = String.valueOf(guild.getIdLong());

        if (parsed.isOff()) {
            if (!guilds.has(guildKey)) {
                send(channel, "이 서버에는 아침 브리핑이 설정되어 있지 않아요.");
                return;
            }
            guilds.remove(guildKey);
            if (!BriefingConfig.write(config.briefingConfigFile(), configJson)) {
                send(channel, "브리핑 설정을 저장하지 못했어요. 잠시 후 다시 시도해 주세요.");
                return;
            }
            send(channel, "이 서버의 아침 브리핑 설정을 해제했어요.");
            return;
        }

        long channelId = channel.getIdLong();
        int hour = parsed.hour() == null ? config.briefingHour : parsed.hour();
        int minute = parsed.minute() == null ? config.briefingMinute : parsed.minute();
        com.google.gson.JsonObject entry = new com.google.gson.JsonObject();
        entry.addProperty("channel_id", channelId);
        entry.addProperty("hour", hour);
        entry.addProperty("minute", minute);
        guilds.add(guildKey, entry);
        if (!BriefingConfig.write(config.briefingConfigFile(), configJson)) {
            send(channel, "브리핑 설정을 저장하지 못했어요. 잠시 후 다시 시도해 주세요.");
            return;
        }

        String timeLabel = BriefingService.formatBriefingTimeKorean(hour, minute);
        LocalDateTime kstNow = LocalDateTime.now(BotConfig.KST);
        String todayYmd = String.format("%04d%02d%02d",
                kstNow.getYear(), kstNow.getMonthValue(), kstNow.getDayOfMonth());
        var lastSent = com.remindbot.util.Json.object(configJson, "last_sent");
        String lastValue = lastSent == null ? "" : com.remindbot.util.Json.str(lastSent, String.valueOf(channelId));
        boolean alreadySentToday = todayYmd.equals(lastValue);
        int diffMinutes = (kstNow.getHour() * 60 + kstNow.getMinute()) - (hour * 60 + minute);
        String note;
        if (alreadySentToday) {
            note = "\n오늘 브리핑은 이미 보냈어요. 새 시각으로는 내일부터 보내요.";
        } else if (diffMinutes >= 0 && diffMinutes < BriefingService.WINDOW_MINUTES) {
            note = "\n오늘 " + timeLabel + "에 보내 드릴게요.";
        } else if (diffMinutes < 0) {
            note = "\n오늘 " + timeLabel + "부터 적용돼요.";
        } else {
            note = "\n오늘 " + timeLabel + "은 이미 지나서 내일부터 보내요.";
        }
        send(channel, "이 채널에 매일 **" + timeLabel + "** 아침 브리핑이 설정됐어요." + note
                + " 지금 바로 보려면 `" + config.prefix + "브리핑`을 입력해 주세요.");
    }

    // ----- 단축어 관리 (?단축어) -----

    private boolean callerCanManageAllShortcuts(MessageReceivedEvent event) {
        if (isBotOwner(event.getAuthor())) {
            return true;
        }
        Member member = event.getMember();
        return member != null && ShortcutService.isGuildManager(member);
    }

    private String shortcutTargetLabel(MessageReceivedEvent event, String userId) {
        Guild guild = event.getGuild();
        if (guild != null) {
            try {
                Member member = guild.getMemberById(Long.parseLong(userId));
                if (member != null) {
                    return Format.safePlainText(member.getEffectiveName(), 40);
                }
            } catch (Exception ignored) {
                // 멤버를 못 찾으면 멘션 표기
            }
        }
        return "<@" + userId + ">";
    }

    private static final class ResolvedTarget {
        final String userId;
        final String remainder;
        final String error;

        ResolvedTarget(String userId, String remainder, String error) {
            this.userId = userId;
            this.remainder = remainder;
            this.error = error;
        }
    }

    private ResolvedTarget resolveShortcutTarget(MessageReceivedEvent event, String ownUserId, String text) {
        ShortcutService.TargetResult target = ShortcutService.extractShortcutTarget(text);
        if (target.userId() == null || target.userId().equals(ownUserId)) {
            return new ResolvedTarget(ownUserId, target.rest(), null);
        }
        if (!callerCanManageAllShortcuts(event)) {
            return new ResolvedTarget(null, target.rest(), ShortcutService.SHORTCUT_ADMIN_TARGET_MESSAGE);
        }
        return new ResolvedTarget(target.userId(), target.rest(), null);
    }

    private void sendAdminPrivate(MessageReceivedEvent event, String content, MessageEmbed embed) {
        User author = event.getAuthor();
        try {
            author.openPrivateChannel().queue(pc -> {
                MessageCreateAction action = embed != null
                        ? pc.sendMessageEmbeds(embed)
                        : pc.sendMessage(content == null ? "" : content);
                action.setAllowedMentions(Collections.emptyList()).queue(null, err -> { });
            }, err -> { });
        } catch (Exception e) {
            System.err.println("[shortcut] 관리자 DM 전송 실패(무시): " + e.getMessage());
        }
    }

    private void replyShortcut(MessageReceivedEvent event, String targetUserId,
                               String content, MessageEmbed embed) {
        if (targetUserId == null) {
            if (embed != null) {
                sendEmbed(event.getChannel(), embed);
            } else {
                send(event.getChannel(), content);
            }
            return;
        }
        sendAdminPrivate(event, content, embed);
    }

    private String shortcutOwnerLabel(MessageReceivedEvent event, String targetUserId) {
        if (targetUserId == null) {
            Member m = event.getMember();
            String name = m != null ? m.getEffectiveName() : event.getAuthor().getName();
            return Format.safePlainText(name, 40);
        }
        return shortcutTargetLabel(event, targetUserId);
    }

    private void sendShortcutList(MessageReceivedEvent event, com.google.gson.JsonObject entries,
                                  boolean withUsage, String targetUserId) {
        if (entries == null || entries.size() == 0) {
            String text = withUsage
                    ? ShortcutService.SHORTCUT_EMPTY_MESSAGE + "\n" + ShortcutServiceUsage.usage(config.prefix)
                    : ShortcutService.SHORTCUT_EMPTY_MESSAGE;
            replyShortcut(event, targetUserId, text, null);
            return;
        }
        String ownerLabel = shortcutOwnerLabel(event, targetUserId);
        EmbedBuilder embed = new com.remindbot.shortcut.ShortcutService().buildListEmbed(
                ownerLabel, entries, withUsage, config);
        replyShortcut(event, targetUserId, null, embed.build());
    }

    /** 사용법 문구를 정적 상수처럼 쓰기 위한 작은 도우미 */
    private static final class ShortcutServiceUsage {
        static String usage(String prefix) {
            return new com.remindbot.shortcut.ShortcutService().usageLines(prefix);
        }
    }

    private void sendShortcutActionReply(MessageReceivedEvent event, String targetUserId, String content) {
        if (targetUserId == null) {
            send(event.getChannel(), content);
            return;
        }
        String label = shortcutTargetLabel(event, targetUserId);
        sendAdminPrivate(event, label + "님의 " + content, null);
    }

    private void saveShortcut(MessageReceivedEvent event, com.google.gson.JsonObject data,
                              String targetUserId, com.google.gson.JsonObject entries,
                              String rest, String replyTargetId) {
        String[] parts = splitFirst(rest);
        String rawName = parts[0];
        String query = parts[1];
        String error = ShortcutService.validateShortcutName(rawName, config);
        if (error != null) {
            replyShortcut(event, replyTargetId, error, null);
            return;
        }
        String display = ShortcutService.stripShortcutPrefix(rawName, config.prefix);
        if (query.isEmpty()) {
            replyShortcut(event, replyTargetId,
                    "검색어나 URL을 함께 입력해 주세요. 예: `" + config.prefix + "단축어 설정 "
                            + display + " 엔믹스 노래`", null);
            return;
        }
        String key = ShortcutService.normalizeShortcutName(display, config.prefix);
        com.google.gson.JsonObject entry = new com.google.gson.JsonObject();
        entry.addProperty("name", display);
        entry.addProperty("query", query);
        entries.add(key, entry);
        var users = com.remindbot.util.Json.object(data, "users");
        if (users == null) {
            users = new com.google.gson.JsonObject();
            data.add("users", users);
        }
        users.add(targetUserId, entries);
        if (!ShortcutService.write(config.shortcutsFile(), data)) {
            replyShortcut(event, replyTargetId, "단축어를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.", null);
            return;
        }
        sendShortcutActionReply(event, replyTargetId,
                "단축어 " + config.prefix + display + " -> " + query + " 저장했어요.");
    }

    private void deleteShortcut(MessageReceivedEvent event, com.google.gson.JsonObject data,
                                String targetUserId, com.google.gson.JsonObject entries,
                                String target, String replyTargetId) {
        String key = ShortcutService.normalizeShortcutName(target, config.prefix);
        if (key.isEmpty()) {
            replyShortcut(event, replyTargetId,
                    "삭제할 단축어 이름을 입력해 주세요. 예: `" + config.prefix + "단축어 삭제 N`", null);
            return;
        }
        if (!entries.has(key)) {
            if (entries.size() == 0) {
                replyShortcut(event, replyTargetId, ShortcutService.SHORTCUT_EMPTY_MESSAGE, null);
            } else {
                replyShortcut(event, replyTargetId,
                        "`" + ShortcutService.stripShortcutPrefix(target, config.prefix) + "` 단축어를 찾지 못했어요.", null);
            }
            return;
        }
        com.google.gson.JsonElement removedEl = entries.remove(key);
        String display = "";
        if (removedEl != null && removedEl.isJsonObject()) {
            display = com.remindbot.util.Json.str(removedEl.getAsJsonObject(), "name");
        }
        if (display.isEmpty()) {
            display = ShortcutService.stripShortcutPrefix(target, config.prefix);
        }
        if (display.isEmpty()) {
            display = key;
        }
        var users = com.remindbot.util.Json.object(data, "users");
        if (users == null) {
            users = new com.google.gson.JsonObject();
            data.add("users", users);
        }
        if (entries.size() > 0) {
            users.add(targetUserId, entries);
        } else {
            users.remove(targetUserId);
        }
        if (!ShortcutService.write(config.shortcutsFile(), data)) {
            replyShortcut(event, replyTargetId, "단축어를 삭제하지 못했어요. 잠시 후 다시 시도해 주세요.", null);
            return;
        }
        sendShortcutActionReply(event, replyTargetId, "단축어 " + config.prefix + display + " 삭제했어요.");
    }

    private void handleShortcut(MessageReceivedEvent event, String option) {
        Guild guild = event.getGuild();
        MessageChannel channel = event.getChannel();
        if (guild == null) {
            send(channel, "이 명령어는 서버 채널에서만 사용할 수 있어요.");
            return;
        }
        String ownUserId = String.valueOf(event.getAuthor().getIdLong());
        String text = option == null ? "" : option.strip();
        String action = "";
        String rest = "";
        if (!text.isEmpty()) {
            String[] parts = splitFirst(text);
            action = parts[0];
            rest = parts[1];
        }
        String actionKey = action.toLowerCase(Locale.ROOT);

        var data = ShortcutService.read(config.shortcutsFile());
        var entries = ShortcutService.getUserShortcuts(data, ownUserId);

        if (ShortcutService.ALL_ACTIONS.contains(actionKey)) {
            if (!callerCanManageAllShortcuts(event)) {
                send(channel, ShortcutService.SHORTCUT_ADMIN_ONLY_MESSAGE);
                return;
            }
            var users = com.remindbot.util.Json.object(data, "users");
            boolean hasAny = false;
            if (users != null) {
                for (String rawId : users.keySet()) {
                    if (ShortcutService.getUserShortcuts(data, rawId).size() > 0) {
                        hasAny = true;
                        break;
                    }
                }
            }
            if (!hasAny) {
                sendAdminPrivate(event, ShortcutService.SHORTCUT_EMPTY_MESSAGE, null);
                return;
            }
            EmbedBuilder embed = new com.remindbot.shortcut.ShortcutService().buildAllShortcutsEmbed(
                    data, id -> shortcutTargetLabel(event, id), config);
            sendAdminPrivate(event, null, embed.build());
            return;
        }

        if (text.isEmpty()) {
            sendShortcutList(event, entries, false, null);
            return;
        }

        if (ShortcutService.LIST_ACTIONS.contains(actionKey)) {
            ResolvedTarget target = resolveShortcutTarget(event, ownUserId, rest);
            if (target.error != null) {
                send(channel, target.error);
                return;
            }
            if (target.userId.equals(ownUserId)) {
                sendShortcutList(event, entries, false, null);
                return;
            }
            sendShortcutList(event, ShortcutService.getUserShortcuts(data, target.userId), false, target.userId);
            return;
        }

        if (actionKey.equals("설정") && rest.isEmpty()) {
            sendShortcutList(event, entries, true, null);
            return;
        }

        if (ShortcutService.ADD_ACTIONS.contains(actionKey)) {
            if (actionKey.equals("설정")) {
                String[] subParts = splitFirst(rest);
                if (!subParts[0].isEmpty()
                        && ShortcutService.DELETE_ACTIONS.contains(subParts[0].toLowerCase(Locale.ROOT))) {
                    ResolvedTarget target = resolveShortcutTarget(event, ownUserId, subParts[1]);
                    if (target.error != null) {
                        send(channel, target.error);
                        return;
                    }
                    var targetEntries = target.userId.equals(ownUserId)
                            ? entries : ShortcutService.getUserShortcuts(data, target.userId);
                    String shortcutName = splitFirst(target.remainder)[0];
                    deleteShortcut(event, data, target.userId, targetEntries, shortcutName,
                            target.userId.equals(ownUserId) ? null : target.userId);
                    return;
                }
            }
            ResolvedTarget target = resolveShortcutTarget(event, ownUserId, rest);
            if (target.error != null) {
                send(channel, target.error);
                return;
            }
            var targetEntries = target.userId.equals(ownUserId)
                    ? entries : ShortcutService.getUserShortcuts(data, target.userId);
            String replyTargetId = target.userId.equals(ownUserId) ? null : target.userId;
            if (actionKey.equals("설정") && target.remainder.isEmpty()) {
                sendShortcutList(event, targetEntries, true, replyTargetId);
                return;
            }
            saveShortcut(event, data, target.userId, targetEntries, target.remainder, replyTargetId);
            return;
        }

        if (ShortcutService.DELETE_ACTIONS.contains(actionKey)) {
            ResolvedTarget target = resolveShortcutTarget(event, ownUserId, rest);
            if (target.error != null) {
                send(channel, target.error);
                return;
            }
            var targetEntries = target.userId.equals(ownUserId)
                    ? entries : ShortcutService.getUserShortcuts(data, target.userId);
            String shortcutName = splitFirst(target.remainder)[0];
            deleteShortcut(event, data, target.userId, targetEntries, shortcutName,
                    target.userId.equals(ownUserId) ? null : target.userId);
            return;
        }

        send(channel, "알 수 없는 단축어 명령이에요. 예: `" + config.prefix + "단축어 설정 N 엔믹스 노래` · `"
                + config.prefix + "단축어 목록` · `" + config.prefix + "단축어 삭제 N` · `"
                + config.prefix + "단축어 전체` (관리자)");
    }

    // ----- 버튼 상호작용 -----

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (id.startsWith("help:")) {
            String category = HelpService.normalizeCategory(id.substring("help:".length()));
            event.editMessageEmbeds(helpService.buildHelpEmbed(category, config).build())
                    .setComponents(helpService.buildComponents(category))
                    .queue(null, err -> { });
            return;
        }
        if (id.startsWith("player:")) {
            commandPool.submit(() -> {
                try {
                    handlePlayerButton(event, id);
                } catch (Exception e) {
                    System.err.println("[button] 처리 중 오류: " + e);
                }
            });
        }
    }

    private void replyEphemeral(ButtonInteractionEvent event, String text) {
        event.reply(text).setEphemeral(true).queue(null, err -> { });
    }

    private void handlePlayerButton(ButtonInteractionEvent event, String id) {
        String[] parts = id.split(":");
        if (parts.length != 3) {
            return;
        }
        long guildId;
        try {
            guildId = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return;
        }
        String action = parts[2];
        Guild guild = event.getGuild();
        if (guild == null) {
            replyEphemeral(event, "서버에서만 사용할 수 있어요.");
            return;
        }
        if (guild.getIdLong() != guildId) {
            replyEphemeral(event, "이 서버의 버튼이 아니에요.");
            return;
        }
        AudioManager am = guild.getAudioManager();
        if (am.isConnected()) {
            Member member = event.getMember();
            GuildVoiceState voiceState = member == null ? null : member.getVoiceState();
            AudioChannelUnion connected = am.getConnectedChannel();
            if (voiceState == null || voiceState.getChannel() == null || connected == null
                    || voiceState.getChannel().getIdLong() != connected.getIdLong()) {
                replyEphemeral(event, "🎧 봇과 같은 음성 채널에 있을 때만 조작할 수 있어요.");
                return;
            }
        }
        GuildMusicManager mgr = music.getManager(guildId);
        switch (action) {
            case "toggle" -> {
                if (!am.isConnected() || mgr.player.getPlayingTrack() == null) {
                    replyEphemeral(event, "지금 재생 중인 곡이 없어요.");
                } else if (mgr.player.isPaused()) {
                    mgr.player.setPaused(false);
                    replyEphemeral(event, "▶️ 다시 재생할게요.");
                } else {
                    mgr.player.setPaused(true);
                    replyEphemeral(event, "⏸️ 일시정지했어요.");
                }
            }
            case "skip" -> {
                AudioTrack track = mgr.player.getPlayingTrack();
                if (track == null) {
                    replyEphemeral(event, "지금 재생 중인 곡이 없어요.");
                } else {
                    String title = track.getInfo().title;
                    music.skip(mgr);
                    replyEphemeral(event, "⏭️ 건너뛰었어요: **" + Format.safeTitle(title, 50) + "**");
                }
            }
            case "repeat" -> {
                mgr.scheduler.repeatMode = mgr.scheduler.repeatMode.nextMode();
                event.deferEdit().queue(null, err -> { });
                music.updatePlayerMessageNow(mgr, false);
            }
            case "stop" -> {
                music.stop(mgr);
                replyEphemeral(event, "⏹️ 재생을 멈추고 대기열을 비웠어요.");
            }
            case "voldown" -> changeVolumeBy(mgr, event, -MusicService.VOLUME_STEP);
            case "volup" -> changeVolumeBy(mgr, event, MusicService.VOLUME_STEP);
            default -> { }
        }
    }

    private void changeVolumeBy(GuildMusicManager mgr, ButtonInteractionEvent event, int delta) {
        if (!MusicService.isVolumeAdjustable()) {
            music.changeVolume(mgr, MusicService.FIXED_VOLUME);
            replyEphemeral(event, "🔊 Opus 패스스루 모드에서는 볼륨 조절이 안 돼요("
                    + MusicService.FIXED_VOLUME + "% 고정). 기기나 디스코드 볼륨으로 조절해 주세요.");
            return;
        }
        int newLevel = MusicService.clampVolume(mgr.scheduler.volumePercent() + delta);
        music.changeVolume(mgr, newLevel);
        music.updatePlayerMessageNow(mgr, false);
        replyEphemeral(event, "🔊 볼륨: **" + newLevel + "%**");
    }
}
