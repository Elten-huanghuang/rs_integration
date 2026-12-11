package com.huanghuang.rsintegration.storage;

import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

import java.util.Arrays;
import java.util.Set;

/** Deterministic NBT encoding compatible with vanilla equality for supported values. */
public final class StorageIdentityBytes {
    public static final int MAX_PAYLOAD_BYTES = 2 * 1024 * 1024;
    public static final int MAX_NBT_DEPTH = 512;

    private StorageIdentityBytes() {}

    public static byte[] exact(CompoundTag identity) {
        ByteWriter out = new ByteWriter(MAX_PAYLOAD_BYTES);
        writeTag(out, identity, 0);
        return out.toByteArray();
    }

    /** 零字节数组分配的结构深度/大小/NaN 边界校验，与 exact() 判定完全一致。 */
    static void validateBounds(CompoundTag identity) {
        int[] bytes = {0};
        measureTag(identity, 0, bytes);
    }

    private static void addBytes(int[] counter, int delta) {
        if (delta < 0 || counter[0] > MAX_PAYLOAD_BYTES - delta) {
            throw new IllegalArgumentException("storage item payload is too large");
        }
        counter[0] += delta;
    }

    private static void measureTag(Tag tag, int depth, int[] counter) {
        if (depth > MAX_NBT_DEPTH) {
            throw new IllegalArgumentException("storage item payload is nested too deeply");
        }
        byte id = tag.getId();
        addBytes(counter, 1);
        switch (id) {
            case Tag.TAG_END -> { }
            case Tag.TAG_BYTE -> addBytes(counter, 1);
            case Tag.TAG_SHORT -> addBytes(counter, 2);
            case Tag.TAG_INT -> addBytes(counter, 4);
            case Tag.TAG_LONG -> addBytes(counter, 8);
            case Tag.TAG_FLOAT -> {
                if (Float.isNaN(((FloatTag) tag).getAsFloat())) {
                    throw new IllegalArgumentException("NaN cannot form a stable vanilla NBT identity");
                }
                addBytes(counter, 4);
            }
            case Tag.TAG_DOUBLE -> {
                if (Double.isNaN(((DoubleTag) tag).getAsDouble())) {
                    throw new IllegalArgumentException("NaN cannot form a stable vanilla NBT identity");
                }
                addBytes(counter, 8);
            }
            case Tag.TAG_BYTE_ARRAY -> addBytes(counter, 4 + ((ByteArrayTag) tag).getAsByteArray().length);
            case Tag.TAG_STRING -> addBytes(counter, 4 + utf8Length(((StringTag) tag).getAsString()));
            case Tag.TAG_LIST -> {
                ListTag list = (ListTag) tag;
                addBytes(counter, 4);
                for (int i = 0, n = list.size(); i < n; i++) {
                    measureTag(list.get(i), depth + 1, counter);
                }
            }
            case Tag.TAG_COMPOUND -> {
                CompoundTag compound = (CompoundTag) tag;
                Set<String> keys = compound.getAllKeys();
                addBytes(counter, 4);
                for (String key : keys) {
                    addBytes(counter, 4 + utf8Length(key));
                    measureTag(compound.get(key), depth + 1, counter);
                }
            }
            case Tag.TAG_INT_ARRAY -> {
                int len = ((IntArrayTag) tag).getAsIntArray().length;
                if (len > (MAX_PAYLOAD_BYTES - 4) / 4) throw new IllegalArgumentException("storage item payload is too large");
                addBytes(counter, 4 + len * 4);
            }
            case Tag.TAG_LONG_ARRAY -> {
                int len = ((LongArrayTag) tag).getAsLongArray().length;
                if (len > (MAX_PAYLOAD_BYTES - 4) / 8) throw new IllegalArgumentException("storage item payload is too large");
                addBytes(counter, 4 + len * 8);
            }
            default -> throw new IllegalArgumentException("unsupported NBT tag type: " + id);
        }
    }

