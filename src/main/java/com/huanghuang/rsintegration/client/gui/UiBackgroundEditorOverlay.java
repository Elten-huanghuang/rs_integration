package com.huanghuang.rsintegration.client.gui;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.feature.uibackground.client.NativeImagePicker;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;

import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 从配色轮盘底部进入的二级自定义背景与多模板编辑浮层，按当前界面独立启用和选模板，支持实时预览与原生选图。
 */
public final class UiBackgroundEditorOverlay {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int PAD = 10;

    private record Box(int x, int y, int w, int h) {
        public boolean contains(double mx, double my) {            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record Action(Box box, Runnable click) {}

    private enum SliderId {
        SCALE("rsi.bg.slider.scale", UiBackgroundTemplate.MIN_SCALE, UiBackgroundTemplate.MAX_SCALE),
        OFFSET_X("rsi.bg.slider.offset_x_short", -1.0f, 1.0f),
        OFFSET_Y("rsi.bg.slider.offset_y_short", -1.0f, 1.0f),
        IMAGE_ALPHA("rsi.bg.slider.image_alpha", 0.0f, 1.0f),
        SCRIM_ALPHA("rsi.bg.slider.scrim_alpha", 0.0f, 0.90f);

        public final String labelKey;        public final float min;        public final float max;
        SliderId(String labelKey, float min, float max) {
            this.labelKey = labelKey;
            this.min = min;
            this.max = max;
        }
    }

    private record SliderHit(SliderId id, Box track) {}

    private final List<Action> actions = new ArrayList<>();
    private final List<SliderHit> sliders = new ArrayList<>();

    private boolean open;
    private UiBackgroundTarget target = UiBackgroundTarget.PLAN;
    private UiBackgroundTemplate draft = UiBackgroundTemplate.createDefault("", "默认模板");
    private boolean draftEnabled;
    private boolean dirty;
    private boolean renaming;
    @Nullable private EditBox renameBox;
    @Nullable private SliderId activeSlider;
    private String statusMessage = "";
    private boolean statusError;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    public boolean isOpen() {
        return open;
    }

    public void open(UiBackgroundTarget target) {
        this.target = target == null ? UiBackgroundTarget.PLAN : target;
        UiBackgroundStore store = UiBackgroundStore.instance();
        store.ensureLoaded();
        syncFromStore();
        open = true;
        renaming = false;
        renameBox = null;
        activeSlider = null;
        statusMessage = "";
        statusError = false;
        pushPreview();
    }

    public void close(boolean commitIfDirty) {
        if (!open) return;
        if (renaming) {
            finishRename(commitIfDirty);
        }
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (commitIfDirty && dirty && !draft.id().isEmpty()) {
            store.saveTemplate(draft);
        }
        store.clearPreview();
        open = false;
        activeSlider = null;
        renaming = false;
        renameBox = null;
    }

    private void syncFromStore() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        UiBackgroundTemplate current = store.savedActiveTemplate(target);
        if (current != null) {
            draft = current;
            draftEnabled = store.isSavedEnabled(target);
        } else {
            draft = UiBackgroundTemplate.createDefault("", Component.translatable("rsi.bg.none").getString());
            draftEnabled = false;
        }
        dirty = false;
    }

    private void pushPreview() {
        if (!open) return;
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (draft.id().isEmpty() && !draft.hasImage()) {
            store.clearPreview();
        } else {
            store.setPreview(target, draft, draftEnabled);
        }
    }

    private void layout(int viewportW, int viewportH) {
        panelW = Math.min(308, Math.max(230, viewportW - 16));
        panelH = Math.min(254, Math.max(216, viewportH - 16));
        panelX = viewportW >= 580 ? Math.max(8, viewportW - panelW - 14) : (viewportW - panelW) / 2;
        panelY = Math.max(8, (viewportH - panelH) / 2);
    }

