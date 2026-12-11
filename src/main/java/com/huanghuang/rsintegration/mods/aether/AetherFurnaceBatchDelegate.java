package com.huanghuang.rsintegration.mods.aether;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.MachineSlotExtraction;
import com.huanghuang.rsintegration.crafting.service.MachineSlotOwnershipPolicy;
import com.huanghuang.rsintegration.crafting.service.ReceivingMachineDelegate;
import com.huanghuang.rsintegration.crafting.service.SlotOutputReception;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.AbstractFurnaceAccessor;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Batch delegate for Aether furnace-type machines (Freezer, Incubator, Altar).
 * Freezer/Altar use slots 0=INPUT / 1=FUEL / 2=OUTPUT; Incubator uses 0=INPUT / 1=FUEL (no output slot).
 * All three use machine-specific fuel maps rather than vanilla {@link ForgeHooks#getBurnTime}.
 */
public final class AetherFurnaceBatchDelegate extends ReceivingMachineDelegate {

    private static final TagKey<Item> SAVE_NBT_IN_RECIPE = TagKey.create(
            Registries.ITEM, new ResourceLocation("aether", "save_nbt_in_recipe"));
    private static final String[] ASSEMBLE_NAMES = {"assemble", "m_5874_"};
    private static final String[] RESULT_NAMES = {"getResultItem", "m_8043_"};

    enum FuelFamily {
        FREEZER("freezing", "FreezingRecipe",
                "com.aetherteam.aether.blockentity.FreezerBlockEntity",
                "getFreezingMap", "aether:icestone",
                Map.of("aether:icestone", 400, "aether:icestone_slab", 200,
                        "aether:icestone_stairs", 400, "aether:icestone_wall", 400)),
        ALTAR("enchanting", "EnchantingRecipe",
                "com.aetherteam.aether.blockentity.AltarBlockEntity",
                "getEnchantingMap", "aether:ambrosium_shard",
                Map.of("aether:ambrosium_shard", 250, "aether:ambrosium_block", 2500)),
        INCUBATOR("incubating", "IncubationRecipe",
                "com.aetherteam.aether.blockentity.IncubatorBlockEntity",
                "getIncubatingMap", "aether:ambrosium_torch",
                Map.of("aether:ambrosium_torch", 500));

        private final String recipePrefix;
        private final String recipeClass;
        private final String blockEntityClass;
        private final String fuelMapMethod;
        private final String preferredItemId;
        private final Map<String, Integer> fallbackFuel;

        FuelFamily(String recipePrefix, String recipeClass, String blockEntityClass,
                   String fuelMapMethod, String preferredItemId, Map<String, Integer> fallbackFuel) {
            this.recipePrefix = recipePrefix;
            this.recipeClass = recipeClass;
            this.blockEntityClass = blockEntityClass;
            this.fuelMapMethod = fuelMapMethod;
            this.preferredItemId = preferredItemId;
            this.fallbackFuel = fallbackFuel;
        }

        boolean matchesRecipe(Recipe<?> recipe) {
            if (recipe == null) return false;
            if (this == ALTAR && AetherRecipeHandler.isAltarRepair(recipe)) return true;
            String name = recipe.getClass().getSimpleName();
            return recipeClass.equals(name) || name.toLowerCase().contains(recipePrefix);
        }
    }

    record FuelChoice(Item item, int burnDuration, int requiredItems) {}

    record BatchInput(ItemStack stack, int operations) {}

    private record FuelFillResult(boolean ready, ItemStack inserted) {
        private static final FuelFillResult FAILED = new FuelFillResult(false, ItemStack.EMPTY);
        private static FuelFillResult ready(ItemStack inserted) {
            return new FuelFillResult(true, inserted == null ? ItemStack.EMPTY : inserted);
        }
    }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private boolean isIncubator;
    @Nullable private BlockEntity leasedInventory;
    private final SlotOutputReception slotOutput = new SlotOutputReception();
    private ItemStack baselineFuel = ItemStack.EMPTY;
    private ItemStack suppliedInput = ItemStack.EMPTY;
    private int suppliedInputCount;
    private ItemStack suppliedFuel = ItemStack.EMPTY;
    private int suppliedFuelCount;
    private int plannedOperations = 1;
    private int activeOperations = 1;
    private int receptionIdleTicks;
    private long lastReceptionIdleTick = Long.MIN_VALUE;

    // ── Output reception eligibility ──────────────────────────────

    @Override
    public boolean acceptsFixedOutput() {
        if (isIncubator || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)
                || !inheritsFixedCookingOutput(recipe)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        return be instanceof AbstractFurnaceBlockEntity && be instanceof AbstractFurnaceAccessor
                && fixedFurnaceResources(recipe, resultItem());
    }

    static boolean fixedFurnaceResources(Recipe<?> recipe, ItemStack result) {
        if (result.isEmpty() || result.is(SAVE_NBT_IN_RECIPE)) return false;
        boolean hasInput = false;
        for (Ingredient ingredient : recipe.getIngredients()) {
            for (ItemStack input : ingredient.getItems()) {
                if (input.isEmpty()) continue;
                hasInput = true;
                if (!fixedFurnaceInput(input, result)) return false;
            }
        }
        return hasInput;
    }

    private static boolean fixedFurnaceInput(ItemStack input, ItemStack result) {
        return !input.hasCraftingRemainingItem() && !ItemStack.isSameItem(input, result);
    }

    /** 只接受继承原版固定产物实现的炉配方；修复、动态 NBT 组装等覆盖实现暂不接管。 */
    static boolean inheritsFixedCookingOutput(@Nullable Recipe<?> recipe) {
        return recipe instanceof AbstractCookingRecipe
                && inheritsCookingMethod(recipe, ASSEMBLE_NAMES, Container.class, RegistryAccess.class)
                && inheritsCookingMethod(recipe, RESULT_NAMES, RegistryAccess.class);
    }

    private static boolean inheritsCookingMethod(Recipe<?> recipe, String[] names, Class<?>... parameters) {
        for (String name : names) {
            Method method = Reflect.findMethod(recipe.getClass(), name, parameters);
            if (method != null) return method.getDeclaringClass() == AbstractCookingRecipe.class;
        }
        return false;
    }

    private void prepareFurnaceOutputBatch(int operations) {
        if (!acceptsFixedOutput()) return;
        receptionIdleTicks = 0;
        lastReceptionIdleTick = Long.MIN_VALUE;
        ItemStack result = resultItem();
        long amount = (long) result.getCount() * operations;
        prepareOutputBatch(List.of(new TaskOutputReception.Demand("aether:furnace:output",
                TaskOutputReception.resource(result), amount, amount)));
    }

    private boolean receivedAndPhysicallyIdle(AbstractFurnaceBlockEntity furnace) {
        boolean idle = furnace == leasedInventory && furnace.getItem(0).isEmpty()
                && furnace instanceof AbstractFurnaceAccessor timer
                && timer.rsi$getCookingProgress() <= 0;
        long tick = myLevel.getGameTime();
        if (!idle) receptionIdleTicks = 0;
        else if (tick != lastReceptionIdleTick) receptionIdleTicks = Math.min(2, receptionIdleTicks + 1);
        lastReceptionIdleTick = tick;
        var batch = outputBatch();
        return receptionIdleTicks >= 2 && (slotOutput.hasCapturedOutput() || batch != null && batch.complete());
    }

    // ── Validation & planning ─────────────────────────────────────

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        resetInventoryOwnership();

        BlockEntity be = level.getBlockEntity(pos);
        this.isIncubator = be != null && be.getClass().getName().endsWith(".IncubatorBlockEntity");
        if (be == null) return false;
        if (!validateMachineForRecipe(be, found)) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.aether.error.machine_type_mismatch",
                    found.getClass().getSimpleName(), be.getClass().getSimpleName()));
            return false;
        }
        IItemHandler inventory = getInventory(be);
        if (inventory == null || inventory.getSlots() < (isIncubator ? 2 : 3)
                || !inventory.getStackInSlot(0).isEmpty()) return false;

        RsiCore.LOGGER.debug("[RSI-Batch-Aether] validateAndInit OK: recipe={} isIncubator={}", recipeId, isIncubator);
        return true;
    }

    private static boolean validateMachineForRecipe(BlockEntity be, Recipe<?> recipe) {
        String recipeName = recipe.getClass().getSimpleName().toLowerCase();
        String beName = be.getClass().getSimpleName().toLowerCase();
        if (recipeName.contains("freezable") && !beName.contains("freezer")) return false;
        if (recipeName.contains("incubat") && !beName.contains("incubator")) return false;
        return !recipeName.contains("enchant") || beName.contains("altar");
    }

    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }

    List<IngredientSpec> recipeSlots() {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null ? handler.getIngredients(recipe) : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (!supportsInputBuffer()) return Math.max(0, Math.min(1, remainingOperations));
        plannedOperations = inputBufferPlan(remainingOperations).operations();
        return plannedOperations;
    }

    @Override public void prepareGraphBatch(int executions) { plannedOperations = Math.max(1, executions); }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        int capacity = supportsInputBuffer() ? inputBufferPlan(Math.max(1, totalOperations)).operations() : 1;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, Math.max(1, capacity));
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        int base = Math.max(1, configuredLimit);
        return supportsInputBuffer() ? Math.max(base, configOr(RSIntegrationConfig.AETHER_FURNACE_INPUT_BUFFER_LIMIT, 64)) : base;
    }

    @Override public boolean expandsFlatBatchOperationLimit() { return supportsInputBuffer(); }

    @Override
    public boolean supportsInputBuffer() {
        if (!configOr(RSIntegrationConfig.ENABLE_AETHER_FURNACE_INPUT_BUFFER, true)
                || isIncubator || recipe == null || myLevel == null
                || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 1) return false;
        IngredientSpec input = specs.get(0);
        return input != null && !input.isEmpty() && input.role() == DemandRole.CONSUMED
                && input.count() > 0 && !resultItem().isEmpty() && !ingredientPrototype(input).isEmpty();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null || handler.getSlots() < 3) return InputBufferContract.none();
        IngredientSpec input = recipeSlots().get(0);
        ItemStack prototype = ingredientPrototype(input);
        ItemStack output = resultItem();
        int inputCapacity = Math.min(handler.getSlotLimit(0), prototype.getMaxStackSize());
        int outputCapacity = Math.min(handler.getSlotLimit(2), output.getMaxStackSize());
        int operations = Math.min(
                bufferedOperationCapacity(configOr(RSIntegrationConfig.AETHER_FURNACE_INPUT_BUFFER_LIMIT, 64),
                        input.count(), inputCapacity, output.getCount(), outputCapacity),
                fuelBufferOperationCapacity(be, handler));
        if (operations <= 0) return InputBufferContract.none();
        return new InputBufferContract(operations,
                List.of(new InputBufferContract.InputSlot("slot:0", 0, prototype, input.count(),
                        inputCapacity, input.consumption())),
                List.of(outputPort(output)));
    }

    private int fuelBufferOperationCapacity(BlockEntity be, IItemHandler handler) {
        int burnUnitsPerOperation = (int) Math.min(Integer.MAX_VALUE,
                RecipeConsumption.estimatedFuelBurnUnits(recipe, 1));
        int minimumBurnDuration = fuelMap(fuelFamilyForMachine(be)).values().stream()
                .filter(d -> d != null && d > 0).mapToInt(Integer::intValue).min().orElse(0);
        if (burnUnitsPerOperation <= 0 || minimumBurnDuration <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE,
                (long) handler.getSlotLimit(1) * minimumBurnDuration / burnUnitsPerOperation);
    }

    @Override public InputBufferPlan inputBufferPlan(int requestedOperations) { return inputBufferContract().plan(requestedOperations); }

    // ── Execution start ───────────────────────────────────────────

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player,
                                          @NotNull InputBufferPlan plan,
                                          @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled() || plan.inputs().size() != 1) return false;
        InputBufferPlan.InputSlot input = plan.inputs().get(0);
        IngredientSpec spec = recipeSlots().get(0);
        long required = (long) spec.count() * plan.operations();
        if (!"slot:0".equals(input.entryId()) || input.slot() != 0
                || input.consumption().reusableWithinWorkerBatch()
                || input.perOperation() != spec.count()
                || required > Integer.MAX_VALUE || input.stack().getCount() != (int) required) return false;
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        return startPreparedOperationImpl(player, List.of(input.stack().copy()), true);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            if (!hasStorageAccess()) return false;
            ledger.setStorageEndpoint(storageEndpoint());
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            this.usingSharedLedger = false;
            if (!startPreparedOperationImpl(player, materials, false)) {
                for (ItemStack mat : materials) if (!mat.isEmpty()) insertIntoStorage(player, mat, false);
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        return startPreparedOperationImpl(player, materials, true);
    }

    private boolean startPreparedOperationImpl(ServerPlayer player, List<ItemStack> materials, boolean shared) {
        this.player = player;
        this.usingSharedLedger = shared;
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null) {
            RsiCore.LOGGER.warn("[RSI-Batch-Aether] No BE at {}", myPos);
            return false;
        }
        IItemHandler handler = getInventory(be);
        if (handler == null) {
            RsiCore.LOGGER.warn("[RSI-Batch-Aether] No IItemHandler at {}", myPos);
            return false;
        }
        if (!acquireInventory(be, handler)) return false;

        List<IngredientSpec> inputSpecs = recipeSlots();
        if (inputSpecs == null || inputSpecs.size() != 1) return abortInventoryLease();
        IngredientSpec inputSpec = inputSpecs.get(0);
        int inputCapacity = Math.min(handler.getSlotLimit(0), ingredientPrototype(inputSpec).getMaxStackSize());
        BatchInput batchInput = mergeBatchInput(
                materials, plannedOperations, inputSpec, inputCapacity, fuelMap(fuelFamilyForMachine(be)).keySet());
        if (batchInput == null) return abortInventoryLease();
        ItemStack toInsert = batchInput.stack();
        if (production != null && !fixedFurnaceInput(toInsert, resultItem())) return abortInventoryLease();
        if (!handler.insertItem(0, toInsert, true).isEmpty()) return abortInventoryLease();

        forceMachineChunk(myLevel, myPos, true);
        prepareFurnaceOutputBatch(batchInput.operations());
        ItemStack remainder = handler.insertItem(0, toInsert, false);
        suppliedInput = toInsert.copyWithCount(1);
        suppliedInputCount = toInsert.getCount() - remainder.getCount();
        if (!remainder.isEmpty()) {
            rollbackPreparedStart(be, remainder);
            return false;
        }
        plannedOperations = batchInput.operations();
        activeOperations = batchInput.operations();

        long requiredBurnUnits = RecipeConsumption.estimatedFuelBurnUnits(recipe, Math.max(1, activeOperations));
        FuelFillResult fuelFill = fillFuelSlot(be, handler, player, requiredBurnUnits);
        if (!fuelFill.inserted().isEmpty()) {
            suppliedFuel = fuelFill.inserted().copyWithCount(1);
            suppliedFuelCount += fuelFill.inserted().getCount();
        }
        if (!fuelFill.ready()) {
            rollbackPreparedStart(be, ItemStack.EMPTY);
            return false;
        }

        if (production != null) production.activate();
        be.setChanged();
        markCraftStarted();
        RsiCore.LOGGER.debug("[RSI-Batch-Aether] Materials inserted at {}, waiting for cooking", myPos);
        return true;
    }

    private boolean abortInventoryLease() {
        resetInventoryOwnership();
        return false;
    }

    @Nullable
    static BatchInput mergeBatchInput(List<ItemStack> materials, int operations, IngredientSpec inputSpec,
                                      int inputCapacity, Set<Item> allowedExtras) {
        if (materials == null || materials.isEmpty() || operations <= 0
                || inputSpec == null || inputSpec.isEmpty()
                || inputSpec.count() <= 0 || inputCapacity <= 0) return null;
        long required = (long) inputSpec.count() * operations;
        if (required <= 0L || required > inputCapacity || required > Integer.MAX_VALUE) return null;

        ItemStack merged = ItemStack.EMPTY;
        long total = 0L;
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) continue;
            if (!inputSpec.ingredient().test(material)) {
                if (allowedExtras != null && allowedExtras.contains(material.getItem())) continue;
                return null;
            }
            if (merged.isEmpty()) {
                merged = material.copy();
                total = material.getCount();
            } else {
                if (!ItemStack.isSameItemSameTags(merged, material)) return null;
                total += material.getCount();
                if (total > Integer.MAX_VALUE) return null;
            }
        }
        return merged.isEmpty() || total != required ? null : new BatchInput(merged.copyWithCount((int) total), operations);
    }

    // ── Observation, collection & lifecycle ───────────────────────

    @Override
    @NotNull
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        if (be != leasedInventory) return failObservation("Aether furnace block entity replaced");
        if (outputBatch() != null && be instanceof AbstractFurnaceBlockEntity furnace) {
            return receivedAndPhysicallyIdle(furnace) ? doneObservation() : workingObservation();
        }
        return super.observeMachineCraft(level, be);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (outputBatch() != null) return observeMachineCraft(level, be).phase() == CraftPhase.DONE;
        if (be instanceof AbstractFurnaceBlockEntity furnace) return furnace.getItem(0).isEmpty();
        IItemHandler handler = getInventory(be);
        return handler == null || handler.getStackInSlot(0).isEmpty();
    }

    private void transferAvailable(ServerLevel playerLevel) {
        if (outputBatch() == null || outputBatch().closed() || myLevel == null || !myLevel.hasChunkAt(myPos)) return;
        if (myLevel.getBlockEntity(myPos) instanceof AbstractFurnaceBlockEntity furnace && furnace == leasedInventory) {
            collectFurnaceOutput(furnace, production::hold);
        }
    }

    @Override
    public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferAvailable, this::collectFinishedOutput);
    }

    private OperationOutputSource.Handoff collectFinishedOutput(ServerPlayer player) {
        List<ItemStack> accepted = new ArrayList<>();
        if (myLevel.hasChunkAt(myPos) && myLevel.getBlockEntity(myPos) instanceof AbstractFurnaceBlockEntity furnace) {
            collectFurnaceOutput(furnace, stack -> receiveDirectOutput(stack, accepted));
        }
        if (production != null) production.finishBatch();
        return slotOutput.finish(accepted, outputContract());
    }

    private void collectFurnaceOutput(AbstractFurnaceBlockEntity furnace, Consumer<ItemStack> accept) {
        slotOutput.receive(extractOutput(furnace), getExpectedProduction(), this::matchesOutputIdentity,
                accept, stack -> returnPhysicalItem(player, stack));
    }

    private List<ItemStack> extractOutput(AbstractFurnaceBlockEntity furnace) {
        if (isIncubator || furnace != leasedInventory || furnace.isRemoved()) return List.of();
        IItemHandler inventory = getInventory(furnace);
        if (inventory == null) return List.of();
        List<ItemStack> result = MachineSlotExtraction.extractVisibleContents(inventory, 2);
        if (!result.isEmpty()) furnace.setChanged();
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        if (be == leasedInventory && !be.isRemoved()) {
            if (be instanceof AbstractFurnaceBlockEntity furnace) {
                for (ItemStack stack : extractOutput(furnace)) returnPhysicalItem(this.player, stack);
            }
            ItemStack recovered = removeOwnedInput(be, !usingSharedLedger);
            if (!recovered.isEmpty()) recoveredInputs.add(recovered);
            if (be instanceof AbstractFurnaceBlockEntity furnace) furnace.setChanged();
            refundLeftoverFuel(be);
        }
        recordFailureRecoveredInputs(recoveredInputs);
        resetInventoryOwnership();
        forceMachineChunk(myLevel, myPos, false);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        resetInventoryOwnership();
        resetState();
    }

    private void rollbackPreparedStart(BlockEntity be, ItemStack uninserted) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        if (!uninserted.isEmpty()) recoveredInputs.add(uninserted.copy());
        ItemStack recovered = removeOwnedInput(be, false);
        if (!recovered.isEmpty()) recoveredInputs.add(recovered);
        recordFailureRecoveredInputs(recoveredInputs);
        refundLeftoverFuel(be);
        resetInventoryOwnership();
        forceMachineChunk(myLevel, myPos, false);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (production != null) production.finishBatch();
        forceMachineChunk(myLevel, myPos, false);
        if (myLevel.hasChunkAt(myPos)) {
            BlockEntity be = myLevel.getBlockEntity(myPos);
            if (be != null) refundLeftoverFuel(be);
        }
        resetInventoryOwnership();
        resetState();
    }

    @Override public BlockPos getMachinePos() { return myPos; }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (isIncubator || recipe == null || myLevel == null) return null;
        ItemStack result = resultItem();
        if (result.isEmpty()) return null;
        long count = (long) result.getCount() * Math.max(1, activeOperations);
        return count > Integer.MAX_VALUE ? null : new ExpectedProduction(result, (int) count);
    }

    @Override
    public OutputContract outputContract() {
        if (!supportsInputBuffer() && !acceptsFixedOutput()) return OutputContract.none();
        ItemStack result = resultItem();
        return result.isEmpty() ? OutputContract.none() : new OutputContract(List.of(outputPort(result)));
    }

    private static OutputContract.Port outputPort(ItemStack output) {
        return new OutputContract.Port("aether:furnace:output", 2, output, output.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT);
    }

    // ── Plan warnings & static fuel policy ────────────────────────

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim,
                                                  @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (recipe.getClass().getSimpleName().equals("IncubationRecipe")) {
            warnings.add(Component.translatable("rsi.aether.incubation_warning"));
        }
        warnings.add(Component.translatable("rsi.aether.fuel_warning"));
        return warnings;
    }

    /** 为目标 Aether 机器补充一个实际可用的燃料候选。 */
    public static void addFuelIfNeeded(@Nullable String recipeModTypeId,
                                       Recipe<?> recipe,
                                       Map<Item, Long> itemAvailable,
                                       Map<Item, Ingredient> itemSource,
                                       Map<Item, Long> neededCounts,
                                       int repeatCount) {
        if (!isAetherMachineType(recipeModTypeId) || recipe == null) return;
        FuelFamily family = fuelFamilyForRecipe(recipe);
        if (family == null) return;
        FuelChoice choice = chooseFuel(fuelMap(family), itemAvailable, preferredFuelItem(family),
                RecipeConsumption.estimatedFuelBurnUnits(recipe, repeatCount));
        if (choice == null) return;
        neededCounts.merge(choice.item(), (long) choice.requiredItems(), SaturatingLongMath::signedAdd);
        itemSource.putIfAbsent(choice.item(), Ingredient.of(choice.item()));
    }

    static boolean isAetherMachineType(@Nullable String recipeModTypeId) {
        return "aether".equals(recipeModTypeId) || (recipeModTypeId != null && recipeModTypeId.startsWith("aether_"));
    }

    static int fuelAmountForRecipe(Recipe<?> recipe, int repeatCount) {
        FuelFamily family = fuelFamilyForRecipe(recipe);
        if (family == null) return 0;
        FuelChoice choice = chooseFuel(fuelMap(family), Map.of(), preferredFuelItem(family),
                RecipeConsumption.estimatedFuelBurnUnits(recipe, repeatCount));
        return choice == null ? 0 : choice.requiredItems();
    }

    @Nullable
    static FuelFamily fuelFamilyForRecipe(Recipe<?> recipe) {
        if (recipe == null) return null;
        for (FuelFamily family : FuelFamily.values()) {
            if (family.matchesRecipe(recipe)) return family;
        }
        return null;
    }

    static Map<Item, Integer> fuelMap(FuelFamily family) {
        if (family == null) return Map.of();
        Class<?> type = Reflect.forName(family.blockEntityClass).orElse(null);
        Method getter = type == null ? null : Reflect.findMethod(type, family.fuelMapMethod, new Class<?>[0]);
        if (getter != null) {
            try {
                @SuppressWarnings("unchecked")
                Map<Item, Integer> live = (Map<Item, Integer>) getter.invoke(null);
                if (live != null) return Map.copyOf(live);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.debug("[RSI-Batch-Aether] {} fuel map probe failed", family.name(), failure);
            }
        }
        return fallbackFuelMap(family);
    }

    private static Map<Item, Integer> fallbackFuelMap(FuelFamily family) {
        Map<Item, Integer> fallback = new HashMap<>();
        family.fallbackFuel.forEach((itemId, duration) -> {
            Item item = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(itemId));
            if (item != null && item != Items.AIR && duration > 0) fallback.put(item, duration);
        });
        return Map.copyOf(fallback);
    }

    @Nullable
    static FuelChoice chooseFuel(Map<Item, Integer> fuelMap, Map<Item, Long> available,
                                 @Nullable Item preferred, long requiredBurnUnits) {
        if (fuelMap == null || fuelMap.isEmpty() || requiredBurnUnits <= 0L) return null;
        List<FuelChoice> candidates = fuelMap.entrySet().stream()
                .filter(e -> e.getKey() != null && e.getKey() != Items.AIR && e.getValue() != null && e.getValue() > 0)
                .map(e -> new FuelChoice(e.getKey(), e.getValue(), requiredItems(requiredBurnUnits, e.getValue())))
                .sorted(Comparator.comparing(c -> BuiltInRegistries.ITEM.getKey(c.item()).toString()))
                .toList();
        if (candidates.isEmpty()) return null;

        Comparator<FuelChoice> practical = Comparator
                .comparingInt(FuelChoice::requiredItems)
                .thenComparingInt(c -> c.item().equals(preferred) ? 0 : 1)
                .thenComparing(c -> BuiltInRegistries.ITEM.getKey(c.item()).toString());
        FuelChoice affordable = candidates.stream()
                .filter(c -> available.getOrDefault(c.item(), 0L) >= c.requiredItems())
                .min(practical).orElse(null);
        if (affordable != null) return affordable;

        FuelChoice partial = candidates.stream()
                .filter(c -> available.getOrDefault(c.item(), 0L) > 0L)
                .max(Comparator
                        .comparingDouble((FuelChoice c) -> (double) available.getOrDefault(c.item(), 0L) / c.requiredItems())
                        .thenComparingLong(c -> available.getOrDefault(c.item(), 0L))
                        .thenComparing((l, r) -> practical.compare(r, l)))
                .orElse(null);
        if (partial != null) return partial;

        return candidates.stream()
                .filter(c -> c.item().equals(preferred)).findFirst()
                .orElseGet(() -> candidates.stream().min(practical).orElseThrow());
    }

    private static int requiredItems(long burnUnits, int burnDuration) {
        return (int) Math.min(Integer.MAX_VALUE,
                InputConsumption.fuel(1L).requiredPhysicalAmount(burnUnits, 1L, Math.max(1, burnDuration)));
    }

    // ── Fuel & inventory helpers ──────────────────────────────────

    private FuelFillResult fillFuelSlot(BlockEntity be, IItemHandler handler,
                                        ServerPlayer player, long requiredBurnUnits) {
        ItemStack fuelSlot = handler.getStackInSlot(1);
        if (!fuelSlot.isEmpty() && fuelBurnDuration(be, fuelSlot) <= 0) return FuelFillResult.FAILED;

        ItemStack fuelType = fuelSlot.isEmpty() ? findFuelInStorage(be, player, requiredBurnUnits) : fuelSlot;
        if (fuelType.isEmpty()) return FuelFillResult.FAILED;

        int room = Math.min(handler.getSlotLimit(1), fuelType.getMaxStackSize()) - fuelSlot.getCount();
        if (room <= 0) return FuelFillResult.FAILED;

        int required = requiredItems(requiredBurnUnits, Math.max(1, fuelBurnDuration(be, fuelType)));
        int missing = Math.max(0, required - fuelSlot.getCount());
        if (missing <= 0) return FuelFillResult.ready(ItemStack.EMPTY);
        if (room < missing) return FuelFillResult.FAILED;

        ItemStack extracted = extractExactFromStorage(player, fuelType.copyWithCount(1), missing, false);
        if (extracted.getCount() != missing) {
            if (!extracted.isEmpty()) refundMaterial(player, extracted);
            return FuelFillResult.FAILED;
        }
        ItemStack remainder = handler.insertItem(1, extracted, false);
        if (!remainder.isEmpty()) refundMaterial(player, remainder);
        int inserted = extracted.getCount() - remainder.getCount();
        ItemStack insertedFuel = inserted > 0 ? extracted.copyWithCount(inserted) : ItemStack.EMPTY;
        return inserted == missing ? FuelFillResult.ready(insertedFuel) : new FuelFillResult(false, insertedFuel);
    }

    private static int fuelBurnDuration(BlockEntity be, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        if (be instanceof AbstractFurnaceBlockEntity furnace) {
            try {
                return ((AbstractFurnaceAccessor) furnace).rsi$callGetBurnDuration(stack);
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI-Batch-Aether] getBurnDuration probe failed, falling back to ForgeHooks", e);
                return ForgeHooks.getBurnTime(stack, null);
            }
        }
        return fuelMap(fuelFamilyForMachine(be)).getOrDefault(stack.getItem(), 0);
    }

    private ItemStack findFuelInStorage(BlockEntity be, ServerPlayer player, long requiredBurnUnits) {
        var endpoint = storageEndpoint();
        if (endpoint == null) return ItemStack.EMPTY;
        var snapshot = materialAccess().snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return ItemStack.EMPTY;
        Map<Item, Long> available = new HashMap<>();
        for (var entry : snapshot.items()) {
            if (!entry.stack().isEmpty()) {
                available.merge(entry.stack().getItem(), entry.amount(), SaturatingLongMath::signedAdd);
            }
        }
        FuelFamily family = fuelFamilyForMachine(be);
        FuelChoice choice = chooseFuel(fuelMap(family), available, preferredFuelItem(family), requiredBurnUnits);
        if (choice == null) return ItemStack.EMPTY;
        for (var entry : snapshot.items()) {
            if (!entry.stack().isEmpty() && entry.stack().is(choice.item())) return entry.stack();
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static FuelFamily fuelFamilyForMachine(BlockEntity be) {
        String name = be.getClass().getSimpleName();
        if (name.contains("Freezer")) return FuelFamily.FREEZER;
        if (name.contains("Altar")) return FuelFamily.ALTAR;
        if (name.contains("Incubator")) return FuelFamily.INCUBATOR;
        return null;
    }

    @Nullable
    private static Item preferredFuelItem(@Nullable FuelFamily family) {
        if (family == null) return null;
        Item item = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(family.preferredItemId));
        return item == Items.AIR ? null : item;
    }

    @Nullable
    private static IItemHandler getInventory(BlockEntity be) {
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
    }

    private boolean acquireInventory(BlockEntity be, IItemHandler handler) {
        if (leasedInventory != null || !handler.getStackInSlot(0).isEmpty()) return false;
        if (!isIncubator) {
            List<ItemStack> priorOutput = MachineSlotExtraction.extractVisibleContents(handler, 2);
            if (!priorOutput.isEmpty()) be.setChanged();
            for (ItemStack output : priorOutput) returnPhysicalItem(player, output);
            if (!handler.getStackInSlot(2).isEmpty()) return false;
        }
        baselineFuel = handler.getStackInSlot(1).copy();
        suppliedInput = ItemStack.EMPTY;
        suppliedInputCount = 0;
        suppliedFuel = ItemStack.EMPTY;
        suppliedFuelCount = 0;
        leasedInventory = be;
        return true;
    }

    private ItemStack removeOwnedInput(BlockEntity be, boolean refund) {
        if (be == null || be != leasedInventory) return ItemStack.EMPTY;
        ItemStack removed;
        if (be instanceof AbstractFurnaceBlockEntity furnace) {
            ItemStack current = furnace.getItem(0);
            int removable = MachineSlotOwnershipPolicy.removableAddedCount(
                    ItemStack.EMPTY, suppliedInput, suppliedInputCount, current);
            if (removable <= 0) return ItemStack.EMPTY;
            removed = current.copyWithCount(removable);
            int left = current.getCount() - removable;
            furnace.setItem(0, left > 0 ? current.copyWithCount(left) : ItemStack.EMPTY);
        } else {
            IItemHandler handler = getInventory(be);
            if (handler == null) return ItemStack.EMPTY;
            int removable = MachineSlotOwnershipPolicy.removableAddedCount(
                    ItemStack.EMPTY, suppliedInput, suppliedInputCount, handler.getStackInSlot(0));
            if (removable <= 0) return ItemStack.EMPTY;
            removed = handler.extractItem(0, removable, false);
        }
        if (!removed.isEmpty() && refund) returnPhysicalItem(player, removed);
        return removed;
    }

    private boolean matchesOutputIdentity(ItemStack actual, ItemStack expected) {
        return outputBatch() == null ? IBatchDelegate.matchesProducedItem(actual, expected)
                : !actual.isEmpty() && ItemStack.isSameItemSameTags(actual, expected);
    }

    private ItemStack resultItem() {
        return recipe == null || myLevel == null ? ItemStack.EMPTY
                : ModRecipeHandlers.tryGetResultItem(recipe, myLevel.registryAccess());
    }

    private static ItemStack ingredientPrototype(IngredientSpec spec) {
        return Arrays.stream(spec.ingredient().getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
    }

    static int bufferedOperationCapacity(int configuredLimit, int inputPerOperation, int inputCapacity,
                                         int outputPerOperation, int outputCapacity) {
        if (configuredLimit <= 0 || inputPerOperation <= 0 || inputCapacity <= 0
                || outputPerOperation <= 0 || outputCapacity <= 0) return 0;
        return Math.max(0, Math.min(configuredLimit,
                Math.min(inputCapacity / inputPerOperation, outputCapacity / outputPerOperation)));
    }

    private static <T> T configOr(ForgeConfigSpec.ConfigValue<T> value, T fallback) {
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }

    private void resetInventoryOwnership() {
        leasedInventory = null;
        baselineFuel = ItemStack.EMPTY;
        suppliedInput = ItemStack.EMPTY;
        suppliedInputCount = 0;
        suppliedFuel = ItemStack.EMPTY;
        suppliedFuelCount = 0;
        plannedOperations = 1;
        activeOperations = 1;
    }

    private void refundLeftoverFuel(BlockEntity be) {
        if (be == null || be != leasedInventory) return;
        IItemHandler handler = getInventory(be);
        if (handler == null) return;
        ItemStack fuel = handler.getStackInSlot(1);
        if (fuel.isEmpty() || fuelBurnDuration(be, fuel) <= 0) return;
        int refundable = MachineSlotOwnershipPolicy.removableAddedCount(
                baselineFuel, suppliedFuel, suppliedFuelCount, fuel);
        if (refundable <= 0) return;
        ItemStack extracted = handler.extractItem(1, refundable, false);
        if (!extracted.isEmpty()) returnPhysicalItem(player, extracted);
    }
}
