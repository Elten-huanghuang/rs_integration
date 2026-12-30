package com.huanghuang.rsintegration.mods.create.common;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlock;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.infrastructure.config.AllConfigs;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Chunk-safe Create 6.0.8 kinetic, heat, filter, and {@code CRecipes} config utilities.
 *
 * <p>Never force-loads chunks (strictly uses {@link Level#isLoaded(BlockPos)}).
 * Every {@code AllConfigs.server()} read falls back to Create 6.0.8's compiled defaults
 * when the server config is not yet loaded.</p>
 */
public final class CreateKineticSupport {
    /** Create 6.0.8 {@code CKinetics.mediumSpeed} default (30 RPM). */
    public static final float DEFAULT_MEDIUM_SPEED = 30.0F;

    private CreateKineticSupport() {}

    // -------------------------------------------------------------------------
    // Chunk-safe world/block-entity inspection
    // -------------------------------------------------------------------------

    public static boolean isPosLoaded(@Nullable Level level, @Nullable BlockPos pos) {
        return level != null && pos != null && level.isLoaded(pos);
    }

    public static boolean arePositionsLoaded(@Nullable Level level, BlockPos... positions) {
        if (level == null) return false;
        for (BlockPos pos : positions) {
            if (!isPosLoaded(level, pos)) return false;
        }
        return true;
    }

    @Nullable
    public static BlockEntity loadedBlockEntity(@Nullable Level level, @Nullable BlockPos pos) {
        return isPosLoaded(level, pos) ? level.getBlockEntity(pos) : null;
    }

    @Nullable
    public static <T extends BlockEntity> T loadedBlockEntity(
            @Nullable Level level, @Nullable BlockPos pos, Class<T> type) {
        BlockEntity be = loadedBlockEntity(level, pos);
        return type.isInstance(be) ? type.cast(be) : null;
    }

    // -------------------------------------------------------------------------
    // Kinetic RPM & overstress rules
    // -------------------------------------------------------------------------

    public static float mediumSpeedThreshold() {
        try {
            return AllConfigs.server().kinetics.mediumSpeed.get().floatValue();
        } catch (RuntimeException | LinkageError ignored) {
            return DEFAULT_MEDIUM_SPEED;
        }
    }

    public static boolean isOverstressed(@Nullable KineticBlockEntity be) {
        return be == null || be.isOverStressed();
    }

    public static float absSpeed(@Nullable KineticBlockEntity be) {
        return be == null ? 0.0F : Math.abs(be.getSpeed());
    }

    /**
     * Checks whether a Create kinetic machine has sufficient RPM and is not overstressed.
     * In Create 6.0.8, ONLY {@link MechanicalMixerBlock} requires {@code SpeedLevel.MEDIUM}
     * (default {@code >= 30} RPM); all other covered kinetic machines require any non-zero speed.
     */
    public static boolean isPowered(@Nullable KineticBlockEntity be) {
        if (be == null || be.isRemoved()) return false;
        boolean requiresMedium = be.getBlockState().getBlock() instanceof MechanicalMixerBlock;
        return isSpeedSufficient(be.getSpeed(), be.isOverStressed(), requiresMedium);
    }

    public static boolean isPowered(@Nullable KineticBlockEntity be, boolean requiresMediumSpeed) {
        if (be == null || be.isRemoved()) return false;
        return isSpeedSufficient(be.getSpeed(), be.isOverStressed(), requiresMediumSpeed);
    }

    /** Pure logic helper for unit tests and delegates. */
    public static boolean isSpeedSufficient(float speed, boolean overStressed, boolean requiresMediumSpeed) {
        if (overStressed || !Float.isFinite(speed)) return false;
        float abs = Math.abs(speed);
        return requiresMediumSpeed ? abs >= mediumSpeedThreshold() : abs > 0.0F;
    }

    // -------------------------------------------------------------------------
    // Basin heat condition checks (HEATED >= FADING, NOT SMOULDERING; SUPERHEATED == SEETHING)
    // -------------------------------------------------------------------------

    public static BlazeBurnerBlock.HeatLevel heatLevelOf(@Nullable BlockState state) {
        return state == null ? BlazeBurnerBlock.HeatLevel.NONE : BasinBlockEntity.getHeatLevelOf(state);
    }

    public static BlazeBurnerBlock.HeatLevel heatLevelBelow(@Nullable Level level, @Nullable BlockPos basinPos) {
        if (basinPos == null) return BlazeBurnerBlock.HeatLevel.NONE;
        BlockPos below = basinPos.below();
        if (!isPosLoaded(level, below)) return BlazeBurnerBlock.HeatLevel.NONE;
        return heatLevelOf(level.getBlockState(below));
    }

    public static boolean satisfiesHeat(
            @Nullable HeatCondition required, @Nullable BlazeBurnerBlock.HeatLevel actual) {
        if (required == null || required == HeatCondition.NONE) return true;
        if (actual == null) return false;
        return required.testBlazeBurner(actual);
    }

    public static boolean satisfiesHeat(
            @Nullable Level level, @Nullable BlockPos basinPos, @Nullable HeatCondition required) {
        if (required == null || required == HeatCondition.NONE) return true;
        return satisfiesHeat(required, heatLevelBelow(level, basinPos));
    }

    // -------------------------------------------------------------------------
    // Safe FilteringBehaviour read helpers
    // -------------------------------------------------------------------------

    @Nullable
    public static FilteringBehaviour filteringBehaviour(@Nullable BlockEntity be) {
        if (be instanceof SmartBlockEntity smart) {
            return smart.getBehaviour(FilteringBehaviour.TYPE);
        }
        return null;
    }

    public static boolean filterAllowsItem(@Nullable BlockEntity be, ItemStack stack) {
        FilteringBehaviour filter = filteringBehaviour(be);
        if (filter == null || !filter.isActive()) return true;
        ItemStack configured = filter.getFilter();
        if (configured != null && configured.isEmpty()) return true;
        return filter.test(stack);
    }

    public static boolean filterAllowsFluid(@Nullable BlockEntity be, FluidStack fluid) {
        FilteringBehaviour filter = filteringBehaviour(be);
        if (filter == null || !filter.isActive()) return true;
        ItemStack configured = filter.getFilter();
        if (configured != null && configured.isEmpty()) return true;
        return filter.test(fluid);
    }

    public static ItemStack filterStack(@Nullable BlockEntity be) {
        FilteringBehaviour filter = filteringBehaviour(be);
        ItemStack configured = filter == null ? null : filter.getFilter();
        return configured == null ? ItemStack.EMPTY : configured;
    }

    // -------------------------------------------------------------------------
    // Safe CRecipes config readers (verified Create 6.0.8 defaults)
    // -------------------------------------------------------------------------

    public static boolean bulkPressing() {
        return readBool(() -> AllConfigs.server().recipes.bulkPressing.get(), false);
    }

    public static boolean bulkCutting() {
        return readBool(() -> AllConfigs.server().recipes.bulkCutting.get(), false);
    }

    public static boolean allowBrewingInMixer() {
        return readBool(() -> AllConfigs.server().recipes.allowBrewingInMixer.get(), true);
    }

    public static boolean allowShapelessInMixer() {
        return readBool(() -> AllConfigs.server().recipes.allowShapelessInMixer.get(), true);
    }

    public static boolean allowShapedSquareInPress() {
        return readBool(() -> AllConfigs.server().recipes.allowShapedSquareInPress.get(), true);
    }

    public static boolean allowRegularCraftingInCrafter() {
        return readBool(() -> AllConfigs.server().recipes.allowRegularCraftingInCrafter.get(), true);
    }

    public static int maxFireworkIngredientsInCrafter() {
        return readInt(() -> AllConfigs.server().recipes.maxFireworkIngredientsInCrafter.get(), 9);
    }

    public static boolean allowStonecuttingOnSaw() {
        return readBool(() -> AllConfigs.server().recipes.allowStonecuttingOnSaw.get(), true);
    }

    public static boolean allowCastingBySpout() {
        return readBool(() -> AllConfigs.server().recipes.allowCastingBySpout.get(), true);
    }

    public static boolean displayLogStrippingRecipes() {
        return readBool(() -> AllConfigs.server().recipes.displayLogStrippingRecipes.get(), true);
    }

    private static boolean readBool(Supplier<Boolean> reader, boolean fallback) {
        try {
            Boolean value = reader.get();
            return value != null ? value : fallback;
        } catch (RuntimeException | LinkageError ignored) {
            return fallback;
        }
    }

    private static int readInt(IntSupplier reader, int fallback) {
        try {
            return reader.getAsInt();
        } catch (RuntimeException | LinkageError ignored) {
            return fallback;
        }
    }
}
