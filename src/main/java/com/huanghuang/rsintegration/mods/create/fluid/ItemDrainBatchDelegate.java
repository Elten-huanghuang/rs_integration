package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.fluids.drain.ItemDrainBlockEntity;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Create 6.0.8 分液池（{@link ItemDrainBlockEntity}）真实物理批量执行器。
 *
 * <p>严格遵守 Create 6.0.8 分液池硬件与防喷飞规则：
 * <ul>
 *     <li>内部储罐容量 1500 mB；{@code ITEM_HANDLER} 仅在 4 个水平面暴露（绝不访问
 *     {@code UP}/{@code DOWN}/{@code null}）；{@code FLUID_HANDLER} 严格排除 {@code Direction.UP}；</li>
 *     <li>经水平面投入单件待排液容器，让分液池跑完真实 20 tick 排液周期（{@code 20 -> 5 -> 0}），
 *     并在单 tick 内复用一次 {@link CreateFluidStructureSupport.DrainState} 快照避免重复 NBT 序列化；</li>
 *     <li>在 {@code processingTicks == 0} 的 4-tick 防喷飞窗口内立刻从内部抽取产出流体与返还容器；
 *     兜底实体回收严格限定为非玩家丢弃、排除投料前已有实体快照、极窄出口盒（{@code <= 0.5D}）、
 *     年龄 {@code < 10} tick 且物品+NBT 精确匹配；</li>
 *     <li>取消/离线场景统一经 {@code CreatePhysicalRecovery} 安全归还，绝不吞容器、绝不漏裸流体凭据。</li>
 * </ul></p>
 */
public class ItemDrainBatchDelegate extends CreateFluidBatchDelegateBase {
    private static final int DRAIN_SETTLEMENT_TICK = 5;
    private static final int MAX_FALLBACK_ENTITY_AGE = 10;
    private static final double FALLBACK_BOX_INFLATE = 0.5D;

    private ItemDrainBlockEntity drain;
    private Direction activeInsertSide;
    private CreateFluidRecipeVerifier.VerifiedEmptying verifiedEmptying;

