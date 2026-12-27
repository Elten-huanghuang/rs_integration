package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.graph.CraftingCatalystState;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.recipe.OutputRequirementHooks;

import com.huanghuang.rsintegration.util.ExternalItemProgressHooks;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.CraftLogContext;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 使用图节点已分配的库存执行一次同步节点切片。 */
public final class FlatCraftExecutor {
    public enum Status {
        SUCCESS,
        DEFERRED,
        FAILURE
    }

    public record ExecutionResult(Status status, CraftFailureCode failureCode, String detail) {
        public ExecutionResult {
            detail = detail == null ? "" : detail;
        }

        public static ExecutionResult success() {
            return new ExecutionResult(Status.SUCCESS, CraftFailureCode.NONE, "");
        }

        public static ExecutionResult deferred(CraftFailureCode code, String detail) {
            return new ExecutionResult(Status.DEFERRED, code, detail);
        }

        public static ExecutionResult failure(String detail) {
            return new ExecutionResult(Status.FAILURE, CraftFailureCode.MATERIAL_EXTRACTION_FAILED, detail);
        }
    }

    public interface Host {
        void onMissing(Ingredient ingredient, ResourceLocation stepId);

        default void onCrafted(ItemStack output) {
            onCrafted(output, output.getCount());
        }

        default void onCrafted(ItemStack output, long amount) {}
    }

    public record Context(ServerLevel level, CraftLogContext logContext,
                   @Nullable ResourceLocation terminalRecipe,
                   @Nullable ItemStack targetOutput, Host host,
                   Map<String, ItemStack> materialLocks,
                   @Nullable CraftingCatalystState catalystState) implements FlatCraftRunContext {
        @Override public void reportMissing(Ingredient ingredient, ResourceLocation stepId) {
            host.onMissing(ingredient, stepId);
        }
        @Override public void reportCrafted(ItemStack output, long amount) {
            host.onCrafted(output, amount);
        }
        public Context(ServerLevel level, CraftLogContext logContext,
                @Nullable ResourceLocation terminalRecipe,
                @Nullable ItemStack targetOutput, Host host,
                Map<String, ItemStack> materialLocks) {
            this(level, logContext, terminalRecipe, targetOutput, host, materialLocks, null);
        }

        public Context(ServerLevel level, CraftLogContext logContext,
                @Nullable ResourceLocation terminalRecipe,
                @Nullable ItemStack targetOutput, Host host) {
            this(level, logContext, terminalRecipe, targetOutput, host, Map.of());
        }
    }

    private FlatCraftExecutor() {}

    public static boolean execute(ResolutionStep step,
                           ServerPlayer online, List<ItemStack> workingInventory,
                           Context context) {
        return executeDetailed(step, online, workingInventory, context).status() == Status.SUCCESS;
    }

