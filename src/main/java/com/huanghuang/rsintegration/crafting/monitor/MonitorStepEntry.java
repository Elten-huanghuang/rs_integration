package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.util.PinyinUtil;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.RandomAccess;
import java.util.function.Supplier;

/** 仅消费已经同步的数据。RS 数量是材料量，RSI 节点数量是加工次数，两者不混用。 */
public record MonitorStepEntry(String key, int elementIndex, ItemStack item, FluidStack fluid,
                               Component title, Component state, Component counts, Component machine, List<Component> tooltip,
                               String searchText, int priority, boolean active, double completedFraction) {

    public static List<MonitorStepEntry> forRsi(CraftProgressSnapshot snapshot) {
        var entries = new ArrayList<MonitorStepEntry>();
        for (int index = 0; index < snapshot.nodes().size(); index++) {
            var node = snapshot.nodes().get(index);
            ItemStack item = node.displayOutput();
            Component title = item.isEmpty() ? Component.literal(node.recipeId()) : item.getHoverName();
            Component state = Component.translatable(node.draining() ? "rsi.monitor.draining"
                    : node.reason() != CraftProgressSnapshot.Reason.NONE ? node.reason().translationKey()
                    : "rsi.progress.step.state." + node.state().name().toLowerCase(Locale.ROOT));
            if (!node.draining() && (node.reason() == CraftProgressSnapshot.Reason.NONE
                    || node.reason() == CraftProgressSnapshot.Reason.WAITING_MATERIALS) && !node.waitingInputs().isEmpty()) {
                state = MonitorDependencyDetails.waitingLabel(node.waitingInputs().get(0));
            }
            long pending = Math.max(0L, (long) node.totalOperations() - node.completedOperations() - node.runningOperations());
            boolean nativePattern = MonitorDependencyDetails.nativePattern(node);
            // 原生叶的 operation 始终是一项；物品实收进度只读取服务端已有本地化详情，
            // 不把加工次数、预估产量或计算百分比换算为父图已交付的件数。
            Component receipt = nativePattern ? CraftFailureUserReason.extract(node.technicalDetail()).userReason() : null;
            boolean hasReceipt = receipt != null && receipt.getContents() instanceof TranslatableContents text
                    && text.getKey().startsWith("rsi.monitor.native.");
            Component counts = nativePattern ? (hasReceipt ? receipt : Component.empty())
                    : Component.translatable("rsi.monitor.step_counts", node.completedOperations(),
                            node.totalOperations(), node.runningOperations());
            boolean active = node.draining() || node.runningOperations() > 0 || switch (node.state()) {
                case SUCCEEDED, CANCELLED -> false;
                default -> true;
            };
            int rank = MonitorDiagnostics.priority(node);
            ChatFormatting accent = rank == 0 ? ChatFormatting.RED
                    : rank == 1 ? ChatFormatting.AQUA
                    : active ? ChatFormatting.GOLD : ChatFormatting.GREEN;
            String machineLabel = node.machineLabel();
            Component machineName = nativePattern ? SharedText.machineTypeName(PatternLeaf.MOD_TYPE)
                    : MachineDisplayNameResolver.displayName(node.modTypeId(), node.recipeId(), machineLabel);
            Component machine;
            Component location = SharedText.machineLocation(machineLabel);
            if (nativePattern) {
                machine = machineName;
            } else if (machineLabel.isBlank()) {
                machine = "generic".equals(node.modTypeId()) ? machineName
                        : Component.translatable("rsi.monitor.machine_unassigned", machineName);
            } else {
                String position = machineLabel.substring(machineLabel.indexOf('@') + 1).strip();
                boolean candidate = node.state() == CraftProgressSnapshot.NodeState.READY
                        || node.state() == CraftProgressSnapshot.NodeState.BLOCKED;
                machine = candidate ? Component.translatable("rsi.monitor.machine_candidate", machineName, position)
                        : SharedText.DETAIL_PAIR.text(machineName, position);
            }
            // 仅在真正悬停读取时才构造多行 Tooltip，避免每次快照刷新为数千未悬停步骤分配上万 Component。
            Component finalState = state;
            List<Component> lazyTooltip = new LazyComponentList(() -> {
                var tooltip = new ArrayList<Component>(8 + node.waitingInputs().size());
                tooltip.add(title.copy().withStyle(accent));
                tooltip.add(finalState.copy().withStyle(accent));
                if (!nativePattern || hasReceipt) tooltip.add(counts.copy().withStyle(ChatFormatting.WHITE));
                if (!nativePattern) tooltip.add(Component.translatable("rsi.monitor.pending_operations", pending).withStyle(ChatFormatting.GRAY));
                tooltip.add(machine.copy().withStyle(ChatFormatting.GRAY));
                if (!nativePattern && !machineLabel.isBlank()) tooltip.add(location.copy().withStyle(ChatFormatting.GRAY));
                Component detailText = CraftFailureUserReason.displayText(hasReceipt
                        ? CraftFailureUserReason.extract(node.technicalDetail()).rawTechnicalDetail()
                        : node.technicalDetail());
                if (detailText != null) {
                    tooltip.add(detailText.copy()
                            .withStyle(rank == 0 ? ChatFormatting.RED : ChatFormatting.GRAY));
                }
                for (var input : node.waitingInputs()) {
                    tooltip.add(MonitorDependencyDetails.waitingLabel(input).copy().withStyle(ChatFormatting.GOLD));
                }
                if (!nativePattern && node.machineProgress().known()) {
                    tooltip.add(Component.translatable("rsi.monitor.cycle.progress", node.machineProgress().percent())
                            .withStyle(ChatFormatting.AQUA));
                }
                tooltip.add(PlanTooltips.hint("rsi.monitor.wait.open_hint"));
                return List.copyOf(tooltip);
            });
            entries.add(new MonitorStepEntry("node:" + node.nodeId(), index, item, FluidStack.EMPTY,
                    title, finalState, counts, machine, lazyTooltip, title.getString() + " " + node.recipeId()
                    + " " + node.modTypeId() + " " + machineName.getString() + " " + machineLabel + " " + location.getString()
                    + " " + finalState.getString(), rank, active,
                    nativePattern ? (node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED ? 1.0 : 0.0)
                            : node.totalOperations() > 0 ? (double) node.completedOperations() / node.totalOperations() : -1));
        }
        return List.copyOf(entries);
    }

    public static List<MonitorStepEntry> filter(List<MonitorStepEntry> source, String query, boolean onlyActive) {
        return filterInOrder(source, query, onlyActive).stream()
                .sorted(Comparator.comparingInt(MonitorStepEntry::priority)).toList();
    }

    public static List<MonitorStepEntry> filterInOrder(List<MonitorStepEntry> source, String query, boolean onlyActive) {
        String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return onlyActive ? source.stream().filter(MonitorStepEntry::active).toList() : List.copyOf(source);
        }
        String[] terms = normalized.split("\\s+");
        return source.stream()
                .filter(entry -> !onlyActive || entry.active())
                .filter(entry -> matchesSearch(entry.searchText(), terms))
                .toList();
    }

    private static boolean matchesSearch(String rawText, String[] terms) {
        String lower = rawText == null ? "" : rawText.toLowerCase(Locale.ROOT);
        PinyinUtil.SearchForms forms = null;
        for (String term : terms) {
            if (term.isEmpty() || lower.contains(term)) continue;
            if (forms == null) forms = PinyinUtil.searchForms(lower);
            if (!forms.full().contains(term) && !forms.initials().contains(term)) return false;
        }
        return true;
    }

    /** 惰性不可变提示列表：首次读取时才构造并缓存，避免批量快照分配未显示的 Tooltip。 */
    private static final class LazyComponentList extends AbstractList<Component> implements RandomAccess {
        private Supplier<List<Component>> factory;
        private List<Component> resolved;

        LazyComponentList(Supplier<List<Component>> factory) {
            this.factory = factory;
        }

        private List<Component> resolve() {
            if (resolved == null) {
                resolved = factory.get();
                factory = null;
            }
            return resolved;
        }

        @Override public Component get(int index) { return resolve().get(index); }
        @Override public int size() { return resolve().size(); }
    }

    /** 首次按重要程度排列；后续状态更新保留旧位置，新步骤追加到末尾。 */
    public static List<MonitorStepEntry> stabilize(List<MonitorStepEntry> previous, List<MonitorStepEntry> current) {
        var order = new HashMap<String, Integer>();
        for (int index = 0; index < previous.size(); index++) order.put(previous.get(index).key(), index);
        return current.stream().sorted(Comparator.comparingInt(entry -> order.getOrDefault(entry.key(), Integer.MAX_VALUE))).toList();
    }
}
