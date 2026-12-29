package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.batch.VanillaSmithingSupport;

import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternLegacyGate;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/** 解析执行请求，校验确认计划并向统一提交服务交接。 */
public final class CraftExecutionRequestService {
    @Nullable
    private static volatile Map<String, Set<Item>> itemTypesByDescriptionIdCache;

    @FunctionalInterface
    public interface FaModifierOpener {
        void open(ServerPlayer player, ResourceLocation recipeId, @Nullable ItemStack baseItem);
    }

    private static volatile FaModifierOpener faModifierOpener = (p, id, base) -> {};

    public static void registerFaModifierOpener(FaModifierOpener opener) {
        if (opener != null) faModifierOpener = opener;
    }

    public static boolean isFaApplyModifier(Recipe<?> recipe) {
        return CraftExecutionPolicy.isFaApplyModifier(recipe);
    }

    public CraftExecutionRequestService() {}

    private static List<ScaledIngredientSpec> selectedTerminalInputs(ServerPlayer player,
            Recipe<?> recipe, @Nullable ModType type, List<IngredientSpec> specs, ItemStack output, int count,
            ResourceLocation dim, BlockPos pos, Map<String, ItemStack> materialLocks) {
        var inputs = MaterialLocks.narrowScaledSpecs(recipe.getId(),
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(recipe, specs, output, count), materialLocks);
        if (type != null) {
            inputs = ModPlanningHooks.adjustScaledMaterials(type.id(), player, recipe, dim, pos, inputs);
        }
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? inputs : handler.getScaledTerminalIngredients(recipe, inputs);
    }

    private static int preparationBudgetMs() {
        try {
            return preparationBudgetMs(
                    RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS.get());
        } catch (Exception ignored) {
            return RSIntegrationConfig.DEFAULT_CRAFTING_RESOLVE_TIMEOUT_MS;
        }
    }

    public static int preparationBudgetMs(int resolveTimeoutMs) {
        return Math.max(1, resolveTimeoutMs);
    }

