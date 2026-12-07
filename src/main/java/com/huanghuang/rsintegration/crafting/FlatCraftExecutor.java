package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladeRecipeHandler;

import com.huanghuang.rsintegration.feature.ftbquests.ExternalItemProgressBridge;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.CraftLogContext;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Executes bounded vanilla/flat recipe slices against a chain-owned inventory. */
public final class FlatCraftExecutor {
    enum Status {
        SUCCESS,
        DEFERRED,
        FAILURE
    }

    record ExecutionResult(Status status, CraftFailureCode failureCode, String detail) {
        ExecutionResult {
            detail = detail == null ? "" : detail;
        }

        static ExecutionResult success() {
            return new ExecutionResult(Status.SUCCESS, CraftFailureCode.NONE, "");
        }

        static ExecutionResult deferred(CraftFailureCode code, String detail) {
            return new ExecutionResult(Status.DEFERRED, code, detail);
        }

        static ExecutionResult failure(String detail) {
            return new ExecutionResult(Status.FAILURE, CraftFailureCode.MATERIAL_EXTRACTION_FAILED, detail);
        }
    }

    interface Host {
        ItemStack reserve(ExtractionLedger ledger, Ingredient ingredient, int amount,
                          ServerPlayer player);

        void onMissing(Ingredient ingredient, ResourceLocation stepId,
                       ExtractionLedger ledger, boolean allowPhysicalFallback);

        void logVirtualInventory(String context);

        void logLedgerState(ExtractionLedger ledger);

        default void onCrafted(ItemStack output) {
            onCrafted(output, output.getCount());
        }

        default void onCrafted(ItemStack output, long amount) {}
    }

    record Context(ServerLevel level, CraftLogContext logContext,
                   @Nullable ResourceLocation terminalRecipe,
                   @Nullable ItemStack targetOutput, Host host,
                   Map<String, ItemStack> materialLocks,
                   @Nullable CraftingCatalystState catalystState) {
        Context(ServerLevel level, CraftLogContext logContext,
                @Nullable ResourceLocation terminalRecipe,
                @Nullable ItemStack targetOutput, Host host,
                Map<String, ItemStack> materialLocks) {
            this(level, logContext, terminalRecipe, targetOutput, host, materialLocks, null);
        }

        Context(ServerLevel level, CraftLogContext logContext,
                @Nullable ResourceLocation terminalRecipe,
                @Nullable ItemStack targetOutput, Host host) {
            this(level, logContext, terminalRecipe, targetOutput, host, Map.of());
        }
    }

    private FlatCraftExecutor() {}