    public static ExecutionResult executeDetailed(
            ResolutionStep step,
            ServerPlayer online, List<ItemStack> workingInventory,
            Context context) {
        ServerLevel level = context.level();
        RegistryAccess registryAccess = level.registryAccess();
        CraftLogContext log = context.logContext();
        ResourceLocation stepId = step.recipeId();
        int executions = step.executions();
        if (!(level.getRecipeManager().byKey(stepId).orElse(null) instanceof CraftingRecipe recipe)) {
            return new ExecutionResult(Status.FAILURE, CraftFailureCode.CONTRACT_INCOMPATIBLE,
                    "workbench recipe unavailable " + stepId);
        }
        if (RecipeStageGate.isRecipeLocked(recipe, online)) {
            CraftChatNotifier.sendError(online, "rsi.generic.error.recipe_stage_missing");
            RsiCore.LOGGER.debug(log.format("  step {} blocked by History Stages"), stepId);
            return new ExecutionResult(Status.FAILURE, CraftFailureCode.START_REJECTED,
                    "history stage blocked " + stepId);
        }
        RsiCore.LOGGER.debug(log.format("  processing step: {} x{}"), stepId, executions);
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        ItemStack targetHint = step.syntheticOutput();
        if (targetHint == null || targetHint.isEmpty()) {
            targetHint = stepId.equals(context.terminalRecipe())
                    ? context.targetOutput() : null;
        }
        List<IngredientSpec> targetedSpecs = handler == null
                ? null : handler.getTargetIngredients(recipe, targetHint);
        List<IngredientSpec> specs;
        if (targetedSpecs != null) {
            if (targetedSpecs.isEmpty() || targetHint == null || targetHint.isEmpty()) {
                return new ExecutionResult(Status.FAILURE,
                        CraftFailureCode.CONTRACT_INCOMPATIBLE,
                        "targeted ingredient data unavailable " + stepId);
            }
            specs = targetedSpecs;
        } else {
            specs = RecipeIngredients.extractCraftingIngredientSpecs(recipe);
        }
        specs = OutputRequirementHooks.requireOutput(recipe, specs, registryAccess, step.syntheticOutput());
        specs = MaterialLocks.narrowSpecs(stepId, specs, context.materialLocks());
        ItemStack terminalOutput = terminalOutputFor(stepId, recipe, registryAccess, context);
        if (!terminalOutput.isEmpty()
                && !SelfAmplifyingRecipePolicy.isSelfAmplifying(specs, terminalOutput)) {
            specs = specs.stream().map(spec -> SelfAmplifyingRecipePolicy
                    .excludeNonProductiveSelfCandidate(spec, terminalOutput)).toList();
        }
        if (context.catalystState() != null) {
            specs = bindRecordedTransitions(specs, context.catalystState().transitionInputs());
        }
        // 工作台配方必须至少声明一项非空输入，避免空规格配方免材料刷物。
        if (specs.stream().allMatch(IngredientSpec::isEmpty)) {
            return new ExecutionResult(Status.FAILURE,
                    CraftFailureCode.CONTRACT_INCOMPATIBLE,
                    "crafting recipe has no ingredients " + stepId);
        }
        if (targetedSpecs != null) {
            for (int execution = 0; execution < executions; execution++) {
                var prepared = TargetedCraftExecution.prepare(
                        recipe, specs, stepId, workingInventory, online, targetHint,
                        ingredient -> context.host().onMissing(ingredient, stepId));
                if (prepared == null) {
                    return ExecutionResult.failure("targeted recipe materials or output no longer match " + stepId);
                }
                prepared.debit(workingInventory);
                publishOutput(prepared.output(), online, workingInventory, context);
                publishRemainders(specs, prepared.consumed(), prepared.remainders(), workingInventory, context);
            }
            return ExecutionResult.success();
        }
        StableRecipeBatch.Result stableBatch = StableRecipeBatch.tryExecuteDetailed(
                level, step, online, workingInventory, context);
        if (stableBatch.outcome() == StableRecipeBatch.Outcome.SUCCESS) return ExecutionResult.success();
        if (stableBatch.outcome() == StableRecipeBatch.Outcome.DEFERRED) {
            return ExecutionResult.deferred(stableBatch.failureCode(),
                    stepId + ": " + stableBatch.detail());
        }
        if (stableBatch.outcome() == StableRecipeBatch.Outcome.FAILURE) {
            return ExecutionResult.failure(
                    stepId + ": " + stableBatch.detail());
        }
        for (int execution = 0; execution < executions; execution++) {
            if (!executeCraftingOnce(recipe, specs, stepId, online, workingInventory, context)) {
                return ExecutionResult.failure("ingredient reservation or grid match failed for " + stepId);
            }
        }
        return ExecutionResult.success();
    }

    private static ItemStack terminalOutputFor(ResourceLocation stepId,
                                               CraftingRecipe recipe,
                                               RegistryAccess registryAccess,
                                               Context context) {
        if (!stepId.equals(context.terminalRecipe())) {
            return ItemStack.EMPTY;
        }
        ItemStack target = context.targetOutput();
        if (target != null && !target.isEmpty()) return target.copyWithCount(1);
        ItemStack declared = ModRecipeHandlers.tryGetResultItem(recipe, registryAccess);
        return declared.isEmpty() ? ItemStack.EMPTY : declared.copyWithCount(1);
    }

