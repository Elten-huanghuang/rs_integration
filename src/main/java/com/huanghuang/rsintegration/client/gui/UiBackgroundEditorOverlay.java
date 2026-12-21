package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiHitLayer;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.uibackground.client.NativeImagePicker;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import net.minecraft.resources.ResourceLocation;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 从配色轮盘底部进入的二级自定义背景与多模板编辑浮层，按当前界面独立启用和选模板，支持实时预览与原生选图。
 */
public final class UiBackgroundEditorOverlay {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int PAD = 10;

    private enum SliderId {
        SCALE("slider.scale", UiBackgroundTemplate.MIN_SCALE, UiBackgroundTemplate.MAX_SCALE, 20.0f),
        OFFSET_X("slider.offset_x_short", -1.0f, 1.0f, 50.0f),
        OFFSET_Y("slider.offset_y_short", -1.0f, 1.0f, 50.0f),
        IMAGE_ALPHA("slider.image_alpha", 0.0f, 1.0f, 50.0f),
        SCRIM_ALPHA("slider.scrim_alpha", 0.0f, 0.90f, 50.0f);

        final String keySuffix;
        final float min, max, steps;

        SliderId(String keySuffix, float min, float max, float steps) {
            this.keySuffix = keySuffix;
            this.min = min;
            this.max = max;
            this.steps = steps;
        }

        float value(UiBackgroundTemplate t) {
            return switch (this) {
                case SCALE -> t.scale();
                case OFFSET_X -> t.offsetX();
                case OFFSET_Y -> t.offsetY();
                case IMAGE_ALPHA -> t.imageAlpha();
                case SCRIM_ALPHA -> t.scrimAlpha();
            };
        }

        UiBackgroundTemplate apply(UiBackgroundTemplate t, float snapped) {
            return switch (this) {
                case SCALE -> t.withScale(snapped);
                case OFFSET_X -> t.withOffsetX(snapped);
                case OFFSET_Y -> t.withOffsetY(snapped);
                case IMAGE_ALPHA -> t.withImageAlpha(snapped);
                case SCRIM_ALPHA -> t.withScrimAlpha(snapped);
            };
        }

        String format(float value) {
            int pct = Math.round(value * 100.0f);
            return (this == OFFSET_X || this == OFFSET_Y) && pct > 0 ? "+" + pct + "%" : pct + "%";
        }
    }

    private record SliderHit(SliderId id, UiRect track) {}

    private final UiHitLayer hitLayer = new UiHitLayer();
    private final List<SliderHit> sliders = new ArrayList<>();

    public Runnable showBanner = () -> {};
    private int viewWidth, viewHeight;
    private boolean panning, moved;
    private double startX, startY;
    private float offsetX, offsetY;
    private static final List<ResourceLocation> PRESETS = List.of(
            preset("plan/moon_banner"), preset("disk_tooltip/water_disk_story"),
            preset("disk_tooltip/lava_disk_story"), preset("disk_tooltip/kk_doll_story"));

    private static ResourceLocation preset(String path) {
        return ResourceLocation.fromNamespaceAndPath("rs_integration", "textures/gui/" + path + ".png");
    }

    private boolean open, draftEnabled, dirty, renaming, statusError;
    private UiBackgroundTarget target = UiBackgroundTarget.PLAN;
    private UiBackgroundTemplate draft = UiBackgroundTemplate.createDefault("", "默认模板");
    @Nullable private EditBox renameBox;
    @Nullable private SliderId activeSlider;
    private String statusMessage = "";
    private UiRect panel = UiRect.EMPTY;

    public boolean isOpen() { return open; }

    public void open(UiBackgroundTarget target) {
        this.target = target == null ? UiBackgroundTarget.PLAN : target;
        UiBackgroundStore.instance().ensureLoaded();
        syncFromStore();
        open = true;
        renaming = statusError = false;
        renameBox = null;
        activeSlider = null;
        statusMessage = "";
        pushPreview();
    }