    private FluidStack expectedFluid = FluidStack.EMPTY;
    private ItemStack expectedReturn = ItemStack.EMPTY;
    private ItemStack placedInput = ItemStack.EMPTY;
    private int preExistingTankAmount;
    private boolean sawProcessing;
    private boolean fluidSettled;
    private boolean outputsHarvested;
    private boolean outputsHandedOff;
    private int lastObservedTicks = -1;
    private float lastObservedBeltPos = -1.0F;
    private CreateFluidStructureSupport.DrainState cachedDrainState;
    private long cachedDrainStateTick = Long.MIN_VALUE;
    private final Set<UUID> preExistingExitEntityIds = new HashSet<>();
    private final List<ItemStack> harvestedOutputs = new ArrayList<>();

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof EmptyingRecipe;
    }

    @Override
    protected PreparationResult bindAndValidateStructure(ServerLevel currentLevel, BlockPos target) {
        BlockEntity root = currentLevel.getBlockEntity(target);
        if (!(root instanceof ItemDrainBlockEntity itemDrain) || itemDrain.isRemoved()) {
            return PreparationResult.fatal("bound block is not an Item Drain",
                    Component.translatable("rsi.create.fluid.error.drain_invalid"));
        }
        Direction side = CreateFluidStructureSupport.selectSafeHorizontalInsertSide(currentLevel, itemDrain, target);
        if (side == null) {
            return PreparationResult.fatal("item drain has no accessible horizontal item handler",
                    Component.translatable("rsi.create.fluid.error.drain_invalid"));
        }
        drain = itemDrain;
        activeInsertSide = side;
        return PreparationResult.ready();
    }

    @Override
    protected PreparationResult bindAndVerifyRecipe(ServerLevel currentLevel, Recipe<?> found) {
        EmptyingRecipe emptying = (EmptyingRecipe) found;
        try {
            FluidStack out = emptying.getResultingFluid();
            if (out == null || out.isEmpty() || out.getAmount() <= 0) {
                return PreparationResult.fatal("emptying recipe produces no fluid",
                        Component.translatable("rsi.create.error.recipe"));
            }
            if (out.getAmount() > CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY) {
                return PreparationResult.fatal("emptying output exceeds 1500 mB drain tank capacity",
                        Component.translatable("rsi.create.fluid.error.drain_capacity_exceeded"));
            }
        } catch (RuntimeException invalid) {
            return PreparationResult.fatal("emptying recipe fluid invalid",
                    Component.translatable("rsi.create.error.recipe"));
        }

        CreateFluidRecipeVerifier.VerifiedEmptying verified = verifyEmptyingRecipe(currentLevel, emptying);
        if (verified == null || verified.drainedFluid().isEmpty()) {
            return PreparationResult.fatal("server verification rejected emptying recipe",
                    Component.translatable("rsi.create.fluid.error.drain_verify_failed"));
        }
        if (verified.drainedFluid().getAmount() > CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY) {
            return PreparationResult.fatal("verified emptying output exceeds 1500 mB drain tank capacity",
                    Component.translatable("rsi.create.fluid.error.drain_capacity_exceeded"));
        }
        verifiedEmptying = verified;
        expectedFluid = verified.drainedFluid().copy();
        expectedReturn = verified.returnedContainer().copy();
        return PreparationResult.ready();
    }

    @Nullable
    protected CreateFluidRecipeVerifier.VerifiedEmptying verifyEmptyingRecipe(
            ServerLevel currentLevel, EmptyingRecipe emptying) {
        return CreateFluidRecipeVerifier.verifyEmptyingRecipe(currentLevel, emptying);
    }

    @Nullable
    protected CreateFluidRecipeVerifier.VerifiedEmptying verifyRuntimeEmptying(
            ServerLevel currentLevel, ItemStack runtimeItem) {
        if (verifiedEmptying != null && verifiedEmptying.fromStaticRecipe()
                && recipe instanceof EmptyingRecipe staticEmptying) {
            if (staticEmptying.getIngredients().isEmpty()
                    || !staticEmptying.getIngredients().get(0).test(runtimeItem)) {
                return null;
            }
            FluidStack outFluid = staticEmptying.getResultingFluid().copy();
            if (outFluid.isEmpty() || outFluid.getAmount() > CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY) {
                return null;
            }
            return new CreateFluidRecipeVerifier.VerifiedEmptying(
                    runtimeItem, outFluid, verifiedEmptying.returnedContainer(), true, staticEmptying);
        }
        return CreateFluidRecipeVerifier.verifyEmptying(currentLevel, runtimeItem);
    }

    @Override
    protected List<FluidStack> expectedFluidOutputs() {
        return expectedFluid.isEmpty() ? List.of() : List.of(expectedFluid.copy());
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof EmptyingRecipe emptying) || emptying.getIngredients().isEmpty()) return null;
        Ingredient input = emptying.getIngredients().get(0);
        if (input == null || input.isEmpty()) return null;
        return List.of(new IngredientSpec(input, 1));
    }

    @Override
    protected boolean structureValid() {
        return level != null && pos != null && drain != null && !drain.isRemoved()
                && activeInsertSide != null && activeInsertSide.getAxis().isHorizontal()
                && CreateKineticSupport.isPosLoaded(level, pos)
                && level.getBlockEntity(pos) == drain;
    }

    @Override
    protected boolean inputsIdle() {
        return drain != null
                && drain.getHeldItemStack().isEmpty()
                && CreateFluidStructureSupport.readDrainProcessingTicks(drain) == 0;
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        SmartFluidTank tank = CreateFluidStructureSupport.drainPrimaryTank(drain);
        if (tank == null) {
            return PreparationResult.fatal("item drain tank behaviour missing",
                    Component.translatable("rsi.create.fluid.error.drain_invalid"));
        }
        CreateFluidStructureSupport.TankCompatibility compat =
                CreateFluidStructureSupport.checkTankCanAccept(tank.getFluid(), tank.getCapacity(), expectedFluid);
        return switch (compat) {
            case COMPATIBLE -> PreparationResult.ready();
            case EXCEEDS_CAPACITY -> PreparationResult.fatal("drain tank capacity exceeded",
                    Component.translatable("rsi.create.fluid.error.drain_capacity_exceeded"));
            case FLUID_CONFLICT -> PreparationResult.fatal("drain tank holds conflicting fluid",
                    Component.translatable("rsi.create.fluid.error.drain_tank_conflict"));
            case INSUFFICIENT_SPACE -> PreparationResult.retry("drain tank lacks free space",
                    Component.translatable("rsi.create.fluid.error.drain_tank_full"));
        };
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (materials.size() != 1) return false;
        ItemStack single = materials.get(0).copyWithCount(1);
        if (single.isEmpty()) return false;

        // Re-verify exact runtime item (including potion NBT or partially-filled IFluidHandlerItem NBT).
        CreateFluidRecipeVerifier.VerifiedEmptying runtimeVerified = verifyRuntimeEmptying(level, single);
        if (runtimeVerified == null || runtimeVerified.drainedFluid().isEmpty()
                || runtimeVerified.drainedFluid().getAmount() > CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY) {
            return false;
        }
        verifiedEmptying = runtimeVerified;
        expectedFluid = runtimeVerified.drainedFluid().copy();
        expectedReturn = runtimeVerified.returnedContainer().copy();

        SmartFluidTank tank = CreateFluidStructureSupport.drainPrimaryTank(drain);
        if (tank == null) return false;
        if (CreateFluidStructureSupport.checkTankCanAccept(tank.getFluid(), tank.getCapacity(), expectedFluid)
                != CreateFluidStructureSupport.TankCompatibility.COMPATIBLE) {
            return false;
        }

        // Insert strictly through a horizontal ITEM_HANDLER face (never UP/DOWN/null).
        IItemHandler itemHandler = drain.getCapability(ForgeCapabilities.ITEM_HANDLER, activeInsertSide).orElse(null);
        if (itemHandler == null) return false;

        // 投料前记录出口窄盒内已存在的掉落物 UUID 快照，确保兜底回收绝不误吸旁边原有空桶/空瓶。
        snapshotPreExistingExitEntities();
        preExistingTankAmount = tank.getFluidAmount();
        ItemStack leftover = itemHandler.insertItem(0, single.copy(), false);
        if (!leftover.isEmpty()) {
            preExistingExitEntityIds.clear();
            return false;
        }

        placedInput = single.copy();
        placed(0);
        sawProcessing = false;
        fluidSettled = false;
        outputsHarvested = false;
        outputsHandedOff = false;
        harvestedOutputs.clear();
        lastObservedTicks = -1;
        lastObservedBeltPos = -1.0F;
        invalidateDrainStateCache();
        return true;
    }

    private CreateFluidStructureSupport.DrainState currentDrainState() {
        if (drain == null) return CreateFluidStructureSupport.DrainState.EMPTY;
        long now = level != null ? level.getGameTime() : Long.MIN_VALUE;
        if (cachedDrainState != null && now != Long.MIN_VALUE && cachedDrainStateTick == now) {
            return cachedDrainState;
        }
        CreateFluidStructureSupport.DrainState fresh = CreateFluidStructureSupport.readDrainState(drain);
        cachedDrainState = fresh;
        cachedDrainStateTick = now;
        return fresh;
    }

    private void invalidateDrainStateCache() {
        cachedDrainState = null;
        cachedDrainStateTick = Long.MIN_VALUE;
    }

    @Nullable
    private AABB exitSearchBox() {
        if (pos == null || activeInsertSide == null) return null;
        BlockPos exitPos = pos.relative(activeInsertSide.getOpposite());
        return new AABB(exitPos).inflate(FALLBACK_BOX_INFLATE);
    }

    private void snapshotPreExistingExitEntities() {
        preExistingExitEntityIds.clear();
        AABB box = exitSearchBox();
        if (level == null || box == null) return;
        List<ItemEntity> existing = level.getEntitiesOfClass(ItemEntity.class, box, ItemEntity::isAlive);
        if (existing == null || existing.isEmpty()) return;
        for (ItemEntity entity : existing) {
            if (entity != null && entity.getUUID() != null) {
                preExistingExitEntityIds.add(entity.getUUID());
            }
        }
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        CreateFluidStructureSupport.DrainState state = currentDrainState();
        updateDrainProgressState(state);
        if (!fluidSettled || state.processingTicks() > 0) {
            return false;
        }
        // 排液完成（20 -> 5 -> 0）：立刻在 4-tick 防喷飞窗口内从分液池内部收取产物！
        if (!outputsHarvested) {
            harvestPhysicalOutputsNow();
        }
        return true;
    }

    private void updateDrainProgressState(CreateFluidStructureSupport.DrainState state) {
        int ticks = state.processingTicks();
        if (ticks > 0) {
            sawProcessing = true;
        }
        SmartFluidTank tank = CreateFluidStructureSupport.drainPrimaryTank(drain);
        if (tank != null) {
            FluidStack stored = tank.getFluid();
            if (!stored.isEmpty()
                    && stored.isFluidEqual(expectedFluid)
                    && stored.getAmount() >= preExistingTankAmount + expectedFluid.getAmount()) {
                fluidSettled = true;
                consumed = true;
            }
        }
        if (sawProcessing && ticks > 0 && ticks < DRAIN_SETTLEMENT_TICK) {
            // 已严格越过 Tick-5 结算点。
            consumed = true;
        } else if (sawProcessing && ticks == DRAIN_SETTLEMENT_TICK) {
            // Tick-5 处仅在储罐已入液或容器已变化时判已消费，防止跨 BE tick 顺序竞态。
            ItemStack held = drain.getHeldItemStack();
            if (held.isEmpty() || !ItemStack.isSameItemSameTags(held, placedInput)) {
                consumed = true;
            }
        }
    }

    /**
     * Immediately extracts the drained fluid from a non-{@code UP} {@code FLUID_HANDLER} face
     * and the returned empty/partial container from a horizontal {@code ITEM_HANDLER} face
     * while the container is still paused at {@code beltPosition == 0.5f} (4 full ticks before
     * ejection at {@code beltPosition > 1.0f}).
     */
    private void harvestPhysicalOutputsNow() {
        if (outputsHarvested) return;
        harvestedOutputs.clear();

        // 1. Drain exact produced fluid from non-UP FLUID_HANDLER (never UP; never steal preexisting fluid).
        IFluidHandler fluidCap = CreateFluidStructureSupport.drainExtractionHandler(drain);
        SmartFluidTank primaryTank = CreateFluidStructureSupport.drainPrimaryTank(drain);
        if (fluidCap != null && !expectedFluid.isEmpty()) {
            int maxDrainable = expectedFluid.getAmount();
            if (primaryTank != null) {
                FluidStack stored = primaryTank.getFluid();
                if (stored.isEmpty() || !stored.isFluidEqual(expectedFluid)) {
                    maxDrainable = 0;
                } else {
                    maxDrainable = Math.min(maxDrainable, Math.max(0, stored.getAmount() - preExistingTankAmount));
                }
            }
            if (maxDrainable > 0) {
                FluidStack request = expectedFluid.copy();
                request.setAmount(maxDrainable);
                FluidStack drained = fluidCap.drain(request, FluidAction.EXECUTE);
                if (!drained.isEmpty()) {
                    ItemStack fluidToken = fluidToToken(drained);
                    if (!fluidToken.isEmpty()) {
                        harvestedOutputs.add(fluidToken);
                    }
                }
            }
        }

        // 2. Extract returned empty / partially-drained container via horizontal ITEM_HANDLER.
        ItemStack returned = extractReturnedContainerFromDrain();
        if (returned.isEmpty() && !expectedReturn.isEmpty()) {
            // Last-resort safety net if a severe tick stall allowed the container to pop out at beltPosition > 1.0f.
            returned = recoverEjectedContainerEntity();
        }
        if (!returned.isEmpty()) {
            harvestedOutputs.add(returned);
        }

        outputsHarvested = true;
        consumed = true;
    }

    private ItemStack extractReturnedContainerFromDrain() {
        if (drain == null || activeInsertSide == null) return ItemStack.EMPTY;
        IItemHandler handler = drain.getCapability(ForgeCapabilities.ITEM_HANDLER, activeInsertSide).orElse(null);
        if (handler == null) return ItemStack.EMPTY;
        ItemStack held = handler.getStackInSlot(0);
        if (held.isEmpty()) return ItemStack.EMPTY;
        ItemStack extracted = handler.extractItem(0, held.getCount(), false);
        return extracted == null ? ItemStack.EMPTY : extracted.copy();
    }

    private ItemStack recoverEjectedContainerEntity() {
        if (level == null || expectedReturn.isEmpty()) {
            return ItemStack.EMPTY;
        }
        AABB searchBox = exitSearchBox();
        if (searchBox == null) return ItemStack.EMPTY;
        List<ItemEntity> entities = level.getEntitiesOfClass(ItemEntity.class, searchBox,
                entity -> entity.isAlive()
                        && !preExistingExitEntityIds.contains(entity.getUUID())
                        && entity.getOwner() == null
                        && entity.getAge() < MAX_FALLBACK_ENTITY_AGE
                        && !entity.getItem().isEmpty()
                        && ItemStack.isSameItemSameTags(entity.getItem(), expectedReturn));
        if (entities == null || entities.isEmpty()) {
            return ItemStack.EMPTY;
        }
        for (ItemEntity entity : entities) {
            ItemStack entityStack = entity.getItem();
            ItemStack taken = entityStack.split(1);
            if (entityStack.isEmpty()) {
                entity.discard();
            } else {
                entity.setItem(entityStack);
            }
            if (!taken.isEmpty()) return taken;
        }
        return ItemStack.EMPTY;
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (drain == null) return false;
        CreateFluidStructureSupport.DrainState state = currentDrainState();
        int ticks = state.processingTicks();
        float beltPos = state.beltPosition();
        boolean progressed = (ticks > 0 && ticks != lastObservedTicks)
                || (beltPos >= 0.0F && Math.abs(beltPos - lastObservedBeltPos) > 1e-4F);
        lastObservedTicks = ticks;
        lastObservedBeltPos = beltPos;
        return progressed;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (drain == null) return MachineCycleProgress.UNKNOWN;
        int ticks = currentDrainState().processingTicks();
        if (ticks > 0) {
            int completed = Mth.clamp(ItemDrainBlockEntity.FILLING_TIME - ticks, 0, ItemDrainBlockEntity.FILLING_TIME);
            return MachineCycleProgress.of(completed, ItemDrainBlockEntity.FILLING_TIME);
        }
        if (fluidSettled) {
            return MachineCycleProgress.of(ItemDrainBlockEntity.FILLING_TIME, ItemDrainBlockEntity.FILLING_TIME);
        }
        return MachineCycleProgress.of(0, ItemDrainBlockEntity.FILLING_TIME);
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        CreateFluidStructureSupport.DrainState state = currentDrainState();
        updateDrainProgressState(state);
        if (fluidSettled) return false;
        if (state.processingTicks() == 0 && drain.getHeldItemStack().isEmpty()) {
            consumed = true;
            return true;
        }
        return false;
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (outputsHandedOff) return List.of();
        if (!outputsHarvested) {
            harvestPhysicalOutputsNow();
        }
        List<ItemStack> out = new ArrayList<>(harvestedOutputs.size());
        for (ItemStack stack : harvestedOutputs) {
            if (!stack.isEmpty()) out.add(stack.copy());
        }
        harvestedOutputs.clear();
        outputsHandedOff = true;
        return out;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        List<ItemStack> recovered = new ArrayList<>();
        invalidateDrainStateCache();
        if (drain != null) {
            updateDrainProgressState(currentDrainState());
        }
        if (fluidSettled || consumed) {
            return recovered;
        }
        // Extract still-unconsumed full container via horizontal ITEM_HANDLER.
        if (drain != null && activeInsertSide != null && !drain.getHeldItemStack().isEmpty()) {
            IItemHandler handler = drain.getCapability(ForgeCapabilities.ITEM_HANDLER, activeInsertSide).orElse(null);
            if (handler != null) {
                ItemStack held = handler.getStackInSlot(0);
                if (!held.isEmpty() && ItemStack.isSameItemSameTags(held, placedInput)) {
                    ItemStack taken = handler.extractItem(0, held.getCount(), false);
                    if (!taken.isEmpty()) {
                        recovered.add(taken.copy());
                    }
                }
            }
        }
        return recovered;
    }

    @Override
    protected void deliverPostConsumptionOutputsOnCancel(@Nullable ServerPlayer player) {
        if (outputsHandedOff) return;
        if (!outputsHarvested) {
            harvestPhysicalOutputsNow();
        }
        for (ItemStack stack : harvestedOutputs) {
            returnPhysicalOutputSafely(player, stack, pos);
        }
        harvestedOutputs.clear();
        outputsHandedOff = true;
    }

    @Override
    public OutputContract outputContract() {
        if (!(recipe instanceof EmptyingRecipe emptying)) return OutputContract.none();
        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(emptying, true);
        return CreateProcessingOutputSemantics.buildOutputContract(
                emptying.getId(), declared, OutputContract.Source.SLOT, overrideFluidTokenItem());
    }

    @Override
    protected void onResetSubclassState() {
        drain = null;
        activeInsertSide = null;
        verifiedEmptying = null;
        expectedFluid = FluidStack.EMPTY;
        expectedReturn = ItemStack.EMPTY;
        placedInput = ItemStack.EMPTY;
        preExistingTankAmount = 0;
        sawProcessing = false;
        fluidSettled = false;
        outputsHarvested = false;
        outputsHandedOff = false;
        lastObservedTicks = -1;
        lastObservedBeltPos = -1.0F;
        invalidateDrainStateCache();
        preExistingExitEntityIds.clear();
        harvestedOutputs.clear();
    }
}
