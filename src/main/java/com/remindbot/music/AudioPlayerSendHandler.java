package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import net.dv8tion.jda.api.audio.AudioSendHandler;

import java.nio.ByteBuffer;

/**
 * Lavaplayer 의 오디오 프레임을 JDA 음성 전송에 연결하는 핸들러.
 *
 * <p>Lavaplayer 설정의 출력 포맷이 <code>StandardAudioDataFormats.DISCORD_OPUS</code> 이고
 * YouTube WebM/Opus 를 재생하면 프레임이 이미 Opus 20ms 패킷이다. 그래서 {@link #isOpus()} 를 true 로
 * 돌려 JDA 가 PCM 으로 착각해 다시 Opus 인코딩(opus-java 네이티브) 하는 일을 막는다.
 * (false 이면 JDA 가 Opus 바이트를 PCM 처럼 인코딩하려 들고, Android bionic 에서는 JDA 의
 * opus-java 네이티브도 로드되지 않는다.)</p>
 */
public class AudioPlayerSendHandler implements AudioSendHandler {
    private final AudioPlayer audioPlayer;
    private AudioFrame lastFrame;

    public AudioPlayerSendHandler(AudioPlayer audioPlayer) {
        this.audioPlayer = audioPlayer;
    }

    @Override
    public boolean canProvide() {
        lastFrame = audioPlayer.provide();
        return lastFrame != null;
    }

    @Override
    public ByteBuffer provide20MsAudio() {
        byte[] data = lastFrame.getData();
        return ByteBuffer.wrap(data);
    }

    @Override
    public boolean isOpus() {
        // Lavaplayer 프레임(이미 Opus)을 그대로 Discord 로 보낸다.
        return true;
    }
}
