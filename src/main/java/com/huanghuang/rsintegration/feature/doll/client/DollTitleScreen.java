package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.DollTitles.Select;
import com.huanghuang.rsintegration.feature.doll.DollTitles.State;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Supplier;

import static com.huanghuang.rsintegration.feature.doll.DollTitle.KEY;

/** 作为饰品界面的子层打开，关闭时不重建服务端菜单。 */
final class DollTitleScreen extends Screen {
    private static final ResourceLocation BANNER = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/doll_title.png");
    private static final int WIDTH = 288, HEIGHT = 210;
    private final Supplier<State> currentState;
    private int left, top;
    private DollTitle previewTier;
    private Component preview;

    DollTitleScreen(Supplier<State> currentState) {
        super(Component.translatable(KEY + "screen"));
        this.currentState = currentState;
    }

    @Override
    protected void init() {
        left = (width - WIDTH) / 2;
        top = (height - HEIGHT) / 2;
        addRenderableWidget(new CloseButton(left + WIDTH - 25, top + 8, b -> onClose()));
        for (int i = 0; i < DollTitle.TIERS.size(); i++) {
            addRenderableWidget(new Option(left + 9, top + 45 + i * 25, WIDTH - 18, DollTitle.TIERS.get(i), i));
        }
        addRenderableWidget(new Option(left + 9, top + 178, 132, DollTitle.AUTO, -1));
        addRenderableWidget(new Option(left + 147, top + 178, 132, DollTitle.HIDDEN, -1));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        g.fill(0, 0, width, height, 0x99040912);
        g.fill(left - 1, top - 1, left + WIDTH + 1, top + HEIGHT + 1, 0xffad895c);
        g.fill(left, top, left + WIDTH, top + HEIGHT, 0xff101622);
        g.blit(BANNER, left, top, 0, 0, WIDTH, 40, WIDTH, 40);
        g.drawString(font, title, left + 12, top + 8, 0xffffdc91);
        State state = currentState.get();
        Component status = state == null ? Component.translatable(KEY + "waiting") : preview(state.shown());
        g.drawString(font, status, left + 12, top + 23, 0xfff7f1de);
        super.render(g, mouseX, mouseY, partial);
    }

    private Component preview(DollTitle tier) {
        if (previewTier != tier) {
            Component value = tier.label();
            if (tier != DollTitle.HIDDEN && minecraft.player != null) {
                String name = minecraft.player.getScoreboardName();
                value = tier.chatName(tier.prefix(Component.literal(name), name));
            }
            preview = Component.translatable(KEY + "current", value);
            // 长名字优先留出完整预览，避免遮住横幅右侧的玩偶。
            if (font.width(preview) > 214) preview = value;
            previewTier = tier;
        }
        return preview;
    }

    private static final class CloseButton extends Button {
        CloseButton(int x, int y, OnPress press) {
            super(x, y, 17, 17, Component.translatable(KEY + "close"), press, DEFAULT_NARRATION);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partial) {
            int x = getX() + 8, y = getY() + 8;
            boolean hot = isHoveredOrFocused();
            if (hot) {
                g.fill(x - 7, y - 7, x + 8, y + 8, 0xc0101622);
                for (int dx : new int[]{-7, 7}) {
                    for (int dy : new int[]{-7, 7}) {
                        g.hLine(x + dx, x + dx * 4 / 7, y + dy, 0xffdbb478);
                        g.vLine(x + dx, y + dy, y + dy * 3 / 7, 0xffdbb478);
                    }
                }
            }
            for (int shadow = 1; shadow >= 0; shadow--) {
                int color = shadow == 1 ? 0xff161321 : hot ? 0xfffff2c3 : 0xffffd78b;
                for (int i = -3; i <= 3; i++) {
                    int row = y + i + shadow;
                    g.hLine(x + i - 1, x + i + 1, row, color);
                    g.hLine(x - i - 1, x - i + 1, row, color);
                }
            }
        }
    }

    private final class Option extends AbstractButton {
        private final DollTitle choice;
        private final int index;

        Option(int x, int y, int width, DollTitle choice, int index) {
            super(x, y, width, 22, choice.label());
            this.choice = choice;
            this.index = index;
            setTooltip(Tooltip.create(Component.translatable(choice.key() + ".tip")));
        }

        @Override
        public void onPress() {
            State state = currentState.get();
            if (state != null && choice.available(state.unlocked())
                    && (choice != state.choice() || (LovinClient.state().wearing() && DollTitle.TIERS.contains(choice)))) {
                PacketRegistrar.sendToServer(new Select(choice));
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partial) {
            State state = currentState.get();
            active = state != null && choice.available(state.unlocked());
            boolean selected = state != null && state.choice() == choice;
            int x = getX(), y = getY();
            int accent = choice.accent;
            g.fill(x, y, x + width, y + height, selected ? 0xff453727 :
                    isHoveredOrFocused() && active ? 0xff313e55 : 0xff1b2536);
            if (selected) g.renderOutline(x, y, width, height, 0xff000000 | accent);
            if (index < 0) {
                g.drawCenteredString(font, getMessage(), x + width / 2, y + 7, selected ? accent : 0xe5eaf3);
                return;
            }
            g.drawString(font, "T" + (index + 1), x + 10, y + 7, accent, false);
            g.drawString(font, getMessage(), x + 39, y + 7, 0xffffff, false);
            if (state == null) return;
            String hint = !active ? "locked" : selected ? "selected" : state.shown() == choice ? "wearing" : "choose";
            Component action = !active && choice == DollTitle.COLLECTOR
                    ? Component.translatable(KEY + "progress", Integer.bitCount(state.styles()))
                    : Component.translatable(KEY + hint);
            g.drawString(font, action, x + width - font.width(action) - 10, y + 7,
                    !active ? 0x96a2b4 : state.shown() == choice ? accent : 0xc6d4e7, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
