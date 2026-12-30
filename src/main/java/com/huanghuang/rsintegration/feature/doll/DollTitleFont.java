package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/** 玩偶头衔的位图索引、聊天样式与扫光帧。 */
final class DollTitleFont {
    private static final int HIDDEN = -1;
    static final float CELL_WIDTH = 8F;

    record Art(String text, int accent, ResourceLocation font) {
        Art(String prefix, String id, String name, int accent) {
            this("[" + name + "]", accent, ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, prefix + id));
        }
    }

    private final Map<ResourceLocation, Integer> byFont = new HashMap<>();
    private final Map<ResourceLocation, ResourceLocation> byBitmap = new HashMap<>();

    private final Art[] titles;
    private final int animatedFrom;
    private final boolean balance;

    DollTitleFont(Art[] titles, int animatedFrom, boolean balance) {
        this.titles = titles;
        this.animatedFrom = animatedFrom;
        this.balance = balance;
        for (int i = 0; i < titles.length; i++) {
            var font = titles[i].font();
            byFont.put(font, i);
            byBitmap.put(font.withPath("font/" + font.getPath() + ".png"), font);
        }
    }

    ResourceLocation bitmapFont(ResourceLocation bitmap) {
        return byBitmap.get(bitmap);
    }

    private boolean valid(int index) {
        return index >= 0 && index < titles.length;
    }

    /** 源图一像素对应半个界面单位，将右侧多出的留白均分到两端。 */
    float advance(ResourceLocation font, int codepoint) {
        Integer index = byFont.get(font);
        if (index == null) return -1;
        String text = titles[index].text();
        int column = text.indexOf(codepoint);
        if (column < 0) return -1;
        // 定稿的 16 像素字形中，只有“发”和“片”的首列为空。
        if (balance && text.charAt(1) != '发' && text.charAt(1) != '片') {
            if (column == 0) return CELL_WIDTH + .25F;
            if (column == text.length() - 2) return CELL_WIDTH - .25F;
        }
        return CELL_WIDTH;
    }

    int accent(int index) {
        return valid(index) ? titles[index].accent() : 0xffffff;
    }

    Component label(int index) {
        if (!valid(index)) return Component.empty();
        Art art = titles[index];
        return Component.literal(art.text()).withStyle(s -> s.withFont(art.font()).withColor(0xffffff)
                .withBold(false).withItalic(false).withObfuscated(false));
    }

    Component preview(int index, String playerName) {
        if (!valid(index)) return Component.literal("<" + playerName + ">");
        return chatName(index, prefix(index, Component.literal(playerName), playerName));
    }

    Component prefix(int index, Component name, String username) {
        if (!valid(index) || displayedIn(name) != HIDDEN || DollTitle.displayedIn(name) != DollTitle.HIDDEN) return name;
        Component styled = DollTitle.tintName(name, username, accent(index));
        return Component.empty().append(label(index)).append(" ").append(styled);
    }

    MutableComponent chatName(int index, Component sender) {
        return DollTitle.chatName(sender, accent(index));
    }

    /** 队伍和交互组件可能包在名字外面，文字和字体必须同时匹配。 */
    int displayedIn(Component name) {
        if (name.getContents() instanceof LiteralContents text) {
            int index = byFont.getOrDefault(name.getStyle().getFont(), HIDDEN);
            if (index != HIDDEN && titles[index].text().equals(text.text())) return index;
        }
        for (Component child : name.getSiblings()) {
            int index = displayedIn(child);
            if (index != HIDDEN) return index;
        }
        return HIDDEN;
    }

    /** 64 帧的扫光中每个字最多亮 26 帧。其余时刻复用静态字，测宽始终查静态字。 */
    int glyph(ResourceLocation font, int codepoint, long millis) {
        int index = byFont.getOrDefault(font, HIDDEN);
        if (index < animatedFrom) return codepoint;
        String text = titles[index].text();
        int column = text.indexOf(codepoint);
        if (column < 0) return codepoint;
        int phase = Math.floorMod(millis, 4000) * 64 / 4000;
        // 每字 16 像素。光心在 46 帧内走过整条字图和两端的 25 像素余量。
        int first = 6 + column * 16 * 46 / (text.length() * 16 + 25);
        int offset = phase - first;
        return offset >= 0 && offset < 26 ? 0xe000 + offset * 8 + column : codepoint;
    }
}
