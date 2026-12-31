package com.huanghuang.rsintegration.storage.disk.persistence;

import net.minecraft.resources.ResourceLocation;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 归墟盘多要素源质库存的二进制编解码器。
 *
 * <p>仅写入正数量条目，按 {@link ResourceLocation} 字典序稳定排列，
 * 并在读写两端校验条目数、键长度和正数约束，防止损坏存档或异常载荷扩散。</p>
 */
public final class EssentiaDiskCodec {
    public static final int MAX_ASPECTS = 4096;
    public static final int MAX_KEY_LENGTH = 256;
    public static final int MAX_BYTES = 262_144;

    private EssentiaDiskCodec() {}

    public static void write(DataOutputStream output, Map<ResourceLocation, Long> aspects) throws IOException {
        if (aspects == null) {
            throw new IOException("统一盘源质记录为空");
        }
        TreeMap<ResourceLocation, Long> sorted = new TreeMap<>();
        for (Map.Entry<ResourceLocation, Long> entry : aspects.entrySet()) {
            ResourceLocation key = entry.getKey();
            Long value = entry.getValue();
            if (key == null || value == null || value <= 0L) {
                throw new IOException("统一盘源质条目非法: " + key + "=" + value);
            }
            if (key.toString().length() > MAX_KEY_LENGTH) {
                throw new IOException("统一盘源质键名超长: " + key);
            }
            sorted.put(key, value);
        }
        if (sorted.size() > MAX_ASPECTS) {
            throw new IOException("统一盘源质种类超限: " + sorted.size());
        }
        output.writeInt(sorted.size());
        for (Map.Entry<ResourceLocation, Long> entry : sorted.entrySet()) {
            output.writeUTF(entry.getKey().toString());
            output.writeLong(entry.getValue());
        }
    }

    public static Map<ResourceLocation, Long> read(DataInputStream input) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > MAX_ASPECTS) {
            throw new IOException("统一盘源质条目数非法: " + count);
        }
        if (count == 0) {
            return Map.of();
        }
        Map<ResourceLocation, Long> result = new LinkedHashMap<>(count);
        for (int index = 0; index < count; index++) {
            String rawKey = input.readUTF();
            if (rawKey.isEmpty() || rawKey.length() > MAX_KEY_LENGTH) {
                throw new IOException("统一盘源质键名长度非法: " + rawKey.length());
            }
            ResourceLocation key = ResourceLocation.tryParse(rawKey);
            if (key == null) {
                throw new IOException("统一盘源质键名非法: " + rawKey);
            }
            long amount = input.readLong();
            if (amount <= 0L) {
                throw new IOException("统一盘源质数量非法: " + key + "=" + amount);
            }
            if (result.put(key, amount) != null) {
                throw new IOException("统一盘源质键名重复: " + key);
            }
        }
        return Collections.unmodifiableMap(result);
    }
}
