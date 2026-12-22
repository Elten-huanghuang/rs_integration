package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner.Mode;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner.Style;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiHitLayer;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.uibackground.client.NativeImagePicker;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** 横幅草稿仅在保存时提交，输入由父界面统一拦截。 */
final class BannerEditor {
    private static final Mode[] MODES = Mode.values();
    private final UiHitLayer hits = new UiHitLayer();
    private TargetBanner store;
    private Style draft;
    private int mx, my, drag, left, length, generation;
    private boolean error;
    private UiBackgroundTarget target;

    boolean open() { return draft != null; }

    void show(UiBackgroundTarget target) {
        this.target = target;
        store = TargetBanner.forTarget(target);
        draft = store.saved();
        hits.clear();
        error = false;
        drag = 0;
        generation++;
    }

    /** The close icon, Escape, and parent-screen close all apply the current draft. */
    void close() { if (open()) save(); }

    /** Explicit cancel discards the draft without changing the saved banner. */
    void cancel() { dismiss(); }

    private void dismiss() { draft = null; generation++; hits.clear(); }

    private static String tr(String key) {
        return Component.translatable("rsi.bg.banner." + key).getString();
    }

    private void save() {
        try {
            store.save(draft);
            dismiss();
        } catch (IOException e) {
            error = true;
        }
    }

    private void choose(int art, String custom) {
        draft = new Style(Mode.PICTURE, art, custom, draft.shade(), draft.crop());
        error = false;
    }

    private void pick() {
        int id = generation;
        NativeImagePicker.openAsync(tr("import"), UiBackgroundStore.instance().imagesDirectory(), path -> {
            if (id == generation && path != null) drop(List.of(path));
        });
    }

    boolean drop(List<Path> paths) {
        if (!paths.isEmpty()) {
            try {
                choose(4, UiBackgroundStore.instance().importImage(paths.get(0)));
            } catch (IOException | RuntimeException failure) {
                error = true;
            }
        }
        return true;
    }

