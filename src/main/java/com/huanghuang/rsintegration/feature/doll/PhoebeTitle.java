package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.DollTitleFont.Art;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/** 文字保留为可复制的中文专名，颜色、括饰和扫光由每款自己的点阵字体提供。 */
public final class PhoebeTitle {
    public static final String FONT_PREFIX = "doll_title/phoebe/";
    public static final int HIDDEN = -1;
    /** 每列位图含透明留白共 16 像素，按一半尺寸显示。 */
    public static final float CELL_WIDTH = DollTitleFont.CELL_WIDTH;

    private static final String[] IDS = {"first", "companion", "spring", "passerby", "mountains", "visitor", "seeker", "miracle", "wanderer", "relics", "witness", "traveler"};
    private static final Art[] TITLES = {
            new Art(FONT_PREFIX, IDS[0], "初行者", 0xffd384),
            new Art(FONT_PREFIX, IDS[1], "同行之人", 0x71dfc2),
            new Art(FONT_PREFIX, IDS[2], "踏青", 0x96caff),
            new Art(FONT_PREFIX, IDS[3], "山海过客", 0xffd384),
            new Art(FONT_PREFIX, IDS[4], "行遍山河", 0x71dfc2),
            new Art(FONT_PREFIX, IDS[5], "遗迹访客", 0x96caff),
            new Art(FONT_PREFIX, IDS[6], "寻迹者", 0xffd384),
            new Art(FONT_PREFIX, IDS[7], "见证奇迹", 0x71dfc2),
            new Art(FONT_PREFIX, IDS[8], "漫游者", 0x96caff),
            new Art(FONT_PREFIX, IDS[9], "旧日拾遗", 0xffd384),
            new Art(FONT_PREFIX, IDS[10], "苦旅见证者", 0x71dfc2),
            new Art(FONT_PREFIX, IDS[11], "世界的旅人", 0x96caff)
    };

    static void award(ServerPlayer player, int mask) {
        for (int i = 0; i < IDS.length; i++) {
            if ((mask & (1 << i)) == 0) continue;
            var id = ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "doll/phoebe/" + IDS[i]);
            var advancement = player.server.getAdvancements().getAdvancement(id);
            if (advancement != null) player.getAdvancements().award(advancement, "unlocked");
        }
    }

    private static final DollTitleFont FONT = new DollTitleFont(TITLES, 9, false);

    private PhoebeTitle() {}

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
