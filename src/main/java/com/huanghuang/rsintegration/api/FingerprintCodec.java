package com.huanghuang.rsintegration.api;

import net.minecraft.core.BlockPos;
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
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.ApiStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** 供公共 API 值对象与指纹工具共用的规范化编码原语。 */
@ApiStatus.Internal
public final class FingerprintCodec {
    private FingerprintCodec() {}

    public static void appendPositions(StringBuilder output, List<BlockPos> positions) {
        appendInt(output, positions.size());
        positions.stream()
                .sorted(Comparator.comparingInt((BlockPos position) -> position.getX())
                        .thenComparingInt(position -> position.getY())
                        .thenComparingInt(position -> position.getZ()))
                .forEach(position -> {
                    appendInt(output, position.getX());
                    appendInt(output, position.getY());
                    appendInt(output, position.getZ());
                });
    }

    public static void appendResourceKey(StringBuilder output, IntegrationResourceKey resource) {
        appendString(output, resource.kind().name());
        appendResourceLocation(output, resource.id());
        appendTag(output, resource.identity());
    }

    public static void appendTag(StringBuilder output, Tag tag) {
        output.append(tag.getId()).append('{');
        if (tag instanceof ByteTag value) {
            output.append(value.getAsByte());
        } else if (tag instanceof ShortTag value) {
            output.append(value.getAsShort());
        } else if (tag instanceof IntTag value) {
            output.append(value.getAsInt());
        } else if (tag instanceof LongTag value) {
            output.append(value.getAsLong());
        } else if (tag instanceof FloatTag value) {
            output.append(Integer.toUnsignedString(
                    Float.floatToIntBits(value.getAsFloat())));
        } else if (tag instanceof DoubleTag value) {
            output.append(Long.toUnsignedString(
                    Double.doubleToLongBits(value.getAsDouble())));
        } else if (tag instanceof StringTag value) {
            appendString(output, value.getAsString());
        } else if (tag instanceof ByteArrayTag value) {
            appendInt(output, value.getAsByteArray().length);
            for (byte element : value.getAsByteArray()) output.append(element).append(';');
        } else if (tag instanceof IntArrayTag value) {
            appendInt(output, value.getAsIntArray().length);
            for (int element : value.getAsIntArray()) output.append(element).append(';');
        } else if (tag instanceof LongArrayTag value) {
            appendInt(output, value.getAsLongArray().length);
            for (long element : value.getAsLongArray()) output.append(element).append(';');
        } else if (tag instanceof ListTag value) {
            appendInt(output, value.size());
            for (Tag element : value) appendTag(output, element);
        } else if (tag instanceof CompoundTag value) {
            List<String> keys = new ArrayList<>(value.getAllKeys());
            keys.sort(String::compareTo);
            appendInt(output, keys.size());
            for (String key : keys) {
                appendString(output, key);
                appendTag(output, value.get(key));
            }
        } else {
            throw new IllegalArgumentException(
                    "unsupported NBT tag type: " + tag.getClass().getName());
        }
        output.append('}');
    }

    public static void appendNullableInt(StringBuilder output, Integer value) {
        appendBoolean(output, value != null);
        if (value != null) appendInt(output, value);
    }

    public static void appendNullableDouble(StringBuilder output, Double value) {
        appendBoolean(output, value != null);
        if (value != null) {
            output.append(Long.toUnsignedString(
                    Double.doubleToLongBits(value))).append(';');
        }
    }

    public static void appendNullableString(StringBuilder output, String value) {
        appendBoolean(output, value != null);
        if (value != null) appendString(output, value);
    }

    public static void appendNullableEnum(StringBuilder output, Enum<?> value) {
        appendBoolean(output, value != null);
        if (value != null) appendString(output, value.name());
    }

    public static void appendNullableResourceLocation(StringBuilder output, ResourceLocation value) {
        appendBoolean(output, value != null);
        if (value != null) appendResourceLocation(output, value);
    }

    public static void appendResourceLocation(StringBuilder output, ResourceLocation value) {
        appendString(output, value.toString());
    }

    public static void appendString(StringBuilder output, String value) {
        output.append(value.length()).append(':').append(value).append(';');
    }

    public static void appendInt(StringBuilder output, int value) {
        output.append(value).append(';');
    }

    public static void appendLong(StringBuilder output, long value) {
        output.append(value).append(';');
    }

    public static void appendBoolean(StringBuilder output, boolean value) {
        output.append(value ? '1' : '0').append(';');
    }

    public static String digest(String canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
