package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 像素调色盘；直接换色不重建界面，保留搜索、缩放、材料选择与监控滚动位置。 */
public final class CraftingThemeButton extends Button {
    public static final int SIZE = 18;
    private static final String[] ICON = {
            "   #####   ", " ######### ", "###########", "###########",
            "###########", "########## ", "########   ", " #######   ", "  #####    "
    };
    private final CraftingUiTheme.Scope scope;
    private final UiBackgroundTarget backgroundTarget;
    private final CraftingThemeWheel wheel = new CraftingThemeWheel();
    private final UiBackgroundEditorOverlay backgroundEditor = new UiBackgroundEditorOverlay();
    private final BannerEditor bannerEditor = new BannerEditor();
    private CustomPaletteEditor editor;
    private boolean open;

    private void editPalette() {
        editor = new CustomPaletteEditor();
        open = false;
    }

    private void finishEdit() {
        if (!editor.closed()) return;
        editor = null;
        lastTheme = null;
        updateState();
    }
    private int viewportWidth = 320;
    private int viewportHeight = 180;
    private int highlighted;
    private int lastMouseX = Integer.MIN_VALUE, lastMouseY = Integer.MIN_VALUE;
    private CraftingUiTheme lastTheme;
    private boolean lastMoonlight;
    private boolean lastOverlayOpen;
    private boolean saveFailed;
    private List<Component> tooltipLines = List.of();

    public CraftingThemeButton(int x, int y, boolean tree) {
        this(x, y, tree ? CraftingUiTheme.Scope.TREE : CraftingUiTheme.Scope.MONITOR,
                tree ? UiBackgroundTarget.PLAN : UiBackgroundTarget.CONTROL_CENTER);
    }

    public CraftingThemeButton(int x, int y, UiBackgroundTarget backgroundTarget) {
        this(x, y, scopeFor(backgroundTarget), backgroundTarget);
    }

    static CraftingUiTheme.Scope scopeFor(UiBackgroundTarget target) {
        return switch (target) {
            case PLAN -> CraftingUiTheme.Scope.TREE;
            case CONTROL_CENTER -> CraftingUiTheme.Scope.MONITOR;
            case APOTH_SPAWNER -> CraftingUiTheme.Scope.APOTH_SPAWNER;
            case AETHERWORKS_ANVIL -> CraftingUiTheme.Scope.AETHERWORKS_ANVIL;
            case AUTO_EAT -> CraftingUiTheme.Scope.AUTO_EAT;
        };
    }

    private CraftingThemeButton(int x, int y, CraftingUiTheme.Scope scope, UiBackgroundTarget backgroundTarget) {
        super(x, y, SIZE, SIZE, Component.empty(), button -> ((CraftingThemeButton) button).toggleWheel(), DEFAULT_NARRATION);
        this.scope = scope;
        this.backgroundTarget = backgroundTarget;
        backgroundEditor.showBanner = this::openBanner;
        updateState();
    }

    public static Component themeName(CraftingUiTheme theme) {
        return CraftingThemeWheel.themeName(theme);
    }

    private void toggleWheel() {
        if (!RSIntegrationConfig.CLIENT_SPEC.isLoaded()) return;
        open = !open;
        highlighted = CraftingThemeWheel.indexOf(CraftingUiTheme.current(scope));
        wheel.setMoonlightFocused(isMoonlight());
        lastMouseX = lastMouseY = Integer.MIN_VALUE;
        saveFailed = false;
        lastTheme = null;
        updateState();
    }

    public boolean isWheelOpen() { return editor != null || open || backgroundEditor.isOpen() || bannerEditor.open(); }

    public void openBanner() {
        open = false;
        bannerEditor.show(backgroundTarget);
        updateState();
    }

    /** 兼容旧版监控界面的调用。 */
    public void enableCenterPalette() {
        updateState();
    }

    public void closeOverlay() {
        if (!isWheelOpen()) return;
        if (editor != null) { editor.cancel(); editor = null; }
        bannerEditor.close();
        backgroundEditor.close(true);
        open = false;
        lastTheme = null;
        updateState();
    }

