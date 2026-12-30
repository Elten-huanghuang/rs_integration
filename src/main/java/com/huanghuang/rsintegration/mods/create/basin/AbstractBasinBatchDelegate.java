package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.basin.BasinRecipe;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作盆类 Create 6.0.8 机器（动力搅拌器 + 工作盆、动力辊压机压实 + 工作盆）共享的真实执行基类。
 *
 * <p>基于 Wave 1 公共底座 {@link CreateAbstractBatchDelegate}、{@link CreateMultiMachineLifecycle}
 * 与 {@link CreatePhysicalRecovery} 统一编排：</p>
 * <ul>
 *     <li>通过 {@link #resolveTargetRecipe} 服务端独立回查普通配方与动态药水酿造（{@link CreatePotionMixingCatalog}）；</li>
 *     <li>通过 {@link CreateMultiMachineLifecycle} 统一锁定 {@code [operatorPos, basinPos]}（防搅拌器与压机争用同一工作盆）、
 *     保活 {@code [operatorPos, basinPos, heatPos]} 全部已加载区块（绝不强加载）并校验操作机与工作盆的领地权限；</li>
 *     <li>扣料前严格阻断侧向出料嘴（{@code BasinBlock.FACING != DOWN}）、出料缓冲堵塞、盆内残留、过滤槽冲突与
 *     Create 原生选方优先级冲突；</li>
 *     <li>物品与流体物理投料、产出回收与未消耗回滚委托同包协作者 {@link CreateBasinInventoryIO}；
 *     消费后取消时已产出物品/流体通过 {@link #returnPhysicalItemSafely} 安全退回原存储或离线兜底，绝不吞物、绝不二次退款。</li>
 * </ul>
 */
abstract class AbstractBasinBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long EXTERNAL_LOSS_GRACE_TICKS = 2L;

    protected BasinBlockEntity basin;
    protected BlockPos basinPos;

    private final List<ItemStack> placedItems = new ArrayList<>();
    private final List<FluidStack> placedFluids = new ArrayList<>();
    private boolean observedRunning;
    private long lastProgressValue = -1L;
    private long placementTick;
    @Nullable
    private Item testFluidTokenItem;

    void setTestFluidTokenItem(@Nullable Item tokenItem) {
        this.testFluidTokenItem = tokenItem;
    }

    long observedUnpoweredTicks() {
        return unpoweredTicks();
    }

    protected abstract CreateBasinRecipes.OperatorKind operatorKind();

    protected abstract boolean bindOperator(ServerLevel level, BlockEntity root);

    protected abstract boolean isOperatorValid();

    protected abstract boolean isOperatorRunning();

    protected abstract boolean isKineticPowered();

    protected abstract Component kineticUnpoweredMessage();

    protected abstract Component missingBasinMessage();

    // -------------------------------------------------------------------------
    // 并发能力、锁与多区块保活配置
    // -------------------------------------------------------------------------

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(new BlockPos(0, -2, 0)));
    }

    /**
     * 声明下方工作盆为跨 {@code ModType} 辅助锁坐标；基类会自动将操作机自身 {@code machinePos}
     * 与辅助坐标合并为 {@code [operatorPos, basinPos]} 原子加锁，杜绝跨族争用。
     */
    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel current, BlockPos machinePos) {
        return List.of(CreateBasinSupport.basinPosOf(machinePos));
    }

    /** 运行期同时保活操作机、工作盆与下方热源所在已加载区块（互不覆盖，绝不强加载）。 */
    @Override
    protected List<BlockPos> additionalChunkPositions(ServerLevel current, BlockPos machinePos) {
        return List.of(
                CreateBasinSupport.basinPosOf(machinePos),
                CreateBasinSupport.heatSourcePosOf(machinePos));
    }

    @Override
    protected List<FluidStack> expectedFluidOutputs() {
        // 测试环境注入自定义 FluidTokenItem 时，跳过基类 canStoreFluidOutputs 的 RsiItems 查表，
        // 统一由 validateMachinePreconditions / validateExecutionContext 中的 canStoreBasinFluidOutputs 校验。
        return testFluidTokenItem != null ? List.of() : CreateBasinRecipes.expectedFluidOutputs(recipe);
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || level == null) return OutputContract.none();
        if (recipe instanceof BasinRecipe basinRecipe) {
            List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                    basinRecipe, false);
            return CreateProcessingOutputSemantics.buildOutputContract(
                    recipe.getId(), declared, OutputContract.Source.SLOT, testFluidTokenItem);
        }
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result == null || result.isEmpty()) return OutputContract.none();
        RecipeOutputSpec spec = RecipeOutputSpec.item(
                MaterialKey.of(result),
                result.getCount(),
                result.getCount(),
                result.getCount(),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                null);
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), List.of(spec), OutputContract.Source.SLOT);
    }

    // -------------------------------------------------------------------------
    // 配方解析与结构/热源/过滤/出料嘴/选方预检（复用基类 prepare 模板）
    // -------------------------------------------------------------------------

    @Nullable
    @Override
    protected Recipe<?> resolveTargetRecipe(ServerLevel currentLevel, ResourceLocation recipeId) {
        Recipe<?> found = currentLevel.getRecipeManager().byKey(recipeId).orElse(null);
        if (found != null) return found;
        found = VirtualRecipeCatalogs.server().resolve(currentLevel, recipeId);
        if (found != null) return found;
        found = CraftRecipeResolver.resolve(currentLevel, recipeId);
        if (found != null) return found;
        return CreatePotionMixingCatalog.resolve(currentLevel, recipeId);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        return CreateBasinRecipes.ingredientSpecsFor(found, testFluidTokenItem);
    }

    @Override
    protected boolean bindMachine(ServerLevel current, BlockEntity root) {
        if (CreateBasinRecipes.isStandaloneBasinBaseRecipe(recipe)) {
            return false;
        }
        if (!bindOperator(current, root)) return false;
        BlockPos expectedBasin = CreateBasinSupport.basinPosOf(root.getBlockPos());
        BasinBlockEntity foundBasin = CreateKineticSupport.loadedBlockEntity(
                current, expectedBasin, BasinBlockEntity.class);
        if (foundBasin == null || foundBasin.isRemoved()) return false;
        basin = foundBasin;
        basinPos = expectedBasin.immutable();
        return true;
    }

    /** 覆写：若工作盆长出侧向出料嘴、缓冲堵塞或盆内有残留，将基类通用提示细化为可操作提示。 */
    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        PreparationResult result = super.prepare(player, recipeId, dim, target);
        if (result.state() != PreparationState.READY) {
            return refineFailureMessage(player, recipeId, dim, target, result);
        }
        return result;
    }

    /** 检查操作机、工作盆与热源所在区块是否已加载且实体完整。 */
    protected boolean isBasinPresent() {
        if (level == null || pos == null || basin == null || basinPos == null) return false;
        if (!CreateKineticSupport.arePositionsLoaded(
                level, pos, basinPos, CreateBasinSupport.heatSourcePosOf(pos))) {
            return false;
        }
        if (basin.isRemoved() || level.getBlockEntity(basinPos) != basin) return false;
        return isOperatorValid();
    }

    @Override
    protected boolean structureValid() {
        return isBasinPresent() && CreateBasinSupport.hasDownwardFacing(basin);
    }

    @Override
    protected boolean inputsIdle() {
        return !isOperatorRunning()
                && basin != null
                && basin.isEmpty()
                && basin.canContinueProcessing();
    }

    protected boolean isHeatSatisfied() {
        if (level == null || basinPos == null || recipe == null) return false;
        BlazeBurnerBlock.HeatLevel actual = CreateKineticSupport.heatLevelBelow(level, basinPos);
        return CreateBasinRecipes.satisfiesHeat(recipe, actual);
    }

    protected Component heatUnpoweredMessage() {
        HeatCondition requiredHeat = CreateBasinRecipes.requiredHeat(recipe);
        return Component.translatable(requiredHeat == HeatCondition.SUPERHEATED
                ? "rsi.create.basin.wait.superheat"
                : "rsi.create.basin.wait.heat");
    }

    @Override
    protected boolean isPowered() {
        return isKineticPowered() && isHeatSatisfied();
    }

    @Override
    protected Component unpoweredMessage() {
        return !isKineticPowered() ? kineticUnpoweredMessage() : heatUnpoweredMessage();
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!canInteractBasinCluster(player)) {
            return PreparationResult.fatal("player lacks protection permission at basin cluster",
                    Component.translatable("rsi.create.error.structure"));
        }
        if (!CreateBasinSupport.hasDownwardFacing(basin)) {
            return PreparationResult.fatal("create basin has horizontal output spout",
                    Component.translatable("rsi.create.basin.error.side_spout"));
        }
        if (!basin.canContinueProcessing()) {
            return PreparationResult.retry("create basin spoutput buffer blocked",
                    Component.translatable("rsi.create.basin.error.spoutput_blocked"));
        }
        if (!CreateBasinRecipes.validateRecipeFluidBounds(recipe)) {
            return PreparationResult.fatal("create basin recipe exceeds fluid tank bounds",
                    Component.translatable("rsi.create.basin.error.capacity_exceeded"));
        }
        if (!canStoreBasinFluidOutputs(player)) {
            return PreparationResult.fatal("fluid storage unavailable for create basin output",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }
        if (!CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())) {
            return PreparationResult.fatal("create basin filter rejects target output",
                    Component.translatable("rsi.create.basin.error.filter_mismatch"));
        }

        // 若全部原料均有唯一代表物，在扣料前提前拦截容量超限与 Create 原生选方优先级冲突。
        List<ItemStack> nominalItems = new ArrayList<>();
        List<FluidStack> nominalFluids = new ArrayList<>();
        if (CreateBasinInventoryIO.extractUnambiguousNominalInputs(required, nominalItems, nominalFluids)) {
            if (!CreateBasinRecipes.validateBasinItemInputCapacity(nominalItems)
                    || !CreateBasinRecipes.validateBasinFluidInputCapacity(nominalFluids)) {
                return PreparationResult.fatal("create basin input capacity exceeded",
                        Component.translatable("rsi.create.basin.error.capacity_exceeded"));
            }
            CreateBasinRecipes.SelectionOutcome selection = CreateBasinRecipes.evaluateNativeSelection(
                    level, operatorKind(), basin, recipe, nominalItems, nominalFluids);
            if (!selection.isSafe()) {
                return PreparationResult.fatal("create basin native selection conflict",
                        Component.translatable("rsi.create.basin.error.recipe_conflict"));
            }
        }
        return PreparationResult.ready();
    }

    @Nullable
    @Override
    public Component validateOutputStorage(@Nonnull ServerPlayer player) {
        return canStoreBasinFluidOutputs(player) ? null
                : Component.translatable("rsi.create.error.fluid_storage");
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (player == null || level == null || pos == null || !structureValid()) return false;
        if (!canInteractBasinCluster(player)) return false;
        if (started) return true;
        return storageEndpoint() != null
                && hasActiveLockAt(pos)
                && hasActiveLockAt(basinPos)
                && inputsIdle()
                && isPowered()
                && CreateBasinSupport.hasDownwardFacing(basin)
                && basin.canContinueProcessing()
                && CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())
                && canStoreBasinFluidOutputs(player);
    }

    protected final boolean canStoreBasinFluidOutputs(@Nullable ServerPlayer player) {
        if (testFluidTokenItem == null) {
            return canStoreFluidOutputs(player);
        }
        List<FluidStack> fluids = CreateBasinRecipes.expectedFluidOutputs(recipe);
        if (fluids == null || fluids.isEmpty()) return true;
        if (player == null || storageEndpoint() == null
                || !MachineWaterSupply.supportsFluidStorage(storageEndpoint())) {
            return false;
        }
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            ItemStack token = FluidTokenItem.token(testFluidTokenItem, fluid);
            if (token.isEmpty()) return false;
            if (storageEndpoint().insert(player, token, true).status() != StorageOperationStatus.SUCCESS) {
                return false;
            }
        }
        return true;
    }

    /** 校验玩家对操作机与工作盆的领地交互权限（通过基类 {@link #canOwnerInteract} 封装 {@code ProtectionChecker}）。 */
    private boolean canInteractBasinCluster(@Nullable ServerPlayer player) {
        if (player == null || player.hasDisconnected() || level == null || pos == null) {
            return false;
        }
        BlockPos expectedBasin = basinPos != null ? basinPos : CreateBasinSupport.basinPosOf(pos);
        return canOwnerInteract(player, level, pos)
                && canOwnerInteract(player, level, expectedBasin);
    }

    /**
     * 当基类 {@link CreateAbstractBatchDelegate#prepare} 在通用阶段提前返回时，
     * 为侧向出料嘴、工作盆缺失、出料缓冲堵塞与盆内残留提供更精确的可操作提示。
     */
    private PreparationResult refineFailureMessage(
            ServerPlayer player,
            ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            BlockPos target,
            PreparationResult baseResult) {
        String detail = baseResult.detail();
        var server = player.getServer() != null ? player.getServer() : player.server;
        ServerLevel probeLevel = ServerLevelLookup.resolveLevel(server, dim, player);
        BlockPos probeBasinPos = CreateBasinSupport.basinPosOf(target);
        BlockPos probeHeatPos = CreateBasinSupport.heatSourcePosOf(target);

        if ("create machine structure invalid".equals(detail)) {
            if (!CreateKineticSupport.arePositionsLoaded(probeLevel, target, probeBasinPos, probeHeatPos)) {
                return PreparationResult.retry("create basin chunk unloaded",
                        Component.translatable("rsi.create.error.chunk_unloaded"));
            }
            BlockEntity probeOperator = probeLevel != null ? probeLevel.getBlockEntity(target) : null;
            boolean expectedOperator = operatorKind() == CreateBasinRecipes.OperatorKind.MIXER
                    ? probeOperator instanceof MechanicalMixerBlockEntity
                    : probeOperator instanceof MechanicalPressBlockEntity;
            if (!expectedOperator) {
                return baseResult;
            }
            BasinBlockEntity probeBasin = CreateBasinSupport.loadedBasinBelow(probeLevel, target);
            if (probeBasin == null) {
                return PreparationResult.fatal(detail, missingBasinMessage());
            }
            if (!CreateBasinSupport.hasDownwardFacing(probeBasin)) {
                return PreparationResult.fatal("create basin has horizontal output spout",
                        Component.translatable("rsi.create.basin.error.side_spout"));
            }
        } else if ("create machine inputs occupied".equals(detail)) {
            BasinBlockEntity probeBasin = CreateBasinSupport.loadedBasinBelow(probeLevel, target);
            if (probeBasin != null && !probeBasin.canContinueProcessing()) {
                return PreparationResult.retry("create basin spoutput buffer blocked",
                        Component.translatable("rsi.create.basin.error.spoutput_blocked"));
            }
            return PreparationResult.retry(detail,
                    Component.translatable("rsi.create.basin.error.basin_not_empty"));
        } else if ("create machine lacks kinetic power or heat".equals(detail)) {
            // 基类在 inputsIdle 之后、validateMachinePreconditions 之前判 isPowered()；
            // 若工作盆过滤槽与配方冲突或流体存储不可用，优先返回明确的 FATAL 阻断原因。
            BasinBlockEntity probeBasin = CreateBasinSupport.loadedBasinBelow(probeLevel, target);
            Recipe<?> probeRecipe = probeLevel != null ? resolveTargetRecipe(probeLevel, recipeId) : null;
            if (probeBasin != null && probeRecipe != null
                    && !CreateBasinRecipes.filterAllowsRecipe(
                            probeBasin.getFilter(), probeRecipe, probeLevel.registryAccess())) {
                return PreparationResult.fatal("create basin filter rejects target output",
                        Component.translatable("rsi.create.basin.error.filter_mismatch"));
            }
        }
        return baseResult;
    }

    // -------------------------------------------------------------------------
    // 物理投料（委托 CreateBasinInventoryIO）
    // -------------------------------------------------------------------------

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (!structureValid() || !inputsIdle() || !isHeatSatisfied()) return false;
        if (!CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())) {
            return false;
        }

        CreateBasinInventoryIO.PartitionedInputs partitioned =
                CreateBasinInventoryIO.validateAndPartitionInputs(materials);
        if (partitioned == null) return false;

        CreateBasinRecipes.SelectionOutcome selection = CreateBasinRecipes.evaluateNativeSelection(
                level, operatorKind(), basin, recipe,
                partitioned.rawItems(), partitioned.rawFluids());
        if (!selection.isSafe()) {
            return false;
        }

        if (!CreateBasinInventoryIO.placeIntoBasin(
                basin, partitioned, placedItems, placedFluids, remaining,
                this::placedPartial, testFluidTokenItem)) {
            return false;
        }

        observedRunning = false;
        lastProgressValue = -1L;
        placementTick = level.getGameTime();
        basin.notifyChangeOfContents();
        basin.sendData();
        return true;
    }

    // -------------------------------------------------------------------------
    // 加工进度观测与完成判定
    // -------------------------------------------------------------------------

    @Override
    protected boolean hasProcessingProgress() {
        MachineCycleProgress progress = observedCycle;
        if (progress != null && progress.known()) {
            long current = progress.completedTicks();
            if (current != lastProgressValue) {
                lastProgressValue = current;
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || !structureValid()) return false;
        boolean runningNow = isOperatorRunning();
        if (runningNow) {
            observedRunning = true;
            if (CreateBasinInventoryIO.basinHasAnyOutput(basin)) {
                consumed = true;
            }
            return false;
        }
        boolean hasOutput = CreateBasinInventoryIO.basinHasAnyOutput(basin);
        boolean inputsEmpty = CreateBasinInventoryIO.basinInputsEmpty(basin);
        if (hasOutput) {
            consumed = true;
            return true;
        }
        // 全概率工作盆配方经过真实运转后的合法零掉落完成。
        if (observedRunning && inputsEmpty) {
            consumed = true;
            return true;
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || consumed || observedRunning || isOperatorRunning()) return false;
        if (current.getGameTime() - placementTick <= EXTERNAL_LOSS_GRACE_TICKS) return false;
        return CreateBasinInventoryIO.basinInputsEmpty(basin)
                && !CreateBasinInventoryIO.basinHasAnyOutput(basin);
    }

    // -------------------------------------------------------------------------
    // 物理产物收集、未消耗回滚与无玩家上下文安全取消兜底
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(@Nullable ServerPlayer player) {
        if (basin == null || basin.isRemoved()) return List.of();
        IFluidHandler outputFluid = basin.getTanks().getSecond().getCapability().orElse(null);
        List<ItemStack> collected = CreateBasinInventoryIO.collectBasinOutputs(
                basin.getOutputInventory(), outputFluid, testFluidTokenItem);
        basin.notifyChangeOfContents();
        basin.sendData();
        return collected;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (basin == null || basin.isRemoved()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        recovered.addAll(CreateBasinInventoryIO.extractPlacedItems(basin.getInputInventory(), placedItems));
        IFluidHandler inputFluid = basin.getTanks().getFirst().getCapability().orElse(null);
        recovered.addAll(CreateBasinInventoryIO.drainPlacedFluids(inputFluid, placedFluids, testFluidTokenItem));
        placedItems.clear();
        placedFluids.clear();
        basin.notifyChangeOfContents();
        basin.sendData();
        return recovered;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        salvageOrRecoverFromIntactBasin(player);
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        // 操作机在加工中途被拆除但下方工作盆仍已加载且完整时，仍需安全抢救已产出物或回滚未消耗原料。
        salvageOrRecoverFromIntactBasin(player);
        super.clearMissingMachineState(player);
    }

    /**
     * 当工作盆所在区块已加载且实体完整时：
     * <ul>
     *     <li>若原子 {@code BasinRecipe.apply} 已产出物品或流体，经 {@link #returnPhysicalItemsSafely}
     *     安全归还原存储或离线兜底，并标记 {@code consumed = true} 杜绝二次退料；</li>
     *     <li>若尚未消费但操作机结构已变化/拆除导致基类跳过常规回滚，提前从完好工作盆抽回未消耗原料入
     *     {@code remaining}，由基类统一走账本退款。</li>
     * </ul>
     */
    private void salvageOrRecoverFromIntactBasin(@Nullable ServerPlayer player) {
        if (level == null || basin == null || basinPos == null
                || !CreateKineticSupport.isPosLoaded(level, basinPos)
                || basin.isRemoved()
                || level.getBlockEntity(basinPos) != basin) {
            return;
        }
        if (CreateBasinInventoryIO.basinHasAnyOutput(basin)) {
            consumed = true;
            List<ItemStack> finishedOutputs = collectPhysicalOutputs(player);
            returnPhysicalItemsSafely(player, finishedOutputs, basinPos);
            return;
        }
        if (!consumed && !structureValid()) {
            List<ItemStack> physical = recoverPhysicalInputs();
            for (ItemStack stack : physical) {
                if (stack != null && !stack.isEmpty()) {
                    remaining.add(stack.copy());
                }
            }
        }
    }

    @Override
    protected void onResetSubclassState() {
        basin = null;
        basinPos = null;
        placedItems.clear();
        placedFluids.clear();
        observedRunning = false;
        lastProgressValue = -1L;
        placementTick = 0L;
    }

    // -------------------------------------------------------------------------
    // 包内测试转发入口（保持既有测试与外部断言简洁兼容）
    // -------------------------------------------------------------------------

    static List<ItemStack> collectBasinOutputs(
            @Nullable IItemHandler outputInv,
            @Nullable IFluidHandler outputTank,
            @Nullable Item testFluidTokenItem) {
        return CreateBasinInventoryIO.collectBasinOutputs(outputInv, outputTank, testFluidTokenItem);
    }
}
