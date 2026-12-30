package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Physical execution delegate for Create 6.0.8 single-item {@link MechanicalPressBlockEntity}
 * ({@code create:pressing}) operating over a dedicated {@link DepotBlockEntity} 2 blocks below.
 *
 * <p>Bytecode-verified guarantees:</p>
 * <ul>
 *     <li>Locks {@code pressPos.below(2)} via {@code CreateWorkstationLocks} to prevent cross-family
 *     contention with Spouts or Deployers sharing the same Depot.</li>
 *     <li>Rejects Basins (owned by {@code mods.create.basin}) and open/stopped/non-horizontal/non-empty
 *     conveyor belts BEFORE deducting materials, with actionable prompts directing the player to use
 *     a Depot.</li>
 *     <li>Places input via {@code DepotBehaviour.setCenteredHeldItem(new TransportedItemStack(s))} +
 *     {@code notifyUpdate()} to enter Create's real 240-tick pressing cycle immediately without
 *     skipping processing time or suffering Depot gliding delay.</li>
 *     <li>Guards against {@code SequencedAssemblyRecipe} preemption before placing inputs.</li>
 *     <li>Never extracts Depot slot 0 while pressing is running; waits until full head retraction
 *     ({@code !running}) and then double-clears BOTH slot 0 ({@code heldItem}) AND slots {@code 1..8}
 *     ({@code processingOutputBuffer}).</li>
 *     <li>On cancel at or before {@code runningTicks == 120}, safely removes unconsumed input from Depot
 *     slot 0; strictly after tick 120 ({@code runningTicks > 120}), recovers finished outputs via
 *     {@code CreatePhysicalRecovery} without misreporting them as input refunds.</li>
 * </ul>
 */
public final class CreatePressBatchDelegate extends CreateAbstractBatchDelegate {
    private static final List<BlockPos> DEPOT_SUPPORT_OFFSETS = List.of(new BlockPos(0, -2, 0));