    /** 使用虚拟库存传递中间产物执行合成步骤，最后原子提交账本。 */
    public static boolean executeCraftingSteps(@Nonnull ServerPlayer player,
                                               @Nonnull List<ResolutionStep> steps,
                                               @Nullable CraftStorageEndpoint endpoint) {
        ResourceLocation primaryRecipe = steps.isEmpty() ? new ResourceLocation("rsintegration", "empty_chain")
                : steps.get(0).recipeId();
        CraftLogContext ctx = CraftLogContext.create(player.getUUID(), primaryRecipe);
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setLogContext(ctx);
            if (endpoint != null) ledger.setStorageEndpoint(endpoint);
            List<ItemStack> virtualInventory = new ArrayList<>();
            FlatCraftExecutor.Host host = new FlatCraftExecutor.Host() {
                @Override
                public ItemStack reserve(ExtractionLedger target, Ingredient ingredient,
                                         int amount, ServerPlayer online) {
                    ItemStack reserved = endpoint == null ? ItemStack.EMPTY
                            : target.reserveFromEndpoint(ingredient, amount, endpoint, online);
                    return reserved.isEmpty()
                            ? target.reserveFromInventory(ingredient, amount, online)
                            : reserved;
                }

                @Override
                public void onMissing(Ingredient ingredient, ResourceLocation stepId,
                                      ExtractionLedger target, boolean allowPhysicalFallback) {
                    RSIntegrationMod.LOGGER.error(ctx.format(
                            "Step {}: missing ingredient, aborting"), stepId);
                }

                @Override
                public void logVirtualInventory(String context) {
                    RSIntegrationMod.LOGGER.debug(ctx.format(
                            "Virtual inventory " + context));
                }

                @Override
                public void logLedgerState(ExtractionLedger target) {
                    RSIntegrationMod.LOGGER.debug(ctx.format(
                            "Ledger state " + target.state()));
                }
            };
            boolean crafted = FlatCraftExecutor.execute(steps, player, virtualInventory,
                    ledger, true, new FlatCraftExecutor.Context(
                            player.serverLevel(), ctx, steps.isEmpty() ? null : steps.get(steps.size() - 1).recipeId(),
                            null, host, Map.of()));
            if (!crafted) return false;

            if (!ledger.commitToEndpoint(endpoint, player)) {
                RSIntegrationMod.LOGGER.error(ctx.format("executeCraftingSteps: commit failed for {} steps"), steps.size());
                return false;
            }

            // 剩余虚拟库存写回存储，装不下的返还给玩家。
            for (ItemStack vi : virtualInventory) {
                if (!vi.isEmpty()) {
                    if (endpoint != null) {
                        ItemStack remainder = CraftStorageEndpoint.insertInternal(endpoint, player, vi, false)
                                .remainder().orElse(ItemStack.EMPTY);
                        if (!remainder.isEmpty()) {
                            PlayerUtils.safeGiveToStorage(player, remainder, endpoint);
                        }
                    } else {
                        PlayerUtils.safeGiveToStorage(player, vi.copy(), null);
                    }
                }
            }

            return true;
        }
    }

    static boolean execute(List<ResolutionStep> vanillaSteps,
                           ServerPlayer online, List<ItemStack> workingInventory,
                           ExtractionLedger executionLedger, boolean allowPhysicalFallback,
                           Context context) {
        return executeDetailed(vanillaSteps, online, workingInventory, executionLedger,
                allowPhysicalFallback, context).status() == Status.SUCCESS;
    }

    static ExecutionResult executeDetailed(
            List<ResolutionStep> vanillaSteps,
            ServerPlayer online, List<ItemStack> workingInventory,
            ExtractionLedger executionLedger, boolean allowPhysicalFallback,
            Context context) {
        ServerLevel level = context.level();
        RecipeManager recipeManager = level.getRecipeManager();
        RegistryAccess registryAccess = level.registryAccess();
        CraftLogContext log = context.logContext();
        RSIntegrationMod.LOGGER.debug(log.format(
                "executeVanillaStepsInline: {} vanilla steps"), vanillaSteps.size());
        context.host().logVirtualInventory("before batch");

        for (ResolutionStep step : vanillaSteps) {
            ResourceLocation stepId = step.recipeId();
            int executions = step.executions();
            Recipe<?> recipe = recipeManager.byKey(stepId).orElse(null);
            if (recipe == null && step.modType() == ModType.FLUID_CONTAINER) {
                recipe = VirtualRecipeCatalogs.server().published(level, stepId);
            }
            if (recipe == null) {
                RSIntegrationMod.LOGGER.debug(log.format("  step {} not found in recipe manager"), stepId);
                continue;
            }
            if (HistoryStagesCompat.isRecipeLocked(recipe, online)) {
                CraftChatNotifier.sendError(online, "rsi.generic.error.recipe_stage_missing");
                RSIntegrationMod.LOGGER.debug(log.format("  step {} blocked by History Stages"), stepId);
                return new ExecutionResult(Status.FAILURE, CraftFailureCode.START_REJECTED,
                        "history stage blocked " + stepId);
            }
            RSIntegrationMod.LOGGER.debug(log.format("  processing step: {} x{}"), stepId, executions);
            if (recipe instanceof FluidContainerRecipe conversion
                    && !FluidContainerCatalog.isValid(conversion)) {
                return new ExecutionResult(Status.FAILURE, CraftFailureCode.CONTRACT_INCOMPATIBLE,
                        "invalid fluid container recipe " + stepId);
            }

            if (recipe instanceof CraftingRecipe craftingRecipe) {
                List<IngredientSpec> specs = RecipeIngredients.extractCraftingIngredientSpecs(craftingRecipe);
                specs = SlashBladeRecipeHandler.requireOutput(recipe, specs, registryAccess, step.syntheticOutput());
                specs = MaterialLocks.narrowSpecs(stepId, specs, context.materialLocks());
                ItemStack terminalOutput = terminalOutputFor(stepId, craftingRecipe, registryAccess, context);
                if (!terminalOutput.isEmpty()
                        && !SelfAmplifyingRecipePolicy.isSelfAmplifying(specs, terminalOutput)) {
                    specs = specs.stream().map(spec -> SelfAmplifyingRecipePolicy
                            .excludeNonProductiveSelfCandidate(spec, terminalOutput)).toList();
                }
                if (context.catalystState() != null) {
                    specs = bindRecordedTransitions(specs, context.catalystState().transitionInputs());
                }
                StableRecipeBatch.Result stableBatch = StableRecipeBatch.tryExecuteDetailed(
                        level, step, online, workingInventory, executionLedger, context);
                if (stableBatch.outcome() == StableRecipeBatch.Outcome.SUCCESS) continue;
                if (stableBatch.outcome() == StableRecipeBatch.Outcome.DEFERRED) {
                    return ExecutionResult.deferred(stableBatch.failureCode(),
                            stepId + ": " + stableBatch.detail());
                }
                if (stableBatch.outcome() == StableRecipeBatch.Outcome.FAILURE) {
                    return ExecutionResult.failure(
                            stepId + ": " + stableBatch.detail());
                }
                for (int execution = 0; execution < executions; execution++) {
                    if (!executeCraftingOnce(craftingRecipe, specs, stepId, online,
                            workingInventory, executionLedger, allowPhysicalFallback,
                            registryAccess, context)) {
                        return ExecutionResult.failure("ingredient reservation failed for " + stepId);
                    }
                }
                continue;
            }

            List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
            specs = MaterialLocks.narrowSpecs(stepId, specs, context.materialLocks());
            if (recipe instanceof SmithingTransformRecipe smithing) {
                specs = SmithingRecipeHandler.requireDemandedOutputTag(
                        smithing, specs, step.syntheticOutput());
            }
            if (specs == null || specs.isEmpty()) continue;

            List<ItemStack> consumedInputs = new ArrayList<>();
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                int stillNeeded = RecipeConsumption.requiredCount(spec, executions);
                boolean captured = false;
                var iterator = workingInventory.iterator();
                while (iterator.hasNext() && stillNeeded > 0) {
                    ItemStack available = iterator.next();
                    if (!IngredientMatcher.test(spec.ingredient(), available)) continue;
                    int take = Math.min(stillNeeded, available.getCount());
                    if (!captured) consumedInputs.add(available.copyWithCount(1));
                    captured = true;
                    available.shrink(take);
                    stillNeeded -= take;
                    if (available.isEmpty()) iterator.remove();
                }
                if (stillNeeded <= 0) continue;

                ItemStack reserved = ItemStack.EMPTY;
                if (allowPhysicalFallback) {
                    reserved = context.host().reserve(executionLedger,
                            spec.ingredient(), stillNeeded, online);
                    if (reserved.isEmpty()) {
                        reserved = executionLedger.reserveFromInventory(
                                spec.ingredient(), stillNeeded, online);
                    }
                }
                if (reserved.isEmpty()) {
                    context.host().onMissing(spec.ingredient(), stepId,
                            executionLedger, allowPhysicalFallback);
                    return ExecutionResult.failure("ingredient reservation failed for " + stepId);
                }
                if (!captured) consumedInputs.add(reserved.copyWithCount(1));
            }

            ItemStack result = recipe instanceof SmithingTransformRecipe smithing
                    ? SmithingRecipeHandler.assembleTransform(smithing, consumedInputs, registryAccess)
                    : ModRecipeHandlers.tryGetResultItem(recipe, registryAccess);
            if (!result.isEmpty()) {
                ItemStack produced = result.copyWithCount(
                        SaturatingLongMath.clampToInt((long) result.getCount() * executions));
                addToInventory(workingInventory, produced);
                if (!(recipe instanceof FluidContainerRecipe)) context.host().onCrafted(produced);
                ExternalItemProgressBridge.enqueueCrafted(online, produced);
            }
            for (ItemStack secondary : ModRecipeHandlers.tryGetSecondaryOutputs(recipe, registryAccess)) {
                ItemStack produced = secondary.copyWithCount(SaturatingLongMath.clampToInt((long) secondary.getCount() * executions));
                addToInventory(workingInventory, produced);
                if (!(recipe instanceof FluidContainerRecipe)) context.host().onCrafted(produced);
            }
            // 排空节点已显式返回容器，不能再按桶的 crafting remainder 重复返还。
            if (recipe instanceof FluidContainerRecipe) continue;
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                for (ItemStack stack : spec.ingredient().getItems()) {
                    if (stack.isEmpty()) continue;
                    try {
                        ItemStack remainder = stack.getCraftingRemainingItem();
                        if (!remainder.isEmpty()) {
                            addToInventory(workingInventory, remainder.copyWithCount(
                                    RecipeConsumption.requiredCount(spec, executions)));
                            break;
                        }
                    } catch (Exception exception) {
                        RSIntegrationMod.LOGGER.debug(log.format(
                                "getCraftingRemainingItem failed"), exception);
                    }
                }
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

    static List<IngredientSpec> bindRecordedTransitions(List<IngredientSpec> specs,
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
                                               ExtractionLedger executionLedger,
                                               boolean allowPhysicalFallback,
                                               RegistryAccess registryAccess,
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

            ItemStack reserved = ItemStack.EMPTY;
            if (allowPhysicalFallback) {
                reserved = context.host().reserve(executionLedger, ingredient, stillNeeded, online);
                if (reserved.isEmpty()) {
                    reserved = executionLedger.reserveFromInventory(ingredient, stillNeeded, online);
                }
            }
            if (reserved.isEmpty()) {
                modifiedSlots.forEach((index, original) -> {
                    if (index < workingInventory.size()) workingInventory.set(index, original);
                    else workingInventory.add(original);
                });
                context.host().onMissing(ingredient, stepId, executionLedger, allowPhysicalFallback);
                return false;
            }
            if (!captured && ingIdx < consumed.length) {
                consumed[ingIdx] = reserved.copyWithCount(1);
            }
        }

        ItemStack result = CraftingGridOperations.assembleCraftingOutput(recipe, consumed, online);
        if (result.isEmpty()) result = ModRecipeHandlers.tryGetResultItem(recipe, registryAccess);
        if (!result.isEmpty()) {
            addToInventory(workingInventory, result);
            context.host().onCrafted(result);
            ExternalItemProgressBridge.enqueueCrafted(online, result);
        }
        List<ItemStack> remainders = CraftingGridOperations.getRecipeRemaindersBySpec(recipe, consumed);
        if (context.catalystState() != null) context.catalystState().record(specs, consumed, remainders);
        for (ItemStack remainder : remainders) {
            int remainderExecutions = IngredientMatcher.remainderExecutions(remainder, specs, 1);
            addToInventory(workingInventory, remainder.copyWithCount(
                    SaturatingLongMath.clampToInt((long) remainder.getCount() * remainderExecutions)));
        }
        return true;
    }

    private static void addToInventory(List<ItemStack> inventory, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        for (ItemStack existing : inventory) {
            if (ItemStack.isSameItemSameTags(existing, stack)) {
                existing.grow(stack.getCount());
                return;
            }
        }
        inventory.add(stack.copy());
    }
}
