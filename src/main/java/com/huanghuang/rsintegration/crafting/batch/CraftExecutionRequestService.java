package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.model.ActiveRootRecipe;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.MaterialAccess;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.CraftingResolver;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.crafting.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotCategoryPlanning;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotInventory;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRecipeHandler;
import com.huanghuang.rsintegration.mods.farmersdelight.MinersDelightCopperPotSupport;
import com.huanghuang.rsintegration.mods.farmersdelight.FarmersDelightRecipeHandler;
import com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.mods.goety.GoetyRecipeHandler;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualAltarBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/** 解析执行请求，校验确认计划并向统一提交服务交接。 */
final class CraftExecutionRequestService {
    private static final LogSampler FAILURE_LOG_SAMPLER = new LogSampler(2_000);
    @Nullable
    private static volatile Map<String, Set<Item>> itemTypesByDescriptionIdCache;

    private CraftExecutionRequestService() {}

    private static Map<StackKey, Long> listAvailable(ServerPlayer player,
                                                          @Nullable CraftStorageEndpoint endpoint) {
        return MaterialSources.listAllAvailableFresh(player, endpoint);
    }

    private static DirectReservationCheck probeDirectTerminalReservation(
            ServerPlayer player, ResourceLocation recipeId,
            List<ScaledIngredientSpec> specs,
            Map<StackKey, Long> available, @Nullable CraftStorageEndpoint endpoint) {
        if (specs.stream().noneMatch(spec -> spec != null && !spec.isEmpty())) {
            return new DirectReservationCheck(false, "no-fixed-inputs", "unknown");
        }
        DirectMaterialAllocator.Result allocation =
                DirectMaterialAllocator.allocateScaled(specs, available);
        if (!allocation.feasible()) {
            int index = allocation.missingIngredientIndex();
            ScaledIngredientSpec missing =
                    index >= 0 && index < specs.size() ? specs.get(index) : null;
            String material = missing == null ? "unknown"
                    : CraftingText.describeIngredient(missing.ingredient()).getString();
            String nbtMode = missing == null ? "unknown"
                    : ImmutableRecipeGraphProjector.nbtMatchMode(missing.ingredient()).name();
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-DirectReserve] unavailable recipe={} ingredientIndex={} material={} missing={} nbtMode={}",
                    recipeId, index, material, allocation.missingCount(), nbtMode);
            return new DirectReservationCheck(false, material, nbtMode);
        }

        try (ExtractionLedger probe = ExtractionLedger.external()) {
            if (endpoint != null) probe.setStorageEndpoint(endpoint);
            for (DirectMaterialAllocator.Allocation fragment : allocation.allocations()) {
                ItemStack template = fragment.material().toStack();
                long remaining = fragment.count();
                while (remaining > 0L) {
                    int chunk = SaturatingLongMath.clampToInt(remaining);
                    ItemStack reserved = endpoint != null
                            ? probe.reserveExactAcrossNetworkAndInventory(
                                    template, chunk, endpoint, player)
                            : probe.reserveExactAcrossNetworkAndInventory(
                                    template, chunk, (CraftStorageEndpoint) null, player);
                    if (reserved.isEmpty() || reserved.getCount() != chunk) {
                        probe.rollback(player);
                        String material = String.valueOf(BuiltInRegistries.ITEM.getKey(template.getItem()))
                                + (template.hasTag() ? template.getTag() : "");
                        RSIntegrationMod.LOGGER.debug(
                                "[RSI-DirectReserve] live reservation rejected recipe={} material={} count={} directAllocation=true",
                                recipeId, material, remaining);
                        return new DirectReservationCheck(false, material, "EXACT_ALLOCATION");
                    }
                    remaining -= chunk;
                }
            }
            probe.rollback(player);
        }
        RSIntegrationMod.LOGGER.debug(
                "[RSI-DirectReserve] ready recipe={} specs={} fragments={} plannerBypassed=true",
                recipeId, specs.size(), allocation.allocations().size());
        return new DirectReservationCheck(true, "", "");
    }

    private record DirectReservationCheck(boolean available, String missingMaterial,
                                          String nbtMode) {}

    private static List<ScaledIngredientSpec> selectedTerminalInputs(ServerPlayer player,
            Recipe<?> recipe, @Nullable ModType type, List<IngredientSpec> specs, ItemStack output, int count,
            ResourceLocation dim, BlockPos pos, Map<String, ItemStack> materialLocks) {
        var inputs = MaterialLocks.narrowScaledSpecs(recipe.getId(),
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(recipe, specs, output, count), materialLocks);
        if (type != null && ModIds.ID_SUMMONING_RITUALS.equals(type.id())) {
            inputs = SummoningRitualAltarBatchDelegate.planningScaledMaterials(player, recipe, dim, pos, inputs);
        }
        return ModRecipeHandlers.claimFor(recipe).winner().getScaledTerminalIngredients(recipe, inputs);
    }

    private static int typedResolverBudgetMs() {
        try {
            return typedResolverBudgetMs(
                    RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS.get());
        } catch (Exception ignored) {
            return RSIntegrationConfig.DEFAULT_CRAFTING_RESOLVE_TIMEOUT_MS;
        }
    }

    static int typedResolverBudgetMs(int resolveTimeoutMs) {
        return Math.max(1, resolveTimeoutMs);
    }

    @Nullable
    private static List<IngredientSpec> crockPotInputs(Recipe<?> recipe, @Nullable ItemStack target,
            @Nullable CraftStorageEndpoint endpoint, ServerPlayer player,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dimension, player);
        var specs = CrockPotCategoryPlanning.ingredients(CrockPotCategoryPlanning.capture(
                MaterialAccess.EXTERNAL, recipe, target, endpoint, player, level, CrockPotInventory.planningSlots(level, position)));
        if (specs == null) CraftChatNotifier.sendError(player, Component.translatable("rsi.crockpot.error.food_values"));
        return specs;
    }

    private static boolean tryExecuteCachedCraftingPlan(
            ServerPlayer player, Recipe<?> recipe, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, @Nullable ResourceLocation dim,
            @Nullable BlockPos pos, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
            OutputDestination outputDestination, MachineSelectionMode machineSelectionMode,
            @Nullable CraftStorageEndpoint storageEndpoint,
            PlanCache.Entry cached, Map<String, ItemStack> materialLocks, long confirmedPreviewRequestId,
            @Nullable Runnable refreshQuote, @Nullable DynamicTargetRecipeProvider.Target dynamicTarget) {
        ModType terminalType = ModType.findById(cached.plan().executionModTypeId());
        if (terminalType == null) terminalType = CraftPlanningApplicationService.modTypeForCachedExecution(recipe);
        var terminalMode = CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput) ? null : CraftTerminalSteps.mode(recipe);
        if (cached.resolvedGraph() == null) {
            // 已展示的成功计划不能在确认后改走另一条未展示的递归路线。
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.plan.failure.planning_cancelled"));
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Generic] Refusing preview without material flow recipe={}", recipeId);
            return true;
        }
        // 回传物品只用于确认身份；显示同步字段不能覆盖服务端计划的产物 NBT 或能力。
        targetOutput = CraftConfirmationTarget.executionTarget(cached.plan()).copy();
        ItemStack recipeOutput = dynamicTarget == null ? resolveCachedRecipeOutput(
                recipe, player.serverLevel().registryAccess(), targetOutput) : dynamicTarget.output();
        recipeOutput = CraftMachineBindingSupport.routeRecipeOutput(terminalType, recipeOutput);
        if ((recipeOutput.isEmpty() && terminalMode != TerminalMode.SIDE_EFFECT) || dynamicTarget != null
                && !ItemStack.isSameItemSameTags(recipeOutput, targetOutput)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.plan.failure.planning_cancelled"));
            return true;
        }
        ResolutionStep terminalStep = terminalMode != null
                ? CraftTerminalSteps.selectedTerminalStep(recipeId, terminalType, inferMode,
                        repeatCount, terminalMode, CraftTerminalSteps.selectedOutput(
                                recipe, terminalMode, recipeOutput, targetOutput))
                : terminalType == ModType.GENERIC
                && recipe instanceof CraftingRecipe
                ? CraftTerminalSteps.genericTerminalStep(recipeId, repeatCount)
                : CraftTerminalSteps.backgroundPhysicalTerminalStep(
                        recipeId, terminalType, inferMode, repeatCount);
        if (dynamicTarget == null) {
            recipeOutput = CraftTerminalSteps.selectTerminalGraphOutput(recipe, recipeOutput, targetOutput);
        }
        try {
            CraftPlanGraph completeGraph = cached.terminalEmbedded()
                    ? cached.resolvedGraph()
                    : dynamicTarget != null
                    ? CraftTerminalSteps.composeBoundTerminal(cached.resolvedGraph(), terminalStep, recipeOutput, recipe)
                    : CraftTerminalSteps.composeEquivalentTerminalGraph(
                            cached.resolvedGraph(), terminalStep, recipeOutput,
                            player.serverLevel());
            CraftExecutionService.launchGraph(player, storageEndpoint, completeGraph,
                    recipeId, null, targetOutput, outputDestination,
                    machineSelectionMode, dim, pos, forcedRecipes, materialLocks,
                    confirmedPreviewRequestId, chain -> {
                        chain.useInitialSourceQuote(cached.snapshot().extensionStock());
                        chain.onInitialQuoteChanged(refreshQuote);
                    });
            return true;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Generic] Cannot start cached crafting graph for {}",
                    recipeId, exception);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.progress.reason.internal_error"));
            return true;
        }
    }

    static ItemStack resolveCachedRecipeOutput(
            Recipe<?> recipe, RegistryAccess access, @Nullable ItemStack targetOutput) {
        var provider = DynamicTargetRecipeProvider.find(recipe);
        if (provider == null) {
            var output = ModRecipeHandlers.tryGetResultItem(recipe, access);
            return CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput)
                    ? CraftTerminalSteps.selectFrozenItemTarget(recipe, output, targetOutput) : output;
        }
        var selection = provider.freeze(recipe, targetOutput);
        return selection == null ? ItemStack.EMPTY : selection.output();
    }

    private static void queueDynamicTarget(
            ServerPlayer player, Recipe<?> recipe, @Nullable ModType modType,
            DynamicTargetRecipeProvider.Target target, int repeatCount, boolean inferMode, boolean preparation,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos, @Nullable CraftStorageEndpoint endpoint,
            @Nullable StorageReference reference, OutputDestination destination, MachineSelectionMode machineMode,
            Map<String, String> forced, @Nullable Map<ResourceLocation, ResourceLocation> overrides,
            Map<String, ItemStack> locks, PlanningPreferences preferences) {
        if (preparation && !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.auto_craft_disabled");
            return;
        }
        if (preparation && endpoint == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.network_unavailable");
            return;
        }
        if (modType == null || !CraftMachineBindingSupport.hasBindingForExecutionType(player, recipe, modType)) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.no_bound_machine");
            return;
        }
        var specs = MaterialLocks.narrowScaledSpecs(recipe.getId(),
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                        recipe, target.terminalInputs(), target.output(), repeatCount), locks);
        CraftPureExecutionPlanner.queueDynamicTarget(player, recipe, target, modType.id(), repeatCount,
                inferMode, specs, preparation, dim, pos, endpoint, reference, destination, machineMode,
                forced, overrides == null ? Map.of() : overrides, locks, preferences);
    }

    private static void tryPrepareIntermediateMaterials(
            ServerPlayer player, ResourceLocation recipeId, Recipe<?> recipe,
            @Nullable ModType modType, List<ScaledIngredientSpec> specs,
            ItemStack recipeOutput,
            @Nullable Map<ResourceLocation, ResourceLocation> forcedOverrides,
            CraftStorageEndpoint storageEndpoint,
            MachineSelectionMode machineSelectionMode,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos,
            Map<String, ItemStack> materialLocks) {
        Map<StackKey, Long> available = listAvailable(player, storageEndpoint);
        List<String> missing = new ArrayList<>();
        CraftPlanGraph graph;
        try {
            graph = CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)
                    ? CraftingResolver.resolveMachineGraphForScaledSpecsWithTypes(
                            specs, available, player.serverLevel(), player, storageEndpoint, missing,
                            forcedOverrides, true, typedResolverBudgetMs(),
                            new ActiveRootRecipe(recipeId, recipeOutput), materialLocks)
                    : CraftingResolver.resolveGraphForScaledSpecsWithTypes(
                            specs, available, player.serverLevel(), player, storageEndpoint, missing,
                            forcedOverrides, true, typedResolverBudgetMs(),
                            new ActiveRootRecipe(recipeId, recipeOutput), materialLocks);
        } catch (CraftingPlanningTimeoutException timeout) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.preparation.failed", recipeId.toString()));
            return;
        }

        Component unresolvedIntermediate = CraftPreparationPlans.summarizeUnresolvedInputs(graph);
        Component stillMissing = CraftPreparationPlans.summarizePreparationMissing(graph);
        if (stillMissing == null && !missing.isEmpty()) {
            stillMissing = CraftingText.formatMissingSummary(missing);
        }
        CraftPlanGraph executableGraph = CraftPreparationPlans.pruneBlocked(graph);
        if (!CraftPreparationPlans.isExecutable(executableGraph)) {
            if (!graph.unresolvedDemands().isEmpty()) {
                if (unresolvedIntermediate == null && !missing.isEmpty()) {
                    unresolvedIntermediate = CraftingText.formatMissingSummary(missing);
                }
                if (unresolvedIntermediate == null) {
                    unresolvedIntermediate = Component.translatable("rsi.plan.unknown_item");
                }
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.preparation.blocked", unresolvedIntermediate));
                return;
            }
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.preparation.none", recipeId.toString(),
                    stillMissing == null ? Component.literal("-") : stillMissing));
            return;
        }

        if (executableGraph.nodes().size() != graph.nodes().size()) {
            RSIntegrationMod.LOGGER.info(
                    "[RSI-Preparation] partial graph recipe={} keptNodes={} skippedNodes={} unresolvedInputs={}",
                    recipeId, executableGraph.nodes().size(),
                    graph.nodes().size() - executableGraph.nodes().size(),
                    graph.unresolvedDemands().size());
        }
        Component products = CraftPreparationPlans.summarizePreparedOutputs(executableGraph);
        if (products == null) products = Component.translatable("rsi.plan.unknown_item");
        if (stillMissing == null) stillMissing = Component.literal("-");
        CraftExecutionService.launchPreparation(player, executableGraph, recipeId, storageEndpoint,
                dim, pos, machineSelectionMode, products, stillMissing, materialLocks, forcedOverrides);
    }

    private static void launchGraphAsyncChain(ServerPlayer player, CraftPlanGraph graph,
                                               @Nullable CraftStorageEndpoint storageEndpoint,
                                               ResourceLocation recipeId,
                                               Map<String, String> forcedRecipes,
                                               @Nullable ResourceLocation dim,
                                               @Nullable BlockPos pos,
                                               @Nullable ItemStack targetOutput,
                                               OutputDestination outputDestination,
                                               MachineSelectionMode machineSelectionMode, Map<String, ItemStack> materialLocks) {
        CraftExecutionService.launchGraph(
                player, storageEndpoint, graph, recipeId, null, targetOutput,
                outputDestination, machineSelectionMode, dim, pos, forcedRecipes,
                materialLocks, 0L, chain -> {});
    }

    static void tryResolveTypedGraphOnly(
                                   ServerPlayer player, ResourceLocation recipeId,
                                   Map<String, String> forcedRecipes,
                                   @Nullable ResourceLocation dim,
                                   @Nullable BlockPos pos,
                                   int repeatCount, boolean inferMode,
                                   @Nullable ItemStack baseItem,
                                   @Nullable ItemStack targetOutput,
                                   OutputDestination outputDestination,
                                   MachineSelectionMode machineSelectionMode,
                                   @Nullable StorageReference storageReference,
                                   Map<String, ItemStack> materialLocks) {
        tryResolveTypedGraphOnly(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode, storageReference, materialLocks,
                PlanningPreferences.empty(), null);
    }

    static void tryResolveTypedGraphOnly(
            ServerPlayer player, ResourceLocation recipeId, Map<String, String> forcedRecipes,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput, OutputDestination outputDestination,
            MachineSelectionMode machineSelectionMode, @Nullable StorageReference storageReference,
            Map<String, ItemStack> materialLocks, PlanningPreferences preferences,
            @Nullable RegisteredMaterialSources.StockSnapshot capturedStock) {
        tryResolve(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode,
                storageReference, materialLocks, true, false, preferences, 0L, null, capturedStock);
    }

    static void tryResolve(ServerPlayer player, ResourceLocation recipeId,
                                   Map<String, String> forcedRecipes,
                                   @Nullable ResourceLocation dim,
                                   @Nullable BlockPos pos,
                                   int repeatCount, boolean inferMode,
                                   @Nullable ItemStack baseItem,
                                   @Nullable ItemStack targetOutput,
                                   OutputDestination outputDestination,
                                   MachineSelectionMode machineSelectionMode,
                                   @Nullable StorageReference storageReference,
                                   Map<String, ItemStack> materialLocks,
                                   boolean typedGraphOnly,
                                   boolean partialPreparation,
                                   PlanningPreferences preferences, long confirmedPreviewRequestId,
                                   @Nullable Runnable refreshQuote) {
        tryResolve(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode, storageReference,
                materialLocks, typedGraphOnly, partialPreparation, preferences, confirmedPreviewRequestId, refreshQuote, null);
    }

    private static void tryResolve(
            ServerPlayer player, ResourceLocation recipeId, Map<String, String> forcedRecipes,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput, OutputDestination outputDestination,
            MachineSelectionMode machineSelectionMode, @Nullable StorageReference storageReference,
            Map<String, ItemStack> materialLocks, boolean typedGraphOnly, boolean partialPreparation,
            PlanningPreferences preferences, long confirmedPreviewRequestId, @Nullable Runnable refreshQuote,
            @Nullable RegisteredMaterialSources.StockSnapshot capturedStock) {
        PlanningPreferences selected = preferences == null ? PlanningPreferences.empty() : preferences;
        try (MaterialSourceSelection.Scope ignored = selected.materialSources().enter()) {
            tryResolveWithSources(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode,
                    baseItem, targetOutput, outputDestination, machineSelectionMode, storageReference,
                    materialLocks, typedGraphOnly, partialPreparation, selected, confirmedPreviewRequestId, refreshQuote, capturedStock);
        }
    }

    private static void tryResolveWithSources(ServerPlayer player, ResourceLocation recipeId,
                                   Map<String, String> forcedRecipes,
                                   @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                   int repeatCount, boolean inferMode,
                                   @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
                                   OutputDestination outputDestination,
                                   MachineSelectionMode machineSelectionMode,
                                   @Nullable StorageReference storageReference,
                                   Map<String, ItemStack> materialLocks, boolean typedGraphOnly,
                                   boolean partialPreparation, PlanningPreferences preferences,
                                   long confirmedPreviewRequestId, @Nullable Runnable refreshQuote,
                                   @Nullable RegisteredMaterialSources.StockSnapshot capturedStock) {
        PlanningPreferences safePreferences = preferences == null
                ? PlanningPreferences.empty() : preferences;
        boolean sourceSelectionOnly = safePreferences.recipeChoices().isEmpty()
                && safePreferences.ingredientChoices().isEmpty() && safePreferences.excludedRecipes().isEmpty();
        CraftForcedRecipeOverrides.Resolution forcedResolution =
                CraftForcedRecipeOverrides.resolve(player, forcedRecipes);
        if (!forcedResolution.valid()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.invalid_forced_recipe",
                    forcedResolution.invalidKey(), forcedResolution.invalidRecipe()));
            return;
        }
        Map<ResourceLocation, ResourceLocation> forcedOverrides =
                forcedResolution.overrides();

        Recipe<?> recipe = CraftRecipeResolver.resolve(player.serverLevel(), recipeId);
        if (recipe == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return;
        }
        if (safePreferences.excludes(recipeId)) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.plan.failure.recipe_excluded"));
            return;
        }
        if (HistoryStagesCompat.isRecipeLocked(recipe, player)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_stage_missing"));
            return;
        }
        if (recipe instanceof CraftingRecipe craftingRecipe
                && !CraftingGridOperations.isCraftingRecipeAvailable(craftingRecipe, player)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_stage_missing"));
            return;
        }
        if (recipe instanceof CraftingRecipe crafting && KubeJsCraftingSemantics.isKubeJsRecipe(crafting)) {
            if (!ImmutableRecipeGraphProjector.isReady(player.serverLevel())) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return;
            }
            if (CraftTerminalSteps.hasUnfrozenTransform(crafting,
                    ImmutableRecipeGraphProjector.capture(player.serverLevel()).recipesById().get(recipeId))) {
                CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                return;
            }
        }
        ModType modType = CraftMachineBindingSupport.resolveExecutionModType(player, recipe, dim, pos);

        if (OpenBoundMachineGuiPacket.isFaApplyModifier(recipe)) {
            OpenBoundMachineGuiPacket.openSmithingForFaModifier(player, recipeId, baseItem);
            return;
        }

        var dynamicProvider = DynamicTargetRecipeProvider.find(recipe);
        final DynamicTargetRecipeProvider.Target dynamicTarget;
        try {
            dynamicTarget = dynamicProvider == null ? null : dynamicProvider.freeze(recipe, targetOutput, player.serverLevel(), baseItem);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return;
        }
        if (dynamicProvider != null && dynamicTarget == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        List<IngredientSpec> specs;
        if (dynamicTarget != null) {
            specs = dynamicTarget.terminalInputs();
        } else {
            specs = RecipeIngredients.extractIngredientSpecs(recipe);
            specs = RecipeIngredients.applyPlanningIngredientContext(recipe, player, specs, inferMode);
        }
        if (modType != null && ModIds.ID_MD_COPPER_POT.equals(modType.id())) {
            specs = MinersDelightCopperPotSupport.adaptIngredientSpecs(
                    specs, recipe, player.serverLevel().registryAccess());
        }
        if (specs == null || specs.isEmpty() && CraftTerminalSteps.mode(recipe) == null && !CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput)) {
            // 纯类别配方可没有固定原料，选定库存端点和机器后才能求解。
            if (!CrockPotRecipeHandler.hasCategoryConstraints(recipe)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.no_ingredients"));
                return;
            }
            specs = new ArrayList<>();
        }

        if (recipe instanceof SmithingTransformRecipe smithingRecipe) {
            specs = SmithingRecipeHandler.requireExactBase(smithingRecipe, specs, baseItem);
        }

        Map<String, IngredientNeed> grouped = new LinkedHashMap<>();
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            String key = spec.ingredient().toJson().toString();
            grouped.computeIfAbsent(key, k -> new IngredientNeed(spec.ingredient(), 0)).count += spec.count();
        }

        if (!partialPreparation && repeatCount > 1
                && GoetyRecipeHandler
                .requiresManualConfirmation(recipe)) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.manual_single_only"));
            return;
        }
        if (!partialPreparation
                && CraftExecutionPolicy.requiresBoundMachine(recipe, modType)
                && !CraftMachineBindingSupport.hasBindingForExecutionType(player, recipe, modType)) {
            CraftMachineBindingSupport.logBindingRejection("execute-entry", player, recipe, modType, dim, pos);
            // 第三方分类器可能漏掉包装过的锻造配方；报告绑定失败时不能解引用为空的机器类型。
            String bindingTypeId = modType != null
                    ? modType.id()
                    : CraftExecutionPolicy.isSmithingRecipe(recipe) ? "smithing" : "unknown";
            CraftChatNotifier.sendError(player,
                    "rsi.generic.error.no_bound_machine", SharedText.machineTypeName(bindingTypeId));
            return;
        }
        if (!partialPreparation && modType != null && modType.isVirtual()) {
            ModRecipeHandler virtualHandler = ModRecipeHandlers.claimFor(recipe).winner();
            if (virtualHandler == null || virtualHandler.modType(recipe) != modType
                    || !virtualHandler.isAvailableForPlanning(recipe, player)) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.error.execution_context", recipeId));
                return;
            }
        }
        // 入料后端与产物去向独立。即使产物进背包，也可从选定后端预留材料；未安装 RS 时，背包路径不得触及其类型。
        CraftStorageEndpoint storageEndpoint;
        StorageReference selectedStorageReference = storageReference;
        if (storageReference != null) {
            var resolved = CraftStorageEndpoints.resolve(storageReference, player);
            if (resolved.isEmpty()) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Storage] selected reference unavailable; refusing backend fallback backend={} id={} player={}",
                        storageReference.backendId(), storageReference.networkId(),
                        player.getGameProfile().getName());
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.error.network_unavailable"));
                return;
            }
            storageEndpoint = resolved.orElseThrow();
            selectedStorageReference = storageEndpoint.session().reference();
        } else {
            // 未指定引用时由统一选择服务决定绑定、默认和发现网络。
            storageEndpoint = CraftPlanStorageService.resolveEndpoint(
                    player, dim, pos, modType);
            if (storageEndpoint != null) {
                selectedStorageReference = storageEndpoint.session().reference();
            }
        }
        RSIntegrationMod.LOGGER.debug(
                "[RSI-ExecAvail] recipe={} preparation={} endpoint={} reference={} destination={}",
                recipeId, partialPreparation,
                storageEndpoint == null ? "none" : storageEndpoint.session().reference().backendId(),
                selectedStorageReference == null ? "default" : selectedStorageReference,
                outputDestination);
        ResourceLocation effectiveDim = dim;
        BlockPos effectivePos = pos;
        if ((effectiveDim == null || effectivePos == null) && modType != null && modType.isVirtual()) {
            effectiveDim = player.level().dimension().location();
            effectivePos = player.blockPosition();
        } else if ((effectiveDim == null || effectivePos == null)
                && CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)) {
            String reqKeyword = CraftRecipeResolver.machineKeyword(recipe);
            List<AltarBindingRegistry.BoundMachine> boundMachines = new ArrayList<>(
                    AltarBindingRegistry.getBoundMachinesForRecipe(player, modType, recipeId));
            if (ModIds.GOETY.equals(modType.id())) {
                MachineCandidateView ready = GoetyBatchDelegate.firstReadyPlanMachine(
                        player, recipe, storageEndpoint);
                if (ready != null) {
                    boundMachines.sort(Comparator.comparingInt(machine ->
                            machine.dim().toString().equals(ready.dimension())
                                    && machine.pos().getX() == ready.x()
                                    && machine.pos().getY() == ready.y()
                                    && machine.pos().getZ() == ready.z() ? 0 : 1));
                }
            } else if (ModIds.ID_SUMMONING_RITUALS.equals(modType.id())) {
                List<MachineCandidateView> candidates =
                        SummoningRitualAltarBatchDelegate.getPlanMachineCandidates(player, recipe);
                MachineCandidateView ready = candidates.stream()
                        .filter(candidate -> candidate.state() == MachineCandidateView.State.READY)
                        .findFirst().orElse(null);
                if (ready != null) {
                    boundMachines.sort(Comparator.comparingInt(machine ->
                            machine.dim().toString().equals(ready.dimension())
                                    && machine.pos().getX() == ready.x()
                                    && machine.pos().getY() == ready.y()
                                    && machine.pos().getZ() == ready.z() ? 0 : 1));
                }
            }
            for (var m : boundMachines) {
                if (reqKeyword != null && m.blockKey() != null && !m.blockKey().contains(reqKeyword))
                    continue;
                effectiveDim = m.dim();
                effectivePos = m.pos();
                if (storageEndpoint == null && storageReference == null) {
                    storageEndpoint = CraftPlanStorageService.resolveEndpoint(
                            player, effectiveDim, effectivePos, modType);
                }
                break;
            }
        }

        final StorageReference executionStorageReference = dynamicTarget != null && storageEndpoint != null
                ? storageEndpoint.session().reference() : selectedStorageReference;

        if (dynamicTarget != null && partialPreparation) {
            queueDynamicTarget(player, recipe, modType, dynamicTarget, repeatCount, inferMode, true,
                    dim, pos, storageEndpoint, executionStorageReference, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        boolean frozenRoot = CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput);
        var terminalMode = frozenRoot ? null : CraftTerminalSteps.mode(recipe);
        boolean pureTerminal = !frozenRoot && CraftTerminalSteps.hasFrozenPrefix(recipe, terminalMode);
        if (partialPreparation) {
            if (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.error.auto_craft_disabled"));
                return;
            }
            if (storageEndpoint == null) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.error.network_unavailable"));
                return;
            }
            if (pureTerminal || frozenRoot) {
                var output = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
                var inputs = selectedTerminalInputs(player, recipe, modType, specs, output,
                        repeatCount, effectiveDim, effectivePos, materialLocks);
                CraftPureExecutionPlanner.queueTerminalPrefix(player, recipe, modType, terminalMode,
                        repeatCount, inferMode, inputs, output, true, dim, pos, storageEndpoint,
                        executionStorageReference, outputDestination, machineSelectionMode,
                        forcedRecipes, forcedOverrides, materialLocks, safePreferences);
                return;
            }
            ItemStack preparationOutput = CraftMachineBindingSupport.routeRecipeOutput(modType,
                    ModRecipeHandlers.tryGetResultItem(
                            recipe, player.serverLevel().registryAccess()));
            if (CrockPotRecipeHandler.hasCategoryConstraints(recipe)) {
                specs = crockPotInputs(recipe, targetOutput, storageEndpoint, player, effectiveDim, effectivePos);
                if (specs == null) return;
            }
            List<ScaledIngredientSpec> preparationSpecs =
                    CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, specs, preparationOutput, repeatCount);
            if (preparationSpecs.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.preparation.none", recipeId.toString(), "-"));
                return;
            }
            tryPrepareIntermediateMaterials(player, recipeId, recipe, modType,
                    preparationSpecs, preparationOutput, forcedOverrides,
                    storageEndpoint, machineSelectionMode, dim, pos, materialLocks);
            return;
        }

        var cachedPreview = CraftPlanningApplicationService.findValidatedExecutionPlan(
                player, recipeId, forcedRecipes, repeatCount, targetOutput, modType,
                dim, pos, executionStorageReference, materialLocks, confirmedPreviewRequestId, inferMode);
        if (cachedPreview.rejected()) {
            CraftChatNotifier.sendError(player, Component.translatable(cachedPreview.rejectionKey()));
            if (refreshQuote != null && RegisteredMaterialSources.QUOTE_CHANGED.equals(cachedPreview.rejectionKey())) {
                refreshQuote.run();
            }
            return;
        }
        if (cachedPreview.entry() != null
                && tryExecuteCachedCraftingPlan(player, recipe, recipeId, forcedRecipes,
                dim, pos, repeatCount, inferMode, baseItem, targetOutput,
                outputDestination, machineSelectionMode, storageEndpoint,
                cachedPreview.entry(), materialLocks, confirmedPreviewRequestId, refreshQuote, dynamicTarget)) {
            return;
        }

        if (dynamicTarget != null) {
            queueDynamicTarget(player, recipe, modType, dynamicTarget, repeatCount, inferMode, false,
                    dim, pos, storageEndpoint, executionStorageReference, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        if (pureTerminal) {
            if (effectiveDim == null || effectivePos == null) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.no_bound_machine");
                return;
            }
            var output = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
            if (terminalMode == TerminalMode.ACTUAL_OUTPUT) {
                output = CraftTerminalSteps.selectedOutput(recipe, terminalMode, output, targetOutput);
                if (output.isEmpty()) {
                    CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                    return;
                }
            }
            if (terminalMode == null) output = CraftTerminalSteps.selectTerminalGraphOutput(recipe, output, targetOutput);
            var inputs = selectedTerminalInputs(player, recipe, modType, specs, output,
                    repeatCount, effectiveDim, effectivePos, materialLocks);
            CraftPureExecutionPlanner.queueTerminalPrefix(player, recipe, modType, terminalMode,
                    repeatCount, inferMode, inputs, output, false, effectiveDim, effectivePos, storageEndpoint,
                    executionStorageReference, outputDestination, machineSelectionMode,
                    forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        if (frozenRoot) {
            CraftPureExecutionPlanner.queueFrozenRoot(player, recipe, specs, repeatCount, inferMode, effectiveDim,
                    effectivePos, storageEndpoint, executionStorageReference, targetOutput, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        if (CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, modType)
                && effectiveDim != null && effectivePos != null
                && modType != ModType.byId("smithing")) {
            if (modType != null) {
                List<IngredientSpec> executionSpecs = specs;
                if (CrockPotRecipeHandler.hasCategoryConstraints(recipe)) {
                    executionSpecs = crockPotInputs(recipe, targetOutput, storageEndpoint, player, effectiveDim, effectivePos);
                    if (executionSpecs == null) return;
                }
                ItemStack recipeOutput = ModRecipeHandlers.tryGetResultItem(
                        recipe, player.serverLevel().registryAccess());
                recipeOutput = CraftMachineBindingSupport.routeRecipeOutput(modType, recipeOutput);
                List<ScaledIngredientSpec> graphSpecs =
                        CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                        recipe, executionSpecs, recipeOutput, repeatCount);
                ModRecipeHandler graphHandler = ModRecipeHandlers.claimFor(recipe).winner();
                if (graphHandler != null) {
                    graphSpecs = graphHandler.getRecursiveScaledIngredients(recipe, graphSpecs);
                }
                if (ModIds.ID_SUMMONING_RITUALS.equals(modType.id())) {
                    graphSpecs = SummoningRitualAltarBatchDelegate.planningScaledMaterials(
                            player, recipe, effectiveDim, effectivePos, graphSpecs);
                }
                boolean slotTarget = CraftExecutionPolicy.hasBoundMachineSlots(recipe);
                if (slotTarget && !typedGraphOnly && CraftPureExecutionPlanner.queueSlotTarget(
                        player, recipe, repeatCount, inferMode, graphSpecs, dim, pos,
                        storageEndpoint, executionStorageReference, targetOutput, outputDestination,
                        machineSelectionMode, forcedRecipes, forcedOverrides == null ? Map.of() : forcedOverrides,
                        materialLocks, safePreferences)) return;
                Map<StackKey, Long> avail = listAvailable(player, storageEndpoint);
                logExecutionAvailability(recipeId, avail);
                var activeRoot = new ActiveRootRecipe(recipeId, recipeOutput,
                        FarmersDelightRecipeHandler.isCuttingBoardRecipe(recipe) ? repeatCount : 0);
                boolean physicalPureQueued = false;
                if (!slotTarget && !graphSpecs.isEmpty() && !typedGraphOnly && (sourceSelectionOnly || !materialLocks.isEmpty())) {
                    physicalPureQueued = CraftPureExecutionPlanner.queuePhysical(
                            player, recipe, recipeId, forcedRecipes, dim, pos, repeatCount,
                            inferMode, baseItem, targetOutput, outputDestination,
                            machineSelectionMode, storageEndpoint, executionStorageReference,
                            graphSpecs, recipeOutput, materialLocks, safePreferences);
                    if (physicalPureQueued) return;
                }
                List<String> missing = new ArrayList<>();
                CraftPlanGraph inputGraph;
                try {
                    inputGraph = null;
                    if (capturedStock == null) {
                        capturedStock = RevalidationStock.captureRevalidationStock(
                                player, storageEndpoint, safePreferences, recipeId);
                    }
                    for (int attempt = 0; attempt < 2; attempt++) {
                        missing.clear();
                        inputGraph = CraftingResolver.resolveGraphForScaledSpecsWithTypes(
                                graphSpecs, avail, player.serverLevel(), player, storageEndpoint, missing,
                                forcedOverrides, false, CraftExecutionPolicy.usesPhysicalMachineInputSlots(recipe),
                                typedResolverBudgetMs(), activeRoot, materialLocks, safePreferences, capturedStock);
                        if (missing.isEmpty()) break;
                        Map<StackKey, Long> refreshed = refreshMissingAvailability(
                                player, storageEndpoint, missing, avail);
                        if (refreshed == null) break;
                        avail = refreshed;
                    }
                } catch (CraftingPlanningTimeoutException timeout) {
                    if (!slotTarget && !graphSpecs.isEmpty() && !typedGraphOnly && (sourceSelectionOnly || !materialLocks.isEmpty())
                            && CraftPureExecutionPlanner.queuePhysical(player, recipe, recipeId,
                            forcedRecipes, dim, pos, repeatCount, inferMode, baseItem,
                            targetOutput, outputDestination, machineSelectionMode, storageEndpoint,
                            executionStorageReference, graphSpecs, recipeOutput,
                            materialLocks, safePreferences)) {
                        return;
                    }
                    throw timeout;
                }
                if (!missing.isEmpty()) {
                    logAvailabilityAudit(recipeId, storageEndpoint, missing, avail);
                    CraftChatNotifier.sendError(player, Component.translatable(
                            "rsi.generic.error.missing_materials", CraftingText.formatMissingSummary(missing)));
                    return;
                }
                ResolutionStep terminalStep = new ResolutionStep(recipeId, modType, recipeId,
                        List.of(), List.of(), inferMode, repeatCount);
                recipeOutput = CraftTerminalSteps.selectTerminalGraphOutput(recipe, recipeOutput, targetOutput);
                try {
                    CraftPlanGraph completeGraph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                            inputGraph, terminalStep, recipeOutput, player.serverLevel());
                    launchGraphAsyncChain(player, completeGraph, storageEndpoint,
                            recipeId, forcedRecipes, dim, pos,
                            targetOutput, outputDestination,
                            machineSelectionMode, materialLocks);
                } catch (IllegalArgumentException | ArithmeticException exception) {
                    RSIntegrationMod.LOGGER.warn(
                            "[RSI-Craft] terminal graph composition failed recipe={} reason={}",
                            recipeId, exception.getMessage());
                    CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                }
                return;
            }
        }

        // 普通合成也必须先形成完整终端图，不能直接走单步骤执行链。
        if (recipe instanceof CraftingRecipe craftingRecipe
                && !CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)) {
            // 普通工作台配方在后台规划，成功后按同一份材料轨迹执行。
            if (!typedGraphOnly && (sourceSelectionOnly || !materialLocks.isEmpty())
                    && CraftPureExecutionPlanner.queue(
                            player, craftingRecipe, recipeId, forcedRecipes,
                    dim, pos, repeatCount, inferMode, baseItem, targetOutput,
                    outputDestination, machineSelectionMode, storageEndpoint,
                    executionStorageReference, materialLocks, safePreferences)) {
                return;
            }
        }

        // 工作台共用预览的解析路径，避免执行选出另一条配方链。
        if (recipe instanceof CraftingRecipe cr2
                && !CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)
                && RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            Map<StackKey, Long> avail = listAvailable(player, storageEndpoint);
            logExecutionAvailability(recipeId, avail);
            List<String> missingCheck = new ArrayList<>();
            ItemStack recipeOutput = ModRecipeHandlers.tryGetResultItem(
                    cr2, player.serverLevel().registryAccess());
            List<ScaledIngredientSpec> scaledSpecs =
                    CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, CraftIngredientPlanMath.extractPlanIngredientSpecs(cr2), recipeOutput, repeatCount);
            CraftPlanGraph inputGraph;
            try {
                if (capturedStock == null) {
                    capturedStock = RevalidationStock.captureRevalidationStock(
                            player, storageEndpoint, safePreferences, recipeId);
                }
                inputGraph = CraftingResolver.resolveGraphForScaledSpecsWithTypes(
                        scaledSpecs, avail, player.serverLevel(),
                        player, storageEndpoint, missingCheck, forcedOverrides, false, false,
                        typedResolverBudgetMs(),
                        new ActiveRootRecipe(recipeId, recipeOutput),
                        materialLocks, safePreferences, capturedStock);
            } catch (CraftingPlanningTimeoutException timeout) {
                if (!typedGraphOnly && materialLocks.isEmpty()
                        && sourceSelectionOnly && CraftPureExecutionPlanner.queue(
                        player, cr2, recipeId, forcedRecipes, dim, pos,
                        repeatCount, inferMode, baseItem, targetOutput, outputDestination,
                        machineSelectionMode, storageEndpoint,
                        executionStorageReference, materialLocks, safePreferences)) {
                    return;
                }
                throw timeout;
            }
            List<ResolutionStep> planSteps = ExecutionEquivalence.projectFlatSteps(inputGraph);
            if (CraftTerminalSteps.canComposeEquivalentTerminalGraph(
                    inputGraph, planSteps, missingCheck)) {
                boolean physicalSteps = planSteps.stream().anyMatch(
                        step -> step.modType() != ModType.GENERIC);
                ResolutionStep terminalStep = CraftTerminalSteps.genericTerminalStep(recipeId, repeatCount);
                if (physicalSteps && storageEndpoint == null) {
                    CraftChatNotifier.sendError(player, Component.translatable(
                            "rsi.generic.error.network_unavailable"));
                    return;
                }
                recipeOutput = CraftTerminalSteps.selectTerminalGraphOutput(
                        recipe, recipeOutput, targetOutput);
                try {
                    CraftPlanGraph completeGraph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                            inputGraph, terminalStep, recipeOutput,
                            player.serverLevel());
                    launchGraphAsyncChain(player, completeGraph, storageEndpoint,
                            recipeId, forcedRecipes, dim, pos,
                            targetOutput, outputDestination,
                            machineSelectionMode, materialLocks);
                    return;
                } catch (IllegalArgumentException | ArithmeticException exception) {
                    RSIntegrationMod.LOGGER.warn(
                            "[RSI-Craft] crafting terminal graph composition failed recipe={} reason={}",
                            recipeId, exception.getMessage());
                    CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                    return;
                }
            }
            // 无中间步骤且无缺料，表示现货已经足够。
            if (!missingCheck.isEmpty()) {
                if (FAILURE_LOG_SAMPLER.allow("resolve:" + recipeId)) {
                    RSIntegrationMod.LOGGER.warn("[RSI-Generic] Unified resolver failed for {}: planSteps={} missing={}",
                            recipeId, planSteps != null ? planSteps.size() : "null", missingCheck);
                }
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.error.missing_materials", CraftingText.formatMissingSummary(missingCheck)));
                return;
            }

            RSIntegrationMod.debug("[RSI-Generic] Unified resolver: nothing to resolve for {}", recipeId);
        }

        if (CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)
                && (effectiveDim == null || effectivePos == null)) {
            CraftMachineBindingSupport.logBindingRejection("execute-context", player, recipe, modType,
                    effectiveDim, effectivePos);
            CraftChatNotifier.sendError(player,
                    "rsi.generic.error.no_bound_machine", SharedText.machineTypeName(modType.id()));
            return;
        }

        if (storageEndpoint == null && storageReference == null) {
            storageEndpoint = CraftPlanStorageService.resolveEndpoint(
                    player, player.serverLevel().dimension().location(),
                    player.blockPosition(), modType);
        }

        if (modType == ModType.byId("smithing")) {
            if (!typedGraphOnly && baseItem != null && recipe instanceof SmithingTransformRecipe smithing
                    && RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
                try {
                    var frozen = SmithingRecipeHandler.freezeTransformInputs(smithing, baseItem, targetOutput,
                            materialLocks, player.serverLevel().registryAccess());
                    if (frozen != null) {
                        queueDynamicTarget(player, recipe, modType, frozen, repeatCount, inferMode, false, effectiveDim,
                                effectivePos, storageEndpoint, executionStorageReference, outputDestination,
                                machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
                        return;
                    }
                } catch (IllegalArgumentException invalid) {
                    CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                    return;
                }
            }
            ItemStack smithingOutput = ModRecipeHandlers.tryGetResultItem(
                    recipe, player.serverLevel().registryAccess());
            List<ScaledIngredientSpec> smithingSpecs =
                    CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, specs, smithingOutput, repeatCount);
            if (!smithingSpecs.isEmpty()) {
                Map<StackKey, Long> avail = listAvailable(player, storageEndpoint);
                DirectReservationCheck directSmithing = probeDirectTerminalReservation(
                        player, recipeId, smithingSpecs, avail, storageEndpoint);
                if ((!materialLocks.isEmpty() || !directSmithing.available() && storageEndpoint != null)
                        && !typedGraphOnly && (sourceSelectionOnly || !materialLocks.isEmpty())
                        && CraftPureExecutionPlanner.queuePhysical(
                        player, recipe, recipeId, forcedRecipes, dim, pos, repeatCount,
                        inferMode, baseItem, targetOutput, outputDestination,
                        machineSelectionMode, storageEndpoint,
                        executionStorageReference, smithingSpecs, smithingOutput,
                        materialLocks, safePreferences)) {
                    return;
                }
                List<String> missing = new ArrayList<>();
                CraftPlanGraph smithingInputGraph;
                try {
                    if (capturedStock == null) {
                        capturedStock = RevalidationStock.captureRevalidationStock(
                                player, storageEndpoint, safePreferences, recipeId);
                    }
                    smithingInputGraph = CraftingResolver.resolveGraphForScaledSpecsWithTypes(
                            smithingSpecs, avail, player.serverLevel(), player, storageEndpoint, missing,
                            forcedOverrides, false, false, typedResolverBudgetMs(), null,
                            materialLocks, safePreferences, capturedStock);
                } catch (CraftingPlanningTimeoutException timeout) {
                    if (storageEndpoint != null && !typedGraphOnly && (sourceSelectionOnly || !materialLocks.isEmpty())
                            && CraftPureExecutionPlanner.queuePhysical(
                            player, recipe, recipeId, forcedRecipes, dim, pos, repeatCount,
                            inferMode, baseItem, targetOutput, outputDestination,
                            machineSelectionMode, storageEndpoint,
                            executionStorageReference, smithingSpecs, smithingOutput,
                            materialLocks, safePreferences)) {
                        return;
                    }
                    throw timeout;
                }
                List<ResolutionStep> interSteps =
                        ExecutionEquivalence.projectFlatSteps(smithingInputGraph);
                if (CraftTerminalSteps.canComposeEquivalentTerminalGraph(
                        smithingInputGraph, interSteps, missing)) {
                    // 递归里出现实体机器步骤时必须有网络端点，普通合成步骤可以直接用背包。
                    boolean physicalSteps = interSteps.stream().anyMatch(
                            step -> step.modType() != ModType.GENERIC);
                    if (physicalSteps && storageEndpoint == null) {
                        CraftChatNotifier.sendError(player, Component.translatable(
                                "rsi.generic.error.network_unavailable"));
                        return;
                    }
                    ResolutionStep terminalStep = CraftTerminalSteps.smithingTerminalStep(recipeId, repeatCount);
                    ItemStack recipeOutput = ModRecipeHandlers.tryGetResultItem(
                            recipe, player.serverLevel().registryAccess());
                    recipeOutput = CraftTerminalSteps.selectTerminalGraphOutput(
                            recipe, recipeOutput, targetOutput);
                    try {
                        CraftPlanGraph completeGraph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                                smithingInputGraph, terminalStep, recipeOutput,
                                player.serverLevel());
                        launchGraphAsyncChain(player, completeGraph, storageEndpoint,
                                recipeId, forcedRecipes, dim, pos,
                                targetOutput, outputDestination,
                                machineSelectionMode, materialLocks);
                        return;
                    } catch (IllegalArgumentException | ArithmeticException exception) {
                        RSIntegrationMod.LOGGER.warn(
                                "[RSI-Craft] smithing terminal graph composition failed recipe={} reason={}",
                                recipeId, exception.getMessage());
                        CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                        return;
                    }
                }
                if (!missing.isEmpty()) {
                    RSIntegrationMod.LOGGER.warn(
                            "[RSI-Craft] smithing planning failed recipe={} missing={}",
                            recipeId, missing);
                    CraftChatNotifier.sendError(player, Component.translatable(
                            "rsi.generic.error.missing_materials",
                            CraftingText.formatMissingSummary(missing)));
                    return;
                }
            }
        }

        RSIntegrationMod.LOGGER.warn(
                "[RSI-Craft] no complete graph could be resolved recipe={} modType={} repeatCount={}",
                recipeId, modType == null ? "unknown" : modType.id(), repeatCount);
        CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
    }

    private static void logExecutionAvailability(ResourceLocation recipeId,
                                                  Map<StackKey, Long> available) {
        if (!RSIntegrationMod.LOGGER.isDebugEnabled()) return;
        int tea = 0;
        int oak = 0;
        for (var entry : available.entrySet()) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(entry.getKey().item());
            if (id == null) continue;
            if (id.toString().equals("immortalers_delight:leisamboo_tea")) tea += entry.getValue();
            if (id.toString().equals("minecraft:oak_planks")) oak += entry.getValue();
        }
        RSIntegrationMod.LOGGER.debug("[RSI-ExecAvail] recipe={} keys={} tea={} oak_planks={}",
                recipeId, available.size(), tea, oak);
    }

    private static void logAvailabilityAudit(
            ResourceLocation recipeId,
            @Nullable CraftStorageEndpoint endpoint,
            List<String> missing,
            Map<StackKey, Long> available) {
        Set<String> missingIds = new HashSet<>(missing);
        List<String> matching = new ArrayList<>();
        for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
            String descriptionId = entry.getKey().item().getDescriptionId();
            if (!missingIds.contains(descriptionId)) continue;
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(entry.getKey().item());
            matching.add(itemId + " x" + entry.getValue()
                    + (entry.getKey().tag() == null ? "" : " tag=" + entry.getKey().tag()));
        }
        String reference = "none";
        if (endpoint != null) {
            try {
                reference = endpoint.session().reference().toString();
            } catch (RuntimeException exception) {
                reference = "unavailable:" + exception.getClass().getSimpleName();
            }
        }
        RSIntegrationMod.LOGGER.warn(
                "[RSI-ExecAvailAudit] recipe={} endpoint={} missing={} matchingKeys={}",
                recipeId, reference, missing,
                matching.isEmpty() ? "<none>" : matching);
        }

    @Nullable
    static Map<StackKey, Long> refreshMissingAvailability(
            ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint,
            List<String> missing,
            Map<StackKey, Long> available) {
        if (endpoint == null || missing.isEmpty()) return null;
        Set<Item> itemTypes = new HashSet<>();
        Map<String, Set<Item>> index = itemTypesByDescriptionId();
        for (String descriptionId : missing) {
            itemTypes.addAll(index.getOrDefault(descriptionId, Set.of()));
        }
        if (itemTypes.isEmpty()) return null;
        Map<StackKey, Long> updates = new HashMap<>();
        for (Map.Entry<StackKey, Long> entry : MaterialSources.listAvailableForTypes(
                player, endpoint, itemTypes).entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0L) continue;
            Long previous = available.get(entry.getKey());
            if (previous == null || !previous.equals(entry.getValue())) {
                updates.put(entry.getKey(), entry.getValue());
            }
        }
        if (updates.isEmpty()) return null;
        Map<StackKey, Long> refreshed = new HashMap<>(available);
        refreshed.putAll(updates);
        RSIntegrationMod.LOGGER.info(
                "[RSI-ExecAvail] refreshed missing types through narrow snapshot recipeTypes={}",
                itemTypes.stream()
                        .map(item -> BuiltInRegistries.ITEM.getKey(item).toString())
                        .sorted()
                        .toList());
        return Map.copyOf(refreshed);
    }

    private static Map<String, Set<Item>> itemTypesByDescriptionId() {
        Map<String, Set<Item>> cached = itemTypesByDescriptionIdCache;
        if (cached != null) return cached;
        synchronized (CraftExecutionRequestService.class) {
            if (itemTypesByDescriptionIdCache != null) return itemTypesByDescriptionIdCache;
            // 物品注册表在游戏启动后不再变化，缺料字符串到物品类型的索引只需构建一次。
            Map<String, Set<Item>> built = new HashMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                built.computeIfAbsent(item.getDescriptionId(), ignored -> new HashSet<>())
                        .add(item);
            }
            built.replaceAll((ignored, items) -> Set.copyOf(items));
            itemTypesByDescriptionIdCache = Map.copyOf(built);
            return itemTypesByDescriptionIdCache;
        }
    }

    private static final class IngredientNeed {
        final Ingredient ingredient;
        int count;
        IngredientNeed(Ingredient ingredient, int count) {
            this.ingredient = ingredient;
            this.count = count;
        }
    }

}
