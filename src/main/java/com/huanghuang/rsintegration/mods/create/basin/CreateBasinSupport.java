package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlock;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Chunk-safe live-world inspection, binding validation, {@link AltarBindingRegistry}
 * machine-state rules, and {@link CraftPrerequisiteChecks} preview checks for
 * Mechanical Mixer + Basin and Mechanical Press (Compacting) + Basin.
 *
 * <p>Strictly uses {@link CreateKineticSupport#isPosLoaded} / {@code loadedBlockEntity};
 * never force-loads chunks.</p>
 */
public final class CreateBasinSupport {
    private static final AtomicBoolean STATE_RULE_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean PREREQ_REGISTERED = new AtomicBoolean(false);

    static final AltarBindingRegistry.RecipeMachineStateRule BASIN_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return CreateBasinRecipes.isMixingRecipe(recipe)
                            || CreateBasinRecipes.isCompactingRecipe(recipe)
                            || CreateBasinRecipes.isStandaloneBasinBaseRecipe(recipe)
                            || CreateBasinRecipes.isAutomaticShapelessRecipe(recipe)
                            || CreateBasinRecipes.isAutomaticPackingRecipe(recipe);
                }

                @Override
                public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                    return acceptsLiveMachineState(be, recipe);
                }
            };

    private CreateBasinSupport() {}

    // -------------------------------------------------------------------------
    // Chunk-safe Basin & operator inspection
    // -------------------------------------------------------------------------

    public static BlockPos basinPosOf(BlockPos operatorPos) {
        return operatorPos.below(2);
    }

    public static BlockPos heatSourcePosOf(BlockPos operatorPos) {
        return operatorPos.below(3);
    }

    @Nullable
    public static BasinBlockEntity loadedBasinBelow(@Nullable Level level, @Nullable BlockPos operatorPos) {
        if (level == null || operatorPos == null) return null;
        return CreateKineticSupport.loadedBlockEntity(level, basinPosOf(operatorPos), BasinBlockEntity.class);
    }

    public static boolean isMixerOverBasin(@Nullable Level level, @Nullable BlockPos pos) {
        return CreateKineticSupport.loadedBlockEntity(level, pos, MechanicalMixerBlockEntity.class) != null
                && loadedBasinBelow(level, pos) != null;
    }

    public static boolean isPressOverBasin(@Nullable Level level, @Nullable BlockPos pos) {
        return CreateKineticSupport.loadedBlockEntity(level, pos, MechanicalPressBlockEntity.class) != null
                && loadedBasinBelow(level, pos) != null;
    }

    /**
     * Checks that the basin has no horizontal side spout ({@code BasinBlock.FACING == Direction.DOWN}).
     * When {@code FACING != DOWN}, Create routes outputs into {@code spoutputBuffer} and ejects them
     * toward downstream belts/containers outside RSI ownership.
     */
    public static boolean hasDownwardFacing(@Nullable BasinBlockEntity basin) {
        if (basin == null || basin.isRemoved()) return false;
        return hasDownwardFacing(basin.getBlockState());
    }

    /** Pure block-state overload for unit tests. */
    public static boolean hasDownwardFacing(@Nullable BlockState state) {
        if (state == null || !(state.getBlock() instanceof BasinBlock)) return false;
        return state.hasProperty(BasinBlock.FACING)
                && state.getValue(BasinBlock.FACING) == Direction.DOWN;
    }

    // -------------------------------------------------------------------------
    // Binding validators (called on manual Alt+RightClick and NearbyBindingService)
    // -------------------------------------------------------------------------

    @Nullable
    public static Component validateMixerBinding(@Nullable Level level, @Nullable BlockPos pos) {
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        if (CreateKineticSupport.loadedBlockEntity(level, pos, MechanicalMixerBlockEntity.class) == null) {
            return Component.translatable("rsi.create.error.structure");
        }
        if (loadedBasinBelow(level, pos) == null) {
            return Component.translatable("rsi.create.basin.error.missing_basin");
        }
        return null;
    }

    /** 校验玩家是否对操作机与工作盆位置均拥有交互权限（封装 {@link CreateMultiMachineLifecycle}）。 */
    public static boolean canPlayerInteractBasinCluster(
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable BlockPos operatorPos) {
        if (operatorPos == null) return false;
        return CreateMultiMachineLifecycle.canPlayerInteractAll(
                player, level, List.of(operatorPos, basinPosOf(operatorPos)));
    }

    @Nullable
    public static Component validateCompactingBinding(@Nullable Level level, @Nullable BlockPos pos) {
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        if (CreateKineticSupport.loadedBlockEntity(level, pos, MechanicalPressBlockEntity.class) == null) {
            return Component.translatable("rsi.create.error.structure");
        }
        if (loadedBasinBelow(level, pos) == null) {
            return Component.translatable("rsi.create.basin.error.press_missing_basin");
        }
        return null;
    }

    /**
     * Dynamic binding matcher allowing {@code create_compacting} to reuse primary
     * {@code create_press} bindings (live {@link #BASIN_STATE_RULE} enforces Basin vs Depot).
     */
    public static boolean matchesCompactingBindingEntry(@Nullable BindingStorage.BindingEntry entry) {
        if (entry == null) return false;
        String key = entry.blockKey();
        return key != null && (key.contains(CreateModIds.ID_COMPACTING) || key.contains(CreateModIds.ID_PRESS));
    }

    // -------------------------------------------------------------------------
    // AltarBindingRegistry live state rule
    // -------------------------------------------------------------------------

    public static void registerStateRules() {
        if (!STATE_RULE_REGISTERED.compareAndSet(false, true)) return;
        AltarBindingRegistry.registerRecipeMachineStateRule(BASIN_STATE_RULE);
    }

    /**
     * Evaluates whether a live block entity can accept a basin recipe:
     * <ul>
     *     <li>Verifies correct operator class ({@link MechanicalMixerBlockEntity} vs
     *     {@link MechanicalPressBlockEntity}) and a loaded {@link BasinBlockEntity} at
     *     {@code pos.below(2)} (automatically separating press-over-basin from press-over-depot).</li>
     *     <li>Verifies heat satisfaction via {@link CreateKineticSupport#satisfiesHeat}
     *     ({@code HEATED >= FADING}, never {@code SMOULDERING}; {@code SUPERHEATED == SEETHING}).</li>
     *     <li>Verifies the basin's {@code FilteringBehaviour} permits the target recipe output.</li>
     * </ul>
     */
    public static boolean acceptsLiveMachineState(@Nullable BlockEntity be, @Nullable Recipe<?> recipe) {
        if (be == null || be.isRemoved() || recipe == null) return false;
        Level level = be.getLevel();
        if (level == null) return false;

        boolean validOperator;
        if (CreateBasinRecipes.isMixingRecipe(recipe)) {
            validOperator = be instanceof MechanicalMixerBlockEntity;
        } else if (CreateBasinRecipes.isCompactingRecipe(recipe)) {
            validOperator = be instanceof MechanicalPressBlockEntity;
        } else if (CreateBasinRecipes.isStandaloneBasinBaseRecipe(recipe)) {
            validOperator = be instanceof MechanicalMixerBlockEntity
                    || be instanceof MechanicalPressBlockEntity;
        } else if (CreateBasinRecipes.isAutomaticShapelessRecipe(recipe)) {
            if (!(be instanceof MechanicalMixerBlockEntity)) {
                // Never interfere with non-mixer machines (e.g. Mechanical Crafter) executing crafting recipes.
                return !(be instanceof MechanicalPressBlockEntity);
            }
            validOperator = true;
        } else if (CreateBasinRecipes.isAutomaticPackingRecipe(recipe)) {
            if (!(be instanceof MechanicalPressBlockEntity)) {
                // Never interfere with non-press machines (e.g. Mechanical Crafter) executing square crafting recipes.
                return !(be instanceof MechanicalMixerBlockEntity);
            }
            validOperator = true;
        } else {
            return true;
        }
        if (!validOperator) return false;

        BlockPos operatorPos = be.getBlockPos();
        BasinBlockEntity basin = loadedBasinBelow(level, operatorPos);
        if (basin == null) return false;

        HeatCondition requiredHeat = CreateBasinRecipes.requiredHeat(recipe);
        if (requiredHeat != HeatCondition.NONE) {
            BlazeBurnerBlock.HeatLevel actualHeat =
                    CreateKineticSupport.heatLevelBelow(level, basin.getBlockPos());
            if (!CreateKineticSupport.satisfiesHeat(requiredHeat, actualHeat)) {
                return false;
            }
        }
        return CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess());
    }

    // -------------------------------------------------------------------------
    // CraftPrerequisiteChecks preview inspection
    // -------------------------------------------------------------------------

    public static void registerPrerequisiteChecks() {
        if (!PREREQ_REGISTERED.compareAndSet(false, true)) return;
        CraftPrerequisiteChecks.SERVER.registerPreview(
                CreateBasinSupport::inspectPreview,
                true,
                CreateModIds.ID_MIXER,
                CreateModIds.ID_COMPACTING);
    }

    public static CraftPrerequisiteChecks.Preview inspectPreview(
            CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        if (binding == null || binding.recipe() == null) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        Recipe<?> recipe = binding.recipe();
        HeatCondition requiredHeat = CreateBasinRecipes.requiredHeat(recipe);

        // Always surface heat requirement advisories in preview (including intermediate nodes like brass ingot).
        if (requiredHeat == HeatCondition.HEATED) {
            warnings.add(Component.translatable("rsi.create.basin.warn.heat_required"));
        } else if (requiredHeat == HeatCondition.SUPERHEATED) {
            warnings.add(Component.translatable("rsi.create.basin.warn.superheat_required"));
        }

        if (binding.player() == null || binding.position() == null) {
            return CraftPrerequisiteChecks.Preview.of(warnings, false);
        }
        MinecraftServer server = binding.player().getServer() != null
                ? binding.player().getServer()
                : binding.player().server;
        ServerLevel level = ServerLevelLookup.resolveLevel(
                server, binding.dimension(), binding.player());
        BlockPos pos = binding.position();
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return CraftPrerequisiteChecks.Preview.of(warnings, false);
        }

        BlockEntity operator = level.getBlockEntity(pos);
        boolean isMixer = operator instanceof MechanicalMixerBlockEntity;
        boolean isPress = operator instanceof MechanicalPressBlockEntity;
        if (!isMixer && !isPress) {
            return CraftPrerequisiteChecks.Preview.of(warnings, false);
        }

        if (!CreateMultiMachineLifecycle.canPlayerInteract(binding.player(), level, pos)) {
            warnings.add(Component.translatable("rsi.create.error.structure"));
            return CraftPrerequisiteChecks.Preview.of(warnings, true);
        }

        BasinBlockEntity basin = loadedBasinBelow(level, pos);
        if (basin == null) {
            warnings.add(Component.translatable(isMixer
                    ? "rsi.create.basin.error.missing_basin"
                    : "rsi.create.basin.error.press_missing_basin"));
            return CraftPrerequisiteChecks.Preview.of(warnings, true);
        }

        if (!CreateMultiMachineLifecycle.canPlayerInteract(binding.player(), level, basin.getBlockPos())) {
            warnings.add(Component.translatable("rsi.create.error.structure"));
            blocked = true;
        }

        if (!hasDownwardFacing(basin)) {
            warnings.add(Component.translatable("rsi.create.basin.error.side_spout"));
            blocked = true;
        }
        if (!basin.canContinueProcessing()) {
            warnings.add(Component.translatable("rsi.create.basin.error.spoutput_blocked"));
            blocked = true;
        }
        if (!CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())) {
            warnings.add(Component.translatable("rsi.create.basin.error.filter_mismatch"));
            blocked = true;
        }

        if (requiredHeat != HeatCondition.NONE) {
            BlazeBurnerBlock.HeatLevel actualHeat =
                    CreateKineticSupport.heatLevelBelow(level, basin.getBlockPos());
            if (!CreateKineticSupport.satisfiesHeat(requiredHeat, actualHeat)) {
                warnings.add(Component.translatable(requiredHeat == HeatCondition.SUPERHEATED
                        ? "rsi.create.basin.warn.superheat_insufficient"
                        : "rsi.create.basin.warn.heat_insufficient"));
            }
        }

        if (isMixer) {
            MechanicalMixerBlockEntity mixer = (MechanicalMixerBlockEntity) operator;
            if (!CreateKineticSupport.isPowered(mixer, true)) {
                warnings.add(Component.translatable(
                        "rsi.create.mixer.warn.speed_low",
                        Math.round(CreateKineticSupport.mediumSpeedThreshold())));
            }
        } else {
            MechanicalPressBlockEntity press = (MechanicalPressBlockEntity) operator;
            if (!CreateKineticSupport.isPowered(press, false)) {
                warnings.add(Component.translatable("rsi.create.compacting.warn.no_power"));
            }
        }

        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    /** Pure preview helper for unit tests without constructing a live {@code ServerLevel}. */
    static CraftPrerequisiteChecks.Preview evaluatePreviewState(
            HeatCondition requiredHeat,
            BlazeBurnerBlock.HeatLevel actualHeat,
            boolean hasBasin,
            boolean isMixer,
            boolean downwardFacing,
            boolean canContinueProcessing,
            boolean filterAllows,
            boolean kineticPowered) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        if (requiredHeat == HeatCondition.HEATED) {
            warnings.add(Component.translatable("rsi.create.basin.warn.heat_required"));
        } else if (requiredHeat == HeatCondition.SUPERHEATED) {
            warnings.add(Component.translatable("rsi.create.basin.warn.superheat_required"));
        }

        if (!hasBasin) {
            warnings.add(Component.translatable(isMixer
                    ? "rsi.create.basin.error.missing_basin"
                    : "rsi.create.basin.error.press_missing_basin"));
            return CraftPrerequisiteChecks.Preview.of(warnings, true);
        }
        if (!downwardFacing) {
            warnings.add(Component.translatable("rsi.create.basin.error.side_spout"));
            blocked = true;
        }
        if (!canContinueProcessing) {
            warnings.add(Component.translatable("rsi.create.basin.error.spoutput_blocked"));
            blocked = true;
        }
        if (!filterAllows) {
            warnings.add(Component.translatable("rsi.create.basin.error.filter_mismatch"));
            blocked = true;
        }
        if (requiredHeat != HeatCondition.NONE
                && !CreateKineticSupport.satisfiesHeat(requiredHeat, actualHeat)) {
            warnings.add(Component.translatable(requiredHeat == HeatCondition.SUPERHEATED
                    ? "rsi.create.basin.warn.superheat_insufficient"
                    : "rsi.create.basin.warn.heat_insufficient"));
        }
        if (!kineticPowered) {
            warnings.add(isMixer
                    ? Component.translatable("rsi.create.mixer.warn.speed_low",
                            Math.round(CreateKineticSupport.mediumSpeedThreshold()))
                    : Component.translatable("rsi.create.compacting.warn.no_power"));
        }
        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }
}
