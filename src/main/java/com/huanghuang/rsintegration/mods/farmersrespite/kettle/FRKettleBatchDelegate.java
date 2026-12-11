package com.huanghuang.rsintegration.mods.farmersrespite.kettle;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.farmersrespite.kettle.FRKettleRecipeSupport.Brewing;
import com.huanghuang.rsintegration.reflection.probes.FRReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Delegate for Farmer's Respite Kettle (backed by {@link BufferedSlotMachineDelegate}). */
public final class FRKettleBatchDelegate extends BufferedSlotMachineDelegate {
    private enum NativeInputPhase { NONE, EMPTYING_INPUT, BREWING, BOTTLING_OUTPUT }

    private Brewing brewing;
    private final List<Integer> filledInputSlots = new ArrayList<>();
    private boolean placedContainerSlot;
    private boolean machineMutated;
    private NativeInputPhase nativeInputPhase = NativeInputPhase.NONE;
    private String nativeFailure;
    private ItemStack deferredOutputContainers = ItemStack.EMPTY;
    private ItemStack returnedInputContainers = ItemStack.EMPTY;
    private final List<ItemStack> pendingNativeSolidMats = new ArrayList<>();
    private ItemStack nativeInputRefund = ItemStack.EMPTY;
    private ItemStack nativeOutputContainerRefund = ItemStack.EMPTY;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos,
                r -> FRReflection.kettleRecipeClass != null && FRReflection.kettleRecipeClass.isInstance(r))) {
            return false;
        }
        this.brewing = FRKettleRecipeSupport.brewing(recipe, myLevel.getRecipeManager());
        if (brewing == null) {
            RsiCore.LOGGER.warn("[RSI-FRKettle] Recipe {} has no usable bottling plan", recipeId);
            return false;
        }
        resetTransientState();
        return true;
    }

    private void resetTransientState() {
        craftDone = false;
        filledInputSlots.clear();
        placedContainerSlot = false;
        machineMutated = false;
        nativeInputPhase = NativeInputPhase.NONE;
        nativeFailure = null;
        deferredOutputContainers = ItemStack.EMPTY;
        returnedInputContainers = ItemStack.EMPTY;
        pendingNativeSolidMats.clear();
        nativeInputRefund = ItemStack.EMPTY;
        nativeOutputContainerRefund = ItemStack.EMPTY;
    }

    @Override protected List<IngredientSpec> recipeSlots() { return brewing == null ? List.of() : brewing.ingredients(recipe); }
    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         @Nullable ExtractionLedger sharedLedger) {
        this.player = player;
        resetTransientState();
        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isFRKettleBE(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found"));
            return abortStart(null);
        }
        if (!callBooleanMethod(be, "isHeated")) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.youkaishomecoming.no_heat"));
            return abortStart(null);
        }
        ItemStackHandler inventory = getInventory(be);
        IFluidHandler fluidHandler = findFluidHandler(be);
        if (inventory == null || inventory.getSlots() < 3 || fluidHandler == null) return abortStart(null);

        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack m : materials) if (m != null && !m.isEmpty()) remaining.add(m.copy());
        List<ItemStack> solidMats = new ArrayList<>();
        List<ItemStack> containerMats = new ArrayList<>();
        List<ItemStack> inputFluidMats = new ArrayList<>();
        var input = brewing.input();
        ItemStack pourContainer = brewing.output().container();
        FluidStack recipeFluidIn = brewing.fluidIn();
        int reqInputBottles = input == null ? 0 : input.drink().getCount();
        int reqContainers = brewing.extraContainers();

        for (Ingredient ing : recipe.getIngredients()) {
            if (ing.isEmpty()) continue;
            List<ItemStack> matched = takeMatchingMaterials(remaining, ing, 1);
            if (countItems(matched) != 1) return abortStart(materials);
            solidMats.add(matched.get(0));
        }
        if (input != null) {
            inputFluidMats.addAll(takeMatchingMaterials(remaining, Ingredient.of(input.drink()), reqInputBottles));
            reqInputBottles -= countItems(inputFluidMats);
        }
        if (reqContainers > 0 && !pourContainer.isEmpty()) {
            containerMats.addAll(takeMatchingMaterials(remaining, Ingredient.of(pourContainer), reqContainers));
            reqContainers -= countItems(containerMats);
        }
        remaining.removeIf(ItemStack::isEmpty);
        if (reqInputBottles > 0 || reqContainers > 0 || !remaining.isEmpty() || solidMats.size() > 2) {
            return abortStart(materials);
        }
        for (int i = 0; i < 2; i++) if (!inventory.getStackInSlot(i).isEmpty()) return abortStart(materials);
        if ((!containerMats.isEmpty() || !inputFluidMats.isEmpty())
                && (inventory.getSlots() < 5 || !inventory.getStackInSlot(3).isEmpty()
                || !inventory.getStackInSlot(4).isEmpty())) {
            return abortStart(materials);
        }

        FluidStack tankFluid = fluidHandler.getFluidInTank(0);
        FluidStack fluidToFill = FluidStack.EMPTY;
        if (input != null) {
            if (!tankFluid.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.farmersrespite.kettle.native_input_requires_empty"));
                return abortStart(materials);
            }
        } else if (!recipeFluidIn.isEmpty()) {
            if (!tankFluid.isEmpty() && tankFluid.getFluid() != recipeFluidIn.getFluid()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.farmersrespite.kettle.wrong_fluid"));
                return abortStart(materials);
            }
            int missing = Math.max(0, recipeFluidIn.getAmount() - tankFluid.getAmount());
            if (missing > 0) {
                fluidToFill = new FluidStack(recipeFluidIn.getFluid(), missing);
                if (fluidHandler.fill(fluidToFill.copy(), IFluidHandler.FluidAction.SIMULATE) < missing) {
                    return abortStart(materials);
                }
            }
        }

        if (!fluidToFill.isEmpty()) {
            if (MachineWaterSupply.fill(materialAccess(), "farmersrespite_kettle", fluidHandler,
                    fluidToFill.getAmount(), storageEndpoint(), player) < fluidToFill.getAmount()) {
                return abortStart(materials);
            }
            machineMutated = true;
        }

        if (input != null) {
            for (ItemStack s : solidMats) pendingNativeSolidMats.add(s.copy());
            ItemStack bottledInput = mergeStacks(inputFluidMats);
            if (bottledInput.isEmpty() || bottledInput.getCount() != input.drink().getCount()) return abortStart(materials);
            inventory.setStackInSlot(3, bottledInput);
            deferredOutputContainers = mergeStacks(containerMats);
            nativeInputRefund = bottledInput.copy();
            nativeOutputContainerRefund = deferredOutputContainers.copy();
            nativeInputPhase = NativeInputPhase.EMPTYING_INPUT;
            placedContainerSlot = true;
            machineMutated = true;
        } else {
            placeSolidIngredients(inventory, solidMats);
            if (!containerMats.isEmpty()) {
                inventory.setStackInSlot(3, mergeStacks(containerMats));
                placedContainerSlot = true;
                machineMutated = true;
            }
        }
        be.setChanged();
        markCraftStarted();
        return true;
    }

    private boolean abortStart(@Nullable List<ItemStack> materials) {
        if (materials != null && !usingSharedLedger) {
            for (ItemStack mat : materials) if (!mat.isEmpty()) refundToStorageOrPlayer(mat);
        }
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    @Override
    protected MachineOperation.CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        if (nativeFailure != null) return failObservation(nativeFailure);
        if (awaitingNativeTransition()) return workingObservation();
        return super.observeMachineCraft(level, be);
    }

    private boolean awaitingNativeTransition() {
        return nativeInputPhase == NativeInputPhase.EMPTYING_INPUT || nativeInputPhase == NativeInputPhase.BREWING;
    }

    @Override
    public void advance(@NotNull ServerLevel playerLevel) {
        if (!awaitingNativeTransition() || nativeFailure != null || !myLevel.hasChunkAt(myPos)) return;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || be.isRemoved() || !isFRKettleBE(be)) {
            nativeFailure = "kettle block entity changed";
            return;
        }
        ItemStackHandler inventory = getInventory(be);
        IFluidHandler fluidHandler = findFluidHandler(be);
        if (inventory == null || inventory.getSlots() < 5 || fluidHandler == null) {
            nativeFailure = "kettle inventory or fluid tank unavailable";
            return;
        }
        advanceNativePhase(inventory, be, fluidHandler.getFluidInTank(0));
    }

    void advanceNativePhase(ItemStackHandler inventory, BlockEntity be, FluidStack tank) {
        if (nativeInputPhase == NativeInputPhase.EMPTYING_INPUT) {
            FluidStack recipeFluidIn = brewing.fluidIn();
            ItemStack inputContainers = brewing.input().container();
            ItemStack returnedContainers = inventory.getStackInSlot(4);
            boolean filled = !tank.isEmpty() && tank.isFluidEqual(recipeFluidIn) && tank.getAmount() >= recipeFluidIn.getAmount();
            boolean returned = inventory.getStackInSlot(3).isEmpty()
                    && matchesPouringItem(inputContainers, returnedContainers)
                    && returnedContainers.getCount() >= inputContainers.getCount();
            if (filled && returned) {
                if (!placePendingNativeSolids(inventory, be)) {
                    nativeFailure = "kettle ingredient slot became occupied during native input";
                    return;
                }
                nativeInputPhase = NativeInputPhase.BREWING;
            }
            return;
        }
        if (nativeInputPhase != NativeInputPhase.BREWING) return;
        FluidStack recipeFluidOut = brewing.fluidOut();
        if (tank.isEmpty() || tank.getFluid() != recipeFluidOut.getFluid()
                || tank.getAmount() < recipeFluidOut.getAmount()) return;

        ItemStack returnedContainers = inventory.getStackInSlot(4).copy();
        ItemStack outputContainers = deferredOutputContainers.copy();
        ItemStack pourContainer = brewing.output().container();
        int bottlesPerCraft = pourContainer.getCount();
        int deferredCount = matchesPouringItem(pourContainer, outputContainers)
                ? Math.min(bottlesPerCraft, outputContainers.getCount()) : 0;
        int required = bottlesPerCraft - deferredCount;
        if (sameNonEmpty(pourContainer, returnedContainers)) {
            int reused = Math.min(required, returnedContainers.getCount());
            outputContainers = appendSameStack(outputContainers, returnedContainers.copyWithCount(reused));
            returnedContainers.shrink(reused);
            required -= reused;
        }
        if (outputContainers.isEmpty() || outputContainers.getCount() < bottlesPerCraft
                || !matchesPouringItem(pourContainer, outputContainers) || required > 0) {
            nativeFailure = "native bottled input did not return enough output containers";
            return;
        }
        takeOwnedSlot(inventory, 4);
        returnedInputContainers = returnedContainers;
        deferredOutputContainers = ItemStack.EMPTY;
        inventory.setStackInSlot(3, outputContainers.copyWithCount(bottlesPerCraft));
        nativeInputPhase = NativeInputPhase.BOTTLING_OUTPUT;
        be.setChanged();
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!isFRKettleBE(be)) return false;
        ItemStackHandler inventory = getInventory(be);
        if (inventory == null || inventory.getSlots() < 5) return false;
        ItemStack output = inventory.getStackInSlot(4);
        ItemStack expected = brewing.output().drink();
        return matchesPouringItem(expected, output) && output.getCount() >= expected.getCount();
    }

    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(), outputContract());
    }

    List<ItemStack> takeResults() {
        if (awaitingNativeTransition() || nativeFailure != null || craftDone) return List.of();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        ItemStackHandler inventory = be == null ? null : getInventory(be);
        if (inventory == null || inventory.getSlots() < 5 || !isMachineCraftFinished(myLevel, be)) return List.of();
        ItemStack result = takeOwnedSlot(inventory, 4);
        if (!result.isEmpty()) {
            be.setChanged();
            craftDone = true;
        }
        ItemStack returned = returnedInputContainers;
        returnedInputContainers = ItemStack.EMPTY;
        return returned.isEmpty() ? List.of(result) : List.of(result, returned);
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        ItemStackHandler inventory = getInventory(be);
        if (inventory != null) {
            if (nativeInputPhase != NativeInputPhase.NONE) clearNativeTank(be);
            clearAndRefund(inventory, be, true);
        }
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        BlockEntity be = myLevel.getBlockEntity(myPos);
        ItemStackHandler inventory = be != null && isFRKettleBE(be) ? getInventory(be) : null;
        if (inventory != null) clearAndRefund(inventory, be, false);
        resetTransientState();
        setStorageEndpoint(null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return List.of(
                Component.translatable("rsi.farmersrespite.kettle.heat_warning"),
                Component.translatable("rsi.farmersrespite.kettle.container_warning"));
    }

    private static boolean isFRKettleBE(BlockEntity be) {
        return FRReflection.kettleBEClass != null && FRReflection.kettleBEClass.isInstance(be);
    }

    @Nullable
    private static ItemStackHandler getInventory(BlockEntity be) {
        IItemHandler h = findItemHandler(be, "getInventory");
        return h instanceof ItemStackHandler ish ? ish : null;
    }

    static boolean matchesPouringItem(ItemStack expected, ItemStack actual) {
        return expected != null && !expected.isEmpty() && actual != null && !actual.isEmpty()
                && Ingredient.of(expected).test(actual);
    }

    static ItemStack takeOwnedSlot(ItemStackHandler inventory, int slot) {
        if (inventory == null || slot < 0 || slot >= inventory.getSlots()) return ItemStack.EMPTY;
        ItemStack result = inventory.getStackInSlot(slot).copy();
        if (!result.isEmpty()) inventory.setStackInSlot(slot, ItemStack.EMPTY);
        return result;
    }

    static List<ItemStack> takeMatchingMaterials(List<ItemStack> pool, Ingredient ingredient, int count) {
        if (pool == null || ingredient == null || ingredient.isEmpty() || count <= 0) return List.of();
        int remaining = count;
        List<ItemStack> taken = new ArrayList<>();
        for (ItemStack stack : pool) {
            if (remaining <= 0) break;
            if (stack == null || stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
            int amount = Math.min(remaining, stack.getCount());
            taken.add(stack.copyWithCount(amount));
            stack.shrink(amount);
            remaining -= amount;
        }
        return List.copyOf(taken);
    }

    private static int countItems(List<ItemStack> stacks) {
        int count = 0;
        for (ItemStack s : stacks) count += s.getCount();
        return count;
    }

    private static ItemStack mergeStacks(List<ItemStack> stacks) {
        ItemStack merged = ItemStack.EMPTY;
        for (ItemStack s : stacks) {
            if (s.isEmpty()) continue;
            if (merged.isEmpty()) merged = s.copy();
            else if (sameNonEmpty(merged, s)) merged.grow(s.getCount());
        }
        return merged;
    }

    private static ItemStack appendSameStack(ItemStack first, ItemStack second) {
        if (first == null || first.isEmpty()) return second == null ? ItemStack.EMPTY : second.copy();
        if (second == null || second.isEmpty()) return first.copy();
        if (!sameNonEmpty(first, second)) return ItemStack.EMPTY;
        ItemStack result = first.copy();
        result.grow(second.getCount());
        return result;
    }

    private void clearAndRefund(ItemStackHandler inventory, BlockEntity be, boolean failed) {
        if (!machineMutated) return;
        boolean nativePath = nativeInputPhase != NativeInputPhase.NONE;
        for (int i : new ArrayList<>(filledInputSlots)) {
            if (i < 0 || i >= inventory.getSlots()) continue;
            ItemStack s = inventory.getStackInSlot(i);
            if (!s.isEmpty()) {
                inventory.setStackInSlot(i, ItemStack.EMPTY);
                if (!usingSharedLedger) refundToStorageOrPlayer(s);
            }
        }
        if (placedContainerSlot && inventory.getSlots() > 3) {
            ItemStack c = takeOwnedSlot(inventory, 3);
            if (!c.isEmpty() && !nativePath && !usingSharedLedger) refundToStorageOrPlayer(c);
        }
        if (inventory.getSlots() > 4) {
            ItemStack out = takeOwnedSlot(inventory, 4);
            if (!out.isEmpty() && !nativePath && !usingSharedLedger) refundToStorageOrPlayer(out);
        }
        if (nativePath && failed && !usingSharedLedger) {
            if (!nativeInputRefund.isEmpty()) refundToStorageOrPlayer(nativeInputRefund);
            if (!nativeOutputContainerRefund.isEmpty()) refundToStorageOrPlayer(nativeOutputContainerRefund);
            for (ItemStack pending : pendingNativeSolidMats) if (!pending.isEmpty()) refundToStorageOrPlayer(pending);
        }
        be.setChanged();
        resetTransientState();
    }

    private void clearNativeTank(BlockEntity be) {
        IFluidHandler fluid = findFluidHandler(be);
        if (fluid == null) return;
        FluidStack current = fluid.getFluidInTank(0);
        if (!current.isEmpty()) fluid.drain(current.copy(), IFluidHandler.FluidAction.EXECUTE);
    }

    private void placeSolidIngredients(ItemStackHandler inventory, List<ItemStack> solids) {
        for (int i = 0; i < solids.size(); i++) {
            inventory.setStackInSlot(i, solids.get(i).copyWithCount(1));
            filledInputSlots.add(i);
            machineMutated = true;
        }
    }

    private boolean placePendingNativeSolids(ItemStackHandler inventory, BlockEntity be) {
        if (pendingNativeSolidMats.isEmpty()) return true;
        for (int i = 0; i < pendingNativeSolidMats.size(); i++) {
            if (!inventory.getStackInSlot(i).isEmpty()) return false;
        }
        placeSolidIngredients(inventory, pendingNativeSolidMats);
        pendingNativeSolidMats.clear();
        be.setChanged();
        return true;
    }
}
