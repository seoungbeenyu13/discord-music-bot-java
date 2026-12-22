package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.remindbot.util.Format;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Random;

/**
 * 서버별 대기열·반복·볼륨을 관리하고, 곡이 끝나면 다음 곡을 자동으로 재생한다.
 */
public class TrackScheduler extends AudioEventAdapter {
    private final MusicService service;
    private final GuildMusicManager manager;
    private final Deque<AudioTrack> queue = new ArrayDeque<>();

    public volatile RepeatMode repeatMode = RepeatMode.OFF;
    public volatile int volumePercent = 100;

    public TrackScheduler(MusicService service, GuildMusicManager manager) {
        this.service = service;
        this.manager = manager;
    }

    // ----- 대기열 -----

    public synchronized boolean isEmpty() {
        return queue.isEmpty();
    }

    public synchronized int queueSize() {
        return queue.size();
    }

    public synchronized List<AudioTrack> snapshot() {
        return new ArrayList<>(queue);
    }

    public synchronized void enqueue(AudioTrack track) {
        if (track != null) {
            queue.addLast(track);
        }
    }

    public synchronized void enqueueAll(List<AudioTrack> tracks) {
        if (tracks != null) {
            for (AudioTrack track : tracks) {
                if (track != null) {
                    queue.addLast(track);
                }
            }
        }
    }

    public synchronized void enqueueFront(AudioTrack track) {
        if (track != null) {
            queue.addFirst(track);
        }
    }

    private synchronized AudioTrack pollFirst() {
        return queue.pollFirst();
    }

    public synchronized void clear() {
        queue.clear();
    }

    public void shuffle(Random rng) {
        synchronized (this) {
            List<AudioTrack> items = new ArrayList<>(queue);
            Collections.shuffle(items, rng);
            queue.clear();
            queue.addAll(items);
        }
    }

    // ----- 볼륨 -----

    public int setVolumePercent(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        // Android(Termux) Opus 패스스루 모드: Lavaplayer 는 플레이어 볼륨이 100 이 아니면
        // OpusDecoder/OpusEncoder(libconnector.so)를 불러 재인코딩하므로, 실제 볼륨은 항상 100 으로 둔다.
        // (볼륨을 100 이 아닌 값으로 바꾸면 Android bionic 에서 libconnector 로드가 실패한다.)
        if (clamped != MusicService.FIXED_VOLUME) {
            System.out.println("[music] Opus 패스스루 모드에서는 볼륨을 바꿀 수 없어 "
                    + MusicService.FIXED_VOLUME + "% 로 유지합니다. (요청: " + clamped + "%)");
        }
        volumePercent = MusicService.FIXED_VOLUME;
        manager.player.setVolume(MusicService.FIXED_VOLUME);
        return volumePercent;
    }

    public int volumePercent() {
        return volumePercent;
    }

    // ----- 재생 흐름 -----

    public void playNext() {
        AudioTrack next = pollFirst();
        if (next == null) {
            manager.player.startTrack(null, false);
            service.onQueueEmptied(manager);
            return;
        }
        // 일시정지 상태에서 스킵한 경우에도 다음 곡은 바로 재생되게 한다.
        if (manager.player.isPaused()) {
            manager.player.setPaused(false);
        }
        manager.player.startTrack(next, false);
    }

    public void skipCurrent() {
        playNext();
    }

    public void stopAll() {
        clear();
        repeatMode = RepeatMode.OFF;
        manager.player.setPaused(false);
        manager.player.stopTrack();
    }

    @Override
    public void onTrackStart(AudioPlayer player, AudioTrack track) {
        service.onTrackStart(manager, track);
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason endReason) {
        if (!endReason.mayStartNext) {
            return;
        }
        if (track != null) {
            if (repeatMode == RepeatMode.ONE) {
                enqueueFront(track.makeClone());
            } else if (repeatMode == RepeatMode.ALL) {
                enqueue(track.makeClone());
            }
        }
        playNext();
    }

    @Override
    public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException exception) {
        String title = track == null ? "알 수 없음" : Format.safeTitle(track.getInfo().title, 50);
        // AllClientsFailedException 같은 긴 스택은 Termux 로그에만 남기고,
        // 디스코드에는 2,000자 제한에 걸리지 않는 짧은 한 줄 안내만 보낸다.
        String detail = exception == null || exception.getMessage() == null || exception.getMessage().isBlank()
                ? "알 수 없는 오류" : exception.getMessage();
        System.err.println("[music] **" + title + "** 재생 중 오류: " + detail);
        if (exception != null) {
            exception.printStackTrace();
        }
        service.notifyChannel(manager,
                "⚠️ **" + title + "** 재생 중 오류가 생겨 다음 곡으로 넘어갈게요. (자세한 내용은 Termux 로그 확인)");
    }

    @Override
    public void onTrackStuck(AudioPlayer player, AudioTrack track, long thresholdMs) {
        String title = track == null ? "알 수 없음" : Format.safeTitle(track.getInfo().title, 50);
        service.notifyChannel(manager,
                "⚠️ **" + title + "** 재생이 멈춰서 다음 곡으로 넘어갔어요.");
        player.stopTrack();
        playNext();
    }
}
