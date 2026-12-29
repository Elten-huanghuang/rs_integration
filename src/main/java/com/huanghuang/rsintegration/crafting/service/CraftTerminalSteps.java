package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.recipe.RecipeOutputIdentity;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.BatchedTerminalGraphComposer;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraphCompactor;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraft.world.level.Level;
import net.minecraft.core.RegistryAccess;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import static com.huanghuang.rsintegration.crafting.support.ProductionTargetDisplay.displayProductionTarget;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** 终端步骤构造、等价格组合和点击输出选择。 */
public final class CraftTerminalSteps {
    private CraftTerminalSteps() {}

    @Nullable
    public static TerminalMode mode(Recipe<?> recipe, @Nullable ItemStack selected) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null) return null;
        return terminalMode(handler, recipe, selected);
    }

    @Nullable
    private static TerminalMode terminalMode(ModRecipeHandler handler, Recipe<?> recipe, @Nullable ItemStack selected) {
        var mode = handler.terminalMode(recipe);
        if (mode == null && selected != null && !selected.isEmpty()
                && handler.usesFrozenTerminalPrefix(recipe) && handler.hasStructuredOutputContract(recipe)
                && handler.requiresTargetedProduction(recipe, selected)) return TerminalMode.ACTUAL_OUTPUT;
        return mode;
    }

    public static boolean requiresFrozenRoot(Recipe<?> recipe, @Nullable ItemStack selected) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null && handler.requiresFrozenPlanningRoot(recipe, selected);
    }

    public static boolean hasUnfrozenTransform(CraftingRecipe recipe, @Nullable RecipeNode frozen) {
        if (!KubeJsCraftingSemantics.isKubeJsRecipe(recipe)) return false;
        if (KubeJsCraftingSemantics.hasUnfrozenResult(recipe)) return true;
        var specs = RecipeIngredients.extractCraftingIngredientSpecs(recipe).stream()
                .filter(spec -> !spec.isEmpty()).toList();
        for (int i = 0; i < specs.size(); i++) {
            var role = specs.get(i).role();
            if ((role == DemandRole.TRANSFORMED || role == DemandRole.DURABILITY
                    || role == DemandRole.CONTAINER_RETURNING)
                    && (frozen == null || i >= frozen.inputs().size() || frozen.inputs().get(i).transition() == null)) {
                return true;
            }
        }
        return false;
    }

    public static ItemStack selectFrozenItemTarget(Recipe<?> recipe, ItemStack primary, @Nullable ItemStack selected) {
        if (selected == null || selected.isEmpty() || ItemStack.isSameItemSameTags(primary, selected)) return primary;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null || !handler.requiresFrozenPlanningRoot(recipe, selected)) return ItemStack.EMPTY;
        var requested = IntegrationResourceKey.item(selected);
        return handler.getOutputSemantics(recipe).stream()
                .filter(output -> output.targetProducing() && output.resource().equals(requested)
                        && output.supportsDeterministicProjection() && !output.dynamicIdentity())
                .map(output -> selected.copyWithCount(Math.toIntExact(output.guaranteedMinimum())))
                .findFirst().orElse(ItemStack.EMPTY);
    }

    public static boolean hasFrozenPrefix(Recipe<?> recipe, @Nullable TerminalMode mode) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return mode != null || handler != null && handler.usesFrozenTerminalPrefix(recipe);
    }

    public static boolean allowsEmptyOutput(@Nullable TerminalMode mode) {
        return mode == TerminalMode.SIDE_EFFECT || mode == TerminalMode.ATTEMPTS;
    }

    public enum FreezeReason {
        FROZEN_ROOT, DYNAMIC_TARGET, BOUND_SLOTS, INDEXED, CATALOG_LOADING,
        DECLARED, UNINDEXED, NO_HANDLER, NO_EXECUTOR, UNFROZEN_SCRIPT, NO_INPUTS, NO_OUTPUT,
        UNVERIFIED_OUTPUT_IDENTITY, DISPLAYED_VARIANT_INVALID
    }

    public record FreezeDecision(boolean freezable, @Nullable TerminalMode mode, FreezeReason reason) {
        /** 这些是配方合同缺陷，不能用库存直配绕过。 */
        public boolean rejectsTargetContract() {
            return reason == FreezeReason.UNFROZEN_SCRIPT || reason == FreezeReason.NO_INPUTS
                    || reason == FreezeReason.NO_OUTPUT || reason == FreezeReason.UNVERIFIED_OUTPUT_IDENTITY;
        }
    }

    public static FreezeDecision freezeDecision(Recipe<?> recipe, @Nullable ModType type, Level level,
                                         @Nullable ItemStack clicked) {
        PlanningThreadContext.requireMainThread("判定终端配方");
        boolean ready = ImmutableRecipeGraphProjector.isReady(level);
        var indexed = ready ? ImmutableRecipeGraphProjector.capture(level).recipesById().get(recipe.getId()) : null;
        return freezeDecision(recipe, type, level.registryAccess(), indexed, clicked, ready);
    }

    public static FreezeDecision freezeDecision(Recipe<?> recipe, @Nullable ModType type, RegistryAccess registries,
                                         @Nullable RecipeNode indexed, @Nullable ItemStack clicked, boolean ready) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (requiresFrozenRoot(recipe, clicked)) return new FreezeDecision(false, null, FreezeReason.FROZEN_ROOT);
        if (DynamicTargetRecipeProvider.find(recipe) != null) return new FreezeDecision(false, null, FreezeReason.DYNAMIC_TARGET);
        if (handler == null) return new FreezeDecision(false, null, FreezeReason.NO_HANDLER);
        if (recipe instanceof CraftingRecipe crafting && hasUnfrozenTransform(crafting, indexed)) {
            return new FreezeDecision(false, null, FreezeReason.UNFROZEN_SCRIPT);
        }
        var mode = terminalMode(handler, recipe, clicked);
        if (hasFrozenPrefix(recipe, mode)) return new FreezeDecision(true, mode, FreezeReason.DECLARED);
        if (!handler.machineSlotBindings(recipe).isEmpty()) return new FreezeDecision(false, null, FreezeReason.BOUND_SLOTS);
        if (indexed != null) return new FreezeDecision(false, null, FreezeReason.INDEXED);
        if (!ready) return new FreezeDecision(false, null, FreezeReason.CATALOG_LOADING);
        if (type == null || !(recipe instanceof CraftingRecipe)
                && !CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, type)) {
            return new FreezeDecision(false, null, FreezeReason.NO_EXECUTOR);
        }
        var inputs = handler.getIngredients(recipe);
        if (inputs == null || inputs.stream().noneMatch(spec -> !spec.isEmpty())) {
            return new FreezeDecision(false, null, FreezeReason.NO_INPUTS);
        }
        if (!handler.hasDeterministicPrimaryOutput(recipe)) {
            boolean targeted = clicked != null && !clicked.isEmpty() && handler.requiresTargetedProduction(recipe, clicked);
            return new FreezeDecision(targeted, targeted ? TerminalMode.ACTUAL_OUTPUT : null,
                    targeted ? FreezeReason.UNINDEXED : FreezeReason.NO_OUTPUT);
        }
        if (handler.hasRuntimeDependentPrimaryNbt(recipe) && handler.getPrimaryOutputNbtSourceInput(recipe) == null) {
            var declared = handler.getResultItem(recipe, registries);
            boolean itemOnly = !declared.isEmpty() && (clicked == null || clicked.isEmpty()
                    || ItemStack.isSameItem(declared, clicked) && !clicked.hasTag());
            boolean verifiedKind = itemOnly && handler.hasStructuredOutputContract(recipe)
                    && handler.getOutputSemantics(recipe).stream().anyMatch(port -> port.isPrimary()
                            && port.supportsDeterministicProjection() && port.dynamicIdentity());
            return new FreezeDecision(verifiedKind, null,
                    verifiedKind ? FreezeReason.UNINDEXED : FreezeReason.UNVERIFIED_OUTPUT_IDENTITY);
        }
        boolean output = !handler.getResultItem(recipe, registries).isEmpty()
                || handler.hasStructuredOutputContract(recipe) && handler.getOutputSemantics(recipe).stream()
                        .anyMatch(port -> port.isPrimary() && port.supportsDeterministicProjection() && !port.dynamicIdentity());
        return new FreezeDecision(output, null, output ? FreezeReason.UNINDEXED : FreezeReason.NO_OUTPUT);
    }

    public static void logFreezeRejection(Recipe<?> recipe, @Nullable ModType type, @Nullable ItemStack clicked,
                                   FreezeDecision decision) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        RsiCore.LOGGER.warn("配方无法冻结 recipe={} handler={} modType={} cause={} indexed={} clicked={}",
                recipe.getId(), handler == null ? "-" : handler.getClass().getName(),
                type == null ? "-" : type.id(), decision.reason(), decision.reason() == FreezeReason.INDEXED,
                clicked != null && !clicked.isEmpty());
    }

    @Nullable
    public static FrozenTerminalPlan freezeMachine(ServerPlayer player, Recipe<?> recipe,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position, int operations,
            List<ScaledIngredientSpec> specs, Map<StackKey, Long> available) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.freezeTerminal(recipe, player, dimension, position,
                operations, specs, available);
    }

    public static IntegrationDiagnosticCode diagnostic(FrozenTerminalPlan.CaptureFailure failure) {
        return switch (failure.reason()) {
            case NO_MACHINE -> IntegrationDiagnosticCode.NO_BOUND_MACHINE;
            case INSUFFICIENT_FUEL -> IntegrationDiagnosticCode.MISSING_MATERIALS;
            case LIMIT -> IntegrationDiagnosticCode.COMPLEXITY_LIMIT;
            case UNSUPPORTED -> IntegrationDiagnosticCode.UNSUPPORTED_RECIPE;
        };
    }

    public static CraftPlanGraph composeFrozenMachine(FrozenTerminalPlan frozen, CraftPlanGraph input,
            ResolutionStep terminal, ItemStack output, ServerLevel level, Recipe<?> recipe) {
        return frozen.compose(input, terminal, terminalOutputs(terminal, output, level, recipe),
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get());
    }

    public static boolean fitsTerminalNodeLimit(Recipe<?> recipe, int operations, int prefixNodes) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        int size = handler == null ? Integer.MAX_VALUE : handler.terminalBatchLimit(recipe);
        return size <= 0 || size == Integer.MAX_VALUE || (long) prefixNodes + 1 + (operations - 1) / size
                <= RSIntegrationConfig.CRAFTING_MAX_STEPS.get();
    }

    public static ItemStack selectedOutput(Recipe<?> recipe, @Nullable TerminalMode mode,
                                    ItemStack declared, @Nullable ItemStack clicked) {
        if (mode != TerminalMode.ACTUAL_OUTPUT || clicked == null || clicked.isEmpty()) return declared;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null && handler.requiresTargetedProduction(recipe, clicked)
                ? clicked.copyWithCount(1) : declared;
    }

    public static ResolutionStep selectedTerminalStep(ResourceLocation recipeId, ModType type,
            boolean inferMode, int requested, @Nullable TerminalMode mode, ItemStack target) {
        var step = backgroundPhysicalTerminalStep(recipeId, type, inferMode, requested);
        if (mode != TerminalMode.ACTUAL_OUTPUT) return step;
        if (target == null || target.isEmpty()) throw new IllegalArgumentException("实际产量目标不能为空");
        return new ResolutionStep(recipeId, type, step.recipeTypeId(), List.of(), List.of(),
                inferMode, Math.max(1, requested), null, null,
                ProductionTarget.of(IntegrationResourceKey.item(target), Math.max(1, requested)), List.of());
    }

    /** 终端委托负责实际磨损；纯图前缀按磨损上限预留实物工具。 */
    public static List<ScaledIngredientSpec> prefixInputs(List<ScaledIngredientSpec> specs, int operations,
                                                  Map<StackKey, Long> available) {
        var result = new ArrayList<ScaledIngredientSpec>(specs.size());
        for (var spec : specs) {
            if (spec.role() != DemandRole.DURABILITY) {
                result.add(spec);
                continue;
            }
            long wear = spec.consumption().unitsPerOperation();
            var choices = new LinkedHashMap<StackKey, Long>();
            available.forEach((key, count) -> {
                if (count > 0 && IngredientMatcher.test(spec.ingredient(), key)) choices.put(key, count);
            });
            for (ItemStack stack : spec.ingredient().getItems()) {
                if (!stack.isEmpty()) choices.putIfAbsent(StackKey.of(stack, true), 0L);
            }
            long capacity = choices.entrySet().stream()
                    .filter(entry -> entry.getValue() > 0L)
                    .mapToLong(entry -> toolOperations(entry.getKey().toStack(), wear))
                    .filter(uses -> uses >= operations).min().orElseGet(() ->
                            choices.keySet().stream().mapToLong(key -> toolOperations(key.toStack(), wear)).max().orElse(0L));
            if (capacity <= 0L) {
                result.add(spec);
                continue;
            }
            long required = 1L + (operations - 1L) / capacity;
            Ingredient[] eligible = choices.keySet().stream().map(StackKey::toStack)
                    .filter(stack -> toolOperations(stack, wear) >= capacity)
                    .map(StrictNBTIngredient::of).toArray(Ingredient[]::new);
            Ingredient ingredient = eligible.length == 1 ? eligible[0] : CompoundIngredient.of(eligible);
            result.add(new ScaledIngredientSpec(ingredient, required, spec.consumption()));
        }
        return List.copyOf(result);
    }

    private static long toolOperations(ItemStack stack, long wear) {
        if (!stack.isDamageableItem()) return Integer.MAX_VALUE;
        long remaining = (long) stack.getMaxDamage() - stack.getDamageValue();
        // 最后一次加工可以用完工具的剩余耐久。
        return remaining <= 0L ? 0L : 1L + (remaining - 1L) / wear;
    }

    public static int totalExecutions(List<ResolutionStep> steps) {
        long total = 0L;
        for (ResolutionStep step : steps) {
            total += Math.max(1, step.executions());
            if (total >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) total;
    }

    public static ResolutionStep genericTerminalStep(ResourceLocation recipeId, int repeatCount) {
        return new ResolutionStep(recipeId, ModType.GENERIC,
                new ResourceLocation("minecraft:crafting"), List.of(), List.of(), false,
                Math.max(1, repeatCount));
    }

    public static ResolutionStep smithingTerminalStep(ResourceLocation recipeId, int repeatCount) {
        return new ResolutionStep(recipeId, ModType.byId("smithing"),
                new ResourceLocation("minecraft:smithing"), List.of(), List.of(), false,
                Math.max(1, repeatCount));
    }

    public static ResolutionStep backgroundPhysicalTerminalStep(
            ResourceLocation recipeId, ModType terminalType,
            boolean inferMode, int repeatCount) {
        return terminalType == ModType.byId("smithing")
                ? smithingTerminalStep(recipeId, repeatCount)
                : new ResolutionStep(recipeId, terminalType, recipeId,
                        List.of(), List.of(), inferMode, Math.max(1, repeatCount));
    }

    /**
     * 材料已全部在库存中时，输入图只有根需求而没有中间生产节点。
     * 这种零步骤图同样可以追加终端节点并执行。
     */
    public static boolean canComposeEquivalentTerminalGraph(
            CraftPlanGraph inputGraph,
            @Nullable List<ResolutionStep> flatSteps,
            List<String> missing) {
        return inputGraph != null
                && missing != null && missing.isEmpty()
                && ((flatSteps != null && !flatSteps.isEmpty())
                || !inputGraph.rootDemands().isEmpty());
    }

    public static CraftPlanGraph composeBoundTerminal(CraftPlanGraph input, ResolutionStep terminal,
                                               ItemStack output, Recipe<?> recipe) {
        var bound = new ResolutionStep(terminal.recipeId(), terminal.modType(), terminal.recipeTypeId(),
                terminal.alternativeIds(), terminal.alternativeModTypes(), terminal.inferMode(),
                terminal.executions(), null, output, null, MagicResourceCostCatalog.costsFor(recipe));
        return TerminalGraphComposer.compose(input, bound,
                List.of(TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(output), output.getCount(), OutputKind.PRIMARY)));
    }

    public static CraftPlanGraph composeEquivalentTerminalGraph(
            CraftPlanGraph inputGraph, ResolutionStep terminalStep, ItemStack output,
            Level level) {
        return composeEquivalentTerminalGraph(inputGraph, terminalStep, output, level, false);
    }

    /** 向已冻结原生依赖图追加真实普通工作台终端，仅校验普通步骤的等价性，委托仍由 DAG 管理。 */
    public static CraftPlanGraph composePatternTerminal(
            CraftPlanGraph inputGraph, ResolutionStep terminalStep, ItemStack output, Level level) {
        return composeEquivalentTerminalGraph(inputGraph, terminalStep, output, level, true);
    }

    private static CraftPlanGraph composeEquivalentTerminalGraph(
            CraftPlanGraph inputGraph, ResolutionStep terminalStep, ItemStack output,
            Level level, boolean patternAware) {
        Recipe<?> recipe = resolveTerminalRecipe(level, terminalStep.recipeId());
        TerminalMode terminalMode = recipe == null ? null : mode(recipe, output);
        boolean preparationOnly = ModIds.ID_SUMMONING_RITUALS.equals(terminalStep.modType().id())
                || terminalMode == TerminalMode.SIDE_EFFECT
                || terminalMode == TerminalMode.ATTEMPTS && output.isEmpty();
        List<TerminalGraphComposer.TerminalOutput> terminalOutputs = preparationOnly
                ? List.of() : terminalOutputs(terminalStep, output, level, recipe);
        var handler = recipe == null ? null : ModRecipeHandlers.claimFor(recipe).winner();
        int batchLimit = handler == null ? Integer.MAX_VALUE : handler.terminalBatchLimit(recipe);
        if (!preparationOnly && batchLimit > 0 && batchLimit < Integer.MAX_VALUE) {
            var specs = handler.getIngredients(recipe);
            if (specs == null) throw new IllegalArgumentException("物理批次缺少配方材料声明");
            return BatchedTerminalGraphComposer.compose(inputGraph, terminalStep, terminalOutputs,
                    batchLimit, RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), size -> {
                        var counts = new long[specs.size()];
                        for (int slot = 0; slot < counts.length; slot++) {
                            counts[slot] = handler.requiredIngredientCountLong(recipe, specs.get(slot), slot, size);
                        }
                        return counts;
                    });
        }
        SelfAmplifyingTerminalGraphComposer.Composition feedback = preparationOnly ? null
                : SelfAmplifyingTerminalGraphComposer.tryCompose(inputGraph, terminalStep, terminalOutputs,
                        primaryOutputNbtSourceInput(recipe));
        CraftPlanGraph completeGraph = feedback != null ? feedback.graph() : preparationOnly
                ? TerminalGraphComposer.composePreparation(inputGraph, terminalStep)
                : TerminalGraphComposer.compose(inputGraph, terminalStep, terminalOutputs);
        List<ResolutionStep> expectedFlat = new ArrayList<>(
                patternAware ? ExecutionEquivalence.projectOrdinarySteps(inputGraph) : ExecutionEquivalence.projectFlatSteps(inputGraph));
        if (feedback != null) {
            for (ResolutionStep stage : feedback.stages()) {
                expectedFlat.add(expectedTerminalStep(stage, feedback.outputs()));
            }
        } else {
            expectedFlat.add(preparationOnly ? terminalStep : expectedTerminalStep(terminalStep, terminalOutputs));
        }
        ExecutionEquivalence.Report equivalence =
                patternAware ? ExecutionEquivalence.compareOrdinarySteps(completeGraph, expectedFlat) : ExecutionEquivalence.compare(completeGraph, expectedFlat);
        if (!equivalence.equivalent()) {
            throw new IllegalArgumentException(
                    "终端执行图与步骤不一致：" + equivalence.mismatches());
        }
        return CraftPlanGraphCompactor.compact(completeGraph,
                CraftNodeMergePolicy.forLevel(level));
    }

    @Nullable
    private static Integer primaryOutputNbtSourceInput(@Nullable Recipe<?> recipe) {
        ModRecipeHandler handler = recipe == null ? null : ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.getPrimaryOutputNbtSourceInput(recipe);
    }

    @Nullable
    private static Recipe<?> resolveTerminalRecipe(Level level, ResourceLocation id) {
        return level instanceof ServerLevel server ? CraftRecipeResolver.resolve(server, id)
                : level.getRecipeManager().byKey(id).orElse(null);
    }

    public static ResolutionStep expectedTerminalStep(
            ResolutionStep terminalStep,
            List<TerminalGraphComposer.TerminalOutput> outputs
    ) {
        TerminalGraphComposer.TerminalOutput primary = outputs.stream()
                .filter(output -> output.kind() == OutputKind.PRIMARY)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "terminal output must include a primary output"));
        ProductionTarget target = terminalStep.productionTarget();
        if (target == null && !primary.dynamicIdentity() && primary.probability().isGuaranteed()
                && primary.minimumPerOperation() > 0) {
            long perOperation = Math.max(1L, primary.perOperation());
            long quantity = Math.multiplyExact(
                    perOperation, Math.max(1, terminalStep.executions()));
            target = ProductionTarget.of(primary.resource(), quantity);
        }
        return new ResolutionStep(
                terminalStep.recipeId(),
                terminalStep.modType(),
                terminalStep.recipeTypeId(),
                terminalStep.alternativeIds(),
                terminalStep.alternativeModTypes(),
                terminalStep.inferMode(),
                terminalStep.executions(),
                terminalStep.syntheticInput(),
                terminalStep.syntheticOutput(),
                target,
                terminalStep.magicCosts()
        );
    }

    public static ItemStack selectTerminalGraphOutput(
            Recipe<?> recipe, ItemStack recipeOutput, @Nullable ItemStack clickedOutput) {
        return selectTerminalGraphOutput(
                recipe, recipeOutput, clickedOutput,
                ModRecipeHandlers.claimFor(recipe).winner());
    }

    @Nullable
    public static RecipeOutputSpec selectedTerminalSecondary(List<RecipeOutputSpec> declared, IntegrationResourceKey target) {
        if (declared.stream().anyMatch(output -> output.kind() == OutputKind.PRIMARY && output.matchesTarget(target))) {
            return null;
        }
        return declared.stream().filter(output -> output.kind() == OutputKind.SECONDARY
                        && output.matchesTarget(target) && output.requiresTargetedProduction())
                .findFirst().orElse(null);
    }

    public static List<TerminalGraphComposer.TerminalOutput> terminalOutputs(
            ResolutionStep terminalStep, ItemStack primary, Level level, @Nullable Recipe<?> recipe) {
        List<TerminalGraphComposer.TerminalOutput> outputs = new ArrayList<>();
        ModRecipeHandler handler = recipe == null
                ? null : ModRecipeHandlers.claimFor(recipe).winner();
        if (recipe != null && handler != null) {
            List<RecipeOutputSpec> declared = handler.getDeclaredOutputs(
                    recipe, level.registryAccess());
            List<TerminalGraphComposer.TerminalOutput> declaredOutputs =
                    new ArrayList<>(declared.size());
            var targetResource = terminalStep.productionTarget() == null ? null : terminalStep.productionTarget().resource();
            RecipeOutputSpec selectedSecondary = targetResource == null ? null
                    : selectedTerminalSecondary(declared, targetResource);
            boolean primaryHandled = false;
            for (RecipeOutputSpec output : declared) {
                MaterialKey material = output.material();
                IntegrationResourceKey resource = output.resource();
                if (material == null
                        && resource.kind()
                        == IntegrationResourceKey.ResourceKind.FLUID) {
                    material = MaterialKey.of(
                            FluidTokenItem.tokenFor(resource, 1));
                }
                int expected = output.expectedPerOperation();
                int minimum = output.minimumPerOperation();
                int maximum = output.maximumPerOperation();
                if (output.kind() == OutputKind.PRIMARY && material != null
                        && ModIds.ID_MD_COPPER_POT.equals(terminalStep.modType().id())) {
                    // 镜像铜锅使用适配后的容器和产物数，不能复用原锅的主产物声明。
                    material = MaterialKey.of(primary);
                    resource = IntegrationResourceKey.item(primary);
                    expected = minimum = maximum = primary.getCount();
                }
                // 名义数量用于显示和按次数下单，不把零必出下限误当成空配方。
                if (output.kind() == OutputKind.PRIMARY && expected == 0) expected = maximum;
                OutputProbability probability = output.probability();
                boolean dynamicIdentity = output.dynamicIdentity();
                OutputKind kind = output == selectedSecondary ? OutputKind.PRIMARY
                        : selectedSecondary != null && output.kind() == OutputKind.PRIMARY ? OutputKind.SECONDARY
                        : output.kind();
                if (selectedSecondary == null && !primaryHandled
                        && output.kind() == OutputKind.PRIMARY
                        && terminalStep.productionTarget() != null) {
                    ItemStack target =
                            displayProductionTarget(terminalStep.productionTarget()).copyWithCount(
                                    (int) Math.min(
                                            Integer.MAX_VALUE,
                                            Math.max(
                                                    1L,
                                                    terminalStep
                                                            .productionTarget()
                                                            .quantity()
                                            )
                                    )
                            );
                    material = MaterialKey.of(target);
                    expected = Math.max(1, (int) Math.min(Integer.MAX_VALUE,
                            (terminalStep.productionTarget().quantity() - 1L)
                                    / Math.max(1, terminalStep.executions()) + 1L));
                    minimum = 0;
                    maximum = Math.max(maximum, expected);
                    resource = terminalStep.productionTarget().resource();
                    primaryHandled = true;
                }
                if (output.kind() == OutputKind.PRIMARY
                        && !handler.hasStructuredOutputContract(recipe)) {
                    if (terminalStep.productionTarget() == null && !primary.isEmpty() && material != null
                            && ItemStack.isSameItem(material.toStack(1), primary)) {
                        material = MaterialKey.of(primary);
                        resource = IntegrationResourceKey.item(primary);
                    }
                    if (handler.hasDeterministicPrimaryOutput(recipe)) {
                        probability = OutputProbability.guaranteed();
                    } else {
                        minimum = 0;
                        probability = OutputProbability.dynamic(
                                    null,
                                    CraftExecutionPolicy
                                            .probabilityAttemptLimit(
                                                    terminalStep),
                                    "terminal:" + terminalStep.recipeId()
                            );
                    }
                    dynamicIdentity =
                            handler.hasRuntimeDependentPrimaryNbt(recipe);
                    if (dynamicIdentity && material != null && resource.kind() == IntegrationResourceKey.ResourceKind.ITEM) {
                        ItemStack itemOnly = itemOnlyDeclaration(material.toStack(1));
                        material = MaterialKey.of(itemOnly);
                        resource = IntegrationResourceKey.item(itemOnly);
                    }
                }
                var port = new TerminalGraphComposer.TerminalOutput(
                        material,
                        expected,
                        minimum,
                        maximum,
                        kind,
                        probability,
                        dynamicIdentity,
                        output.sourceInputIndex(),
                        resource);
                if (output == selectedSecondary) declaredOutputs.add(0, port);
                else declaredOutputs.add(port);
            }
            if (declaredOutputs.stream().anyMatch(output ->
                    output.kind() == OutputKind.PRIMARY)) {
                return List.copyOf(declaredOutputs);
            }
        }
        ItemStack primaryDeclaration = terminalStep.productionTarget() == null
                ? primary : displayProductionTarget(terminalStep.productionTarget()).copyWithCount(
                (int) Math.min(Integer.MAX_VALUE,
                        Math.max(1L, terminalStep.productionTarget().quantity())));
        boolean deterministic = handler == null || handler.hasDeterministicPrimaryOutput(recipe);
        OutputProbability probability = deterministic
                ? OutputProbability.guaranteed()
                : OutputProbability.dynamic(null,
                CraftExecutionPolicy.probabilityAttemptLimit(terminalStep),
                "terminal:" + terminalStep.recipeId());
        boolean dynamicIdentity = handler != null
                && recipe != null && handler.hasRuntimeDependentPrimaryNbt(recipe);
        IntegrationResourceKey targetResource =
                terminalStep.productionTarget() == null
                        ? null
                        : terminalStep.productionTarget().resource();
        outputs.add(targetResource == null
                ? TerminalGraphComposer.TerminalOutput.item(
                MaterialKey.of(primaryDeclaration),
                primaryDeclaration.getCount(),
                OutputKind.PRIMARY,
                probability,
                dynamicIdentity)
                : new TerminalGraphComposer.TerminalOutput(
                MaterialKey.of(primaryDeclaration),
                primaryDeclaration.getCount(),
                probability.isGuaranteed()
                        ? primaryDeclaration.getCount() : 0,
                primaryDeclaration.getCount(),
                OutputKind.PRIMARY,
                probability,
                dynamicIdentity,
                null,
                targetResource));
        if (recipe == null) return List.copyOf(outputs);
        List<ItemStack> secondaries = handler == null
                ? ModRecipeHandlers.tryGetSecondaryOutputs(recipe, level.registryAccess())
                : handler.getSecondaryOutputs(recipe, level.registryAccess());
        for (ItemStack secondary : secondaries) {
            if (secondary == null || secondary.isEmpty()) continue;
            outputs.add(TerminalGraphComposer.TerminalOutput.item(
                    MaterialKey.of(secondary), secondary.getCount(), OutputKind.SECONDARY));
        }
        return List.copyOf(outputs);
    }

    public static ItemStack selectTerminalGraphOutput(
            Recipe<?> recipe, ItemStack recipeOutput, @Nullable ItemStack clickedOutput,
            @Nullable ModRecipeHandler handler) {
        boolean runtimeNbt = handler != null && handler.hasRuntimeDependentPrimaryNbt(recipe);
        ItemStack declared = runtimeNbt
                ? itemOnlyDeclaration(recipeOutput)
                : RecipeOutputIdentity.resolveDeclaredOutput(recipe, recipeOutput,
                        handler != null ? handler : ModRecipeHandlers.claimFor(recipe).winner());
        if (declared.isEmpty() || clickedOutput == null || clickedOutput.isEmpty()
                || clickedOutput.getItem() != declared.getItem() || runtimeNbt) {
            logTerminalOutputSelection(recipe, handler, runtimeNbt, recipeOutput,
                    clickedOutput, declared, false);
            return declared;
        }
        boolean useClicked = handler != null
                ? handler.useClickedPrimaryOutput(recipe, declared, clickedOutput)
                : declared.hasTag() && clickedOutput.hasTag();
        ItemStack selected = useClicked
                ? clickedOutput.copyWithCount(declared.getCount())
                : declared;
        logTerminalOutputSelection(recipe, handler, runtimeNbt, recipeOutput,
                clickedOutput, selected, useClicked);
        return selected;
    }

    private static ItemStack itemOnlyDeclaration(ItemStack output) {
        return output == null || output.isEmpty()
                ? ItemStack.EMPTY
                : new ItemStack(output.getItem(), output.getCount());
    }

    private static void logTerminalOutputSelection(
            Recipe<?> recipe, @Nullable ModRecipeHandler handler, boolean runtimeNbt,
            ItemStack recipeOutput, @Nullable ItemStack clickedOutput,
            ItemStack selected, boolean useClicked) {
        if (!"goety".equals(recipe.getId().getNamespace())) return;
        RsiCore.LOGGER.debug(
                "[RSI-GraphOutput] recipe={} handler={} runtimeNbt={} useClicked={} "
                        + "recipeTag={} clickedTag={} selectedTag={}",
                recipe.getId(), handler == null ? "none" : handler.getClass().getSimpleName(),
                runtimeNbt, useClicked, recipeOutput.getTag(),
                clickedOutput == null ? null : clickedOutput.getTag(), selected.getTag());
    }
}
