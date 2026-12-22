package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/** 文字保留为可复制的中文专名，颜色、括饰和扫光由每款自己的点阵字体提供。 */
public final class LovinTitle {
    public static final String FONT_PREFIX = "doll_title/lovin/";
    public static final int HIDDEN = -1;
    /** Each bitmap column is 16 pixels wide at half scale, including transparent padding. */
    public static final float CELL_WIDTH = 8F;

    private record Art(String text, int accent, ResourceLocation font) {
        Art(String id, String name, int accent) {
            this("[" + name + "]", accent, ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, FONT_PREFIX + id));
        }
    }

    private static final Art[] TITLES = {
            new Art("corpse", "尸蛆", 0xe2bc8f),
            new Art("steamed", "蒸蛆", 0xffcf75),
            new Art("smoked", "烟熏蛆", 0xefa066),
            new Art("fried", "煎蛆", 0xffd856),
            new Art("braised", "红烧蛆", 0xff8362),
            new Art("secret", "秘制蛆", 0xd498fa),
            new Art("frozen", "冰爽蛆", 0x7deaff),
            new Art("sakura", "樱蛆", 0xffa4cd),
            new Art("fermented", "发酵蛆", 0x96e96c),
            new Art("dried", "干蛆", 0xe9c697),
            new Art("drunk", "醉蛆", 0xc99bff),
            new Art("chaos_fly", "诡异蝇蛆", 0x69efbc),
            new Art("cosmic", "寰宇星蛆", 0xbc9eff),
            new Art("noble", "蛆中贵族", 0xffcd61),
            new Art("genius", "天生蛆才", 0xff97d8),
            new Art("patience", "沉淀蛆", 0x91d7ce),
            new Art("quest_book", "任务书蛆", 0x8cc6ff),
            new Art("reflection", "反思蛆", 0xe1af97),
            new Art("difficulty", "难度蛆", 0xff6969),
            new Art("one_wing", "片翼天蛆", 0xdbdaff),
            new Art("ancestor", "万蛆之祖", 0xffd765)
    };
    private static final Map<ResourceLocation, Integer> BY_FONT = new HashMap<>();
    private static final Map<ResourceLocation, ResourceLocation> BY_BITMAP = new HashMap<>();

    static {
        for (int i = 0; i < TITLES.length; i++) {
            var font = TITLES[i].font();
            BY_FONT.put(font, i);
            BY_BITMAP.put(font.withPath("font/" + font.getPath() + ".png"), font);
        }
    }

    private LovinTitle() {}

    public static ResourceLocation bitmapFont(ResourceLocation bitmap) {
        return BY_BITMAP.get(bitmap);
    }

    private static boolean valid(int index) {
        return index >= 0 && index < TITLES.length;
    }

    /** A source pixel is half a GUI pixel. Split the extra right margin over both ends. */
    public static float advance(ResourceLocation font, int codepoint) {
        Integer index = BY_FONT.get(font);
        if (index == null) return -1;
        String text = TITLES[index].text();
        int column = text.indexOf(codepoint);
        if (column < 0) return -1;
        // Only 发 and 片 have a blank leading column in the approved 16px character set.
        if (text.charAt(1) != '发' && text.charAt(1) != '片') {
            if (column == 0) return CELL_WIDTH + .25F;
            if (column == text.length() - 2) return CELL_WIDTH - .25F;
        }
        return CELL_WIDTH;
    }

    public static int accent(int index) {
        return valid(index) ? TITLES[index].accent() : 0xffffff;
    }

    public static Component label(int index) {
        if (!valid(index)) return Component.empty();
        Art art = TITLES[index];
        return Component.literal(art.text()).withStyle(s -> s.withFont(art.font()).withColor(0xffffff)
                .withBold(false).withItalic(false).withObfuscated(false));
    }

    public static Component preview(int index, String playerName) {
        if (!valid(index)) return Component.literal("<" + playerName + ">");
        return chatName(index, prefix(index, Component.literal(playerName), playerName));
    }

    public static Component prefix(int index, Component name, String username) {
        if (!valid(index) || displayedIn(name) != HIDDEN || DollTitle.displayedIn(name) != DollTitle.HIDDEN) return name;
        Component styled = DollTitle.tintName(name, username, accent(index));
        return Component.empty().append(label(index)).append(" ").append(styled);
    }

    public static MutableComponent chatName(int index, Component sender) {
        return DollTitle.chatName(sender, accent(index));
    }

    /** 队伍和交互组件可能包在名字外面，文字和字体必须同时匹配。 */
    public static int displayedIn(Component name) {
        if (name.getContents() instanceof LiteralContents text) {
            int index = BY_FONT.getOrDefault(name.getStyle().getFont(), HIDDEN);
            if (index != HIDDEN && TITLES[index].text().equals(text.text())) return index;
        }
        for (Component child : name.getSiblings()) {
            int index = displayedIn(child);
            if (index != HIDDEN) return index;
        }
        return HIDDEN;
    }

    /** 64 帧的扫光中每个字最多亮 26 帧。其余时刻复用静态字，测宽始终查静态字。 */
    public static int glyph(ResourceLocation font, int codepoint, long millis) {
        int index = BY_FONT.getOrDefault(font, HIDDEN);
        if (index == HIDDEN) return codepoint;
        String text = TITLES[index].text();
        int column = text.indexOf(codepoint);
        if (column < 0) return codepoint;
        int phase = Math.floorMod(millis, 4000) * 64 / 4000;
        // 每字 16 像素。光心在 46 帧内走过整条字图和两端的 25 像素余量。
        int first = 6 + column * 16 * 46 / (text.length() * 16 + 25);
        int offset = phase - first;
        return offset >= 0 && offset < 26 ? 0xe000 + offset * 8 + column : codepoint;
    }
}
