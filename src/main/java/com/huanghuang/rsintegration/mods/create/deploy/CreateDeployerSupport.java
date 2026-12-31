package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.behaviour.BeltProcessingBehaviour;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.deployer.ItemApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.funnel.AbstractFunnelBlock;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Chunk-safe, server-safe structure validation, NBT state reading, filter checks,
 * and Create 6.0.8 recipe selection priority rules for {@link DeployerBlockEntity} + {@link DepotBlockEntity}.
 *
 * <p>NEVER invokes {@code DeployerBlockEntity#getHandPose()} or any client-only class,
 * and NEVER force-loads chunks.</p>
 */
public final class CreateDeployerSupport {
    static final String HAND_OCCUPIED = "rsi.create.deploy.error.deployer_hand_occupied";
    /** Total Deployer animation ticks: 1000 expanding + 1000 retracting. */
    public static final int TOTAL_CYCLE_TICKS = 2000;
    public static final int PHASE_TICKS = 1000;

    /**
     * Create 6.0.8 {@code DeployerBlockEntity#getRecipe} priority ranks across the three
     * Deployer-supported non-assembly recipe families:
     * <ol>
     *     <li>{@link SandPaperPolishingRecipe} (checked BEFORE {@code DeployerRecipeSearchEvent} when holding {@link SandPaperItem})</li>
     *     <li>{@link DeployerApplicationRecipe} (event priority 50, registered first; strict {@code >} wins ties)</li>
     *     <li>{@link ManualApplicationRecipe} (event priority 50, registered second)</li>
     * </ol>
     */
    public static final int PRIORITY_SANDPAPER_POLISHING = 300;
    public static final int PRIORITY_DEPLOYING = 50;
    public static final int PRIORITY_ITEM_APPLICATION = 40;

    private CreateDeployerSupport() {}

    /**
     * Snapshot of {@link DeployerBlockEntity}'s protected state/mode/timer/redstone fields
     * read cleanly via {@link DeployerBlockEntity#write(CompoundTag, boolean)}.
     */
    public record DeployerState(String state, String mode, int timer, boolean redstoneLocked) {
        public DeployerState {
            state = state == null ? "" : state;
            mode = mode == null ? "" : mode;
        }

        public boolean isUseMode() {
            return "USE".equals(mode);
        }

        public boolean isPunchMode() {
            return "PUNCH".equals(mode);
        }

        public boolean isWaiting() {
            return "WAITING".equals(state);
        }

        public boolean isExpanding() {
            return "EXPANDING".equals(state);
        }

        public boolean isRetracting() {
            return "RETRACTING".equals(state);
        }

        public boolean isDumping() {
            return "DUMPING".equals(state);
        }

        /** Maps EXPANDING (0..1000) and RETRACTING (1000..2000) to monotonic progress ticks. */
        public long completedCycleTicks() {
            int clamped = Math.max(0, Math.min(PHASE_TICKS, timer));
            if (isExpanding()) {
                return PHASE_TICKS - clamped;
            }
            if (isRetracting()) {
                return PHASE_TICKS + (PHASE_TICKS - clamped);
            }
            return 0L;
        }
    }

    public record StructureCheck(
            boolean valid,
            @Nullable DeployerBlockEntity deployer,
            @Nullable DepotBlockEntity depot,
            @Nullable DepotBehaviour depotBehaviour,
            @Nullable String errorKey) {
        public static StructureCheck ok(
                DeployerBlockEntity deployer, DepotBlockEntity depot, DepotBehaviour depotBehaviour) {
            return new StructureCheck(true, deployer, depot, depotBehaviour, null);
        }

        public static StructureCheck fail(String errorKey) {
            return new StructureCheck(false, null, null, null, errorKey);
        }

        @Nullable
        public Component errorMessage() {
            return errorKey == null ? null : Component.translatable(errorKey);
        }
    }

    public record RecipeInputs(Ingredient base, Ingredient held, boolean keepHeldItem) {}

    // -------------------------------------------------------------------------
    // Structure & binding validation
    // -------------------------------------------------------------------------

    /**
     * Validates that {@code deployerPos} is a downward-facing {@link DeployerBlockEntity}
     * with an unobstructed gap and a {@link DepotBlockEntity} 2 blocks below.
     * Explicitly rejects {@link BeltBlockEntity} with a clear hint to use a Depot.
     */
    public static StructureCheck validateStructure(@Nullable Level level, @Nullable BlockPos deployerPos) {
        if (level == null || deployerPos == null) {
            return StructureCheck.fail("rsi.create.error.structure");
        }
        BlockPos middlePos = deployerPos.below();
        BlockPos basePos = deployerPos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, deployerPos, middlePos, basePos)) {
            return StructureCheck.fail("rsi.create.error.chunk_unloaded");
        }
        BlockEntity rootBe = level.getBlockEntity(deployerPos);
        if (!(rootBe instanceof DeployerBlockEntity deployer) || deployer.isRemoved()) {
            return StructureCheck.fail("rsi.create.error.structure");
        }
        BlockState deployerState = deployer.getBlockState();
        if (!deployerState.hasProperty(DirectionalKineticBlock.FACING)
                || deployerState.getValue(DirectionalKineticBlock.FACING) != Direction.DOWN) {
            return StructureCheck.fail("rsi.create.deploy.error.deployer_facing_down");
        }
        BlockState middleState = level.getBlockState(middlePos);
        if (AbstractFunnelBlock.isFunnel(middleState)) {
            return StructureCheck.fail("rsi.create.deploy.error.depot_funnel");
        }
        if (BeltProcessingBehaviour.isBlocked(level, basePos)) {
            return StructureCheck.fail("rsi.create.deploy.error.deployer_blocked");
        }
        BlockEntity baseBe = level.getBlockEntity(basePos);
        if (baseBe instanceof BeltBlockEntity) {
            return StructureCheck.fail("rsi.create.deploy.error.use_depot_instead_of_belt");
        }
        if (!(baseBe instanceof DepotBlockEntity depot) || depot.isRemoved()) {
            return StructureCheck.fail("rsi.create.deploy.error.deployer_needs_depot");
        }
        DepotBehaviour depotBehaviour = depot.getBehaviour(DepotBehaviour.TYPE);
        if (depotBehaviour == null) {
            return StructureCheck.fail("rsi.create.deploy.error.deployer_needs_depot");
        }
        return StructureCheck.ok(deployer, depot, depotBehaviour);
    }

    /** Binding validator hook for {@code BindingEventHandler.registerBindingValidator}. */
    @Nullable
    public static Component validateForBinding(Level level, BlockPos deployerPos) {
        StructureCheck check = validateStructure(level, deployerPos);
        return check.valid() ? null : check.errorMessage();
    }

    // -------------------------------------------------------------------------
    // Deployer state, handler, overflow & filter inspection
    // -------------------------------------------------------------------------

    public static DeployerState readDeployerState(@Nullable DeployerBlockEntity deployer) {
        if (deployer == null) {
            return new DeployerState("", "", 0, false);
        }
        CompoundTag tag = new CompoundTag();
        deployer.write(tag, false);
        return parseDeployerState(tag);
    }

    static DeployerState parseDeployerState(CompoundTag tag) {
        return new DeployerState(
                tag.getString("State"),
                tag.getString("Mode"),
                tag.getInt("Timer"),
                tag.getBoolean("Powered"));
    }

    @Nullable
    public static DeployerItemHandler itemHandler(@Nullable DeployerBlockEntity deployer) {
        if (deployer == null) return null;
        IItemHandler raw = deployer.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        return raw instanceof DeployerItemHandler handler ? handler : null;
    }

    /**
     * In Create 6.0.8, {@link DeployerItemHandler#getSlots()} returns {@code 1 + overflowItems.size()}.
     * Any value {@code > 1} means {@code overflowItems} is non-empty and will stall {@code tick()}.
     */
    public static boolean hasOverflowItems(@Nullable DeployerBlockEntity deployer) {
        DeployerItemHandler handler = itemHandler(deployer);
        return handler != null && handler.getSlots() > 1;
    }

    public static boolean hasOverflowItems(@Nullable DeployerItemHandler handler) {
        return handler != null && handler.getSlots() > 1;
    }

    /**
     * Checks whether the Deployer's {@link FilteringBehaviour} allows {@code heldStack}.
     * MUST be checked before placing any held item, otherwise {@code DeployerBlockEntity.tick()}
     * in {@code WAITING} immediately ejects it into {@code overflowItems} and stalls the machine.
     */
    public static boolean filterAllowsHeldItem(@Nullable DeployerBlockEntity deployer, ItemStack heldStack) {
        if (heldStack == null || heldStack.isEmpty()) return true;
        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(deployer);
        return filterAllowsHeldItem(filter, heldStack);
    }

    static boolean filterAllowsHeldItem(@Nullable FilteringBehaviour filter, ItemStack heldStack) {
        if (filter == null || heldStack == null || heldStack.isEmpty()) return true;
        ItemStack filterItem = filter.getFilter();
        if (filterItem == null || filterItem.isEmpty()) return true;
        return filter.test(heldStack);
    }

    /**
     * Checks whether a Deployer's filter allows at least one candidate item of {@code heldIngredient}.
     */
    public static boolean filterAllowsAnyCandidate(
            @Nullable DeployerBlockEntity deployer, @Nullable Ingredient heldIngredient) {
        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(deployer);
        if (filter == null) return true;
        ItemStack filterItem = filter.getFilter();
        if (filterItem == null || filterItem.isEmpty()) return true;
        if (heldIngredient == null || heldIngredient.isEmpty()) return false;
        ItemStack[] candidates = CreateDeployToolSemantics.safeItems(heldIngredient);
        if (candidates.length == 0) return true;
        for (ItemStack candidate : candidates) {
            if (!candidate.isEmpty() && filter.test(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluates all hard pre-feed state checks for a Deployer before taking any materials.
     * Returns {@code null} when ready, or a localized error lang key explaining the exact blocker.
     */
    @Nullable
    public static String checkPreFeedBlockReason(
            DeployerBlockEntity deployer,
            DeployerState state,
            @Nullable DeployerItemHandler handler,
            @Nullable ItemStack concreteHeldItem,
            @Nullable Ingredient heldIngredient) {
        if (deployer.getPlayer() == null) {
            return "rsi.create.deploy.error.deployer_not_ready";
        }
        if (!state.isUseMode()) {
            return "rsi.create.deploy.error.deployer_punch_mode";
        }
        if (state.redstoneLocked()) {
            return "rsi.create.deploy.wait.deployer_redstone_locked";
        }
        if (!CreateKineticSupport.isPowered(deployer)) {
            return "rsi.create.error.no_power";
        }
        if (hasOverflowItems(handler)) {
            return "rsi.create.deploy.error.deployer_overflow_not_empty";
        }
        if (concreteHeldItem != null && !concreteHeldItem.isEmpty()) {
            if (!filterAllowsHeldItem(deployer, concreteHeldItem)) {
                return "rsi.create.deploy.error.deployer_filter_mismatch";
            }
        } else if (heldIngredient != null && !filterAllowsAnyCandidate(deployer, heldIngredient)) {
            return "rsi.create.deploy.error.deployer_filter_mismatch";
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Recipe family classification & priority (Create 6.0.8 exact ordering)
    // -------------------------------------------------------------------------

    /**
     * Returns {@code true} iff {@code recipe} is one of the 3 recipe families executable on a
     * physical Create 6.0.8 Deployer + Depot:
     * {@link DeployerApplicationRecipe}, automatable {@link ManualApplicationRecipe},
     * or {@link SandPaperPolishingRecipe}.
     */
    public static boolean isDeployerExecutableRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        return recipe instanceof DeployerApplicationRecipe
                || recipe instanceof ManualApplicationRecipe
                || recipe instanceof SandPaperPolishingRecipe;
    }

    /**
     * Returns Create 6.0.8's native Deployer selection priority for the 3 covered recipe families.
     * Higher number wins: {@code SandPaperPolishing (300) > Deploying (50) > ItemApplication (40)}.
     */
    public static int deployerRecipePriority(@Nullable Recipe<?> recipe) {
        if (recipe instanceof SandPaperPolishingRecipe) return PRIORITY_SANDPAPER_POLISHING;
        if (recipe instanceof DeployerApplicationRecipe) return PRIORITY_DEPLOYING;
        if (recipe instanceof ManualApplicationRecipe) return PRIORITY_ITEM_APPLICATION;
        return 0;
    }

    /**
     * Selects the highest-priority recipe from {@code candidates} matching {@code (base, held)}
     * according to Create 6.0.8's {@code DeployerBlockEntity#getRecipe} order.
     */
    @Nullable
    public static Recipe<?> selectHighestPriorityRecipe(
            List<? extends Recipe<?>> candidates, ItemStack base, ItemStack held) {
        if (candidates == null || candidates.isEmpty() || base.isEmpty() || held.isEmpty()) {
            return null;
        }
        boolean holdingSandpaper = held.getItem() instanceof SandPaperItem;
        Recipe<?> winner = null;
        int bestPriority = -1;
        for (Recipe<?> candidate : candidates) {
            if (!isDeployerExecutableRecipe(candidate)) continue;
            if (candidate instanceof SandPaperPolishingRecipe && !holdingSandpaper) continue;
            RecipeInputs inputs = extractRecipeInputs(candidate);
            if (inputs == null) continue;
            if (!inputs.base().test(base) || !inputs.held().test(held)) continue;
            int priority = deployerRecipePriority(candidate);
            if (priority > bestPriority) {
                bestPriority = priority;
                winner = candidate;
            }
        }
        return winner;
    }

    /**
     * Extracts {@code (base, held, keepHeldItem)} uniformly for {@link DeployerApplicationRecipe},
     * {@link ManualApplicationRecipe}, and {@link SandPaperPolishingRecipe}.
     */
    @Nullable
    public static RecipeInputs extractRecipeInputs(@Nullable Recipe<?> recipe) {
        if (recipe instanceof ItemApplicationRecipe app) {
            Ingredient base = app.getProcessedItem();
            Ingredient held = app.getRequiredHeldItem();
            if (base == null || base.isEmpty() || held == null || held.isEmpty()) {
                return null;
            }
            return new RecipeInputs(base, held, app.shouldKeepHeldItem());
        }
        if (recipe instanceof SandPaperPolishingRecipe polishing) {
            if (polishing.getIngredients().isEmpty()) return null;
            Ingredient base = polishing.getIngredients().get(0);
            Ingredient held = CreateDeployToolSemantics.sandPaperIngredient();
            if (base == null || base.isEmpty() || held.isEmpty()) {
                return null;
            }
            return new RecipeInputs(base, held, false);
        }
        return null;
    }

    /**
     * Live machine state rule for {@link AltarBindingRegistry}:
     * excludes bound Deployers that are facing the wrong way, missing a Depot, in PUNCH mode,
     * or have an incompatible {@link FilteringBehaviour}.
     */
    public static AltarBindingRegistry.RecipeMachineStateRule deployerStateRule() {
        return new AltarBindingRegistry.RecipeMachineStateRule() {
            @Override
            public boolean requiresLiveState(Recipe<?> recipe) {
                return isDeployerExecutableRecipe(recipe);
            }

            @Override
            public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                if (!(be instanceof DeployerBlockEntity deployer)) return true;
                Level level = deployer.getLevel();
                if (level == null) return true;
                StructureCheck check = validateStructure(level, deployer.getBlockPos());
                if (!check.valid()) return false;
                DeployerState state = readDeployerState(deployer);
                if (!state.isUseMode()) return false;
                RecipeInputs inputs = extractRecipeInputs(recipe);
                return inputs == null || filterAllowsAnyCandidate(deployer, inputs.held());
            }
        };
    }

    /** Exact stack identity comparison used for safe held-item snapshots and swaps. */
    public static boolean sameStack(@Nullable ItemStack left, @Nullable ItemStack right) {
        if (left == null || left.isEmpty()) {
            return right == null || right.isEmpty();
        }
        if (right == null || right.isEmpty()) {
            return false;
        }
        return left.getCount() == right.getCount() && ItemStack.isSameItemSameTags(left, right);
    }
}
