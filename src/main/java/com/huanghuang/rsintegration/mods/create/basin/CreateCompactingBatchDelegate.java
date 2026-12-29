package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Physical executor for Create 6.0.8 {@link MechanicalPressBlockEntity} operating over a
 * {@code BasinBlockEntity} ({@code create:compacting}, JEI {@code create:packing} and
 * {@code create:automatic_packing}).
 *
 * <p>Requires a {@code BasinBlockEntity} at {@code pos.below(2)} (strictly distinct from
 * single-item Depot pressing) and waits for the full {@link PressingBehaviour#CYCLE}
 * ({@code 240} ticks) to complete before collecting outputs and releasing the basin.</p>
 */
public final class CreateCompactingBatchDelegate extends AbstractBasinBatchDelegate {
    private MechanicalPressBlockEntity press;

    @Override
    protected CreateBasinRecipes.OperatorKind operatorKind() {
        return CreateBasinRecipes.OperatorKind.COMPACTING_PRESS;
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return CreateBasinRecipes.isCompactingSupportedRecipe(candidate);
    }

    @Override
    protected boolean bindOperator(ServerLevel current, BlockEntity root) {
        if (!(root instanceof MechanicalPressBlockEntity found)) return false;
        press = found;
        return true;
    }

    @Override
    protected boolean isOperatorValid() {
        return press != null
                && !press.isRemoved()
                && level.getBlockEntity(pos) == press;
    }

    @Override
    protected boolean isOperatorRunning() {
        if (press == null) return false;
        PressingBehaviour pb = press.getPressingBehaviour();
        return pb != null && pb.running;
    }

    @Override
    protected boolean isKineticPowered() {
        return press != null
                && !press.isRemoved()
                && CreateKineticSupport.isPowered(press, false);
    }

    @Override
    protected Component kineticUnpoweredMessage() {
        if (CreateKineticSupport.isOverstressed(press)) {
            return Component.translatable("rsi.create.compacting.wait.overstressed");
        }
        return Component.translatable("rsi.create.compacting.wait.no_power");
    }

    @Override
    protected Component missingBasinMessage() {
        return Component.translatable("rsi.create.basin.error.press_missing_basin");
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (!(be instanceof MechanicalPressBlockEntity livePress)) {
            return MachineCycleProgress.UNKNOWN;
        }
        PressingBehaviour pb = livePress.getPressingBehaviour();
        if (pb == null || !pb.running || pb.mode != PressingBehaviour.Mode.BASIN) {
            return MachineCycleProgress.UNKNOWN;
        }
        return computeCycleProgress(pb.running, pb.runningTicks);
    }

    @Override
    protected void onResetSubclassState() {
        super.onResetSubclassState();
        press = null;
    }

    static MachineCycleProgress computeCycleProgress(boolean running, int runningTicks) {
        if (!running) return MachineCycleProgress.UNKNOWN;
        return MachineCycleProgress.of(
                Mth.clamp(runningTicks, 0, PressingBehaviour.CYCLE),
                PressingBehaviour.CYCLE);
    }
}
