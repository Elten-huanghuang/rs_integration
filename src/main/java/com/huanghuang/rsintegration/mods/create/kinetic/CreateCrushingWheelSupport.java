package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.crusher.AbstractCrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelBlockEntity;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Shared structure, binding, selection-priority, and progress helpers for Create 6.0.8
 * Crushing Wheels ({@link CrushingWheelBlockEntity} + {@link CrushingWheelControllerBlockEntity}).
 */
public final class CreateCrushingWheelSupport {
    public static final String BYPASS_NBT_KEY = "BypassCrushingWheel";

    public record WheelPair(
            BlockPos firstPos,
            CrushingWheelBlockEntity firstWheel,
            BlockPos secondPos,
            CrushingWheelBlockEntity secondWheel,
            Direction.Axis wheelAxis) {
        public List<BlockPos> positions() {
            return List.of(firstPos, secondPos);
        }

        public boolean areOppositelySpinningAndPowered() {
            return areWheelsOppositelyPowered(
                    firstWheel.getSpeed(), firstWheel.isOverStressed(),
                    secondWheel.getSpeed(), secondWheel.isOverStressed());
        }
    }

    public enum SelectionStatus {
        MATCHED,
        NO_MATCH,
        SHADOWED_BY_OTHER_RECIPE
    }

    public record SelectionCheck(SelectionStatus status, @Nullable ResourceLocation actualRecipeId) {
        public boolean matched() {
            return status == SelectionStatus.MATCHED;
        }
    }

    private static final RecipeAliasHooks.AliasSupport MILLING_FALLBACK_ALIAS =
            new RecipeAliasHooks.AliasSupport() {
                @Override
                public String aliasModTypeId() {
                    return CreateModIds.ID_CRUSHING_WHEEL;
                }

                @Override
                public boolean isCompatibleRecipe(@Nullable Recipe<?> recipe) {
                    return recipe instanceof MillingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
                }

                @Override
                public boolean isRequestedAlias(
                        ServerPlayer player, Recipe<?> recipe,
                        @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
                    return isRequestedCrushingFallback(player, recipe, dimension, position);
                }

                @Override
                public ItemStack convertResult(ItemStack original) {
                    return original == null ? ItemStack.EMPTY : original.copy();
                }

                @Override
                @Nullable
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable ModType type, @Nullable List<IngredientSpec> specs,
                        Recipe<?> recipe, RegistryAccess access) {
                    return specs;
                }