    public static List<IngredientSpec> bindRecordedTransitions(List<IngredientSpec> specs,
            List<InputDemand> planned) {
        // 旧图可以合并材料槽；纯变换节点保留所有原始槽位。
        if (planned.isEmpty() || specs.stream().filter(spec -> !spec.isEmpty()).count() != planned.size()) return specs;
        if (planned.stream().noneMatch(input -> input.role() == DemandRole.TRANSFORMED
                || input.role() == DemandRole.DURABILITY)) return specs;
        List<IngredientSpec> bound = new ArrayList<>(specs.size());
        int port = 0;
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) {
                bound.add(spec);
                continue;
            }
            InputDemand input = planned.get(port++);
            if (!IngredientMatcher.test(spec.ingredient(), input.displayHint())
                    || input.id().index() != port - 1) return specs;
            bound.add(new IngredientSpec(input.ingredient(), spec.count(), spec.consumption()));
        }
        return List.copyOf(bound);
    }

    private static boolean executeCraftingOnce(CraftingRecipe recipe,
                                               List<IngredientSpec> specs,
                                               ResourceLocation stepId,
                                               ServerPlayer online,
                                               List<ItemStack> workingInventory,
                                               Context context) {
        Map<Integer, ItemStack> modifiedSlots = new HashMap<>();
        ItemStack[] consumed = new ItemStack[Math.min(specs.size(), 9)];
        for (int ingIdx = 0; ingIdx < specs.size(); ingIdx++) {
            IngredientSpec spec = specs.get(ingIdx);
            if (spec.isEmpty()) continue;
            Ingredient ingredient = spec.ingredient();
            int stillNeeded = RecipeConsumption.requiredCount(spec, 1);
            boolean captured = false;
            for (int i = 0; i < workingInventory.size() && stillNeeded > 0; i++) {
                ItemStack available = workingInventory.get(i);
                if (available.isEmpty() || !IngredientMatcher.test(ingredient, available)) continue;
                modifiedSlots.putIfAbsent(i, available.copy());
                if (!captured && ingIdx < consumed.length) {
                    consumed[ingIdx] = available.copyWithCount(1);
                    captured = true;
                }
                int take = Math.min(stillNeeded, available.getCount());
                available.shrink(take);
                stillNeeded -= take;
            }
            if (stillNeeded <= 0) continue;

            modifiedSlots.forEach((index, original) -> workingInventory.set(index, original));
            context.host().onMissing(ingredient, stepId);
            return false;
        }

        // 必须通过真实工作台匹配并产出非空装配结果，严禁回退模板 getResultItem 凭空造物。
        ItemStack result = CraftingGridOperations.assembleMatchingCraftingOutput(
                recipe, consumed, online, context.level());
        if (result.isEmpty()) {
            modifiedSlots.forEach((index, original) -> workingInventory.set(index, original));
            return false;
        }
        publishOutput(result, online, workingInventory, context);
        publishRemainders(specs, consumed, CraftingGridOperations.getRecipeRemaindersBySpec(recipe, consumed),
                workingInventory, context);
        return true;
    }

    private static void publishOutput(ItemStack result, ServerPlayer online,
                                      List<ItemStack> workingInventory, Context context) {
        if (!result.isEmpty()) {
            ItemStackUtils.mergeIntoVirtualInventory(workingInventory, result);
            context.host().onCrafted(result);
            ExternalItemProgressHooks.enqueueCrafted(online, result);
        }
    }

    private static void publishRemainders(List<IngredientSpec> specs, ItemStack[] consumed,
                                          List<ItemStack> remainders, List<ItemStack> workingInventory,
                                          Context context) {
        if (context.catalystState() != null) context.catalystState().record(specs, consumed, remainders);
        for (ItemStack remainder : remainders) {
            int remainderExecutions = IngredientMatcher.remainderExecutions(remainder, specs, 1);
            ItemStackUtils.mergeIntoVirtualInventory(workingInventory, remainder.copyWithCount(
                    SaturatingLongMath.clampToInt((long) remainder.getCount() * remainderExecutions)));
        }
    }
}
