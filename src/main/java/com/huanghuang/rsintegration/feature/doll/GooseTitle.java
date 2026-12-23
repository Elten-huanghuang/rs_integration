package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;

/** Shared rendering, fixed bitmap cell metrics, and criterion IDs for the 22 Goose collection titles. */
public final class GooseTitle {
    public static final String FONT_PREFIX = "doll_title/goose/";
    public static final int COUNT = 22;
    public static final int HIDDEN = -1;
    /** Each bitmap cell is 16x18 pixels rendered at half scale (height=9, width=8). */
    public static final float CELL_WIDTH = 8F;

    private record Art(String id, String text, int accent, ResourceLocation font) {
        Art(int index, String id, String name, int accent) {
            this(id, "[" + name + "]", accent,
                    ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, FONT_PREFIX + "title_" + index));
        }
    }

    private static final Art[] TITLES = {
            new Art(0, "first", "饲养员", 0xffbd69),
            new Art(1, "models_10", "好胃口", 0xffa872),
            new Art(2, "models_25", "不挑食", 0xfae083),
            new Art(3, "models_50", "美食家", 0xffb584),
            new Art(4, "models_100", "老饕", 0xdbbafa),
            new Art(5, "models_25p", "饭桶", 0xf0be93),
            new Art(6, "feed_1000", "养鹅专业户", 0x79e7bd),
            new Art(7, "repeat_100", "大冤种", 0xffa1b3),
            new Art(8, "rapid_10", "鹅了么", 0x7debff),
            new Art(9, "feed_64", "吃货", 0xf6c890),
            new Art(10, "undead_10", "重口味", 0xb4d87e),
            new Art(11, "aquatic_10", "海鲜大咖", 0x82e0ff),
            new Art(12, "chicken", "鸡同鸭讲", 0xa0efbd),
            new Art(13, "kills_10000", "鹅行霸道", 0xffa595),
            new Art(14, "worn_24", "铁公鸡", 0xc6d2e5),
            new Art(15, "worn_100", "本鹅", 0xffe2b1),
            new Art(16, "self_feed", "禽兽", 0xf49ba7),
            new Art(17, "awake_50", "鹅运当头", 0x72f4ce),
            new Art(18, "models_75p", "饕餮", 0xaeb9ff),
            new Art(19, "models_90p", "暴食之罪", 0xff93ad),
            new Art(20, "models_last", "最后一口", 0xf3b0d6),
            new Art(21, "models_all", "万物归鹅", 0xffdf6b)
    };

    private static final Map<ResourceLocation, Integer> BY_FONT = new HashMap<>();
    private static final Map<ResourceLocation, ResourceLocation> BY_BITMAP = new HashMap<>();

    static {
        for (int i = 0; i < TITLES.length; i++) {
            ResourceLocation font = TITLES[i].font();
            BY_FONT.put(font, i);
            BY_BITMAP.put(font.withPath("font/" + font.getPath() + ".png"), font);
        }
    }

    private GooseTitle() {}

    private static boolean valid(int index) { return index >= 0 && index < COUNT; }

    public static int bit(int index) { return valid(index) ? 1 << index : 0; }
    public static int accent(int index) { return valid(index) ? TITLES[index].accent() : 0xffffff; }
    public static String text(int index) { return valid(index) ? TITLES[index].text() : ""; }

    public static ResourceLocation advancementId(int index) {
        return valid(index)
                ? ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "doll/goose/" + TITLES[index].id()) : null;
    }

    public static String key(int index) { return "screen.rs_integration.goose.title." + index + ".name"; }
    public static String criterion(int index) { return valid(index) ? TITLES[index].id() : ""; }

    public static ResourceLocation bitmapFont(ResourceLocation bitmap) {
        return BY_BITMAP.get(bitmap);
    }

    /** Fixed half-scale cell width (8 GUI px per 16x18 bitmap cell) so bracket decorations stay balanced. */
    public static float advance(ResourceLocation font, int codepoint) {
        Integer index = BY_FONT.get(font);
        if (index == null) return -1;
        return TITLES[index].text().indexOf(codepoint) >= 0 ? CELL_WIDTH : -1;
    }

    public static int shown(int unlocked, int choice) {
        if (choice == GooseState.HIDDEN) return HIDDEN;
        if (valid(choice) && (unlocked & bit(choice)) != 0) return choice;
        return unlocked == 0 ? HIDDEN : 31 - Integer.numberOfLeadingZeros(unlocked);
    }

    public static Component label(int index) {
        if (!valid(index)) return Component.empty();
        Art art = TITLES[index];
        return Component.literal(art.text())
                .withStyle(s -> s.withFont(art.font()).withColor(0xffffff)
                        .withBold(false).withItalic(false).withObfuscated(false));
    }

    public static Component prefix(int index, Component name, String username) {
        if (!valid(index) || displayedIn(name) >= 0
                || DollTitle.displayedIn(name) != DollTitle.HIDDEN
                || LovinTitle.displayedIn(name) != LovinTitle.HIDDEN) return name;
        Component tinted = DollTitle.tintName(name, username, accent(index));
        return Component.empty().append(label(index)).append(" ").append(tinted);
    }

    public static int displayedIn(Component name) {
        if (name.getContents() instanceof LiteralContents literal) {
            int index = BY_FONT.getOrDefault(name.getStyle().getFont(), HIDDEN);
            if (index != HIDDEN && TITLES[index].text().equals(literal.text())) return index;
        }
        for (Component child : name.getSiblings()) {
            int found = displayedIn(child);
            if (found >= 0) return found;
        }
        return HIDDEN;
    }

    public static MutableComponent chatName(int index, Component sender) {
        return DollTitle.chatName(sender, accent(index));
    }

    public static Component preview(int index, String username) {
        if (!valid(index)) return Component.literal("<" + username + ">");
        return chatName(index, prefix(index, Component.literal(username), username));
    }

    /** Goose title textures are single-row static bitmap fonts; codepoints pass through unchanged. */
    public static int glyph(ResourceLocation font, int codepoint, long millis) {
        return codepoint;
    }

    public static void award(ServerPlayer player, int index) {
        var id = advancementId(index);
        if (id == null) return;
        var advancement = player.server.getAdvancements().getAdvancement(id);
        if (advancement != null) player.getAdvancements().award(advancement, "unlocked");
    }

    public static int awardUnlocked(ServerPlayer player, int unlocked) {
        int awarded = 0;
        for (int i = 0; i < COUNT; i++) {
            if ((unlocked & bit(i)) == 0) continue;
            var advancement = player.server.getAdvancements().getAdvancement(advancementId(i));
            if (advancement != null && player.getAdvancements().award(advancement, "unlocked")) awarded |= bit(i);
        }
        return awarded;
    }
}
