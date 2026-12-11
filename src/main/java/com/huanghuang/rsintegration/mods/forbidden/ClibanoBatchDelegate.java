package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.mixin.forbidden.ClibanoMainBlockEntityAccessor;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.vanilla.VanillaFurnaceFuelPolicy;
import com.huanghuang.rsintegration.storage.transfer.InsertedStackDelta;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.stal111.forbidden_arcanus.common.block.entity.clibano.ClibanoFireType;
import com.stal111.forbidden_arcanus.common.block.entity.clibano.ClibanoMainBlockEntity;
import com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Dual-lane slot batch delegate for Forbidden & Arcanus Clibano. */
public final class ClibanoBatchDelegate extends BufferedSlotMachineDelegate {

    private static final int OUTPUT_GRACE_TICKS = 10;
    private static final int[] OUTPUT_SLOTS = {
            ClibanoInventoryLogic.FIRST_OUTPUT_SLOT, ClibanoInventoryLogic.SECOND_OUTPUT_SLOT
    };

    private ClibanoRecipe clibanoRecipe;
    private ItemStack expectedOutput = ItemStack.EMPTY;
    private List<InputBufferPlan.InputSlot> placedInputs = List.of();
    private ItemStack fuelBaseline = ItemStack.EMPTY;
    private ItemStack fuelAdded = ItemStack.EMPTY;
    private ItemStack soulBaseline = ItemStack.EMPTY;
    private ItemStack soulAdded = ItemStack.EMPTY;
    private boolean resultsCollected;
    private boolean cleanupDone;
    private int outputGraceTicks;

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        CraftStorageEndpoint selectedStorage = storageEndpoint();
        resetState();
        setStorageEndpoint(selectedStorage);
        resetOperationState();
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (resolved == null || !resolved.hasChunkAt(pos)) return false;

        Recipe<?> found = resolved.getRecipeManager().byKey(recipeId).orElse(null);
        BlockEntity be = resolved.getBlockEntity(pos);
        if (!(found instanceof ClibanoRecipe cr) || !(be instanceof ClibanoMainBlockEntity)) return false;

