package com.huanghuang.rsintegration.mods.botania;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import vazkii.botania.api.recipe.ManaInfusionRecipe;
import vazkii.botania.common.block.block_entity.mana.ManaPoolBlockEntity;
import vazkii.botania.xplat.XplatAbstractions;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.phys.Vec3;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/** Real single-input Mana Pool operation. Catalyst matching is performed by Botania. */
public final class ManaPoolBatchDelegate extends AbstractBatchDelegate {
    static final int MAX_PHYSICAL_BATCH = 1024;
    static final int MAX_PARALLEL_WORKER_BATCH = 128;
    static final double INPUT_SPAWN_HEIGHT = 0.75;
    private ServerLevel level;
    private BlockPos bindingPos;
    private BlockPos poolPos;
    private ManaInfusionRecipe recipe;
    private ItemStack expected = ItemStack.EMPTY;
    private boolean started;
    private int requestedBatch = 1;
    private long startTick;
    private final Set<UUID> inputEntityIds = new HashSet<>();
    private Set<UUID> entitiesBefore = Set.of();

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   ResourceLocation dim, @Nonnull BlockPos pos) {
        return prepareInternal(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                     ResourceLocation dim, @Nonnull BlockPos pos) {
        return prepareInternal(player, recipeId, dim, pos);
    }

    private PreparationResult prepareInternal(ServerPlayer player, ResourceLocation recipeId,
                                              ResourceLocation dim, BlockPos pos) {
        this.bindingPos = pos.immutable();
        this.machineDim = dim;
        this.machineServer = player.getServer();
        this.level = null;
        this.poolPos = null;
        this.recipe = null;
        this.expected = ItemStack.EMPTY;
        this.requestedBatch = 1;
        this.inputEntityIds.clear();
        setStorageEndpoint(null);

        ServerLevel resolved = dim == null ? player.serverLevel() : player.getServer().getLevel(
                ResourceKey.create(Registries.DIMENSION, dim));
        if (resolved == null) return PreparationResult.retry("Mana Pool dimension is unavailable");

        var found = resolved.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(found instanceof ManaInfusionRecipe r)) {
            return PreparationResult.fatal("Recipe is not a Botania Mana Pool infusion: " + recipeId);
        }
        ItemStack result = r.getResultItem(resolved.registryAccess());
        if (result == null || result.isEmpty()) {
            return PreparationResult.fatal("Mana Pool recipe has no output: " + recipeId);
        }
        if (r.getIngredients().isEmpty() || r.getIngredients().get(0).isEmpty()) {
            return PreparationResult.fatal("Mana Pool recipe has no input: " + recipeId);
        }

        boolean directlyBoundPool = ManaPoolInterop.isManaPool(resolved.getBlockEntity(bindingPos));
        boolean poolAboveBinding = ManaPoolInterop.isManaPool(resolved.getBlockEntity(bindingPos.above()));
        var catalyst = r.getRecipeCatalyst();
        boolean catalystMatches = catalyst != null && catalyst.test(resolved.getBlockState(bindingPos));
        boolean catalystMatchesBelowPool = catalyst != null && directlyBoundPool
                && catalyst.test(resolved.getBlockState(bindingPos.below()));
        ManaPoolBindingRules.Assessment assessment = ManaPoolBindingRules.assess(
                bindingPos, directlyBoundPool, poolAboveBinding, catalyst != null,
                catalystMatches, catalystMatchesBelowPool);
        if (assessment.state() == ManaPoolBindingRules.State.RETRY) {
            return PreparationResult.retry(assessment.detail());
        }
        if (assessment.state() == ManaPoolBindingRules.State.FATAL || assessment.poolPos() == null) {
            return PreparationResult.fatal(assessment.detail());
        }

        this.level = resolved;
        this.poolPos = assessment.poolPos();
        this.recipe = r;
        this.expected = result.copy();
        if (storageEndpoint() == null) {
            setStorageEndpoint(resolveEndpoint(player));
        }
        return PreparationResult.ready();
    }

    @Override
    public boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        // Catalyst bindings point at the catalyst block, which intentionally has no
        // block entity. The actual leased machine is the Mana Pool directly above it.
        return ManaPoolInterop.isManaPool(level.getBlockEntity(pos.above()));
    }
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipe == null ? null : List.of(new IngredientSpec(recipe.getIngredients().get(0), 1)));
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        int mana = level == null || poolPos == null ? 0
                : ManaPoolInterop.current(level.getBlockEntity(poolPos));
        int manaCost = recipe == null ? 0 : recipe.getManaToConsume();
        requestedBatch = configuredPhysicalBatchSize(remainingOperations, mana, manaCost);
        return requestedBatch;
    }

    @Override
    public void prepareGraphBatch(int executions) {
        int mana = level == null || poolPos == null ? 0
                : ManaPoolInterop.current(level.getBlockEntity(poolPos));
        requestedBatch = configuredPhysicalBatchSize(
                executions, mana, recipe == null ? 0 : recipe.getManaToConsume());
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        if (!batchingEnabled()) return 1;
        int share = parallelWorkerBatchSize(totalOperations, workerCount);
        int mana = level == null || poolPos == null ? 0
                : ManaPoolInterop.current(level.getBlockEntity(poolPos));
        return configuredPhysicalBatchSize(share, mana,
                recipe == null ? 0 : recipe.getManaToConsume());
    }

    private int configuredPhysicalBatchSize(int operations, int mana, int manaPerItem) {
        if (!batchingEnabled()) return operations > 0 ? 1 : 0;
        return physicalBatchSize(Math.min(operations, configuredBatchLimit()), mana, manaPerItem);
    }

    private static boolean batchingEnabled() {
        return RSIntegrationConfig.ENABLE_BOTANIA_MANA_POOL_BATCH == null
                || RSIntegrationConfig.ENABLE_BOTANIA_MANA_POOL_BATCH.get();
    }

    private static int configuredBatchLimit() {
        return RSIntegrationConfig.BOTANIA_MANA_POOL_BATCH_LIMIT == null
                ? MAX_PHYSICAL_BATCH
                : RSIntegrationConfig.BOTANIA_MANA_POOL_BATCH_LIMIT.get();
    }

    static int parallelWorkerBatchSize(int totalOperations, int workerCount) {
        return ParallelBatchSizing.boundedEvenShare(
                totalOperations, workerCount, MAX_PARALLEL_WORKER_BATCH);
    }

    static int graphBatchSize(int executions) {
        return Math.max(1, Math.min(executions, MAX_PHYSICAL_BATCH));
    }

    static int physicalBatchSize(int remainingOperations, int availableMana, int manaPerItem) {
        if (remainingOperations <= 0) return 0;
        int requested = Math.min(remainingOperations, MAX_PHYSICAL_BATCH);
        if (manaPerItem <= 0) return requested;
        int affordable = Math.max(0, availableMana) / manaPerItem;
        // Keep the normal wait-for-mana behaviour when even one operation is not
        // currently affordable; larger batches are admitted only atomically.
        return affordable <= 0 ? 1 : Math.max(1, Math.min(requested, affordable));
    }

    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (recipe == null || level == null) return false;
        if (storageEndpoint() == null) {
            setStorageEndpoint(resolveEndpoint(player));
            if (storageEndpoint() == null) return false;
        }
        ItemStack input = extractInput(player);
        if (input.isEmpty()) return false;
        requestedBatch = Math.max(1, input.getCount());
        if (startEntities(input)) return true;
        refundStandalone(player, input);
        return false;
    }

    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player, @Nonnull ExtractionLedger sharedLedger) {
        return false;
    }

    @Override public boolean startPreparedOperation(@Nonnull ServerPlayer player, @Nonnull List<ItemStack> materials,
                                                    @Nonnull ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        return materials.size() == 1 && !materials.get(0).isEmpty()
                && startEntities(materials.get(0).copy());
    }

    /** Extract the infusion input through the selected backend. */
    private ItemStack extractInput(ServerPlayer player) {
        if (storageEndpoint() == null) return ItemStack.EMPTY;
        var result = materialAccess().extractMatching(player, storageEndpoint(),
                recipe.getIngredients().get(0), 1, false);
        ItemStack combined = ItemStack.EMPTY;
        for (ItemStack stack : result.extractedStacks()) {
            if (stack == null || stack.isEmpty()) continue;
            if (combined.isEmpty()) combined = stack.copy();
            else if (ItemStack.isSameItemSameTags(combined, stack)) combined.grow(stack.getCount());
        }
        return combined;
    }

    private boolean startEntities(ItemStack input) {
        BlockEntity poolEntity = level.getBlockEntity(poolPos);
        var pool = ManaPoolInterop.pool(poolEntity);
        if (pool == null) return false;
        entitiesBefore = BotaniaDelegateSupport.snapshot(level, new AABB(poolPos).inflate(1.5));
        inputEntityIds.clear();
        int remaining = input.getCount();
        int stackLimit = Math.max(1, input.getMaxStackSize());
        while (remaining > 0) {
            int count = Math.min(remaining, stackLimit);
            ItemEntity entity = new ItemEntity(level, poolPos.getX()+0.5,
                    inputSpawnY(poolPos), poolPos.getZ()+0.5, input.copyWithCount(count));
            entity.setDeltaMovement(0, 0, 0);
            // This operation owns the entities; nearby players and collectors must not steal them.
            BotaniaDelegateSupport.protectOperationInput(entity);
            if (!level.addFreshEntity(entity)) {
                discardOwnedInputs();
                return false;
            }
            inputEntityIds.add(entity.getUUID());
            // A pylon or another solid block directly above the pool prevents a
            // dropped item from falling into the basin. The safe in-pool spawn
            // keeps it below that collision shape; process once immediately and
            // let Botania's normal entityInside callback handle later mana waits.
            if (entity.isAlive()) {
                if (poolEntity instanceof ManaPoolBlockEntity nativePool) {
                    nativePool.collideEntityItem(entity);
                } else {
                    ManaPoolInterop.tryInfuse(level, poolPos, pool, entity);
                }
            }
            remaining -= count;
        }
        requestedBatch = input.getCount();
        started = true; startTick = level.getGameTime(); markCraftStarted(); return true;
    }

    @Nullable
    private CraftStorageEndpoint resolveEndpoint(ServerPlayer player) {
        if (level == null || bindingPos == null) return null;
        CraftStorageEndpoint resolved = CraftEndpointSelection.resolveEndpointForCraft(
                player, level.dimension(), bindingPos).orElse(null);
        if (resolved == null && poolPos != null && !poolPos.equals(bindingPos)) {
            resolved = CraftEndpointSelection.resolveEndpointForCraft(
                    player, level.dimension(), poolPos).orElse(null);
        }
        return resolved;
    }

    @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        if (!started) return false;
        AABB box = getOutputCaptureRegion();
        int outputCount = level.getEntitiesOfClass(ItemEntity.class, box, this::isCraftOutput)
                .stream().mapToInt(entity -> entity.getItem().getCount()).sum();
        return outputCount >= expectedOutputCount();
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(@Nonnull ServerPlayer player) {
        if (level == null) return ItemStack.EMPTY;
        AABB box = getOutputCaptureRegion();
        int collected = 0;
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, box, this::isCraftOutput)) {
            collected += e.getItem().getCount();
            e.discard();
        }
        return collected <= 0 ? ItemStack.EMPTY : expected.copyWithCount(collected);
    }

    private boolean isCraftOutput(ItemEntity entity) {
        return entity.isAlive()
                && !inputEntityIds.contains(entity.getUUID())
                && BotaniaDelegateSupport.isNew(entity, entitiesBefore)
                && acceptsPhysicalOutput(poolPos, entity.position(), entity.getItem(), expected,
                        XplatAbstractions.INSTANCE.itemFlagsComponent(entity).manaInfusionSpawned)
                && level.getGameTime() >= startTick;
    }

    static boolean acceptsPhysicalOutput(BlockPos poolPos, Vec3 position,
                                         ItemStack candidate, ItemStack expected, boolean infusionSpawned) {
        return infusionSpawned && captureRegion(poolPos).contains(position)
                && candidate != null && !candidate.isEmpty()
                && expected != null && !expected.isEmpty()
                && ItemStack.isSameItemSameTags(candidate, expected);
    }

    @Override
    public String describeExecutionState() {
        if (level == null || poolPos == null) return "mana_pool_state=unavailable";
        int remainingInputs = 0;
        for (UUID id : inputEntityIds) {
            var entity = level.getEntity(id);
            if (entity instanceof ItemEntity item && item.isAlive()) {
                remainingInputs += item.getItem().getCount();
            }
        }
        int mana = ManaPoolInterop.current(level.getBlockEntity(poolPos));
        return "mana=" + mana + " manaPerOperation=" + (recipe == null ? -1 : recipe.getManaToConsume())
                + " ownedInputItems=" + remainingInputs + " batch=" + requestedBatch;
    }

    @Override
    public ExpectedProduction getExpectedProduction() {
        return expected.isEmpty() ? null : new ExpectedProduction(expected.copy(), expectedOutputCount());
    }

    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        if (level == null || inputEntityIds.isEmpty()) {
            recordFailureRecoveredInputs(recoveredInputs);
            return;
        }
        for (UUID id : List.copyOf(inputEntityIds)) {
            var entity = level.getEntity(id);
            if (entity instanceof ItemEntity item && item.isAlive()) {
                ItemStack stack = item.getItem().copy();
                item.discard();
                recoveredInputs.add(stack.copy());
                if (!usingSharedLedger) refundStandalone(player, stack);
            }
        }
        inputEntityIds.clear();
        recordFailureRecoveredInputs(recoveredInputs);
    }

    private void discardOwnedInputs() {
        if (level == null) return;
        for (UUID id : List.copyOf(inputEntityIds)) {
            var entity = level.getEntity(id);
            if (entity != null && entity.isAlive()) entity.discard();
        }
        inputEntityIds.clear();
    }

    private int expectedOutputCount() {
        long count = (long) Math.max(1, expected.getCount()) * Math.max(1, requestedBatch);
        return (int) Math.min(Integer.MAX_VALUE, count);
    }

    private void refundStandalone(@Nullable ServerPlayer player, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemStack leftover = refundMaterial(player, stack);
        if (leftover.isEmpty()) return;
        if (player != null) {
            PlayerUtils.safeGiveToStorage(player, leftover, storageEndpoint());
            return;
        }
        if (level != null && poolPos != null) {
            ItemEntity drop = new ItemEntity(level,
                    poolPos.getX() + 0.5, poolPos.getY() + 1.15, poolPos.getZ() + 0.5,
                    leftover.copy());
            drop.setDeltaMovement(0, 0.2, 0);
            level.addFreshEntity(drop);
        }
    }
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of());
    }
    @Override public ItemStack getExpectedOutput() {
        return expected.isEmpty() ? null : expected.copyWithCount(expectedOutputCount());
    }
    @Override public AABB getOutputCaptureRegion() {
        return poolPos == null ? null : captureRegion(poolPos);
    }

    static AABB captureRegion(BlockPos poolPos) {
        // Inputs and Botania's replacement outputs stay over the pool centre.
        // A pool-local box lets adjacent bound pools own distinct capture zones.
        return new AABB(poolPos.getX() + 0.05, poolPos.getY() + 0.70, poolPos.getZ() + 0.05,
                poolPos.getX() + 0.95, poolPos.getY() + 1.80, poolPos.getZ() + 0.95);
    }

    static double inputSpawnY(BlockPos poolPos) {
        return poolPos.getY() + INPUT_SPAWN_HEIGHT;
    }
    @Override public BlockPos getMachinePos() { return poolPos; }
    @Override public void cleanup(@Nonnull ServerPlayer player) {
        resetState();
    }
}