                @Override
                @Nullable
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable List<IngredientSpec> specs, Recipe<?> recipe, RegistryAccess access) {
                    return specs;
                }
            };

    private CreateCrushingWheelSupport() {}

    public static void registerMillingFallbackAlias() {
        RecipeAliasHooks.register(MILLING_FALLBACK_ALIAS);
    }

    static boolean isRequestedCrushingFallback(
            @Nullable ServerPlayer player, @Nullable Recipe<?> recipe,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
        if (player == null || dimension == null || position == null
                || !MILLING_FALLBACK_ALIAS.isCompatibleRecipe(recipe)) {
            return false;
        }
        ModType crushingType = ModType.findById(CreateModIds.ID_CRUSHING_WHEEL);
        if (crushingType == null) return false;
        boolean boundAtPos = AltarBindingRegistry.getBoundMachinesForType(player, crushingType)
                .stream().anyMatch(m -> dimension.equals(m.dim()) && position.equals(m.pos()));
        if (boundAtPos) return true;
        var server = player.getServer();
        if (server == null) return false;
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (!CreateKineticSupport.isPosLoaded(level, position)) return false;
        BlockEntity be = level.getBlockEntity(position);
        return be instanceof CrushingWheelControllerBlockEntity || be instanceof CrushingWheelBlockEntity;
    }

    // -------------------------------------------------------------------------
    // Root position normalization & binding validation (chunk-safe)
    // -------------------------------------------------------------------------

    /**
     * Normalizes a clicked {@link CrushingWheelBlock} or {@link CrushingWheelControllerBlock}
     * to its canonical {@link CrushingWheelControllerBlockEntity} position.
     * Returns {@code null} for unrelated blocks (so other root-pos hooks can run).
     */
    @Nullable
    public static BlockPos resolveCanonicalControllerPos(
            Level level, BlockPos pos, Block block, String className) {
        if (block instanceof CrushingWheelControllerBlock) {
            return pos.immutable();
        }
        if (!(block instanceof CrushingWheelBlock)) {
            return null;
        }
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return pos.immutable();
        }
        List<BlockPos> validControllers = findAdjacentControllers(level, pos, true);
        if (validControllers.size() == 1) {
            return validControllers.get(0).immutable();
        }
        // Ambiguous (>1) or missing (0): keep clicked wheel pos so validator emits an exact error.
        return pos.immutable();
    }

    /**
     * Validates a crushing wheel / controller binding target.
     * Checks paired wheels on the same axis, {@code VALID == true}, and opposite rotation.
     */
    @Nullable
    public static Component validateBindingTarget(Level level, BlockPos rootPos) {
        if (!CreateKineticSupport.isPosLoaded(level, rootPos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        BlockState state = level.getBlockState(rootPos);
        if (state.getBlock() instanceof CrushingWheelBlock) {
            List<BlockPos> validControllers = findAdjacentControllers(level, rootPos, true);
            if (validControllers.size() > 1) {
                return Component.translatable("rsi.create.error.crushing_ambiguous_wheel");
            }
            return Component.translatable("rsi.create.error.crushing_invalid_pair");
        }
        if (!(state.getBlock() instanceof CrushingWheelControllerBlock)
                || !(level.getBlockEntity(rootPos) instanceof CrushingWheelControllerBlockEntity controller)) {
            return Component.translatable("rsi.create.error.crushing_invalid_pair");
        }
        if (!isControllerValidAndPowered(level, rootPos, state, controller)) {
            return Component.translatable("rsi.create.error.crushing_invalid_pair");
        }
        return null;
    }

    public static List<BlockPos> findAdjacentControllers(Level level, BlockPos wheelPos, boolean validOnly) {
        if (!CreateKineticSupport.isPosLoaded(level, wheelPos)) return List.of();
        BlockState wheelState = level.getBlockState(wheelPos);
        if (!(wheelState.getBlock() instanceof CrushingWheelBlock)) return List.of();
        Direction.Axis wheelAxis = wheelState.getValue(CrushingWheelBlock.AXIS);

        List<BlockPos> found = new ArrayList<>();
        for (Direction dir : Direction.values()) {
            if (dir.getAxis() == wheelAxis) continue;
            BlockPos candidatePos = wheelPos.relative(dir);
            if (!CreateKineticSupport.isPosLoaded(level, candidatePos)) continue;
            BlockState candidateState = level.getBlockState(candidatePos);
            if (!(candidateState.getBlock() instanceof CrushingWheelControllerBlock)) continue;
            if (!(level.getBlockEntity(candidatePos) instanceof CrushingWheelControllerBlockEntity ctrl)) continue;
            if (!validOnly || isControllerValidAndPowered(level, candidatePos, candidateState, ctrl)) {
                found.add(candidatePos.immutable());
            }
        }
        return found;
    }

    /**
     * Finds the pair of {@link CrushingWheelBlockEntity} blocks flanking a controller on opposite
     * sides with matching {@link CrushingWheelBlock#AXIS}.
     */
    @Nullable
    public static WheelPair findPairedWheels(@Nullable Level level, @Nullable BlockPos controllerPos) {
        if (!CreateKineticSupport.isPosLoaded(level, controllerPos)) return null;
        BlockState controllerState = level.getBlockState(controllerPos);
        if (!(controllerState.getBlock() instanceof CrushingWheelControllerBlock)) return null;

        Direction.Axis[] pairAxes = {Direction.Axis.X, Direction.Axis.Y, Direction.Axis.Z};
        for (Direction.Axis offsetAxis : pairAxes) {
            Direction positive = Direction.fromAxisAndDirection(offsetAxis, Direction.AxisDirection.POSITIVE);
            Direction negative = positive.getOpposite();
            BlockPos posA = controllerPos.relative(positive);
            BlockPos posB = controllerPos.relative(negative);
            if (!CreateKineticSupport.isPosLoaded(level, posA)
                    || !CreateKineticSupport.isPosLoaded(level, posB)) {
                continue;
            }
            BlockState stateA = level.getBlockState(posA);
            BlockState stateB = level.getBlockState(posB);
            if (!(stateA.getBlock() instanceof CrushingWheelBlock)
                    || !(stateB.getBlock() instanceof CrushingWheelBlock)) {
                continue;
            }
            Direction.Axis axisA = stateA.getValue(CrushingWheelBlock.AXIS);
            Direction.Axis axisB = stateB.getValue(CrushingWheelBlock.AXIS);
            // Wheels sit perpendicular to their shared rotation axis.
            if (axisA != axisB || axisA == offsetAxis) continue;

            CrushingWheelBlockEntity wheelA = CreateKineticSupport.loadedBlockEntity(
                    level, posA, CrushingWheelBlockEntity.class);
            CrushingWheelBlockEntity wheelB = CreateKineticSupport.loadedBlockEntity(
                    level, posB, CrushingWheelBlockEntity.class);
            if (wheelA != null && wheelB != null && !wheelA.isRemoved() && !wheelB.isRemoved()) {
                return new WheelPair(posA.immutable(), wheelA, posB.immutable(), wheelB, axisA);
            }
        }
        return null;
    }

    public static boolean isControllerValidAndPowered(
            Level level, BlockPos ctrlPos, BlockState ctrlState,
            CrushingWheelControllerBlockEntity controller) {
        if (controller == null || controller.isRemoved()) return false;
        if (!(ctrlState.getBlock() instanceof CrushingWheelControllerBlock)) return false;
        if (!Boolean.TRUE.equals(ctrlState.getValue(CrushingWheelControllerBlock.VALID))) return false;
        if (!Float.isFinite(controller.crushingspeed) || controller.crushingspeed <= 0.0F) return false;
        WheelPair pair = findPairedWheels(level, ctrlPos);
        return pair != null && pair.areOppositelySpinningAndPowered();
    }

    /** Pure logic helper verifying paired wheel RPMs are finite, non-zero, un-overstressed, and opposite. */
    public static boolean areWheelsOppositelyPowered(
            float speedA, boolean overStressedA, float speedB, boolean overStressedB) {
        if (overStressedA || overStressedB) return false;
        if (!Float.isFinite(speedA) || !Float.isFinite(speedB)) return false;
        if (speedA == 0.0F || speedB == 0.0F) return false;
        return (speedA > 0.0F) != (speedB > 0.0F);
    }

    /** 调度时还不知道会选中哪个候选物，所有候选都要能安全地整批投入。 */
    static int batchCapacity(ProcessingInventory inventory, AbstractCrushingRecipe recipe,
                             List<IngredientSpec> required) {
        if (inventory == null || required.size() != 1 || recipe.getIngredients().size() != 1
                || !recipe.getFluidIngredients().isEmpty() || !recipe.getFluidResults().isEmpty()
                || (recipe.getClass() != CrushingRecipe.class && recipe.getClass() != MillingRecipe.class)) {
            return 1;
        }
        IngredientSpec spec = required.get(0);
        if (spec.count() != 1 || spec.role() != DemandRole.CONSUMED
                || !IngredientMatcher.hasCompleteItemList(spec.ingredient())) return 1;
        ItemStack[] candidates = spec.ingredient().getItems();
        if (candidates.length == 0) return 1;
        int limit = Math.min(64, inventory.getSlotLimit(0));
        for (ItemStack candidate : candidates) {
            // Create 每次 applyRecipe 只取一次容器返还，合并会吞掉其余容器。
            if (candidate == null || candidate.isEmpty() || candidate.hasCraftingRemainingItem()) return 1;
            limit = Math.min(limit, candidate.getMaxStackSize());
        }
        List<ProcessingOutput> outputs = recipe.getRollableResults();
        if (limit <= 1 || outputs == null || outputs.isEmpty()) return 1;
        for (ProcessingOutput output : outputs) {
            if (output == null || output.getClass() != ProcessingOutput.class
                    || output.getStack() == null || output.getStack().isEmpty()
                    || output.getStack().getMaxStackSize() <= 0
                    || !(output.getChance() > 0 && output.getChance() <= 1)) return 1;
        }
        // 槽 0 为输入。每项概率产物都按全掉落预留，重复项分开计，避免超槽被原生机器丢弃。
        int low = 1;
        while (low < limit) {
            int batch = (low + limit + 1) / 2;
            long free = inventory.getSlots() - 1L;
            for (ProcessingOutput output : outputs) {
                ItemStack stack = output.getStack();
                free -= 1L + ((long) batch * stack.getCount() - 1L) / stack.getMaxStackSize();
                if (free < 0) break;
            }
            if (free >= 0) low = batch;
            else limit = batch - 1;
        }
        return low;
    }

    // -------------------------------------------------------------------------
    // Native Create 6.0.8 recipe selection priority: CRUSHING -> MILLING
    // -------------------------------------------------------------------------

    /**
     * Exact Create 6.0.8 {@code CrushingWheelControllerBlockEntity.findRecipe()} priority:
     * {@code AllRecipeTypes.CRUSHING} first, falling back to {@code AllRecipeTypes.MILLING}.
     */
    public static Optional<ProcessingRecipe<RecipeWrapper>> resolveNativeRecipe(
            @Nullable Level level, ItemStack input) {
        if (level == null || input == null || input.isEmpty()) return Optional.empty();
        ItemStackHandler single = new ItemStackHandler(1);
        single.setStackInSlot(0, input.copy());
        RecipeWrapper wrapper = new RecipeWrapper(single);
        try {
            Optional<ProcessingRecipe<RecipeWrapper>> crushing = AllRecipeTypes.CRUSHING.find(wrapper, level);
            if (crushing.isPresent()) return crushing;
            return AllRecipeTypes.MILLING.find(wrapper, level);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without bound Create RegistryObjects: apply exact CRUSHING -> MILLING order.
            var manager = level.getRecipeManager();
            if (manager == null) return Optional.empty();
            ProcessingRecipe<RecipeWrapper> millingFallback = null;
            for (Recipe<?> candidate : manager.getRecipes()) {
                if (candidate instanceof CrushingRecipe cr && cr.matches(wrapper, level)) {
                    return Optional.of(cr);
                }
                if (millingFallback == null
                        && candidate instanceof MillingRecipe mr && mr.matches(wrapper, level)) {
                    millingFallback = mr;
                }
            }
            return Optional.ofNullable(millingFallback);
        }
    }

    /**
     * Pure selection-priority helper (for unit tests and headless verification):
     * prefers the first matching {@link CrushingRecipe}, falling back to the first matching
     * {@link MillingRecipe}.
     */
    public static Optional<AbstractCrushingRecipe> resolvePriority(
            List<CrushingRecipe> crushingCandidates,
            List<MillingRecipe> millingCandidates,
            ItemStack input,
            @Nullable Level level) {
        if (input == null || input.isEmpty()) return Optional.empty();
        ItemStackHandler single = new ItemStackHandler(1);
        single.setStackInSlot(0, input.copyWithCount(1));
        RecipeWrapper wrapper = new RecipeWrapper(single);
        if (crushingCandidates != null) {
            for (CrushingRecipe recipe : crushingCandidates) {
                if (recipe != null && recipe.matches(wrapper, level)) return Optional.of(recipe);
            }
        }
        if (millingCandidates != null) {
            for (MillingRecipe recipe : millingCandidates) {
                if (recipe != null && recipe.matches(wrapper, level)) return Optional.of(recipe);
            }
        }
        return Optional.empty();
    }

    public static SelectionCheck verifyTargetSelection(
            Optional<? extends Recipe<?>> nativeMatch, ResourceLocation targetRecipeId) {
        if (nativeMatch.isEmpty()) {
            return new SelectionCheck(SelectionStatus.NO_MATCH, null);
        }
        ResourceLocation actualId = nativeMatch.get().getId();
        if (targetRecipeId.equals(actualId)) {
            return new SelectionCheck(SelectionStatus.MATCHED, actualId);
        }
        return new SelectionCheck(SelectionStatus.SHADOWED_BY_OTHER_RECIPE, actualId);
    }

    /**
     * 判断一条 {@link MillingRecipe} 的全部示例输入在粉碎轮原生 {@code CRUSHING -> MILLING}
     * 优先级下是否均被另一条配方（典型如同名 {@code CrushingRecipe}）遮蔽。
     * 未被遮蔽的磨粉配方（如 {@code create:milling/cobblestone}、{@code create:milling/wheat}）
     * 返回 {@code false}，允许在 AUTO 模式下自动回退路由至已绑定的粉碎轮。
     */
    public static boolean isMillingShadowedByCrushing(
            @Nullable Level level, @Nullable MillingRecipe recipe) {
        if (level == null || recipe == null || recipe.getIngredients().isEmpty()) {
            return false;
        }
        ItemStack[] samples = recipe.getIngredients().get(0).getItems();
        if (samples.length == 0) return false;
        ResourceLocation targetId = recipe.getId();
        boolean checkedAny = false;
        for (ItemStack sample : samples) {
            if (sample == null || sample.isEmpty()) continue;
            checkedAny = true;
            Optional<ProcessingRecipe<RecipeWrapper>> match = resolveNativeRecipe(level, sample);
            if (match.isEmpty() || targetId.equals(match.get().getId())) {
                return false;
            }
        }
        return checkedAny;
    }

    // -------------------------------------------------------------------------
    // ProcessingInventory interception, progress & tagged entity fallback
    // -------------------------------------------------------------------------

    /** Matches Create 6.0.8 post-apply countdown step: {@code Mth.clamp(crushingspeed * 4f, 0.25f, 20f)}. */
    public static float outputPhaseStep(float crushingSpeed) {
        if (!Float.isFinite(crushingSpeed) || crushingSpeed <= 0.0F) return 0.25F;
        return Mth.clamp(crushingSpeed * 4.0F, 0.25F, 20.0F);
    }

    /**
     * Returns true when {@code appliedRecipe == true} and the next controller tick would reach
     * {@code remainingTime <= 0} and eject items out of {@code ProcessingInventory}.
     */
    public static boolean shouldInterceptBeforeEject(
            boolean appliedRecipe, float remainingTime, float crushingSpeed) {
        if (!appliedRecipe) return false;
        return remainingTime <= outputPhaseStep(crushingSpeed) + 0.001F;
    }

    /**
     * Reads and clears output slots {@code 1..slots-1} from {@link ProcessingInventory}
     * (never using {@code extractItem}, which Create hardcodes to return {@code EMPTY}).
     */
    public static List<ItemStack> interceptOutputSlots(ProcessingInventory inventory) {
        if (inventory == null) return List.of();
        List<ItemStack> outputs = new ArrayList<>();
        for (int i = 1; i < inventory.getSlots(); i++) {
            ItemStack stack = inventory.getStackInSlot(i);
            if (!stack.isEmpty()) {
                outputs.add(stack.copy());
            }
        }
        inventory.clear();
        return outputs;
    }

    public static MachineCycleProgress computeProgress(
            float remainingTime, float totalDuration, boolean appliedRecipe) {
        if (!Float.isFinite(totalDuration) || totalDuration <= 0.0F || !Float.isFinite(remainingTime)) {
            return MachineCycleProgress.UNKNOWN;
        }
        long total = Math.max(1L, Math.round(totalDuration));
        float clampedRemaining = Math.max(0.0F, Math.min(totalDuration, remainingTime));
        long completed = Math.max(0L, Math.min(total, Math.round(totalDuration - clampedRemaining)));
        if (appliedRecipe && completed < total) {
            completed = Math.max(completed, Math.max(0L, total - Math.round(Math.max(0.0F, remainingTime))));
        }
        return MachineCycleProgress.of(completed, total);
    }

    /**
     * 构造带 {@code BypassCrushingWheel == ctrlPos} 标签实体的搜索包围盒：
     * 沿出口方向延伸 4 格并外扩 1.5 格，确保 256 RPM 极速吐出或跨 tick 轮询下落期间仍能精准收回，
     * 同时配合严格 NBT 坐标匹配与预存 UUID 排除表，绝不误收任何无关掉落物。
     */
    static AABB bypassEntitySearchBox(BlockPos ctrlPos, Direction outputFacing) {
        BlockPos farExit = ctrlPos.relative(outputFacing, 4);
        return new AABB(ctrlPos).minmax(new AABB(farExit)).inflate(1.5D);
    }

    /**
     * 投料前快照控制器附近已存在的 {@code BypassCrushingWheel == ctrlPos} 实体 UUID，
     * 避免将此前手动粉碎残留的旧掉落物误归属到本次操作。
     */
    public static Set<UUID> snapshotBypassTaggedEntityIds(
            ServerLevel level, BlockPos ctrlPos, Direction outputFacing) {
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return Set.of();
        AABB box = bypassEntitySearchBox(ctrlPos, outputFacing);
        List<ItemEntity> entities = level.getEntitiesOfClass(ItemEntity.class, box,
                entity -> entity != null && entity.isAlive() && isTaggedForController(entity, ctrlPos));
        if (entities == null || entities.isEmpty()) return Set.of();
        Set<UUID> ids = new HashSet<>(entities.size());
        for (ItemEntity entity : entities) {
            UUID id = entity.getUUID();
            if (id != null) ids.add(id);
        }
        return ids.isEmpty() ? Set.of() : Collections.unmodifiableSet(ids);
    }

    /**
     * 严格按 {@code BypassCrushingWheel == ctrlPos} 标签回收控制器吐出的产物实体，绝不扫取任何无标签或其他控制器的掉落物。
     */
    public static List<ItemStack> collectBypassTaggedEntities(
            ServerLevel level, BlockPos ctrlPos, Direction outputFacing) {
        return collectBypassTaggedEntities(level, ctrlPos, outputFacing, Set.of());
    }

    /**
     * 严格按 {@code BypassCrushingWheel == ctrlPos} 标签回收本轮新吐出的产物实体（排除投料前已存在的实体 UUID）。
     */
    public static List<ItemStack> collectBypassTaggedEntities(
            ServerLevel level, BlockPos ctrlPos, Direction outputFacing,
            @Nullable Set<UUID> excludedEntityIds) {
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return List.of();
        AABB box = bypassEntitySearchBox(ctrlPos, outputFacing);
        Set<UUID> excluded = excludedEntityIds == null ? Set.of() : excludedEntityIds;
        List<ItemEntity> entities = level.getEntitiesOfClass(ItemEntity.class, box,
                entity -> entity != null
                        && entity.isAlive()
                        && isTaggedForController(entity, ctrlPos)
                        && !excluded.contains(entity.getUUID()));
        if (entities == null || entities.isEmpty()) return List.of();
        List<ItemStack> collected = new ArrayList<>(entities.size());
        for (ItemEntity entity : entities) {
            ItemStack stack = entity.getItem();
            if (!stack.isEmpty()) {
                collected.add(stack.copy());
            }
            entity.discard();
        }
        return collected;
    }

    public static boolean isTaggedForController(@Nullable ItemEntity entity, @Nullable BlockPos ctrlPos) {
        if (entity == null || ctrlPos == null) return false;
        CompoundTag data = entity.getPersistentData();
        if (!data.contains(BYPASS_NBT_KEY)) return false;
        try {
            return ctrlPos.equals(NbtUtils.readBlockPos(data.getCompound(BYPASS_NBT_KEY)));
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
