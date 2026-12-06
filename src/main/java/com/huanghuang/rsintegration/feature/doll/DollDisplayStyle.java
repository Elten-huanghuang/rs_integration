package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Locale;

/** 晃晃玩偶的铁砧命名视觉变体（纯外观缩放与倒立，不破坏邻格建造）。 */
public enum DollDisplayStyle implements StringRepresentable {

    NORMAL("normal", 1.0F, false),
    UPSIDE_DOWN("upside_down", 1.0F, true),
    MINI("mini", 0.55F, false),
    BIG("big", 2.0F, false);

    private final String serializedName;
    private final float scale;
    private final boolean upsideDown;

    DollDisplayStyle(String serializedName, float scale, boolean upsideDown) {
        this.serializedName = serializedName;
        this.scale = scale;
        this.upsideDown = upsideDown;
    }

    public float scale() {
        return scale;
    }

    public boolean isUpsideDown() {
        return upsideDown;
    }

    @Override
    public String getSerializedName() {
        return serializedName;
    }

    /** 根据物品的铁砧自定义名称解析对应视觉变体。 */
    public static DollDisplayStyle fromStack(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasCustomHoverName()) {
            return NORMAL;
        }
        return fromCustomName(stack.getHoverName());
    }

    /** 根据名称组件解析对应视觉变体（忽略前后空格与英文字母大小写）。 */
    public static DollDisplayStyle fromCustomName(@Nullable Component name) {
        if (name == null) {
            return NORMAL;
        }
        return fromRawName(name.getString());
    }

    public static DollDisplayStyle fromRawName(@Nullable String rawName) {
        if (rawName == null) {
            return NORMAL;
        }
        String normalized = rawName.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return NORMAL;
        }
        return switch (normalized) {
            case "dinnerbone", "grumm" -> UPSIDE_DOWN;
            case "mini", "迷你" -> MINI;
            case "big", "giant", "巨无霸", "大" -> BIG;
            default -> NORMAL;
        };
    }
}
