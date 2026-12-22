package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.local.LocalAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.YoutubeSourceOptions;
import dev.lavalink.youtube.clients.AndroidMusicWithThumbnail;
import dev.lavalink.youtube.clients.AndroidVrWithThumbnail;
import dev.lavalink.youtube.clients.AndroidWithThumbnail;
import dev.lavalink.youtube.clients.IosWithThumbnail;
import dev.lavalink.youtube.clients.MWebWithThumbnail;
import dev.lavalink.youtube.clients.MusicWithThumbnail;
import dev.lavalink.youtube.clients.Tv;
import dev.lavalink.youtube.clients.TvHtml5SimplyWithThumbnail;
import dev.lavalink.youtube.clients.WebEmbeddedWithThumbnail;
import dev.lavalink.youtube.clients.WebWithThumbnail;
import dev.lavalink.youtube.clients.skeleton.Client;
import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.components.MessageTopLevelComponent;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.managers.AudioManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lavaplayer + youtube-source 기반 음악 재생 서비스.
 * 명령 처리(handle_play 등)와 임베드 구성은 bot.py 의 MusicBot 파트를 옮겼다.
 */
public final class MusicService {
    public static final int MAX_SEARCH_RESULTS = 1;      // ytsearch 결과는 첫 곡만 (ytsearch1: 과 동일)
    public static final int MAX_QUEUE_LINES = 10;
    public static final int MAX_PLAYLIST_TRACKS = 100;
    public static final int VOLUME_MIN = 0;
    public static final int VOLUME_MAX = 100;
    public static final int VOLUME_STEP = 10;
    public static final String VOLUME_RANGE_ERROR = "0~100 사이의 숫자를 입력해 주세요.";

