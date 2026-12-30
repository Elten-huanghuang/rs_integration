package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.doll.PhoebeService;
import com.huanghuang.rsintegration.feature.doll.PhoebeState;
import com.huanghuang.rsintegration.feature.doll.PhoebeTitle;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import static com.huanghuang.rsintegration.feature.doll.client.PhoebeClient.text;

final class PhoebeTitleScreen extends DollTitleSelectionScreen {
    private PhoebeState state = PhoebeClient.state;
    private int preview = -1;

    private PhoebeTitleScreen() {
        super(text("titles"), PhoebeState.COUNT, text("selected"));
    }

    static void open() {
        if (PhoebeClient.wearing()) Minecraft.getInstance().pushGuiLayer(new PhoebeTitleScreen());
    }

    @Override protected void init() {
        initViewport();
        initTitles(PhoebeTitle::label, PhoebeTitle::preview);
        initTitleRows(this::bind);
        scroll.range(labels.length, rows.length);
        scroll.offset(Math.max(0, shown() - 2));
        bind();
        button(PAD, H - 22, 64, 17, common("auto"), () -> select(PhoebeState.AUTO), this::automatic);
        button(PAD + 68, H - 22, 64, 17, common("hidden"), () -> select(PhoebeState.HIDDEN),
                () -> state.choice() == PhoebeState.HIDDEN);
        button(PAD + 136, H - 22, 100, 17, text("book"), () -> {
            if (PhoebeClient.wearing()) minecraft.pushGuiLayer(new PhoebeBookScreen());
        }, null);
        button(W - PAD - 56, H - 22, 56, 17, CommonComponents.GUI_DONE, this::onClose, null);
    }

    private void bind() {
        for (int i = 0; i < rows.length; i++) rows[i].bind(scroll.offset() + i);
    }

    @Override protected boolean isUnlocked(int i) { return state.available(i); }
    @Override protected int displayed() { return preview < 0 ? shown() : preview; }
    @Override protected int shown() { return state.shown(); }
    @Override protected boolean automatic() { return state.choice() == PhoebeState.AUTO; }
    @Override protected Component condition(int i) {
        return text("condition." + i, i >= 2 && i <= 9 ? state.rules().milestones().get(i - 2) : 0);
    }

    @Override protected void select(int i) {
        preview = i >= 0 && !isUnlocked(i) ? i : -1;
        if (preview < 0 && PhoebeClient.wearing()) PacketRegistrar.sendToServer(new PhoebeService.Select(i));
    }

    @Override public void tick() {
        if (!PhoebeClient.wearing()) onClose();
        else if (state != PhoebeClient.state) {
            state = PhoebeClient.state;
            if (isUnlocked(preview)) preview = -1;
            bind();
        }
    }

    @Override protected void drawPanel(GuiGraphics g, int mx, int my, float partial) {
        int x = left + PAD, gx = left + GALLERY_X;
        drawFrameShell(g);
        LovinTitleArt.banner(g, x, top + 36, W - PAD * 2, 46);
        g.drawString(font, common("chat"), x + 9, top + 44, 0xfff2cf8b, false);
        drawChatPreview(g, x, previews[displayed() + 1]);
        g.drawString(font, common("list"), x, top + 92, Color.TEXT.value(), false);
        right(g, text("unlocked", Integer.bitCount(state.unlocked()), labels.length), x + LIST_W, top + 92, Color.MUTED.value());
        g.drawString(font, text("counts", state.biomes(), state.structures()), x, top + 107, Color.MUTED.value(), false);
        g.drawString(font, common("styles"), gx, top + 92, Color.TEXT.value(), false);
        right(g, styles[style], left + W - PAD, top + 92, Color.MUTED.value());
        LovinTitleArt.stage(g, gx, top + GALLERY_Y, GALLERY_W, GALLERY_H);
        g.drawString(font, common("rotate"), gx, top + 314, Color.MUTED.value(), false);
        renderWidgets(g, mx, my, partial);
        LovinTitleArt.doll(g, gx + GALLERY_W / 2, top + GALLERY_Y + GALLERY_H / 2,
                GALLERY_H, yaw, STYLES[style], DollBlockEntityRenderer.PHOEBE_SKIN);
    }
}
