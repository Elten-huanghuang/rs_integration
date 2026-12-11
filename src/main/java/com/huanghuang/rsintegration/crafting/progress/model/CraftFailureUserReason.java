package com.huanghuang.rsintegration.crafting.progress.model;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.network.chat.contents.TranslatableContents;

import javax.annotation.Nullable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在既有 technicalDetail 字段中安全携带服务端捕获的机器本地化报错，
 * 无需扩展网络包结构，即可让失败报告与单行聊天通知直接展示具体机器原因。
 */
public final class CraftFailureUserReason {
    public static final String PREFIX = "[rsi_msg]";
    public static final String SEPARATOR = " | ";
    private static final int MAX_ENCODED_JSON_CHARS = 512;
    private static final Pattern GRAPH_PREFIX = Pattern.compile("^(Graph (?:node|step) [0-9]+ failed: )");

    public record Decoded(@Nullable Component userReason, String rawTechnicalDetail) {}

    private CraftFailureUserReason() {}

    public static String encode(@Nullable Component userReason, @Nullable String technicalDetail) {
        String raw = technicalDetail == null ? "" : technicalDetail;
        if (userReason == null) return raw;
        Component sanitized = sanitize(userReason, 0);
        if (sanitized == null) return raw;
        String json = Component.Serializer.toJson(sanitized);
        if (json.length() > MAX_ENCODED_JSON_CHARS) return raw;
        return raw.isBlank() ? PREFIX + json : PREFIX + json + SEPARATOR + raw;
    }

    /** 已有本地化原因时优先保留，否则将捕获到的机器报错编码进详情。 */
    public static String encodePreserving(@Nullable Component capturedError, @Nullable String detail) {
        Decoded decoded = extract(detail);
        if (decoded.userReason() != null) {
            return encode(decoded.userReason(), decoded.rawTechnicalDetail());
        }
        return encode(capturedError, decoded.rawTechnicalDetail());
    }

    /** 在不破坏已有本地化原因编码的前提下，为原始技术详情追加前缀（如机器坐标或超时说明）。 */
    public static String prependRawPrefix(String prefix, @Nullable String encodedOrRaw) {
        Decoded decoded = extract(encodedOrRaw);
        String raw = decoded.rawTechnicalDetail();
        String combined = raw.isBlank() ? prefix.stripTrailing() : prefix + raw;
        return encode(decoded.userReason(), combined);
    }

    /** 面向监控与界面展示的解码文本：优先返回本地化原因，其次返回干净的技术详情。 */
    @Nullable
    public static Component displayText(@Nullable String technicalDetail) {
        Decoded decoded = extract(technicalDetail);
        if (decoded.userReason() != null) return decoded.userReason();
        if (!decoded.rawTechnicalDetail().isBlank()) return Component.literal(decoded.rawTechnicalDetail());
        return null;
    }

    public static Decoded extract(@Nullable String detail) {
        if (detail == null || detail.isBlank()) return new Decoded(null, "");
        String graphPrefix = "";
        String body = detail;
        Matcher matcher = GRAPH_PREFIX.matcher(detail);
        if (matcher.find()) {
            graphPrefix = matcher.group(1);
            body = detail.substring(matcher.end());
        }
        if (!body.startsWith(PREFIX)) return new Decoded(null, detail);
        int jsonStart = PREFIX.length();
        int jsonEnd = findJsonEnd(body, jsonStart);
        if (jsonEnd < 0) return new Decoded(null, detail);
        String json = body.substring(jsonStart, jsonEnd);
        Component parsed = parseSafe(json);
        if (parsed == null) return new Decoded(null, detail);
        String tail = body.substring(jsonEnd);
        if (tail.startsWith(SEPARATOR)) tail = tail.substring(SEPARATOR.length());
        String raw = tail.isBlank() ? "" : graphPrefix + tail;
        return new Decoded(parsed, raw);
    }

    @Nullable
    private static Component parseSafe(String json) {
        try {
            Component parsed = Component.Serializer.fromJson(json);
            return parsed == null ? null : sanitize(parsed, 0);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static Component sanitize(Component source, int depth) {
        if (source == null || depth > 4) return null;
        MutableComponent clean;
        if (source.getContents() instanceof TranslatableContents translated) {
            Object[] rawArgs = translated.getArgs();
            Object[] cleanArgs = new Object[rawArgs.length];
            for (int i = 0; i < rawArgs.length; i++) {
                Object arg = rawArgs[i];
                if (arg instanceof Component nested) {
                    Component safeNested = sanitize(nested, depth + 1);
                    cleanArgs[i] = safeNested == null ? "" : safeNested;
                } else {
                    cleanArgs[i] = arg == null ? "" : arg.toString();
                }
            }
            clean = Component.translatable(translated.getKey(), cleanArgs);
        } else if (source.getContents() instanceof LiteralContents literal) {
            String text = literal.text();
            if (text.isEmpty() && source.getSiblings().isEmpty()) return null;
            clean = Component.literal(text);
        } else {
            String fallback = source.getString();
            if (fallback.isBlank()) return null;
            clean = Component.literal(fallback);
        }
        clean.setStyle(Style.EMPTY);
        for (Component sibling : source.getSiblings()) {
            Component safeSibling = sanitize(sibling, depth + 1);
            if (safeSibling != null) clean.append(safeSibling);
        }
        return clean;
    }

    private static int findJsonEnd(String text, int start) {
        if (start >= text.length()) return -1;
        char first = text.charAt(start);
        if (first == '"') {
            boolean escape = false;
            for (int i = start + 1; i < text.length(); i++) {
                char c = text.charAt(i);
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') return i + 1;
            }
            return -1;
        }
        if (first != '{') return -1;
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') inString = false;
            } else {
                if (c == '"') inString = true;
                else if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return i + 1;
                }
            }
        }
        return -1;
    }
}
