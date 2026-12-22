package com.remindbot.update;

import com.remindbot.BotConfig;
import com.remindbot.util.Format;
import net.dv8tion.jda.api.EmbedBuilder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 봇 주인 전용 업데이트 (?업데이트) 와 최근 업데이트 내용 (?최근업데이트).
 * (bot.py 의 Update 파트 이식)
 */
public final class UpdateService {
    public static final String UPDATE_OWNER_ONLY_MESSAGE = "봇 주인만 사용할 수 있는 명령어예요.";
    public static final String UPDATE_ALREADY_LATEST_MESSAGE = "이미 최신 버전이에요.";
    public static final String RECENT_UPDATE_EMPTY_MESSAGE = "최근 업데이트 내역을 불러오지 못했어요.";
    private static final int UPDATE_TIMEOUT_SECONDS = 30;
    private static final int UPDATE_COMMIT_TIMEOUT_SECONDS = 10;
    private static final int UPDATE_NOTES_MAX_LINES = 5;
    private static final int UPDATE_NOTE_MAX_LENGTH = 70;
    private static final int UPDATE_REASON_MAX_LENGTH = 100;
    private static final String UPDATE_REASON_PREFIX = "사유:";
    private static final char UPDATE_RECORD_SEPARATOR = '\u001e';
    private static final char UPDATE_FIELD_SEPARATOR = '\u001f';
    private static final String UPDATE_LOG_PRETTY_FORMAT = "%s%x1f%b%x1e";
    private static final int RECENT_UPDATE_DEFAULT_LIMIT = 3;
    private static final Set<String> RECENT_UPDATE_SPACED_TERMS = Set.of(
            "최근업데이트내용", "최근업데이트", "최근패치노트", "패치노트", "업데이트내용", "changelog");

    private static final Pattern GIT_HASH_PREFIX = Pattern.compile("^[0-9a-fA-F]{7,40}\\s+");
    private static final Pattern GIT_RECEIVING_RE = Pattern.compile("Receiving objects:\\s*(\\d+)%");
    private static final Pattern GIT_RESOLVING_RE = Pattern.compile("Resolving deltas:\\s*(\\d+)%");
    private static final Pattern GIT_PREPARING_RE =
            Pattern.compile("(?:Counting objects|Compressing objects|Enumerating objects):");

    private final BotConfig config;

    public UpdateService(BotConfig config) {
        this.config = config;
    }

    /** 진행률을 상태 메시지에 반영하는 콜백 (BotListener 가 Discord 메시지 수정으로 구현). */
    public interface UpdateReporter {
        void showStage(int percent, String label);

        void showMessage(String text);

        void showComplete(List<String> subjects);

        void showError(String text);
    }

    public record GitResult(int code, String output) {}

    // ----- git 실행 -----

    private ProcessBuilder gitProcessBuilder(List<String> args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(config.baseDir.toFile());
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        return pb;
    }

