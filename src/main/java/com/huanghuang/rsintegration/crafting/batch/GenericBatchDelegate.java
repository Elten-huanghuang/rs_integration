package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.InstantRecipePolicy;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import java.util.Arrays;
import java.util.stream.Collectors;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.SimpleContainer;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.util.PlayerUtils;
import com.huanghuang.rsintegration.crafting.IngredientSpec;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladeRecipeHandler;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.mods.goety.GoetySoulTotemCrafting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public class GenericBatchDelegate extends AbstractBatchDelegate {

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private ItemStack pendingResult;
    private final List<ItemStack> pendingSecondary = new ArrayList<>();
    private boolean craftDone;
    private int preparedGraphExecutions = 1;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.dim_not_found");
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null && VirtualRecipeCatalogs.server().published(level, recipeId)
                instanceof FluidContainerRecipe conversion) found = conversion;
        if (found == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.recipe_not_found", recipeId.toString());
            return false;
        }
        if (HistoryStagesCompat.isRecipeLocked(found, player)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.recipe_stage_missing");
            return false;
        }
        this.recipe = found;
        this.pendingResult = ItemStack.EMPTY;
        this.pendingSecondary.clear();
        this.craftDone = false;
        this.preparedGraphExecutions = 1;

        if (!validateExecutionContext(player)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.execution_context", recipeId);
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Generic] validateAndInit OK: recipe={}", recipeId);
        return true;
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (recipe == null) return false;
        if (recipe instanceof FluidContainerRecipe conversion) return FluidContainerCatalog.isValid(conversion);
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null) {
            return !recipe.getClass().getName().startsWith("snownee.lychee.item_inside.");
        }
        return handler.isAvailableForPlanning(recipe, player);
    }

    @Override
    protected boolean startOperationImpl(@Nonnull OperationStartContext context) {
        if (context.buffered()) return false;
        if (context.materialOwnership()
                == OperationStartContext.MaterialOwnership.DELEGATE_EXTRACTED) {
            return context.materials().isEmpty()
                    && startExtractedOperation(context.player());
        }
        List<ItemStack> materials = context.inputSlots();
        return !materials.isEmpty()
                && startPreparedOperationImpl(
                context.player(), materials, context.ledger());
    }

    private boolean startExtractedOperation(ServerPlayer player) {
        if (!validateExecutionContext(player)) return false;
        this.player = player;
        this.ledger = materialAccess().newLedger();
        // 优先复用合成链已选定的存储端点，未注入时再解析默认端点。
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(
                    player, myDim, myPos).orElse(null));
        }
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.craftDone = false;
        this.pendingSecondary.clear();

        try {
            // 先做零副作用的结果预检。结果不可解析时无需创建材料预留。
            this.pendingResult = computeResult(player);
            if (this.pendingResult.isEmpty()) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-Batch-Generic] Cannot determine result for recipe {}", recipe.getId());
                clearSingleCraftState(player);
                return false;
            }

            List<IngredientSpec> specs = recipeSlots();
            if (specs == null || specs.isEmpty()) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Batch-Generic] No ingredients for recipe: {}", recipe.getId());
                clearSingleCraftState(player);
                return false;
            }

            // 先预留实际材料，便于依赖 NBT 的配方按实际输入组装产物。
            List<ItemStack> templates = new ArrayList<>();
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) {
                    templates.add(ItemStack.EMPTY);
                    continue;
                }
                ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos,
                        spec.ingredient(), spec.count(), ledger);
                if (stack.isEmpty()) {
                    clearSingleCraftState(player);
                    return false;
                }
                templates.add(stack);
            }

            if (recipe instanceof FluidContainerRecipe conversion
                    && !conversion.acceptsMaterials(templates, 1)) {
                clearSingleCraftState(player);
                return false;
            }

            if (recipe instanceof SmithingTransformRecipe smithing) {
                ItemStack assembled = SmithingRecipeHandler.assembleTransform(
                        smithing, templates, player.serverLevel().registryAccess());
                if (assembled.isEmpty()) {
                    clearSingleCraftState(player);
                    return false;
                }
                this.pendingResult = assembled;
            } else if (recipe instanceof SmithingRecipe smithing) {
                ItemStack assembled = assembleSmithingRecipe(
                        smithing, templates, player.serverLevel().registryAccess());
                if (assembled.isEmpty()) {
                    clearSingleCraftState(player);
                    return false;
                }
                this.pendingResult = assembled;
            } else if (recipe instanceof CraftingRecipe craftingRecipe
                    && !captureActualCraftingOutputs(craftingRecipe, templates, player)) {
                clearSingleCraftState(player);
                return false;
            }

            if (!(recipe instanceof CraftingRecipe)) {
                this.pendingSecondary.addAll(ModRecipeHandlers.tryGetSecondaryOutputs(
                        recipe, player.serverLevel().registryAccess()));
            }

            // 所有产物准备成功后再物理扣除材料。
            if (!validateExecutionContext(player)
                    || !ledger.commitToEndpoint(storageEndpoint(), player)) {
                RSIntegrationMod.LOGGER.error("[RSI-Batch-Generic] Ledger commit failed");
                clearSingleCraftState(player);
                return false;
            }

            templates.clear();
            this.craftDone = true;
            return true;
        } catch (RuntimeException failure) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-Batch-Generic] Single-craft preparation failed for recipe {}",
                    recipe != null ? recipe.getId() : "unknown", failure);
            clearSingleCraftState(player);
            return false;
        }
    }

    private void clearSingleCraftState(@Nullable ServerPlayer player) {
        if (ledger != null) {
            try {
                ExtractionLedger.State state = ledger.state();
                if (state == ExtractionLedger.State.COMMITTED) {
                    ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                } else if (state != ExtractionLedger.State.IDLE
                        && state != ExtractionLedger.State.ROLLED_BACK) {
                    ledger.rollback(player);
                }
            } catch (RuntimeException cleanupFailure) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-Batch-Generic] Failed to discard single-craft reservations",
                        cleanupFailure);
            }
        }
        pendingResult = ItemStack.EMPTY;
        pendingSecondary.clear();
        craftDone = false;
    }

    private ItemStack computeResult(ServerPlayer player) {
        ItemStack indexed = ModRecipeHandlers.tryGetUncachedResultItem(recipe, player.serverLevel().registryAccess());
        if (!indexed.isEmpty()) return indexed;
        // 原版锻造台配方可直接通过注册表读取稳定产物。
        if (recipe instanceof SmithingTransformRecipe smithing) {
            return smithing.getResultItem(player.serverLevel().registryAccess()).copy();
        }
        if (recipe instanceof SmithingTrimRecipe smithing) {
            return smithing.getResultItem(player.serverLevel().registryAccess()).copy();
        }
        return ItemStack.EMPTY;
    }

    /** 组装原版三格和 Re-Avaritia 五格锻造台配方。 */
    private static ItemStack assembleSmithingRecipe(
            SmithingRecipe recipe,
            List<ItemStack> materials, RegistryAccess access) {
        int slotCount = materials.size() >= 5 ? 5 : 3;
        ItemStack[] slots = new ItemStack[slotCount];
        Arrays.fill(slots, ItemStack.EMPTY);
        for (int i = 0; i < slotCount && i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            if (material != null && !material.isEmpty()) slots[i] = material.copyWithCount(1);
        }
        return recipe.assemble(new SimpleContainer(slots), access);
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
        if (SlashBladeRecipeHandler.isShapedBladeRecipe(recipe)) {
            specs = SlashBladeRecipeHandler.requireOutput(recipe, specs,
                    player.serverLevel().registryAccess(), targetOutput);
        }
        if (recipe instanceof SmithingTransformRecipe smithing) {
            specs = SmithingRecipeHandler.requireDemandedOutputTag(smithing, specs, targetOutput);
        }
        return GoetySoulTotemCrafting.requireBatchCharge(specs, preparedGraphExecutions);
    }

    @Override
    public void prepareGraphBatch(int executions) {
        this.preparedGraphExecutions = Math.max(1, executions);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (remainingOperations <= 0) {
            preparedGraphExecutions = 1;
            return 0;
        }
        InstantRecipePolicy policy = simulatedInstantPolicy();
        preparedGraphExecutions = policy.enabled()
                ? policy.limit(remainingOperations) : 1;
        return preparedGraphExecutions;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        InstantRecipePolicy policy = simulatedInstantPolicy();
        if (!policy.enabled()) return Math.max(1, configuredLimit);
        int policyLimit = policy.maxExecutions() == 0
                ? Integer.MAX_VALUE : policy.maxExecutions();
        return Math.max(Math.max(1, configuredLimit), policyLimit);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return simulatedInstantPolicy().enabled();
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        InstantRecipePolicy policy = simulatedInstantPolicy();
        if (!policy.enabled()) return 1;
        return ParallelBatchSizing.boundedEvenShare(
                Math.max(1, totalOperations), workerCount,
                policy.limit(Math.max(1, totalOperations)));
    }

    private InstantRecipePolicy simulatedInstantPolicy() {
        if (recipe == null) return InstantRecipePolicy.none();
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null) return InstantRecipePolicy.none();
        InstantRecipePolicy policy = handler.instantRecipePolicy(recipe);
        return policy.simulatedAssembly() ? policy : InstantRecipePolicy.none();
    }

    private boolean startPreparedOperationImpl(ServerPlayer player,
                                               List<ItemStack> materials,
                                               ExtractionLedger sharedLedger) {
        if (!validateExecutionContext(player)) return false;
        this.player = player;
        this.ledger = sharedLedger;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(
                    player, myDim, myPos).orElse(null));
        }
        this.craftDone = false;
        this.pendingSecondary.clear();

        this.pendingResult = computeResult(player);
        if (this.pendingResult.isEmpty()) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Generic] Cannot determine result for recipe {}",
                    recipe != null ? recipe.getId() : "null");
            return false;
        }

        if (recipe instanceof FluidContainerRecipe conversion) {
            if (!conversion.acceptsMaterials(materials, preparedGraphExecutions)) {
                pendingResult = ItemStack.EMPTY;
                return false;
            }
            pendingResult.setCount(Math.multiplyExact(pendingResult.getCount(), preparedGraphExecutions));
            for (ItemStack secondary : conversion.secondaryOutputs()) {
                pendingSecondary.add(secondary.copyWithCount(Math.multiplyExact(
                        secondary.getCount(), preparedGraphExecutions)));
            }
            craftDone = true;
            return true;
        }

        // 按槽位顺序使用实际材料组装产物并收集耐久/容器残留。
        if (player != null) {
            if (recipe instanceof CraftingRecipe cr) {
                if (!captureRepeatedCraftingOutputs(cr, materials, player)) return false;
            } else if (recipe instanceof SmithingTransformRecipe smithing) {
                List<ItemStack> operationMaterials = new ArrayList<>();
                List<IngredientSpec> specs = recipeSlots();
                for (int i = 0; i < specs.size() && i < materials.size(); i++) {
                    IngredientSpec spec = specs.get(i);
                    operationMaterials.add(spec.isEmpty() || materials.get(i) == null
                            ? ItemStack.EMPTY : materials.get(i).copyWithCount(spec.count()));
                }
                ItemStack assembled = SmithingRecipeHandler.assembleTransform(
                        smithing, operationMaterials, player.serverLevel().registryAccess());
                if (assembled.isEmpty()) return false;
                int executions = materialExecutions(
                        recipeSlots(), materials,
                        preparedGraphExecutions);
                if (executions <= 0) return false;
                assembled.setCount(Math.multiplyExact(assembled.getCount(), executions));
                pendingResult = assembled;
                this.pendingSecondary.addAll(ModRecipeHandlers.tryGetSecondaryOutputs(
                        recipe, player.serverLevel().registryAccess()));
            } else if (recipe instanceof SmithingRecipe smithing) {
                List<ItemStack> operationMaterials = new ArrayList<>();
                List<IngredientSpec> specs = recipeSlots();
                for (int i = 0; i < specs.size() && i < materials.size(); i++) {
                    IngredientSpec spec = specs.get(i);
                    operationMaterials.add(spec.isEmpty() || materials.get(i) == null
                            ? ItemStack.EMPTY : materials.get(i).copyWithCount(spec.count()));
                }
                ItemStack assembled = assembleSmithingRecipe(
                        smithing, operationMaterials, player.serverLevel().registryAccess());
                if (assembled.isEmpty()) return false;
                int executions = materialExecutions(
                        recipeSlots(), materials,
                        preparedGraphExecutions);
                if (executions <= 0) return false;
                assembled.setCount(Math.multiplyExact(assembled.getCount(), executions));
                pendingResult = assembled;
                this.pendingSecondary.addAll(ModRecipeHandlers.tryGetSecondaryOutputs(
                        recipe, player.serverLevel().registryAccess()));
            } else {
                int executions = materialExecutions(
                        recipeSlots(), materials,
                        preparedGraphExecutions);
                if (executions <= 0) return false;
                pendingResult.setCount(Math.multiplyExact(pendingResult.getCount(), executions));
                this.pendingSecondary.addAll(
                        ModRecipeHandlers.tryGetSecondaryOutputs(
                                recipe, player.serverLevel().registryAccess()));
                if (executions > 1) {
                    for (ItemStack secondary : pendingSecondary) {
                        secondary.setCount(Math.multiplyExact(secondary.getCount(), executions));
                    }
                }
            }
        }

        this.craftDone = true;
        return true;
    }

    /** 不可并行的批量节点按实际执行次数逐次装配并累计产物与残留。 */
    private boolean captureRepeatedCraftingOutputs(
            CraftingRecipe craftingRecipe,
            List<ItemStack> materials, ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        return captureRepeatedCraftingOutputs(
                craftingRecipe, specs, materials,
                preparedGraphExecutions, player.serverLevel().registryAccess());
    }

    boolean captureRepeatedCraftingOutputs(
            CraftingRecipe craftingRecipe,
            List<IngredientSpec> specs,
            List<ItemStack> materials,
            int expectedExecutions,
            RegistryAccess registryAccess) {
        int executions = materialExecutions(
                specs, materials, expectedExecutions);
        if (executions <= 0) return false;

        RepeatedCraftingOutputAccumulator outputs = new RepeatedCraftingOutputAccumulator();
        List<ItemStack> reusableState = materials.stream()
                .map(stack -> stack == null ? ItemStack.EMPTY : stack.copy())
                .collect(Collectors.toCollection(ArrayList::new));
        for (int operation = 0; operation < executions; operation++) {
            List<ItemStack> operationMaterials = new ArrayList<>(materials.size());
            for (int i = 0; i < specs.size(); i++) {
                IngredientSpec spec = specs.get(i);
                boolean reusable = spec.consumption().reusableWithinWorkerBatch();
                ItemStack material = reusable ? reusableState.get(i) : materials.get(i);
                operationMaterials.add(spec.isEmpty() || material == null || material.isEmpty()
                        ? ItemStack.EMPTY : material.copyWithCount(spec.count()));
            }
            // 每次迭代必须产出真实装配结果，避免复用上一轮或模板产物凭空造物。
            ItemStack[] consumed = operationMaterials.stream()
                    .map(stack -> stack == null ? ItemStack.EMPTY : stack.copy())
                    .toArray(ItemStack[]::new);
            ItemStack assembled = CraftingGridOperations.assembleCraftingOutput(
                    craftingRecipe, consumed, registryAccess);
            if (assembled.isEmpty()) return false;
            pendingResult = assembled;
            if (!outputs.add(pendingResult)) return false;

            List<ItemStack> remainders = CraftingGridOperations.getRecipeRemaindersBySpec(
                    craftingRecipe, consumed);
            for (int i = 0; i < specs.size(); i++) {
                ItemStack remainder = i < remainders.size()
                        ? remainders.get(i) : ItemStack.EMPTY;
                boolean reusable = specs.get(i).consumption().reusableWithinWorkerBatch();
                if (reusable) {
                    if (remainder.isEmpty()) {
                        boolean exhaustedGoetyTotem = operation + 1 == executions
                                && GoetySoulTotemCrafting.isSoulTotem(consumed[i]);
                        if (!exhaustedGoetyTotem) return false;
                        reusableState.set(i, ItemStack.EMPTY);
                        continue;
                    }
                    if (operation + 1 < executions) {
                        Ingredient continuationIngredient = i < craftingRecipe.getIngredients().size()
                                ? craftingRecipe.getIngredients().get(i)
                                : specs.get(i).ingredient();
                        if (!IngredientMatcher.test(continuationIngredient, remainder)) return false;
                    }
                    reusableState.set(i, remainder.copy());
                } else if (!remainder.isEmpty()) {
                    pendingSecondary.add(remainder.copy());
                }
            }
        }
        for (int i = 0; i < specs.size(); i++) {
            boolean reusable = specs.get(i).consumption().reusableWithinWorkerBatch();
            if (reusable && !reusableState.get(i).isEmpty()) {
                pendingSecondary.add(reusableState.get(i).copy());
            }
        }
        pendingResult = outputs.result();
        return true;
    }

    static int materialExecutions(
            List<IngredientSpec> specs,
            List<ItemStack> materials,
            int expectedExecutions) {
        if (specs == null || specs.size() != materials.size()) return -1;
        int executions = Math.max(1, expectedExecutions);
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            if (spec.isEmpty()) continue;
            ItemStack material = materials.get(i);
            if (material == null || material.isEmpty() || spec.count() <= 0) return -1;
            boolean reusable = spec.consumption().reusableWithinWorkerBatch();
            int required = reusable
                    ? spec.count()
                    : Math.multiplyExact(spec.count(), executions);
            if (material.getCount() != required) return -1;
        }
        return executions;
    }

    /** 执行单次带 NBT 的工作台装配并收集残留物品；装配为空时返回 false。 */
    private boolean captureActualCraftingOutputs(
            CraftingRecipe craftingRecipe,
            List<ItemStack> materials, ServerPlayer player) {
        return captureActualCraftingOutputs(
                craftingRecipe, materials, recipeSlots(), true,
                player.serverLevel().registryAccess());
    }

    private boolean captureActualCraftingOutputs(
            CraftingRecipe craftingRecipe,
            List<ItemStack> materials,
            List<IngredientSpec> specs,
            boolean captureReusableRemainders,
            RegistryAccess registryAccess) {
        ItemStack[] consumed = materials.stream()
                .map(stack -> stack == null ? ItemStack.EMPTY : stack.copy())
                .toArray(ItemStack[]::new);
        ItemStack assembled = CraftingGridOperations.assembleCraftingOutput(
                craftingRecipe, consumed, registryAccess);
        if (!assembled.isEmpty()) pendingResult = assembled;
        for (ItemStack remainder : CraftingGridOperations.getRecipeRemainders(
                craftingRecipe, consumed)) {
            if (remainder != null && !remainder.isEmpty()) {
                boolean reusable = specs != null
                        && RecipeConsumption.remainderExecutions(remainder, specs, 2) == 1;
                if (captureReusableRemainders || !reusable) {
                    pendingSecondary.add(remainder.copy());
                }
            }
        }
        return !assembled.isEmpty();
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        return craftDone;
    }

    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract());
    }

    private List<ItemStack> takeResults(ServerPlayer player) {
        if (recipe instanceof FluidContainerRecipe && !craftDone) return List.of();
        List<ItemStack> results = new ArrayList<>(pendingSecondary.size() + 1);
        if (!pendingResult.isEmpty()) results.add(pendingResult.copy());
        for (ItemStack secondary : pendingSecondary) {
            if (secondary != null && !secondary.isEmpty()) results.add(secondary.copy());
        }
        pendingResult = ItemStack.EMPTY;
        pendingSecondary.clear();
        craftDone = false;
        return List.copyOf(results);
    }




    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        refundAll();
        pendingResult = ItemStack.EMPTY;
        pendingSecondary.clear();
        craftDone = false;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        pendingResult = ItemStack.EMPTY;
        pendingSecondary.clear();
        craftDone = false;
        ledger = null;
        setStorageEndpoint(null);
    }

    @Override
    @Nullable
    public BlockPos getMachinePos() {
        return null;
    }

    private void refundAll() {
        if (ledger != null && ledger.isCommitted()) {
            // 材料已扣除且产物已生成时，尽量将产物回写存储以免损失。
            if (craftDone && !pendingResult.isEmpty() && storageEndpoint() != null) {
                var leftover = ledgerStorageInsert(pendingResult.copy());
                if (!leftover.isEmpty() && player != null && !player.hasDisconnected() && !player.isRemoved()) {
                    PlayerUtils.safeGiveToStorage(player, leftover, null);
                }
                RSIntegrationMod.LOGGER.warn("[RSI-Batch-Generic] Recovery: inserted result {}x{} after commit failure",
                        pendingResult.getCount(), ItemStackUtils.registryId(pendingResult));
            } else {
                RSIntegrationMod.LOGGER.error("[RSI-Batch-Generic] Batch failed after commit. "
                        + "{} items may have been lost for recipe {}.",
                        ledger.size(), recipe != null ? recipe.getId() : "unknown");
            }
        }
    }

    private ItemStack ledgerStorageInsert(ItemStack stack) {
        return insertIntoStorage(player, stack, false);
    }
}
