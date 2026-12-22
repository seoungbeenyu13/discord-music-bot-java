package com.remindbot.game;

import com.remindbot.BotConfig;
import com.remindbot.search.WikiService;
import com.remindbot.util.Format;
import com.remindbot.util.Hangul;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 한글 끝말잇기 미니 게임 (?끝말잇기 · ?참가).
 * 두음법칙 허용 · 매 턴 8초 타이머 · 기회 3번 · 내장 사전 + 위키백과 낱말 확인.
 * (bot.py 의 WordChain 파트를 그대로 옮겼습니다.)
 */
public final class WordChainManager {
    public static final String WORDCHAIN_NO_GAME_MESSAGE = "진행 중인 끝말잇기가 없어요.";
    public static final String WORDCHAIN_LOOKUP_FAILED_MESSAGE = "단어를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.";

    private static final Set<String> START_ALIASES = Set.of("시작", "start", "멀티", "multi", "함께", "여럿");
    private static final Set<String> BOT_MODE_ALIASES = Set.of("봇", "솔로", "bot", "solo", "1:1");
    private static final Set<String> END_ALIASES = Set.of("종료", "중지", "끝", "포기", "stop", "end");
    private static final Set<String> STATUS_ALIASES = Set.of("상태", "status");
    private static final Set<String> JOIN_ALIASES = Set.of("참여", "참가", "join");
    private static final Set<String> LEAVE_ALIASES = Set.of("나가기", "퇴장", "leave");

