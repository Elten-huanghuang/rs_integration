package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureContext;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureHistory;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReport;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReportExporter;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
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

/** 只读失败诊断报告页：沿用统一工业终端外框与主题，导出文件始终由玩家手动触发。 */
public final class CraftFailureScreen extends Screen {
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
    private final CraftFailureContext context;
    private boolean detailed;
    private List<Component> report;
    private List<FormattedCharSequence> wrapped = List.of();
    private int scroll;

    private int panelX, panelY, panelWidth, panelHeight;
    private int bodyX, bodyY, bodyWidth, bodyHeight;
    private Path exportDirectory;
    private Component exportStatus;
    private boolean exporting;
    private FlatButton detailToggleButton;

    public CraftFailureScreen(Screen parent, CraftFailureHistory.Entry entry) {
        this(parent, entry, null);
    }

    public CraftFailureScreen(Screen parent, CraftFailureHistory.Entry entry, Runnable onCloseAction) {
        this(parent, entry, onCloseAction, id -> {});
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
        report = CraftFailureReport.lines(snapshot, target, context, detailed);
    }

    @Override
    protected void init() {
        clearWidgets();
        panelWidth = Math.max(300, Math.min(640, width - 24));
        panelHeight = Math.max(220, Math.min(410, height - 24));
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;

        bodyX = panelX + 10;
        bodyY = panelY + HEADER_H + 8;
        bodyWidth = Math.max(120, panelWidth - 20);
        bodyHeight = Math.max(60, panelHeight - HEADER_H - FOOTER_H - 16);

        exportDirectory = CraftFailureReportExporter.directory(minecraft.gameDirectory.toPath());
        refreshLines();

        addRenderableWidget(new FlatButton(panelX + panelWidth - 26, panelY + 9, 18, 18,
                Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(
                        "rsi.control_center.close.title",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

        int footerY = panelY + panelHeight - FOOTER_H + 7;
        int gap = 4;
        int btnW = Math.max(54, (panelWidth - 20 - gap * 4) / 5);

        detailToggleButton = addRenderableWidget(new FlatButton(panelX + 10, footerY, btnW, 20,
                Component.translatable("rsi.diagnostic.detailed_short"), b -> {
                    detailed = !detailed;
                    report = CraftFailureReport.lines(snapshot, target, context, detailed);
                    scroll = 0;
                    refreshLines();
                    updateDetailToggle();
                }));
        updateDetailToggle();

        var exportButton = addRenderableWidget(new FlatButton(panelX + 10 + (btnW + gap), footerY, btnW, 20,
                Component.translatable("rsi.diagnostic.export"), b -> exportReport())
                .style(FlatButton.Style.SELECTED)
                .tip(PlanTooltips.action(
                        "rsi.diagnostic.export",
                        "rsi.diagnostic.export.tooltip_body",
                        "rsi.diagnostic.export.tooltip_hint")));
        exportButton.active = !exporting;

        boolean dirReady = Files.isDirectory(exportDirectory);
        FlatButton openDirectory = addRenderableWidget(new FlatButton(panelX + 10 + (btnW + gap) * 2, footerY, btnW, 20,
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
        openDirectory.active = dirReady;

        addRenderableWidget(new FlatButton(panelX + 10 + (btnW + gap) * 3, footerY, btnW, 20,
                Component.translatable("rsi.diagnostic.dismiss"), b -> {
                    onDismissAction.accept(snapshot.craftId());
                    onClose();
                })
                .style(FlatButton.Style.DANGER)
                .tip(PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.RED, "rsi.diagnostic.dismiss"),
                        PlanTooltips.body("rsi.diagnostic.dismiss.tooltip_body"),
                        PlanTooltips.hint("rsi.diagnostic.dismiss.tooltip_hint"))));

        addRenderableWidget(new FlatButton(panelX + panelWidth - 10 - btnW, footerY, btnW, 20,
                Component.translatable("gui.back"), b -> onClose())
                .tip(PlanTooltips.action(
                        "gui.back",
                        "rsi.control_center.back.body",
                        "rsi.control_center.close.hint")));

        clampScroll();
    }

    private void updateDetailToggle() {
        if (detailToggleButton == null) return;
        detailToggleButton.dot(detailed ? Color.READY.value() : Color.MUTED.value());
        detailToggleButton.style(detailed ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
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
            if (client.screen == this) rebuildWidgets();
        }, client);
    }

    private static String bundleText(String name) {
        return Component.translatable("rsi.diagnostic.bundle." + name).getString();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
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

        super.render(g, mouseX, mouseY, partialTick);
        ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false);
    }

    private void clampScroll() {
        int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, wrapped.size() - visible)));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        scroll -= (int) Math.signum(delta) * 3;
        clampScroll();
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        int previous = scroll;
        int visible = Math.max(1, (bodyHeight - 10) / LINE_H);
        switch (keyCode) {
            case GLFW.GLFW_KEY_DOWN -> scroll++;
            case GLFW.GLFW_KEY_UP -> scroll--;
            case GLFW.GLFW_KEY_PAGE_DOWN -> scroll += visible;
            case GLFW.GLFW_KEY_PAGE_UP -> scroll -= visible;
            case GLFW.GLFW_KEY_HOME -> scroll = 0;
            case GLFW.GLFW_KEY_END -> scroll = wrapped.size();
            default -> { return super.keyPressed(keyCode, scanCode, modifiers); }
        }
        clampScroll();
        return previous != scroll;
    }

    @Override
    public void onClose() {
        if (onCloseAction != null) onCloseAction.run();
        else if (minecraft != null) minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
