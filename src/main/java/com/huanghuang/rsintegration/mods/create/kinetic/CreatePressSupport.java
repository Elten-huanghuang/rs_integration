package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.belt.BeltBlock;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.BeltSlope;
import com.simibubi.create.content.kinetics.belt.behaviour.BeltProcessingBehaviour;
import com.simibubi.create.content.kinetics.belt.transport.BeltInventory;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.funnel.AbstractFunnelBlock;
import com.simibubi.create.content.processing.basin.BasinBlock;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nullable;
import java.util.Optional;

/**
 * Base validation, Depot vs Basin separation, open-belt rejection, and Sequenced Assembly
 * conflict helpers for Create 6.0.8 single-item {@link MechanicalPressBlockEntity} pressing.
 */
public final class CreatePressSupport {
    /** Press head reaches bottom and settles the recipe at half-cycle (120 of 240). */
    public static final int PRESS_SETTLE_TICK = PressingBehaviour.CYCLE / 2;

    public enum BaseStatus {
        DEPOT_READY,
        BASIN,
        CHUNK_UNLOADED,
        BLOCKED_OR_FUNNEL,
        BELT_NOT_HORIZONTAL,
        BELT_STOPPED,
        BELT_NOT_EMPTY,
        BELT_OPEN,
        MISSING_BASE
    }

    public record BaseInspection(
            BaseStatus status,
            @Nullable DepotBlockEntity depot,
            @Nullable DepotBehaviour depotBehaviour,
            @Nullable String errorLangKey) {

        public boolean isReadyForPressing() {
            return status == BaseStatus.DEPOT_READY && depot != null && depotBehaviour != null;
        }

        public boolean isBasin() {
            return status == BaseStatus.BASIN;
        }

        @Nullable
        public Component errorMessage() {
            return errorLangKey == null ? null : Component.translatable(errorLangKey);
        }
    }

    public enum PressRecipeCheck {
        MATCHED,
        PREEMPTED_BY_SEQUENCED_ASSEMBLY,
        CONFLICT_OTHER_PRESSING,
        NO_MATCH
    }

    private CreatePressSupport() {}

    // -------------------------------------------------------------------------
    // Base inspection: Depot (pressing) vs Basin (compacting) vs Belt (rejected)
    // -------------------------------------------------------------------------

