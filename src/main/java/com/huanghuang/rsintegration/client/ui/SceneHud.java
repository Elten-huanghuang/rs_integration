package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.function.Consumer;

/** 两行分开显示交互提示与机器状态，避开快捷栏。 */
public final class SceneHud {
    private static final int W = 204, INNER = W - 20;
    private static final String ANVIL = "rsi.aetherworks.hud.", ALTAR = "rsi.distant_worlds.hud.";
    private enum Position { SIDE, PROMPT }
    private static PlanGraphics batch;
    private static Block lastBlock;
    private static ItemStack lastIcon = ItemStack.EMPTY;

    /** 图标仅用于显示，不能持有世界、玩家或方块实体的引用。 */
    public static ItemStack icon(Block block) {
        if (block != lastBlock) {
            lastIcon = block.asItem().getDefaultInstance();
            lastBlock = block;
        }
        return lastIcon;
    }
    private final GuiGraphics g;
    private final Font font;
    private final int x;
    private int y;

    private SceneHud(GuiGraphics graphics, int height, Position position, int panelWidth) {
        g = graphics;
        font = Minecraft.getInstance().font;
        int edge = Math.min(40, Math.max(9, g.guiWidth() / 45));
        int left = g.guiWidth() - edge - panelWidth;
        int top = Math.max(6, (g.guiHeight() - height) / 2);
        if (position == Position.PROMPT) {
            left = (g.guiWidth() - panelWidth) / 2;
            top = promptTop(g.guiHeight(), height);
        }
        PlanSurface.frame(g, left, top, panelWidth, height, Color.PANEL.value(), Color.BORDER.value());
        x = left + 10;
        y = top + 8;
    }

    // 所有终端提示与原版快捷栏共用 GUI 坐标，不受独立场景浮窗的缩放影响。
    static int promptTop(int guiHeight, int height) {
        return Math.max(6, guiHeight - height - 60);
    }

    private static void panel(GuiGraphics source, int height, Position position, Consumer<SceneHud> renderer) {
        panel(source, height, position, W, renderer);
    }