    public void render(GuiGraphics g, Font font, int width, int height,
                       int mouseX, int mouseY, Runnable onBackToWheel) {
        if (!open) return;
        layout(width, height);
        actions.clear();
        sliders.clear();

        boolean compact = panelH < 242;
        int rowH = compact ? 16 : 18;
        int sliderStride = compact ? 19 : 22;

        UiBackgroundStore store = UiBackgroundStore.instance();
        List<UiBackgroundTemplate> all = store.templates();

        g.pose().pushPose();
        g.pose().translate(0, 0, 1000);

        g.fill(0, 0, width, height, 0x3805080E);

        int panelBg = CraftingUiTheme.current().isGlass()
                ? (CraftingUiTheme.current().isLightGlass() ? 0xE6EEF5FA : 0xEB131B26)
                : PlanUiDraw.withAlpha(Color.PANEL.value(), 0xF4);
        int border = Color.ACTIVE_BORDER.value();
        PlanUiDraw.dropShadow(g, panelX, panelY, panelW, panelH, 3);
        PlanUiDraw.framed(g, panelX, panelY, panelW, panelH, 2, panelBg, border);

        int x = panelX + PAD;
        int w = panelW - PAD * 2;
        int y = panelY + 7;

        // ── 标题栏（明确标出当前正在配置哪个界面）────────────────────────────
        Box closeBox = new Box(panelX + panelW - PAD - 16, y, 16, 16);
        Box backBox = new Box(closeBox.x - 42, y, 38, 16);
        String title = Component.translatable("rsi.bg.editor.title_target",
                Component.translatable(target.translationKey()).getString()).getString();
        g.drawString(font, CraftingUiStyle.fit(font, title, Math.max(40, backBox.x - x - 6)),
                x, y + 4, Color.TEXT.value(), false);
        drawActionButton(g, font, backBox, Component.translatable("rsi.bg.back").getString(),
                false, true, mouseX, mouseY, () -> {
                    close(true);
                    onBackToWheel.run();
                });
        drawActionButton(g, font, closeBox, "×", false, true, mouseX, mouseY, () -> close(true));
        y += 20;
        g.fill(panelX + 1, y, panelX + panelW - 1, y + 1, Color.BORDER.value());
        y += 5;

        // ── 当前界面的启用开关与模板切换行 ────────────────────────────────────
        int toggleW = 48;
        int navW = 16;
        Box toggleBox = new Box(x, y, toggleW, rowH);
        String toggleText = Component.translatable(draftEnabled ? "rsi.bg.state.on" : "rsi.bg.state.off").getString();
        drawActionButton(g, font, toggleBox, toggleText, draftEnabled, !draft.id().isEmpty(),
                mouseX, mouseY, this::toggleEnabled);

        int selectorX = x + toggleW + 4;
        int selectorW = w - toggleW - 4;
        Box prevBox = new Box(selectorX, y, navW, rowH);
        Box nextBox = new Box(selectorX + selectorW - navW, y, navW, rowH);
        Box nameBox = new Box(prevBox.x + navW + 2, y, Math.max(20, selectorW - navW * 2 - 4), rowH);
        boolean canSwitch = !all.isEmpty() && (all.size() > 1 || draft.id().isEmpty());
        drawActionButton(g, font, prevBox, "‹", false, canSwitch, mouseX, mouseY, () -> cycleTemplate(-1));
        drawActionButton(g, font, nextBox, "›", false, canSwitch, mouseX, mouseY, () -> cycleTemplate(1));

        if (renaming && renameBox != null) {
            renameBox.setX(nameBox.x + 2);
            renameBox.setY(nameBox.y + Math.max(2, (rowH - 10) / 2));
            renameBox.setWidth(Math.max(12, nameBox.w - 4));
            PlanUiDraw.well(g, nameBox.x, nameBox.y, nameBox.w, nameBox.h);
            g.renderOutline(nameBox.x, nameBox.y, nameBox.w, nameBox.h, Color.ACCENT.value());
            renameBox.render(g, mouseX, mouseY, 0);
        } else {
            PlanUiDraw.well(g, nameBox.x, nameBox.y, nameBox.w, nameBox.h);
            String label = draft.id().isEmpty()
                    ? Component.translatable(all.isEmpty() ? "rsi.bg.none" : "rsi.bg.unselected").getString()
                    : draft.name() + (dirty ? "*" : "");
            if (!all.isEmpty() && !draft.id().isEmpty()) {
                int idx = indexOfTemplate(all, draft.id()) + 1;
                if (idx > 0) label = idx + "/" + all.size() + " " + label;
            }
            String fitted = CraftingUiStyle.fit(font, label, nameBox.w - 8);
            g.drawString(font, fitted, nameBox.x + 4, PlanUiDraw.textCenterY(font, nameBox.y, nameBox.h),
                    Color.TEXT.value(), false);
        }
        y += rowH + 4;

        // ── 模板操作行（新建 / 保存 / 另存为 / 改名 / 删除）──────────────────
        int btnGap = 3;
        int opW = (w - btnGap * 4) / 5;
        boolean hasTpl = !draft.id().isEmpty();
        drawActionButton(g, font, new Box(x, y, opW, 15),
                Component.translatable("rsi.bg.btn.new").getString(), false, true, mouseX, mouseY, this::createNew);
        drawActionButton(g, font, new Box(x + (opW + btnGap), y, opW, 15),
                Component.translatable("rsi.bg.btn.save").getString(), dirty && hasTpl, hasTpl, mouseX, mouseY, this::saveCurrent);
        drawActionButton(g, font, new Box(x + (opW + btnGap) * 2, y, opW, 15),
                Component.translatable("rsi.bg.btn.save_as").getString(), false, hasTpl, mouseX, mouseY, this::saveAsNew);
        drawActionButton(g, font, new Box(x + (opW + btnGap) * 3, y, opW, 15),
                Component.translatable(renaming ? "rsi.bg.btn.ok" : "rsi.bg.btn.rename").getString(),
                renaming, hasTpl, mouseX, mouseY, this::toggleRename);
        drawActionButton(g, font, new Box(x + (opW + btnGap) * 4, y, w - (opW + btnGap) * 4, 15),
                Component.translatable("rsi.bg.btn.delete").getString(), false, hasTpl, mouseX, mouseY, this::deleteCurrent);
        y += 19;

        // ── 图片选择行 ────────────────────────────────────────────────────────
        int folderW = 34;
        int clearW = 32;
        int pickW = 66;
        int infoW = Math.max(40, w - pickW - folderW - clearW - 9);
        Box infoBox = new Box(x, y, infoW, rowH);
        PlanUiDraw.well(g, infoBox.x, infoBox.y, infoBox.w, infoBox.h);
        String imgLabel = draft.hasImage()
                ? draft.imageFile()
                : Component.translatable("rsi.bg.no_image").getString();
        g.drawString(font, CraftingUiStyle.fit(font, imgLabel, infoBox.w - 8),
                infoBox.x + 4, PlanUiDraw.textCenterY(font, infoBox.y, infoBox.h),
                draft.hasImage() ? Color.TEXT.value() : Color.MUTED.value(), false);

        Box pickBox = new Box(infoBox.x + infoW + 3, y, pickW, rowH);
        Box folderBox = new Box(pickBox.x + pickW + 3, y, folderW, rowH);
        Box clearImgBox = new Box(folderBox.x + folderW + 3, y, w - infoW - pickW - folderW - 9, rowH);
        String pickLabel = NativeImagePicker.isPicking()
                ? Component.translatable("rsi.bg.picking").getString()
                : Component.translatable("rsi.bg.btn.pick").getString();
        drawActionButton(g, font, pickBox, pickLabel, false, !NativeImagePicker.isPicking(), mouseX, mouseY, this::pickImage);
        drawActionButton(g, font, folderBox, Component.translatable("rsi.bg.btn.folder").getString(),
                false, true, mouseX, mouseY, this::openImagesFolder);
        drawActionButton(g, font, clearImgBox, Component.translatable("rsi.bg.btn.clear").getString(),
                false, draft.hasImage(), mouseX, mouseY, this::clearImage);
        y += rowH + 4;

        // ── 范围与尺寸适配模式切换 ────────────────────────────────────────────
        int halfW = (w - 6) / 2;
        String scopeLabel = Component.translatable("rsi.bg.scope_fmt",
                Component.translatable(draft.scope().translationKey()).getString()).getString();
        String fitLabel = Component.translatable("rsi.bg.fit_fmt",
                Component.translatable(draft.fitMode().translationKey()).getString()).getString();
        drawActionButton(g, font, new Box(x, y, halfW, rowH), scopeLabel,
                false, true, mouseX, mouseY, () -> updateDraft(draft.withScope(draft.scope().next())));
        drawActionButton(g, font, new Box(x + halfW + 6, y, w - halfW - 6, rowH), fitLabel,
                false, true, mouseX, mouseY, () -> updateDraft(draft.withFitMode(draft.fitMode().next())));
        y += rowH + 5;

        // ── 滑块区（X/Y 偏移并排，确保高 GUI 缩放下不越界）─────────────────────
        renderSlider(g, font, x, y, w, SliderId.SCALE, draft.scale(),
                Math.round(draft.scale() * 100) + "%", mouseX, mouseY);
        y += sliderStride;

        renderSlider(g, font, x, y, halfW, SliderId.OFFSET_X, draft.offsetX(),
                formatSignedPercent(draft.offsetX()), mouseX, mouseY);
        renderSlider(g, font, x + halfW + 6, y, w - halfW - 6, SliderId.OFFSET_Y, draft.offsetY(),
                formatSignedPercent(draft.offsetY()), mouseX, mouseY);
        y += sliderStride;

        renderSlider(g, font, x, y, w, SliderId.IMAGE_ALPHA, draft.imageAlpha(),
                Math.round(draft.imageAlpha() * 100) + "%", mouseX, mouseY);
        y += sliderStride;

        renderSlider(g, font, x, y, w, SliderId.SCRIM_ALPHA, draft.scrimAlpha(),
                Math.round(draft.scrimAlpha() * 100) + "%", mouseX, mouseY);

        // ── 底栏提示与重置位置 ────────────────────────────────────────────────
        int footerY = panelY + panelH - 21;
        Box resetBox = new Box(panelX + panelW - PAD - 60, footerY, 60, 15);
        drawActionButton(g, font, resetBox, Component.translatable("rsi.bg.btn.reset").getString(),
                false, true, mouseX, mouseY, () -> updateDraft(draft.withScale(1.0f).withOffsetX(0.0f).withOffsetY(0.0f)));
        String footerText = statusMessage.isEmpty()
                ? Component.translatable("rsi.bg.drop_hint").getString()
                : statusMessage;
        int footerColor = statusError ? Color.ERROR.value() : Color.MUTED.value();
        g.drawString(font, CraftingUiStyle.fit(font, footerText, resetBox.x - x - 6),
                x, PlanUiDraw.textCenterY(font, footerY, 15), footerColor, false);

        g.pose().popPose();
    }

