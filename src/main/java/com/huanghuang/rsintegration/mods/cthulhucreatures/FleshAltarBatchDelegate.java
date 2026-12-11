package com.huanghuang.rsintegration.mods.cthulhucreatures;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 通过原祭坛的自动加工逻辑执行，材料和产物均按实际槽位结算（基于 {@link BufferedSlotMachineDelegate}）。 */
public final class FleshAltarBatchDelegate extends BufferedSlotMachineDelegate {
    private static final FleshAltarRecipeHandler HANDLER = new FleshAltarRecipeHandler();
    private static final String PRIMARY_PORT = "flesh_altar:primary";

    private BlockEntity machine;
    private Container inventory;
    private List<IngredientSpec> specs = List.of();
    private ItemStack result = ItemStack.EMPTY;
    private List<ItemStack> placed = List.of();
    private boolean started;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, HANDLER::canHandle) || !myLevel.hasChunkAt(pos)) return false;
        BlockEntity be = myLevel.getBlockEntity(pos);
        if (be == null || !be.getClass().getName().equals(FleshAltarRecipeHandler.PACKAGE + "FleshAltarBlockEntity")
                || !(be instanceof Container container) || container.getContainerSize() != 3) return false;
        List<IngredientSpec> inputs = HANDLER.getIngredients(recipe);
        ItemStack output = HANDLER.getResultItem(recipe, myLevel.registryAccess());
        if (inputs == null || inputs.size() != 2 || output.isEmpty()) return false;
        this.myPos = pos.immutable();
        this.machine = be;
        this.inventory = container;
        this.specs = inputs;
        this.result = output;
        return true;
    }

    @Override protected List<IngredientSpec> recipeSlots() { return specs; }
    @Override protected ItemStack resultItem() { return result; }

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (!validateAndInit(player, recipeId, dim, pos)) return PreparationResult.retry("flesh altar unavailable");
        return idle() ? PreparationResult.ready() : PreparationResult.retry("flesh altar occupied");
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlotWithLocalWorldItems();
    }

    @Override public boolean supportsInputBuffer() {
        return inventory != null && !specs.isEmpty() && !hasRemainders();
    }

    private boolean hasRemainders() {
        for (IngredientSpec spec : specs) {
            for (ItemStack s : spec.ingredient().getItems()) {
                if (s.hasCraftingRemainingItem()) return true;
            }
        }
        return false;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(2);
        for (int slot = 0; slot < specs.size(); slot++) {
            IngredientSpec spec = specs.get(slot);
            ItemStack[] candidates = spec.ingredient().getItems();
            if (candidates.length == 0) return InputBufferContract.none();
            int capacity = Math.min(64, inventory.getMaxStackSize());
            for (ItemStack c : candidates) capacity = Math.min(capacity, c.getMaxStackSize());
            inputs.add(new InputBufferContract.InputSlot("slot:" + slot, slot, candidates[0],
                    spec.count(), capacity, spec.consumption()));
        }
        int outputLimit = Math.min(inventory.getMaxStackSize(), result.getMaxStackSize()) / result.getCount();
        int timeoutSeconds = safeConfigInt(RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS);
        if (timeoutSeconds == 1) timeoutSeconds = 300;
        int timeLimit = Math.max(1, (timeoutSeconds * 20 - 20) / FleshAltarRecipeHandler.craftingTime(recipe));
        return new InputBufferContract(Math.min(outputLimit, timeLimit), inputs, outputContract().ports());
    }

    @Override
    public boolean startBufferedOperation(ServerPlayer player, InputBufferPlan plan, ExtractionLedger sharedLedger) {
        if (plan == null || !plan.enabled() || plan.inputs().size() != 2
                || inputBufferPlan(plan.operations()).operations() != plan.operations()) return false;
        List<ItemStack> stacks = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            InputBufferPlan.InputSlot input = plan.inputs().get(i);
            if (input.slot() != i || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != specs.get(i).count()) return false;
            stacks.add(input.stack());
        }
        useSharedLedger(sharedLedger);
        return place(stacks, plan.operations());
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        return place(materials, 1);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return idle() && runSingleWithPrivateLedger(player, specs, (p, materials) -> place(materials, 1));
    }

    private boolean idle() {
        if (started || myLevel == null || !myLevel.hasChunkAt(myPos) || machine.isRemoved()
                || myLevel.getBlockEntity(myPos) != machine) return false;
        for (int i = 0; i < 3; i++) if (!inventory.getItem(i).isEmpty()) return false;
        return true;
    }

    private boolean place(List<ItemStack> materials, int operations) {
        if (!idle() || operations < 1 || materials.size() != 2) return false;
        List<ItemStack> inputs = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            IngredientSpec spec = specs.get(i);
            ItemStack stack = materials.get(i);
            int count = spec.count() * operations;
            if (stack == null || stack.isEmpty() || stack.getCount() != count
                    || count > Math.min(inventory.getMaxStackSize(), stack.getMaxStackSize())
                    || !IngredientMatcher.test(spec.ingredient(), stack)) return false;
            inputs.add(stack.copy());
        }
        if ((long) result.getCount() * operations > Math.min(inventory.getMaxStackSize(), result.getMaxStackSize())
                || !selectsRequestedRecipe(inputs)) return false;
        placed = List.copyOf(inputs);
        activeOperations = operations;
        for (int i = 0; i < 2; i++) inventory.setItem(i, inputs.get(i).copy());
        machine.setChanged();
        started = true;
        markCraftStarted();
        return true;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private boolean selectsRequestedRecipe(List<ItemStack> inputs) {
        SimpleContainer preview = new SimpleContainer(inputs.get(0), inputs.get(1), ItemStack.EMPTY);
        Recipe<?> selected = (Recipe<?>) myLevel.getRecipeManager()
                .getRecipeFor((RecipeType) recipe.getType(), preview, myLevel).orElse(null);
        return selected != null && selected.getId().equals(recipe.getId());
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (!started) return workingObservation();
        if (be != machine) return failObservation("flesh altar replaced");
        ItemStack output = inventory.getItem(2);
        if (!output.isEmpty() && (!ItemStack.isSameItemSameTags(output, result)
                || output.getCount() > expectedOutputCount() || output.getCount() % result.getCount() != 0)) {
            return failObservation("unexpected flesh altar output");
        }
        int completed = output.isEmpty() ? 0 : output.getCount() / result.getCount();
        for (int i = 0; i < 2; i++) {
            ItemStack actual = inventory.getItem(i);
            int remaining = specs.get(i).count() * (activeOperations - completed);
            if (remaining == 0) {
                ItemStack rem = placed.get(i).getCraftingRemainingItem();
                if (!actual.isEmpty() && (rem.isEmpty() || !ItemStack.isSameItemSameTags(rem, actual))) {
                    return failObservation("flesh altar inputs not consumed");
                }
            } else if (!MaterialMatcher.sameRuntimeFragment(placed.get(i), actual) || actual.getCount() != remaining) {
                return failObservation("flesh altar input changed or output extracted");
            }
        }
        return completed == activeOperations ? doneObservation() : workingObservation();
    }

    @Override protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        return observeMachineCraft(level, be).phase() == CraftPhase.DONE;
    }

    @Override public OutputContract outputContract() {
        return result.isEmpty() || hasRemainders() ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port(PRIMARY_PORT, 2, result,
                        result.getCount(), OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override public OperationOutputSource outputSource() {
        return player -> {
            List<ItemStack> stacks = takeResults(player);
            var ports = stacks.isEmpty() ? List.<OutputAccounting.CollectedOutput>of()
                    : List.of(new OutputAccounting.CollectedOutput(PRIMARY_PORT, OutputContract.Source.SLOT, stacks.get(0)));
            return new OperationOutputSource.Handoff(stacks, ports);
        };
    }

    private List<ItemStack> takeResults(ServerPlayer player) {
        if (!started || !myLevel.hasChunkAt(myPos) || myLevel.getBlockEntity(myPos) != machine) return List.of();
        ItemStack visible = inventory.getItem(2);
        if (!ItemStack.isSameItemSameTags(visible, result) || visible.getCount() < expectedOutputCount()) return List.of();
        ItemStack primary = inventory.removeItem(2, expectedOutputCount());
        machine.setChanged();
        if (ledger != null && !usingSharedLedger) ledger.settleAllCommitted();
        if (primary.isEmpty()) return List.of();
        List<ItemStack> outputs = new ArrayList<>();
        outputs.add(primary);
        for (int i = 0; i < placed.size(); i++) {
            ItemStack rem = placed.get(i).getCraftingRemainingItem();
            ItemStack actual = inventory.getItem(i);
            if (!rem.isEmpty() && ItemStack.isSameItemSameTags(rem, actual)) {
                outputs.add(inventory.removeItem(i, actual.getCount()));
            }
        }
        return outputs;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = new ArrayList<>();
        if (started && be == machine) {
            for (int i = 0; i < placed.size(); i++) {
                ItemStack actual = inventory.getItem(i);
                ItemStack supplied = placed.get(i);
                if (MaterialMatcher.sameRuntimeFragment(supplied, actual)) {
                    ItemStack removed = inventory.removeItem(i, Math.min(actual.getCount(), supplied.getCount()));
                    if (!removed.isEmpty()) recovered.add(removed);
                }
            }
            machine.setChanged();
        }
        recordFailureRecoveredInputs(recovered);
        if (ledger != null && !usingSharedLedger) {
            for (ItemStack stack : recovered) insertIntoStorage(player, stack, false);
            ledger.settleAllCommitted();
        }
        started = false;
        resetState();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        started = false;
        placed = List.of();
        resetState();
    }

    @Override
    public String describeExecutionState() {
        return "flesh_altar operations=" + activeOperations + " output="
                + (inventory == null ? 0 : inventory.getItem(2).getCount()) + "/" + expectedOutputCount();
    }
}