    public void close(boolean commitIfDirty) {
        if (!open) return;
        if (renaming) finishRename(commitIfDirty);
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (commitIfDirty) commitDirty(store);
        store.clearPreview();
        open = renaming = panning = false;
        activeSlider = null;
        renameBox = null;
    }

    private void syncFromStore() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        UiBackgroundTemplate current = store.savedActiveTemplate(target);
        if (current != null) {
            draft = current;
            draftEnabled = store.isSavedEnabled(target);
        } else {
            draft = UiBackgroundTemplate.createDefault("", bg("none"));
            draftEnabled = false;
        }
        dirty = false;
    }

    private void reloadFromStore() {
        syncFromStore();
        pushPreview();
    }

    private void commitDirty(UiBackgroundStore store) {
        if (dirty && !draft.id().isEmpty()) store.saveTemplate(draft);
    }

    private void pushPreview() {
        if (!open) return;
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (draft.id().isEmpty() && !draft.hasImage()) store.clearPreview();
        else store.setPreview(target, draft, draftEnabled);
    }

    private void layout(int viewportW, int viewportH) {
        viewWidth = viewportW;
        viewHeight = viewportH;
        int w = Math.min(viewportW - 8, Math.min(352, Math.max(252, viewportW * 42 / 100)));
        int h = Math.min(306, viewportH - 10);
        panel = new UiRect(viewportW - w - Math.min(12, (viewportW - w) / 2), (viewportH - h) / 2, w, h);
    }

    public void render(GuiGraphics g, Font font, int width, int height,
                       int mouseX, int mouseY, Runnable onBackToWheel) {
        if (!open) return;
        layout(width, height);
        hitLayer.clear();
        sliders.clear();

        boolean compact = panel.h() < 266;
        int rowH = compact ? 15 : 19, sliderStride = compact ? 15 : 20;
        List<UiBackgroundTemplate> all = UiBackgroundStore.instance().templates();

        g.pose().pushPose();
        g.pose().translate(0, 0, UiDepth.THEME);
        g.fill(0, 0, width, height, panning ? 0 : 0x2405080E);

        CraftingUiTheme theme = CraftingUiTheme.current();
        int panelBg = theme.isGlass()
                ? (theme.isLightGlass() ? 0xE6EEF5FA : 0xEB131B26)
                : PlanUiDraw.withAlpha(Color.PANEL.value(), 0xF4);
        PlanUiDraw.dropShadow(g, panel.x(), panel.y(), panel.w(), panel.h(), 3);
        PlanSurface.frame(g, panel.x(), panel.y(), panel.w(), panel.h(), panelBg, Color.BORDER.value());

        int x = panel.x() + PAD, w = panel.w() - PAD * 2, y = panel.y() + 7;

        // 标题栏
        UiRect closeBox = new UiRect(panel.right() - PAD - 16, y, 16, 16);
        UiRect backBox = new UiRect(closeBox.x() - 42, y, 38, 16);
        boolean hasBanner = target == UiBackgroundTarget.PLAN || target == UiBackgroundTarget.CONTROL_CENTER;
        if (hasBanner) {
            drawActionButton(g, font, new UiRect(backBox.x() - 54, y, 50, 16),
                    bg("banner"), false, true, mouseX, mouseY, () -> {
                        close(true);
                        showBanner.run();
                    });
        }
        String title = bg("editor.title_target", tr(target.translationKey()));
        g.drawString(font, UiDraw.ellipsize(font, title, Math.max(40, backBox.x() - x - (hasBanner ? 60 : 6))),
                x, y + 4, Color.TEXT.value(), false);
        drawActionButton(g, font, backBox, bg("back"), false, true, mouseX, mouseY, () -> {
            close(true);
            onBackToWheel.run();
        });
        drawActionButton(g, font, closeBox, "×", false, true, mouseX, mouseY, () -> close(true));
        y += 20;
        int rim = PlanSurface.frameInset();
        g.fill(panel.x() + rim, y, panel.right() - rim, y + 1, Color.BORDER.value());
        y += 5;

        // 启用开关与模板切换行
        boolean hasTpl = !draft.id().isEmpty();
        int toggleW = 48, navW = 16;
        drawActionButton(g, font, new UiRect(x, y, toggleW, rowH),
                bg(draftEnabled ? "state.on" : "state.off"), draftEnabled, hasTpl, mouseX, mouseY, this::toggleEnabled);

        int selX = x + toggleW + 4, selW = w - toggleW - 4;
        UiRect prevBox = new UiRect(selX, y, navW, rowH);
        UiRect nextBox = new UiRect(selX + selW - navW, y, navW, rowH);
        UiRect nameBox = new UiRect(prevBox.right() + 2, y, Math.max(20, selW - navW * 2 - 4), rowH);
        boolean canSwitch = !all.isEmpty() && (all.size() > 1 || !hasTpl);
        drawActionButton(g, font, prevBox, "‹", false, canSwitch, mouseX, mouseY, () -> cycleTemplate(-1));
        drawActionButton(g, font, nextBox, "›", false, canSwitch, mouseX, mouseY, () -> cycleTemplate(1));

        if (renaming && renameBox != null) {
            renameBox.setX(nameBox.x() + 2);
            renameBox.setY(nameBox.y() + Math.max(2, (rowH - 10) / 2));
            renameBox.setWidth(Math.max(12, nameBox.w() - 4));
            PlanUiDraw.well(g, nameBox.x(), nameBox.y(), nameBox.w(), nameBox.h());
            g.renderOutline(nameBox.x(), nameBox.y(), nameBox.w(), nameBox.h(), Color.ACCENT.value());
            if (renameBox instanceof PlanFlatEditBox) renameBox.setTextColor(Color.TEXT.value());
            renameBox.render(g, mouseX, mouseY, 0);
        } else {
            String label = !hasTpl ? bg(all.isEmpty() ? "none" : "unselected") : draft.name() + (dirty ? "*" : "");
            if (!all.isEmpty() && hasTpl) {
                int idx = indexOfTemplate(all, draft.id()) + 1;
                if (idx > 0) label = idx + "/" + all.size() + " " + label;
            }
            drawWellText(g, font, nameBox, label, Color.TEXT.value());
        }
        y += rowH + 4;

        // 模板操作行（新建 / 保存 / 另存为 / 改名 / 删除）
        int btnGap = 3, opW = (w - btnGap * 4) / 5;
        drawActionButton(g, font, new UiRect(x, y, opW, 15), bg("btn.new"), false, true, mouseX, mouseY, this::createNew);
        drawActionButton(g, font, new UiRect(x + opW + btnGap, y, opW, 15), bg("btn.save"), dirty && hasTpl, hasTpl, mouseX, mouseY, this::saveCurrent);
        drawActionButton(g, font, new UiRect(x + (opW + btnGap) * 2, y, opW, 15), bg("btn.save_as"), false, hasTpl, mouseX, mouseY, this::saveAsNew);
        drawActionButton(g, font, new UiRect(x + (opW + btnGap) * 3, y, opW, 15), bg(renaming ? "btn.ok" : "btn.rename"), renaming, hasTpl, mouseX, mouseY, this::toggleRename);
        drawActionButton(g, font, new UiRect(x + (opW + btnGap) * 4, y, w - (opW + btnGap) * 4, 15), bg("btn.delete"), false, hasTpl, mouseX, mouseY, this::deleteCurrent);
        y += 19;

        int galleryHeight = Math.min(43, panel.h() - (compact ? 217 : 246));
        if (galleryHeight >= 13) {
            drawGallery(g, x, y, w, galleryHeight, mouseX, mouseY);
            y += galleryHeight + 5;
        }

        // 图片选择行
        int folderW = 34, clearW = 32, pickW = 66, infoW = Math.max(40, w - pickW - folderW - clearW - 9);
        UiRect infoBox = new UiRect(x, y, infoW, rowH);
        drawWellText(g, font, infoBox, draft.hasImage() ? draft.imageFile() : bg("no_image"),
                draft.hasImage() ? Color.TEXT.value() : Color.MUTED.value());
        UiRect pickBox = new UiRect(infoBox.right() + 3, y, pickW, rowH);
        UiRect folderBox = new UiRect(pickBox.right() + 3, y, folderW, rowH);
        UiRect clearImgBox = new UiRect(folderBox.right() + 3, y, w - infoW - pickW - folderW - 9, rowH);
        boolean picking = NativeImagePicker.isPicking();
        drawActionButton(g, font, pickBox, bg(picking ? "picking" : "btn.pick"), false, !picking, mouseX, mouseY, this::pickImage);
        drawActionButton(g, font, folderBox, bg("btn.folder"), false, true, mouseX, mouseY, this::openImagesFolder);
        drawActionButton(g, font, clearImgBox, bg("btn.clear"), false, draft.hasImage(), mouseX, mouseY, this::clearImage);
        y += rowH + 4;

        // 范围与尺寸适配模式切换
        int halfW = (w - 6) / 2;
        drawActionButton(g, font, new UiRect(x, y, halfW, rowH), bg("scope_fmt", tr(draft.scope().translationKey())),
                false, true, mouseX, mouseY, () -> updateDraft(draft.withScope(draft.scope().next())));
        drawActionButton(g, font, new UiRect(x + halfW + 6, y, w - halfW - 6, rowH), bg("fit_fmt", tr(draft.fitMode().translationKey())),
                false, true, mouseX, mouseY, () -> updateDraft(draft.withFitMode(draft.fitMode().next())));
        y += rowH + 5;

        // 滑块区
        renderSlider(g, font, x, y, w, SliderId.SCALE, mouseX, mouseY);
        y += sliderStride;
        renderSlider(g, font, x, y, w, SliderId.OFFSET_X, mouseX, mouseY);
        y += sliderStride;
        renderSlider(g, font, x, y, w, SliderId.OFFSET_Y, mouseX, mouseY);
        y += sliderStride;
        renderSlider(g, font, x, y, w, SliderId.IMAGE_ALPHA, mouseX, mouseY);
        y += sliderStride;
        renderSlider(g, font, x, y, w, SliderId.SCRIM_ALPHA, mouseX, mouseY);

        // 底栏提示与重置位置
        int footerY = panel.bottom() - 21;
        UiRect resetBox = new UiRect(panel.right() - PAD - 60, footerY, 60, 15);
        drawActionButton(g, font, resetBox, bg("btn.reset"), false, true, mouseX, mouseY,
                () -> updateDraft(draft.withScale(1.0f).withOffsetX(0.0f).withOffsetY(0.0f)));
        UiRect undoBox = new UiRect(resetBox.x() - 45, footerY, 42, 15);
        drawActionButton(g, font, undoBox, bg("undo"), false, dirty, mouseX, mouseY, this::reloadFromStore);
        String footerText = statusMessage.isEmpty() ? bg("drop_hint") : statusMessage;
        g.drawString(font, UiDraw.ellipsize(font, footerText, undoBox.x() - x - 6),
                x, PlanUiDraw.textCenterY(font, footerY, 15),
                statusError ? Color.ERROR.value() : Color.MUTED.value(), false);

        g.pose().popPose();
    }

    private void drawWellText(GuiGraphics g, Font font, UiRect box, String text, int color) {
        PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), Color.SURFACE.value(), Color.BORDER.value());
        g.drawString(font, UiDraw.ellipsize(font, text, box.w() - 8),
                box.x() + 4, PlanUiDraw.textCenterY(font, box.y(), box.h()), color, false);
    }

    private void renderSlider(GuiGraphics g, Font font, int x, int y, int w, SliderId id, int mouseX, int mouseY) {
        float value = id.value(draft);
        String valueText = id.format(value);
        int valW = font.width(valueText);
        int labelW = Math.min(104, w * 36 / 100);
        g.drawString(font, UiDraw.ellipsize(font, bg(id.keySuffix), labelW - 4),
                x, y + 2, Color.MUTED.value(), false);
        g.drawString(font, valueText, x + w - valW, y + 2, Color.ACCENT.value(), false);

        UiRect track = new UiRect(x + labelW, y, w - labelW - 38, 13);
        sliders.add(new SliderHit(id, track));
        float ratio = (value - id.min) / (id.max - id.min);
        int knobX = track.x() + Math.round((track.w() - 8) * ratio);
        boolean hovered = activeSlider == id || track.contains(mouseX, mouseY);
        PlanSurface.button(g, track.x(), y + 5, track.w(), 3, Color.BORDER.value(), 0);
        PlanSurface.button(g, track.x(), y + 5, knobX - track.x() + 4, 3, Color.ACCENT.value(), 0);
        PlanSurface.button(g, knobX, y + 2, 8, 8, hovered ? Color.TEXT.value() : Color.ACCENT.value(), 0);
    }

    private void drawGallery(GuiGraphics g, int x, int y, int width, int h, int mx, int my) {
        int cell = (width + 4) / PRESETS.size();
        for (int i = 0; i < PRESETS.size(); i++) {
            ResourceLocation id = PRESETS.get(i);
            UiRect box = new UiRect(x + i * cell, y, cell - 4, h);
            boolean selected = draft.imageFile().equals(presetName(id));
            PlanSurface.button(g, box.x(), y, box.w(), h, Color.SURFACE.value(),
                    selected || box.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
            hitLayer.addClick(box, () -> selectPreset(id));
        }
        g.flush();
        for (int i = 0; i < PRESETS.size(); i++) {
            ResourceLocation id = PRESETS.get(i);
            int tw = i == 0 ? 816 : 384, th = i == 0 ? 176 : 216;
            int iw = cell - 8, ih = h - 4;
            float scale = Math.min((float) tw / iw, (float) th / ih);
            int sw = Math.round(iw * scale), sh = Math.round(ih * scale);
            g.blit(id, x + i * cell + 2, y + 2, iw, ih, (tw - sw) * .85f, (th - sh) * .5f, sw, sh, tw, th);
        }
    }

    private static String presetName(ResourceLocation id) {
        return "rsi_preset_" + id.getPath().substring(id.getPath().lastIndexOf('/') + 1);
    }

    private void selectPreset(ResourceLocation id) {
        Path images = UiBackgroundStore.instance().imagesDirectory();
        Path image = images.resolve(presetName(id));
        try {
            Files.createDirectories(images);
            if (!Files.exists(image)) {
                try (var input = Minecraft.getInstance().getResourceManager().open(id)) {
                    Files.copy(input, image);
                }
            }
            importAndApply(image);
        } catch (IOException e) {
            LOGGER.warn("Could not load background {}", id, e);
            setStatus(bg("status.unsupported"), true);
        }
    }

    private void drawActionButton(GuiGraphics g, Font font, UiRect box, String label,
                                  boolean selected, boolean enabled, int mouseX, int mouseY, Runnable click) {
        if (enabled) hitLayer.addClick(box, click);
        boolean hover = enabled && box.contains(mouseX, mouseY);
        int fill = !enabled ? Color.SURFACE.value()
                : selected ? Color.SELECTED.value()
                : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = enabled && (selected || hover) ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        int textColor = !enabled ? Color.DISABLED.value() : selected ? Color.ACCENT.value() : Color.TEXT.value();
        PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), fill, border);
        String fitted = UiDraw.ellipsize(font, label, Math.max(4, box.w() - 6));
        g.drawString(font, fitted, box.x() + (box.w() - font.width(fitted)) / 2,
                PlanUiDraw.textCenterY(font, box.y(), box.h()), textColor, false);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!open) return false;
        if (!panel.contains(mouseX, mouseY)) {
            if (button == 0 && draftEnabled && draft.hasImage()) {
                panning = true;
                moved = false;
                startX = mouseX;
                startY = mouseY;
                offsetX = draft.offsetX();
                offsetY = draft.offsetY();
            } else close(true);
            return true;
        }
        if (button != 0) return true;
        if (renaming && renameBox != null && renameBox.mouseClicked(mouseX, mouseY, button)) return true;
        for (int i = sliders.size() - 1; i >= 0; i--) {
            SliderHit hit = sliders.get(i);
            if (hit.track.contains(mouseX, mouseY)) {
                activeSlider = hit.id;
                applySlider(hit.id, hit.track, mouseX);
                return true;
            }
        }
        hitLayer.mouseClicked(mouseX, mouseY, button);
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (!open) return false;
        if (button == 0 && panning) {
            double dx = mouseX - startX, dy = mouseY - startY;
            if (Math.abs(dx) + Math.abs(dy) >= 2) moved = true;
            if (moved) updateDraft(draft.withOffsetX(offsetX + (float) (2 * dx / viewWidth))
                    .withOffsetY(offsetY + (float) (2 * dy / viewHeight)));
            return true;
        }
        if (button == 0 && activeSlider != null) {
            for (SliderHit hit : sliders) {
                if (hit.id == activeSlider) {
                    applySlider(hit.id, hit.track, mouseX);
                    return true;
                }
            }
        }
        return true;
    }

    public boolean mouseReleased(int button) {
        if (!open) return false;
        if (button == 0) {
            activeSlider = null;
            if (panning && !moved) close(true);
            panning = false;
        }
        return true;
    }

    public boolean mouseScrolled(double delta) {
        if (!open) return false;
        if (delta != 0 && draftEnabled && draft.hasImage() && !renaming)
            updateDraft(draft.withScale(draft.scale() + .05f * (float) Math.signum(delta)));
        return true;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!open) return false;
        if (renaming && renameBox != null) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) finishRename(true);
            else if (keyCode == GLFW.GLFW_KEY_ESCAPE) finishRename(false);
            else renameBox.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) close(false);
        else if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) saveCurrent();
        return true;
    }

    public boolean charTyped(char character, int modifiers) {
        if (!open) return false;
        if (renaming && renameBox != null) renameBox.charTyped(character, modifiers);
        return true;
    }

    public boolean handleFilesDrop(List<Path> paths) {
        if (!open || paths == null || paths.isEmpty()) return false;
        for (Path path : paths) {
            String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
                importAndApply(path);
                return true;
            }
        }
        setStatus(bg("status.unsupported"), true);
        return true;
    }

    private void applySlider(SliderId id, UiRect track, double mouseX) {
        float t = (float) Math.max(0.0, Math.min(1.0, (mouseX - track.x()) / Math.max(1, track.w())));
        float raw = id.min + t * (id.max - id.min);
        updateDraft(id.apply(draft, Math.round(raw * id.steps) / id.steps));
    }

    private void updateDraft(UiBackgroundTemplate next) {
        if (draft.id().isEmpty()) {
            UiBackgroundTemplate created = UiBackgroundStore.instance().createTemplate(target, null);
            next = new UiBackgroundTemplate(
                    created.id(), created.name(), next.imageFile(), next.scope(), next.fitMode(),
                    next.scale(), next.offsetX(), next.offsetY(), next.imageAlpha(), next.scrimAlpha());
            draftEnabled = true;
        }
        draft = next;
        dirty = true;
        pushPreview();
    }

    private void toggleEnabled() {
        if (draft.id().isEmpty()) return;
        draftEnabled = !draftEnabled;
        UiBackgroundStore.instance().setEnabled(target, draftEnabled);
        pushPreview();
    }

    private void cycleTemplate(int step) {
        UiBackgroundStore store = UiBackgroundStore.instance();
        commitDirty(store);
        List<UiBackgroundTemplate> all = store.templates();
        if (all.isEmpty()) return;
        int idx = draft.id().isEmpty() ? (step > 0 ? -1 : 0) : indexOfTemplate(all, draft.id());
        store.selectTemplate(target, all.get(Math.floorMod(idx + step, all.size())).id());
        reloadFromStore();
    }

    private void createNew() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        commitDirty(store);
        store.createTemplate(target, null);
        reloadFromStore();
        setStatus(bg("status.created", draft.name()), false);
    }

    private void saveCurrent() {
        if (draft.id().isEmpty()) return;
        UiBackgroundStore store = UiBackgroundStore.instance();
        store.saveTemplate(draft);
        store.setEnabled(target, draftEnabled);
        dirty = false;
        pushPreview();
        setStatus(bg("status.saved", draft.name()), false);
    }

    private void saveAsNew() {
        if (draft.id().isEmpty()) return;
        UiBackgroundStore.instance().saveAsTemplate(target, draft, null);
        reloadFromStore();
        setStatus(bg("status.saved", draft.name()), false);
    }

    private void toggleRename() {
        if (draft.id().isEmpty()) return;
        if (renaming) { finishRename(true); return; }
        renaming = true;
        Font font = Minecraft.getInstance().font;
        renameBox = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC
                ? new PlanFlatEditBox(font, 0, 0, 100, 12, Component.empty())
                : new EditBox(font, 0, 0, 100, 12, Component.empty());
        renameBox.setBordered(false);
        renameBox.setMaxLength(32);
        renameBox.setValue(draft.name());
        renameBox.setFocused(true);
    }

    private void finishRename(boolean commit) {
        if (!renaming) return;
        if (commit && renameBox != null && !renameBox.getValue().isBlank()) {
            draft = draft.withName(renameBox.getValue());
            UiBackgroundStore.instance().saveTemplate(draft);
            dirty = false;
            pushPreview();
        }
        renaming = false;
        renameBox = null;
    }

    private void deleteCurrent() {
        if (draft.id().isEmpty()) return;
        String deletedName = draft.name();
        UiBackgroundStore.instance().deleteTemplate(draft.id());
        reloadFromStore();
        setStatus(bg("status.deleted", deletedName), false);
    }

    private void pickImage() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        NativeImagePicker.openAsync(bg("picker.title"), store.imagesDirectory(), selected -> {
            if (open && selected != null) importAndApply(selected);
        });
    }

    private void importAndApply(Path source) {
        UiBackgroundStore store = UiBackgroundStore.instance();
        try {
            String fileName = store.importImage(source);
            if (fileName == null) return;
            draft = draft.id().isEmpty()
                    ? store.createTemplate(target, fileName.replaceFirst("\\.[^.]+$", "")).withImageFile(fileName)
                    : draft.withImageFile(fileName);
            draftEnabled = true;
            store.saveTemplate(draft);
            store.setEnabled(target, true);
            dirty = false;
            pushPreview();
            setStatus(bg("status.imported", fileName), false);
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 导入背景图片失败: {}", source, failure);
            setStatus(failure.getMessage() == null ? "导入失败" : failure.getMessage(), true);
        }
    }

    private void openImagesFolder() {
        Util.getPlatform().openFile(UiBackgroundStore.instance().imagesDirectory().toFile());
    }

    private void clearImage() {
        if (draft.id().isEmpty()) return;
        draft = draft.withImageFile("");
        UiBackgroundStore.instance().saveTemplate(draft);
        dirty = false;
        pushPreview();
    }

    private void setStatus(String message, boolean error) {
        statusMessage = message;
        statusError = error;
    }

    private static int indexOfTemplate(List<UiBackgroundTemplate> list, String id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) return i;
        }
        return 0;
    }

    private static String tr(String key, Object... args) { return Component.translatable(key, args).getString(); }
    private static String bg(String suffix, Object... args) { return tr("rsi.bg." + suffix, args); }
}