    private void renderSlider(GuiGraphics g, Font font, int x, int y, int w,
                              SliderId id, float value, String valueText, int mouseX, int mouseY) {
        String label = Component.translatable(id.labelKey).getString();
        int valW = font.width(valueText);
        g.drawString(font, CraftingUiStyle.fit(font, label, Math.max(16, w - valW - 4)),
                x, y, Color.MUTED.value(), false);
        g.drawString(font, valueText, x + w - valW, y, Color.TEXT.value(), false);

        int trackY = y + 10;
        int trackH = 7;
        Box track = new Box(x, trackY, w, trackH);
        sliders.add(new SliderHit(id, track));

        PlanUiDraw.well(g, track.x, track.y + 2, track.w, 3);
        float ratio = (value - id.min) / (id.max - id.min);
        int clampedRatioW = Math.max(0, Math.min(track.w - 2, Math.round((track.w - 2) * ratio)));
        g.fill(track.x + 1, track.y + 3, track.x + 1 + clampedRatioW, track.y + 4, Color.ACCENT.value());

        int knobX = track.x + Math.max(0, Math.min(track.w - 6, Math.round((track.w - 6) * ratio)));
        boolean hovered = activeSlider == id || track.contains(mouseX, mouseY);
        PlanUiDraw.bevelButton(g, knobX, track.y, 6, track.h,
                hovered ? Color.ACCENT.value() : Color.SURFACE.value(),
                hovered ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), activeSlider == id);
    }