    private final BotConfig config;
    private final WikiService wikiService;
    private final Map<Long, WordChainGame> games = new ConcurrentHashMap<>();
    private final Random rng = new Random();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "wordchain-timer");
        t.setDaemon(true);
        return t;
    });

    private record TurnCheck(boolean ok, String code, String message) {}

    public WordChainManager(BotConfig config, WikiService wikiService) {
        this.config = config;
        this.wikiService = wikiService;
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }

    // ----- 메시지 보내기 도우미 -----

    private void send(MessageChannel channel, String text) {
        if (channel == null) {
            return;
        }
        channel.sendMessage(text).queue(null, err -> { });
    }

    private void sendEmbed(MessageChannel channel, EmbedBuilder embed) {
        if (channel == null) {
            return;
        }
        channel.sendMessageEmbeds(embed.build()).queue(null, err -> { });
    }

    private void sendSummary(MessageChannel channel, String text, WordChainGame game) {
        if (channel == null) {
            return;
        }
        channel.sendMessage(text).setEmbeds(buildSummaryEmbed(game).build()).queue(null, err -> { });
    }

    private void react(Message message, String unicodeEmoji) {
        if (message == null) {
            return;
        }
        try {
            message.addReaction(Emoji.fromUnicode(unicodeEmoji)).queue(null, err -> { });
        } catch (Exception ignored) {
            // 반응 실패는 게임 진행을 막지 않는다
        }
    }

    private static String displayName(Member member, User user) {
        if (member != null) {
            String name = member.getEffectiveName();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        }
        if (user != null) {
            String name = user.getName();
            if (name != null && !name.isEmpty()) {
                return name;
            }
            return String.valueOf(user.getIdLong());
        }
        return "?";
    }

    // ----- 임베드 -----

    public String turnRuleText() {
        return "매 턴 " + WordChainGame.TURN_SECONDS + "초 제한! 시간 초과하면 탈락, "
                + "무효 단어는 기회 " + WordChainGame.MAX_STRIKES + "번까지 계속할 수 있어요.";
    }

    public EmbedBuilder buildStartEmbed(WordChainGame game) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("끝말잇기 시작 · " + game.modeLabel())
                .setColor(BotConfig.COLOR_PLAYING);
        String turnRule = turnRuleText() + "\n";
        if (game.isBotMode()) {
            embed.setDescription("2글자 이상 한글 단어를 치면 봇이 바로 답해요.\n"
                    + "두음법칙도 인정돼요 (예: 력 → 역).\n"
                    + turnRule
                    + "끝내려면 `" + config.prefix + "끝말잇기 종료`");
        } else {
            embed.setDescription("2글자 이상 한글 단어로 이어 가요. 두음법칙도 인정돼요 (예: 력 → 역).\n"
                    + "같은 사람이 연달아 두 번 칠 수 없어요.\n"
                    + turnRule
                    + "참여: `" + config.prefix + "참가` · `" + config.prefix + "끝말잇기 참여` · "
                    + "나가기: `" + config.prefix + "끝말잇기 나가기` · "
                    + "끝내기: `" + config.prefix + "끝말잇기 종료`");
        }
        return embed;
    }

    public EmbedBuilder buildSummaryEmbed(WordChainGame game) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("끝말잇기 종료")
                .setColor(BotConfig.COLOR_IDLE);
        embed.addField("모드", game.modeLabel(), true);
        embed.addField("이어간 횟수", game.chainCount + "번", true);
        embed.addField("마지막 단어", game.currentWord == null || game.currentWord.isEmpty() ? "없음" : game.currentWord, true);
        embed.addField("사용 단어 수", game.usedWords.size() + "개", true);
        return embed;
    }

    public EmbedBuilder buildStatusEmbed(WordChainGame game) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("끝말잇기 상태")
                .setColor(BotConfig.COLOR_PLAYING);
        Set<Character> starts = game.requiredStarts();
        String nextText;
        if (WordChainGame.PHASE_LOBBY.equals(game.phase)) {
            nextText = "모집 중 (곧 시작)";
        } else if (!starts.isEmpty()) {
            nextText = Hangul.formatStarts(starts);
        } else {
            nextText = "자유롭게 첫 단어 입력";
        }
        embed.addField("모드", game.modeLabel(), true);
        embed.addField("현재 단어", game.currentWord == null || game.currentWord.isEmpty() ? "없음" : game.currentWord, true);
        embed.addField("다음 시작 글자", nextText, true);
        embed.addField("이어간 횟수", game.chainCount + "번", true);
        embed.addField("마지막 플레이어", game.lastPlayerName == null || game.lastPlayerName.isEmpty()
                ? "없음" : game.lastPlayerName, true);
        embed.addField("참가자", game.participants.size() + "명 · 참여: `" + config.prefix + "참가` / `"
                + config.prefix + "끝말잇기 참여`", false);
        List<String> chances = new ArrayList<>();
        List<Long> ids = new ArrayList<>(game.participants);
        Collections.sort(ids);
        for (Long uid : ids) {
            chances.add(game.participantLabel(uid) + " " + game.remainingChances(uid) + "/" + WordChainGame.MAX_STRIKES);
        }
        String chancesText = chances.isEmpty() ? "없음" : String.join(" · ", chances);
        embed.addField("남은 기회",
                "무효 단어는 기회 " + WordChainGame.MAX_STRIKES + "번까지 · " + chancesText, false);
        return embed;
    }

    // ----- 옵션 해석 -----

    /** `?끝말잇기` 인자를 (동작, 값)으로 바꾼다. 동작: start/end/status/join/leave/unknown */
    public static String[] normalizeOption(String option) {
        String text = option == null ? "" : option.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || START_ALIASES.contains(text)) {
            return new String[]{"start", WordChainGame.MODE_MULTI};
        }
        if (BOT_MODE_ALIASES.contains(text)) {
            return new String[]{"start", WordChainGame.MODE_BOT};
        }
        if (END_ALIASES.contains(text)) {
            return new String[]{"end", null};
        }
        if (STATUS_ALIASES.contains(text)) {
            return new String[]{"status", null};
        }
        if (JOIN_ALIASES.contains(text)) {
            return new String[]{"join", null};
        }
        if (LEAVE_ALIASES.contains(text)) {
            return new String[]{"leave", null};
        }
        return new String[]{"unknown", null};
    }

    // ----- 명령어 -----

    public void handleCommand(MessageReceivedEvent event, String option) {
        String[] parsed = normalizeOption(option);
        String action = parsed[0];
        String value = parsed[1];
        MessageChannel channel = event.getChannel();
        if (action.equals("unknown")) {
            send(channel, "알 수 없는 모드예요. `" + config.prefix + "끝말잇기` (멀티) · `"
                    + config.prefix + "끝말잇기 봇` (1:1) · `" + config.prefix + "끝말잇기 상태` · `"
                    + config.prefix + "끝말잇기 종료`");
            return;
        }
        if (action.equals("join")) {
            handleJoin(event);
            return;
        }
        if (action.equals("leave")) {
            handleLeave(event);
            return;
        }

        long channelId = channel.getIdLong();
        synchronized (this) {
            if (action.equals("status")) {
                WordChainGame game = games.get(channelId);
                if (game == null) {
                    send(channel, WORDCHAIN_NO_GAME_MESSAGE);
                    return;
                }
                sendEmbed(channel, buildStatusEmbed(game));
                return;
            }
            if (action.equals("end")) {
                WordChainGame game = removeGame(channelId);
                if (game == null) {
                    send(channel, WORDCHAIN_NO_GAME_MESSAGE);
                    return;
                }
                sendEmbed(channel, buildSummaryEmbed(game));
                return;
            }
            WordChainGame existing = games.get(channelId);
            if (existing != null) {
                send(channel, "이 채널에 이미 끝말잇기가 진행 중이에요 (" + existing.modeLabel() + ").\n"
                        + "`" + config.prefix + "끝말잇기 상태`로 확인하거나 "
                        + "`" + config.prefix + "끝말잇기 종료`로 끝낼 수 있어요.");
                return;
            }
            startGame(event, channel, value == null ? WordChainGame.MODE_MULTI : value);
        }
    }

    private void startGame(MessageReceivedEvent event, MessageChannel channel, String mode) {
        long channelId = channel.getIdLong();
        long userId = event.getAuthor().getIdLong();
        String userName = displayName(event.getMember(), event.getAuthor());
        if (WordChainGame.MODE_BOT.equals(mode)) {
            WordChainGame game = new WordChainGame(channelId, channel, WordChainGame.MODE_BOT,
                    WordChainGame.PHASE_PLAYING, userId, userName);
            game.addParticipant(userId, userName);
            games.put(channelId, game);
            sendEmbed(channel, buildStartEmbed(game));
            startTurnTimer(game);
            return;
        }
        WordChainGame game = new WordChainGame(channelId, channel, WordChainGame.MODE_MULTI,
                WordChainGame.PHASE_LOBBY, userId, userName);
        game.addParticipant(userId, userName);
        games.put(channelId, game);
        send(channel, "끝말잇기 모집 중! " + WordChainGame.LOBBY_SECONDS + "초 안에 `" + config.prefix
                + "참가`를 입력해 주세요. (현재 " + game.participants.size() + "명)\n"
                + turnRuleText() + "\n"
                + "`" + config.prefix + "끝말잇기 참여`도 같은 명령이에요. · "
                + "끝내려면 `" + config.prefix + "끝말잇기 종료`");
        game.lobbyTimer = scheduler.schedule(() -> onLobbyFinished(game), WordChainGame.LOBBY_SECONDS, TimeUnit.SECONDS);
    }

    private void onLobbyFinished(WordChainGame game) {
        synchronized (this) {
            if (games.get(game.channelId) != game || !WordChainGame.PHASE_LOBBY.equals(game.phase)) {
                return;
            }
            String opening = WordChainWords.pickOpening(game.usedWords, rng);
            if (!opening.isEmpty()) {
                game.usedWords.add(opening);
                game.currentWord = opening;
            }
            game.phase = WordChainGame.PHASE_PLAYING;
            List<Long> ids = new ArrayList<>(game.participants);
            Collections.sort(ids);
            List<String> names = new ArrayList<>();
            for (Long uid : ids) {
                names.add(game.participantLabel(uid));
            }
            String joinedNames = String.join(", ", names);
            String turnRule = turnRuleText();
            if (!opening.isEmpty()) {
                send(game.channel, "끝말잇기 시작! 참가자: " + joinedNames + " (" + names.size() + "명)\n"
                        + turnRule + "\n"
                        + "첫 단어: **" + opening + "** → 다음 시작 글자: **"
                        + Hangul.formatStarts(game.requiredStarts()) + "**");
            } else {
                send(game.channel, "끝말잇기 시작! 참가자: " + joinedNames + " (" + names.size() + "명)\n"
                        + turnRule + "\n"
                        + "첫 단어를 자유롭게 입력해 주세요.");
            }
            startTurnTimer(game);
        }
    }

    public void handleJoin(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        long channelId = channel.getIdLong();
        long userId = event.getAuthor().getIdLong();
        String userName = displayName(event.getMember(), event.getAuthor());
        synchronized (this) {
            WordChainGame game = games.get(channelId);
            if (game == null) {
                send(channel, "진행 중인 끝말잇기가 없어요. `" + config.prefix + "끝말잇기`로 시작해 주세요.");
                return;
            }
            if (!WordChainGame.MODE_MULTI.equals(game.mode)) {
                send(channel, "봇 대전은 시작한 사람만 참가할 수 있어요.");
                return;
            }
            if (!WordChainGame.PHASE_LOBBY.equals(game.phase)) {
                send(channel, "이미 진행 중인 게임이에요. 다음 판에 " + config.prefix + "참가해 주세요!");
                return;
            }
            if (game.participants.contains(userId)) {
                react(event.getMessage(), "✅");
                send(channel, "이미 참가 중이에요. (현재 " + game.participants.size() + "명)");
                return;
            }
            game.addParticipant(userId, userName);
            react(event.getMessage(), "✅");
            send(channel, userName + " 님 참가 완료! (현재 " + game.participants.size() + "명)");
        }
    }

    public void handleLeave(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        long channelId = channel.getIdLong();
        long userId = event.getAuthor().getIdLong();
        synchronized (this) {
            WordChainGame game = games.get(channelId);
            if (game == null) {
                send(channel, WORDCHAIN_NO_GAME_MESSAGE);
                return;
            }
            if (!game.participants.contains(userId)) {
                send(channel, "참가 중인 끝말잇기가 없어요.");
                return;
            }
            String userName = game.participantLabel(userId);
            game.removeParticipant(userId);
            if (game.participants.isEmpty()) {
                removeGame(channelId);
                sendSummary(channel, "참여자가 모두 나가서 끝말잇기를 종료했어요.", game);
                return;
            }
            send(channel, userName + " 님 나가기 완료. (현재 " + game.participants.size() + "명)");
        }
    }

    // ----- 타이머 / 탈락 -----

    private void startTurnTimer(WordChainGame game) {
        game.cancelTurnTimer();
        if (!WordChainGame.PHASE_PLAYING.equals(game.phase)) {
            return;
        }
        final int turnMarker = game.chainCount;
        game.turnTimer = scheduler.schedule(() -> onTurnTimeout(game, turnMarker),
                WordChainGame.TURN_SECONDS, TimeUnit.SECONDS);
    }

    private void onTurnTimeout(WordChainGame game, int turnMarker) {
        synchronized (this) {
            if (games.get(game.channelId) != game
                    || !WordChainGame.PHASE_PLAYING.equals(game.phase)
                    || game.chainCount != turnMarker) {
                return;
            }
            removeGame(game.channelId);
            if (game.isBotMode()) {
                sendSummary(game.channel, "시간 초과! " + WordChainGame.TURN_SECONDS + "초 안에 입력하지 못했어요. 봇 승리!", game);
            } else {
                sendSummary(game.channel, "시간 초과! " + WordChainGame.TURN_SECONDS + "초 안에 이어가지 못해 게임이 끝났어요.", game);
            }
        }
    }

    private void eliminatePlayer(WordChainGame game, long userId, String userName) {
        if (game.isBotMode()) {
            removeGame(game.channelId);
            sendSummary(game.channel, userName + " 님 탈락! 봇 승리!", game);
            return;
        }
        boolean hadMultiple = game.participants.size() >= 2;
        game.removeParticipant(userId);
        List<Long> remaining = new ArrayList<>(game.participants);
        Collections.sort(remaining);
        if (remaining.isEmpty()) {
            removeGame(game.channelId);
            sendSummary(game.channel, userName + " 님 탈락! 게임 종료!", game);
            return;
        }
        if (remaining.size() == 1 && hadMultiple) {
            String winnerName = game.participantLabel(remaining.get(0));
            removeGame(game.channelId);
            sendSummary(game.channel, userName + " 님 탈락! " + winnerName + " 님 승리!", game);
            return;
        }
        startTurnTimer(game);
        send(game.channel, userName + " 님 탈락! (남은 참가자 " + remaining.size() + "명)");
    }

    private int applyStrike(WordChainGame game, long userId, String userName, String reason) {
        int strikes = game.strikes.getOrDefault(userId, 0) + 1;
        game.strikes.put(userId, strikes);
        int remaining = Math.max(WordChainGame.MAX_STRIKES - strikes, 0);
        send(game.channel, reason + " (남은 기회 " + remaining + "/" + WordChainGame.MAX_STRIKES + ")");
        if (remaining <= 0) {
            eliminatePlayer(game, userId, userName);
        }
        return remaining;
    }

    private WordChainGame removeGame(long channelId) {
        WordChainGame game = games.remove(channelId);
        if (game != null) {
            game.cancelTurnTimer();
            game.cancelLobbyTimer();
        }
        return game;
    }

    // ----- 단어 턴 처리 -----

    private TurnCheck checkTurn(WordChainGame game, long userId, String word) {
        if (!Hangul.isValidWordFormat(word)) {
            return new TurnCheck(false, "format", "2글자 이상 한글 단어만 입력할 수 있어요.");
        }
        if (!game.participants.contains(userId)) {
            return new TurnCheck(false, "not_participant", "이 게임의 참가자가 아니에요.");
        }
        if (!WordChainGame.PHASE_PLAYING.equals(game.phase)) {
            return new TurnCheck(false, "lobby", "아직 모집 중이에요. 잠시 뒤 시작해요.");
        }
        if (WordChainGame.MODE_MULTI.equals(game.mode) && game.lastPlayerId != null && game.lastPlayerId == userId) {
            return new TurnCheck(false, "same_player",
                    "연속으로 두 번 칠 수 없어요. 다른 사람 차례를 기다려 주세요.");
        }
        if (game.usedWords.contains(word)) {
            return new TurnCheck(false, "duplicate", "이미 사용한 단어예요: " + word);
        }
        Set<Character> starts = game.requiredStarts();
        if (!starts.isEmpty() && !starts.contains(word.charAt(0))) {
            return new TurnCheck(false, "wrong_start",
                    Hangul.formatStartLabel(starts) + "로 시작하는 단어를 입력해 주세요. (앞 단어: "
                            + game.currentWord + ")");
        }
        return new TurnCheck(true, "", "");
    }

    /**
     * 진행 중인 끝말잇기 채널의 참가자 단어 메시지를 처리한다.
     * 단어 턴으로 처리했으면 true, 일반 채팅으로 흘려보내야 하면 false.
     */
    public boolean handleWordMessage(MessageReceivedEvent event) {
        MessageChannel channel = event.getChannel();
        long channelId = channel.getIdLong();
        String content = event.getMessage().getContentRaw();
        String word = content.strip();
        if (!Hangul.isValidWordFormat(word) || !content.equals(word)) {
            return false;
        }
        long userId = event.getAuthor().getIdLong();
        String userName = displayName(event.getMember(), event.getAuthor());

        WordChainGame game;
        TurnCheck check;
        synchronized (this) {
            game = games.get(channelId);
            if (game == null || !WordChainGame.PHASE_PLAYING.equals(game.phase)) {
                return false;
            }
            if (!game.participants.contains(userId)) {
                return false;
            }
            check = checkTurn(game, userId, word);
            if (!check.ok()) {
                // 참가자가 아닌 채팅은 조용히 일반 채팅으로 둔다
                if (check.code().equals("not_participant")) {
                    return false;
                }
                react(event.getMessage(), "❌");
                if (check.code().equals("duplicate") || check.code().equals("wrong_start")) {
                    applyStrike(game, userId, userName, check.message());
                } else {
                    send(channel, check.message());
                }
                return true;
            }
        }

        boolean valid;
        if (WordChainWords.WORD_SET.contains(word)) {
            valid = true;
        } else {
            try {
                valid = wikiService.fetchWikiWord(word);
            } catch (WikiService.WikiLookupException e) {
                synchronized (this) {
                    if (games.get(channelId) == game) {
                        send(channel, WORDCHAIN_LOOKUP_FAILED_MESSAGE);
                    }
                }
                return true;
            }
        }
        if (!valid) {
            react(event.getMessage(), "❌");
            synchronized (this) {
                if (games.get(channelId) == game) {
                    applyStrike(game, userId, userName, "사전에 없는 단어 같아요: " + word);
                }
            }
            return true;
        }

        react(event.getMessage(), "✅");
        synchronized (this) {
            if (games.get(channelId) != game || !WordChainGame.PHASE_PLAYING.equals(game.phase)) {
                return true;
            }
            if (!game.participants.contains(userId)) {
                return true;
            }
            game.usedWords.add(word);
            game.currentWord = word;
            game.lastPlayerId = userId;
            game.lastPlayerName = userName;
            game.chainCount++;
            if (game.isBotMode()) {
                String reply = WordChainWords.pickBotWord(word, game.usedWords, rng);
                if (reply == null) {
                    removeGame(channelId);
                    send(channel, "봇이 이을 단어를 찾지 못했어요! " + userName + " 님 승리!");
                    return true;
                }
                game.usedWords.add(reply);
                game.currentWord = reply;
                game.lastPlayerId = null;
                game.lastPlayerName = WordChainGame.BOT_NAME;
                game.chainCount++;
                send(channel, "봇: **" + reply + "** → 다음 시작 글자: **"
                        + Hangul.formatStarts(Hangul.allowedStartChars(reply)) + "**");
            } else {
                send(channel, "**" + word + "** → 다음 시작 글자: **"
                        + Hangul.formatStarts(Hangul.allowedStartChars(word)) + "**");
            }
            startTurnTimer(game);
        }
        return true;
    }

    /** 디버그/상태용: 진행 중인 게임 수 */
    public int activeGameCount() {
        return games.size();
    }
}
