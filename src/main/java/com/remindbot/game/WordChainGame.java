package com.remindbot.game;

import com.remindbot.util.Hangul;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;

/**
 * 채널 하나에서 진행 중인 한글 끝말잇기 상태.
 */
public class WordChainGame {
    public static final String MODE_MULTI = "multi";
    public static final String MODE_BOT = "bot";
    public static final String PHASE_LOBBY = "lobby";
    public static final String PHASE_PLAYING = "playing";
    public static final int LOBBY_SECONDS = 5;
    public static final int TURN_SECONDS = 8;
    public static final int MAX_STRIKES = 3;
    public static final String BOT_NAME = "봇";

    public final long channelId;
    public final MessageChannel channel;
    public final String mode;
    public String phase;
    public final long starterId;
    public final String starterName;

    public final Set<Long> participants = new LinkedHashSet<>();
    public final Map<Long, String> participantNames = new HashMap<>();
    public String currentWord = "";
    public Long lastPlayerId = null;
    public String lastPlayerName = "";
    public int chainCount = 0;
    public final Set<String> usedWords = new LinkedHashSet<>();
    public final Map<Long, Integer> strikes = new HashMap<>();
    public final long createdAt = System.currentTimeMillis();

    public volatile ScheduledFuture<?> turnTimer = null;
    public volatile ScheduledFuture<?> lobbyTimer = null;

    public WordChainGame(long channelId, MessageChannel channel, String mode, String phase,
                         long starterId, String starterName) {
        this.channelId = channelId;
        this.channel = channel;
        this.mode = mode;
        this.phase = phase;
        this.starterId = starterId;
        this.starterName = starterName;
    }

    public boolean isBotMode() {
        return MODE_BOT.equals(mode);
    }

    public void cancelTurnTimer() {
        ScheduledFuture<?> timer = turnTimer;
        turnTimer = null;
        if (timer != null) {
            timer.cancel(false);
        }
    }

    public void cancelLobbyTimer() {
        ScheduledFuture<?> timer = lobbyTimer;
        lobbyTimer = null;
        if (timer != null) {
            timer.cancel(false);
        }
    }

    public Set<Character> requiredStarts() {
        if (currentWord == null || currentWord.isEmpty()) {
            return Set.of();
        }
        return Hangul.allowedStartChars(currentWord);
    }

    public boolean addParticipant(long userId, String displayName) {
        if (participants.contains(userId)) {
            return false;
        }
        participants.add(userId);
        participantNames.put(userId, (displayName == null || displayName.isEmpty())
                ? String.valueOf(userId) : displayName);
        return true;
    }

    public boolean removeParticipant(long userId) {
        if (!participants.remove(userId)) {
            return false;
        }
        participantNames.remove(userId);
        if (lastPlayerId != null && lastPlayerId == userId) {
            lastPlayerId = null;
            lastPlayerName = "";
        }
        return true;
    }

    public String participantLabel(long userId) {
        String name = participantNames.get(userId);
        return (name == null || name.isEmpty()) ? String.valueOf(userId) : name;
    }

    public String modeLabel() {
        return MODE_BOT.equals(mode) ? "봇 대전 (1:1)" : "멀티플레이";
    }

    public int remainingChances(long userId) {
        int used = strikes.getOrDefault(userId, 0);
        return Math.max(MAX_STRIKES - used, 0);
    }
}
