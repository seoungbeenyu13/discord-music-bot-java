package com.remindbot.opgg;

import java.util.ArrayList;
import java.util.List;

/**
 * OP.GG 소환사 전적 데이터 모델 (bot.py 의 dataclass 들을 옮긴 것).
 */
public class SummonerProfile {
    public String name = "";
    public String tag = "KR1";
    public Integer level = null;
    public String profileIconUrl = null;
    public RankInfo soloRank = null;
    public RankInfo flexRank = null;
    public List<ChampionStat> champions = new ArrayList<>();
    public List<RecentGame> recentGames = new ArrayList<>();
    public String url = "";

    public static class SummonerQuery {
        public final String name;
        public final String tag;

        public SummonerQuery(String name, String tag) {
            this.name = name;
            this.tag = tag;
        }

        public String display() {
            return name + "#" + tag;
        }
    }

    public static class RankInfo {
        public String tier = "";
        public int lp = 0;
        public int wins = 0;
        public int losses = 0;
        public double winRate = 0.0;

        public RankInfo() {}

        public RankInfo(String tier, int lp, int wins, int losses, double winRate) {
            this.tier = tier;
            this.lp = lp;
            this.wins = wins;
            this.losses = losses;
            this.winRate = winRate;
        }

        public boolean isUnranked() {
            String text = tier == null ? "" : tier.strip().toLowerCase();
            return text.isEmpty() || text.equals("unranked") || text.equals("언랭크");
        }
    }

    public static class ChampionStat {
        public String name;
        public int games = 0;
        public int wins = 0;
        public int losses = 0;
        public double winRate = 0.0;
        public Double kda = null;

        public ChampionStat(String name) {
            this.name = name;
        }
    }

    public static class RecentGame {
        public String result = "";
        public String champion = "";
        public int kills = 0;
        public int deaths = 0;
        public int assists = 0;
        public String kdaText = "";
        public String queueName = "";
        public String position = "";
    }

    /** ai.json 의 솔로/자유 랭크 한 쌍 */
    public static class SummonerRankSet {
        private final RankInfo solo;
        private final RankInfo flex;

        public SummonerRankSet(RankInfo solo, RankInfo flex) {
            this.solo = solo;
            this.flex = flex;
        }

        public RankInfo solo() {
            return solo;
        }

        public RankInfo flex() {
            return flex;
        }
    }
}