    private void drawActionButton(GuiGraphics g, Font font, Box box, String label,
                                  boolean selected, boolean enabled,
                                  int mouseX, int mouseY, Runnable click) {
        if (enabled) {
            actions.add(new Action(box, click));
        }
        boolean hover = enabled && box.contains(mouseX, mouseY);
        int fill = !enabled ? Color.SURFACE.value()
                : selected ? Color.SELECTED.value()
                : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = !enabled ? Color.BORDER.value()
                : (selected || hover) ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        int textColor = !enabled ? Color.DISABLED.value()
                : selected ? Color.ACCENT.value() : Color.TEXT.value();
        PlanUiDraw.bevelButton(g, box.x, box.y, box.w, box.h, fill, border, selected);
        String fitted = CraftingUiStyle.fit(font, label, Math.max(4, box.w - 6));
        g.drawString(font, fitted, box.x + (box.w - font.width(fitted)) / 2,
                PlanUiDraw.textCenterY(font, box.y, box.h), textColor, false);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!open) return false;
        if (button != 0) {
            if (mouseX < panelX || mouseX >= panelX + panelW || mouseY < panelY || mouseY >= panelY + panelH) {
                close(true);
            }
            return true;
        }
        if (mouseX < panelX || mouseX >= panelX + panelW || mouseY < panelY || mouseY >= panelY + panelH) {
            close(true);
            return true;
        }
        if (renaming && renameBox != null && renameBox.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        for (int i = sliders.size() - 1; i >= 0; i--) {
            SliderHit hit = sliders.get(i);
            if (hit.track.contains(mouseX, mouseY)) {
                activeSlider = hit.id;
                applySlider(hit.id, hit.track, mouseX);
                return true;
            }
        }
        for (int i = actions.size() - 1; i >= 0; i--) {
            Action action = actions.get(i);
            if (action.box.contains(mouseX, mouseY)) {
                action.click.run();
                return true;
            }
        }
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (!open) return false;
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
        if (button == 0) activeSlider = null;
        return true;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!open) return false;
        if (renaming && renameBox != null) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                finishRename(true);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                finishRename(false);
                return true;
            }
            renameBox.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close(true);
            return true;
        }
        return true;
    }

    public boolean charTyped(char character, int modifiers) {
        if (!open) return false;
        if (renaming && renameBox != null) {
            renameBox.charTyped(character, modifiers);
        }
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
        setStatus(Component.translatable("rsi.bg.status.unsupported").getString(), true);
        return true;
    }

    private void applySlider(SliderId id, Box track, double mouseX) {
        float t = (float) Math.max(0.0, Math.min(1.0, (mouseX - track.x) / Math.max(1, track.w)));
        float raw = id.min + t * (id.max - id.min);
        UiBackgroundTemplate next = switch (id) {
            case SCALE -> draft.withScale(Math.round(raw * 20.0f) / 20.0f);
            case OFFSET_X -> draft.withOffsetX(Math.round(raw * 50.0f) / 50.0f);
            case OFFSET_Y -> draft.withOffsetY(Math.round(raw * 50.0f) / 50.0f);
            case IMAGE_ALPHA -> draft.withImageAlpha(Math.round(raw * 50.0f) / 50.0f);
            case SCRIM_ALPHA -> draft.withScrimAlpha(Math.round(raw * 50.0f) / 50.0f);
        };
        updateDraft(next);
    }

    private void updateDraft(UiBackgroundTemplate next) {
        ensureTemplateExists();
        draft = next;
        dirty = true;
        pushPreview();
    }

    private void ensureTemplateExists() {
        if (!draft.id().isEmpty()) return;
        UiBackgroundTemplate created = UiBackgroundStore.instance().createTemplate(target, null);
        draft = new UiBackgroundTemplate(
                created.id(), created.name(), draft.imageFile(), draft.scope(), draft.fitMode(),
                draft.scale(), draft.offsetX(), draft.offsetY(), draft.imageAlpha(), draft.scrimAlpha());
        draftEnabled = true;
    }

    private void toggleEnabled() {
        if (draft.id().isEmpty()) return;
        draftEnabled = !draftEnabled;
        UiBackgroundStore.instance().setEnabled(target, draftEnabled);
        pushPreview();
    }

    private void cycleTemplate(int step) {
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (dirty && !draft.id().isEmpty()) {
            store.saveTemplate(draft);
        }
        List<UiBackgroundTemplate> all = store.templates();
        if (all.isEmpty()) return;
        int idx = draft.id().isEmpty() ? (step > 0 ? -1 : 0) : indexOfTemplate(all, draft.id());
        int nextIdx = Math.floorMod(idx + step, all.size());
        store.selectTemplate(target, all.get(nextIdx).id());
        syncFromStore();
        pushPreview();
    }

    private void createNew() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (dirty && !draft.id().isEmpty()) {
            store.saveTemplate(draft);
        }
        store.createTemplate(target, null);
        syncFromStore();
        pushPreview();
        setStatus(Component.translatable("rsi.bg.status.created", draft.name()).getString(), false);
    }

    private void saveCurrent() {
        if (draft.id().isEmpty()) return;
        UiBackgroundStore.instance().saveTemplate(draft);
        UiBackgroundStore.instance().setEnabled(target, draftEnabled);
        dirty = false;
        pushPreview();
        setStatus(Component.translatable("rsi.bg.status.saved", draft.name()).getString(), false);
    }

    private void saveAsNew() {
        if (draft.id().isEmpty()) return;
        UiBackgroundStore.instance().saveAsTemplate(target, draft, null);
        syncFromStore();
        pushPreview();
        setStatus(Component.translatable("rsi.bg.status.saved", draft.name()).getString(), false);
    }

    private void toggleRename() {
        if (draft.id().isEmpty()) return;
        if (renaming) {
            finishRename(true);
            return;
        }
        renaming = true;
        Minecraft mc = Minecraft.getInstance();
        renameBox = new EditBox(mc.font, 0, 0, 100, 12, Component.empty());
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
        syncFromStore();
        pushPreview();
        setStatus(Component.translatable("rsi.bg.status.deleted", deletedName).getString(), false);
    }

    private void pickImage() {
        UiBackgroundStore store = UiBackgroundStore.instance();
        String title = Component.translatable("rsi.bg.picker.title").getString();
        NativeImagePicker.openAsync(title, store.imagesDirectory(), selected -> {
            if (selected == null) return;
            importAndApply(selected);
        });
    }

    private void importAndApply(Path source) {
        UiBackgroundStore store = UiBackgroundStore.instance();
        try {
            String fileName = store.importImage(source);
            if (fileName == null) return;
            boolean wasEmpty = draft.id().isEmpty();
            if (wasEmpty) {
                String stem = fileName.replaceFirst("\\.[^.]+$", "");
                UiBackgroundTemplate created = store.createTemplate(target, stem);
                draft = created.withImageFile(fileName);
            } else {
                draft = draft.withImageFile(fileName);
            }
            draftEnabled = true;
            store.saveTemplate(draft);
            store.setEnabled(target, true);
            dirty = false;
            pushPreview();
            setStatus(Component.translatable("rsi.bg.status.imported", fileName).getString(), false);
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

    private static String formatSignedPercent(float normalized) {
        int pct = Math.round(normalized * 100.0f);
        return pct > 0 ? "+" + pct + "%" : pct + "%";
    }
}
