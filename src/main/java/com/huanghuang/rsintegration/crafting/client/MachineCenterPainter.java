package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.ui.UiRect;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;

import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;

import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

import com.huanghuang.rsintegration.crafting.ui.PlanSurface;

import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;

import com.huanghuang.rsintegration.config.CraftingUiTheme;

import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;

import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;

import com.huanghuang.rsintegration.machine.client.MachineEntryPolicy;

import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;

import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;

import com.huanghuang.rsintegration.network.binding.model.BindingInfo;

import com.huanghuang.rsintegration.util.SharedText;

import net.minecraft.client.gui.Font;

import net.minecraft.client.gui.GuiGraphics;

import net.minecraft.network.chat.Component;

import net.minecraft.world.item.ItemStack;

import java.util.IdentityHashMap;

/** 按界面缓存图标和本地化标签，仅在对应行进入可视区时计算。 */

final class MachineCenterPainter {

    private static final float SECONDARY = .84f;

    private final MachineCenterLayout layout;

    private final Font font;

    private final boolean favorites;

    private final IdentityHashMap<BindingInfo, Tile> tiles = new IdentityHashMap<>();

    private final String auto = label("tag.auto");

    private final String blocked = label("tag.blocked");

    private final String open = label("tag.gui");

    private final String starred = label("saved");

    private final String unstarred = label("not_saved");

    private record Tile(String name, ItemStack icon, String dim, String location, int locationOffset,

                        boolean blocked, boolean favorite, boolean openable, boolean rename, String status,

                        int statusWidth) {}

    MachineCenterPainter(MachineCenterLayout layout, Font font, boolean favorites) {

        this.layout = layout;

        this.font = font;

        this.favorites = favorites;

    }

    private static String label(String key) {

        return Component.translatable("rsi.control_center." + key).getString();

    }

    void invalidate() { tiles.clear(); }

    void toolbar(GuiGraphics g, boolean focus, boolean canClear, boolean hoveringClear) {

        UiRect box = layout.search(), chips = layout.toolbar();

        if (CraftingUiTheme.current() != CraftingUiTheme.CLASSIC)

            PlanSurface.button(g, chips.x(), chips.y(), chips.w(), chips.h(), Color.BACKGROUND.value(), Color.BORDER.value());

        PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), Color.BACKGROUND.value(),

