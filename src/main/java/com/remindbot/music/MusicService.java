package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.local.LocalAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.AndroidVrWithThumbnail;
import dev.lavalink.youtube.clients.MusicWithThumbnail;
import dev.lavalink.youtube.clients.WebEmbeddedWithThumbnail;
import dev.lavalink.youtube.clients.WebWithThumbnail;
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
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.LayoutComponent;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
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
        this.youtube = new YoutubeAudioSourceManager(true,
                new MusicWithThumbnail(),
                new AndroidVrWithThumbnail(),
                new WebWithThumbnail(),
                new WebEmbeddedWithThumbnail());
        this.youtube.setPlaylistPageCount(1);
        pm.registerSourceManager(this.youtube);
        pm.registerSourceManager(new HttpAudioSourceManager());
        pm.registerSourceManager(new LocalAudioSourceManager());
        this.playerManager = pm;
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
                || query.contains("youtu.be");
    }

    /** 유튜브 URL/검색어를 Lavaplayer 로 불러 대기열에 넣는다. 결과는 콜백으로 알려 준다. */
    public void loadAndQueue(GuildMusicManager mgr, String rawQuery, String requesterName, LoadCallback callback) {
        String query = rawQuery == null ? "" : rawQuery.strip();
        if (query.isEmpty()) {
            callback.onError("검색어나 유튜브 URL을 입력해 주세요.");
            return;
        }
        String identifier;
        if (looksLikeUrl(query) || query.startsWith("ytsearch")) {
            identifier = query;
        } else {
            identifier = "ytsearch:" + query;
        }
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
                    callback.onError(playlist.isSearchResult() ? "검색 결과가 없어요." : "재생할 수 있는 영상을 찾지 못했어요.");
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
                callback.onError("검색 결과가 없어요.");
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                String message = exception == null ? null : exception.getMessage();
                if (message == null || message.isBlank()) {
                    callback.onError("유튜브 정보를 가져오지 못했어요.");
                } else {
                    callback.onError("유튜브 정보를 가져오지 못했어요: " + message);
                }
            }
        });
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
        JDA api = this.jda;
        if (api == null || mgr.textChannelId == 0) {
            return;
        }
        TextChannel tc = api.getTextChannelById(mgr.textChannelId);
        if (tc != null) {
            tc.sendMessage(text).queue(null, err -> { });
        }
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
                    .setComponents(Collections.<LayoutComponent>emptyList())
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
        if (channel == null) {
            return;
        }
        channel.sendMessage(text).queue(null, err -> { });
    }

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
