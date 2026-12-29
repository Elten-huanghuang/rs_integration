package com.huanghuang.rsintegration.mods.betterfurnaces;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.ReceivingMachineDelegate;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiFunction;

public final class BetterFurnaceBatchDelegate extends ReceivingMachineDelegate {
    private static final String OUTPUT = "betterfurnacesreforged:output";
    private final BiFunction<List<ItemStack>, RecipeType<?>, ItemStack> selectFuel;

    public BetterFurnaceBatchDelegate(BiFunction<List<ItemStack>, RecipeType<?>, ItemStack> selectFuel) {
        this.selectFuel = selectFuel;
    }

    private ServerLevel level;
    private ServerPlayer player;
    private BlockPos pos;
    private BetterFurnaceHook furnace;
    private Container inventory;
    private AbstractCookingRecipe recipe;
    private ItemStack result = ItemStack.EMPTY;
    private BetterFurnaceOperation operation;
    private int planned = 1;
    private ItemStack suppliedFuel = ItemStack.EMPTY;
    private int fuelSlot;
    private long retryFuelAt;
    private List<ItemStack> unplaced = List.of();

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        this.player = player;
        this.pos = pos;
        level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null || !level.hasChunkAt(pos) || !(level.getBlockEntity(pos) instanceof BetterFurnaceHook hook)
                || !(level.getRecipeManager().byKey(recipeId).orElse(null) instanceof AbstractCookingRecipe cooking)
                || cooking.getIngredients().size() != 1) {
            return PreparationResult.retry("Better Furnaces machine or recipe unavailable");
        }
        furnace = hook;
        recipe = cooking;
        if (!matchesMode()) return PreparationResult.retry("Better Furnaces mode changed");
        // Factory API 的公开 inventory 实现原版 Container，不能按原版炉的 BE 或固定槽号强转。
        try {
            if (!(hook.getClass().getField("inventory").get(hook) instanceof Container slots)) {
                return PreparationResult.retry("Better Furnaces inventory unavailable");
            }
            inventory = slots;
        } catch (ReflectiveOperationException exception) {
            return PreparationResult.retry("Better Furnaces inventory unavailable");
        }
        result = recipe.getResultItem(level.registryAccess()).copy();
        if (result.isEmpty() || furnace.getFuelIndexes().length == 0 || furnace.getInputs().length == 0
                || furnace.getOutputs().length == 0) return PreparationResult.retry("Invalid furnace layout");
        if (!idle()) return PreparationResult.waiting("Better Furnaces slots occupied",
                Component.translatable("rsi.betterfurnaces.waiting"));
        fuelSlot = furnace.getFuelIndexes()[0];
        setMachineServer(player.server);
        setMachineDim(level.dimension().location());
        return PreparationResult.ready();
    }

    private boolean matchesMode() {
        return BetterFurnaceBinding.supports(furnace.getUpdatedType(), recipe.getType())
                && furnace.rsi$recipeType() == recipe.getType();
    }

    private boolean idle() {
        return furnace.rsi$operation() == null && furnace.rsi$cookTime() == 0
                && Arrays.stream(furnace.getInputs()).allMatch(slot -> inventory.getItem(slot).isEmpty())
                && Arrays.stream(furnace.getOutputs()).allMatch(slot -> inventory.getItem(slot).isEmpty());
    }

    private boolean current() {
        return level.hasChunkAt(pos) && level.getBlockEntity(pos) == furnace && matchesMode();
    }

    @Override public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        return current() && (operation == null ? idle() : furnace.rsi$operation() == operation && operation.valid());
    }

    @Override public BlockPos getMachinePos() { return pos; }
    @Override public boolean acceptsFixedOutput() { return !result.isEmpty(); }
    @Override public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(RecipeIngredients.extractIngredientSpecs(recipe));
    }

    @Override public OutputContract outputContract() {
        if (result.isEmpty()) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(OUTPUT, null, result, result.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override public ExpectedProduction getExpectedProduction() {
        return result.isEmpty() ? null : new ExpectedProduction(result, planned * result.getCount());
    }

    @Override public OperationOutputSource outputSource() {
        return ignored -> new OperationOutputSource.Handoff(List.of(), List.of());
    }

    @Override public boolean supportsInputBuffer() { return inputBufferContract().enabled(); }
    @Override public InputBufferPlan inputBufferPlan(int requested) { return inputBufferContract().plan(requested); }

    @Override public InputBufferContract inputBufferContract() {
        if (recipe == null || result.isEmpty()) return InputBufferContract.none();
        ItemStack prototype = Arrays.stream(recipe.getIngredients().get(0).getItems())
                .filter(stack -> !stack.isEmpty()).min(Comparator.comparingInt(ItemStack::getMaxStackSize))
                .orElse(ItemStack.EMPTY);
        return buffer(prototype);
    }

    private InputBufferContract buffer(ItemStack input) {
        if (input.isEmpty()) return InputBufferContract.none();
        return buffer(input, inventory.getMaxStackSize(), furnace.getInputs(), hasUpgrade("storage_upgrade"),
                outputContract());
    }

    static InputBufferContract buffer(ItemStack input, int limit, int[] inputs, boolean storage, OutputContract outputs) {
        // 存储升级会把备用槽的物品移到首槽，只由首槽消耗。锻造炉则每路同时工作。
        int capacity = Math.min(input.getMaxStackSize(), limit);
        List<InputBufferContract.InputSlot> slots = new ArrayList<>();
        for (int slot : inputs) {
            slots.add(new InputBufferContract.InputSlot("slot:0", slot, input.copyWithCount(1), 1,
                    capacity, InputConsumption.consumed()));
            if (storage) break;
        }
        return new InputBufferContract(capacity * slots.size(), slots, outputs.ports());
    }

    @Override public int prepareFlatBatch(int remaining) {
        planned = Math.min(Math.max(0, remaining), inputBufferContract().operationLimit());
        return planned;
    }

    @Override public void prepareGraphBatch(int executions) { planned = Math.max(1, executions); }
    @Override public int preferredParallelBatchSize(int total, int workers) {
        return ParallelBatchSizing.boundedEvenShare(total, workers, inputBufferContract().operationLimit());
    }

    @Override public boolean startSingleOperation(ServerPlayer player) {
        ledger = materialAccess().newLedger();
        ledger.setStorageEndpoint(storageEndpoint());
        ItemStack item = MaterialAccess.ensureMaterialAvailable(player, level.dimension(), pos,
                recipe.getIngredients().get(0), 1, ledger);
        return !item.isEmpty() && ledger.commitToEndpoint(storageEndpoint(), player) && start(List.of(item), 1);
    }

    @Override public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger shared) {
        useSharedLedger(shared);
        return start(materials, materials.stream().mapToInt(ItemStack::getCount).sum());
    }

    @Override public boolean startBufferedOperation(ServerPlayer player, InputBufferPlan plan, ExtractionLedger shared) {
        useSharedLedger(shared);
        return start(plan.inputs().stream().map(InputBufferPlan.InputSlot::stack).toList(), plan.operations());
    }

    private boolean start(List<ItemStack> materials, int count) {
        if (operation != null || materials.isEmpty()) return false;
        unplaced = materials;
        ItemStack input = materials.get(0).copyWithCount(1);
        if (production == null || count <= 0 || !current() || !idle() || !recipe.getIngredients().get(0).test(input)
                || materials.stream().anyMatch(s -> s.isEmpty() || !ItemStack.isSameItemSameTags(input, s))
                || materials.stream().mapToLong(ItemStack::getCount).sum() != count
                || furnace.rsi$recipe(input).filter(r -> r.getId().equals(recipe.getId())).isEmpty()) return false;
        InputBufferPlan plan = buffer(input).plan(count);
        if (plan.operations() != count) return false;
        ItemStack actual = furnace.rsi$result(recipe, input);
        if (!ItemStack.isSameItemSameTags(actual, result) || actual.getCount() < result.getCount()
                || actual.getCount() > Math.min(actual.getMaxStackSize(), inventory.getMaxStackSize())) return false;
        if (!supplyFuel() && !(hasUpgrade("factory_upgrade") && furnace.getAutoInput() == 1)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.vanilla.error.no_fuel"));
            return false;
        }
        planned = count;
        int base = Math.multiplyExact(count, result.getCount());
        prepareOutputBatch(List.of(new TaskOutputReception.Demand(OUTPUT, TaskOutputReception.resource(result), base, base)));
        operation = new BetterFurnaceOperation(inventory, recipe, input, result, production);
        furnace.rsi$operation(operation);
        operation.place(plan);
        unplaced = List.of();
        production.activate();
        markCraftStarted();
        return true;
    }

    private boolean hasUpgrade(String path) {
        for (int slot : furnace.getUpgradeIndexes()) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (id != null && ModIds.BETTER_FURNACES.equals(id.getNamespace()) && path.equals(id.getPath())) return true;
        }
        return false;
    }

    private boolean supplyFuel() {
        // 让原生 tick 计算实际燃烧时间和效率升级耐久，续燃前只补一件，避免高阶炉多扣燃料。
        if (furnace.rsi$burnTime() > 1 || hasUpgrade("energy_upgrade") || hasUpgrade("liquid_fuel_upgrade")) return true;
        for (int slot : furnace.getFuelIndexes()) {
            if (!inventory.getItem(slot).isEmpty()) return true;
        }
        if (storageEndpoint() == null || level.getGameTime() < retryFuelAt) return false;
        retryFuelAt = level.getGameTime() + 20;
        var snapshot = materialAccess().snapshot(player, storageEndpoint()).snapshot().orElse(null);
        if (snapshot == null) return false;
        List<ItemStack> candidates = new ArrayList<>();
        for (var entry : snapshot.items()) {
            if (entry.amount() > 0) candidates.add(entry.stack().copyWithCount(1));
        }
        ItemStack fuel = selectFuel.apply(candidates, recipe.getType());
        if (fuel.isEmpty()) return false;
        suppliedFuel = extractExactFromStorage(player, fuel, 1, false);
        if (suppliedFuel.isEmpty()) return false;
        inventory.setItem(fuelSlot, suppliedFuel);
        retryFuelAt = 0;
        return true;
    }

    @Override protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (operation == null || be != furnace || !matchesMode() || !operation.valid()) {
            return failObservation("Better Furnaces machine, mode or inputs changed");
        }
        if (operation.remaining() == 0) return outputBatch() != null && outputBatch().complete()
                ? doneObservation() : failObservation("Better Furnaces output incomplete");
        supplyFuel();
        int cycle = Math.max(1, furnace.getCookTime());
        long progress = (long) (planned - operation.remaining()) * cycle + furnace.rsi$cookTime();
        observedCycle = MachineCycleProgress.of(progress, (long) planned * cycle);
        return workingObservation(progress);
    }

    @Override protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        boolean attached = be == furnace && operation != null && furnace.rsi$operation() == operation;
        if (attached) {
            operation.recover();
            if (!operation.alreadyRecovered().isEmpty()) furnace.rsi$resetProgress(0);
            be.setChanged();
        }
        clearMissingMachineState(player);
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(operation == null ? unplaced : operation.alreadyRecovered(), player);
        finish(player);
    }

    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        clearMissingMachineState(player);
    }

    @Override public void cleanup(@Nullable ServerPlayer player) {
        if (markTerminalCleanup()) finish(player);
    }

    private void finish(@Nullable ServerPlayer player) {
        if (operation != null && furnace.rsi$operation() == operation) furnace.rsi$operation(null);
        if (!suppliedFuel.isEmpty() && player != null && level.hasChunkAt(pos) && level.getBlockEntity(pos) == furnace
                && inventory.getItem(fuelSlot) == suppliedFuel) {
            inventory.setItem(fuelSlot, ItemStack.EMPTY);
            returnPhysicalItem(player, suppliedFuel);
        }
        resetState();
    }
}