    public void setWheelViewport(int width, int height) {
        viewportWidth = width;
        viewportHeight = height;
        wheel.resize(width, height);
    }

    private boolean supportsMoonlight() {
        return true;
    }

    private boolean isMoonlight() {
        return supportsMoonlight() && PlanUiConfig.usesMoonlight(scope);
    }

    private void chooseMoonlight() {
        if (supportsMoonlight()) choose(() -> PlanUiConfig.selectMoonlightFor(scope));
    }

    private void choose(CraftingUiTheme theme) {
        choose(() -> supportsMoonlight() ? PlanUiConfig.selectThemeFor(scope, theme)
                : CraftingUiTheme.select(scope, theme));
    }

    private void choose(BooleanSupplier apply) {
        try {
            if (!apply.getAsBoolean()) {
                saveFailed = true;
                return;
            }
            saveFailed = false;
            open = false;
        } catch (RuntimeException failure) {
            saveFailed = true;
            LogUtils.getLogger().warn("[RSI] 主题保存失败，已恢复原配色", failure);
        }
        lastTheme = null;
        updateState();
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (editor != null) { editor.click(mouseX, mouseY, button); finishEdit(); return true; }
        if (bannerEditor.open()) return bannerEditor.click(mouseX, mouseY, button);
        if (backgroundEditor.isOpen()) {
            return backgroundEditor.mouseClicked(mouseX, mouseY, button);
        }
        if (!open) return super.mouseClicked(mouseX, mouseY, button);
        if (button == 0 && wheel.layout().editButton(viewportWidth, viewportHeight).contains(mouseX, mouseY)) {
            editPalette();
            return true;
        }
        if (button == 0 && supportsMoonlight()
                && wheel.layout().moonlightButton(viewportWidth, viewportHeight).contains(mouseX, mouseY)) {
            chooseMoonlight();
            return true;
        }
        if (button == 0 && wheel.layout().backgroundButton(viewportWidth, viewportHeight, supportsMoonlight()).contains(mouseX, mouseY)) {
            open = false;
            lastTheme = null;
            backgroundEditor.open(backgroundTarget);
            updateState();
            return true;
        }
        int requestedPage = wheel.layout().pageAt(mouseX, mouseY);
        if (button == 0 && requestedPage >= 0) {
            showPage(requestedPage);
            return true;
        }
        int pageStep = wheel.layout().pageStepAt(mouseX, mouseY);
        if (button == 0 && pageStep != 0) {
            int page = Math.floorMod(highlighted / CraftingThemeWheel.PAGE_SIZE + pageStep, CraftingThemeWheel.PAGE_COUNT);
            showPage(page);
            return true;
        }
        int index = wheel.layout().themeAt(mouseX, mouseY, highlighted / CraftingThemeWheel.PAGE_SIZE);
        if (button == 0 && index >= 0) choose(CraftingThemeWheel.theme(index));
        else { open = false; lastTheme = null; updateState(); }
        return true;
    }

    public boolean wheelMouseDragged(double mouseX, double mouseY, int button) {
        if (editor != null) { editor.drag(mouseX, mouseY, button); finishEdit(); return true; }
        if (bannerEditor.open()) return bannerEditor.drag(mouseX, button);
        if (backgroundEditor.isOpen()) return backgroundEditor.mouseDragged(mouseX, mouseY, button);
        return open;
    }

    public boolean wheelMouseReleased(int button) {
        if (editor != null) { editor.release(); finishEdit(); return true; }
        if (bannerEditor.open()) return bannerEditor.release();
        if (backgroundEditor.isOpen()) return backgroundEditor.mouseReleased(button);
        return open;
    }

    public boolean wheelScrolled(double delta) {
        if (editor != null) { editor.scroll(lastMouseX, lastMouseY, delta); finishEdit(); return true; }
        if (bannerEditor.open()) return bannerEditor.scroll(delta);
        if (backgroundEditor.isOpen()) return backgroundEditor.mouseScrolled(delta);
        if (!open) return false;
        if (delta != 0) move(delta < 0 ? 1 : -1);
        return true;
    }

