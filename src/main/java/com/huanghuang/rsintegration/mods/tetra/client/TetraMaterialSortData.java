package com.huanghuang.rsintegration.mods.tetra.client;

import javax.annotation.Nullable;
import net.minecraft.network.chat.Component;
import com.huanghuang.rsintegration.util.Reflect;

public record TetraMaterialSortData(
        String category,
        float hardness,
        float density,
        float flexibility,
        float durability,
        int toolLevel,
        float toolEfficiency,
        float integrityGain,
        float integrityCost,
        int magicCapacity) {

    public static TetraMaterialSortData empty() {
        return new TetraMaterialSortData("", Float.NaN, Float.NaN, Float.NaN,
                Float.NaN, Integer.MIN_VALUE, Float.NaN, Float.NaN, Float.NaN,
                Integer.MIN_VALUE);
    }

    public static TetraMaterialSortData from(Object materialData) {
        return new TetraMaterialSortData(
                stringValue(readField(materialData, "category")),
                floatValue(readField(materialData, "primary")),
                floatValue(readField(materialData, "secondary")),
                floatValue(readField(materialData, "tertiary")),
                floatValue(readField(materialData, "durability")),
                intValue(readField(materialData, "toolLevel")),
                floatValue(readField(materialData, "toolEfficiency")),
                floatValue(readField(materialData, "integrityGain")),
                floatValue(readField(materialData, "integrityCost")),
                intValue(readField(materialData, "magicCapacity")));
    }

    @Nullable
    private static Object readField(@Nullable Object target, String fieldName) {
        return target == null ? null : Reflect.getField(target, fieldName).orElse(null);
    }

    public String categoryLabel() {
        if (category.isBlank()) return "";
        return Component.translatable("tetra.variant_category." + category + ".label")
                .getString();
    }

    private static String stringValue(@Nullable Object value) {
        return value instanceof String string ? string : "";
    }

    private static float floatValue(@Nullable Object value) {
        return value instanceof Number number ? number.floatValue() : Float.NaN;
    }

    private static int intValue(@Nullable Object value) {
        return value instanceof Number number ? number.intValue() : Integer.MIN_VALUE;
    }
}
