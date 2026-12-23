package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureContext;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureHistory;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReport;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReportExporter;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.renderer.Rect2i;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReportExporter.BundleLabels;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;

import static com.huanghuang.rsintegration.crafting.progress.client.FailureWorkspace.label;

/** 只读失败诊断报告页：沿用统一工业终端外框与主题，导出文件始终由玩家手动触发。 */
public final class CraftFailureScreen extends ControlCenterScreen {
    @javax.annotation.Nullable
    public static Screen create(@javax.annotation.Nullable Screen parent,
                                @javax.annotation.Nullable java.util.UUID id,
                                @javax.annotation.Nullable Runnable onCloseAction) {
        if (id == null) return null;
        CraftFailureHistory.Entry entry = CraftProgressTracker.failure(id);
        return entry == null ? null : new CraftFailureScreen(parent, entry, onCloseAction,
                CraftProgressTracker::dismissFailure);
    }

    private static final int HEADER_H = ControlCenterChrome.HEADER_HEIGHT;
    private static final int FOOTER_H = 34;
    private static final int LINE_H = 12;

    private final Screen parent;
    private final Runnable onCloseAction;
    private final java.util.function.Consumer<java.util.UUID> onDismissAction;
    private final CraftProgressSnapshot snapshot;
    private final ItemStack target;
    private final StorageReference network;
    private final CraftFailureContext context;
    private boolean detailed;
    private List<Component> report;
    private List<FormattedCharSequence> wrapped = List.of();
    private int scroll;
    private final UiScroll reportScroll = new UiScroll();

    private int panelX, panelY, panelWidth, panelHeight;
    private int bodyX, bodyY, bodyWidth, bodyHeight;
    private Path exportDirectory;
    private Component exportStatus;
    private boolean exporting, refreshExport, confirming;
    private FlatButton detailToggleButton;
    private FlatButton summaryButton, copyButton;
    private FailureLayout layout;
    private FailureWorkspace workspace;
    private long copiedUntil;

    public CraftFailureScreen(Screen parent, CraftFailureHistory.Entry entry) {
        this(parent, entry, null);
    }

    public CraftFailureScreen(Screen parent, CraftFailureHistory.Entry entry, Runnable onCloseAction) {
        this(parent, entry, onCloseAction, CraftProgressTracker::dismissFailure);
    }

    public CraftFailureScreen(Screen parent, CraftFailureHistory.Entry entry, Runnable onCloseAction,
                              java.util.function.Consumer<java.util.UUID> onDismissAction) {
        super(Component.translatable("rsi.diagnostic.title"));
        this.parent = parent;
        this.onCloseAction = onCloseAction;
        this.onDismissAction = onDismissAction == null ? id -> {} : onDismissAction;
        this.snapshot = entry.snapshot();
        this.target = entry.target();
        this.context = entry.context();
        this.network = entry.network();
        report = CraftFailureReport.lines(snapshot, target, context, detailed);
    }