    private void move(int step) {
        int count = CraftingThemeWheel.themeCount();
        int index = wheel.moonlightFocused() ? count : highlighted;
        index = Math.floorMod(index + step, count + (supportsMoonlight() ? 1 : 0));
        wheel.setMoonlightFocused(index == count);
        if (index < count) highlighted = index;
    }

    private void showPage(int page) {
        wheel.setMoonlightFocused(false);
        highlighted = Math.min(CraftingThemeWheel.themeCount() - 1, page * CraftingThemeWheel.PAGE_SIZE);
    }

    public boolean wheelKeyPressed(int key) {
        return wheelKeyPressed(key, 0, 0);
    }

    public boolean wheelKeyPressed(int key, int scanCode, int modifiers) {
        if (editor != null) { editor.key(key, modifiers); finishEdit(); return true; }
        if (bannerEditor.open()) return bannerEditor.key(key);
        if (backgroundEditor.isOpen()) return backgroundEditor.keyPressed(key, scanCode, modifiers);
        if (!open) return false;
        switch (key) {
            case GLFW.GLFW_KEY_ESCAPE -> { open = false; lastTheme = null; updateState(); }
            case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_TAB -> move(1);
            case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_UP -> move(-1);
            case GLFW.GLFW_KEY_C -> editPalette();
            case GLFW.GLFW_KEY_M -> chooseMoonlight();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                if (wheel.moonlightFocused()) chooseMoonlight();
                else choose(CraftingThemeWheel.theme(highlighted));
            }
            default -> { }
        }
        return true;
    }

    public boolean wheelCharTyped(char character, int modifiers) {
        if (editor != null) { editor.type(character); finishEdit(); return true; }
        if (bannerEditor.open()) return true;
        if (backgroundEditor.isOpen()) return backgroundEditor.charTyped(character, modifiers);
        return open;
    }

    public boolean wheelFilesDrop(List<Path> paths) {
        if (bannerEditor.open()) return bannerEditor.drop(paths);
        if (backgroundEditor.isOpen()) return backgroundEditor.handleFilesDrop(paths);
        return false;
    }

    @Nullable
    public static CraftingThemeButton activeOverlay(@Nullable Screen screen) {
        if (screen == null) return null;
        Screen target = screen instanceof PlanScreenHost host && host.rsi$planPage() != null
                ? host.rsi$planPage()
                : screen;
        for (var child : target.children()) {
            if (child instanceof CraftingThemeButton btn && btn.isWheelOpen()) {
                return btn;
            }
        }
        return null;
    }

    public void renderWheel(GuiGraphics graphics, Font font, int width, int height, int mouseX, int mouseY) {
        // 统一由 ThemeOverlayInputGuard 在 ScreenEvent.Render.Post 最顶层绘制，确保始终压在 JEI 之上
    }

    public void renderOverlayNow(GuiGraphics graphics, Font font, int width, int height, int mouseX, int mouseY) {
        setWheelViewport(width, height);
        if (editor != null) {
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            editor.render(graphics, font, width, height, mouseX, mouseY);
            return;
        }
        if (bannerEditor.open()) {
            PlanUiConfig.withScopedColors(scope, () ->
                    bannerEditor.render(graphics, font, width, height, mouseX, mouseY));
            return;
        }
        if (backgroundEditor.isOpen()) {
            PlanUiConfig.withScopedColors(scope, () ->
                    backgroundEditor.render(graphics, font, width, height, mouseX, mouseY, this::toggleWheel));
            return;
        }
        if (!open) return;
        if (mouseX != lastMouseX || mouseY != lastMouseY) {
            int hovered = wheel.layout().themeAt(mouseX, mouseY, highlighted / CraftingThemeWheel.PAGE_SIZE);
            if (hovered >= 0) {
                highlighted = hovered;
                wheel.setMoonlightFocused(false);
            } else if (supportsMoonlight()
                    && wheel.layout().moonlightButton(width, height).contains(mouseX, mouseY)) {
                wheel.setMoonlightFocused(true);
            }
            lastMouseX = mouseX; lastMouseY = mouseY;
        }
        wheel.render(graphics, font, width, height, scope, backgroundTarget,
                highlighted, CraftingUiTheme.current(scope), saveFailed, mouseX, mouseY,
                supportsMoonlight(), isMoonlight());
    }

    private void updateState() {
        active = RSIntegrationConfig.CLIENT_SPEC.isLoaded();
        if (!active) open = false;
        CraftingUiTheme theme = CraftingUiTheme.current(scope);
        boolean moonlight = isMoonlight();
        if (lastTheme == theme && lastMoonlight == moonlight && lastOverlayOpen == isWheelOpen()) return;
        lastTheme = theme;
        lastMoonlight = moonlight;
        lastOverlayOpen = isWheelOpen();
        Component name = moonlight ? Component.translatable("rsi.theme.moonlight") : themeName(theme);
        setMessage(Component.translatable("rsi.theme.current", name));
        List<Component> lines = new ArrayList<>(4);
        lines.add(PlanTooltips.keyValueTitle(
                ChatFormatting.AQUA,
                "rsi.theme.tree",
                name));
        lines.add(PlanTooltips.body("rsi.theme.cycle"));
        lines.add(PlanTooltips.hint("rsi.plan.tooltip.theme_hint"));
        if (saveFailed) {
            lines.add(PlanTooltips.body(ChatFormatting.RED, "rsi.theme.save_failed"));
        }
        tooltipLines = List.copyOf(lines);
        setTooltip(isWheelOpen() ? null : PlanTooltips.toWidgetTooltip(lines));
    }

    /** 供托管在原生容器内的控制中心页面主动绘制主题按钮悬浮提示。 */
    public List<Component> currentTooltipLines() {
        updateState();
        return isWheelOpen() ? List.of() : tooltipLines;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updateState();
        if (graphics instanceof PlanGraphics) {
            boolean classic = scope == CraftingUiTheme.Scope.TREE && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
            if (classic) PlanSurface.nativeButton(
                    graphics, getX(), getY(), width, height, open || WidgetHighlight.visible(this), active);
            PlanControlIcon.PALETTE.paint(
                    graphics, getX() + width / 2, getY() + height / 2, 11,
                    classic ? 0xFFFFFFFF : (open || WidgetHighlight.visible(this) ? Color.ACCENT : Color.MUTED).value());
            return;
        }
        int background = (WidgetHighlight.visible(this) ? Color.HOVER : Color.BUTTON).value();
        int border = (open || WidgetHighlight.visible(this) ? Color.ACTIVE_BORDER : Color.BORDER).value();
        graphics.drawManaged(() -> {
            PlanUiDraw.bevelButton(
                    graphics, getX(), getY(), width, height, background, border, open);
            int x = getX() + (width - 11) / 2, y = getY() + (height - ICON.length) / 2;
            for (int row = 0; row < ICON.length; row++) {
                int left = ICON[row].indexOf('#'), right = ICON[row].lastIndexOf('#') + 1;
                graphics.fill(x + left, y + row, x + right, y + row + 1, 0xFF493A2B);
                if (row > 0 && row < ICON.length - 1) {
                    graphics.fill(x + left + 1, y + row, x + right - 1, y + row + 1, 0xFFE7C88E);
                }
            }
            graphics.fill(x + 3, y + 1, x + 5, y + 3, 0xFFD95354);
            graphics.fill(x + 6, y + 1, x + 8, y + 3, 0xFFF1D45C);
            graphics.fill(x + 1, y + 4, x + 3, y + 6, 0xFF5AABCF);
            graphics.fill(x + 4, y + 5, x + 6, y + 7, 0xFF8861BA);
            graphics.fill(x + 8, y + 4, x + 10, y + 6, background);
        });
    }
}