    private static void writeTag(ByteWriter out, Tag tag, int depth) {
        if (depth > MAX_NBT_DEPTH) {
            throw new IllegalArgumentException("storage item payload is nested too deeply");
        }
        byte id = tag.getId();
        out.writeByte(id);
        switch (id) {
            case Tag.TAG_END -> { }
            case Tag.TAG_BYTE -> out.writeByte(((ByteTag) tag).getAsByte());
            case Tag.TAG_SHORT -> out.writeShort(((ShortTag) tag).getAsShort());
            case Tag.TAG_INT -> out.writeInt(((IntTag) tag).getAsInt());
            case Tag.TAG_LONG -> out.writeLong(((LongTag) tag).getAsLong());
            case Tag.TAG_FLOAT -> {
                float value = ((FloatTag) tag).getAsFloat();
                if (Float.isNaN(value)) {
                    throw new IllegalArgumentException("NaN cannot form a stable vanilla NBT identity");
                }
                out.writeInt(value == 0.0f ? 0 : Float.floatToRawIntBits(value));
            }
            case Tag.TAG_DOUBLE -> {
                double value = ((DoubleTag) tag).getAsDouble();
                if (Double.isNaN(value)) {
                    throw new IllegalArgumentException("NaN cannot form a stable vanilla NBT identity");
                }
                out.writeLong(value == 0.0d ? 0L : Double.doubleToRawLongBits(value));
            }
            case Tag.TAG_BYTE_ARRAY -> {
                byte[] values = ((ByteArrayTag) tag).getAsByteArray();
                out.writeInt(values.length);
                out.writeBytes(values);
            }
            case Tag.TAG_STRING -> writeString(out, ((StringTag) tag).getAsString());
            case Tag.TAG_LIST -> {
                ListTag list = (ListTag) tag;
                int size = list.size();
                out.writeInt(size);
                for (int i = 0; i < size; i++) writeTag(out, list.get(i), depth + 1);
            }
            case Tag.TAG_COMPOUND -> {
                CompoundTag compound = (CompoundTag) tag;
                Set<String> keySet = compound.getAllKeys();
                int size = keySet.size();
                out.writeInt(size);
                if (size == 1) {
                    String key = keySet.iterator().next();
                    writeString(out, key);
                    writeTag(out, compound.get(key), depth + 1);
                } else if (size > 1) {
                    String[] keys = keySet.toArray(new String[size]);
                    Arrays.sort(keys);
                    for (int i = 0; i < size; i++) {
                        String key = keys[i];
                        writeString(out, key);
                        writeTag(out, compound.get(key), depth + 1);
                    }
                }
            }
            case Tag.TAG_INT_ARRAY -> {
                int[] values = ((IntArrayTag) tag).getAsIntArray();
                out.writeInt(values.length);
                for (int value : values) out.writeInt(value);
            }
            case Tag.TAG_LONG_ARRAY -> {
                long[] values = ((LongArrayTag) tag).getAsLongArray();
                out.writeInt(values.length);
                for (long value : values) out.writeLong(value);
            }
            default -> throw new IllegalArgumentException("unsupported NBT tag type: " + id);
        }
    }

    private static int utf8Length(String s) {
        int len = s.length();
        int bytes = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                bytes++;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))) {
                    bytes += 4;
                    i++;
                } else {
                    // 与 String.getBytes(StandardCharsets.UTF_8) 保持一致：未配对代理替换为 '?' (0x3F)。
                    bytes += 1;
                }
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static void writeString(ByteWriter out, String value) {
        int len = value.length();
        int utfLen = utf8Length(value);
        out.writeInt(utfLen);
        out.ensure(utfLen);
        byte[] buf = out.buf;
        int pos = out.count;
        if (utfLen == len) {
            boolean pureAscii = true;
            for (int i = 0; i < len; i++) {
                char c = value.charAt(i);
                if (c >= 0x80) {
                    pureAscii = false;
                    break;
                }
                buf[pos++] = (byte) c;
            }
            if (pureAscii) {
                out.count = pos;
                return;
            }
            pos = out.count;
        }
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c < 0x80) {
                buf[pos++] = (byte) c;
            } else if (c < 0x800) {
                buf[pos++] = (byte) (0xC0 | (c >> 6));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
            } else if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(value.charAt(i + 1))) {
                    int cp = Character.toCodePoint(c, value.charAt(++i));
                    buf[pos++] = (byte) (0xF0 | (cp >> 18));
                    buf[pos++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                    buf[pos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                    buf[pos++] = (byte) (0x80 | (cp & 0x3F));
                } else {
                    buf[pos++] = (byte) '?';
                }
            } else {
                buf[pos++] = (byte) (0xE0 | (c >> 12));
                buf[pos++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        out.count = pos;
    }

    /** 无锁直接写 byte[] 缓冲，避免 DataOutputStream + synchronized ByteArrayOutputStream 的逐字节开销。 */
    private static final class ByteWriter {
        private final int limit;
        byte[] buf = new byte[128];
        int count;

        private ByteWriter(int limit) {
            this.limit = limit;
        }

        void ensure(int additional) {
            if (additional < 0 || count > limit - additional) {
                throw new IllegalArgumentException("storage item payload is too large");
            }
            int required = count + additional;
            if (required > buf.length) {
                int grown = Math.max(required, buf.length << 1);
                if (grown < 0 || grown > limit) grown = limit;
                buf = Arrays.copyOf(buf, grown);
            }
        }

        void writeByte(int v) {
            ensure(1);
            buf[count++] = (byte) v;
        }

        void writeShort(int v) {
            ensure(2);
            buf[count++] = (byte) (v >>> 8);
            buf[count++] = (byte) v;
        }

        void writeInt(int v) {
            ensure(4);
            buf[count++] = (byte) (v >>> 24);
            buf[count++] = (byte) (v >>> 16);
            buf[count++] = (byte) (v >>> 8);
            buf[count++] = (byte) v;
        }

        void writeLong(long v) {
            ensure(8);
            buf[count++] = (byte) (v >>> 56);
            buf[count++] = (byte) (v >>> 48);
            buf[count++] = (byte) (v >>> 40);
            buf[count++] = (byte) (v >>> 32);
            buf[count++] = (byte) (v >>> 24);
            buf[count++] = (byte) (v >>> 16);
            buf[count++] = (byte) (v >>> 8);
            buf[count++] = (byte) v;
        }

        void writeBytes(byte[] src) {
            ensure(src.length);
            System.arraycopy(src, 0, buf, count, src.length);
            count += src.length;
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, count);
        }
    }
}
