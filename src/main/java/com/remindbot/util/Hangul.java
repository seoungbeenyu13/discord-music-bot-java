package com.remindbot.util;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * 한글 음절 분해와 끝말잇기 두음법칙 계산 (bot.py 의 Hangul 헬퍼 이식).
 */
public final class Hangul {
    private static final int HANGUL_BASE = 0xAC00;
    private static final String CHOSEONG = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    private static final String JUNGSEONG = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ";
    /** 두음법칙에서 'ㄹ·ㄴ'이 'ㅇ'으로 바뀌는 모음: ㅑ ㅒ ㅕ ㅖ ㅛ ㅠ ㅣ */
    private static final Set<Integer> Y_I_JUNGSEONG = Set.of(2, 3, 6, 7, 12, 17, 20);

    private static final int CHO_IEUNG = CHOSEONG.indexOf('ㅇ');
    private static final int CHO_NIEUN = CHOSEONG.indexOf('ㄴ');
    private static final int CHO_RIEUL = CHOSEONG.indexOf('ㄹ');

    private Hangul() {}

    private record Parts(int cho, int jung, int jong) {}

    private static Parts parts(char ch) {
        if (ch < '가' || ch > '힣') {
            return null;
        }
        int code = ch - HANGUL_BASE;
        return new Parts(code / 588, (code % 588) / 28, code % 28);
    }

    private static char compose(int cho, int jung, int jong) {
        return (char) (HANGUL_BASE + cho * 588 + jung * 28 + jong);
    }

    /**
     * 앞 단어의 마지막 글자로 시작할 수 있는 첫 글자 집합 (두음법칙 포함).
     * 력 → 역, 라 → 나, 녀 → 여 처럼 바뀐 첫 글자도 허용한다.
     */
    public static Set<Character> allowedStartChars(String prevWord) {
        Set<Character> allowed = new LinkedHashSet<>();
        String word = prevWord == null ? "" : prevWord.strip();
        if (word.isEmpty()) {
            return allowed;
        }
        char last = word.charAt(word.length() - 1);
        Parts p = parts(last);
        if (p == null) {
            return allowed;
        }
        allowed.add(last);
        if (p.cho == CHO_RIEUL) {
            int alt = Y_I_JUNGSEONG.contains(p.jung) ? CHO_IEUNG : CHO_NIEUN;
            allowed.add(compose(alt, p.jung, p.jong));
        } else if (p.cho == CHO_NIEUN && Y_I_JUNGSEONG.contains(p.jung)) {
            allowed.add(compose(CHO_IEUNG, p.jung, p.jong));
        }
        return allowed;
    }

    /** 끝말잇기 단어 형식: 공백·숫자·자모 없이 한글 음절 2글자 이상. */
    public static boolean isValidWordFormat(String word) {
        return word != null && word.matches("^[가-힣]{2,}$");
    }

    /** 허용 시작 글자들을 `리 · 이` 처럼 한 줄로 보여 준다. */
    public static String formatStarts(Set<Character> starts) {
        TreeSet<Character> sorted = new TreeSet<>(starts);
        StringBuilder sb = new StringBuilder();
        for (Character ch : sorted) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    /** 허용 시작 글자들을 `'리' 또는 '이'` 처럼 안내 문장용으로 만든다. */
    public static String formatStartLabel(Set<Character> starts) {
        TreeSet<Character> sorted = new TreeSet<>(starts);
        if (sorted.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Character ch : sorted) {
            if (sb.length() > 0) {
                sb.append(" 또는 ");
            }
            sb.append('\'').append(ch).append('\'');
        }
        return sb.toString();
    }
}