    private static void panel(GuiGraphics source, int height, Position position, int panelWidth, Consumer<SceneHud> renderer) {
        int w = source.guiWidth(), h = source.guiHeight();
        double gui = Minecraft.getInstance().getWindow().getGuiScale();
        float ratio = position == Position.PROMPT ? 1f : (float) Math.min(Math.min(w / 458.0, h / 262.0),
                gui <= 1 ? 1.5 : (1.9 + (gui - 2) * .32) / gui);
        int width = (int) (w / ratio), logicalHeight = (int) (h / ratio);
        if (batch == null || !batch.matches(source, ratio, width, logicalHeight))
            batch = new PlanGraphics(source, ratio, width, logicalHeight);
        batch.draw(source, layer -> renderer.accept(new SceneHud(layer, height, position, panelWidth)));
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private void text(String value, int dx, int dy, int width, int color) {
        int length = font.width(value);
        if (length <= width) {
            g.drawString(font, value, x + dx, y + dy, color, false);
            return;
        }
        // 为基座网格中的长物品名预留空间。
        float scale = Math.max(.82f, width / (float) length);
        g.pose().pushPose();
        try {
            g.pose().translate(x + dx, y + dy + (1 - scale) * 4, 0);
            g.pose().scale(scale, scale, 1);
            g.drawString(font, UiDraw.ellipsize(font, value, Math.round(width / scale)), 0, 0, color, false);
        } finally {
            g.pose().popPose();
        }
    }

    private void title(ItemStack item, String name, String badge, int color) {
        int status = Math.min(115, font.width(badge) + 10);
        if (!item.isEmpty()) g.renderItem(item, x, y);
        int dx = item.isEmpty() ? 0 : 21;
        PlanSurface.strong(g, font, UiDraw.ellipsize(font, name, INNER - status - dx - 4), x + dx, y + 4, Color.TEXT.value());
        if (!badge.isBlank()) {
            PlanSurface.button(g, x + INNER - status, y, status, 16, (color & 0x00FFFFFF) | 0x16000000, 0);
            text(badge, INNER - status + 5, 4, status - 10, color);
        }
        y += 22;
    }

    private void divider() {
        PlanSurface.line(g, x, y + 1, x + INNER, y + 1, Color.BORDER.value());
        y += 7;
    }

    private void row(String label, int color) {
        text(label, 0, 1, INNER, color);
        y += 14;
    }

    private void meter(String label, double value, double maximum, int color) {
        row(label, color);
        int progress = (int) Math.round(INNER * Math.max(0, Math.min(1, value / Math.max(1, maximum))));
        PlanSurface.button(g, x, y, INNER, 4, Color.BORDER.value(), 0);
        if (progress > 0) PlanSurface.button(g, x, y, progress, 4, color, 0);
        y += 10;
    }

    public static void bindingHint(GuiGraphics graphics, boolean bound) {
        String key = bound ? "gui.rs_integration.binding_hint.bound" : "gui.rs_integration.binding_hint.unbound";
        String state = tr(key);
        int textWidth = Minecraft.getInstance().font.width(state);
        int color = bound ? Color.READY.value() : Color.WARNING.value();
        panel(graphics, 25, Position.PROMPT, textWidth + 35, h -> {
            (bound ? PlanControlIcon.CIRCLE_CHECK : PlanControlIcon.ALERT)
                    .paint(h.g, h.x + 5, h.y + 4, 10, color);
            h.text(state, 15, 0, textWidth, color);
        });
    }

    public static void hint(GuiGraphics graphics, ItemStack block, ItemStack held, Component action, int color) {
        terminalPrompt(graphics, block, held, action.getString(), color, null);
    }

    /** 状态在首行，机器和终端名称保留，操作提示降为次要文字。 */
    private static void terminalPrompt(GuiGraphics graphics, ItemStack block, ItemStack held, String message,
                                       int color, PlanControlIcon symbol) {
        int split = message.indexOf("§7");
        String state = split < 0 ? message : message.substring(0, split).trim();
        String action = split < 0 ? "" : message.substring(split + 2).trim();
        panel(graphics, 39, Position.PROMPT, h -> {
            if (!block.isEmpty()) h.g.renderItem(block, h.x, h.y + 3);
            int inset = block.isEmpty() ? 0 : 21;
            int start = inset;
            if (symbol != null) {
                symbol.paint(h.g, h.x + start + 5, h.y + 5, 10, color);
                start += 13;
            }
            h.text(state, start, 0, INNER - start, color);
            int itemX = start + h.font.width(state) + 8;
            if (symbol != null && !block.isEmpty() && itemX + 16 <= INNER) {
                h.text(block.getHoverName().getString(), itemX, 0, INNER - itemX, Color.TEXT.value());
            }
            if (!action.isEmpty()) h.text(action, inset, 13, INNER - inset, Color.MUTED.value());
            int room = INNER - inset - h.font.width(action) - 8;
            if (!held.isEmpty() && room >= 18) {
                String name = held.getHoverName().getString();
                int width = h.font.width(name);
                if (width > 0 && width <= room) h.text(name, INNER - width, 13, width, Color.MUTED.value());
            }
        });
    }

    public static void magic(GuiGraphics graphics, ItemStack item, String amount, long value, long max,
                             boolean reachable, String action) {
        panel(graphics, action.isEmpty() ? 60 : 73, action.isEmpty() ? Position.SIDE : Position.PROMPT, h -> {
            int color = reachable ? Color.READY.value() : Color.ERROR.value();
            h.title(item, item.getHoverName().getString(), tr(reachable ? "experience.rs_integration.connected"
                    : "block.rs_integration.resonant_magic.unreachable"), color);
            h.meter(amount, value, max, color);
            if (!action.isEmpty()) h.text(action.replace("§7", ""), 0, 0, INNER, Color.READY.value());
        });
    }

    public record ForgeState(ItemStack item, boolean anvil, boolean recipe, boolean forge, int hits,
                             int total, int mistakes, double heat, int low, int high, double rate, double ember,
                             double capacity, int cost, int min, int max, boolean bound, boolean refill) {}

    public static void smith(GuiGraphics graphics, ForgeState s) {
        boolean rate = !s.anvil && s.recipe && s.rate > 0;
        int height = 43 + 42 + (s.anvil ? 24 : 0) + (s.forge ? 38 : s.recipe && !s.anvil ? 14 : 0)
                + (s.recipe && s.anvil ? 14 : 0) + (rate ? 14 : 0)
                + (!s.forge ? 14 : 0);
        panel(graphics, height, Position.SIDE, h -> {
            boolean warn = !s.forge || !s.recipe;
            String state = !s.recipe
                    ? (s.item.isEmpty() ? "" : tr(ANVIL + "no_recipe"))
                    : s.anvil && s.total > 0 ? s.hits + " / " + s.total : "";
            h.title(s.item, s.item.isEmpty() ? tr(ANVIL + "empty") : s.item.getHoverName().getString(),
                    state, warn ? Color.ERROR.value() : Color.ACCENT.value());
            if (s.anvil) h.meter(tr(ANVIL + (s.recipe ? "progress" : "hits"), s.hits, s.total),
                    s.hits, s.total, Color.ACCENT.value());
            if (s.forge) {
                String temp = !s.recipe ? tr(ANVIL + "temp", Math.round(s.heat))
                        : s.anvil ? tr(ANVIL + "temp_range", Math.round(s.heat), s.low, s.high)
                        : tr(ANVIL + "temp_target", Math.round(s.heat), s.low);
                boolean ok = s.anvil ? s.heat >= s.low && s.heat <= s.high : Math.abs(s.heat - s.low) <= 50;
                h.meter(temp, s.heat, Math.max(1000, s.high), !s.recipe ? Color.TEXT.value() : ok ? Color.READY.value() : Color.ERROR.value());
            } else if (s.recipe && !s.anvil) h.row(tr(ANVIL + "temp_required", s.low), s.low > 0 ? Color.TEXT.value() : Color.WARNING.value());
            if (rate) h.row(tr(ANVIL + "temp_rate", Math.round(s.rate * 10) / 10.0), Color.MUTED.value());
            if (s.forge) {
                boolean cost = s.recipe && s.anvil;
                h.row(tr(ANVIL + (cost ? "ember_cost" : "ember"), Math.round(s.ember), Math.round(s.capacity), s.cost),
                        cost && s.ember < s.cost ? Color.ERROR.value() : Color.WARNING.value());
            } else h.row(tr("rsi.aetherworks.warn.no_forge").replace("§6", ""), Color.WARNING.value());
            if (s.recipe && s.anvil) h.row(tr(ANVIL + "mistakes", s.mistakes, 3),
                    s.mistakes >= 2 ? Color.ERROR.value() : s.mistakes > 0 ? Color.WARNING.value() : Color.MUTED.value());
            h.divider();
            h.row(tr(ANVIL + "temp_control", s.min, s.max), Color.TEXT.value());
            h.row(tr(ANVIL + (s.bound ? "lever_bound" : "lever_unbound")), s.bound ? Color.READY.value() : Color.MUTED.value());
            h.row(tr(ANVIL + "auto_refill", Component.translatable(s.refill ? "options.on" : "options.off")),
                    s.refill ? Color.READY.value() : Color.MUTED.value());
        });
    }

    public static void altar(GuiGraphics graphics, ItemStack core, String recipe, double energy, double max,
                             double recovery, ItemStack[] items) {
        boolean idle = recipe.isEmpty();
        panel(graphics, idle ? 182 : 196, Position.SIDE, h -> {
            h.title(core, tr(ALTAR + "title"), idle ? SharedText.IDLE.text().getString()
                    : tr(ALTAR + "working"), idle ? Color.MUTED.value() : Color.ACCENT.value());
            if (!idle) h.row(SharedText.RECIPE.text(recipe).getString(), Color.TEXT.value());
            h.meter(tr(ALTAR + "energy", Math.round(energy), Math.round(max)), energy, max,
                    energy < max && !idle ? Color.WARNING.value() : Color.READY.value());
            h.row(tr(ALTAR + "recovery", Math.round(recovery)), Color.READY.value());
            h.divider();
            int full = 0;
            for (ItemStack stack : items) if (!stack.isEmpty()) full++;
            h.row(tr(ALTAR + "pedestals") + " " + full + " / 8", Color.TEXT.value());
            for (int i = 0; i < 8; i++) {
                int dx = i / 4 * 94, dy = i % 4 * 20;
                PlanSurface.button(h.g, h.x + dx, h.y + dy, 90, 18, Color.SURFACE.value(), 0);
                h.text(Integer.toString(i + 1), dx + 4, dy + 5, 8, Color.MUTED.value());
                ItemStack stack = items[i];
                if (stack.isEmpty()) h.text(tr(ANVIL + "empty"), dx + 15, dy + 5, 70, Color.ERROR.value());
                else {
                    h.g.renderItem(stack, h.x + dx + 12, h.y + dy + 1);
                    String qty = "×" + stack.getCount();
                    int n = Math.min(34, h.font.width(qty));
                    h.text(stack.getHoverName().getString(), dx + 30, dy + 5, 54 - n, Color.TEXT.value());
                    h.text(qty, dx + 87 - n, dy + 5, n, Color.MUTED.value());
                }
            }
        });
    }
}
