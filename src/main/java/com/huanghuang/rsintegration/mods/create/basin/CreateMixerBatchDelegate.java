package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Physical executor for Create 6.0.8 {@link MechanicalMixerBlockEntity} + {@code BasinBlockEntity}.
 *
 * <p>Covers {@code create:mixing}, {@code create:automatic_shapeless}, and
 * {@code create:automatic_brewing} ({@code PotionMixingRecipes.ALL}). Enforces
 * {@code SpeedLevel.MEDIUM} (default {@code >= 30} RPM) and strict Blaze Burner heat rules,
 * pausing stall timeouts during kinetic or heat interruptions and reporting real
 * {@code runningTicks}/{@code processingTicks} progress.</p>
 */
public final class CreateMixerBatchDelegate extends AbstractBasinBatchDelegate {
    private static final int DESCENT_TICKS = 20;
    private static final int ASCENT_TICKS = 20;

    private MechanicalMixerBlockEntity mixer;

    @Override
    protected CreateBasinRecipes.OperatorKind operatorKind() {
        return CreateBasinRecipes.OperatorKind.MIXER;
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return CreateBasinRecipes.isMixerSupportedRecipe(candidate);
    }

    @Override
    protected boolean bindOperator(ServerLevel current, BlockEntity root) {
        if (!(root instanceof MechanicalMixerBlockEntity found)) return false;
        mixer = found;
        return true;
    }

    @Override
    protected boolean isOperatorValid() {
        return mixer != null
                && !mixer.isRemoved()
                && level.getBlockEntity(pos) == mixer;
    }

    @Override
    protected boolean isOperatorRunning() {
        return mixer != null && mixer.running;
    }

    @Override
    protected boolean isKineticPowered() {
        if (mixer == null || mixer.isRemoved()) return false;
        return CreateKineticSupport.isPowered(mixer, true) && mixer.isSpeedRequirementFulfilled();
    }

    @Override
    protected Component kineticUnpoweredMessage() {
        if (CreateKineticSupport.isOverstressed(mixer)) {
            return Component.translatable("rsi.create.mixer.wait.overstressed");
        }
        return Component.translatable(
                "rsi.create.mixer.wait.speed_low",
                Math.round(CreateKineticSupport.mediumSpeedThreshold()));
    }

    @Override
    protected Component missingBasinMessage() {
        return Component.translatable("rsi.create.basin.error.missing_basin");
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (!(be instanceof MechanicalMixerBlockEntity liveMixer) || !liveMixer.running) {
            return MachineCycleProgress.UNKNOWN;
        }
        int duration = (recipe instanceof ProcessingRecipe<?> pr) ? pr.getProcessingDuration() : 0;
        return computeCycleProgress(
                liveMixer.running,
                liveMixer.runningTicks,
                liveMixer.processingTicks,
                Math.abs(liveMixer.getSpeed()),
                duration);
    }

    @Override
    protected void onResetSubclassState() {
        super.onResetSubclassState();
        mixer = null;
    }

    /**
     * Exact mirror of Create 6.0.8 {@code MechanicalMixerBlockEntity.tick()} processing duration formula:
     * {@code clamp(log2((int)(512 / |speed|)) * ceil(modifier * 15) + 1, 1, 512)}.
     */
    static int computeProcessingTicks(float absSpeed, int processingDuration) {
        if (!Float.isFinite(absSpeed) || absSpeed <= 0.0F) return 512;
        float modifier = processingDuration == 0 ? 1.0F : processingDuration / 100.0F;
        int ratio = Math.max(1, (int) (512.0F / absSpeed));
        return Mth.clamp(Mth.log2(ratio) * Mth.ceil(modifier * 15.0F) + 1, 1, 512);
    }

    static MachineCycleProgress computeCycleProgress(
            boolean running, int runningTicks, int processingTicks, float absSpeed, int processingDuration) {
        if (!running) return MachineCycleProgress.UNKNOWN;
        int procTotal = computeProcessingTicks(absSpeed, processingDuration);
        int totalTicks = DESCENT_TICKS + procTotal + ASCENT_TICKS;
        int completed;
        if (runningTicks < DESCENT_TICKS) {
            completed = Math.max(0, runningTicks);
        } else if (runningTicks == DESCENT_TICKS && processingTicks >= 0) {
            completed = DESCENT_TICKS + Math.max(0, procTotal - processingTicks);
        } else {
            completed = procTotal + Math.min(runningTicks, DESCENT_TICKS + ASCENT_TICKS);
        }
        return MachineCycleProgress.of(Mth.clamp(completed, 0, totalTicks), totalTicks);
    }
}
