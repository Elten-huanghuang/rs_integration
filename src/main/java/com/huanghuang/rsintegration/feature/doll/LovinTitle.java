package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.feature.doll.DollTitleFont.Art;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

/** 文字保留为可复制的中文专名，颜色、括饰和扫光由每款自己的点阵字体提供。 */
public final class LovinTitle {
    public static final String FONT_PREFIX = "doll_title/lovin/";
    public static final int HIDDEN = -1;
    /** 每列位图含透明留白共 16 像素，按一半尺寸显示。 */
    public static final float CELL_WIDTH = DollTitleFont.CELL_WIDTH;

    private static final Art[] TITLES = {
            new Art(FONT_PREFIX, "corpse", "尸蛆", 0xe2bc8f),
            new Art(FONT_PREFIX, "steamed", "蒸蛆", 0xffcf75),
            new Art(FONT_PREFIX, "smoked", "烟熏蛆", 0xefa066),
            new Art(FONT_PREFIX, "fried", "煎蛆", 0xffd856),
            new Art(FONT_PREFIX, "braised", "红烧蛆", 0xff8362),
            new Art(FONT_PREFIX, "secret", "秘制蛆", 0xd498fa),
            new Art(FONT_PREFIX, "frozen", "冰爽蛆", 0x7deaff),
            new Art(FONT_PREFIX, "sakura", "樱蛆", 0xffa4cd),
            new Art(FONT_PREFIX, "fermented", "发酵蛆", 0x96e96c),
            new Art(FONT_PREFIX, "dried", "干蛆", 0xe9c697),
            new Art(FONT_PREFIX, "drunk", "醉蛆", 0xc99bff),
            new Art(FONT_PREFIX, "chaos_fly", "诡异蝇蛆", 0x69efbc),
            new Art(FONT_PREFIX, "cosmic", "寰宇星蛆", 0xbc9eff),
            new Art(FONT_PREFIX, "noble", "蛆中贵族", 0xffcd61),
            new Art(FONT_PREFIX, "genius", "天生蛆才", 0xff97d8),
            new Art(FONT_PREFIX, "patience", "沉淀蛆", 0x91d7ce),
            new Art(FONT_PREFIX, "quest_book", "任务书蛆", 0x8cc6ff),
            new Art(FONT_PREFIX, "reflection", "反思蛆", 0xe1af97),
            new Art(FONT_PREFIX, "difficulty", "难度蛆", 0xff6969),
            new Art(FONT_PREFIX, "one_wing", "片翼天蛆", 0xdbdaff),
            new Art(FONT_PREFIX, "ancestor", "万蛆之祖", 0xffd765)
    };
    private static final DollTitleFont FONT = new DollTitleFont(TITLES, 0, true);

    private LovinTitle() {}

    public static ResourceLocation bitmapFont(ResourceLocation bitmap) { return FONT.bitmapFont(bitmap); }
    public static float advance(ResourceLocation font, int codepoint) { return FONT.advance(font, codepoint); }
    public static int accent(int index) { return FONT.accent(index); }
    public static Component label(int index) { return FONT.label(index); }
    public static Component preview(int index, String playerName) { return FONT.preview(index, playerName); }
    public static Component prefix(int index, Component name, String username) { return FONT.prefix(index, name, username); }
    public static MutableComponent chatName(int index, Component sender) { return FONT.chatName(index, sender); }
    public static int displayedIn(Component name) { return FONT.displayedIn(name); }
    public static int glyph(ResourceLocation font, int codepoint, long millis) { return FONT.glyph(font, codepoint, millis); }
}
