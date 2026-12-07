package com.huanghuang.rsintegration.mods.ironfurnaces;

import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.batch.ReceivingMachineDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.common.IdleInventoryEvacuator;
import com.huanghuang.rsintegration.mods.vanilla.VanillaFurnaceFuelPolicy;
import ironfurnaces.items.augments.ItemAugmentFuel;
import ironfurnaces.items.augments.ItemAugmentSpeed;
import ironfurnaces.tileentity.furnaces.BlockIronFurnaceTileBase;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;
import java.util.Arrays;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Batch delegate for Iron Furnaces ordinary furnace mode. */
public final class IronFurnacesBatchDelegate extends ReceivingMachineDelegate {
    private int receptionIdleTicks;
    private CraftObservation physicalState = new CraftObservation(CraftPhase.WORKING);

    @Override public boolean acceptsFixedOutput() { return true; }

    private void prepareFurnaceOutputBatch(int operations) {
        receptionIdleTicks = 0;
        ItemStack result = recipe.getResultItem(level.registryAccess());
        long amount = expectedOutputCount(operations);
        prepareOutputBatch(List.of(new TaskOutputReception.Demand("result",
                TaskOutputReception.resource(result), amount, amount)));
    }

    /** 收取产物后仍须确认机器安全结束；连续观察空闲以覆盖铁炉延后一 tick 出槽。 */
    private boolean receivedAndPhysicallyIdle(BlockIronFurnaceTileBase current) {
        boolean idle = true;
        if (factoryMode) {
            for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
                if (!ownedFactoryLanes[lane] || initialFactoryInputCounts[lane] <= 0) continue;
                idle &= current.getItem(FACTORY_INPUT[lane]).isEmpty() && current.factoryCookTime[lane] <= 0;
            }
        } else idle = current.getItem(INPUT).isEmpty() && current.cookTime <= 0;
        receptionIdleTicks = idle ? Math.min(2, receptionIdleTicks + 1) : 0;
        return outputBatch() != null && outputBatch().complete() && receptionIdleTicks >= 2;
    }

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        // Furnace and factory lanes are leased per bound block, so outputs and
        // cleanup remain local to each worker.
        return BatchConcurrencyCapabilities.machineSlot();
    }

    private static final int INPUT = 0;
    private static final int FUEL = 1;
    private static final int OUTPUT = 2;
    private static final int[] FACTORY_INPUT = {7, 8, 9, 10, 11, 12};
    private static final Map<String, boolean[]> FACTORY_LEASES = IronFurnaceFactoryLeases.LANES;

    /** Server-lifecycle safety net after active craft delegates have been aborted. */
    public static void clearFactoryLeases() {
        FACTORY_LEASES.clear();
    }

    private ServerPlayer player;
    private ServerLevel level;
    private ResourceKey<Level> dimension;
    private BlockPos pos;
    private AbstractCookingRecipe recipe;
    private BlockIronFurnaceTileBase furnace;
    private boolean observedWorking;
    private int initialInputCount;
    private ItemStack initialFuel = ItemStack.EMPTY;
    private int suppliedFuelCount;
    private boolean inputPlaced;
    private int factorySlot = -1;
    private boolean factoryMode;
    private boolean rainbowMode;
    private int plannedOperations = 1;
    private int plannedFactoryLanes = 1;
    private ItemStack queuedMaterial = ItemStack.EMPTY;
    private int queuedOperations;
    private int activePhysicalOperations;
    private final List<ItemStack> completedBatchResults = new ArrayList<>();
    private String factoryLeaseKey;
    private final boolean[] ownedFactoryLanes = new boolean[FACTORY_INPUT.length];
    private final int[] initialFactoryInputCounts = new int[FACTORY_INPUT.length];
    private final int[] expectedFactoryOutputCounts = new int[FACTORY_INPUT.length];
    private final int[] capturedFactoryOutputCounts = new int[FACTORY_INPUT.length];

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        int available = Math.max(0, remainingOperations);
        IronFurnaceBatchProfile profile = batchProfile();
        int laneCapacity = profile.laneCapacity();
        int physicalBatch = profile.plannedBatchSize(available);
        plannedOperations = available;
        plannedFactoryLanes = factoryMode
                ? Math.min(profile.laneCount(), requiredFactoryLanes(physicalBatch, laneCapacity, rainbowMode)) : 1;
        RSIntegrationMod.debug(
                "[RSI-IronFurnaces] batch plan factory={} rainbow={} requested={} physicalBatch={} lanes={} laneCapacity={}",
                factoryMode, rainbowMode, remainingOperations, physicalBatch,
                plannedFactoryLanes, laneCapacity);
        return plannedOperations;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return expandedFlatBatchOperationLimit(configuredLimit, physicalBatchCapacity());
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return true;
    }

    @Override
    public boolean supportsInputBuffer() {
        // A single non-factory lane maps cleanly to one stable input entry.
        // Factory lanes already use the legacy lane splitter; declaring them as
        // one-slot structured buffers would cap a six-lane batch at 64 items.
        return furnace != null && recipe != null && !factoryMode && !rainbowMode
                && ironInputBufferEnabled();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty() || ingredients.get(0).isEmpty()) {
            return InputBufferContract.none();
        }
        ItemStack prototype = Arrays.stream(ingredients.get(0).getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
        if (prototype.isEmpty()) return InputBufferContract.none();
        return new InputBufferContract(batchProfile().physicalCapacity(),
                List.of(new InputBufferContract.InputSlot(
                        "slot:0", INPUT, prototype, 1,
                        batchProfile().laneCapacity(), InputConsumption.consumed())),
                List.of());
    }

    @Override
    public InputBufferPlan inputBufferPlan(int requestedOperations) {
        return inputBufferContract().plan(requestedOperations);
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player,
                                           @NotNull InputBufferPlan plan,
                                           @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()
                || plan.inputs().size() != 1 || plan.inputs().get(0).slot() != INPUT) {
            return false;
        }
        InputBufferPlan.InputSlot input = plan.inputs().get(0);
        if (input.stack().isEmpty() || input.perOperation() != 1
                || input.stack().getCount() != plan.operations()) return false;
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        resolveNetwork(player);
        return startQueuedMaterials(List.of(input.stack()));
    }

    static int expandedFlatBatchOperationLimit(int configuredLimit, int physicalCapacity) {
        return Math.max(Math.max(1, configuredLimit), Math.max(1, physicalCapacity));
    }

    @Override
    public void prepareGraphBatch(int executions) {
        plannedOperations = Math.max(1, executions);
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return parallelWorkerBatchSize(totalOperations, workerCount, physicalBatchCapacity());
    }

    static int parallelWorkerBatchSize(int totalOperations, int workerCount, int capacity) {
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, capacity);
    }

    static int plannedBatchSize(boolean factory, boolean rainbow,
                                int remainingOperations, int rainbowLaneCapacity) {
        return IronFurnaceBatchProfile.of(factory, rainbow, rainbowLaneCapacity)
                .plannedBatchSize(remainingOperations);
    }

    static List<Integer> physicalBatchSizes(int operations, int capacity) {
        if (operations <= 0 || capacity <= 0) return List.of();
        List<Integer> batches = new ArrayList<>((operations + capacity - 1) / capacity);
        int remaining = operations;
        while (remaining > 0) {
            int batch = Math.min(capacity, remaining);
            batches.add(batch);
            remaining -= batch;
        }
        return List.copyOf(batches);
    }

    @Override
    public PreparationResult prepare(@NotNull ServerPlayer player, @NotNull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, @NotNull BlockPos pos) {
        ServerLevel target = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (target == null) return PreparationResult.fatal("machine dimension unavailable");
        if (!target.hasChunkAt(pos)) return PreparationResult.retry("machine chunk unloaded");

        Recipe<?> found = target.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(found instanceof AbstractCookingRecipe cooking)) {
            return PreparationResult.fatal("recipe is not a cooking recipe");
        }
        BlockEntity be = target.getBlockEntity(pos);
        if (!(be instanceof BlockIronFurnaceTileBase ironFurnace)) {
            return PreparationResult.retry("Iron Furnaces block entity unavailable");
        }
        if (ironFurnace.isGenerator()
                || (!ironFurnace.isFactory() && !ironFurnace.isFurnace())) {
            return PreparationResult.fatal("Iron Furnace generator mode is not supported",
                    Component.translatable("rsi.ironfurnaces.error.machine_mode_unsupported"));
        }
        PreparationResult state = validateMachine(ironFurnace, cooking);
        if (state.state() != PreparationState.READY) return state;
        if (ironFurnace.isFactory() && ironFurnace.getEnergy() <= 0) {
            return PreparationResult.waiting("Iron Furnace factory has no energy",
                    Component.translatable("rsi.ironfurnaces.info.waiting_energy"));
        }
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, target.dimension(), pos).orElse(null));
        this.factoryMode = ironFurnace.isFactory();
        this.rainbowMode = ironFurnace.isRainbowFurnace();
        this.plannedOperations = 1;
        this.plannedFactoryLanes = 1;
        clearInternalBatchState();
        if (factoryMode) {
            factoryLeaseKey = IronFurnaceFactoryLeases.key(target, pos);
            factorySlot = reserveFactorySlot(factoryLeaseKey, ironFurnace);
            if (factorySlot < 0) return PreparationResult.retry("Iron Furnace factory has no free slot");
        } else if (ironFurnace.cookTime > 0) {
            return PreparationResult.retry("Iron Furnace is actively cooking");
        }

        this.player = player;
        this.level = target;
        this.dimension = target.dimension();
        this.pos = pos;
        this.recipe = cooking;
        this.furnace = ironFurnace;
        this.machineDim = target.dimension().location();
        this.machineServer = player.server;
        this.observedWorking = false;
        this.initialInputCount = 0;
        this.initialFuel = ironFurnace.getItem(FUEL).copy();
        this.suppliedFuelCount = 0;
        this.inputPlaced = false;
        markCraftStarted();
        return PreparationResult.ready();
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (!refreshMachine() || recipe == null) return false;
        if (validateMachine(furnace, recipe).state() != PreparationState.READY) return false;
        if (phase == CraftPhase.DONE) return true;
        if (factoryMode) {
            return furnace.getEnergy() > 0 && ensureFactoryLeases(plannedFactoryLanes);
        }
        return furnace.cookTime <= 0;
    }

    @Override
    public boolean validateAndInit(@NotNull ServerPlayer player, @NotNull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @NotNull BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    private static PreparationResult validateMachine(BlockIronFurnaceTileBase furnace,
                                                       AbstractCookingRecipe recipe) {
        if (furnace.isGenerator() || (!furnace.isFactory() && !furnace.isFurnace())) {
            return PreparationResult.fatal("Iron Furnace mode is not supported");
        }
        RecipeType<?> expected = recipeType(recipe);
        if (expected == null || furnace.recipeType != expected) {
            return PreparationResult.fatal("Iron Furnace recipe mode does not match its augment");
        }
        return PreparationResult.ready();
    }

    @Nullable
    public static RecipeType<?> recipeType(Recipe<?> recipe) {
        if (recipe instanceof BlastingRecipe) return RecipeType.BLASTING;
        if (recipe instanceof SmokingRecipe) return RecipeType.SMOKING;
        if (recipe instanceof SmeltingRecipe) return RecipeType.SMELTING;
        return null;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipe == null ? null : RecipeIngredients.extractIngredientSpecs(recipe));
    }

    @Override
    public boolean startSingleOperation(@NotNull ServerPlayer player) {
        this.ledger = materialAccess().newLedger();
        this.usingSharedLedger = false;
        return reserveAndStart(player, ledger, true);
    }

    @Override
    public boolean startSingleOperation(@NotNull ServerPlayer player,
                                       @NotNull ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return reserveAndStart(player, sharedLedger, false);
    }

    private boolean reserveAndStart(ServerPlayer player, ExtractionLedger activeLedger,
                                    boolean commit) {
        if (recipe == null || recipe.getIngredients().isEmpty()) return false;
        activeLedger.setStorageEndpoint(storageEndpoint());
        resolveNetwork(player);
        Ingredient input = recipe.getIngredients().get(0);
        ItemStack material = MaterialAccess.ensureMaterialAvailable(
                player, dimension, pos, input, 1, activeLedger);
        if (material.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials",
                    CraftingText.describeIngredient(input)));
            return false;
        }
        if (commit && !activeLedger.commitToEndpoint(storageEndpoint(), player)) return false;
        return startQueuedMaterials(List.of(material));
    }

    @Override
    public boolean startPreparedOperation(@NotNull ServerPlayer player,
                                         @NotNull List<ItemStack> materials,
                                         @NotNull ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        resolveNetwork(player);
        return startQueuedMaterials(materials);
    }

    static List<ItemStack> splitFactoryMaterials(List<ItemStack> materials) {
        return splitFactoryMaterials(materials, 1);
    }

    static List<ItemStack> splitFactoryMaterials(List<ItemStack> materials, int perLaneLimit) {
        if (materials == null || materials.isEmpty() || perLaneLimit <= 0) return List.of();
        ItemStack template = ItemStack.EMPTY;
        int total = 0;
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) return List.of();
            if (template.isEmpty()) template = material.copyWithCount(1);
            else if (!ItemStack.isSameItemSameTags(template, material)) return List.of();
            total += material.getCount();
        }
        int laneLimit = Math.min(perLaneLimit, template.getMaxStackSize());
        if (laneLimit <= 0 || total <= 0 || total > FACTORY_INPUT.length * laneLimit) {
            return List.of();
        }
        List<ItemStack> lanes = new ArrayList<>(FACTORY_INPUT.length);
        int remaining = total;
        while (remaining > 0) {
            int count = Math.min(laneLimit, remaining);
            lanes.add(template.copyWithCount(count));
            remaining -= count;
        }
        return lanes;
    }

    static int requiredFactoryLanes(int operations, int perLaneLimit) {
        return requiredFactoryLanes(operations, perLaneLimit, true);
    }

    static int requiredFactoryLanes(int operations, int perLaneLimit, boolean fillBeforeSpread) {
        if (operations <= 0 || perLaneLimit <= 0) return 0;
        if (!fillBeforeSpread) return Math.min(FACTORY_INPUT.length, operations);
        return Math.min(FACTORY_INPUT.length,
                (operations + perLaneLimit - 1) / perLaneLimit);
    }

    static ItemStack mergeBatchMaterials(List<ItemStack> materials, int limit) {
        if (materials == null || materials.isEmpty() || limit <= 0) return ItemStack.EMPTY;
        ItemStack merged = ItemStack.EMPTY;
        int count = 0;
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) return ItemStack.EMPTY;
            if (merged.isEmpty()) merged = material.copyWithCount(1);
            else if (!ItemStack.isSameItemSameTags(merged, material)) return ItemStack.EMPTY;
            count += material.getCount();
            if (count > limit || count > merged.getMaxStackSize()) return ItemStack.EMPTY;
        }
        return merged.copyWithCount(count);
    }

    private boolean startQueuedMaterials(List<ItemStack> materials) {
        if (materials == null || materials.isEmpty() || !refreshMachine()) return false;
        if (validateMachine(furnace, recipe).state() != PreparationState.READY) return false;
        if (factoryMode && furnace.getEnergy() <= 0) return false;

        ItemStack template = ItemStack.EMPTY;
        long total = 0;
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) return false;
            if (template.isEmpty()) template = material.copyWithCount(1);
            else if (!ItemStack.isSameItemSameTags(template, material)) return false;
            total += material.getCount();
            if (total > Integer.MAX_VALUE) return false;
        }
        if (template.isEmpty() || total <= 0) return false;

        int operations = (int) total;
        int capacity = physicalBatchCapacity();
        int cycles = batchProfile().processingCycles(operations);
        if (!factoryMode && !ensureFuel(cycles)) {
            if (player != null) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.ironfurnaces.error.no_fuel"));
            }
            return false;
        }

        clearInternalBatchState();
        queuedMaterial = template;
        queuedOperations = operations;
        plannedOperations = operations;
        plannedFactoryLanes = factoryMode
                ? Math.min(batchProfile().laneCount(), requiredFactoryLanes(Math.min(operations, capacity),
                        batchProfile().laneCapacity(), rainbowMode))
                : 1;
        if (startNextPhysicalBatch()) return true;

        if (!factoryMode) refundFuel(furnace);
        clearInternalBatchState();
        return false;
    }

    private boolean startNextPhysicalBatch() {
        receivedPhysical = 0;
        if (queuedMaterial.isEmpty() || queuedOperations <= 0 || !refreshMachine()) return false;
        if (validateMachine(furnace, recipe).state() != PreparationState.READY) return false;
        if (factoryMode && furnace.getEnergy() <= 0) return false;

        int laneCapacity = batchProfile().laneCapacity();
        int operations = Math.min(queuedOperations, physicalBatchCapacity());
        if (!factoryMode && !ensureFuel(batchProfile().processingCycles(operations))) {
            if (player != null) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.ironfurnaces.error.no_fuel"));
            }
            return false;
        }
        if (factoryMode) {
            int requiredLanes = Math.min(batchProfile().laneCount(),
                    requiredFactoryLanes(operations, laneCapacity, rainbowMode));
            if (!ensureFactoryLeases(requiredLanes)) return false;
            boolean[] available = IronFactoryLanePlan.enabledLanes(furnace.getTier());
            for (int lane = 0; lane < available.length; lane++) {
                available[lane] &= initialFactoryInputCounts[lane] == 0
                        && furnace.getItem(FACTORY_INPUT[lane]).isEmpty()
                        && furnace.getItem(FACTORY_INPUT[lane] + FACTORY_INPUT.length).isEmpty();
            }
            IronFactoryLanePlan layout = IronFactoryLanePlan.plan(
                    queuedMaterial, operations, laneCapacity, !rainbowMode,
                    ownedFactoryLanes, available);
            if (layout == null) return false;
            prepareFurnaceOutputBatch(operations);
            for (IronFactoryLanePlan.Lane lane : layout.lanes()) {
                furnace.setItem(lane.inputSlot(), lane.input());
                initialFactoryInputCounts[lane.index()] = lane.input().getCount();
                expectedFactoryOutputCounts[lane.index()] = expectedOutputCount(lane.input().getCount());
                if (!inputPlaced) {
                    factorySlot = lane.index();
                    inputPlaced = true;
                    initialInputCount = lane.input().getCount();
                }
            }
            plannedFactoryLanes = layout.lanes().size();
            RSIntegrationMod.debug(
                    "[RSI-IronFurnaces] physical factory batch pos={} rainbow={} operations={} remaining={} laneCounts={}",
                    pos, rainbowMode, operations, queuedOperations - operations,
                    layout.lanes().stream().map(lane -> lane.input().getCount()).toList());
        } else {
            if (!evacuateIdleFurnaceSlots()) return false;
            prepareFurnaceOutputBatch(operations);
            // 退回闲置物料会调用外部存储；发料前重新确认同一台炉的输入与输出均为空。
            if (!level.hasChunkAt(pos) || furnace.isRemoved() || level.getBlockEntity(pos) != furnace
                    || !furnace.getItem(INPUT).isEmpty() || !furnace.getItem(OUTPUT).isEmpty()) return false;
            ItemStack placed = queuedMaterial.copyWithCount(operations);
            furnace.setItem(INPUT, placed);
            inputPlaced = true;
            initialInputCount = operations;
        }

        queuedOperations -= operations;
        activePhysicalOperations = operations;
        if (production != null) production.activate();
        furnace.setChanged();
        level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
        observedWorking = false;
        markCraftStarted();
        return true;
    }

    private boolean evacuateIdleFurnaceSlots() {
        IdleInventoryEvacuator.Result result = IdleInventoryEvacuator.evacuate(
                furnace, furnace != null && furnace.cookTime <= 0,
                slot -> slot == INPUT || slot == OUTPUT
                        ? IdleInventoryEvacuator.SlotPolicy.RETURN
                        : IdleInventoryEvacuator.SlotPolicy.PRESERVE,
                this::refund);
        if (result.cleared()) furnace.setChanged();
        return result.cleared();
    }

    private boolean refreshMachine() {
        if (level == null || pos == null) return false;
        if (!level.hasChunkAt(pos)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof BlockIronFurnaceTileBase current)) return false;
        furnace = current;
        return true;
    }

    private void resolveNetwork(ServerPlayer player) {
        this.player = player;
        resolveStorageEndpointIfMissing(() -> {
            CraftStorageEndpoint resolved = CraftEndpointSelection
                    .resolveEndpointForCraft(player, dimension, pos).orElse(null);
            return resolved != null ? resolved
                    : CraftStorageEndpoints.resolveDefault(player).orElse(null);
        });
    }

    private int physicalBatchCapacity() {
        return batchProfile().physicalCapacity();
    }

    private IronFurnaceBatchProfile batchProfile() {
        return IronFurnaceBatchProfile.of(factoryMode, rainbowMode, laneInputCapacity(),
                furnace == null ? 2 : furnace.getTier());
    }

    static int physicalCycleCount(int operations, int capacity) {
        if (operations <= 0 || capacity <= 0) return 0;
        return (operations + capacity - 1) / capacity;
    }

    static int requiredFuelTicks(int cookTicks, int cycles, int currentBurnTime) {
        if (cookTicks <= 0 || cycles <= 0) return 0;
        long required = (long) cookTicks * cycles - Math.max(0, currentBurnTime);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, required));
    }

    private boolean ensureFuel(int cycles) {
        ItemStack augment = furnace.getItem(BlockIronFurnaceTileBase.AUGMENT_GREEN);
        boolean speedAugment = augment.getItem() instanceof ItemAugmentSpeed;
        boolean fuelAugment = augment.getItem() instanceof ItemAugmentFuel;
        // 补燃料时原料可能尚未入槽，不能用空输入槽对应的 getCookTime()。
        int cookTicks = cookingTicks(furnace.getCookTimeConfig().get(),
                recipe.getCookingTime(), speedAugment, fuelAugment);
        int remaining = requiredFuelTicks(cookTicks, cycles, furnace.furnaceBurnTime);
        if (remaining == 0) return true;

        ItemStack existing = furnace.getItem(FUEL);
        if (!existing.isEmpty()) {
            int burn = effectiveFuelTicks(existing, cookTicks, speedAugment, fuelAugment);
            if (burn <= 0) return false;
            int needed = VanillaFurnaceFuelPolicy.requiredAmount(remaining, burn);
            int limit = Math.min(existing.getMaxStackSize(), furnace.getMaxStackSize());
            if (needed > limit) return false;
            if (existing.getCount() >= needed) return true;
            ItemStack extra = extractExact(existing, needed - existing.getCount());
            if (extra.isEmpty()) return false;
            ItemStack merged = existing.copy();
            merged.grow(extra.getCount());
            furnace.setItem(FUEL, merged);
            suppliedFuelCount += extra.getCount();
            return true;
        }

        List<ItemStack> candidates = new ArrayList<>();
        if (storageEndpoint() != null) {
            var snapshot = materialAccess().snapshot(player, storageEndpoint()).snapshot().orElse(null);
            if (snapshot == null) return false;
            for (var entry : snapshot.items()) {
                ItemStack stack = entry.stack();
                // Snapshot stacks are normalized to count one; use the stored
                // amount so large RS inventories are not mistaken for one item.
                long amount = Math.min(Integer.MAX_VALUE, entry.amount());
                candidates.add(stack.copyWithCount((int) amount));
            }
        } else {
            return false;
        }
        VanillaFurnaceFuelPolicy.Selection selection = VanillaFurnaceFuelPolicy.select(
                candidates, RSIntegrationConfig.VANILLA_FURNACE_FUEL_PRIORITY.get(),
                remaining, stack -> effectiveFuelTicks(stack, cookTicks, speedAugment, fuelAugment));
        if (selection == null || selection.partial()) return false;
        ItemStack extracted = extractExact(selection.fuel(), selection.amount());
        if (extracted.isEmpty()) return false;
        furnace.setItem(FUEL, extracted);
        suppliedFuelCount += extracted.getCount();
        player.displayClientMessage(Component.translatable(
                "rsi.ironfurnaces.info.fuel_supplied", extracted.getCount()), true);
        return true;
    }

    private ItemStack extractExact(ItemStack template, int amount) {
        ItemStack extracted = extractExactFromStorage(player, template.copyWithCount(1), amount, false);
        if (extracted.getCount() == amount) return extracted;
        if (!extracted.isEmpty()) refundMaterial(player, extracted);
        return ItemStack.EMPTY;
    }

    @NotNull
    @Override
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level,
                                                    @NotNull BlockEntity be) {
        if (!(be instanceof BlockIronFurnaceTileBase current)) {
            return failObservation("Iron Furnace block entity replaced");
        }
        if (validateMachine(current, recipe).state() != PreparationState.READY) {
            return failObservation("Iron Furnace mode changed during crafting");
        }
        if (current != furnace) return failObservation("Iron Furnace block entity replaced");
        return physicalState;
    }

    private boolean activeFurnace() {
        return level != null && pos != null && level.hasChunkAt(pos)
                && furnace != null && level.getBlockEntity(pos) == furnace
                && validateMachine(furnace, recipe).state() == PreparationState.READY;
    }

    private void transferAvailable(ServerLevel ignored) {
        if (!activeFurnace()) return;
        if (factoryMode) captureFactoryOutputs(furnace, completedBatchResults);
        else if (outputBatch() != null || queuedOperations > 0) {
            ItemStack actual = furnace.getItem(OUTPUT);
            if (actual.isEmpty()) return;
            if (outputBatch() == null && actual.getCount() < expectedOutputCount(activePhysicalOperations)) return;
            receivedPhysical += actual.getCount();
            receiveDirectOutput(actual.copy(), completedBatchResults);
            furnace.setItem(OUTPUT, ItemStack.EMPTY);
            furnace.setChanged();
        }
    }

    private int receivedPhysical;

    @Override public void advance(ServerLevel ignored) {
        if (activeFurnace()) physicalState = advanceBatch(furnace);
    }

    private CraftObservation advanceBatch(BlockIronFurnaceTileBase current) {
        if (factoryMode) {
            boolean anyWorking = false;
            boolean allDone = true;
            int expectedTotal = expectedOutputCount(activePhysicalOperations);
            int capturedTotal = 0;
            for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
                if (!ownedFactoryLanes[lane] || expectedFactoryOutputCounts[lane] <= 0) continue;
                int inputSlot = FACTORY_INPUT[lane];
                ItemStack input = current.getItem(inputSlot);
                ItemStack output = current.getItem(inputSlot + 6);
                boolean consumed = input.getCount() < initialFactoryInputCounts[lane];
                anyWorking |= current.factoryCookTime[lane] > 0 || consumed || !output.isEmpty();
                // A consumed input with an empty output slot is not a
                // successful lane completion.  In factory/rainbow mode the
                // output may be produced on a later tick; treating this state
                // as done allowed the first completed lanes to finish the
                // worker while the remaining lanes were still cooking.
                allDone &= capturedFactoryOutputCounts[lane]
                        >= expectedFactoryOutputCounts[lane];
                capturedTotal += capturedFactoryOutputCounts[lane];
            }
            observedWorking |= anyWorking;
            // Iron Furnaces can move a finished lane's output on a later tick,
            // and factory/rainbow implementations are not consistent about
            // which lane is flushed first. The aggregate count is the actual
            // completion contract for this physical batch; the per-lane check
            // remains useful for diagnostics but must not strand a completed
            // batch when slot timing differs.
            boolean aggregateDone = expectedTotal > 0 && capturedTotal >= expectedTotal;
            RSIntegrationMod.debug(
                    "[RSI-IronFurnaces] factory observation pos={} expectedTotal={} capturedTotal={} allLanesDone={} working={} queued={}",
                    pos, expectedTotal, capturedTotal, allDone, observedWorking, queuedOperations);
            boolean complete = outputBatch() != null ? receivedAndPhysicallyIdle(current)
                    : allDone || aggregateDone;
            if (!observedWorking || !complete) return workingObservation();
            if (queuedOperations <= 0) return doneObservation();
            if (production != null) production.finishBatch();
            clearActivePhysicalState();
            return startNextPhysicalBatch()
                    ? workingObservation()
                    : failObservation("Iron Furnace could not start the next physical batch");
        }
        int inSlot = INPUT;
        int outSlot = OUTPUT;
        ItemStack output = current.getItem(outSlot);
        ItemStack input = current.getItem(inSlot);
        if (!factoryMode && !input.isEmpty() && !current.isBurning()) {
            // Re-check fuel after the machine has started. Some tiers and
            // augments consume more burn time than the static estimate used at
            // dispatch, so a running batch must be able to top up in place.
            if (ensureFuel(Math.max(1, input.getCount()))) {
                current.setChanged();
                if (level != null && pos != null) {
                    level.sendBlockUpdated(pos, level.getBlockState(pos),
                            level.getBlockState(pos), 3);
                }
            } else {
                warnOnce("fuel-empty", "[RSI-IronFurnaces] Furnace fuel exhausted while inputs remain at {}", pos);
            }
        }
        boolean inputConsumed = inputPlaced && initialInputCount > 0 && input.getCount() < initialInputCount;
        if (inputConsumed) inputPlaced = false;
        if (current.isBurning() || inputConsumed) observedWorking = true;
        if (!observedWorking) return workingObservation();
        // Input consumption is not a completion signal for high-speed Iron
        // Furnaces: the machine can clear the input and publish the result on
        // the following tick. Require the actual output stack so the progress
        // panel cannot finish and collect before the product exists.
        boolean physicalDone;
        if (outputBatch() != null) {
            physicalDone = receivedAndPhysicallyIdle(current);
        } else physicalDone = receivedPhysical + output.getCount() >= expectedOutputCount(activePhysicalOperations);
        if (!physicalDone) return workingObservation();
        if (queuedOperations <= 0) return doneObservation();
        if (production != null) production.finishBatch();
        clearActivePhysicalState();
        return startNextPhysicalBatch()
                ? workingObservation()
                : failObservation("Iron Furnace could not start the next physical batch");
    }

    @Override
    protected boolean isMachineCraftFinished(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        return observeMachineCraft(level, be).phase() == CraftPhase.DONE;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferAvailable,
                player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract()));
    }

    private List<ItemStack> takeResults(@NotNull ServerPlayer player) {
        if (!refreshMachine()) return List.of();
        List<ItemStack> results = new ArrayList<>(completedBatchResults.size() + FACTORY_INPUT.length);
        for (ItemStack result : completedBatchResults) results.add(result.copy());
        completedBatchResults.clear();
        drainActivePhysicalResults(furnace, results);
        if (production != null) production.finishBatch();
        return results;
    }

    private void drainActivePhysicalResults(BlockIronFurnaceTileBase current,
                                            List<ItemStack> destination) {
        boolean changed = false;
        if (factoryMode) {
            captureFactoryOutputs(current, destination);
            for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
                if (!ownedFactoryLanes[lane] || initialFactoryInputCounts[lane] <= 0) continue;
                int inputSlot = FACTORY_INPUT[lane];
                if (!current.getItem(inputSlot).isEmpty()) {
                    current.setItem(inputSlot, ItemStack.EMPTY);
                    changed = true;
                }
            }
        } else {
            ItemStack result = current.getItem(OUTPUT).copy();
            if (!current.getItem(INPUT).isEmpty()) current.setItem(INPUT, ItemStack.EMPTY);
            if (!current.getItem(OUTPUT).isEmpty()) current.setItem(OUTPUT, ItemStack.EMPTY);
            receiveDirectOutput(result, destination);
            changed = true;
        }
        if (changed) {
            current.setChanged();
            if (level != null && pos != null) {
                level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
            }
        }
    }

    private void captureFactoryOutputs(BlockIronFurnaceTileBase current,
                                       List<ItemStack> destination) {
        boolean changed = false;
        for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
            // 通道所有权和实际投料决定收取范围，不能因预期计数已清零而漏掉迟到产物。
            if (!ownedFactoryLanes[lane] || initialFactoryInputCounts[lane] <= 0) continue;
            int outputSlot = FACTORY_INPUT[lane] + 6;
            ItemStack output = current.getItem(outputSlot);
            if (output.isEmpty()) continue;
            ItemStack captured = output.copy();
            capturedFactoryOutputCounts[lane] += captured.getCount();
            RSIntegrationMod.debug("[RSI-IronFurnaces] captured factory output lane={} slot={} count={}",
                    lane, outputSlot, captured.getCount());
            current.setItem(outputSlot, ItemStack.EMPTY);
            receiveDirectOutput(captured, destination);
            changed = true;
        }
        if (changed) {
            current.setChanged();
            if (level != null && pos != null) {
                level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
            }
        }
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (recipe == null || level == null) return null;
        ItemStack result = recipe.getResultItem(level.registryAccess()).copy();
        return result.isEmpty() ? null
                : new ExpectedProduction(result, expectedOutputCount(plannedOperations));
    }

    @Override
    public void releasePreparationResources() {
        // AbstractBatchDelegate invokes this before physical failure cleanup.
        // Keep active lane ownership until clearMachineState can remove the
        // inputs; discarded preparation probes have not placed anything yet.
        if (!inputPlaced) releaseFactoryLease();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (!(be instanceof BlockIronFurnaceTileBase current)) {
            releaseFactoryLease();
            clearInternalBatchState();
            resetState();
            return;
        }
        // Refund physical slots only when no ledger will cover them. `player == null`
        // is not sufficient: terminate() nulls the player under SILENT_REFUND, and
        // that policy still refunds the ledger — doing both duplicates the material.
        boolean refundPhysical = player == null && !usingSharedLedger;
        List<ItemStack> recoveredInputs = new ArrayList<>();
        if (!queuedMaterial.isEmpty() && queuedOperations > 0) {
            recoveredInputs.add(queuedMaterial.copyWithCount(queuedOperations));
        }
        if (factoryMode) {
            for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
                if (!ownedFactoryLanes[lane]) continue;
                int inSlot = FACTORY_INPUT[lane];
                ItemStack input = current.getItem(inSlot);
                if (!input.isEmpty() && ItemStack.isSameItemSameTags(input, queuedMaterial)) {
                    int owned = Math.min(input.getCount(), initialFactoryInputCounts[lane]);
                    ItemStack recovered = input.copyWithCount(owned);
                    ItemStack retained = input.copy();
                    retained.shrink(owned);
                    current.setItem(inSlot, retained.isEmpty() ? ItemStack.EMPTY : retained);
                    recoveredInputs.add(recovered);
                    if (refundPhysical) refund(recovered);
                }
            }
            inputPlaced = false;
        } else if (inputPlaced) {
            int inSlot = INPUT;
            ItemStack input = current.getItem(inSlot);
            if (!input.isEmpty() && ItemStack.isSameItemSameTags(input, queuedMaterial)) {
                int owned = Math.min(input.getCount(), initialInputCount);
                ItemStack recovered = input.copyWithCount(owned);
                ItemStack retained = input.copy();
                retained.shrink(owned);
                current.setItem(inSlot, retained.isEmpty() ? ItemStack.EMPTY : retained);
                recoveredInputs.add(recovered);
                if (refundPhysical) refund(recovered);
            }
            inputPlaced = false;
        }
        recordFailureRecoveredInputs(recoveredInputs);
        refundFuel(current);
        current.setChanged();
        releaseFactoryLease();
        clearInternalBatchState();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        releaseFactoryLease();
        clearInternalBatchState();
        resetState();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (refreshMachine()) refundFuel(furnace);
        releaseFactoryLease();
        clearInternalBatchState();
        resetState();
    }

    private void refundFuel(BlockIronFurnaceTileBase current) {
        ItemStack fuel = current.getItem(FUEL);
        if (fuel.isEmpty() || BlockIronFurnaceTileBase.getBurnTime(fuel, current.recipeType) <= 0) return;
        if (!initialFuel.isEmpty() && !ItemStack.isSameItemSameTags(initialFuel, fuel)) return;
        int owned = Math.min(fuel.getCount(), suppliedFuelCount);
        if (owned <= 0) return;
        ItemStack refund = fuel.copyWithCount(owned);
        ItemStack retained = fuel.copy();
        retained.shrink(owned);
        current.setItem(FUEL, retained.isEmpty() ? ItemStack.EMPTY : retained);
        refund(refund);
    }

    private void refund(ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack leftover = insertIntoStorage(player, stack, false);
        if (player != null) {
            if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
        } else if (!leftover.isEmpty()) {
            if (level != null && pos != null) Block.popResource(level, pos, leftover.copy());
        }
    }

    @NotNull
    @Override
    public BlockPos getMachinePos() {
        return pos;
    }

    private int findFactorySlot(BlockIronFurnaceTileBase f) {
        for (int i = 0; i < FACTORY_INPUT.length; i++)
            if (f.getItem(FACTORY_INPUT[i]).isEmpty() && f.getItem(FACTORY_INPUT[i] + 6).isEmpty()) return i;
        return -1;
    }

    private int reserveFactorySlot(String key, BlockIronFurnaceTileBase f) {
        boolean[] leases = FACTORY_LEASES.computeIfAbsent(key, ignored -> new boolean[FACTORY_INPUT.length]);
        boolean[] enabled = IronFactoryLanePlan.enabledLanes(f.getTier());
        synchronized (leases) {
            for (int i = 0; i < FACTORY_INPUT.length; i++) {
                if (enabled[i] && !leases[i] && f.getItem(FACTORY_INPUT[i]).isEmpty()
                        && f.getItem(FACTORY_INPUT[i] + 6).isEmpty()) {
                    leases[i] = true;
                    ownedFactoryLanes[i] = true;
                    return i;
                }
            }
        }
        return -1;
    }

    private boolean ensureFactoryLeases(int required) {
        if (!factoryMode || furnace == null || factoryLeaseKey == null
                || required <= 0 || required > batchProfile().laneCount()) return false;
        boolean[] enabled = IronFactoryLanePlan.enabledLanes(furnace.getTier());
        for (int lane = 0; lane < ownedFactoryLanes.length; lane++) {
            if (ownedFactoryLanes[lane] && !enabled[lane]) return false;
        }
        while (ownedFactoryLaneCount() < required) {
            if (reserveFactorySlot(factoryLeaseKey, furnace) < 0) return false;
        }
        return true;
    }

    static int cookingTicks(int tierCookTicks, int recipeCookTicks,
                            boolean speedAugment, boolean fuelAugment) {
        // 对齐更多熔炉的 getSpeed()/getCookTime()，按本次配方换算等级速度。
        int ticks = (int) Math.max(1.0, tierCookTicks / (200.0 / recipeCookTicks));
        if (speedAugment) ticks = Math.max(1, ticks / 2);
        if (fuelAugment) ticks = (int) Math.min(Integer.MAX_VALUE, (ticks * 5L + 3L) / 4L);
        return ticks;
    }

    private int effectiveFuelTicks(ItemStack fuel, int cookTicks,
                                   boolean speedAugment, boolean fuelAugment) {
        int rawBurn = BlockIronFurnaceTileBase.getBurnTime(fuel, furnace.recipeType);
        return effectiveFuelTicks(rawBurn, cookTicks, speedAugment, fuelAugment);
    }

    static int effectiveFuelTicks(int rawBurn, int cookTicks,
                                  boolean speedAugment, boolean fuelAugment) {
        // 4.1.6 的 tick() 在按加工时间缩放后，还会将速度升级的燃烧时间减半，
        // 或将燃料升级的燃烧时间翻倍；这与加工时间自身的升级倍率分别生效。
        return effectiveFuelTicks(rawBurn, cookTicks, fuelAugment ? 2 : 1, speedAugment ? 2 : 1);
    }

    static int effectiveFuelTicks(int rawBurn, int cookTicks, int multiplier, int divisor) {
        if (rawBurn <= 0 || cookTicks <= 0 || multiplier <= 0 || divisor <= 0) return 0;
        long scaled = (long) rawBurn * cookTicks / 200L;
        scaled = scaled * multiplier / divisor;
        return (int) Math.min(Integer.MAX_VALUE, scaled);
    }

    private int laneInputCapacity() {
        if (recipe == null || level == null || furnace == null) return 1;
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result.isEmpty() || result.getCount() <= 0) return 1;
        int outputCapacity = result.getMaxStackSize() / result.getCount();
        int inputCapacity = recipe.getIngredients().isEmpty() ? 64
                : Arrays.stream(recipe.getIngredients().get(0).getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .mapToInt(ItemStack::getMaxStackSize)
                .min().orElse(64);
        int safeCapacity = Math.max(1, Math.min(64, Math.min(furnace.getMaxStackSize(),
                Math.min(outputCapacity, inputCapacity))));
        if (!rainbowMode && !ironInputBufferEnabled()) return 1;
        if (!rainbowMode) {
            safeCapacity = Math.min(safeCapacity,
                    Math.max(1, RSIntegrationConfig.IRON_FURNACE_INPUT_BUFFER_LIMIT.get()));
        }
        return safeCapacity;
    }

    private boolean ironInputBufferEnabled() {
        return rainbowMode || RSIntegrationConfig.ENABLE_IRON_FURNACE_INPUT_BUFFER.get();
    }

    private int ownedFactoryLaneCount() {
        int count = 0;
        for (boolean owned : ownedFactoryLanes) if (owned) count++;
        return count;
    }

    private int findOwnedEmptyFactoryLane() {
        for (int lane = 0; lane < FACTORY_INPUT.length; lane++) {
            if (ownedFactoryLanes[lane]
                    && initialFactoryInputCounts[lane] == 0
                    && furnace.getItem(FACTORY_INPUT[lane]).isEmpty()
                    && furnace.getItem(FACTORY_INPUT[lane] + 6).isEmpty()) return lane;
        }
        return -1;
    }

    private int expectedOutputCount(int operations) {
        if (recipe == null || level == null || operations <= 0) return 0;
        ItemStack result = recipe.getResultItem(level.registryAccess());
        return result.isEmpty() ? 0 : result.getCount() * operations;
    }

    private void releaseFactoryLease() {
        if (factoryLeaseKey == null) return;
        boolean[] leases = FACTORY_LEASES.get(factoryLeaseKey);
        if (leases != null) synchronized (leases) {
            for (int i = 0; i < ownedFactoryLanes.length; i++) {
                if (ownedFactoryLanes[i]) leases[i] = false;
                ownedFactoryLanes[i] = false;
            }
            boolean empty = true;
            for (boolean lease : leases) empty &= !lease;
            if (empty) FACTORY_LEASES.remove(factoryLeaseKey, leases);
        }
        factoryLeaseKey = null;
        factorySlot = -1;
        Arrays.fill(initialFactoryInputCounts, 0);
        Arrays.fill(expectedFactoryOutputCounts, 0);
        Arrays.fill(capturedFactoryOutputCounts, 0);
    }

    private void rollbackActiveFactoryPlacement(BlockIronFurnaceTileBase f) {
        for (int i = 0; i < ownedFactoryLanes.length; i++) {
            if (!ownedFactoryLanes[i] || initialFactoryInputCounts[i] <= 0) continue;
            f.setItem(FACTORY_INPUT[i], ItemStack.EMPTY);
        }
        clearActivePhysicalState();
        f.setChanged();
    }

    private void clearActivePhysicalState() {
        inputPlaced = false;
        initialInputCount = 0;
        activePhysicalOperations = 0;
        observedWorking = false;
        factorySlot = -1;
        Arrays.fill(initialFactoryInputCounts, 0);
        Arrays.fill(expectedFactoryOutputCounts, 0);
        Arrays.fill(capturedFactoryOutputCounts, 0);
    }

    private void clearInternalBatchState() {
        clearActivePhysicalState();
        queuedMaterial = ItemStack.EMPTY;
        queuedOperations = 0;
        plannedOperations = 1;
        plannedFactoryLanes = 1;
        completedBatchResults.clear();
    }

}