    /**
     * Inspects {@code pressPos.below(2)} and the clearance block at {@code pressPos.below(1)}
     * without force-loading any chunk.
     */
    public static BaseInspection inspectPressBase(@Nullable Level level, @Nullable BlockPos pressPos) {
        if (level == null || pressPos == null) {
            return new BaseInspection(BaseStatus.CHUNK_UNLOADED, null, null, "rsi.create.error.chunk_unloaded");
        }
        BlockPos gapPos = pressPos.below(1);
        BlockPos basePos = pressPos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pressPos, gapPos, basePos)) {
            return new BaseInspection(BaseStatus.CHUNK_UNLOADED, null, null, "rsi.create.error.chunk_unloaded");
        }

        BlockEntity baseBe = level.getBlockEntity(basePos);
        if (baseBe instanceof BasinBlockEntity || BasinBlock.isBasin(level, basePos)) {
            return new BaseInspection(BaseStatus.BASIN, null, null, "rsi.create.error.press_basin_not_pressing");
        }

        BlockState gapState = level.getBlockState(gapPos);
        boolean gapBlockedOrFunnel = isGapBlockedOrInterfered(level, basePos, gapState);

        if (baseBe instanceof DepotBlockEntity depot) {
            DepotBehaviour behaviour = depot.getBehaviour(DepotBehaviour.TYPE);
            if (behaviour == null) {
                return new BaseInspection(BaseStatus.MISSING_BASE, null, null, "rsi.create.error.press_missing_depot");
            }
            if (gapBlockedOrFunnel) {
                return new BaseInspection(BaseStatus.BLOCKED_OR_FUNNEL, depot, behaviour,
                        "rsi.create.error.press_base_blocked");
            }
            return new BaseInspection(BaseStatus.DEPOT_READY, depot, behaviour, null);
        }

        if (baseBe instanceof BeltBlockEntity belt) {
            return inspectBeltBase(level, basePos, belt, gapBlockedOrFunnel);
        }

        return new BaseInspection(BaseStatus.MISSING_BASE, null, null, "rsi.create.error.press_missing_depot");
    }

    private static BaseInspection inspectBeltBase(
            Level level, BlockPos beltPos, BeltBlockEntity belt, boolean gapBlockedOrFunnel) {
        BlockState beltState = level.getBlockState(beltPos);
        BeltSlope slope = beltState.hasProperty(BeltBlock.SLOPE)
                ? beltState.getValue(BeltBlock.SLOPE)
                : BeltSlope.HORIZONTAL;
        BeltBlockEntity controller = belt.getControllerBE();
        BeltInventory inv = controller == null ? null : controller.getInventory();
        boolean beltEmpty = inv != null && inv.getTransportedItems().isEmpty();
        int beltLength = controller != null ? controller.beltLength : belt.beltLength;

        BaseStatus status = classifyBeltRejection(
                slope, belt.getSpeed(), belt.isOverStressed(),
                gapBlockedOrFunnel, beltEmpty, beltLength);
        return new BaseInspection(status, null, null, errorKeyForStatus(status));
    }

    /**
     * Pure belt validation rule matching Create 6.0.8 {@code BeltInventory.tick()} semantics:
     * rejects non-horizontal, obstructed/funnelled, stopped/overstressed, non-empty, and open
     * belts before any materials are consumed, directing the player to place a Depot instead.
     */
    public static BaseStatus classifyBeltRejection(
            BeltSlope slope,
            float speed,
            boolean overStressed,
            boolean gapBlockedOrFunnel,
            boolean beltEmpty,
            int beltLength) {
        if (slope != BeltSlope.HORIZONTAL) {
            return BaseStatus.BELT_NOT_HORIZONTAL;
        }
        if (gapBlockedOrFunnel) {
            return BaseStatus.BLOCKED_OR_FUNNEL;
        }
        if (overStressed || !Float.isFinite(speed) || Math.abs(speed) == 0.0F) {
            return BaseStatus.BELT_STOPPED;
        }
        if (!beltEmpty) {
            return BaseStatus.BELT_NOT_EMPTY;
        }
        // Any live conveyor belt moves unlocked outputs away after pressing (unlike a Depot).
        return BaseStatus.BELT_OPEN;
    }

    @Nullable
    public static String errorKeyForStatus(BaseStatus status) {
        return switch (status) {
            case DEPOT_READY -> null;
            case BASIN -> "rsi.create.error.press_basin_not_pressing";
            case CHUNK_UNLOADED -> "rsi.create.error.chunk_unloaded";
            case BLOCKED_OR_FUNNEL -> "rsi.create.error.press_base_blocked";
            case BELT_NOT_HORIZONTAL -> "rsi.create.error.press_belt_not_horizontal";
            case BELT_STOPPED -> "rsi.create.error.press_belt_stopped";
            case BELT_NOT_EMPTY -> "rsi.create.error.press_belt_not_empty";
            case BELT_OPEN -> "rsi.create.error.press_belt_open";
            case MISSING_BASE -> "rsi.create.error.press_missing_depot";
        };
    }

    private static boolean isGapBlockedOrInterfered(Level level, BlockPos basePos, BlockState gapState) {
        if (AbstractFunnelBlock.isFunnel(gapState)) return true;
        Block gapBlock = gapState.getBlock();
        String className = gapBlock.getClass().getName();
        if (className.endsWith("BeltTunnelBlock") || className.endsWith("BrassTunnelBlock")) {
            return true;
        }
        try {
            return BeltProcessingBehaviour.isBlocked(level, basePos);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Binding validator & live RecipeMachineStateRule
    // -------------------------------------------------------------------------

    /**
     * Binding validator for {@code create_press}. Accepts presses over a valid Depot (for pressing)
     * as well as presses over a Basin (so shared {@code MechanicalPressBlock} setups for compacting
     * are not blocked during binding; {@code RecipeMachineStateRule} separates them per recipe).
     * Rejects invalid belts, blocked gaps, and missing bases with actionable prompts.
     */
    @Nullable
    public static Component validatePressBinding(Level level, BlockPos pressPos) {
        BaseInspection inspection = inspectPressBase(level, pressPos);
        if (inspection.isReadyForPressing() || inspection.isBasin()) {
            return null;
        }
        if (inspection.status() == BaseStatus.MISSING_BASE) {
            return Component.translatable("rsi.create.error.press_missing_base");
        }
        return inspection.errorMessage();
    }

    /**
     * Live state rule for {@link PressingRecipe}:
     * matches ONLY when the Mechanical Press sits over a valid pressing {@link DepotBlockEntity},
     * and NEVER matches when a {@link BasinBlockEntity} sits 2 blocks below.
     */
    public static boolean acceptsPressingRecipe(@Nullable BlockEntity be, @Nullable Recipe<?> recipe) {
        if (!(recipe instanceof PressingRecipe)) return true;
        if (!(be instanceof MechanicalPressBlockEntity press) || press.isRemoved()) return false;
        Level level = press.getLevel();
        if (level == null) return false;
        BaseInspection inspection = inspectPressBase(level, press.getBlockPos());
        return inspection.isReadyForPressing();
    }

    // -------------------------------------------------------------------------
    // Native PressingRecipe & SequencedAssembly preemption check
    // -------------------------------------------------------------------------

    /**
     * Mirrors {@code MechanicalPressBlockEntity.getRecipe(ItemStack)}:
     * 1) {@code SequencedAssemblyRecipe.getRecipe(level, stack, PRESSING, PressingRecipe.class)}
     * 2) {@code AllRecipeTypes.PRESSING.find(wrapper, level)}
     */
    public static PressRecipeCheck verifyNativePressingSelection(
            @Nullable Level level, ItemStack input, ResourceLocation targetRecipeId) {
        if (level == null || input == null || input.isEmpty() || targetRecipeId == null) {
            return PressRecipeCheck.NO_MATCH;
        }
        try {
            Optional<PressingRecipe> sequenced = SequencedAssemblyRecipe.getRecipe(
                    level, input, AllRecipeTypes.PRESSING.getType(), PressingRecipe.class);
            if (sequenced.isPresent()) {
                return PressRecipeCheck.PREEMPTED_BY_SEQUENCED_ASSEMBLY;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without bound SequencedAssembly recipe type.
        }

        ItemStackHandler single = new ItemStackHandler(1);
        single.setStackInSlot(0, input.copyWithCount(1));
        RecipeWrapper wrapper = new RecipeWrapper(single);
        try {
            Optional<PressingRecipe> standard = AllRecipeTypes.PRESSING.find(wrapper, level);
            if (standard.isEmpty()) return PressRecipeCheck.NO_MATCH;
            return targetRecipeId.equals(standard.get().getId())
                    ? PressRecipeCheck.MATCHED
                    : PressRecipeCheck.CONFLICT_OTHER_PRESSING;
        } catch (RuntimeException | LinkageError ignored) {
            var manager = level.getRecipeManager();
            if (manager == null) return PressRecipeCheck.NO_MATCH;
            for (Recipe<?> candidate : manager.getRecipes()) {
                if (candidate instanceof PressingRecipe pr && pr.matches(wrapper, level)) {
                    return targetRecipeId.equals(pr.getId())
                            ? PressRecipeCheck.MATCHED
                            : PressRecipeCheck.CONFLICT_OTHER_PRESSING;
                }
            }
            return PressRecipeCheck.NO_MATCH;
        }
    }

    /** Pure selection helper verifying SequencedAssembly priority over standard PressingRecipe. */
    public static PressRecipeCheck evaluateSelectionResult(
            boolean sequencedPreempts,
            @Nullable ResourceLocation matchedPressingId,
            ResourceLocation targetRecipeId) {
        if (sequencedPreempts) return PressRecipeCheck.PREEMPTED_BY_SEQUENCED_ASSEMBLY;
        if (matchedPressingId == null) return PressRecipeCheck.NO_MATCH;
        return targetRecipeId.equals(matchedPressingId)
                ? PressRecipeCheck.MATCHED
                : PressRecipeCheck.CONFLICT_OTHER_PRESSING;
    }

    // -------------------------------------------------------------------------
    // Cycle progress & settlement boundary helpers
    // -------------------------------------------------------------------------

    /**
     * 仅在压头已越过第 120 tick（{@code runningTicks > 120}）或已确认结算后返回 {@code true}。
     * 严禁使用 {@code >= 120}，避免第 120 tick 尚未执行压制前取消时误将未消耗原料当作已结算产物。
     */
    public static boolean hasSettled(int runningTicks, boolean sawSettled) {
        return sawSettled || runningTicks > PRESS_SETTLE_TICK;
    }

    /**
     * 结合原生 {@code PressingBehaviour.finished} 的结算判定：
     * 压头越过第 120 tick、已记录结算或原生 {@code finished == true} 时视为已消耗结算。
     */
    public static boolean hasSettled(int runningTicks, boolean finished, boolean sawSettled) {
        return sawSettled || finished || runningTicks > PRESS_SETTLE_TICK;
    }

    public static MachineCycleProgress computeProgress(
            boolean running, int runningTicks, boolean sawRunning) {
        if (running) {
            int clamped = Math.max(0, Math.min(PressingBehaviour.CYCLE, runningTicks));
            return MachineCycleProgress.of(clamped, PressingBehaviour.CYCLE);
        }
        if (sawRunning) {
            return MachineCycleProgress.of(PressingBehaviour.CYCLE, PressingBehaviour.CYCLE);
        }
        return MachineCycleProgress.UNKNOWN;
    }
}