    @Override
    protected void initCenter() {
        reportScroll.endDrag();
        clearWidgets();
        if (centerMoon()) {
            layout = FailureLayout.fit(canvasWidth(), canvasHeight());
            var frame = layout.frame();
            panelX = frame.x();
            panelY = frame.y();
            panelWidth = frame.w();
            panelHeight = frame.h();
            if (workspace == null) workspace = new FailureWorkspace(font, snapshot, target, network, this::copy);
        } else {
            layout = null;
            workspace = null;
            panelWidth = Math.max(300, Math.min(640, width - 24));
            panelHeight = Math.max(220, Math.min(410, height - 24));
            panelX = (width - panelWidth) / 2;
            panelY = (height - panelHeight) / 2;

            bodyX = panelX + 10;
            bodyY = panelY + HEADER_H + 8;
            bodyWidth = Math.max(120, panelWidth - 20);
            bodyHeight = Math.max(60, panelHeight - HEADER_H - FOOTER_H - 16);
        }
        exportDirectory = CraftFailureReportExporter.directory(minecraft.gameDirectory.toPath());
        if (workspace != null) workspace.resize(layout, detailed, report, exportStatus);
        else refreshLines();
        refreshExport = false;
        if (confirming) {
            int x = panelX + panelWidth / 2, y = panelY + panelHeight / 2 + 11;
            addRenderableWidget(new FlatButton(x - 91, y, 76, 20,
                    Component.translatable("gui.cancel"), b -> confirm(false)));
            addRenderableWidget(new FlatButton(x - 9, y, 100, 20,
                    Component.translatable("rsi.diagnostic.dismiss"), b -> dismiss()).style(FlatButton.Style.DANGER));
            return;
        }

        addRenderableWidget(new FlatButton(panelX + panelWidth - (centerMoon() ? 28 : 26),
                panelY + (centerMoon() ? layout.header() / 2 - 9 : 9), 18, 18,
                Component.literal("×"), b -> CloseToGame.close(minecraft)));

        int right = panelX + panelWidth - 14;
        int gap = 4;
        int btnW = Math.max(54, (panelWidth - 20 - gap * 4) / 5);
        int footerY = panelY + panelHeight - (centerMoon() ? layout.footer() / 2 + 10 : FOOTER_H - 7);
        int buttonH = 20;
        if (centerMoon()) {
            int barX = panelX + panelWidth - 206;
            int barY = panelY + layout.header() / 2 - 10;
            summaryButton = addRenderableWidget(new FlatButton(barX, barY, 78, 20, label("summary"),
                    b -> toggleDetails(false)).icon(PlanControlIcon.LIST));
            detailToggleButton = addRenderableWidget(new FlatButton(barX + 80, barY, 78, 20,
                    Component.translatable("rsi.diagnostic.detailed_short"), b -> toggleDetails(true))
                    .icon(PlanControlIcon.CODE));
            copyButton = addRenderableWidget(new FlatButton(right - 84, layout.console().y() - 25, 84, 20,
                    label("copy"), b -> copy(CraftFailureReport.plainText(report))).icon(PlanControlIcon.COPY));
        } else {
            detailToggleButton = addRenderableWidget(new FlatButton(panelX + 10, footerY, btnW, 20,
                    Component.translatable("rsi.diagnostic.detailed_short"), b -> toggleDetails(!detailed)));
        }
        updateDetailToggle();

        var exportButton = addRenderableWidget(new FlatButton(centerMoon() ? right - 142 : panelX + 10 + (btnW + gap),
                footerY, centerMoon() ? 82 : btnW, buttonH,
                Component.translatable("rsi.diagnostic.export"), b -> exportReport())
                .style(FlatButton.Style.SELECTED)
                .tip(PlanTooltips.action(
                        "rsi.diagnostic.export",
                        "rsi.diagnostic.export.tooltip_body",
                        "rsi.diagnostic.export.tooltip_hint")));
        if (centerMoon()) exportButton.icon(PlanControlIcon.DOWNLOAD);
        exportButton.active = !exporting;

        boolean dirReady = Files.isDirectory(exportDirectory);
        FlatButton openDirectory = addRenderableWidget(new FlatButton(
                centerMoon() ? right - 236 : panelX + 10 + (btnW + gap) * 2, footerY, centerMoon() ? 88 : btnW, buttonH,
                Component.translatable("rsi.diagnostic.open_directory"),
                b -> Util.getPlatform().openFile(exportDirectory.toFile()))
                .tip(dirReady
                        ? PlanTooltips.action(
                                "rsi.diagnostic.open_directory",
                                "rsi.diagnostic.open_directory.tooltip_body",
                                "rsi.diagnostic.open_directory.tooltip_hint")
                        : PlanTooltips.of(
                                PlanTooltips.title(ChatFormatting.GRAY, "rsi.diagnostic.open_directory"),
                                PlanTooltips.body("rsi.diagnostic.open_directory.disabled_body"))));
        if (centerMoon()) openDirectory.icon(PlanControlIcon.FOLDER);
        openDirectory.active = dirReady;

        var dismiss = addRenderableWidget(new FlatButton(centerMoon() ? panelX + 14 : panelX + 10 + (btnW + gap) * 3,
                footerY, centerMoon() ? 90 : btnW, buttonH,
                Component.translatable("rsi.diagnostic.dismiss"), b -> confirm(true))
                .style(centerMoon() ? FlatButton.Style.NORMAL : FlatButton.Style.DANGER)
                .tip(PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.RED, "rsi.diagnostic.dismiss"),
                        PlanTooltips.body("rsi.diagnostic.dismiss.tooltip_body"),
                        PlanTooltips.hint("rsi.diagnostic.dismiss.tooltip_hint"))));

        if (centerMoon()) dismiss.icon(PlanControlIcon.TRASH);
        addRenderableWidget(new FlatButton(centerMoon() ? right - 54 : panelX + panelWidth - 10 - btnW,
                footerY, centerMoon() ? 54 : btnW, buttonH,
                Component.translatable("gui.back"), b -> onClose()));

        clampScroll();
    }

    // 该页面也会嵌入 RS 监控，确认时保留宿主菜单。
    public boolean isConfirming() { return confirming; }

    private void confirm(boolean open) {
        confirming = open;
        rebuildWidgets();
    }

    private void renderConfirmation(GuiGraphics g) {
        int x = panelX + panelWidth / 2, y = panelY + panelHeight / 2;
        g.fill(0, 0, canvasWidth(), canvasHeight(), 0x99050916);
        PlanSurface.card(g, x - 152, y - 44, 304, 88, Color.PANEL.value(), Color.BORDER.value(), false);
        String title = label("confirm").getString();
        PlanSurface.strong(g, font, title, x - font.width(title) / 2, y - 31, Color.TEXT.value());
        String body = label("keep").getString();
        g.drawString(font, body, x - font.width(body) / 2, y - 11, Color.MUTED.value(), false);
    }

    private void dismiss() {
        confirming = false;
        onDismissAction.accept(snapshot.craftId());
        onClose();
    }

    private void copy(String value) {
        minecraft.keyboardHandler.setClipboard(value);
        copiedUntil = Util.getMillis() + 1300;
    }

    private void toggleDetails(boolean value) {
        if (value == detailed) return;
        detailed = value;
        report = CraftFailureReport.lines(snapshot, target, context, detailed);
        scroll = 0;
        if (workspace != null) workspace.resize(layout, detailed, report, exportStatus);
        else refreshLines();
        updateDetailToggle();
    }

    private void updateDetailToggle() {
        if (detailToggleButton == null) return;
        if (centerMoon()) {
            copyButton.visible = detailed;
            summaryButton.style(detailed ? FlatButton.Style.NORMAL : FlatButton.Style.SELECTED);
        } else detailToggleButton.dot(detailed ? Color.READY.value() : Color.MUTED.value());
        detailToggleButton.style(detailed ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        if (centerMoon()) {
            detailToggleButton.tip(PlanTooltips.action("rsi.diagnostic.detailed_short", "rsi.diagnostic.detailed"));
            return;
        }
        detailToggleButton.tip(PlanTooltips.of(
                PlanTooltips.keyValueTitle(detailed ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                        "rsi.diagnostic.detailed_short",
                        Component.translatable(detailed ? "rsi.planning.tasks.state_on" : "rsi.planning.tasks.state_off")),
                PlanTooltips.body("rsi.diagnostic.detailed"),
                PlanTooltips.hint("rsi.planning.tasks.hud_toggle_hint")));
    }

    private void refreshLines() {
        List<Component> lines = new ArrayList<>();
        if (exportStatus != null) {
            lines.add(exportStatus);
            lines.add(Component.empty());
        }
        int start = report.size() > 1 ? 1 : 0;
        if (start < report.size() && report.get(start).getString().isEmpty()) start++;
        if (start < report.size()) lines.addAll(report.subList(start, report.size()));
        int wrapW = Math.max(60, bodyWidth - 22);
        wrapped = lines.stream().flatMap(line -> line.getString().isEmpty()
                ? Stream.of(FormattedCharSequence.EMPTY)
                : font.split(line, wrapW).stream()).toList();
    }

    private void exportReport() {
        if (exporting) return;
        exporting = true;
        exportStatus = Component.translatable("rsi.diagnostic.export_collecting").withStyle(ChatFormatting.GRAY);
        scroll = 0;
        rebuildWidgets();
        var client = minecraft;
        boolean remote = !client.hasSingleplayerServer();
        Path gameDir = client.gameDirectory.toPath();
        // 导出始终包含完整技术细节与 NBT，不受界面简洁/详细开关影响。
        String plainReport = CraftFailureReport.plainText(
                CraftFailureReport.technicalLines(snapshot, target, context));
        String recipe = snapshot.nodes().stream().filter(node -> !target.isEmpty()
                        && node.displayOutput().is(target.getItem()))
                .reduce((first, last) -> last).map(CraftProgressSnapshot.NodeProgress::recipeId).orElse("");
        var labels = new BundleLabels(bundleText("title"), bundleText("missing"), bundleText("remote"),
                bundleText("task"), bundleText("preview"), bundleText("nearby"),
                bundleText("limited"), bundleText("unreadable"));
        String rawFailureDetail = CraftFailureUserReason.extract(snapshot.technicalDetail()).rawTechnicalDetail();
        CompletableFuture.supplyAsync(() -> {
            try {
                return CraftFailureReportExporter.exportBundle(gameDir, snapshot.craftId(), plainReport,
                        context.receivedAt(), recipe, rawFailureDetail, labels, remote);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, Util.ioPool()).whenCompleteAsync((bundle, failure) -> {
            exporting = false;
            if (failure == null) {
                exportStatus = Component.translatable(bundle.hasLogs() ? "rsi.diagnostic.export_success"
                        : "rsi.diagnostic.export_no_logs", bundle.file().toString()).withStyle(ChatFormatting.GREEN);
            } else {
                Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                        ? failure.getCause() : failure;
                RsiCore.LOGGER.warn("[RSI] Could not export craft failure report to {}", exportDirectory, cause);
                exportStatus = Component.translatable("rsi.diagnostic.export_failure",
                        CraftFailureReport.safeText(cause.getMessage() == null
                                ? cause.getClass().getSimpleName() : cause.getMessage())).withStyle(ChatFormatting.RED);
            }
            refreshExport = true;
        }, client);
    }

    @Override
    public void tick() {
        // 嵌入页即使不是当前顶层界面，也由监控逐刻更新。
        if (refreshExport) rebuildWidgets();
    }

    private static String bundleText(String name) {
        return Component.translatable("rsi.diagnostic.bundle." + name).getString();
    }

    @Override
    protected Rect2i centerBounds() { return new Rect2i(panelX, panelY, panelWidth, panelHeight); }

    @Override
    protected void renderCenter(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (workspace != null) {
            ControlCenterChrome.renderFrame(g, canvasWidth(), canvasHeight(), panelX, panelY, panelWidth, panelHeight,
                    layout.header(), layout.footer(), partialTick);
            workspace.render(g, confirming ? -1 : mouseX, confirming ? -1 : mouseY);
            if (confirming) {
                PlanGraphics.renderLayer(g, UiDepth.DIALOG, () -> {
                    renderConfirmation(g);
                    renderWidgets(g, mouseX, mouseY, partialTick);
                });
                return;
            }
            renderWidgets(g, mouseX, mouseY, partialTick);
            if (copiedUntil > Util.getMillis()) {
                String message = label("copied").getString();
                int x = panelX + 118, y = panelY + panelHeight - layout.footer() / 2 - 4;
                PlanSurface.strong(g, font, message, x, y, Color.READY.value());
            }
            if (!ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false))
                workspace.tooltip(g, mouseX, mouseY);
            return;
        }
        ControlCenterChrome.renderFrame(g, width, height, panelX, panelY, panelWidth, panelHeight,
                HEADER_H, FOOTER_H, partialTick);

        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 9, 18, 2);
        String targetName = target.isEmpty()
                ? Component.translatable("rsi.progress.target_unknown").getString()
                : target.getHoverName().getString();
        int titleMaxW = Math.max(60, panelWidth - 74);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), titleMaxW),
                panelX + 34, panelY + 8, Color.ERROR.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, targetName, titleMaxW),
                panelX + 34, panelY + 20, Color.MUTED.value(), false);

        // 诊断报告含 YELLOW / AQUA / GRAY 等高亮，始终使用深色终端日志底板确保浅色/深色/玻璃主题均高可读。
        int consoleFill = CraftingUiTheme.current().isGlass()
                ? 0xCC11161E : 0xFF161B24;
        PlanUiDraw.framed(g, bodyX, bodyY, bodyWidth, bodyHeight, 0, consoleFill, Color.BORDER.value());
        int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
        int maxScroll = Math.max(0, wrapped.size() - visible);
        scroll = Math.max(0, Math.min(scroll, maxScroll));

        g.enableScissor(bodyX + 1, bodyY + 1, bodyX + bodyWidth - 1, bodyY + bodyHeight - 1);
        for (int i = scroll; i < Math.min(wrapped.size(), scroll + visible); i++) {
            g.drawString(font, wrapped.get(i), bodyX + 8, bodyY + 6 + (i - scroll) * LINE_H,
                    0xFFE5E9F0, false);
        }
        g.disableScissor();

        if (maxScroll > 0) {
            ControlCenterChrome.drawScrollbar(g, bodyX + bodyWidth - 5, bodyY + 5,
                    bodyHeight - 10, scroll, maxScroll);
        }

        if (confirming) {
            PlanGraphics.renderLayer(g, UiDepth.DIALOG, () -> {
                renderConfirmation(g);
                renderWidgets(g, mouseX, mouseY, partialTick);
            });
            return;
        }
        renderWidgets(g, mouseX, mouseY, partialTick);
        ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false);
    }

    private void clampScroll() {
        int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, wrapped.size() - visible)));
    }

    @Override
    protected boolean centerMouseClicked(double x, double y, int button) {
        if (confirming) {
            if (button == 0 && !super.centerMouseClicked(x, y, button)
                    && (Math.abs(x - panelX - panelWidth / 2) > 152 || Math.abs(y - panelY - panelHeight / 2) > 44)) {
                confirm(false);
            }
            return true;
        }
        if (workspace == null && button == 0) {
            int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
            int height = bodyHeight - 10;
            reportScroll.setExtent(wrapped.size(), visible);
            reportScroll.setOffset(scroll);
            if (reportScroll.beginDrag(new UiRect(bodyX + bodyWidth - 8, bodyY + 5, 8, height),
                    reportScroll.thumbHeight(height, 14), x, y)) {
                scroll = reportScroll.offset();
                return true;
            }
        }
        return workspace != null && button == 0 && workspace.click(x, y) || super.centerMouseClicked(x, y, button);
    }

    @Override
    protected boolean centerMouseDragged(double x, double y, int b, double dx, double dy) {
        if (confirming) return true;
        if (b == 0 && reportScroll.drag(y)) { scroll = reportScroll.offset(); return true; }
        return workspace != null && b == 0 && workspace.drag(y) || super.centerMouseDragged(x, y, b, dx, dy);
    }

    @Override
    protected boolean centerMouseReleased(double x, double y, int b) {
        if (b == 0) reportScroll.endDrag();
        if (workspace != null && b == 0) workspace.release();
        return super.centerMouseReleased(x, y, b);
    }

    @Override
    protected boolean centerMouseScrolled(double mouseX, double mouseY, double delta) {
        if (confirming) return true;
        if (workspace != null) return workspace.wheel(mouseX, mouseY, delta);
        scroll -= (int) Math.signum(delta) * 3;
        clampScroll();
        return true;
    }

    @Override
    protected boolean centerKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (confirming) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) confirm(false);
            else super.centerKeyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (workspace != null) {
            switch (keyCode) {
                case GLFW.GLFW_KEY_DOWN -> workspace.scroll(13);
                case GLFW.GLFW_KEY_UP -> workspace.scroll(-13);
                case GLFW.GLFW_KEY_PAGE_DOWN -> workspace.scroll(workspace.page());
                case GLFW.GLFW_KEY_PAGE_UP -> workspace.scroll(-workspace.page());
                case GLFW.GLFW_KEY_HOME -> workspace.scroll(Integer.MIN_VALUE);
                case GLFW.GLFW_KEY_END -> workspace.scroll(Integer.MAX_VALUE);
                case GLFW.GLFW_KEY_LEFT -> workspace.step(-1);
                case GLFW.GLFW_KEY_RIGHT -> workspace.step(1);
                default -> { return super.centerKeyPressed(keyCode, scanCode, modifiers); }
            }
            return true;
        }
        int previous = scroll;
        int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
        switch (keyCode) {
            case GLFW.GLFW_KEY_DOWN -> scroll++;
            case GLFW.GLFW_KEY_UP -> scroll--;
            case GLFW.GLFW_KEY_PAGE_DOWN -> scroll += visible;
            case GLFW.GLFW_KEY_PAGE_UP -> scroll -= visible;
            case GLFW.GLFW_KEY_HOME -> scroll = 0;
            case GLFW.GLFW_KEY_END -> scroll = wrapped.size();
            default -> { return super.centerKeyPressed(keyCode, scanCode, modifiers); }
        }
        clampScroll();
        return previous != scroll;
    }

    @Override
    public void onClose() {
        if (confirming) {
            confirm(false);
            return;
        }
        if (onCloseAction != null) onCloseAction.run();
        else if (minecraft != null) minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