    public GitResult runGit(List<String> args, int timeoutSeconds) throws IOException, TimeoutException {
        ProcessBuilder pb = gitProcessBuilder(args);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        CompletableFuture<String> outputFuture = CompletableFuture.supplyAsync(() -> {
            try (InputStream in = process.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "";
            }
        });
        try {
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new TimeoutException("git timed out");
            }
            String output = outputFuture.get(5, TimeUnit.SECONDS);
            return new GitResult(process.exitValue(), output == null ? "" : output);
        } catch (TimeoutException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(e);
        }
    }

    /** `git fetch --progress origin` 을 실행하며 stderr 줄을 실시간으로 넘긴다. */
    public GitResult runGitFetchStreaming(Consumer<String> onStderrLine, int timeoutSeconds)
            throws IOException, TimeoutException {
        ProcessBuilder pb = gitProcessBuilder(List.of("fetch", "--progress", "origin"));
        pb.redirectErrorStream(false);
        Process process = pb.start();

        CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> {
            try (InputStream in = process.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "";
            }
        });
        CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> {
            StringBuilder stderr = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    stderr.append(line).append('\n');
                    if (onStderrLine != null && !line.strip().isEmpty()) {
                        try {
                            onStderrLine.accept(line);
                        } catch (Exception ignored) {
                            // 콜백 오류는 무시
                        }
                    }
                }
            } catch (IOException ignored) {
                // 스트림 종료
            }
            return stderr.toString();
        });
        try {
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new TimeoutException("git fetch timed out");
            }
            String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
            String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
            return new GitResult(process.exitValue(), (stdout == null ? "" : stdout) + "\n" + (stderr == null ? "" : stderr));
        } catch (TimeoutException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(e);
        }
    }

    public boolean isHeadEqualToFetchHead() {
        try {
            GitResult head = runGit(List.of("rev-parse", "HEAD"), UPDATE_COMMIT_TIMEOUT_SECONDS);
            GitResult fetch = runGit(List.of("rev-parse", "FETCH_HEAD"), UPDATE_COMMIT_TIMEOUT_SECONDS);
            if (head.code() != 0 || fetch.code() != 0) {
                return false;
            }
            String headSha = head.output().strip();
            String fetchSha = fetch.output().strip();
            return !headSha.isEmpty() && headSha.equals(fetchSha);
        } catch (Exception e) {
            return false;
        }
    }

    public String fetchGitHeadSha() {
        try {
            GitResult result = runGit(List.of("rev-parse", "HEAD"), UPDATE_COMMIT_TIMEOUT_SECONDS);
            if (result.code() != 0) {
                return "";
            }
            for (String line : result.output().split("\n")) {
                String trimmed = line.strip();
                if (!trimmed.isEmpty()) {
                    return trimmed;
                }
            }
        } catch (Exception ignored) {
            // 빈 문자열
        }
        return "";
    }

    // ----- git log 파싱 -----

    public static List<String[]> parseGitUpdateLog(String output) {
        List<String[]> records = new ArrayList<>();
        String text = output == null ? "" : output;
        if (text.indexOf(UPDATE_RECORD_SEPARATOR) == -1 && text.indexOf(UPDATE_FIELD_SEPARATOR) == -1) {
            for (String line : text.split("\n")) {
                if (!line.strip().isEmpty()) {
                    records.add(new String[]{line, ""});
                }
            }
            return records;
        }
        for (String raw : text.split(String.valueOf(UPDATE_RECORD_SEPARATOR))) {
            String trimmed = raw.replace("\r", "").replace("\n", " ").strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            int sep = raw.indexOf(UPDATE_FIELD_SEPARATOR);
            String subject;
            String body;
            if (sep >= 0) {
                subject = raw.substring(0, sep);
                body = raw.substring(sep + 1);
            } else {
                subject = raw;
                body = "";
            }
            records.add(new String[]{subject.replace("\r", ""), body.replace("\r", "")});
        }
        return records;
    }

    public static String extractUpdateReason(String body) {
        if (body == null) {
            return "";
        }
        for (String line : body.split("\n")) {
            String stripped = line.strip();
            if (!stripped.startsWith(UPDATE_REASON_PREFIX)) {
                continue;
            }
            String content = stripped.substring(UPDATE_REASON_PREFIX.length()).strip();
            if (!content.isEmpty()) {
                return content;
            }
        }
        return "";
    }

    public static String joinUpdateEntry(String title, String reason) {
        if (reason != null && !reason.isEmpty()) {
            return title + "\n" + UPDATE_REASON_PREFIX + " " + reason;
        }
        return title;
    }

    public static List<String> formatGitUpdateEntries(String output) {
        List<String> entries = new ArrayList<>();
        for (String[] pair : parseGitUpdateLog(output)) {
            String subject = pair[0].strip();
            if (subject.isEmpty()) {
                continue;
            }
            entries.add(joinUpdateEntry(subject, extractUpdateReason(pair[1])));
        }
        return entries;
    }

    /** 커밋 제목을 업데이트 내용 한 줄로 다듬는다. */
    public static String cleanUpdateNoteLine(String subject) {
        if (subject == null) {
            return "";
        }
        String line = subject.strip().replaceAll("\\s+", " ");
        if (line.isEmpty()) {
            return "";
        }
        line = GIT_HASH_PREFIX.matcher(line).replaceFirst("").strip();
        int colon = line.indexOf(':');
        if (colon >= 0) {
            String summary = line.substring(0, colon).strip();
            if (summary.length() >= 6) {
                line = summary;
            }
        }
        return Format.cleanUpdateText(line, UPDATE_NOTE_MAX_LENGTH);
    }

    /** 새 커밋 제목 목록을 완료 메시지의 `업데이트 내용` 줄로 정리한다. */
    public static List<String> formatUpdateNotes(List<String> subjects) {
        List<List<String>> entries = new ArrayList<>();
        if (subjects != null) {
            for (String subject : subjects) {
                if (subject == null) {
                    continue;
                }
                List<String> parts = new ArrayList<>();
                for (String p : subject.split("\n")) {
                    if (!p.strip().isEmpty()) {
                        parts.add(p.strip());
                    }
                }
                if (parts.isEmpty()) {
                    continue;
                }
                String title = cleanUpdateNoteLine(parts.get(0));
                if (title.isEmpty()) {
                    continue;
                }
                List<String> rendered = new ArrayList<>();
                rendered.add("- " + title);
                for (int i = 1; i < parts.size(); i++) {
                    String extra = parts.get(i);
                    if (!extra.startsWith(UPDATE_REASON_PREFIX)) {
                        continue;
                    }
                    String reason = Format.cleanUpdateText(
                            extra.substring(UPDATE_REASON_PREFIX.length()).strip(), UPDATE_REASON_MAX_LENGTH);
                    if (!reason.isEmpty()) {
                        rendered.add("  " + UPDATE_REASON_PREFIX + " " + reason);
                    }
                }
                entries.add(rendered);
            }
        }
        if (entries.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add("업데이트 내용");
        for (int i = 0; i < entries.size() && i < UPDATE_NOTES_MAX_LINES; i++) {
            lines.addAll(entries.get(i));
        }
        int extra = entries.size() - UPDATE_NOTES_MAX_LINES;
        if (extra > 0) {
            lines.add("...외 " + extra + "건");
        }
        return lines;
    }

    public List<String> fetchGitUpdateSubjects(String prevHead) {
        String logFormat = "--format=" + UPDATE_LOG_PRETTY_FORMAT;
        List<String> entries = new ArrayList<>();
        if (prevHead != null && !prevHead.isEmpty()) {
            try {
                GitResult result = runGit(
                        List.of("log", logFormat, "--no-merges", prevHead + "..HEAD"),
                        UPDATE_COMMIT_TIMEOUT_SECONDS);
                if (result.code() == 0) {
                    entries = formatGitUpdateEntries(result.output());
                }
            } catch (Exception ignored) {
                entries = new ArrayList<>();
            }
        }
        if (entries.isEmpty()) {
            try {
                GitResult result = runGit(List.of("log", "-1", logFormat), UPDATE_COMMIT_TIMEOUT_SECONDS);
                if (result.code() != 0) {
                    return List.of();
                }
                entries = formatGitUpdateEntries(result.output());
            } catch (Exception e) {
                return List.of();
            }
        }
        return entries;
    }

    /** 최근 커밋 제목(+본문의 `사유:` 줄)을 커밋 해시 없이 최신순으로 limit 개 읽는다. */
    public List<String> fetchRecentUpdateLines(int limit) {
        int count = limit <= 0 ? RECENT_UPDATE_DEFAULT_LIMIT : limit;
        GitResult result;
        try {
            result = runGit(List.of("log", "-n", String.valueOf(count),
                    "--pretty=format:" + UPDATE_LOG_PRETTY_FORMAT), UPDATE_COMMIT_TIMEOUT_SECONDS);
        } catch (Exception e) {
            return List.of();
        }
        if (result.code() != 0) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String[] pair : parseGitUpdateLog(result.output())) {
            String note = cleanUpdateNoteLine(pair[0]);
            if (note.isEmpty()) {
                continue;
            }
            String reason = extractUpdateReason(pair[1]);
            if (!reason.isEmpty()) {
                reason = Format.cleanUpdateText(reason, UPDATE_REASON_MAX_LENGTH);
            }
            lines.add(joinUpdateEntry(note, reason));
            if (lines.size() >= count) {
                break;
            }
        }
        return lines;
    }

    public static boolean isRecentUpdateTerm(String term) {
        if (term == null) {
            return false;
        }
        String compact = term.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return RECENT_UPDATE_SPACED_TERMS.contains(compact);
    }

    /** 최근 업데이트 항목을 `- 제목`(+ 있으면 들여쓴 `  사유: ...`) 불릿 줄로 정리한다. */
    public static List<String> formatRecentUpdateLines(List<String> lines) {
        List<String> bullets = new ArrayList<>();
        if (lines == null) {
            return bullets;
        }
        int count = 0;
        for (String entry : lines) {
            if (count >= RECENT_UPDATE_DEFAULT_LIMIT) {
                break;
            }
            if (entry == null) {
                continue;
            }
            List<String> parts = new ArrayList<>();
            for (String p : entry.split("\n")) {
                if (!p.strip().isEmpty()) {
                    parts.add(p.strip());
                }
            }
            if (parts.isEmpty()) {
                continue;
            }
            bullets.add("- " + parts.get(0));
            for (int i = 1; i < parts.size(); i++) {
                bullets.add("  " + parts.get(i));
            }
            count++;
        }
        return bullets;
    }

    public EmbedBuilder buildRecentUpdatesEmbed(List<String> lines) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("최근 업데이트 내용 (" + config.versionLabel() + ")")
                .setColor(BotConfig.COLOR_PLAYING);
        List<String> bullets = formatRecentUpdateLines(lines);
        embed.setDescription(bullets.isEmpty() ? RECENT_UPDATE_EMPTY_MESSAGE : String.join("\n", bullets));
        return embed;
    }

    public static boolean isGitUpToDateOutput(String output) {
        String text = output == null ? "" : output;
        String lowered = text.toLowerCase(Locale.ROOT);
        return lowered.contains("already up to date")
                || lowered.contains("already up-to-date")
                || text.contains("이미 최신")
                || text.contains("이미 업데이트");
    }

    public static String summarizeGitError(String output, int limit) {
        String text = output == null ? "" : output.strip();
        if (text.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.strip().isEmpty()) {
                lines.add(line.strip());
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        String chosen = lines.get(0);
        for (String line : lines) {
            String lowered = line.toLowerCase(Locale.ROOT);
            if (lowered.startsWith("fatal:") || lowered.startsWith("error:")) {
                chosen = line;
                break;
            }
        }
        return Format.safePlainText(chosen, limit);
    }

    public static String formatUpdateErrorMessage(String detail) {
        if (detail != null && !detail.isEmpty()) {
            return "❌ 업데이트에 실패했어요: " + detail;
        }
        return "❌ 업데이트에 실패했어요. 잠시 후 다시 시도해 주세요.";
    }

    // ----- 진행률 표시 -----

    public static String formatUpdateProgressMessage(int percent, String label) {
        String suffix = (label == null || label.isEmpty()) ? "" : " " + label;
        return "업데이트를 진행합니다.\n" + Format.formatProgressBar(percent, 8) + suffix;
    }

    /** git --progress 출력 한 줄에서 `{phase, rawPercent}` 를 뽑는다. 진행률 줄이 아니면 null. */
    public static Object[] parseGitProgressLine(String line) {
        if (line == null) {
            return null;
        }
        String text = line.strip();
        if (text.isEmpty()) {
            return null;
        }
        Matcher receiving = GIT_RECEIVING_RE.matcher(text);
        if (receiving.find()) {
            return new Object[]{"receiving", Math.max(0, Math.min(100, Integer.parseInt(receiving.group(1))))};
        }
        Matcher resolving = GIT_RESOLVING_RE.matcher(text);
        if (resolving.find()) {
            return new Object[]{"resolving", Math.max(0, Math.min(100, Integer.parseInt(resolving.group(1))))};
        }
        if (GIT_PREPARING_RE.matcher(text).find()) {
            return new Object[]{"preparing", 0};
        }
        return null;
    }

    public static int mapGitProgressPercent(String phase, int rawPercent) {
        int raw = Math.max(0, Math.min(100, rawPercent));
        switch (phase == null ? "" : phase) {
            case "preparing":
                return 15;
            case "resolving":
                return 70 + raw * 15 / 100;
            case "receiving":
                return 20 + raw * 50 / 100;
            default:
                return 15;
        }
    }

    public static String gitProgressPhaseLabel(String phase) {
        if (phase == null) {
            return "";
        }
        switch (phase) {
            case "preparing":
                return "준비 중";
            case "receiving":
                return "다운로드 중";
            case "resolving":
                return "적용 준비 중";
            default:
                return "";
        }
    }

    /**
     * git fetch(진행률 스트리밍) → HEAD/FETCH_HEAD 비교 → merge --ff-only → 새 커밋 내용 수집.
     * 성공적으로 적용되면 true(호출자는 채널 저장 후 재시작하면 된다). 실패·이미 최신이면 false.
     */
    public boolean performUpdate(UpdateReporter reporter) {
        final int[] currentPercent = {10};
        final String[] progressState = {""};

        try {
            GitResult fetchResult = runGitFetchStreaming(line -> {
                Object[] parsed = parseGitProgressLine(line);
                if (parsed == null) {
                    return;
                }
                String phase = (String) parsed[0];
                int raw = (Integer) parsed[1];
                int percent = Math.max(currentPercent[0], mapGitProgressPercent(phase, raw));
                boolean phaseChanged = !phase.equals(progressState[0]);
                if (phase.equals(progressState[0]) && percent <= currentPercent[0]) {
                    return;
                }
                int delta = percent - currentPercent[0];
                progressState[0] = phase;
                currentPercent[0] = percent;
                if (phaseChanged || delta >= 10) {
                    reporter.showStage(percent, gitProgressPhaseLabel(phase));
                }
            }, UPDATE_TIMEOUT_SECONDS);
            if (fetchResult.code() != 0) {
                String detail = summarizeGitError(fetchResult.output(), 160);
                reporter.showError(formatUpdateErrorMessage(detail));
                return false;
            }
        } catch (TimeoutException e) {
            reporter.showError("❌ 업데이트가 " + UPDATE_TIMEOUT_SECONDS + "초 안에 끝나지 않아 중단했어요. "
                    + "인터넷 연결을 확인하고 다시 시도해 주세요.");
            return false;
        } catch (IOException e) {
            reporter.showError("❌ git을 찾을 수 없어요. Termux에서 `pkg install git` 후 다시 시도해 주세요.");
            return false;
        }

        if (isHeadEqualToFetchHead()) {
            reporter.showMessage(UPDATE_ALREADY_LATEST_MESSAGE);
            return false;
        }

        reporter.showStage(90, "적용 중");
        String prevHead = fetchGitHeadSha();

        GitResult mergeResult;
        try {
            mergeResult = runGit(List.of("merge", "--ff-only", "FETCH_HEAD"), UPDATE_TIMEOUT_SECONDS);
        } catch (TimeoutException e) {
            reporter.showError("❌ 업데이트가 " + UPDATE_TIMEOUT_SECONDS + "초 안에 끝나지 않아 중단했어요. "
                    + "인터넷 연결을 확인하고 다시 시도해 주세요.");
            return false;
        } catch (IOException e) {
            reporter.showError("❌ git을 찾을 수 없어요. Termux에서 `pkg install git` 후 다시 시도해 주세요.");
            return false;
        }
        if (mergeResult.code() != 0) {
            String detail = summarizeGitError(mergeResult.output(), 160);
            reporter.showError(formatUpdateErrorMessage(detail));
            return false;
        }
        if (isGitUpToDateOutput(mergeResult.output())) {
            reporter.showMessage(UPDATE_ALREADY_LATEST_MESSAGE);
            return false;
        }

        List<String> subjects = fetchGitUpdateSubjects(prevHead);
        reporter.showComplete(subjects);
        return true;
    }
}
