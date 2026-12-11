package com.huanghuang.rsintegration.crafting.model;

import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 为内部身份提供稳定的 CompoundTag 顺序，不改变 NBT 类型或列表顺序。 */
public final class CanonicalNbt {
    private static final int NORMALIZED_CACHE_LIMIT = 16_384;
    private static final int PARSED_CACHE_LIMIT = 8_192;
    private static final int MAX_CACHEABLE_SNBT_LENGTH = 4_096;
    private static final ThreadLocal<String> LAST_CANONICAL = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, String> NORMALIZED_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, CompoundTag> PARSED_CACHE = new ConcurrentHashMap<>(256);

    private CanonicalNbt() {}

    /** 直接按排序键写出规范 SNBT，避免整棵 CompoundTag 深拷贝。 */
    @Nullable
    public static String exactSnbt(@Nullable CompoundTag tag) {
        if (tag == null || tag.isEmpty()) return null;
        StringBuilder out = new StringBuilder(64);
        appendCompound(out, tag);
        String result = out.toString();
        LAST_CANONICAL.set(result);
        if (result.length() <= MAX_CACHEABLE_SNBT_LENGTH) {
            if (NORMALIZED_CACHE.size() >= NORMALIZED_CACHE_LIMIT) NORMALIZED_CACHE.clear();
            NORMALIZED_CACHE.putIfAbsent(result, result);
        }
        return result;
    }

    /** 标记已规范化的 SNBT（如来自 StackKey），供后续 MaterialRef 构造零重解析复用。 */
    @Nullable
    public static String trustCanonical(@Nullable String canonical) {
        if (canonical != null && !canonical.isEmpty()) {
            LAST_CANONICAL.set(canonical);
        }
        return canonical;
    }

    @Nullable
    public static String normalizeSnbt(@Nullable String snbt) {
        if (snbt == null || snbt.isBlank()) return null;
        if (snbt == LAST_CANONICAL.get()) return snbt;
        String cached = NORMALIZED_CACHE.get(snbt);
        if (cached != null) return cached;
        try {
            CompoundTag parsed = TagParser.parseTag(snbt);
            String canonical = exactSnbt(parsed);
            if (canonical != null && snbt.length() <= MAX_CACHEABLE_SNBT_LENGTH) {
                if (NORMALIZED_CACHE.size() >= NORMALIZED_CACHE_LIMIT) NORMALIZED_CACHE.clear();
                NORMALIZED_CACHE.putIfAbsent(snbt, canonical);
            }
            if (canonical != null && canonical.length() <= MAX_CACHEABLE_SNBT_LENGTH) {
                if (PARSED_CACHE.size() >= PARSED_CACHE_LIMIT) PARSED_CACHE.clear();
                PARSED_CACHE.putIfAbsent(canonical, parsed);
            }
            return canonical;
        } catch (Exception ignored) {
            // 保留无法解析的历史字符串，由现有运行时校验决定是否拒绝。
            return snbt;
        }
    }

    /** 返回共享只读 CompoundTag；调用方绝不可修改返回对象。 */
    @Nullable
    public static CompoundTag readOnlyTag(@Nullable String snbt) {
        if (snbt == null || snbt.isBlank()) return null;
        CompoundTag cached = PARSED_CACHE.get(snbt);
        if (cached != null) return cached;
        try {
            CompoundTag parsed = TagParser.parseTag(snbt);
            if (snbt.length() <= MAX_CACHEABLE_SNBT_LENGTH) {
                if (PARSED_CACHE.size() >= PARSED_CACHE_LIMIT) PARSED_CACHE.clear();
                CompoundTag raced = PARSED_CACHE.putIfAbsent(snbt, parsed);
                return raced != null ? raced : parsed;
            }
            return parsed;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 返回可独立修改的解析副本，复用只读缓存避免重复运行 TagParser。 */
    @Nullable
    public static CompoundTag copyParsedTag(@Nullable String snbt) {
        CompoundTag cached = readOnlyTag(snbt);
        return cached == null ? null : cached.copy();
    }

    public static CompoundTag canonicalCopy(CompoundTag tag) {
        CompoundTag result = new CompoundTag();
        List<String> keys = new ArrayList<>(tag.getAllKeys());
        keys.sort(String::compareTo);
        for (String key : keys) {
            result.put(key, canonicalCopy(tag.get(key)));
        }
        return result;
    }

    private static Tag canonicalCopy(Tag tag) {
        if (tag instanceof CompoundTag compound) return canonicalCopy(compound);
        if (tag instanceof ListTag list) {
            ListTag result = new ListTag();
            for (Tag element : list) {
                result.add(canonicalCopy(element));
            }
            return result;
        }
        return tag.copy();
    }

    private static void appendCompound(StringBuilder out, CompoundTag compound) {
        out.append('{');
        Set<String> keySet = compound.getAllKeys();
        int size = keySet.size();
        if (size == 1) {
            String key = keySet.iterator().next();
            appendKey(out, key);
            out.append(':');
            appendTag(out, compound.get(key));
        } else if (size > 1) {
            String[] keys = keySet.toArray(new String[size]);
            Arrays.sort(keys);
            for (int i = 0; i < size; i++) {
                if (i != 0) out.append(',');
                String key = keys[i];
                appendKey(out, key);
                out.append(':');
                appendTag(out, compound.get(key));
            }
        }
        out.append('}');
    }

    private static void appendList(StringBuilder out, ListTag list) {
        out.append('[');
        int size = list.size();
        for (int i = 0; i < size; i++) {
            if (i != 0) out.append(',');
            appendTag(out, list.get(i));
        }
        out.append(']');
    }

    private static void appendTag(StringBuilder out, Tag tag) {
        switch (tag.getId()) {
            case Tag.TAG_COMPOUND -> appendCompound(out, (CompoundTag) tag);
            case Tag.TAG_LIST -> appendList(out, (ListTag) tag);
            case Tag.TAG_STRING -> appendQuoted(out, ((StringTag) tag).getAsString());
            case Tag.TAG_INT -> out.append(((IntTag) tag).getAsInt());
            case Tag.TAG_BYTE -> out.append(((ByteTag) tag).getAsByte()).append('b');
            case Tag.TAG_SHORT -> out.append(((ShortTag) tag).getAsShort()).append('s');
            case Tag.TAG_LONG -> out.append(((LongTag) tag).getAsLong()).append('L');
            case Tag.TAG_FLOAT -> out.append(((FloatTag) tag).getAsFloat()).append('f');
            case Tag.TAG_DOUBLE -> out.append(((DoubleTag) tag).getAsDouble()).append('d');
            default -> out.append(tag.toString());
        }
    }

    /** 与 StringTag.quoteAndEscape 完全一致，直接写入 StringBuilder 避免每字段创建临时 StringTagVisitor 与 StringBuilder。 */
    private static void appendQuoted(StringBuilder out, String text) {
        int len = text.length();
        char quote = 0;
        int start = out.length();
        out.append(' ');
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                out.append('\\');
            } else if (c == '"' || c == '\'') {
                if (quote == 0) quote = c == '"' ? '\'' : '"';
                if (quote == c) out.append('\\');
            }
            out.append(c);
        }
        if (quote == 0) quote = '"';
        out.setCharAt(start, quote);
        out.append(quote);
    }

    private static void appendKey(StringBuilder out, String key) {
        if (isSimpleKey(key)) {
            out.append(key);
        } else {
            appendQuoted(out, key);
        }
    }

    private static boolean isSimpleKey(String key) {
        int len = key.length();
        if (len == 0) return false;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '+';
            if (!ok) return false;
        }
        return true;
    }
}