    private MechanicalPressBlockEntity press;
    private DepotBlockEntity depot;
    private DepotBehaviour depotBehaviour;
    private PressingRecipe pressingRecipe;
    private List<RecipeOutputSpec> declaredOutputs = List.of();
    private boolean sawRunning;
    private boolean sawSettled;
    private int lastRunningTicks = -1;
    @Nullable
    private Component customFailureMessage;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                DEPOT_SUPPORT_OFFSETS);
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || declaredOutputs.isEmpty()) return OutputContract.none();
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declaredOutputs, OutputContract.Source.SLOT);
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof PressingRecipe;
    }

    @Override
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof PressingRecipe pr) || !pr.getFluidIngredients().isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : pr.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Override
    protected boolean bindMachine(ServerLevel level, BlockEntity root) {
        if (!(root instanceof MechanicalPressBlockEntity found)) return false;
        this.press = found;
        CreatePressSupport.BaseInspection inspection =
                CreatePressSupport.inspectPressBase(level, found.getBlockPos());
        this.depot = inspection.depot();
        this.depotBehaviour = inspection.depotBehaviour();
        return true;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        // 基类默认锁定辊压机主坐标，此处补充下方 2 格置物台坐标，防止与序列装配/注液器/机械手跨 ModType 争用。
        return List.of(machinePos.below(2));
    }

    @Override
    protected List<BlockPos> additionalChunkPositions(ServerLevel level, BlockPos machinePos) {
        return List.of(machinePos.below(1), machinePos.below(2));
    }

    @Override
    protected boolean structureValid() {
        if (press == null || press.isRemoved() || level == null) return false;
        BlockPos pressPos = pos != null ? pos : press.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, pressPos)) return false;
        if (level.getBlockEntity(pressPos) != press) return false;
        // During prepare(), allow bindMachine to succeed even on a belt/basin so
        // validateMachinePreconditions can return the exact actionable error message!
        if (!started) return true;
        return depot != null && !depot.isRemoved() && depotBehaviour != null
                && CreateKineticSupport.isPosLoaded(level, depot.getBlockPos())
                && level.getBlockEntity(depot.getBlockPos()) == depot;
    }

    @Override
    protected boolean inputsIdle() {
        if (press == null) return false;
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb == null || pb.running) return false;
        // If depot is absent (e.g. belt or basin), let validateMachinePreconditions emit the exact error.
        if (depot == null || depotBehaviour == null) return true;
        return depotBehaviour.isEmpty();
    }

    @Override
    protected boolean isPowered() {
        return CreateKineticSupport.isPowered(press, false);
    }

    @Override
    protected Component unpoweredMessage() {
        if (press != null && CreateKineticSupport.isOverstressed(press)) {
            return Component.translatable("rsi.create.error.overstressed");
        }
        return super.unpoweredMessage();
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!(recipe instanceof PressingRecipe pr)) {
            return PreparationResult.fatal("not a pressing recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        CreatePressSupport.BaseInspection inspection = CreatePressSupport.inspectPressBase(level, pos);
        if (!inspection.isReadyForPressing()) {
            Component msg = inspection.errorMessage() != null
                    ? inspection.errorMessage()
                    : Component.translatable("rsi.create.error.press_missing_depot");
            if (inspection.status() == CreatePressSupport.BaseStatus.CHUNK_UNLOADED) {
                return PreparationResult.retry("press base chunk unloaded", msg);
            }
            return PreparationResult.fatal("invalid press base: " + inspection.status(), msg);
        }
        this.depot = inspection.depot();
        this.depotBehaviour = inspection.depotBehaviour();
        if (!depotBehaviour.isEmpty()) {
            return PreparationResult.retry("depot occupied",
                    Component.translatable("rsi.create.error.inputs_occupied"));
        }
        this.pressingRecipe = pr;
        this.declaredOutputs = CreateProcessingOutputSemantics.declareProcessingOutputs(pr, false);
        return PreparationResult.ready();
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        // 基类已复核辊压机主坐标与辅助置物台坐标的领地权限；此处确保置物台底座仍然合法就绪。
        if (!super.validateExecutionContext(player)) return false;
        if (depot == null || depotBehaviour == null) return false;
        if (started) return true;
        return CreatePressSupport.inspectPressBase(level, pos).isReadyForPressing();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (press == null || depot == null || depotBehaviour == null || pressingRecipe == null
                || materials.size() != 1) {
            return false;
        }
        ItemStack input = materials.get(0);
        if (input == null || input.isEmpty() || input.getCount() != 1) return false;
        if (!depotBehaviour.isEmpty() || press.getPressingBehaviour().running) return false;

        // Guard against SequencedAssemblyRecipe preemption and conflicting PressingRecipes before placement.
        CreatePressSupport.PressRecipeCheck check =
                CreatePressSupport.verifyNativePressingSelection(level, input, pressingRecipe.getId());
        if (check == CreatePressSupport.PressRecipeCheck.PREEMPTED_BY_SEQUENCED_ASSEMBLY) {
            customFailureMessage = Component.translatable("rsi.create.error.press_sequenced_conflict");
            return false;
        }
        if (check == CreatePressSupport.PressRecipeCheck.CONFLICT_OTHER_PRESSING) {
            customFailureMessage = Component.translatable("rsi.create.error.press_recipe_conflict");
            return false;
        }
        if (check == CreatePressSupport.PressRecipeCheck.NO_MATCH && !matchesSingleInput(pressingRecipe, input)) {
            customFailureMessage = Component.translatable("rsi.create.error.recipe");
            return false;
        }

        // Centered placement eliminates 8-tick gliding delay while preserving the full real 240-tick press cycle.
        depotBehaviour.setCenteredHeldItem(new TransportedItemStack(input.copyWithCount(1)));
        depot.notifyUpdate();
        placed(0);
        sawRunning = false;
        sawSettled = false;
        lastRunningTicks = -1;
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (press == null) return false;
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb == null) return false;
        if (pb.running) {
            sawRunning = true;
            if (CreatePressSupport.hasSettled(pb.runningTicks, sawSettled)) {
                sawSettled = true;
                consumed = true;
            }
            // Strictly forbid extracting Depot slot 0 while pressing is active!
            return false;
        }
        if (sawRunning && (pb.finished || sawSettled)) {
            sawSettled = true;
            consumed = true;
            return true;
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || sawSettled || depotBehaviour == null || press == null) return false;
        PressingBehaviour pb = press.getPressingBehaviour();
        // 压头越过第 120 tick 完成结算后，纯概率配方可能合法产出为空，此时不再视为空槽丢料。
        if (pb != null && pb.running && CreatePressSupport.hasSettled(pb.runningTicks, sawSettled)) {
            return false;
        }
        return depotBehaviour.isEmpty();
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (press == null) return false;
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb == null || !pb.running) return false;
        if (pb.runningTicks != lastRunningTicks) {
            lastRunningTicks = pb.runningTicks;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (press == null) return MachineCycleProgress.UNKNOWN;
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb == null) return MachineCycleProgress.UNKNOWN;
        return CreatePressSupport.computeProgress(pb.running, pb.runningTicks, sawRunning);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (depot == null || depotBehaviour == null) return List.of();
        // Double-clear BOTH slot 0 (heldItem) AND slots 1..8 (processingOutputBuffer).
        List<ItemStack> outputs = drainDepotAllSlots(depot, depotBehaviour);
        depot.notifyUpdate();
        return outputs;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (depot == null || depotBehaviour == null || press == null) return List.of();
        PressingBehaviour pb = press.getPressingBehaviour();
        if (isPressCycleSettled(pb)) {
            // 压头已越过第 120 tick 完成结算：置物台上的物品为已结算产物而非未消耗原料。
            consumed = true;
            return List.of();
        }
        ItemStack held = depotBehaviour.getHeldItemStack();
        if (held == null || held.isEmpty()) return List.of();
        ItemStack copy = held.copy();
        depotBehaviour.removeHeldItem();
        depot.notifyUpdate();
        return List.of(copy);
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (press != null && depot != null && depotBehaviour != null) {
            PressingBehaviour pb = press.getPressingBehaviour();
            if (isPressCycleSettled(pb)) {
                consumed = true;
                List<ItemStack> outputs = drainDepotAllSlots(depot, depotBehaviour);
                depot.notifyUpdate();
                // 即使 player == null 或离线，也通过 CreatePhysicalRecovery 安全归还成品（优先回存储，次选在线玩家，最后安全掉落置物台）。
                returnPhysicalItemsSafely(player, outputs, depot.getBlockPos());
            }
        }
        super.clearMachineState(be, player);
    }

    /**
     * 判断本次辊压周期是否已越过第 120 tick 结算点：
     * 运行中要求严格 {@code runningTicks > 120}（修复 tick 120 尚未压制前取消竞态）；
     * 非运行态仅在已观测到本轮启动（{@code sawRunning}）后才采信 {@code pb.finished}，防止残留旧周期标记误判。
     */
    private boolean isPressCycleSettled(@Nullable PressingBehaviour pb) {
        if (consumed || sawSettled) return true;
        if (pb == null) return false;
        if (pb.running) {
            return CreatePressSupport.hasSettled(pb.runningTicks, sawSettled);
        }
        return sawRunning && CreatePressSupport.hasSettled(pb.runningTicks, pb.finished, sawSettled);
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected void onResetSubclassState() {
        press = null;
        depot = null;
        depotBehaviour = null;
        pressingRecipe = null;
        declaredOutputs = List.of();
        sawRunning = false;
        sawSettled = false;
        lastRunningTicks = -1;
        customFailureMessage = null;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Drains slot 0 ({@code heldItem}) AND slots {@code 1..8} ({@code processingOutputBuffer})
     * via {@code ForgeCapabilities.ITEM_HANDLER}, with a direct {@link DepotBehaviour} fallback
     * so slot 0 is guaranteed clean even in headless tests.
     */
    public static List<ItemStack> drainDepotAllSlots(DepotBlockEntity depot, DepotBehaviour behaviour) {
        List<ItemStack> collected = new ArrayList<>();
        IItemHandler handler = depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack extracted = handler.extractItem(slot, Integer.MAX_VALUE, false);
                if (!extracted.isEmpty()) {
                    collected.add(extracted);
                }
            }
        }
        ItemStack remainingHeld = behaviour.getHeldItemStack();
        if (remainingHeld != null && !remainingHeld.isEmpty()) {
            collected.add(remainingHeld.copy());
            behaviour.removeHeldItem();
        }
        return collected;
    }

    private static boolean matchesSingleInput(PressingRecipe recipe, ItemStack input) {
        if (recipe.getIngredients().isEmpty()) return false;
        return recipe.getIngredients().get(0).test(input);
    }
}
