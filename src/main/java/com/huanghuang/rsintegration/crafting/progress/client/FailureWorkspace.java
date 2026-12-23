package com.huanghuang.rsintegration.crafting.progress.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureDiagnosis;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReport;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraftforge.fml.ModList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome.fitText;

/** 展示失败时的快照，不查询实时库存或重算计划。 */
final class FailureWorkspace {
    private static final String PREFIX = "rsi.diagnostic.";
    private static final int LINE = 13;
    private final Font font;
    private final CraftFailureDiagnosis cause;
    private final CraftProgressSnapshot snapshot;
    private final List<Step> steps;
    private final String title, subtitle, targetName, networkName;
    private final String[] metricLabels, metrics;
    private final List<Block> blocks = new ArrayList<>();
    private FailureLayout layout;
    private int selected, railScroll, scroll, limit, drag = -1;
    private boolean technical, dragRail;
    private List<ReportLine> text = List.of();
    private Component exportStatus;
    private String tooltip;
    private ItemStack hovered;

    private record Step(NodeProgress node, ItemStack output, String name, String label, String progress) {}
    private record Block(int top, int height, Consumer<GuiGraphics> draw, Runnable press) {}
    private record ReportLine(FormattedCharSequence text, Color ink) {}

    // 聊天颜色会覆盖 drawString 的前景色。折行时仅保留加粗，绘制时再取当前主题色。
    private List<ReportLine> wrapReport(Component line, int width) {
        String raw = ChatFormatting.stripFormatting(line.getString());
        if (raw.isEmpty()) return List.of(new ReportLine(FormattedCharSequence.EMPTY, Color.TEXT));
        var style = line.getStyle();
        var content = Component.literal(raw);
        if (style.isBold()) content.withStyle(ChatFormatting.BOLD);
        Color ink = Color.TEXT;
        if (style.getColor() != null) {
            int rgb = style.getColor().getValue();
            if (rgb == ChatFormatting.AQUA.getColor()) ink = Color.ACCENT;
            else if (rgb == ChatFormatting.RED.getColor()) ink = Color.ERROR;
            else if (rgb == ChatFormatting.YELLOW.getColor()) ink = Color.WARNING;
            else if (rgb == ChatFormatting.GREEN.getColor()) ink = Color.READY;
        }
        var lines = new ArrayList<ReportLine>();
        for (var part : font.split(content, width)) lines.add(new ReportLine(part, ink));
        return lines;
    }

    static Component label(String key, Object... args) {
        return Component.translatable(PREFIX + "ui." + key, args);
    }

    private static String ui(String key, Object... args) { return label(key, args).getString(); }
    private static String msg(String key, Object... args) { return Component.translatable(PREFIX + key, args).getString(); }
    private static String itemName(ItemStack stack) {
        return stack.isEmpty() ? msg("unknown") : CraftFailureReport.safeText(stack.getHoverName().getString());
    }

