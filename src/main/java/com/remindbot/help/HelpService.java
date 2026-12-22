package com.remindbot.help;

import com.remindbot.BotConfig;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 도움말 (?도움말) — 음악·기능 탭 버튼이 달린 임베드. (bot.py 의 HelpView 이식)
 */
public final class HelpService {
    public static final String CATEGORY_MUSIC = "music";
    public static final String CATEGORY_FEATURES = "features";
    private static final Set<String> FEATURES_ALIASES = Set.of("기능", "기타", "유틸", "info", "tools", "util");

    private record HelpEntry(String name, String value, boolean inline) {}

    private static final List<HelpEntry> MUSIC_COMMANDS = List.of(
            new HelpEntry("재생 <검색어 또는 URL>", "노래를 대기열에 추가하고 재생 (별칭: p, play)", false),
            new HelpEntry("스킵", "현재 곡 건너뛰기 (s, skip)", true),
            new HelpEntry("일시정지 / {p}재개", "일시정지 / 다시 재생", true),
            new HelpEntry("정지", "재생 멈추고 대기열 비우기", true),
            new HelpEntry("대기열", "대기열 보기 (q, queue)", true),
            new HelpEntry("현재곡", "지금 재생 중인 곡 보기 (np)", true),
            new HelpEntry("반복 [꺼짐|한곡|전체]", "반복 모드 바꾸기 (빼면 순서대로 순환)", true),
            new HelpEntry("볼륨 [0~100]", "볼륨 조절 (빼면 현재 볼륨 확인)", true),
            new HelpEntry("셔플", "대기열 순서 섞기", true),
            new HelpEntry("단축어 설정 <이름> <검색어|URL>",
                    "내 단축어 저장 후 {p}이름으로 바로 재생 "
                            + "(목록 {p}단축어 · 삭제 {p}단축어 삭제 <이름> · 별칭: shortcut, 단축) · "
                            + "관리자는 {p}단축어 전체 · @유저 지정",
                    false),
            new HelpEntry("나가기", "음성 채널에서 나가기", true));

    private static final List<HelpEntry> FEATURE_COMMANDS = List.of(
            new HelpEntry("전적 <닉네임#태그>",
                    "OP.GG 롤 전적 조회 (태그 생략 시 KR1 · 별칭: lol, 롤, opgg)", true),
            new HelpEntry("끝말잇기 [봇|상태|종료]",
                    "한글 끝말잇기 미니 게임 (빼면 멀티·5초 모집 뒤 `{p}참가`로 참여 · "
                            + "봇 1:1 · 두음법칙 허용 · 매 턴 8초 제한 · 기회 3번 (3번 틀리면 탈락) · 별칭: 끝말, wordchain)",
                    true),
            new HelpEntry("검색 <검색어>",
                    "위키백과·웹 요약 및 나무위키·구글 링크 ({p}검색어 도 가능 · 위키, 사전, wiki)", true),
            new HelpEntry("상태", "봇 핑 · 업타임 · 폰 상태 확인 (핑, status)", true),
            new HelpEntry("버전", "현재 Bot UI 버전 확인 (version, ver)", true),
            new HelpEntry("최근업데이트",
                    "최근 업데이트 내용 3개 보기 (패치노트, 업데이트내용 · {p}최근 업데이트 내용)", true),
            new HelpEntry("브리핑",
                    "오늘의 춘천 날씨·미세먼지·강원중 급식 보기 (아침브리핑, 날씨)", true),
            new HelpEntry("브리핑설정 [시간|해제]",
                    "매일 지정한 시각 자동 브리핑 (예: 6시, 7시 30분 · 브리핑채널)", true),
            new HelpEntry("급식", "강원중학교 오늘 급식만 확인 (점심, 메뉴)", true),
            new HelpEntry("시간표", "강원중학교 오늘·내일 시간표 확인 (수업)", true),
            new HelpEntry("업데이트", "봇 주인 전용: 깃허브 최신 코드 받아 재시작 (업뎃, update)", true));

    public static String normalizeCategory(String category) {
        String text = category == null ? "" : category.strip().toLowerCase(Locale.ROOT);
        String key = text.isEmpty() ? "" : text.split("\\s+")[0];
        if (FEATURES_ALIASES.contains(key) || key.equals(CATEGORY_FEATURES) || key.equals("feature")) {
            return CATEGORY_FEATURES;
        }
        return CATEGORY_MUSIC;
    }

    /** 이모지 없이 담백한 도움말 임베드. (음악 또는 기능) */
    public EmbedBuilder buildHelpEmbed(String category, BotConfig cfg) {
        String resolved = normalizeCategory(category);
        String title;
        List<HelpEntry> commands;
        if (resolved.equals(CATEGORY_FEATURES)) {
            title = "기능 명령어 · " + cfg.versionLabel();
            commands = FEATURE_COMMANDS;
        } else {
            title = "음악 명령어 · " + cfg.versionLabel();
            commands = MUSIC_COMMANDS;
        }
        EmbedBuilder embed = new EmbedBuilder().setTitle(title).setColor(BotConfig.COLOR_PLAYING);
        for (HelpEntry entry : commands) {
            String name = cfg.prefix + entry.name().replace("{p}", cfg.prefix);
            String value = entry.value().replace("{p}", cfg.prefix);
            embed.addField(name, value, entry.inline());
        }
        return embed;
    }

    /** 도움말의 `음악`·`기능` 탭 버튼. 누구나 눌러 바로 전환할 수 있다. */
    public ActionRow buildComponents(String category) {
        String resolved = normalizeCategory(category);
        Button music = resolved.equals(CATEGORY_MUSIC)
                ? Button.primary("help:music", "음악")
                : Button.secondary("help:music", "음악");
        Button features = resolved.equals(CATEGORY_FEATURES)
                ? Button.primary("help:features", "기능")
                : Button.secondary("help:features", "기능");
        return ActionRow.of(music, features);
    }
}
