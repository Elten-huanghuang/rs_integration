package com.huanghuang.rsintegration.crafting.progress.snapshot;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 只读取活跃日志末段，只保留可关联到合成任务的 RSI 记录。 */
public final class CraftFailureLogExcerpt {
    public static final int MAX_BYTES = 512 * 1024;
    public static final long SCAN_BYTES_PER_FILE = 8L * 1024 * 1024;
    private static final int MAX_LINE_BYTES = 4096;
    private static final int MAX_DIRECT_LINES = 48;
    private static final int MAX_PREVIEW_LINES = 24;
    private static final long DAY_MILLIS = 86_400_000;
    private static final Charset LEGACY_LOG_CHARSET = Charset.forName("GB18030");
    private static final Pattern HEADER = Pattern.compile("^\\[([^]]+)] \\[[^]]+] \\[RS Integration(?:/[^]]*)?]: (.*)$");
    private static final Pattern TIME = Pattern.compile("(?:^| )(\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{3}))?$");
    private static final Pattern RECIPE = Pattern.compile("(?:^| )recipe(?:Id)?=([a-z0-9_.-]+:[a-z0-9_./-]+)(?= |$)");
    private static final Pattern REQUEST = Pattern.compile("(?:^| )previewRequest=(\\d+)(?= |$)");
    private static final Pattern TREE_LINE = Pattern.compile("^ {0,96}- .+ x\\d+.* \\(\\d+/\\d+\\)$");
    private static final Pattern ABORT = Pattern.compile("^\\[([a-f0-9]{8})] Aborting chain \\([^)]*\\) for [^:]+: (.+)$");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:access[_ -]?token|authorization|bearer |password|session[_ -]?token|serverAddress|connecting to )");
    private static final Pattern PLAYER = Pattern.compile(
            "(?i)(\\bplayer=|\\bfor player |Aborting chain \\([^)]*\\) for )[^\\s,:]+");
    private static final Pattern STORAGE = Pattern.compile("(?i) (?:storage|reference)=StorageReference\\[[^]]*]");
    private static final List<String> SOURCES = List.of("debug.log", "latest.log");

    public record Evidence(String source, List<String> taskLines, List<String> linkedPreview,
                    List<String> nearbyPreview, boolean limited, boolean unreadable) {}

    private CraftFailureLogExcerpt() {}

    public static List<Evidence> collect(Path logs, UUID craftId, ZonedDateTime receivedAt, String fallbackRecipe,
                                  String failureDetail) {
        if (Files.isSymbolicLink(logs)) return List.of();
        String id = craftId.toString();
        long receipt = receivedAt == null ? -1 : millis(receivedAt.toLocalTime());
        var sources = new ArrayList<Source>();
        Submit submit = null;
        for (String name : SOURCES) {
            Path file = logs.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
            var source = new Source(file, id);
            source.read(line -> source.collectTask(line, receipt, failureDetail));
            sources.add(source);
            if (source.submit != null && source.submit.preferredTo(submit)) submit = source.submit;
        }
        boolean hasId = sources.stream().anyMatch(source -> source.hasId);
        if (!hasId) return sources.stream().map(Source::result).toList();
        Submit effective = submit != null ? submit : new Submit(fallbackRecipe, null, receipt);
        if (effective.request() != null || effective.time() >= 0 && effective.recipe() != null
                && !effective.recipe().isBlank()) {
            for (Source source : sources) {
                var preview = new PreviewCollector(source, effective);
                source.read(line -> {
                    source.collectLegacy(line);
                    preview.accept(line);
                });
            }
        }
        return sources.stream().map(Source::result).toList();
    }

    private record Submit(String recipe, String request, long time) {
        public boolean preferredTo(Submit other) {
            return other == null || score() > other.score();
        }

        private int score() {
            return (request == null ? 0 : 2) + (recipe == null ? 0 : 1);
        }
    }
    private static final class Source {
        public final Path path;
        public final Pattern taskId;
        public final String prefix;
        public final List<String> head = new ArrayList<>();
        public final ArrayDeque<String> tail = new ArrayDeque<>();
        public final ArrayDeque<String> legacy = new ArrayDeque<>();
        public String legacyPrefix;
        public boolean conflictingLegacy;
        public List<String> linkedPreview = List.of();
        public List<String> nearbyPreview = List.of();
        public Submit submit;
        public boolean limited;
        public boolean unreadable;
        public boolean hasId;

        public Source(Path path, String id) {
            this.path = path;
            this.taskId = Pattern.compile("(?:^| )craft(?:Id)?=" + id + "(?= |,|$)");
            this.prefix = "[" + id.substring(0, 8) + "] ";
        }

        public void collectTask(String line, long receipt, String failureDetail) {
            var header = HEADER.matcher(line);
            if (!header.matches()) return;
            String message = header.group(2);
            boolean exact = taskId.matcher(message).find();
            if (!exact && !message.startsWith(prefix)) {
                long diff = difference(time(header.group(1)), receipt);
                if (diff >= -2_000 && diff <= 1_000) {
                    var abort = ABORT.matcher(message);
                    if (abort.matches() && abort.group(2).equals(failureDetail)) {
                        String candidate = "[" + abort.group(1) + "] ";
                        if (legacyPrefix != null && !legacyPrefix.equals(candidate)) conflictingLegacy = true;
                        legacyPrefix = candidate;
                    }
                }
                return;
            }
            hasId |= exact;
            if (exact && (message.startsWith("[RSI-Craft] execution chain deferred ")
                    || message.startsWith("[RSI-Diagnostic] ") && (message.contains(" stage=submit ")
                    || message.contains(" stage=client-start ")))) {
                String recipe = field(RECIPE, message);
                String request = field(REQUEST, message);
                var found = new Submit(recipe, "0".equals(request) ? null : request, time(header.group(1)));
                if (found.preferredTo(submit)) submit = found;
            }
            String safe = sanitize(line);
            if (safe == null) return;
            if (head.size() < MAX_DIRECT_LINES / 3) head.add(safe);
            else {
                if (tail.size() >= MAX_DIRECT_LINES - head.size()) {
                    tail.removeFirst();
                    limited = true;
                }
                tail.addLast(safe);
            }
        }

        public void collectLegacy(String line) {
            if (!hasId || conflictingLegacy || legacyPrefix == null) return;
            var header = HEADER.matcher(line);
            if (!header.matches() || !header.group(2).startsWith(legacyPrefix)) return;
            String safe = sanitize(line);
            if (safe == null) return;
            if (legacy.size() >= MAX_PREVIEW_LINES) {
                legacy.removeFirst();
                limited = true;
            }
            legacy.addLast(safe);
        }

        public Evidence result() {
            var taskLines = new ArrayList<>(hasId ? head : List.<String>of());
            if (hasId) taskLines.addAll(tail);
            var nearby = new ArrayList<>(nearbyPreview);
            nearby.addAll(legacy);
            return new Evidence(path.getFileName().toString(), taskLines, linkedPreview, nearby, limited, unreadable);
        }

        public void read(Consumer<String> visitor) {
            try (var channel = Files.newByteChannel(path, LinkOption.NOFOLLOW_LINKS)) {
                long size = channel.size();
                long start = Math.max(0, size - SCAN_BYTES_PER_FILE);
                limited |= start > 0;
                channel.position(start);
                try (var input = new BufferedInputStream(Channels.newInputStream(channel))) {
                    byte[] bytes = new byte[MAX_LINE_BYTES];
                    int length = 0;
                    boolean discard = start != 0;
                    for (long i = start; i < size; i++) {
                        int value = input.read();
                        if (value < 0) break;
                        if (value == '\n') {
                            if (!discard && length > 0) visitor.accept(decode(bytes, length));
                            length = 0;
                            discard = false;
                        } else if (!discard && value != '\r') {
                            if (length < bytes.length) bytes[length++] = (byte) value;
                            else {
                                discard = true;
                                limited = true;
                            }
                        }
                    }
                    if (!discard && length > 0) visitor.accept(decode(bytes, length));
                }
            } catch (IOException | SecurityException ignored) {
                unreadable = true;
            }
        }
    }

    private static final class PreviewCollector {
        public final Source source;
        public final Submit submit;
        public final List<String> tree = new ArrayList<>();
        public String pendingHeader;
        public long nearbyTime = -1;
        public boolean inTree;
        public boolean exactTree;

        public PreviewCollector(Source source, Submit submit) {
            this.source = source;
            this.submit = submit;
        }

        public void accept(String line) {
            var header = HEADER.matcher(line);
            if (header.matches()) {
                flush();
                String body = header.group(2);
                long difference = difference(time(header.group(1)), submit.time());
                if (submit.request() != null && body.startsWith("[PlanTree] ")
                        && submit.request().equals(field(REQUEST, body))
                        && (submit.recipe() == null || submit.recipe().equals(field(RECIPE, body)))) {
                    start(line, true);
                    return;
                }
                if (difference < -120_000 || difference > 5_000) return;
                if (submit.recipe() == null || submit.request() != null) return;
                if (body.startsWith("[PlanTree] ") && submit.recipe().equals(field(RECIPE, body))) {
                    start(line, false);
                } else if (difference <= 0 && body.startsWith("[RSI-PlanPkt] openScreen UPDATE: refreshing plan for ")
                        && body.endsWith(" " + submit.recipe())) {
                    nearbyTime = time(header.group(1));
                    pendingHeader = sanitize(line);
                } else if (body.isBlank() && pendingHeader != null
                        && difference(time(header.group(1)), nearbyTime) <= 1_000) {
                    // 旧日志的树标题是独立一行，前一条是带配方 ID 的预览记录。
                    return;
                } else {
                    pendingHeader = null;
                }
                if (difference >= -5_000 && difference <= 0
                        && body.startsWith("[RSI-Generic] handle() ENTRY:")
                        && body.contains(" preview=false ") && submit.recipe().equals(field(RECIPE, body))) {
                    String safe = sanitize(line);
                    if (safe != null) source.nearbyPreview = append(source.nearbyPreview, safe);
                }
            } else if (pendingHeader != null && line.startsWith("[PlanTree] rebuild ")) {
                start(pendingHeader, false);
                pendingHeader = null;
            } else if (inTree && TREE_LINE.matcher(line).matches()) {
                String safe = sanitize(line);
                if (safe != null && tree.size() < MAX_PREVIEW_LINES) tree.add(safe);
                else if (safe != null) source.limited = true;
                saveTree();
            } else {
                flush();
                pendingHeader = null;
            }
        }

        public void start(String line, boolean exact) {
            pendingHeader = null;
            var safe = sanitize(line);
            if (safe == null) return;
            tree.add(safe);
            inTree = true;
            exactTree = exact;
            saveTree();
        }

        public void saveTree() {
            if (exactTree) source.linkedPreview = List.copyOf(tree);
            else source.nearbyPreview = List.copyOf(tree);
        }

        public void flush() {
            inTree = false;
            tree.clear();
        }
    }

    private static List<String> append(List<String> lines, String line) {
        var result = new ArrayList<>(lines);
        if (result.size() >= MAX_PREVIEW_LINES) result.remove(0);
        result.add(line);
        return List.copyOf(result);
    }

    private static String field(Pattern pattern, String message) {
        var matcher = pattern.matcher(message);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static long time(String stamp) {
        var matcher = TIME.matcher(stamp);
        if (!matcher.find()) return -1;
        try {
            return millis(LocalTime.parse(matcher.group(1) + (matcher.group(2) == null ? "" : "." + matcher.group(2))));
        } catch (DateTimeException ignored) {
            return -1;
        }
    }

    private static long millis(LocalTime time) { return time.toNanoOfDay() / 1_000_000; }

    private static long difference(long time, long reference) {
        if (time < 0 || reference < 0) return Long.MIN_VALUE;
        return Math.floorMod(time - reference + DAY_MILLIS / 2, DAY_MILLIS) - DAY_MILLIS / 2;
    }

    private static String decode(byte[] bytes, int length) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString();
        } catch (CharacterCodingException ignored) {
            return new String(bytes, 0, length, LEGACY_LOG_CHARSET);
        }
    }

    private static String sanitize(String line) {
        if (PRIVATE.matcher(line).find()) return null;
        return CraftFailureReport.safeText(STORAGE.matcher(PLAYER.matcher(line)
                .replaceAll("$1[redacted]")).replaceAll(" [storage redacted]"));
    }
}