    void render(GuiGraphics g, Font font, int width, int height, int mx, int my) {
        hits.clear();
        this.mx = mx;
        this.my = my;
        int w = Math.min(338, Math.min(width - 20, Math.max(234, width * 43 / 100)));
        int x = width - w - 10;
        int h = Math.min(302, height - 20), top = (height - h) / 2;
        int row = h < 225 ? 16 : 20;
        int preview = Math.min(61, Math.max(23, h / 5));
        int artH = h - preview - row * 6 - 23;
        int y = top;
        g.pose().pushPose();
        g.pose().translate(0, 0, UiDepth.THEME);
        try {
            g.fill(0, 0, width, height, 0x54080A12);
            PlanSurface.frame(g, x - 7, top - 7, w + 14, h + 14, Color.PANEL.value() | 0xFF000000, Color.BORDER.value());
            String title = Component.translatable("rsi.bg.banner").getString();
            g.drawString(font, title, x + 4, y + 5, Color.TEXT.value(), false);
            button(g, font, new UiRect(x + w - 88, y, 62, row), tr("reset"), false, () -> draft = TargetBanner.DEFAULT);
            button(g, font, new UiRect(x + w - 21, y, 21, row), "×", false, this::close);
            y += row + 4;
            store.draw(g, x, y, w, preview, draft);
            g.drawString(font, Component.translatable(target.translationKey()), x + 10, y + (preview - 9) / 2, 0xFFFFFFFF, true);
            y += preview + 4;
            for (int i = 0; i < 4; i++) {
                Mode mode = MODES[i];
                button(g, font, new UiRect(x + i * (w + 4) / 4, y, (w - 12) / 4, row),
                        tr(mode.name().toLowerCase(Locale.ROOT)), draft.mode() == mode,
                        () -> draft = new Style(mode, draft.art(), draft.custom(), draft.shade(), draft.crop()));
            }
            y += row + 4;
            for (int i = 0; i < 4; i++) {
                int index = i;
                UiRect box = new UiRect(x + (i % 2) * (w + 4) / 2, y + (i / 2) * (artH / 2), (w - 4) / 2, artH / 2 - 3);
                boolean selected = draft.mode() == Mode.PICTURE && draft.art() == i;
                PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), Color.SURFACE.value(), selected || box.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
                TargetBanner.thumbnail(g, box.x() + 2, box.y() + 2, box.w() - 4, box.h() - 4, i);
                hits.addClick(box, () -> choose(index, draft.custom()));
            }
            y += artH;
            button(g, font, new UiRect(x, y, w / 2 - 2, row), "+ " + tr("import"), false, this::pick);
            if (!draft.custom().isEmpty()) {
                button(g, font, new UiRect(x + w / 2 + 2, y, w / 2 - 2, row), tr("custom"),
                        draft.mode() == Mode.PICTURE && draft.art() == 4, () -> choose(4, draft.custom()));
            }
            y += row + 3;
            left = x + 58;
            length = w - 97;
            slider(g, font, y, row, 1, "shade", draft.shade(), 90);
            slider(g, font, y + row, row, 2, "crop", draft.crop(), 100);
            y = top + h - row;
            if (error) g.drawString(font, UiDraw.ellipsize(font, tr("error"), w - 93), x, y + 5, Color.ERROR.value(), false);
            else button(g, font, new UiRect(x, y, 74, row), Component.translatable("gui.cancel").getString(),
                    false, this::cancel);
            button(g, font, new UiRect(x + w - 84, y, 84, row), tr("save"), true, this::save);
        } finally {
            g.pose().popPose();
        }
    }

    private void button(GuiGraphics g, Font font, UiRect box, String label, boolean selected, Runnable fn) {
        boolean hover = box.contains(mx, my);
        PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value(),
                hover || selected ? Color.ACCENT.value() : Color.BORDER.value());
        UiDraw.centeredText(g, font, label, box, Color.TEXT.value());
        hits.addClick(box, fn);
    }

    private void slider(GuiGraphics g, Font font, int y, int row, int id, String label, int value, int max) {
        boolean enabled = draft.mode() == Mode.AUTO || draft.mode() == Mode.PICTURE;
        int color = enabled ? Color.ACCENT.value() : Color.DISABLED.value();
        int t = y + row / 2;
        int thumb = left + length * value / max;
        g.drawString(font, tr(label), left - 57, t - 4, enabled ? Color.TEXT.value() : color, false);
        g.drawString(font, value + "%", left + length + 8, t - 4, color, false);
        g.fill(left, t - 1, left + length, t + 1, Color.BORDER.value());
        g.fill(left, t - 1, thumb, t + 1, color);
        PlanSurface.button(g, thumb - 3, t - 4, 7, 8, color, color);
        if (enabled) hits.addClick(left - 4, y, length + 8, row, () -> drag = id);
    }

    boolean click(double x, double y, int button) {
        hits.mouseClicked(x, y, button);
        if (drag != 0) drag(x, button);
        return true;
    }

    boolean drag(double x, int button) {
        if (button == 0 && drag != 0) {
            double ratio = Mth.clamp((x - left) / length, 0, 1);
            setSliders(drag == 1 ? (int) Math.round(90 * ratio) : draft.shade(),
                    drag == 2 ? (int) Math.round(100 * ratio) : draft.crop());
        }
        return true;
    }

    private void setSliders(int shade, int crop) {
        choose(draft.mode() == Mode.AUTO ? 0 : draft.art(), draft.custom());
        draft = new Style(Mode.PICTURE, draft.art(), draft.custom(), shade, crop);
    }

    boolean release() { drag = 0; return true; }
    boolean scroll(double delta) {
        if (draft.mode() == Mode.PICTURE || draft.mode() == Mode.AUTO)
            setSliders(draft.shade(), draft.crop() - (int) Math.signum(delta) * 5);
        return true;
    }

    boolean key(int key) {
        if (key == GLFW.GLFW_KEY_ESCAPE) close();
        else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) save();
        return true;
    }
}
