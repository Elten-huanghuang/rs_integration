package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.AbstractList;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;

public record PlanResponse(
        boolean success,
        String targetName,
        ItemStack targetResult,
        List<PlanStep> steps,
        Map<IngredientKey, Availability> materials,
        List<String> missing,
        String recipeId,  // for confirm execution
        @Nullable String executionModTypeId,  // non-null → route to mod-specific handler on confirm
        @Nullable String executionDim,        // machine dimension for mod recipes (ResourceLocation string)
        int executionPosX,
        int executionPosY,
        int executionPosZ,
        // 专用服务端不加载模组语言文件，警告必须保留为 Component，由客户端翻译。
        List<Component> modWarnings,
        int repeatCount,
        // ── Embers Alchemy pedestal layout (null/missing when not applicable) ──
        @Nullable int[] embersCode,           // code[i] = aspect index for pedestal i
        @Nullable Component[] embersAspectNames, // aspect item names (per code index), resolved client-side
        @Nullable Component[] embersInputNames,  // input item names (per pedestal), resolved client-side
        long embersSeed,                      // world seed used for calculation (0 = not set)
        boolean embersCanInfer,               // true when an alchemy tablet is bound
        boolean embersCodeFromCache,          // true when embersCode was loaded from KnownCodeSavedData (previously inferred)
        boolean executionMachineSupportsGui,  // true when the bound execution machine supports remote GUI
        @Nullable ItemStack baseItem,         // JEI-provided base item for FA ApplyModifierRecipe prefill
        Set<String> boundMachineTypes,        // v3.4 availability passport: modType ids of machines the player has bound
        Map<IngredientKey, Long> leftovers, // overproduction keyed by exact item+NBT
        @Nullable ItemStack clickedOutput,    // JEI ghost-output the player clicked (NBT-variant target, e.g. WR leveled book)
        @Nullable PlanGraphView graph,         // server-authored DAG view; null on legacy/fallback plans
        boolean executionBlocked,              // hard prerequisite failure, independent of material availability
        List<MachineCandidateView> machineCandidates,
        Map<ResourceLocation, StepIssue> stepIssues,
        @Nullable StorageReference storageReference,
        List<StorageNetworkDescriptor> storageNetworks,
        PlanOutcome outcome,
        List<IntegrationDiagnostic> diagnostics
) {
    public PlanResponse {
        if (steps instanceof GraphCards cards) {
            if (cards.graph != graph) throw new IllegalArgumentException("卡片投影与预览图不符");
        } else {
            steps = graph == null || graph.nodes().isEmpty() ? List.copyOf(steps) : new GraphCards(graph, steps);
        }
        machineCandidates = machineCandidates == null ? List.of() : List.copyOf(machineCandidates);
        stepIssues = stepIssues == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(stepIssues));
        storageNetworks = storageNetworks == null ? List.of() : List.copyOf(storageNetworks);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        if (outcome == null) {
            boolean hasShortage = materials != null && materials.values().stream()
                    .anyMatch(availability -> availability != null && availability.missingCount() > 0);
            outcome = PlanOutcome.infer(success, hasShortage, missing, executionBlocked);
        }
    }

    /** 返回用于客户端名称、图标和提示展示的副本，避免模组渲染或提示原地写入默认 NBT 污染确认目标。 */
    public ItemStack displayTargetResult() {
        return targetResult == null || targetResult.isEmpty() ? ItemStack.EMPTY : targetResult.copy();
    }

    /** 草稿只汇总已分配的外部材料，不把未结算的需求提示当成缺料。 */
    static Map<IngredientKey, Availability> completedAllocations(
            @Nullable PlanGraphView graph, Map<StackKey, Long> snapshotStock) {
        if (graph == null) return Map.of();
        Map<IngredientKey, Long> needed = new LinkedHashMap<>();
        graph.visitInitialAllocations((stack, count) -> {
            if (stack == null || stack.isEmpty() || count <= 0L) return;
            needed.merge(IngredientKey.of(stack), count,
                    SaturatingLongMath::add);
        });
        Map<IngredientKey, Long> extensionAmounts = graph.extensionAmounts();
        Map<IngredientKey, Availability> materials = new LinkedHashMap<>();
        needed.forEach((key, count) -> {
            long available = SaturatingLongMath.add(
                    snapshotStock.getOrDefault(StackKey.of(key.stack(1), true), 0L),
                    extensionAmounts.getOrDefault(key, 0L));
            materials.put(key, new Availability(count, available, 0L));
        });
        return Collections.unmodifiableMap(materials);
    }

    /** 预算耗尽时保留目标、重算参数、已完成的展示图和已结算材料。 */
    public static PlanResponse incomplete(ResourceLocation recipe, ItemStack output, int repeat,
                                          @Nullable ResourceLocation dimension, @Nullable BlockPos position,
                                          @Nullable ItemStack base, @Nullable ItemStack clicked,
                                          @Nullable StorageReference storage, @Nullable PlanGraphView graph,
                                          Map<StackKey, Long> snapshotStock,
                                          IntegrationDiagnostic diagnostic) {
        return new PlanResponse(false, "", output.copy(),
                List.of(new PlanStep(recipe, output.copy(), repeat, List.of())),
                completedAllocations(graph, snapshotStock), List.of(), recipe.toString(),
                null, dimension == null ? null : dimension.toString(),
                position == null ? 0 : position.getX(), position == null ? 0 : position.getY(),
                position == null ? 0 : position.getZ(), List.of(), repeat,
                null, null, null, 0L, false, false, false, base, Set.of(), Map.of(), clicked,
                graph, true, List.of(), Map.of(), storage, List.of(),
                diagnostic.code() == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE
                        ? PlanOutcome.UNSUPPORTED_SEMANTICS : PlanOutcome.BUDGET_EXHAUSTED,
                List.of(diagnostic));
    }

    /** 图内卡片按拓扑顺序投影；图外目标、额外阶段或无图轨迹才独立传输。 */
    public List<PlanStep> standaloneSteps() {
        return steps instanceof GraphCards cards ? cards.extra : steps;
    }

    private static final class GraphCards extends AbstractList<PlanStep> {
        private final PlanGraphView graph;
        private final List<PlanGraphView.NodeView> ordered;
        private final List<PlanStep> extra;

        private GraphCards(PlanGraphView graph, List<PlanStep> extra) {
            this.graph = graph;
            Map<Integer, PlanGraphView.NodeView> byId = new HashMap<>();
            for (var node : graph.nodes()) byId.put(node.nodeId(), node);
            ordered = graph.topologicalOrder().stream().map(id -> {
                var node = byId.remove(id);
                if (node == null) throw new IllegalArgumentException("拓扑顺序包含重复或不存在的节点：" + id);
                return node;
            }).toList();
            if (!byId.isEmpty() || ordered.size() != graph.nodes().size())
                throw new IllegalArgumentException("拓扑顺序与预览节点不符");
            this.extra = List.copyOf(extra);
        }

        @Override public int size() { return ordered.size() + extra.size(); }
        @Override public PlanStep get(int i) {
            return i < ordered.size() ? ordered.get(i).asPlanStep() : extra.get(i - ordered.size());
        }
    }

    /** 兼容旧调用：根据现有布尔字段和缺料信息推断终态。 */
    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId, @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount,
                        @Nullable int[] embersCode, @Nullable Component[] embersAspectNames,
                        @Nullable Component[] embersInputNames, long embersSeed,
                        boolean embersCanInfer, boolean embersCodeFromCache,
                        boolean executionMachineSupportsGui, @Nullable ItemStack baseItem,
                        Set<String> boundMachineTypes, Map<IngredientKey, Long> leftovers,
                        @Nullable ItemStack clickedOutput, @Nullable PlanGraphView graph,
                        boolean executionBlocked, List<MachineCandidateView> machineCandidates,
                        Map<ResourceLocation, StepIssue> stepIssues,
                        @Nullable StorageReference storageReference,
                        List<StorageNetworkDescriptor> storageNetworks) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount, embersCode, embersAspectNames, embersInputNames,
                embersSeed, embersCanInfer, embersCodeFromCache, executionMachineSupportsGui,
                baseItem, boundMachineTypes, leftovers, clickedOutput, graph, executionBlocked,
                machineCandidates, stepIssues, storageReference, storageNetworks, null, List.of());
    }

    /** 错误响应和无目标计划的便捷构造。 */
    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId, List<Component> modWarnings,
                        int repeatCount, PlanOutcome outcome,
                        List<IntegrationDiagnostic> diagnostics) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                null, null, 0, 0, 0, modWarnings, repeatCount,
                null, null, null, 0L, false, false, false, null,
                Collections.emptySet(), Collections.emptyMap(), null, null,
                outcome == PlanOutcome.RUNTIME_UNAVAILABLE, List.of(), Map.of(), null,
                List.of(), outcome, diagnostics);
    }

    public record StepIssue(List<Component> warnings, boolean blocked) {
        public StepIssue {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public boolean requiresMaterialReplan() {
        return outcome == PlanOutcome.MISSING_INPUTS
                || !success && (!missing.isEmpty() || graph != null && graph.hasUnresolvedDemands()
                        || materials.values().stream().anyMatch(material -> material.missingCount() > 0));
    }

    public boolean isQuestSubmission() {
        return recipeId != null && QuestSubmissionTargetIds.isQuestSubmission(ResourceLocation.tryParse(recipeId));
    }

    /** FTB 提交还需检查任务进度、过滤器和钱包，固定物品库存同步无法覆盖，提交时由服务端重新核对。 */
    public boolean supportsLiveInventory() {
        return graph != null && recipeId != null && !recipeId.isEmpty()
                && !outcome.incomplete() && !isQuestSubmission()
                && !hasNativePatternPreview();
    }

    public boolean hasNativePatternPreview() {
        return diagnostics.stream().anyMatch(IntegrationDiagnostic::patternReadOnly);
    }

    /** 客户端可确认的路线；服务端仍需验证实际分配、库存和机器。 */
    public boolean canConfirmExecution() {
        if (executionBlocked || outcome.incomplete()
                || graph != null && graph.hasUnresolvedDemands()) return false;
        if (success) return outcome.ready();
        // 只有完整且仅因机器租用而等待的计划可以直接交给调度器。
        return outcome == PlanOutcome.RUNTIME_UNAVAILABLE && graph != null
                && !diagnostics.isEmpty()
                && diagnostics.stream().allMatch(diagnostic -> diagnostic.code() == IntegrationDiagnosticCode.MACHINES_LEASED)
                && !requiresMaterialReplan()
                && stepIssues.values().stream().noneMatch(StepIssue::blocked);
    }

    /** 仅替换展示材料视图，保持路线、机器条件和原始求解结论不变。 */
    public boolean embersInferenceSelected() {
        return embersCanInfer && steps.stream().anyMatch(step ->
                step.inferMode() && step.recipeId().toString().equals(recipeId));
    }

    public PlanResponse withMaterialAvailability(Map<IngredientKey, Availability> updated) {
        return new PlanResponse(success, targetName, targetResult, steps, updated, missing,
                recipeId, executionModTypeId, executionDim, executionPosX, executionPosY,
                executionPosZ, modWarnings, repeatCount, embersCode, embersAspectNames,
                embersInputNames, embersSeed, embersCanInfer, embersCodeFromCache,
                executionMachineSupportsGui, baseItem, boundMachineTypes, leftovers, clickedOutput,
                graph, executionBlocked, machineCandidates, stepIssues, storageReference,
                storageNetworks, outcome, diagnostics);
    }

    /** 仅替换展示诊断，不改变规划、材料账、成功状态或执行资格。 */
    public PlanResponse withDiagnostics(List<IntegrationDiagnostic> updated) {
        return new PlanResponse(success, targetName, targetResult, steps, materials, missing,
                recipeId, executionModTypeId, executionDim, executionPosX, executionPosY,
                executionPosZ, modWarnings, repeatCount, embersCode, embersAspectNames,
                embersInputNames, embersSeed, embersCanInfer, embersCodeFromCache,
                executionMachineSupportsGui, baseItem, boundMachineTypes, leftovers, clickedOutput,
                graph, executionBlocked, machineCandidates, stepIssues, storageReference,
                storageNetworks, outcome, updated);
    }

    /** 仅更新重复次数，保持已求解的任务预览结果不变。 */
    public PlanResponse withRepeatCount(int updatedRepeatCount) {
        return new PlanResponse(success, targetName, targetResult, steps, materials, missing,
                recipeId, executionModTypeId, executionDim, executionPosX, executionPosY,
                executionPosZ, modWarnings, updatedRepeatCount, embersCode, embersAspectNames,
                embersInputNames, embersSeed, embersCanInfer, embersCodeFromCache,
                executionMachineSupportsGui, baseItem, boundMachineTypes, leftovers, clickedOutput,
                graph, executionBlocked, machineCandidates, stepIssues, storageReference,
                storageNetworks, outcome, diagnostics);
    }

    /** 保留本次完整计算结果，明确告知实时库存仍在变化。 */
    public PlanResponse withInventoryChangeNotice() {
        List<Component> warnings = new ArrayList<>(modWarnings);
        warnings.add(Component.translatable("rsi.plan.warning.inventory_changing"));
        return new PlanResponse(success, targetName, targetResult, steps, materials, missing,
                recipeId, executionModTypeId, executionDim, executionPosX, executionPosY,
                executionPosZ, List.copyOf(warnings), repeatCount, embersCode, embersAspectNames,
                embersInputNames, embersSeed, embersCanInfer, embersCodeFromCache,
                executionMachineSupportsGui, baseItem, boundMachineTypes, leftovers, clickedOutput,
                graph, executionBlocked, machineCandidates, stepIssues, storageReference,
                storageNetworks, outcome, diagnostics);
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId, @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount,
                        @Nullable int[] embersCode, @Nullable Component[] embersAspectNames,
                        @Nullable Component[] embersInputNames, long embersSeed,
                        boolean embersCanInfer, boolean embersCodeFromCache,
                        boolean executionMachineSupportsGui, @Nullable ItemStack baseItem,
                        Set<String> boundMachineTypes, Map<IngredientKey, Long> leftovers,
                        @Nullable ItemStack clickedOutput, @Nullable PlanGraphView graph,
                        boolean executionBlocked, List<MachineCandidateView> machineCandidates) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount, embersCode, embersAspectNames, embersInputNames,
                embersSeed, embersCanInfer, embersCodeFromCache, executionMachineSupportsGui,
                baseItem, boundMachineTypes, leftovers, clickedOutput, graph, executionBlocked,
                machineCandidates, Map.of(), null, List.of());
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId, @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount,
                        @Nullable int[] embersCode, @Nullable Component[] embersAspectNames,
                        @Nullable Component[] embersInputNames, long embersSeed,
                        boolean embersCanInfer, boolean embersCodeFromCache,
                        boolean executionMachineSupportsGui, @Nullable ItemStack baseItem,
                        Set<String> boundMachineTypes, Map<IngredientKey, Long> leftovers,
                        @Nullable ItemStack clickedOutput, @Nullable PlanGraphView graph,
                        boolean executionBlocked, List<MachineCandidateView> machineCandidates,
                        Map<ResourceLocation, StepIssue> stepIssues) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount, embersCode, embersAspectNames, embersInputNames,
                embersSeed, embersCanInfer, embersCodeFromCache, executionMachineSupportsGui,
                baseItem, boundMachineTypes, leftovers, clickedOutput, graph, executionBlocked,
                machineCandidates, stepIssues, null, List.of());
    }

    public Availability availability(ItemStack stack) {
        Availability exact = materials.get(IngredientKey.of(stack));
        if (exact != null || !stack.hasTag()) return exact;
        // 配方树可能展示带 NBT 的库存变体，但只有非严格匹配的材料卡才允许回退到无 NBT 键。
        return materials.get(IngredientKey.of(new ItemStack(stack.getItem())));
    }

    public Availability availability(IngredientKey key) {
        Availability exact = materials.get(key);
        if (exact != null || !key.stack(1).hasTag()) return exact;
        return materials.get(IngredientKey.of(new ItemStack(key.item())));
    }

    /** 配方树总需求、实际库存和需从外部补足的净缺口分别计数。 */
    public record Availability(long needed, long available, long missingCount) {
        public Availability(long needed, long available) {
            this(needed, available, Math.max(0L, needed - available));
        }

        public Availability {
            if (missingCount < 0) throw new IllegalArgumentException("negative material shortage");
        }

        public boolean isEnough() { return available >= needed && missingCount == 0; }
        public boolean isPartial() { return available > 0 && available < needed; }
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId, @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount,
                        @Nullable int[] embersCode, @Nullable Component[] embersAspectNames,
                        @Nullable Component[] embersInputNames, long embersSeed,
                        boolean embersCanInfer, boolean embersCodeFromCache,
                        boolean executionMachineSupportsGui, @Nullable ItemStack baseItem,
                        Set<String> boundMachineTypes, Map<IngredientKey, Long> leftovers,
                        @Nullable ItemStack clickedOutput, @Nullable PlanGraphView graph) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount, embersCode, embersAspectNames, embersInputNames,
                embersSeed, embersCanInfer, embersCodeFromCache, executionMachineSupportsGui,
                baseItem, boundMachineTypes, leftovers, clickedOutput, graph, false, List.of(), Map.of(), null, List.of());
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId, @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount,
                        @Nullable int[] embersCode, @Nullable Component[] embersAspectNames,
                        @Nullable Component[] embersInputNames, long embersSeed,
                        boolean embersCanInfer, boolean embersCodeFromCache,
                        boolean executionMachineSupportsGui, @Nullable ItemStack baseItem,
                        Set<String> boundMachineTypes, Map<IngredientKey, Long> leftovers,
                        @Nullable ItemStack clickedOutput, @Nullable PlanGraphView graph,
                        boolean executionBlocked) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount, embersCode, embersAspectNames, embersInputNames,
                embersSeed, embersCanInfer, embersCodeFromCache, executionMachineSupportsGui,
                baseItem, boundMachineTypes, leftovers, clickedOutput, graph, executionBlocked,
                List.of(), Map.of(), null, List.of());
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                null, null, 0, 0, 0, Collections.emptyList(), 1,
                null, null, null, 0, false, false, false, null, Collections.emptySet(),
                Collections.emptyMap(), null, null, false, List.of(), Map.of(), null, List.of());
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId,
                        @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                Collections.emptyList(), 1,
                null, null, null, 0, false, false, false, null, Collections.emptySet(),
                Collections.emptyMap(), null, null, false, List.of(), Map.of(), null, List.of());
    }

    public PlanResponse(boolean success, String targetName, ItemStack targetResult,
                        List<PlanStep> steps, Map<IngredientKey, Availability> materials,
                        List<String> missing, String recipeId,
                        @Nullable String executionModTypeId,
                        @Nullable String executionDim,
                        int executionPosX, int executionPosY, int executionPosZ,
                        List<Component> modWarnings, int repeatCount) {
        this(success, targetName, targetResult, steps, materials, missing, recipeId,
                executionModTypeId, executionDim, executionPosX, executionPosY, executionPosZ,
                modWarnings, repeatCount,
                null, null, null, 0, false, false, false, null, Collections.emptySet(),
                Collections.emptyMap(), null, null, false, List.of(), Map.of(), null, List.of());
    }
}
