package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.regex.Pattern;

/** 玩偶共用的铁砧命名视觉变体（纯外观缩放与倒立，大鹅为四套独立姿态）。 */
public enum DollDisplayStyle implements StringRepresentable {

    NORMAL("normal", 1.0F, false),
    UPSIDE_DOWN("upside_down", 1.0F, true),
    MINI("mini", 0.55F, false),
    BIG("big", 2.0F, false);

    // 多字中文关键词允许与玩偶名直接连写（如“倒立大鹅”“迷你大鹅”“巨大大鹅”）；
    // 英文词和单字“大”保留词边界，避免“大鹅玩偶”“大冒险”“minimap”误触发。
    private static final Pattern STYLE_KEYWORD = Pattern.compile(
            "(?:倒立|迷你|巨无霸|巨大)|(?<![\\p{L}\\p{M}\\p{N}])(?:dinnerbone|grumm|mini|big|giant|大)(?![\\p{L}\\p{M}\\p{N}])");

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

    /** 根据名称中的独立关键词选择变体，忽略英文字母大小写，最后一个关键词优先。 */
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
        var matcher = STYLE_KEYWORD.matcher(rawName.toLowerCase(Locale.ROOT));
        DollDisplayStyle style = NORMAL;
        while (matcher.find()) {
            style = switch (matcher.group()) {
                case "dinnerbone", "grumm", "倒立" -> UPSIDE_DOWN;
                case "mini", "迷你" -> MINI;
                case "big", "giant", "巨无霸", "巨大", "大" -> BIG;
                default -> NORMAL;
            };
        }
        return style;
    }
}
