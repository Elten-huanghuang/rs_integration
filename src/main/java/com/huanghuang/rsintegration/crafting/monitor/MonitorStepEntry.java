package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.util.PinyinUtil;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;

/** 仅消费已经同步的数据。RS 数量是材料量，RSI 节点数量是加工次数，两者不混用。 */
public record MonitorStepEntry(String key, int elementIndex, ItemStack item, FluidStack fluid,
                               Component title, Component state, Component counts, Component machine, List<Component> tooltip,
                               String searchText, int priority, boolean active, double completedFraction) {
    public static List<MonitorStepEntry> forRsi(CraftProgressSnapshot snapshot) {
        return forRsi(snapshot, null, List.of());
    }

    /** Most progress packets change just one node. Never reuse an entry when its snapshot index moved. */
    static List<MonitorStepEntry> forRsi(CraftProgressSnapshot snapshot, CraftProgressSnapshot previous,
                                         List<MonitorStepEntry> previousEntries) {
        int size = snapshot.nodes().size();
        MonitorStepEntry[] unchanged = previous == null ? null : new MonitorStepEntry[size];
        if (unchanged != null) {
            for (var entry : previousEntries) {
                int i = entry.elementIndex();
                if (i >= 0 && i < size && i < previous.nodes().size()
                        && snapshot.nodes().get(i).equals(previous.nodes().get(i))) {
                    unchanged[i] = entry;
                }
            }
        }
        var entries = new ArrayList<MonitorStepEntry>(size);
        for (int index = 0; index < snapshot.nodes().size(); index++) {
            if (unchanged != null && unchanged[index] != null) {
                entries.add(unchanged[index]);
                continue;
            }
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
            Component counts = Component.translatable("rsi.monitor.step_counts", node.completedOperations(),
                    node.totalOperations(), node.runningOperations());
            boolean active = node.draining() || node.runningOperations() > 0 || switch (node.state()) {
                case SUCCEEDED, CANCELLED -> false;
                default -> true;
            };
            int rank = MonitorDiagnostics.priority(node);
            ChatFormatting accent = rank == 0 ? ChatFormatting.RED
                    : rank == 1 ? ChatFormatting.AQUA
                    : active ? ChatFormatting.GOLD : ChatFormatting.GREEN;
            var tooltip = new ArrayList<Component>();
            tooltip.add(title.copy().withStyle(accent));
            tooltip.add(state.copy().withStyle(accent));
            tooltip.add(counts.copy().withStyle(ChatFormatting.WHITE));
            tooltip.add(Component.translatable("rsi.monitor.pending_operations", pending).withStyle(ChatFormatting.GRAY));
            String machineLabel = node.machineLabel();
            Component machineName = MachineDisplayNameResolver.displayName(node.modTypeId(), node.recipeId(), machineLabel);
            Component machine;
            Component location = SharedText.machineLocation(machineLabel);
            if (machineLabel.isBlank()) {
                machine = "generic".equals(node.modTypeId()) ? machineName
                        : Component.translatable("rsi.monitor.machine_unassigned", machineName);
            } else {
                String position = machineLabel.substring(machineLabel.indexOf('@') + 1).strip();
                boolean candidate = node.state() == CraftProgressSnapshot.NodeState.READY
                        || node.state() == CraftProgressSnapshot.NodeState.BLOCKED;
                machine = candidate ? Component.translatable("rsi.monitor.machine_candidate", machineName, position)
                        : SharedText.DETAIL_PAIR.text(machineName, position);
            }
            tooltip.add(machine.copy().withStyle(ChatFormatting.GRAY));
            if (!machineLabel.isBlank()) tooltip.add(location.copy().withStyle(ChatFormatting.GRAY));
            Component detailText = CraftFailureUserReason.displayText(node.technicalDetail());
            if (detailText != null) {
                tooltip.add(detailText.copy()
                        .withStyle(rank == 0 ? ChatFormatting.RED : ChatFormatting.GRAY));
            }
            for (var input : node.waitingInputs()) {
                tooltip.add(MonitorDependencyDetails.waitingLabel(input).copy().withStyle(ChatFormatting.GOLD));
            }
            if (node.machineProgress().known()) {
                tooltip.add(Component.translatable("rsi.monitor.cycle.progress", node.machineProgress().percent())
                        .withStyle(ChatFormatting.AQUA));
            }
            tooltip.add(PlanTooltips.hint("rsi.monitor.wait.open_hint"));
            String visibleStatus = rank == 3 && !node.waitingInputs().isEmpty() ? "wait_step"
                    : rank == 1 && node.machineProgress().known() && !node.draining() ? "processing" : null;
            entries.add(new MonitorStepEntry("node:" + node.nodeId(), index, item, FluidStack.EMPTY,
                    title, state, counts, machine, List.copyOf(tooltip), title.getString() + " " + node.recipeId()
                    + " " + node.modTypeId() + " " + machineName.getString() + " " + machineLabel + " " + location.getString()
                    + " " + state.getString() + (visibleStatus == null ? ""
                    : " " + Component.translatable("rsi.monitor.center." + visibleStatus).getString()), rank, active,
                    node.totalOperations() > 0 ? (double) node.completedOperations() / node.totalOperations() : -1));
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
        String pinyin = null;
        String initials = null;
        for (String term : terms) {
            if (term.isEmpty() || lower.contains(term)) continue;
            if (pinyin == null) {
                pinyin = PinyinUtil.toPinyin(lower);
                initials = PinyinUtil.toPinyinInitials(lower);
            }
            if (!pinyin.contains(term) && !initials.contains(term)) return false;
        }
        return true;
    }

    /** 首次按重要程度排列；后续状态更新保留旧位置，新步骤追加到末尾。 */
    public static List<MonitorStepEntry> stabilize(List<MonitorStepEntry> previous, List<MonitorStepEntry> current) {
        var order = new HashMap<String, Integer>();
        for (int index = 0; index < previous.size(); index++) order.put(previous.get(index).key(), index);
        return current.stream().sorted(Comparator.comparingInt(entry -> order.getOrDefault(entry.key(), Integer.MAX_VALUE))).toList();
    }
}
