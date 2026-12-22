package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.entities.Message;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * 서버(길드)마다 하나씩 있는 Lavaplayer 플레이어·스케줄러·전송 핸들러 묶음.
 */
public class GuildMusicManager {
    public final long guildId;
    public final AudioPlayer player;
    public final TrackScheduler scheduler;
    public final AudioPlayerSendHandler sendHandler;

    private final Map<String, String> requesterNames = new ConcurrentHashMap<>();

    /** 마지막으로 ?재생 명령이 온 텍스트 채널 ID */
    public volatile long textChannelId = 0L;
    /** 지금 떠 있는 플레이어 메시지 (없으면 null) */
    public volatile Message playerMessage = null;
    public volatile ScheduledFuture<?> pendingUpdate = null;
    public volatile boolean pendingCreateIfMissing = false;
    public volatile long lastPlayerEditAt = 0L;

    public GuildMusicManager(long guildId, AudioPlayerManager manager, MusicService service) {
        this.guildId = guildId;
        this.player = manager.createPlayer();
        this.scheduler = new TrackScheduler(service, this);
        this.player.addListener(this.scheduler);
        this.sendHandler = new AudioPlayerSendHandler(this.player);
    }

    public void rememberRequester(AudioTrack track, String requesterName) {
        if (track == null) {
            return;
        }
        String identifier = track.getIdentifier();
        if (identifier != null && !identifier.isEmpty() && requesterName != null) {
            requesterNames.put(identifier, requesterName);
        }
    }

    public String requesterName(AudioTrack track) {
        if (track == null) {
            return "알 수 없음";
        }
        String identifier = track.getIdentifier();
        if (identifier == null) {
            return "알 수 없음";
        }
        String name = requesterNames.get(identifier);
        return (name == null || name.isEmpty()) ? "알 수 없음" : name;
    }
}
