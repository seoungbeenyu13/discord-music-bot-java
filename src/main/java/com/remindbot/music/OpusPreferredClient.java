package com.remindbot.music;

import com.sedmelluq.discord.lavaplayer.tools.JsonBrowser;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.CannotBeLoaded;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.ClientOptions;
import dev.lavalink.youtube.clients.skeleton.Client;
import dev.lavalink.youtube.track.format.FormatInfo;
import dev.lavalink.youtube.track.format.StreamFormat;
import dev.lavalink.youtube.track.format.TrackFormats;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * youtube-source 클라이언트를 감싸서, 포맷을 고를 때 항상 <b>WebM/Opus (itag 251/250/249)</b> 만
 * 후보로 남기는 래퍼 클라이언트.
 *
 * <p>왜 필요한가: 안드로이드(Termux, bionic)에서는 Lavaplayer 2.2.7 의 <code>libconnector.so</code>
 * (glibc 빌드)를 불러올 수 없다. youtube-source 가 기본으로 고르는 <code>audio/mp4</code>(AAC, itag 140)
 * 를 재생하면 Lavaplayer 가 AAC 를 Opus 로 변환하려고 <code>AacDecoderLibrary</code> →
 * <code>ConnectorNativeLibLoader.loadConnectorLibrary()</code> 를 부르는 순간 실패한다
 * ("Something went wrong when decoding the track").
 * 반대로 WebM/Opus 를 고르면 출력 포맷 <code>DISCORD_OPUS</code>(48kHz·스테레오·960 샘플)와
 * 입력이 같아서 Lavaplayer 가 디코더/인코더를 전혀 만들지 않고 Opus 프레임을 그대로 통과시킨다
 * (passthrough) → 네이티브 라이브러리가 전혀 필요 없다.</p>
 *
 * <p>그래서 이 래퍼는 {@link #loadFormats} 결과에서 WebM/Opus · 스테레오(2ch) 포맷만 남기고
 * <code>defaultAudioTrack=true</code> 로 표시한다. Opus 포맷이 하나도 없는 클라이언트(예: AAC 만
 * 주는 WEB/MWEB, IOS, 라이브 스트림 등)는 빈 포맷 목록을 돌려주므로 youtube-source 가 그 클라이언트를
 * 건너뛰고 다음 클라이언트를 시도한다(변환 재생으로 넘어가 크래시하는 일이 없다).</p>
 */
public final class OpusPreferredClient implements Client {
    private final Client delegate;

    public OpusPreferredClient(Client delegate) {
        this.delegate = delegate;
    }

    /**
     * 포맷 목록에서 WebM/Opus 2채널 포맷만 골라 모두 defaultAudioTrack 으로 만든다.
     * 원래 기본(default) 트랙이었던 포맷을 앞에 둔다(같은 비트레이트일 때 기본 언어 트랙 우선).
     * Opus 포맷이 없으면 빈 목록을 돌려준다 → getBestFormat() 이 예외를 던지고 다음 클라이언트로 넘어간다.
     */
    static TrackFormats preferOpus(TrackFormats original) {
        if (original == null) {
            return null;
        }
        List<StreamFormat> opusDefault = new ArrayList<>();
        List<StreamFormat> opusOther = new ArrayList<>();
        for (StreamFormat format : original.getFormats()) {
            if (format.getInfo() != FormatInfo.WEBM_OPUS) {
                continue;
            }
            // 모노(1ch)나 5.1(6ch)은 출력(스테레오)과 달라 재인코딩이 필요하다 → 제외.
            if (format.getAudioChannels() != 2L) {
                continue;
            }
            StreamFormat forced = copyAsDefault(format);
            if (format.isDefaultAudioTrack()) {
                opusDefault.add(forced);
            } else {
                opusOther.add(forced);
            }
        }
        List<StreamFormat> selected = new ArrayList<>(opusDefault.size() + opusOther.size());
        selected.addAll(opusDefault);
        selected.addAll(opusOther);
        return new TrackFormats(selected, original.getPlayerScriptUrl());
    }

    private static StreamFormat copyAsDefault(StreamFormat format) {
        return new StreamFormat(
                format.getType(),
                format.getItag(),
                format.getBitrate(),
                format.getContentLength(),
                format.getAudioChannels(),
                format.getUrl().toString(),
                format.getNParameter(),
                format.getSignature(),
                format.getSignatureKey(),
                true,
                format.isDrc());
    }

    // ----- 포맷 선택만 가로채고 나머지는 원래 클라이언트에 그대로 위임 -----

    @Override
    public TrackFormats loadFormats(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface, String videoId)
            throws CannotBeLoaded, IOException {
        TrackFormats original = delegate.loadFormats(sourceManager, httpInterface, videoId);
        TrackFormats opusOnly = preferOpus(original);
        if (opusOnly != null && opusOnly.getFormats().isEmpty()) {
            System.out.println("[youtube] 클라이언트 [" + delegate.getIdentifier()
                    + "] 는 WebM/Opus 포맷이 없어 건너뜁니다. (Android 패스스루 재생 불가)");
        }
        return opusOnly;
    }

    @Override
    public Client.PlayabilityStatus getPlayabilityStatus(JsonBrowser json, boolean isSearch)
            throws CannotBeLoaded {
        return delegate.getPlayabilityStatus(json, isSearch);
    }

    @Override
    public String getUnplayableReason(JsonBrowser json) {
        return delegate.getUnplayableReason(json);
    }

    @Override
    public AudioTrack findSelectedTrack(List<AudioTrack> tracks, String selectedTrack) {
        return delegate.findSelectedTrack(tracks, selectedTrack);
    }

    @Override
    public URI transformPlaybackUri(URI original, URI resolved) {
        return delegate.transformPlaybackUri(original, resolved);
    }

    @Override
    public AudioTrack buildAudioTrack(YoutubeAudioSourceManager sourceManager, JsonBrowser info,
                                      String videoId, String title, long duration, String author,
                                      boolean isStream) {
        return delegate.buildAudioTrack(sourceManager, info, videoId, title, duration, author, isStream);
    }

    @Override
    public String getIdentifier() {
        return delegate.getIdentifier();
    }

    @Override
    public String getPlayerParams() {
        return delegate.getPlayerParams();
    }

    @Override
    public ClientOptions getOptions() {
        return delegate.getOptions();
    }

    @Override
    public boolean canHandleRequest(String identifier) {
        return delegate.canHandleRequest(identifier);
    }

    @Override
    public boolean supportsFormatLoading() {
        return delegate.supportsFormatLoading();
    }

    @Override
    public boolean isEmbedded() {
        return delegate.isEmbedded();
    }

    @Override
    public boolean supportsOAuth() {
        return delegate.supportsOAuth();
    }

    @Override
    public boolean requirePlayerScript() {
        return delegate.requirePlayerScript();
    }

    @Override
    public void setPlaylistPageCount(int count) {
        delegate.setPlaylistPageCount(count);
    }

    @Override
    public AudioItem loadVideo(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface, String videoId)
            throws CannotBeLoaded, IOException {
        return delegate.loadVideo(sourceManager, httpInterface, videoId);
    }

    @Override
    public AudioItem loadSearch(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface, String query)
            throws CannotBeLoaded, IOException {
        return delegate.loadSearch(sourceManager, httpInterface, query);
    }

    @Override
    public AudioItem loadSearchMusic(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface, String query)
            throws CannotBeLoaded, IOException {
        return delegate.loadSearchMusic(sourceManager, httpInterface, query);
    }

    @Override
    public AudioItem loadMix(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface,
                             String mixId, String videoId) throws CannotBeLoaded, IOException {
        return delegate.loadMix(sourceManager, httpInterface, mixId, videoId);
    }

    @Override
    public AudioItem loadPlaylist(YoutubeAudioSourceManager sourceManager, HttpInterface httpInterface,
                                  String playlistId, String selectedTrack) throws CannotBeLoaded, IOException {
        return delegate.loadPlaylist(sourceManager, httpInterface, playlistId, selectedTrack);
    }
}