    @Nullable
    private static List<IngredientSpec> crockPotInputs(Recipe<?> recipe, @Nullable ItemStack target,
            @Nullable CraftStorageEndpoint endpoint, ServerPlayer player,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
        var provider = ModPlanningHooks.categoryProviderFor(recipe);
        if (provider == null) return null;
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dimension, player);
        var specs = provider.captureFromEndpoint(recipe, target, endpoint, player, level, position);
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
        if (cached.resolvedGraph() == null) {
            // 已展示的成功计划不能在确认后改走另一条未展示的递归路线。
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.plan.failure.planning_cancelled"));
            RsiCore.LOGGER.warn(
                    "[RSI-Generic] Refusing preview without material flow recipe={}", recipeId);
            return true;
        }
        // 回传物品只用于确认身份；显示同步字段不能覆盖服务端计划的产物 NBT 或能力。
        targetOutput = CraftConfirmationTarget.executionTarget(cached.plan()).copy();
        var terminalMode = CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput)
                ? null : CraftTerminalSteps.mode(recipe, targetOutput);
        ItemStack recipeOutput = dynamicTarget == null ? resolveCachedRecipeOutput(
                recipe, player.serverLevel().registryAccess(), targetOutput) : dynamicTarget.output();
        recipeOutput = CraftMachineBindingSupport.routeRecipeOutput(terminalType, recipeOutput);
        if ((recipeOutput.isEmpty() && !CraftTerminalSteps.allowsEmptyOutput(terminalMode)) || dynamicTarget != null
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
            if (!CraftExecutionPolicy.allowsMachineDependencies()
                    && CraftExecutionPolicy.requiresMachineDependencies(completeGraph, recipeId)) {
                CraftChatNotifier.sendError(player, "rsi.generic.error.multiblock_auto_craft_disabled");
                return true;
            }
            CraftExecutionService.launchGraph(player, storageEndpoint, completeGraph,
                    recipeId, null, targetOutput, outputDestination,
                    machineSelectionMode, dim, pos, forcedRecipes, materialLocks,
                    confirmedPreviewRequestId, chain -> {
                        chain.useInitialSourceQuote(cached.snapshot().extensionStock());
                        chain.onInitialQuoteChanged(refreshQuote);
                    });
            return true;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            RsiCore.LOGGER.warn(
                    "[RSI-Generic] Cannot start cached crafting graph for {}",
                    recipeId, exception);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.progress.reason.internal_error"));
            return true;
        }
    }

    public static ItemStack resolveCachedRecipeOutput(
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
            DynamicTargetRecipeProvider.Target target, int repeatCount, boolean inferMode, @Nullable CraftPreparationPlans.Request preparation,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos, @Nullable CraftStorageEndpoint endpoint,
            @Nullable StorageReference reference, OutputDestination destination, MachineSelectionMode machineMode,
            Map<String, String> forced, @Nullable Map<ResourceLocation, ResourceLocation> overrides,
            Map<String, ItemStack> locks, PlanningPreferences preferences) {
        if (preparation != null && !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.auto_craft_disabled");
            return;
        }
        if (preparation != null && endpoint == null) {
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

    public static void tryResolve(ServerPlayer player, ResourceLocation recipeId,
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
                                   boolean partialPreparation, PlanningPreferences preferences,
                                   long confirmedPreviewRequestId, @Nullable Runnable refreshQuote) {
        var selected = preferences == null ? PlanningPreferences.empty() : preferences;
        try (var ignored = selected.materialSources().enter()) {
            tryResolveWithSources(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode, baseItem,
                    targetOutput, outputDestination, machineSelectionMode, storageReference, materialLocks,
                    partialPreparation, selected, confirmedPreviewRequestId, refreshQuote);
        }
    }

    private static void tryResolveWithSources(ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, @Nullable ResourceLocation dim, @Nullable BlockPos pos,
            int repeatCount, boolean inferMode, @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
            OutputDestination outputDestination, MachineSelectionMode machineSelectionMode,
            @Nullable StorageReference storageReference, Map<String, ItemStack> materialLocks,
            boolean partialPreparation, PlanningPreferences safePreferences, long confirmedPreviewRequestId,
            @Nullable Runnable refreshQuote) {
        if (PatternConfirmationService.tryHandle(player, recipeId, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode, storageReference, materialLocks,
                partialPreparation, safePreferences, confirmedPreviewRequestId)) return;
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
        if (RecipeStageGate.isRecipeLocked(recipe, player)) {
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
        }
        ModType modType = CraftMachineBindingSupport.resolveExecutionModType(player, recipe, dim, pos);
        var freezeDecision = CraftTerminalSteps.freezeDecision(recipe, modType, player.serverLevel(), targetOutput);
        if (freezeDecision.rejectsTargetContract()) {
            CraftTerminalSteps.logFreezeRejection(recipe, modType, targetOutput, freezeDecision);
            CraftChatNotifier.sendError(player, "rsi.plan.failure.target_unfreezable", recipeId.toString(),
                    freezeDecision.reason().name());
            return;
        }

        var dynamicProvider = DynamicTargetRecipeProvider.find(recipe);
        if (dynamicProvider != null && DynamicTargetRecipeProvider.needsDisplayedVariant(recipe, targetOutput, baseItem)) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.displayed_variant_required");
            return;
        }
        final DynamicTargetRecipeProvider.Target dynamicTarget;
        try {
            dynamicTarget = dynamicProvider == null ? null : dynamicProvider.freeze(recipe, targetOutput, player.serverLevel(), baseItem);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return;
        }
        if (dynamicProvider != null && dynamicTarget == null) {
            var invalid = CraftTerminalSteps.FreezeReason.DISPLAYED_VARIANT_INVALID;
            CraftTerminalSteps.logFreezeRejection(recipe, modType, targetOutput,
                    new CraftTerminalSteps.FreezeDecision(false, null, invalid));
            CraftChatNotifier.sendError(player, "rsi.plan.failure.target_unfreezable", recipeId.toString(), invalid.name());
            return;
        }
        if (CraftExecutionPolicy.isFaApplyModifier(recipe)) {
            if (dynamicTarget == null || baseItem == null || baseItem.isEmpty()) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.displayed_variant_required");
                return;
            }
            faModifierOpener.open(player, recipeId, baseItem);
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
            specs = RecipeAliasHooks.adaptIngredientSpecs(
                    specs, recipe, player.serverLevel().registryAccess());
        }
        if (specs == null || specs.isEmpty() && CraftTerminalSteps.mode(recipe, targetOutput) == null
                && !CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput)) {
            // 纯类别配方可没有固定原料，选定库存端点和机器后才能求解。
            if (!ModPlanningHooks.hasCategoryConstraints(recipe)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.no_ingredients"));
                return;
            }
            specs = new ArrayList<>();
        }

        if (recipe instanceof SmithingTransformRecipe smithingRecipe) {
            var declared = MaterialLocks.narrowSpecs(recipeId, specs, materialLocks);
            specs = VanillaSmithingSupport.requireExecutionBase(smithingRecipe, declared, baseItem, targetOutput);
            if (specs == null) {
                CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                return;
            }
        }

        var manualHandler = ModRecipeHandlers.claimFor(recipe).winner();
        if (!partialPreparation && repeatCount > 1
                && manualHandler != null
                && manualHandler.isManualConfirmationRecipe(recipe)) {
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
                RsiCore.LOGGER.warn(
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
        RsiCore.LOGGER.debug(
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
            MachineCandidateView ready = ModPlanningHooks.firstReadyMachine(
                    modType.id(), player, recipe, storageEndpoint);
            if (ready != null) {
                boundMachines.sort(Comparator.comparingInt(machine ->
                        machine.dim().toString().equals(ready.dimension())
                                && machine.pos().getX() == ready.x()
                                && machine.pos().getY() == ready.y()
                                && machine.pos().getZ() == ready.z() ? 0 : 1));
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

        var published = partialPreparation && confirmedPreviewRequestId > 0L
                ? CraftPlanningRuntime.planCache().publishedSnapshot(player.getUUID(), confirmedPreviewRequestId) : null;
        if (partialPreparation && (published != null && (
                !CraftPlanningRevision.isCurrent(published.recipeRevision())
                        || !PlanningStateValidator.patternStateCurrent(player, published, storageEndpoint))
                || CraftPlanningRuntime.planCache().isPatternReadOnlyRequest(
                player.getUUID(), confirmedPreviewRequestId)
                || PatternLegacyGate.capture(player, storageEndpoint) == null)) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
        var preparation = partialPreparation ? new CraftPreparationPlans.Request(
                confirmedPreviewRequestId, preparationBudgetMs()) : null;
        if (dynamicTarget != null && partialPreparation) {
            queueDynamicTarget(player, recipe, modType, dynamicTarget, repeatCount, inferMode, preparation,
                    dim, pos, storageEndpoint, executionStorageReference, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        boolean frozenRoot = CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput);
        var terminalMode = freezeDecision.mode();
        boolean pureTerminal = freezeDecision.freezable();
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
            if (ModPlanningHooks.hasCategoryConstraints(recipe)) {
                specs = crockPotInputs(recipe, targetOutput, storageEndpoint, player, effectiveDim, effectivePos);
                if (specs == null) return;
            }
            if (pureTerminal || frozenRoot) {
                var output = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
                var inputs = selectedTerminalInputs(player, recipe, modType, specs, output,
                        repeatCount, effectiveDim, effectivePos, materialLocks);
                CraftPureExecutionPlanner.queueTerminalPrefix(player, recipe, modType, terminalMode,
                        repeatCount, inferMode, inputs, output, preparation, dim, pos, storageEndpoint,
                        executionStorageReference, outputDestination, machineSelectionMode,
                        forcedRecipes, forcedOverrides, materialLocks, safePreferences);
                return;
            }
            ItemStack preparationOutput = CraftMachineBindingSupport.routeRecipeOutput(modType,
                    ModRecipeHandlers.tryGetResultItem(
                            recipe, player.serverLevel().registryAccess()));
            List<ScaledIngredientSpec> preparationSpecs =
                    CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, specs, preparationOutput, repeatCount);
            if (preparationSpecs.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.generic.preparation.none", recipeId.toString(), "-"));
                return;
            }
            CraftPreparationPlans.prepare(player, recipe, preparationSpecs, forcedOverrides,
                    storageEndpoint, machineSelectionMode, dim, pos, materialLocks, safePreferences,
                    preparation, null);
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

        if (PatternLegacyGate.capture(player, storageEndpoint) == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
        if (dynamicTarget != null) {
            queueDynamicTarget(player, recipe, modType, dynamicTarget, repeatCount, inferMode, null,
                    dim, pos, storageEndpoint, executionStorageReference, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
            return;
        }

        if (pureTerminal) {
            if ((effectiveDim == null || effectivePos == null) && CraftExecutionPolicy.requiresBoundMachine(recipe, modType)) {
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
            if (ModPlanningHooks.hasCategoryConstraints(recipe)) {
                specs = crockPotInputs(recipe, output, storageEndpoint, player, effectiveDim, effectivePos);
                if (specs == null) return;
            }
            var inputs = selectedTerminalInputs(player, recipe, modType, specs, output,
                    repeatCount, effectiveDim, effectivePos, materialLocks);
            CraftPureExecutionPlanner.queueTerminalPrefix(player, recipe, modType, terminalMode,
                    repeatCount, inferMode, inputs, output, null, effectiveDim, effectivePos, storageEndpoint,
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

        if (CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)
                && (effectiveDim == null || effectivePos == null)) {
            CraftMachineBindingSupport.logBindingRejection("execute-context", player, recipe, modType,
                    effectiveDim, effectivePos);
            CraftChatNotifier.sendError(player, "rsi.generic.error.no_bound_machine", SharedText.machineTypeName(modType.id()));
            return;
        }

        if (recipe instanceof CraftingRecipe crafting && !CraftExecutionPolicy.isPhysicalMachineRecipe(recipe, modType)
                && CraftPureExecutionPlanner.queue(player, crafting, recipeId, forcedRecipes, dim, pos,
                        repeatCount, inferMode, baseItem, targetOutput, outputDestination, machineSelectionMode,
                        storageEndpoint, executionStorageReference, materialLocks, safePreferences)) return;

        if (recipe instanceof SmithingTransformRecipe smithing && baseItem != null && !baseItem.isEmpty()) {
            try {
                var frozen = VanillaSmithingSupport.freezeTransformInputs(smithing, baseItem, targetOutput,
                        materialLocks, player.serverLevel().registryAccess());
                if (frozen != null) {
                    queueDynamicTarget(player, recipe, modType, frozen, repeatCount, inferMode, null, effectiveDim,
                            effectivePos, storageEndpoint, executionStorageReference, outputDestination,
                            machineSelectionMode, forcedRecipes, forcedOverrides, materialLocks, safePreferences);
                    return;
                }
            } catch (IllegalArgumentException invalid) {
                CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
                return;
            }
        }

        if (modType == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        var output = CraftMachineBindingSupport.routeRecipeOutput(modType,
                ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess()));
        var inputs = selectedTerminalInputs(player, recipe, modType, specs, output, repeatCount,
                effectiveDim, effectivePos, materialLocks);
        if (CraftExecutionPolicy.hasBoundMachineSlots(recipe)) {
            if (CraftPureExecutionPlanner.queueSlotTarget(player, recipe, repeatCount, inferMode, inputs,
                    dim, pos, storageEndpoint, executionStorageReference, targetOutput, outputDestination,
                    machineSelectionMode, forcedRecipes, forcedOverrides == null ? Map.of() : forcedOverrides,
                    materialLocks, safePreferences)) return;
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        if (!(recipe instanceof SmithingTransformRecipe)
                && CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, modType)
                && CraftPureExecutionPlanner.queuePhysical(player, recipe, recipeId, forcedRecipes, dim, pos, repeatCount,
                        inferMode, baseItem, targetOutput, outputDestination, machineSelectionMode, storageEndpoint,
                        executionStorageReference, inputs, output, materialLocks, safePreferences)) return;
        CraftPureExecutionPlanner.queueTerminalPrefix(player, recipe, modType, null, repeatCount, inferMode,
                inputs, CraftTerminalSteps.selectTerminalGraphOutput(recipe, output, targetOutput), null,
                dim, pos, storageEndpoint, executionStorageReference, outputDestination, machineSelectionMode,
                forcedRecipes, forcedOverrides, materialLocks, safePreferences);
    }

    @Nullable
    public static Map<StackKey, Long> refreshMissingAvailability(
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
        RsiCore.LOGGER.info(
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
}