                (focus ? Color.ACCENT : Color.BORDER).value());

        PlanControlIcon.SEARCH.paint(g, box.x() + 9, box.y() + 10, 9, Color.MUTED.value());

        if (canClear) {

            PlanControlIcon.CLOSE.paint(g, box.right() - 9, box.y() + 10, 9,

                    (hoveringClear ? Color.ERROR : Color.MUTED).value());

        } else if (!focus) {

            PlanSurface.button(g, box.right() - 15, box.y() + 4, 11, 12, Color.PANEL.value(), Color.BORDER.value());

            g.drawString(font, "/", box.right() - 12, box.y() + 6, Color.MUTED.value(), false);

        }

    }

    static boolean canRename(BindingInfo info) {

        return info.bindingBookId() != null && info.endpointId() != null;

    }

    private Tile resolve(BindingInfo info) {

        boolean disabled = MachinePreferenceClient.isBlocked(info);

        boolean favorite = favorites && MachinePreferenceClient.isFavorite(info);

        boolean canEdit = canRename(info);

        String status = favorites ? favorite ? starred : unstarred : disabled ? blocked : auto;

        String name = PlanWorkspaceChrome.fitText(font, MachineDisplayNameResolver.displayText(info),

                layout.tileWidth() - layout.textX(0) - 23);

        int space = layout.tileWidth() - 20 - (canEdit ? 23 : 8);

        String pos = info.pos().toShortString();

        String dimLabel = info.dim() == null ? "" : SharedText.dimensionName(info.dim()).getString();

        String dim = dimLabel;

        int limit = Math.max(20, Math.min(space / 2, space - scaledWidth(pos) - 5));

        dim = fitSmall(dim, limit);

        int offset = scaledWidth(dim) + 5;

        status = fitSmall(status, layout.tileWidth() - layout.textX(0) - (favorites ? 8 : 23));

        return new Tile(name, MachineTabRenderer.resolveIcon(info), dim, fitSmall(pos, space - offset),

                offset, disabled, favorite, MachineEntryPolicy.isSelectable(info), canEdit, status, scaledWidth(status));

    }

    private int scaledWidth(String value) { return (int) Math.ceil(font.width(value) * SECONDARY); }

    private String fitSmall(String value, int max) {

        return PlanWorkspaceChrome.fitText(font, value, Math.max(1, (int) (max / SECONDARY)));

    }

    private Tile tile(BindingInfo machine) {

        Tile tile = tiles.get(machine);

        if (tile == null) {

            tile = resolve(machine);

            tiles.put(machine, tile);

        }

        return tile;

    }

    boolean overToggle(BindingInfo info, int x, int y, double mx, double my) {

        return !favorites && layout.toggle(x, y, tile(info).statusWidth()).contains(mx, my);

    }

    void draw(GuiGraphics g, BindingInfo info, int x, int y, int mx, int my, boolean selecting, int selectionColor) {

        Tile tile = tile(info);

        int w = layout.tileWidth(), h = layout.tileHeight();

        boolean hover = !selecting && mx >= x && mx < x + w && my >= y && my < y + h;

        boolean act = hover && mx >= x + w - 19 && mx < x + w - 3 && my >= y + 3 && my < y + 19;

        int fill = hover ? Color.HOVER.value() : tile.blocked ? Color.ERROR_SURFACE.value() : Color.SURFACE.value();

        int edge = selectionColor != 0 ? selectionColor : act && !favorites ? Color.ERROR.value()

                : hover ? Color.ACCENT.value() : tile.blocked ? PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), .5f)

                : tile.favorite ? PlanUiDraw.blend(Color.BORDER.value(), Color.WARNING.value(), .6f) : Color.BORDER.value();

        PlanSurface.card(g, x, y, w, h, fill, edge, false);

        int mid = (layout.separator(y) + y) / 2;

        int slot = layout.slotSize();

        if (!tile.icon.isEmpty()) {

            int size = Math.min(28, slot - 3);

            FluidTokenRenderer.render(g, tile.icon, x + 7 + (slot - size) / 2, mid - size / 2, size);

        }

        int tx = layout.textX(x);

        PlanSurface.strong(g, font, tile.name, tx, mid - 10, Color.TEXT.value());

        if (act) PlanSurface.button(g, x + w - 19, y + 3, 16, 16, favorites ? Color.SELECTED.value() : Color.ERROR_SURFACE.value(), 0);

        PlanControlIcon icon = favorites ? tile.favorite ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR : PlanControlIcon.CLOSE;

        icon.paint(g, x + w - 11, y + 11, favorites ? 10 : 9,

                (favorites && (tile.favorite || act) ? Color.WARNING : act ? Color.ERROR : Color.MUTED).value());

        int sy = layout.statusY(y);

        if (favorites) {

            small(g, tile.status, tx, sy, (tile.favorite ? Color.WARNING : Color.MUTED).value());

        } else {

            int tone = (tile.blocked ? Color.ERROR : Color.READY).value();

            boolean over = hover && overToggle(info, x, y, mx, my);

            if (over) PlanSurface.button(g, tx - 2, sy - 7, tile.statusWidth + 19, 14, PlanUiDraw.withAlpha(tone, 0x1c), 0);

            PlanControlIcon.SWITCH_TRACK.paint(g, tx + 7, sy, 14, PlanUiDraw.withAlpha(tone, over ? 0x80 : 0x49));

            PlanControlIcon.DISC.paint(g, tx + (tile.blocked ? 4 : 10), sy, 5, tone);

            small(g, tile.status, tx + 16, sy, tone);

        }

        int guiX = tx + tile.statusWidth + (favorites ? 5 : 21);

        if (tile.openable && guiX + 10 <= x + w - 4) {

            PlanControlIcon.HUD.paint(g, guiX + 4, sy, 8, Color.ACCENT.value());

            if (guiX + 11 + scaledWidth(open) <= x + w - 5) small(g, open, guiX + 11, sy, Color.ACCENT.value());

        }

        int line = layout.separator(y);

        PlanSurface.line(g, x + 7, line, x + w - 7, line, Color.BORDER.value());

        int cy = (line + y + h) / 2;

        PlanControlIcon.LOCATE.paint(g, x + 11, cy, 8, Color.MUTED.value());

        small(g, tile.dim, x + 19, cy, Color.MUTED.value());

        small(g, tile.location, x + 19 + tile.locationOffset, cy, Color.TEXT.value());

        if (tile.rename) {

            boolean editing = hover && layout.rename(x, y).contains(mx, my);

            if (editing) PlanSurface.button(g, x + w - 21, cy - 8, 16, 16, Color.SELECTED.value(), 0);

            PlanControlIcon.EDIT.paint(g, x + w - 13, cy, 9, (editing ? Color.ACCENT : Color.MUTED).value());

        }

    }

    private void small(GuiGraphics g, String text, int x, int cy, int color) {

        g.pose().pushPose();

        g.pose().translate(x, cy - 3.5f, 0);

        g.pose().scale(SECONDARY, SECONDARY, 1f);

        g.drawString(font, text, 0, 0, color, false);

        g.pose().popPose();

    }

}