    private final BotConfig config;
    private final DefaultAudioPlayerManager playerManager;
    private final YoutubeAudioSourceManager youtube;
    private final Map<Long, GuildMusicManager> managers = new ConcurrentHashMap<>();
    private final ScheduledExecutorService updateScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "player-message-updater");
        t.setDaemon(true);
        return t;
    });

    private volatile JDA jda;

    public interface LoadCallback {
        void onTracks(List<AudioTrack> tracks, boolean playlist);

        void onError(String message);
    }

    public MusicService(BotConfig config) {
        this.config = config;
        DefaultAudioPlayerManager pm = new DefaultAudioPlayerManager();
        pm.setFrameBufferDuration(1000);
        pm.setItemLoaderThreadPoolSize(100);
        // 출력 포맷을 DISCORD_OPUS(48kHz·스테레오·960 샘플)로 고정한다.
        // YouTube 가 WebM/Opus(itag 251/250/249)를 주면 입력 포맷과 출력 포맷이 같아서
        // Lavaplayer 가 OpusDecoder/OpusEncoder 를 만들지 않고 Opus 프레임을 그대로 통과시킨다
        // (passthrough). 그래야 libconnector.so(glibc 전용) 없이 Android bionic(Termux)에서도 재생된다.
        pm.getConfiguration().setOutputFormat(StandardAudioDataFormats.DISCORD_OPUS);
        this.youtube = createYoutubeSourceManager(config);
        this.youtube.setPlaylistPageCount(1);
        pm.registerSourceManager(this.youtube);
        // SoundCloud — 유튜브가 로그인 확인으로 막혔을 때를 위한 대체 재생원 (비로그인 검색·재생)
        pm.registerSourceManager(SoundCloudAudioSourceManager.createDefault());
        pm.registerSourceManager(new HttpAudioSourceManager());
        pm.registerSourceManager(new LocalAudioSourceManager());
        this.playerManager = pm;
    }

    /**
     * `dev.lavalink.youtube:v2:1.18.2` 에 실제로 존재하는 클라이언트만 등록한다.
     * 로그인 없이 쓸 수 있는 오디오 클라이언트를 앞에, 자주 막히는 클라이언트는 뒤에 둔다.
     * 클라이언트는 배열 순서대로 시도되므로 앞쪽이 1순위다.
     *
     * sig 해독: youtube-source 1.18.2 의 로컬 추출기(LocalSignatureCipherManager)는
     * 최신 플레이어 스크립트(player/e03ac44d/player_embed_tcl...)에서
     * "Must find sig function from script" 로 실패한다. (업스트림도 1.18.2 이후
     * 로컬 추출기 수정 없이 원격 cipher 서버 사용을 권장)
     * 따라서 YoutubeSourceOptions.setRemoteCipher(...) 로 원격 yt-cipher 서버를 연결한다.
     * 기본값은 공개 인스턴스(https://cipher.kikkia.dev/) 이고, YOUTUBE_REMOTE_CIPHER_URL 로 바꾸거나 끌 수 있다.
     */
    private static YoutubeAudioSourceManager createYoutubeSourceManager(BotConfig config) {
        // 모든 클라이언트를 OpusPreferredClient 로 감싼다.
        // youtube-source 기본 선택은 AAC(audio/mp4, itag 140)일 수 있는데, AAC 는 Lavaplayer 가
        // Opus 로 변환하려고 AacDecoderLibrary → libconnector.so 를 부르다 Android(Termux)에서 실패한다.
        // 래퍼가 항상 WebM/Opus(2ch)만 후보로 남기므로 libconnector 없이 패스스루로 재생된다.
        List<Client> clients = new ArrayList<>();
        // TVHTML5_SIMPLY — 최신 임베디드 TV 클라이언트 (Opus, 검색·영상·믹스)
        clients.add(new OpusPreferredClient(new TvHtml5SimplyWithThumbnail()));
        // MWEB — 모바일 웹 (Opus, 검색·영상·플레이리스트·믹스)
        clients.add(new OpusPreferredClient(new MWebWithThumbnail()));
        // WEB — 데스크톱 웹 (Opus, 검색·영상·플레이리스트·믹스)
        clients.add(new OpusPreferredClient(new WebWithThumbnail()));
        // ANDROID_VR (Opus, 검색·영상·플레이리스트·믹스 — 최근 '로그인 확인' 요구가 잦음)
        clients.add(new OpusPreferredClient(new AndroidVrWithThumbnail()));
        // ANDROID_MUSIC (Opus, 검색·영상·믹스)
        clients.add(new OpusPreferredClient(new AndroidMusicWithThumbnail()));
        // WEB_EMBEDDED_PLAYER (Opus, 영상 전용·임베드 재생)
        clients.add(new OpusPreferredClient(new WebEmbeddedWithThumbnail()));
        // IOS (Opus 포맷 없음 → 변환 재생, 검색·영상·플레이리스트·믹스)
        clients.add(new OpusPreferredClient(new IosWithThumbnail()));
        // ANDROID — youtube-source 가 '자주 막히는 클라이언트'로 경고하므로 뒤쪽에 둔다.
        clients.add(new OpusPreferredClient(new AndroidWithThumbnail()));
        // WEB_REMIX — 음악 검색(ytmsearch:) 전용
        clients.add(new OpusPreferredClient(new MusicWithThumbnail()));

        if (config.youtubeOauth) {
            // TVHTML5 — 1.18.2 에서 supportsOAuth() 가 true 인 유일한 클라이언트.
            // 로그인(계정 인증)이 있어야 재생할 수 있으므로 YOUTUBE_OAUTH=true 일 때만 맨 뒤에 추가한다.
            clients.add(new OpusPreferredClient(new Tv()));
        }

        YoutubeSourceOptions options = new YoutubeSourceOptions()
                .setAllowSearch(true)
                .setAllowDirectVideoIds(true)
                .setAllowDirectPlaylistIds(true);
        String remoteCipherUrl = config.youtubeRemoteCipherUrl;
        if (remoteCipherUrl != null && !remoteCipherUrl.isBlank()) {
            // url, password(없으면 null), userAgent(서버 쪽 지표용 식별자)
            options.setRemoteCipher(remoteCipherUrl, config.youtubeRemoteCipherPassword,
                    "remindbot-java/" + config.version());
            System.out.println("[youtube] 원격 cipher 서버로 sig 를 해독합니다: " + remoteCipherUrl);
        } else {
            System.out.println("[youtube] 원격 cipher 서버가 꺼져 있어 로컬 sig 해독(LocalSignatureCipherManager)을 씁니다.");
        }

        YoutubeAudioSourceManager manager = new YoutubeAudioSourceManager(options, clients.toArray(new Client[0]));
        if (config.youtubeOauth) {
            configureOauth2(manager, config.youtubeOauthRefreshToken);
        }
        return manager;
    }

    /**
     * YOUTUBE_OAUTH=true 인 경우에만 호출된다.
     * 리프레시 토큰이 없으면 useOauth2(null, false) 가 기기 인증(device code)을 시작하고,
     * youtube-source 가 INFO 로그로 "OAUTH INTEGRATION: ... go to <주소> and enter code <코드>" 를 출력한다.
     */
    private static void configureOauth2(YoutubeAudioSourceManager manager, String refreshToken) {
        String token = (refreshToken == null || refreshToken.isBlank()) ? null : refreshToken.trim();
        System.out.println("[youtube] YOUTUBE_OAUTH=true — YouTube OAuth2 인증을 켭니다.");
        if (token == null) {
            System.out.println("[youtube] 저장된 리프레시 토큰이 없어 기기 인증(device code)을 시작합니다.");
            System.out.println("[youtube] 잠시 뒤 로그에 보이는 'OAUTH INTEGRATION' 줄의 주소로 들어가 코드를 입력하세요.");
            System.out.println("[youtube] 인증이 끝나면 로그에 리프레시 토큰이 출력됩니다. .env 의 YOUTUBE_OAUTH_REFRESH_TOKEN= 에 넣어 두면 다음부터 자동 인증됩니다.");
        } else {
            System.out.println("[youtube] YOUTUBE_OAUTH_REFRESH_TOKEN 으로 OAuth2 토큰을 갱신합니다.");
        }
        try {
            manager.useOauth2(token, false);
        } catch (Exception e) {
            System.out.println("[youtube] ⚠️ OAuth2 설정에 실패했어요(" + e.getMessage() + "). OAuth 없이 계속 진행합니다.");
            return;
        }
        if (token == null) {
            startOauthTokenHintWatcher(manager);
        }
    }

    /**
     * 기기 인증이 끝나 리프레시 토큰이 발급되면, 그 토큰을 .env 에 저장하도록 안내하는 힌트를 한 번 출력한다.
     * (토큰 자체는 youtube-source 가 이미 출력하므로 여기서는 다시 찍지 않는다.)
     */
    private static void startOauthTokenHintWatcher(YoutubeAudioSourceManager manager) {
        Thread watcher = new Thread(() -> {
            long deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(15);
            try {
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(2000L);
                    String token = manager.getOauth2RefreshToken();
                    if (token != null && !token.isBlank()) {
                        System.out.println("[youtube] ✅ OAuth2 기기 인증이 완료되어 리프레시 토큰이 발급되었어요.");
                        System.out.println("[youtube]    위 로그 'OAUTH INTEGRATION: Token retrieved successfully ... (토큰)' 의 괄호 안 토큰을 복사해서");
                        System.out.println("[youtube]    .env 파일에 YOUTUBE_OAUTH_REFRESH_TOKEN=토큰  으로 넣어 두면 다음 실행부터 기기 인증 없이 OAuth2 를 씁니다.");
                        return;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "youtube-oauth-hint");
        watcher.setDaemon(true);
        watcher.start();
    }

    public void setJda(JDA jda) {
        this.jda = jda;
    }

    public AudioPlayerManager getPlayerManager() {
        return playerManager;
    }

    public GuildMusicManager getManager(long guildId) {
        return managers.computeIfAbsent(guildId,
                id -> new GuildMusicManager(id, playerManager, this));
    }

    public GuildMusicManager getExistingManager(long guildId) {
        return managers.get(guildId);
    }

    public void shutdown() {
        updateScheduler.shutdownNow();
        for (GuildMusicManager mgr : managers.values()) {
            ScheduledFuture<?> pending = mgr.pendingUpdate;
            if (pending != null) {
                pending.cancel(false);
            }
            mgr.player.destroy();
        }
        managers.clear();
        playerManager.shutdown();
    }

    public int managerCount() {
        return managers.size();
    }

    // ----- 음성 연결 -----

    /**
     * 명령을 보낸 사용자가 있는 음성 채널에 봇을 연결(또는 이동)한다.
     * 실패하면 채널에 안내 메시지를 보내고 false.
     */
    public boolean ensureVoiceConnected(Guild guild, Member member, MessageChannel channel, GuildMusicManager mgr) {
        if (guild == null || member == null) {
            return false;
        }
        if (member.getVoiceState() == null || member.getVoiceState().getChannel() == null) {
            send(channel, "🔊 먼저 사용자가 음성 채널에 들어가 주세요!");
            return false;
        }
        AudioChannel target = member.getVoiceState().getChannel();
        AudioManager audioManager = guild.getAudioManager();
        if (audioManager.isConnected()) {
            audioManager.setSendingHandler(mgr.sendHandler);
            AudioChannelUnion connected = audioManager.getConnectedChannel();
            if (connected == null || connected.getIdLong() != target.getIdLong()) {
                try {
                    audioManager.openAudioConnection(target);
                } catch (Exception e) {
                    send(channel, "❌ 음성 채널로 이동하지 못했어요: " + e.getMessage());
                    return false;
                }
            }
            return true;
        }

        GuildChannel guildChannel = guild.getGuildChannelById(target.getIdLong());
        if (guildChannel != null && !guild.getSelfMember().hasPermission(
                guildChannel, Permission.VOICE_CONNECT, Permission.VOICE_SPEAK)) {
            send(channel, "🎙️ 봇이 이 음성 채널에 **연결**하고 **말하기** 할 권한이 없어요. "
                    + "채널 권한을 확인해 주세요.");
            return false;
        }
        try {
            audioManager.setSendingHandler(mgr.sendHandler);
            audioManager.setSelfDeafened(true);
            audioManager.setConnectTimeout(25_000L);
            audioManager.openAudioConnection(target);
            return true;
        } catch (Exception e) {
            send(channel, "❌ 음성 채널에 연결하지 못했어요: " + e.getMessage());
            return false;
        }
    }

    // ----- 검색/불러오기 -----

    private static boolean looksLikeUrl(String query) {
        return query.startsWith("http://")
                || query.startsWith("https://")
                || query.startsWith("www.")
                || query.contains("youtube.com")
                || query.contains("youtu.be")
                || query.contains("soundcloud.com");
    }

    /** 유튜브 URL/검색어를 Lavaplayer 로 불러 대기열에 넣는다. 결과는 콜백으로 알려 준다. */
    public void loadAndQueue(GuildMusicManager mgr, String rawQuery, String requesterName, LoadCallback callback) {
        String query = rawQuery == null ? "" : rawQuery.strip();
        if (query.isEmpty()) {
            callback.onError("검색어나 유튜브·사운드클라우드 URL을 입력해 주세요.");
            return;
        }
        if (looksLikeUrl(query) || query.startsWith("ytsearch") || query.startsWith("scsearch")) {
            loadIdentifier(mgr, query, requesterName, callback, null);
            return;
        }
        // 검색어는 유튜브로 먼저 찾고, 유튜브가 로그인 확인 등으로 막히면 사운드클라우드로 자동 폴백한다.
        loadIdentifier(mgr, "ytsearch:" + query, requesterName, callback, query);
    }

    private void loadIdentifier(GuildMusicManager mgr, String identifier, String requesterName,
                                LoadCallback callback, String soundCloudFallbackQuery) {
        playerManager.loadItemOrdered(mgr, identifier, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                mgr.rememberRequester(track, requesterName);
                callback.onTracks(List.of(track), false);
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                List<AudioTrack> tracks = playlist.getTracks();
                if (tracks == null || tracks.isEmpty()) {
                    if (playlist.isSearchResult() && soundCloudFallbackQuery != null) {
                        loadSoundCloudFallback(mgr, soundCloudFallbackQuery, requesterName, callback);
                    } else {
                        callback.onError(playlist.isSearchResult() ? "검색 결과가 없어요." : "재생할 수 있는 영상을 찾지 못했어요.");
                    }
                    return;
                }
                if (playlist.isSearchResult()) {
                    AudioTrack first = tracks.get(0);
                    mgr.rememberRequester(first, requesterName);
                    callback.onTracks(List.of(first), false);
                    return;
                }
                int limit = Math.min(tracks.size(), MAX_PLAYLIST_TRACKS);
                List<AudioTrack> result = new ArrayList<>(tracks.subList(0, limit));
                for (AudioTrack track : result) {
                    mgr.rememberRequester(track, requesterName);
                }
                callback.onTracks(result, true);
            }

            @Override
            public void noMatches() {
                if (soundCloudFallbackQuery != null) {
                    loadSoundCloudFallback(mgr, soundCloudFallbackQuery, requesterName, callback);
                } else {
                    callback.onError("검색 결과가 없어요.");
                }
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                // AllClientsFailedException 처럼 스택이 긴 오류 메시지를 채널에 그대로 보내면
                // 2,000자 제한에 걸리므로 자세한 내용은 Termux 로그에만 남긴다.
                logLoadFailure(identifier, exception);
                if (soundCloudFallbackQuery != null) {
                    loadSoundCloudFallback(mgr, soundCloudFallbackQuery, requesterName, callback);
                } else {
                    callback.onError("유튜브 정보를 가져오지 못했어요. 잠시 후 다시 시도해 주세요.");
                }
            }
        });
    }

    /** 유튜브 검색이 로그인 요구 등으로 실패했을 때 사운드클라우드 검색(scsearch:)으로 대신 찾는다. */
    private void loadSoundCloudFallback(GuildMusicManager mgr, String query, String requesterName, LoadCallback callback) {
        System.out.println("[music] 유튜브에서 찾지 못해 사운드클라우드로 대신 검색합니다: " + query);
        playerManager.loadItemOrdered(mgr, "scsearch:" + query, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                mgr.rememberRequester(track, requesterName);
                callback.onTracks(List.of(track), false);
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                List<AudioTrack> tracks = playlist.getTracks();
                if (tracks == null || tracks.isEmpty()) {
                    callback.onError("유튜브·사운드클라우드 모두에서 검색 결과를 찾지 못했어요.");
                    return;
                }
                AudioTrack first = tracks.get(0);
                mgr.rememberRequester(first, requesterName);
                callback.onTracks(List.of(first), false);
            }

            @Override
            public void noMatches() {
                callback.onError("유튜브·사운드클라우드 모두에서 검색 결과를 찾지 못했어요.");
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                logLoadFailure("scsearch:" + query, exception);
                callback.onError("유튜브 로그인이 필요해 재생하지 못했고, 사운드클라우드에서도 찾지 못했어요. 잠시 후 다시 시도해 주세요.");
            }
        });
    }

    private static void logLoadFailure(String identifier, FriendlyException exception) {
        String message = exception == null || exception.getMessage() == null || exception.getMessage().isBlank()
                ? "알 수 없는 오류" : exception.getMessage();
        System.err.println("[music] 불러오기 실패 (" + identifier + "): " + message);
        if (exception != null) {
            exception.printStackTrace();
        }
    }

    /** 대기열에 추가한 뒤, 지금 재생 중인 곡이 없으면 바로 다음 곡을 시작한다. */
    public void startNextIfIdle(GuildMusicManager mgr) {
        synchronized (mgr.scheduler) {
            if (mgr.player.getPlayingTrack() == null && !mgr.player.isPaused()) {
                mgr.scheduler.playNext();
            }
        }
    }

    // ----- 상태 변화 콜백 -----

    public void onTrackStart(GuildMusicManager mgr, AudioTrack track) {
        requestPlayerUpdate(mgr, true);
    }

    public void onQueueEmptied(GuildMusicManager mgr) {
        requestPlayerUpdate(mgr, true);
    }

    public void notifyChannel(GuildMusicManager mgr, String text) {
        if (mgr == null || text == null || text.isBlank()) {
            return;
        }
        JDA api = this.jda;
        if (api == null || mgr.textChannelId == 0) {
            return;
        }
        TextChannel tc = api.getTextChannelById(mgr.textChannelId);
        if (tc != null) {
            tc.sendMessage(clipForDiscord(text)).queue(null, err -> { });
        }
    }

    /** 디스코드 메시지 길이 제한(2,000자)에 걸리지 않도록 안전하게 자른다. */
    public static String clipForDiscord(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() > 1900) {
            return text.substring(0, 1897) + "...";
        }
        return text;
    }

    // ----- 명령 동작 -----

    public void skip(GuildMusicManager mgr) {
        synchronized (mgr.scheduler) {
            mgr.scheduler.skipCurrent();
        }
    }

    public void stop(GuildMusicManager mgr) {
        synchronized (mgr.scheduler) {
            mgr.scheduler.stopAll();
        }
        updatePlayerMessageNow(mgr, true);
    }

    public int changeVolume(GuildMusicManager mgr, int level) {
        int clamped = mgr.scheduler.setVolumePercent(level);
        return clamped;
    }

    /**
     * 볼륨 조절 가능 여부. Android(Termux) Opus 패스스루 모드에서는 볼륨을 100 이 아닌 값으로 바꾸면
     * Lavaplayer 가 OpusDecoder/OpusEncoder(libconnector.so)를 불러 실패하므로 100% 로 고정한다.
     */
    public static boolean isVolumeAdjustable() {
        return false;
    }

    public void updatePlayerMessageNow(GuildMusicManager mgr, boolean createIfMissing) {
        ScheduledFuture<?> pending = mgr.pendingUpdate;
        if (pending != null) {
            pending.cancel(false);
        }
        mgr.pendingUpdate = null;
        mgr.pendingCreateIfMissing = false;
        editPlayerMessageNow(mgr, createIfMissing);
    }

    /** 플레이어 메시지 갱신을 0.7초 디바운스로 예약한다. (429/과도한 수정 방지) */
    public void requestPlayerUpdate(GuildMusicManager mgr, boolean createIfMissing) {
        if (createIfMissing) {
            mgr.pendingCreateIfMissing = true;
        }
        ScheduledFuture<?> existing = mgr.pendingUpdate;
        if (existing != null && !existing.isDone()) {
            return;
        }
        mgr.pendingUpdate = updateScheduler.schedule(() -> {
            try {
                boolean create = mgr.pendingCreateIfMissing;
                mgr.pendingCreateIfMissing = false;
                editPlayerMessageNow(mgr, create);
            } catch (Exception e) {
                System.err.println("[music] 플레이어 메시지 갱신 실패: " + e.getMessage());
            }
        }, 700, TimeUnit.MILLISECONDS);
    }

    private void editPlayerMessageNow(GuildMusicManager mgr, boolean createIfMissing) {
        JDA api = this.jda;
        if (api == null) {
            return;
        }
        MessageEmbed embed = buildNowPlayingEmbed(mgr).build();
        List<ActionRow> rows = buildPlayerComponents(mgr.guildId);
        Message old = mgr.playerMessage;
        if (old != null) {
            mgr.lastPlayerEditAt = System.currentTimeMillis();
            old.editMessageEmbeds(embed)
                    .setComponents(rows)
                    .queue(null, err -> {
                        mgr.playerMessage = null;
                    });
            return;
        }
        if (!createIfMissing || mgr.textChannelId == 0) {
            return;
        }
        TextChannel tc = api.getTextChannelById(mgr.textChannelId);
        if (tc == null) {
            return;
        }
        mgr.lastPlayerEditAt = System.currentTimeMillis();
        tc.sendMessageEmbeds(embed)
                .setComponents(rows)
                .queue(msg -> mgr.playerMessage = msg, err -> { });
    }

    /** `?나가기` — 대기열을 비우고 음성 채널에서 나간 뒤 플레이어 메시지를 마무리한다. */
    public void leave(Guild guild, GuildMusicManager mgr) {
        synchronized (mgr.scheduler) {
            mgr.scheduler.stopAll();
        }
        guild.getAudioManager().closeAudioConnection();
        Message old = mgr.playerMessage;
        mgr.playerMessage = null;
        if (old != null) {
            EmbedBuilder embed = new EmbedBuilder()
                    .setDescription("👋 음성 채널에서 나왔어요. 또 부르면 바로 갈게요!")
                    .setColor(BotConfig.COLOR_IDLE);
            old.editMessageEmbeds(embed.build())
                    .setComponents(Collections.<MessageTopLevelComponent>emptyList())
                    .queue(null, err -> { });
        }
    }

    // ----- 임베드 -----

    private static String linkText(AudioTrack track) {
        String title = Format.safeTitle(track.getInfo().title, 80);
        String uri = track.getInfo().uri;
        if (uri != null && !uri.isEmpty()) {
            return "[" + title + "](" + uri + ")";
        }
        return title;
    }

    private static String durationText(AudioTrack track) {
        if (track.getInfo().isStream) {
            return "🔴 LIVE";
        }
        return Format.formatDuration(track.getInfo().length, false);
    }

    public EmbedBuilder buildNowPlayingEmbed(GuildMusicManager mgr) {
        AudioTrack track = mgr.player.getPlayingTrack();
        if (track == null) {
            return new EmbedBuilder()
                    .setDescription("🔇 지금 재생 중인 곡이 없어요.\n`/재생 검색어`로 노래를 틀어 보세요!")
                    .setColor(BotConfig.COLOR_IDLE);
        }
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🎵 지금 재생 중")
                .setDescription("**" + linkText(track) + "**")
                .setColor(BotConfig.COLOR_PLAYING);
        embed.addField("⏱️ 길이", durationText(track), true);
        embed.addField("🙋 요청", Format.safeTitle(mgr.requesterName(track), 30), true);
        embed.addField("🔁 반복", mgr.scheduler.repeatMode.label(), true);
        embed.addField("📜 대기열", mgr.scheduler.queueSize() + "곡", true);
        embed.addField("🔊 볼륨", mgr.scheduler.volumePercent() + "%", true);
        String uploader = track.getInfo().author;
        if (uploader != null && !uploader.isBlank()) {
            embed.addField("📺 채널", Format.safeTitle(uploader, 40), true);
        }
        String artwork = track.getInfo().artworkUrl;
        if (artwork != null && !artwork.isBlank()) {
            embed.setThumbnail(artwork);
        }
        embed.setFooter(config.prefix + "도움말 = 명령어 목록 · 아래 버튼으로 조작");
        return embed;
    }

    public EmbedBuilder buildQueueEmbed(GuildMusicManager mgr) {
        List<AudioTrack> snapshot = mgr.scheduler.snapshot();
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("재생 대기열 (" + snapshot.size() + "곡)")
                .setColor(BotConfig.COLOR_PLAYING);
        List<String> lines = new ArrayList<>();
        AudioTrack current = mgr.player.getPlayingTrack();
        if (current != null) {
            lines.add("현재 재생: " + Format.safePlainText(current.getInfo().title, 80)
                    + " (신청: " + reqName(mgr, current) + ")");
        }
        if (snapshot.isEmpty()) {
            if (!lines.isEmpty()) {
                lines.add("");
            }
            lines.add("대기열이 비어 있어요. `/재생 검색어`로 곡을 추가해 보세요!");
            embed.setDescription(String.join("\n", lines));
            return embed;
        }
        lines.add("");
        int idx = 1;
        for (AudioTrack track : snapshot) {
            if (idx > MAX_QUEUE_LINES) {
                break;
            }
            String title = Format.safePlainText(track.getInfo().title, 80);
            String uploader = track.getInfo().author;
            String uploaderText = (uploader == null || uploader.isBlank()) ? "" : Format.safePlainText(uploader, 40);
            String label = uploaderText.isEmpty() ? title : title + " - " + uploaderText;
            lines.add(idx + ". " + label + " (신청: " + reqName(mgr, track) + ")");
            idx++;
        }
        if (snapshot.size() > MAX_QUEUE_LINES) {
            lines.add("");
            lines.add("...외 " + (snapshot.size() - MAX_QUEUE_LINES) + "곡");
        }
        String description = String.join("\n", lines);
        if (description.length() > 4000) {
            description = description.substring(0, 3999) + "…";
        }
        embed.setDescription(description);
        return embed;
    }

    private static String reqName(GuildMusicManager mgr, AudioTrack track) {
        return Format.safePlainText(mgr.requesterName(track), 30);
    }

    public List<ActionRow> buildPlayerComponents(long guildId) {
        String base = "player:" + guildId + ":";
        List<ActionRow> rows = new ArrayList<>();
        rows.add(ActionRow.of(
                Button.primary(base + "toggle", "일시정지/재개").withEmoji(Emoji.fromUnicode("⏯️")),
                Button.secondary(base + "skip", "스킵").withEmoji(Emoji.fromUnicode("⏭️")),
                Button.secondary(base + "repeat", "반복").withEmoji(Emoji.fromUnicode("🔁")),
                Button.danger(base + "stop", "정지").withEmoji(Emoji.fromUnicode("⏹️"))));
        rows.add(ActionRow.of(
                Button.secondary(base + "voldown", "-10%").withEmoji(Emoji.fromUnicode("🔉")),
                Button.secondary(base + "volup", "+10%").withEmoji(Emoji.fromUnicode("🔊"))));
        return rows;
    }

    // ----- 상태 표시 -----

    public String formatVoiceText(JDA api) {
        int connected = 0;
        int playing = 0;
        for (GuildMusicManager mgr : managers.values()) {
            Guild guild = api.getGuildById(mgr.guildId);
            if (guild == null) {
                continue;
            }
            if (guild.getAudioManager().isConnected()) {
                connected++;
                if (mgr.player.getPlayingTrack() != null) {
                    playing++;
                }
            }
        }
        return connected + "개 채널 연결 중 (" + playing + "개 재생 중) · "
                + api.getGuilds().size() + "개 서버";
    }

    public static void send(MessageChannel channel, String text) {
        if (channel == null || text == null || text.isBlank()) {
            return;
        }
        channel.sendMessage(clipForDiscord(text)).queue(null, err -> { });
    }

    /** Opus 패스스루 모드에서 고정되는 볼륨(%) */
    public static final int FIXED_VOLUME = 100;

    /** 볼륨 퍼센트 표시 (0~100) */
    public static int clampVolume(int level) {
        return Math.max(VOLUME_MIN, Math.min(VOLUME_MAX, level));
    }

    /** 볼륨이 0~100 범위인지 */
    public static boolean isValidVolume(int level) {
        return level >= VOLUME_MIN && level <= VOLUME_MAX;
    }

    /** 대소문자 구분 없는 명령어 비교 도우미 */
    public static boolean equalsCommand(String token, String... aliases) {
        if (token == null) {
            return false;
        }
        String lower = token.toLowerCase(Locale.ROOT);
        for (String alias : aliases) {
            if (alias.toLowerCase(Locale.ROOT).equals(lower)) {
                return true;
            }
        }
        return false;
    }
}