        this.player = player;
        this.myLevel = resolved;
        this.myDim = resolved.dimension();
        this.myPos = pos;
        this.recipe = cr;
        this.clibanoRecipe = cr;
        this.expectedOutput = cr.getResultItem(resolved.registryAccess()).copy();
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, myDim, pos).orElse(null));
        IItemHandler inv = fullInventory(be);
        if ((storageEndpoint() == null && !hasStorageAccess()) || expectedOutput.isEmpty()
                || inv == null || inv.getSlots() < 7) {
            return failReset();
        }
        MachineData data = readData(be);
        if (ClibanoInventoryLogic.chooseInputSlot(
                inv.getStackInSlot(ClibanoInventoryLogic.FIRST_INPUT_SLOT),
                inv.getStackInSlot(ClibanoInventoryLogic.SECOND_INPUT_SLOT),
                data.firstProgress(), data.secondProgress()) < 0 || !canEvacuateOutputs(inv)) {
            return failReset();
        }
        return true;
    }

    private boolean failReset() { resetState(); resetOperationState(); return false; }

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        try {
            return validateAndInit(player, recipeId, dim, pos)
                    ? PreparationResult.ready()
                    : PreparationResult.retry("Clibano is busy or cannot accept this operation");
        } catch (LinkageError e) {
            return PreparationResult.fatal("Clibano integration contract is unavailable");
        }
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        if (clibanoRecipe == null || clibanoRecipe.getIngredients().isEmpty()) return null;
        Ingredient ing = clibanoRecipe.getIngredients().get(0);
        return ing.isEmpty() ? null : List.of(new IngredientSpec(ing, 1));
    }

    @Override protected int inputBufferLimit() { return safeConfigInt(RSIntegrationConfig.CLIBANO_INPUT_BUFFER_LIMIT); }

    @Override
    public boolean supportsInputBuffer() {
        return safeConfigBool(RSIntegrationConfig.ENABLE_CLIBANO_INPUT_BUFFER)
                && clibanoRecipe != null && myLevel != null && myPos != null && !expectedOutput.isEmpty();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer() || !myLevel.hasChunkAt(myPos)) return InputBufferContract.none();
        BlockEntity raw = myLevel.getBlockEntity(myPos);
        IItemHandler inv = raw == null ? null : fullInventory(raw);
        List<IngredientSpec> specs = recipeSlots();
        if (inv == null || specs == null || specs.size() != 1) return InputBufferContract.none();
        ItemStack proto = ingredientPrototype(specs.get(0));
        if (proto.isEmpty()) return InputBufferContract.none();
        MachineData data = readData(raw);
        return ClibanoInventoryLogic.inputBufferContract(
                inv, data.firstProgress(), data.secondProgress(),
                inputBufferLimit(), specs.get(0), proto, expectedOutput);
    }

    @Override
    public boolean startBufferedOperation(@Nonnull ServerPlayer player, @Nonnull InputBufferPlan plan,
                                          @Nonnull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()
                || expected.inputs().size() != plan.inputs().size()) return false;
        for (int i = 0; i < expected.inputs().size(); i++) {
            InputBufferPlan.InputSlot in = plan.inputs().get(i);
            InputBufferPlan.InputSlot target = expected.inputs().get(i);
            if (!target.entryId().equals(in.entryId()) || target.slot() != in.slot()
                    || !target.consumption().equals(in.consumption())
                    || target.perOperation() != in.perOperation()
                    || target.stack().getCount() != in.stack().getCount()
                    || !clibanoRecipe.getIngredients().get(0).test(in.stack())) return false;
        }
        plannedOperations = plan.operations();
        return startInputs(player, plan.inputs(), plan.operations(), sharedLedger);
    }

    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player) { return false; }

    @Override
    public boolean startPreparedOperation(@Nonnull ServerPlayer player, @Nonnull List<ItemStack> materials,
                                          @Nonnull ExtractionLedger sharedLedger) {
        if (!hasStorageAccess() || materials.size() != 1 || clibanoRecipe == null) return false;
        ItemStack material = materials.get(0);
        if (material.isEmpty() || !clibanoRecipe.getIngredients().get(0).test(material)) return false;
        int operations = supportsInputBuffer() ? Math.max(1, plannedOperations) : 1;
        if (material.getCount() != operations) return false;
        if (supportsInputBuffer()) {
            InputBufferPlan plan = inputBufferPlan(operations).withResolvedMaterials(List.of(
                    new OperationStartContext.ReservedMaterial("slot:0", material)));
            return plan.enabled() && plan.operations() == operations
                    && startBufferedOperation(player, plan, sharedLedger);
        }
        int slot = availableInputSlot();
        return slot >= 0 && startInputs(player, List.of(new InputBufferPlan.InputSlot(
                "slot:0", slot, material, 1, recipeSlots().get(0).consumption())), 1, sharedLedger);
    }

    private boolean startInputs(ServerPlayer player, List<InputBufferPlan.InputSlot> inputs,
                                int operations, ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (!hasStorageAccess() || !myLevel.hasChunkAt(myPos)) return false;
        if (!(myLevel.getBlockEntity(myPos) instanceof ClibanoMainBlockEntity be)) return false;
        IItemHandler inv = fullInventory(be);
        if (inv == null || inv.getSlots() < 7) return false;

        MachineData data = readData(be);
        for (InputBufferPlan.InputSlot input : inputs) {
            int progress = input.slot() == ClibanoInventoryLogic.FIRST_INPUT_SLOT
                    ? data.firstProgress() : data.secondProgress();
            if (progress > 0 || !inv.getStackInSlot(input.slot()).isEmpty()) return false;
        }
        activeOperations = operations;
        fuelBaseline = inv.getStackInSlot(ClibanoInventoryLogic.FUEL_SLOT).copy();
        soulBaseline = inv.getStackInSlot(ClibanoInventoryLogic.SOUL_SLOT).copy();

        if (!evacuateOutputs(be, inv)) return false;
        int cycles = 1;
        for (InputBufferPlan.InputSlot in : inputs) {
            cycles = Math.max(cycles, in.stack().getCount() / in.perOperation());
        }
        if (!ensureSoul(be, inv, data.fireOrdinal()) || !ensureFuel(be, inv, data.burnTime(), cycles)) {
            cleanupRuntimeResources(be);
            return false;
        }
        IItemHandler top = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.UP).orElse(null);
        if (top == null || !ClibanoInventoryLogic.placeInputs(top, inv, inputs)) {
            cleanupRuntimeResources(be);
            return false;
        }
        placedInputs = List.copyOf(inputs);
        be.setChanged();
        myLevel.sendBlockUpdated(myPos, myLevel.getBlockState(myPos), myLevel.getBlockState(myPos), 3);
        forceMachineChunk(myLevel, myPos, true);
        markCraftStarted();
        return true;
    }

    @Nonnull @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity raw) {
        if (!(raw instanceof ClibanoMainBlockEntity be) || placedInputs.isEmpty()) {
            return failObservation("Clibano main block entity missing");
        }
        IItemHandler inv = fullInventory(be);
        if (inv == null) return failObservation("Clibano inventory unavailable");
        boolean inputConsumed = !ClibanoInventoryLogic.hasRemainingInputs(inv, placedInputs);
        int outputCount = ClibanoInventoryLogic.countMatching(List.of(
                inv.getStackInSlot(ClibanoInventoryLogic.FIRST_OUTPUT_SLOT),
                inv.getStackInSlot(ClibanoInventoryLogic.SECOND_OUTPUT_SLOT)), expectedOutput);
        if (inputConsumed && (outputCount >= expectedProductionCount() || ++outputGraceTicks > OUTPUT_GRACE_TICKS)) {
            return doneObservation();
        }
        return workingObservation();
    }

    @Override public OperationOutputSource outputSource() {
        return p -> OperationOutputSource.Handoff.physical(takeResults(), outputContract());
    }

    private List<ItemStack> takeResults() {
        if (resultsCollected || myLevel == null || myPos == null) return List.of();
        resultsCollected = true;
        if (!(myLevel.getBlockEntity(myPos) instanceof ClibanoMainBlockEntity be)) return List.of();
        IItemHandler output = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.DOWN).orElse(null);
        if (output == null) return List.of();
        int remaining = expectedProductionCount();
        List<ItemStack> results = new ArrayList<>(2);
        for (int slot : OUTPUT_SLOTS) {
            ItemStack stack = output.getStackInSlot(slot);
            if (remaining <= 0 || stack.isEmpty() || !ItemStack.isSameItemSameTags(stack, expectedOutput)) continue;
            ItemStack extracted = output.extractItem(slot, Math.min(remaining, stack.getCount()), false);
            if (!extracted.isEmpty()) {
                results.add(extracted);
                remaining -= extracted.getCount();
            }
        }
        be.setChanged();
        return List.copyOf(results);
    }

    @Nullable @Override public ExpectedProduction getExpectedProduction() {
        return expectedOutput.isEmpty() ? null : new ExpectedProduction(expectedOutput, expectedProductionCount());
    }

    @Override public OutputContract outputContract() {
        return supportsInputBuffer()
                ? new OutputContract(List.of(new OutputContract.Port("forbidden_arcanus:clibano:output", null,
                        expectedOutput, expectedOutput.getCount(), OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)))
                : OutputContract.none();
    }

    @Override
    protected void clearMachineState(BlockEntity raw, ServerPlayer player) {
        if (cleanupDone) return;
        cleanupDone = true;
        if (raw instanceof ClibanoMainBlockEntity be) {
            IItemHandler inv = fullInventory(be);
            if (inv != null) {
                recordFailureRecoveredInputs(ClibanoInventoryLogic.recoverInputs(inv, placedInputs));
                cleanupRuntimeResources(be);
                be.setChanged();
            }
        }
        forceMachineChunk(myLevel, myPos, false);
        resetState();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        if (myLevel != null && myPos != null && myLevel.getBlockEntity(myPos) instanceof ClibanoMainBlockEntity be) {
            cleanupRuntimeResources(be);
        }
        resetState();
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>(2);
        warnings.add(Component.translatable("rsi.clibano.warn.fuel_required"));
        if (recipe instanceof ClibanoRecipe cr && cr.getRequiredFireType().ordinal() > 0) {
            warnings.add(Component.translatable("rsi.clibano.warn.soul_required"));
        }
        return warnings;
    }

    private boolean canEvacuateOutputs(IItemHandler inv) {
        for (int slot : OUTPUT_SLOTS) {
            ItemStack stack = inv.getStackInSlot(slot);
            if (!stack.isEmpty() && !insertIntoStorage(player, stack.copy(), true).isEmpty()) return false;
        }
        return true;
    }

    private boolean evacuateOutputs(ClibanoMainBlockEntity be, IItemHandler inv) {
        if (!canEvacuateOutputs(inv)) return false;
        IItemHandler output = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.DOWN).orElse(null);
        if (output == null) return false;
        for (int slot : OUTPUT_SLOTS) {
            ItemStack snapshot = output.getStackInSlot(slot).copy();
            if (snapshot.isEmpty()) continue;
            ItemStack extracted = output.extractItem(slot, snapshot.getCount(), false);
            if (snapshot.getCount() != extracted.getCount() || !ItemStack.isSameItemSameTags(snapshot, extracted)) {
                safeRestoreOutput(inv, slot, extracted);
                return false;
            }
            ItemStack rem = insertIntoStorage(player, extracted, false);
            if (!rem.isEmpty()) { safeRestoreOutput(inv, slot, rem); return false; }
        }
        be.setChanged();
        return inv.getStackInSlot(OUTPUT_SLOTS[0]).isEmpty() && inv.getStackInSlot(OUTPUT_SLOTS[1]).isEmpty();
    }

    private void safeRestoreOutput(IItemHandler inv, int preferredSlot, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemStack rem = restoreToSlot(inv, preferredSlot, stack);
        if (!rem.isEmpty()) {
            rem = restoreToSlot(inv, preferredSlot == OUTPUT_SLOTS[0] ? OUTPUT_SLOTS[1] : OUTPUT_SLOTS[0], rem);
        }
        if (!rem.isEmpty()) safeDeliver(rem);
    }

    private static ItemStack restoreToSlot(IItemHandler inv, int slot, ItemStack stack) {
        ItemStack current = inv.getStackInSlot(slot);
        if (current.isEmpty()) {
            if (inv instanceof ItemStackHandler h) { h.setStackInSlot(slot, stack.copy()); return ItemStack.EMPTY; }
            return inv.insertItem(slot, stack.copy(), false);
        }
        if (!ItemStack.isSameItemSameTags(current, stack)) return stack;
        int room = Math.min(inv.getSlotLimit(slot), current.getMaxStackSize()) - current.getCount();
        if (room <= 0) return stack;
        int moved = Math.min(room, stack.getCount());
        if (inv instanceof ItemStackHandler h) {
            ItemStack merged = current.copy();
            merged.grow(moved);
            h.setStackInSlot(slot, merged);
            return moved == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - moved);
        }
        return inv.insertItem(slot, stack.copy(), false);
    }

    private boolean ensureSoul(ClibanoMainBlockEntity be, IItemHandler inv, int currentFire) {
        int required = clibanoRecipe.getRequiredFireType().ordinal();
        if (ClibanoInventoryLogic.fireSatisfies(currentFire, required)) return true;
        ItemStack current = inv.getStackInSlot(ClibanoInventoryLogic.SOUL_SLOT);
        if (!current.isEmpty()) return ClibanoFireType.fromItem(current).ordinal() >= required;
        ItemStack candidate = findNetworkItem(s -> ClibanoFireType.fromItem(s).ordinal() >= required
                && ClibanoFireType.fromItem(s) != ClibanoFireType.FIRE);
        if (candidate.isEmpty()) return false;
        ItemStack extracted = extractExactFromStorage(player, candidate.copyWithCount(1), 1, false);
        IItemHandler side = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.NORTH).orElse(null);
        if (extracted.getCount() != 1 || side == null) { safeDeliver(extracted); return false; }
        ItemStack rem = side.insertItem(ClibanoInventoryLogic.SOUL_SLOT, extracted, false);
        soulAdded = InsertedStackDelta.between(extracted, rem);
        if (!rem.isEmpty()) safeDeliver(rem);
        return soulAdded.getCount() == 1;
    }

    private boolean ensureFuel(ClibanoMainBlockEntity be, IItemHandler inv, int bankedBurnTime, int cycles) {
        ItemStack current = inv.getStackInSlot(ClibanoInventoryLogic.FUEL_SLOT);
        long totalTicks = (long) clibanoRecipe.getCookingTime(clibanoRecipe.getRequiredFireType()) * Math.max(1, cycles);
        int neededTicks = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, totalTicks - Math.max(0, bankedBurnTime)));
        if (neededTicks == 0) return true;

        ItemStack fuelType;
        int count;
        if (current.isEmpty()) {
            VanillaFurnaceFuelPolicy.Selection sel = ClibanoInventoryLogic.selectFuel(
                    storageItems(), RSIntegrationConfig.VANILLA_FURNACE_FUEL_PRIORITY.get(),
                    neededTicks, stack -> burnDuration(be, stack));
            if (sel == null || sel.partial()) return false;
            fuelType = sel.fuel();
            count = sel.amount();
        } else {
            fuelType = current.copyWithCount(1);
            count = ClibanoInventoryLogic.fuelToAdd(neededTicks, burnDuration(be, fuelType), current.getCount());
            if (count == Integer.MAX_VALUE) return false;
        }
        int duration = burnDuration(be, fuelType);
        if (fuelType.isEmpty() || duration <= 0) return false;
        int room = Math.min(inv.getSlotLimit(ClibanoInventoryLogic.FUEL_SLOT), fuelType.getMaxStackSize()) - current.getCount();
        if (count > room) return false;
        if (count <= 0) return true;

        if (extractExactFromStorage(player, fuelType.copyWithCount(1), count, true).getCount() != count) return false;
        ItemStack extracted = extractExactFromStorage(player, fuelType.copyWithCount(1), count, false);
        IItemHandler side = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.NORTH).orElse(null);
        if (extracted.getCount() != count || side == null) { safeDeliver(extracted); return false; }
        ItemStack rem = side.insertItem(ClibanoInventoryLogic.FUEL_SLOT, extracted, false);
        fuelAdded = InsertedStackDelta.between(extracted, rem);
        if (!rem.isEmpty()) safeDeliver(rem);
        return !fuelAdded.isEmpty();
    }

    private void cleanupRuntimeResources(ClibanoMainBlockEntity be) {
        IItemHandler side = be.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.NORTH).orElse(null);
        if (side == null) return;
        refundAdded(side, ClibanoInventoryLogic.FUEL_SLOT, fuelBaseline, fuelAdded);
        refundAdded(side, ClibanoInventoryLogic.SOUL_SLOT, soulBaseline, soulAdded);
        fuelAdded = ItemStack.EMPTY;
        soulAdded = ItemStack.EMPTY;
    }

    private void refundAdded(IItemHandler handler, int slot, ItemStack baseline, ItemStack added) {
        if (added.isEmpty()) return;
        int refundable = ClibanoInventoryLogic.refundableAddedCount(baseline, added.getCount(), handler.getStackInSlot(slot));
        if (refundable <= 0) return;
        ItemStack extracted = handler.extractItem(slot, refundable, false);
        if (!extracted.isEmpty()) safeDeliver(extracted);
    }

    private ItemStack findNetworkItem(Predicate<ItemStack> predicate) {
        for (ItemStack s : storageItems()) if (!s.isEmpty() && predicate.test(s)) return s.copyWithCount(1);
        return ItemStack.EMPTY;
    }

    private List<ItemStack> storageItems() {
        if (storageEndpoint() == null) return List.of();
        var snapshot = materialAccess().snapshot(player, storageEndpoint()).snapshot().orElse(null);
        if (snapshot == null) return List.of();
        List<ItemStack> out = new ArrayList<>();
        for (var entry : snapshot.items()) if (!entry.stack().isEmpty()) out.add(entry.stack().copy());
        return out;
    }

    private static int burnDuration(ClibanoMainBlockEntity be, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        try { return ((ClibanoMainBlockEntityAccessor) be).rsi$callGetBurnDuration(stack); }
        catch (RuntimeException e) { return 0; }
    }

    @Nullable private static IItemHandler fullInventory(BlockEntity be) {
        return be instanceof ClibanoMainBlockEntity clibano ? clibano.getItemStackHandler() : null;
    }

    private static MachineData readData(BlockEntity be) {
        CompoundTag tag = be.saveWithoutMetadata();
        String fire = tag.getString("FireType");
        int ord = "enchanted_fire".equals(fire) ? ClibanoFireType.ENCHANTED_FIRE.ordinal()
                : "soul_fire".equals(fire) ? ClibanoFireType.SOUL_FIRE.ordinal() : ClibanoFireType.FIRE.ordinal();
        return new MachineData(tag.getInt("BurnTime"), tag.getInt("CookingProgressFirst"),
                tag.getInt("CookingProgressSecond"), ord);
    }

    private void safeDeliver(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemStack rem = storageEndpoint() != null ? insertIntoStorage(player, stack.copy(), false) : stack.copy();
        if (rem.isEmpty()) return;
        if (player != null && !player.hasDisconnected()) { PlayerUtils.safeGiveToStorage(player, rem, null); return; }
        if (myLevel != null && myPos != null) {
            myLevel.addFreshEntity(new ItemEntity(myLevel, myPos.getX() + 0.5, myPos.getY() + 0.5, myPos.getZ() + 0.5, rem.copy()));
        }
    }

    private void resetOperationState() {
        placedInputs = List.of();
        fuelBaseline = ItemStack.EMPTY; fuelAdded = ItemStack.EMPTY;
        soulBaseline = ItemStack.EMPTY; soulAdded = ItemStack.EMPTY;
        resultsCollected = false; cleanupDone = false; outputGraceTicks = 0;
        plannedOperations = 1; activeOperations = 1;
    }

    private int availableInputSlot() {
        if (myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return -1;
        BlockEntity raw = myLevel.getBlockEntity(myPos);
        IItemHandler inv = raw == null ? null : fullInventory(raw);
        if (inv == null || inv.getSlots() < 7) return -1;
        MachineData data = readData(raw);
        return ClibanoInventoryLogic.chooseInputSlot(
                inv.getStackInSlot(ClibanoInventoryLogic.FIRST_INPUT_SLOT),
                inv.getStackInSlot(ClibanoInventoryLogic.SECOND_INPUT_SLOT),
                data.firstProgress(), data.secondProgress());
    }

    private int expectedProductionCount() {
        return (int) Math.min(Integer.MAX_VALUE, (long) expectedOutput.getCount() * Math.max(1, activeOperations));
    }

    private record MachineData(int burnTime, int firstProgress, int secondProgress, int fireOrdinal) {}
}