    private static String duration(long millis) {
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private static String source(ItemStack target) {
        String namespace = BuiltInRegistries.ITEM.getKey(target.getItem()).getNamespace();
        var mods = ModList.get();
        String mod = target.isEmpty() ? msg("unknown") : mods == null ? namespace
                : mods.getModContainerById(namespace).map(c -> c.getModInfo().getDisplayName()).orElse(namespace);
        return mod;
    }

    private static String networkLabel(StorageReference network) {
        if (network == null) return "";
        String key = switch (network.backendId().value()) {
            case "refinedstorage" -> "rsi.planning.tasks.scope.rs";
            case "beyonddimensions" -> "rsi.planning.tasks.scope.bd";
            default -> "rsi.planning.tasks.scope.network";
        };
        return Component.translatable(key).getString();
    }

    FailureWorkspace(Font font, CraftProgressSnapshot snapshot, ItemStack target,
                     StorageReference network, Consumer<String> copy) {
        this.font = font;
        this.copyToClipboard = copy;
        this.snapshot = snapshot;
        cause = CraftFailureDiagnosis.analyze(snapshot, target);
        steps = cause.abnormalNodes().stream().limit(CraftFailureReport.MAX_REPORT_NODES).map(n -> {
            var stack = n.displayOutput();
            String number = ui("number", n.nodeId() + 1);
            String state = msg("step_state." + n.state().name().toLowerCase(Locale.ROOT));
            String total = n.totalOperations() == Integer.MAX_VALUE ? msg("count_saturated", Integer.MAX_VALUE)
                    : String.valueOf(n.totalOperations());
            return new Step(n, stack, itemName(stack), number + " · " + state,
                    n.totalOperations() > 0 ? n.completedOperations() + " / " + total : "");
        }).toList();
        var out = snapshot.outputProgress();
        title = msg("title");
        targetName = cause.targetName().getString() + (out.known() ? " " + FluidTokenRenderer.compactQuantity(target, out.total()) : "");
        networkName = networkLabel(network);
        subtitle = (networkName.isEmpty() ? "" : networkName + "   ·   ") + source(target);
        metricLabels = new String[]{ui("output"), ui("steps"), ui("elapsed")};
        metrics = new String[]{out.known() ? out.completed() + " / " + out.total() : "—",
                snapshot.totalNodes() > 0 ? snapshot.completedNodes() + " / " + snapshot.totalNodes() : "—",
                snapshot.timing().known() ? duration(snapshot.timing().elapsedMillis()) : "—"};
    }

    void resize(FailureLayout bounds, boolean detailed, List<Component> report, Component status) {
        layout = bounds;
        if (technical != detailed || status != exportStatus) scroll = 0;
        exportStatus = status;
        technical = detailed;
        drag = -1;
        railScroll = Math.min(railScroll, railLimit());
        if (technical) {
            var lines = new ArrayList<ReportLine>();
            int width = layout.console().w() - 22;
            if (status != null) lines.addAll(wrapReport(status, width));
            for (var line : report) lines.addAll(wrapReport(line, width));
            text = List.copyOf(lines);
            limit = Math.max(0, text.size() * LINE - consoleBody().h());
        } else {
            text = List.of();
            buildDetails();
        }
        scroll = Math.min(limit, scroll);
    }

    private int railLimit() {
        return layout.railLimit(steps.size() + (steps.size() < cause.abnormalNodes().size() ? 1 : 0));
    }

    private void strong(GuiGraphics g, String s, int x, int y, int max, int color) {
        PlanSurface.strong(g, font, fitText(font, s, max), x, y, color);
    }

    private void metric(GuiGraphics g, int i, int x, int mid, int width, int mx, int my, boolean art) {
        if (i > 0) PlanSurface.line(g, x - 9, mid - 11, x - 9, mid + 11, art ? 0x46e1d9ff : Color.BORDER.value());
        g.drawString(font, fitText(font, metricLabels[i], width), x, mid - 11, art ? 0xffcbc5e1 : Color.MUTED.value(), false);
        strong(g, metrics[i], x, mid + 2, width, art ? 0xFFFFFFFF : Color.TEXT.value());
        if (mx >= x && mx < x + width && Math.abs(my - mid) < 15) {
            tooltip = metricLabels[i] + " · " + (metrics[i].equals("—") ? ui("unavailable") : metrics[i]);
        }
    }

    void render(GuiGraphics g, int mx, int my) {
        pointerX = mx;
        pointerY = my;
        tooltip = null;
        hovered = ItemStack.EMPTY;
        UiRect f = layout.frame(), hero = layout.banner();
        int mid = f.y() + layout.header() / 2;
        PlanControlIcon.REPORT.paint(g, f.x() + 20, mid, 13, Color.ACCENT.value());
        g.pose().pushPose();
        g.pose().translate(f.x() + 33, mid - 5, 0);
        g.pose().scale(1.15f, 1.15f, 1);
        strong(g, title, 0, 0, (int) ((f.w() - 260) / 1.15), Color.TEXT.value());
        g.pose().popPose();
        PlanSurface.button(g, f.right() - 208, mid - 12, 162, 24, Color.BACKGROUND.value(), Color.BORDER.value());
        PlanSurface.line(g, f.right() - 38, mid - 6, f.right() - 38, mid + 6, Color.BORDER.value());
        boolean art = !PlanUiConfig.reduceEffects() && ControlCenterChrome.hasBannerArt();
        if (art) ControlCenterChrome.drawCenterBanner(g, hero.x(), hero.y(), hero.w(), hero.h());
        PlanSurface.card(g, hero.x(), hero.y(), hero.w(), hero.h(),
                art ? 0x441c1938 : Color.SURFACE.value(), art ? 0xff574f78 : Color.BORDER.value(), false);
        mid = hero.y() + hero.h() / 2;
        int x = hero.x() + 12;
        if (art) PlanSurface.card(g, x, mid - 16, 32, 32, 0xcc18182b, 0xff554e73, false);
        else PlanUiDraw.slot(g, x, mid - 16, 32, 32);
        if (!cause.target().isEmpty()) FluidTokenRenderer.render(g, cause.target(), x + 4, mid - 12, 24);
        else PlanControlIcon.BOX.paint(g, x + 16, mid, 16, art ? 0xFFE4E0F3 : Color.TEXT.value());
        int column = Math.min(78, (hero.w() - 230) / 3);
        int start = hero.x() + Math.min(252, hero.w() - column * 3 - 30);
        int nameX = x + 41, room = start - nameX - 12;
        strong(g, targetName, nameX, mid - 11, room, art ? 0xFFFFFFFF : Color.TEXT.value());
        PlanControlIcon.STORAGE.paint(g, nameX + 4, mid + 7, 8, art ? 0xffc6c2db : Color.MUTED.value());
        g.drawString(font, fitText(font, subtitle, room - 12), nameX + 12, mid + 3, art ? 0xffc6c2db : Color.MUTED.value(), false);
        if (hero.contains(mx, my) && mx < start) {
            if (mx >= nameX && my >= mid && font.width(subtitle) > room - 12) tooltip = subtitle;
            else hovered = cause.target();
        }
        for (int i = 0; i < metrics.length; i++) metric(g, i, start + i * column, mid, column - 16, mx, my, art);

        PlanSurface.line(g, f.x() + 1, layout.rail().y(), f.right() - 1, layout.rail().y(), Color.BORDER.value());
        if (technical) renderConsole(g);
        else {
            renderRail(g, mx, my);
            UiRect region = layout.detail();
            g.enableScissor(region.x(), region.y(), region.right(), region.bottom());
            g.pose().pushPose();
            g.pose().translate(0, -scroll, 0);
            for (var block : blocks) {
                if (block.top + block.height <= region.y() + scroll || block.top >= region.bottom() + scroll) continue;
                block.draw.accept(g);
                if (block.press != null && region.contains(mx, my) && my + scroll >= block.top && my + scroll < block.top + block.height) {
                    PlanSurface.button(g, region.x(), block.top, region.w() - 4, block.height, PlanUiDraw.withAlpha(Color.ACCENT.value(), 0x1C), PlanUiDraw.withAlpha(Color.ACCENT.value(), 0x77));
                }
            }
            g.pose().popPose();
            g.disableScissor();
        }
        var doc = document();
        ControlCenterChrome.drawScrollbar(g, doc.right() - 3, doc.y(), doc.h(), scroll, limit);
    }

    private UiRect consoleBody() { return layout.console().inset(9, 6, 5, 6); }
    private UiRect document() { return technical ? consoleBody() : layout.detail(); }

    private void renderConsole(GuiGraphics g) {
        UiRect box = layout.console(), inner = consoleBody();
        strong(g, ui("full"), box.x(), box.y() - 19, box.w() - 110, Color.TEXT.value());
        PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), Color.BACKGROUND.value(), Color.BORDER.value());
        g.enableScissor(inner.x(), inner.y(), inner.right(), inner.bottom());
        for (int i = scroll / LINE; i < text.size() && i * LINE < scroll + inner.h(); i++) {
            var line = text.get(i);
            g.drawString(font, line.text(), inner.x(), inner.y() + i * LINE - scroll, line.ink().value(), false);
        }
        g.disableScissor();
    }

    private void renderRail(GuiGraphics g, int mx, int my) {
        UiRect rail = layout.rail(), list = layout.list();
        int total = cause.abnormalNodes().size();
        g.fill(rail.x() + 1, rail.y() + 1, rail.right(), rail.bottom(), Color.PANEL.value());
        PlanSurface.line(g, rail.right(), rail.y(), rail.right(), rail.bottom(), Color.BORDER.value());
        String header = msg("section.steps");
        strong(g, header, list.x() + 3, rail.y() + 11, list.w() - 33, Color.TEXT.value());
        int x = list.x() + Math.min(list.w() - 28, font.width(header) + 9);
        String number = String.valueOf(total);
        PlanSurface.button(g, x, rail.y() + 8, font.width(number) + 7, 14, Color.SURFACE.value(), 0);
        g.drawString(font, number, x + 4, rail.y() + 11, Color.MUTED.value(), false);
        int over = layout.indexAt(mx, my, railScroll, steps.size());
        g.enableScissor(list.x(), list.y(), list.right(), list.bottom());
        for (int i = railScroll / layout.stride(); i < steps.size(); i++) {
            UiRect r = layout.card(i, railScroll);
            if (r.y() >= list.bottom()) break;
            Step step = steps.get(i);
            boolean failed = step.node.state() == NodeState.FAILED, picked = selected == i;
            int fill = picked ? failed ? PlanUiDraw.blend(Color.SURFACE.value(), Color.ERROR.value(), .11f) : Color.SELECTED.value()
                    : (i == over ? Color.HOVER : Color.SURFACE).value();
            int border = picked && failed ? Color.ERROR.value() : (picked || i == over ? Color.ACTIVE_BORDER : Color.BORDER).value();
            PlanSurface.card(g, r.x(), r.y(), r.w(), r.h(), fill, border, false);
            int mid = r.y() + r.h() / 2;
            PlanSurface.button(g, r.x() + 6, mid - 11, 22, 22, Color.BACKGROUND.value(), Color.BORDER.value());
            if (!step.output.isEmpty()) FluidTokenRenderer.render(g, step.output, r.x() + 9, mid - 8);
            int tx = r.x() + 34, width = r.w() - 50;
            strong(g, step.name, tx, mid - 11, width, Color.TEXT.value());
            g.drawString(font, fitText(font, step.label, width), tx, mid + 3, (failed ? Color.ERROR : Color.MUTED).value(), false);
            PlanControlIcon.CHEVRON_RIGHT.paint(g, r.right() - 9, mid, 8, picked ? failed
                    ? Color.ERROR.value() : Color.ACCENT.value() : Color.MUTED.value());
            if (i == over) {
                if (mx < tx) hovered = step.output;
                else if (font.width(step.name) > width || font.width(step.label) > width) tooltip = step.name + " · " + step.label;
            }
        }
        if (total != steps.size() || total == 0) {
            var y = layout.card(steps.size(), railScroll).y() + 3;
            var note = Component.translatable(PREFIX + (total == 0 ? "no_step" : "omitted"), total - steps.size());
            for (var line : font.split(note, list.w() - 6)) {
                g.drawString(font, line, list.x() + 2, y, Color.MUTED.value(), false);
                y += LINE;
            }
        }
        g.disableScissor();
        ControlCenterChrome.drawScrollbar(g, list.right() - 3, list.y(), list.h(), railScroll, railLimit());
    }

    // 仅在选择或尺寸变化时预先折行并限制文本块数量。
    private void buildDetails() {
        blocks.clear();
        Step step = steps.isEmpty() ? null : steps.get(selected);
        var node = step == null ? null : step.node;
        boolean primary = selected == 0, failure = primary || node.state() == NodeState.FAILED;
        int x = layout.detail().x(), w = layout.detail().w() - 5, top = layout.detail().y() + 1;
        if (exportStatus != null) top = paragraph(top, exportStatus);
        String name = step == null ? cause.targetName().getString() : step.name;
        String count = step == null || step.progress.isEmpty() ? "" : ui("progress") + "   " + step.progress;
        String elapsed = fitText(font, count, w / 2);
        int heading = top;
        blocks.add(new Block(top, 14, g -> {
            strong(g, name, x, heading + 1, w - font.width(elapsed) - 6, Color.TEXT.value());
            g.drawString(font, elapsed, x + w - font.width(elapsed), heading + 1, Color.MUTED.value(), false);
        }, null));
        top += 18;
        Component distinct = node == null ? null : cause.nodeDistinctReason(node);
        String reason = (!primary && distinct != null ? distinct : cause.headlineReasonText()).getString();
        var advice = new ArrayList<Component>();
        if (primary && distinct != null) advice.add(distinct);
        advice.add(primary ? cause.adviceText() : Component.translatable(CraftFailureDiagnosis.hintKey(node.reason())));
        if (primary) CraftFailureReport.addEvidence(advice, snapshot.reason(), snapshot.technicalDetail(), false);
        if (node != null) CraftFailureReport.addEvidence(advice, node.reason(), node.technicalDetail(), false);
        int wrap = w - 34;
        var headlines = font.split(Component.literal(reason), wrap);
        var lines = advice.stream().distinct().flatMap(c -> font.split(c, wrap).stream()).toList();
        int boxTop = top, height = 18 + LINE * (lines.size() + headlines.size());
        blocks.add(new Block(top, height, g -> {
            int ink = (failure ? Color.ERROR : Color.ACCENT).value();
            PlanSurface.button(g, x, boxTop, w, height, PlanUiDraw.withAlpha((failure ? Color.ERROR : Color.ACCENT).value(), 0x19),
                    PlanUiDraw.withAlpha((failure ? Color.ERROR : Color.ACCENT).value(), 0x65));
            (failure ? PlanControlIcon.ALERT : PlanControlIcon.CLOCK).paint(g, x + 13, boxTop + 13, 11, ink);
            int y = boxTop + 8;
            for (var line : headlines) {
                g.drawString(font, line, x + 25, y, ink, false);
                y += LINE;
            }
            y += 3;
            for (var line : lines) {
                g.drawString(font, line, x + 25, y, Color.TEXT.value(), false);
                y += LINE;
            }
        }, null));
        top += height;
        if (node == null && !networkName.isEmpty()) {
            top = section(top, msg("server_snapshot"));
            top = row(top, ItemStack.EMPTY, networkName, Component.translatable("rsi.progress.status.failed").getString(),
                    PlanControlIcon.STORAGE, null);
        } else if (node != null) {
            top = addMachine(top, node);
            if (!node.waitingInputs().isEmpty() || node.waitingInputsTruncated()) {
                top = section(top, ui("inputs"));
                for (var input : node.waitingInputs()) {
                    int producer = input.producerNodeId();
                    int link = -1;
                    for (int i = 0; i < steps.size(); i++) if (steps.get(i).node.nodeId() == producer) link = i;
                    int destination = link;
                    String src = producer < 0 ? msg("input_external") : msg("input_step", producer + 1);
                    ItemStack material = input.material();
                    top = row(top, material, itemName(material), src + "   " + ui("missing",
                            FluidTokenRenderer.compactQuantity(material, input.quantity())), PlanControlIcon.CHEVRON_RIGHT,
                            destination < 0 || destination == selected ? null : () -> select(destination));
                }
                if (node.waitingInputsTruncated()) top = paragraph(top, Component.translatable(PREFIX + "waiting_inputs_truncated"));
            } else if (snapshot.timing().known()) {
                top = section(top, ui("activity"));
                top = row(top, ItemStack.EMPTY, ui("idle", duration(snapshot.timing().sinceProgressMillis())),
                        msg("step_state." + node.state().name().toLowerCase(Locale.ROOT)), PlanControlIcon.CLOCK, null);
            }
            if (!primary && cause.primaryStep() != null) {
                int y = top + 5;
                blocks.add(new Block(y, 19, g -> {
                    PlanControlIcon.LOCATE.paint(g, x + 9, y + 9, 10, Color.ACCENT.value());
                    strong(g, ui("locate"), x + 19, y + 5, w - 22, Color.ACCENT.value());
                }, () -> select(0)));
                top = y + 20;
            }
        }
        limit = Math.max(0, top - layout.detail().bottom());
    }

    private int paragraph(int top, Component component) {
        var lines = wrapReport(component, layout.detail().w() - 8);
        int height = LINE * lines.size() + 4;
        blocks.add(new Block(top, height, g -> {
            int y = top;
            for (var line : lines) {
                g.drawString(font, line.text(), layout.detail().x(), y, line.ink().value(), false);
                y += LINE;
            }
        }, null));
        return top + height;
    }

    private int section(int top, String title) {
        blocks.add(new Block(top, 24, g -> strong(g, title, layout.detail().x(), top + 10,
                layout.detail().w() - 5, Color.TEXT.value()), null));
        return top + 24;
    }

    private int addMachine(int top, NodeProgress node) {
        String location = node.machineLabel();
        boolean generic = location.isBlank() && "generic".equals(node.modTypeId());
        top = section(top, ui(generic ? "method" : "machine"));
        if (generic) return row(top, new ItemStack(Items.CRAFTING_TABLE), ui("generic"), ui("no_machine"),
                PlanControlIcon.CRAFT, null);
        String name = MachineDisplayNameResolver.displayName(node.modTypeId(), node.recipeId(), location).getString();
        var pos = MachineDisplayNameResolver.parseLocation(location);
        var binding = pos == null ? null : BindingCache.getInstance().getByLocation(pos);
        ItemStack icon = binding == null || binding.displayStack() == null ? ItemStack.EMPTY : binding.displayStack().copy();
        String value = location.isBlank() ? msg("machine_unknown") : CraftFailureDiagnosis.machineLocation(location).getString();
        String copy = pos == null ? "" : pos.pos().toShortString();
        return row(top, icon, name, value, PlanControlIcon.COPY,
                copy.isBlank() ? null : () -> copyToClipboard.accept(copy));
    }

    private final Consumer<String> copyToClipboard;

    private int row(int top, ItemStack icon, String name, String value, PlanControlIcon glyph, Runnable press) {
        int x = layout.detail().x(), w = layout.detail().w() - 5;
        boolean pin = press != null && glyph == PlanControlIcon.COPY;
        boolean stacked = font.width(name) + font.width(value) + (pin ? 79 : 66) > w;
        int height = stacked ? 35 : 28;
        String right = fitText(font, value, w - (pin ? 78 : 65));
        int end = x + w - (press == null ? 8 : 22);
        int rx = end - font.width(right);
        String left = fitText(font, name, (stacked ? end : rx - 5) - x - 29);
        blocks.add(new Block(top, height, g -> {
            PlanSurface.button(g, x, top, w, height, Color.SURFACE.value(), Color.BORDER.value());
            int mid = top + height / 2;
            if (!icon.isEmpty()) FluidTokenRenderer.render(g, icon, x + 6, mid - 8);
            else (glyph == PlanControlIcon.COPY ? PlanControlIcon.MACHINE : glyph).paint(g, x + 14, mid, 11, Color.MUTED.value());
            strong(g, left, x + 29, mid - (stacked ? 11 : 4), w - 34, Color.TEXT.value());
            if (pin) PlanControlIcon.PIN.paint(g, rx - 8, mid + (stacked ? 7 : 0), 9, Color.MUTED.value());
            g.drawString(font, right, rx, mid + (stacked ? 3 : -4),
                    (glyph == PlanControlIcon.CHEVRON_RIGHT ? Color.ERROR : Color.MUTED).value(), false);
            if (press != null) glyph.paint(g, x + w - 11, mid, 10, Color.ACCENT.value());
            if (layout.detail().contains(pointerX, pointerY) && pointerY + scroll >= top && pointerY + scroll < top + height) {
                if (!icon.isEmpty() && pointerX < x + 28) hovered = icon;
                else if (!name.equals(left) || !value.equals(right)) tooltip = name + " · " + value;
                else if (press != null && glyph == PlanControlIcon.COPY) tooltip = ui("copy_position");
            }
        }, press));
        return top + height + 4;
    }

    private int pointerX, pointerY;

    void tooltip(GuiGraphics g, int mx, int my) {
        if (!hovered.isEmpty()) g.renderTooltip(font, hovered, mx, my);
        else if (tooltip != null) g.renderTooltip(font, Component.literal(tooltip), mx, my);
    }

    private void select(int index) {
        if (index < 0 || index >= steps.size()) return;
        selected = index;
        scroll = 0;
        UiRect card = layout.card(index, railScroll), list = layout.list();
        if (card.y() < list.y()) railScroll = index * layout.stride();
        if (card.bottom() > list.bottom()) railScroll += card.bottom() - list.bottom();
        buildDetails();
    }

    void step(int delta) { if (!technical) select(selected + delta); }
    void scroll(int delta) { scroll = (int) Math.max(0L, Math.min(limit, (long) scroll + delta)); }
    int page() { return document().h(); }

    boolean wheel(double x, double y, double delta) {
        if (!technical && layout.rail().contains(x, y) && railLimit() > 0) {
            railScroll = Math.max(0, Math.min(railLimit(), railScroll - (int) Math.signum(delta) * layout.stride()));
        } else scroll(-(int) Math.signum(delta) * 3 * LINE);
        return true;
    }

    boolean click(double x, double y) {
        dragRail = !technical && layout.rail().contains(x, y);
        UiRect area = dragRail ? layout.list() : document();
        int maximum = dragRail ? railLimit() : limit;
        if (maximum > 0 && area.contains(x, y) && x >= area.right() - 5) {
            int offset = dragRail ? railScroll : scroll;
            int h = FailureLayout.thumbHeight(area.h(), maximum);
            int grab = (int) y - area.y() - (area.h() - h) * offset / maximum;
            drag = grab >= 0 && grab < h ? grab : h / 2;
            return grab >= 0 && grab < h || drag(y);
        }
        if (technical) return false;
        if (dragRail) {
            select(layout.indexAt(x, y, railScroll, steps.size()));
            return true;
        }
        if (area.contains(x, y)) {
            for (Block b : blocks) if (b.press != null && y + scroll >= b.top && y + scroll < b.top + b.height) {
                b.press.run();
                return true;
            }
        }
        return false;
    }

    boolean drag(double y) {
        if (drag < 0) return false;
        UiRect area = dragRail ? layout.list() : document();
        int offset = FailureLayout.thumbOffset((int) y - area.y() - drag, area.h(), dragRail ? railLimit() : limit);
        if (dragRail) railScroll = offset;
        else scroll = offset;
        return true;
    }

    void release() { drag = -1; }
}
