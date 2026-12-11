package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.FuelMath;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.MachineSlotExtraction;
import com.huanghuang.rsintegration.crafting.service.MachineSlotOwnershipPolicy;
import com.huanghuang.rsintegration.crafting.service.SlotOutputReception;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.sihenzhang.crockpot.block.entity.CrockPotBlockEntity;
import com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.huanghuang.rsintegration.mods.crockpot.CrockPotInventory.getBlockPotLevel;
import static com.huanghuang.rsintegration.mods.crockpot.CrockPotInventory.getItemHandler;

/** Batch delegate for Crock Pot multi-tier cooking pots. */
public final class CrockPotBatchDelegate extends BufferedSlotMachineDelegate {

    private static final String[] CAT_KEYS = {
            "meat", "monster", "fish", "egg", "fruit", "veggie", "dairy", "sweetener", "frozen", "inedible"
    };

    private int inputSlots;
    private int recipeMinTier;
    private ItemStack suppliedFuelType = ItemStack.EMPTY;
    private int suppliedFuelCount;
    private ItemStack baselineFuel = ItemStack.EMPTY;
    private ItemStack[] suppliedInputTypes = new ItemStack[0];
    private int[] suppliedInputCounts = new int[0];
    @Nullable private CrockPotBlockEntity leasedPot;
    private final SlotOutputReception slotOutput = new SlotOutputReception();

    private boolean hasCatConstraints;
    private final float[] catMins = new float[CrockPotRecipeHandler.CAT_COUNT];
    private final float[] catMaxs = new float[CrockPotRecipeHandler.CAT_COUNT];

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }
    @Override public boolean supportsInputBuffer() { return false; }
    public boolean usesPlannedCategoryMaterials() { return hasCatConstraints; }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, null)) return false;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.recipeMinTier = CrockPotRecipeHandler.getMinimumPotTier(recipe);
        resetInventoryOwnership();

        if (!(myLevel.getBlockEntity(pos) instanceof CrockPotBlockEntity pot) || pot.isCooking()) return false;
        if (pot.getPotLevel() < recipeMinTier) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.crockpot.error.pot_level_too_low", recipeMinTier, pot.getPotLevel()));
            return false;
        }
        IItemHandler inv = getItemHandler(pot);
        if (inv == null || inv.getSlots() < 3) return false;
        this.inputSlots = inv.getSlots() - 2;
        for (int slot = 0; slot < inputSlots; slot++) if (!inv.getStackInSlot(slot).isEmpty()) return false;

        this.hasCatConstraints = CrockPotRecipeHandler.hasCategoryConstraints(recipe);
        if (hasCatConstraints) {
            float[][] c = CrockPotRecipeHandler.parseCategoryConstraints(recipe);
            System.arraycopy(c[0], 0, catMins, 0, CrockPotRecipeHandler.CAT_COUNT);
            System.arraycopy(c[1], 0, catMaxs, 0, CrockPotRecipeHandler.CAT_COUNT);
        }
        return true;
    }

    private CrockPotCategoryPlanning.Context categoryContext() {
        return CrockPotCategoryPlanning.capture(materialAccess(), recipe, null, storageEndpoint(), player, myLevel, inputSlots);
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        if (hasCatConstraints) return CrockPotCategoryPlanning.ingredients(categoryContext());
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null ? handler.getIngredients(recipe) : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        if (!hasStorageAccess()) return false;
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            ledger.setStorageEndpoint(storageEndpoint());
            List<ItemStack> materials = new ArrayList<>();
            if (hasCatConstraints) {
                var plan = CrockPotCategoryPlanning.solve(categoryContext());
                if (plan == null) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.crockpot.error.food_values"));
                    Component blocked = buildBlockedCategoriesMessage();
                    if (blocked != null) CraftChatNotifier.sendError(player, blocked);
                    return false;
                }
                if (!reserveSpecs(player, ledger, plan.fixed(), materials)) return false;
                var endpoint = storageEndpoint();
                for (ItemStack want : plan.filler()) {
                    ItemStack reserved = endpoint == null ? ItemStack.EMPTY
                            : ledger.reserveFromEndpoint(CrockPotCategoryPlanning.ingredient(want), 1, endpoint, player);
                    if (reserved.isEmpty()) return false;
                    materials.add(reserved.copy());
                }
            } else {
                int targetSlots = inputSlots > 0 ? inputSlots : CrockPotRecipeHandler.INPUT_SLOT_COUNT;
                List<IngredientSpec> specs = CrockPotRecipeHandler.getSpecificIngredients(recipe, true, targetSlots);
                if (specs != null && !reserveSpecs(player, ledger, specs, materials)) return false;
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            this.usingSharedLedger = false;
            if (!startImpl(player, materials, ledger, false)) {
                for (ItemStack mat : materials) if (!mat.isEmpty()) insertIntoStorage(player, mat, false);
                return false;
            }
            return true;
        }
    }

    private boolean reserveSpecs(ServerPlayer player, ExtractionLedger ledger,
                                 List<IngredientSpec> specs, List<ItemStack> out) {
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                    player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
            if (reserved.isEmpty()) return false;
            out.add(reserved.copy());
        }
        return true;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        return startImpl(player, materials, sharedLedger, true);
    }

    private boolean startImpl(ServerPlayer player, List<ItemStack> materials,
                              ExtractionLedger sharedLedger, boolean shared) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = shared;

        long requestedSlots = 0;
        for (ItemStack s : materials) if (!s.isEmpty()) requestedSlots += s.getCount();
        if (requestedSlots != inputSlots || !myLevel.hasChunkAt(myPos)) return false;

        if (!(myLevel.getBlockEntity(myPos) instanceof CrockPotBlockEntity pot)) return false;
        IItemHandler inv = getItemHandler(pot);
        if (inv == null || inv.getSlots() != inputSlots + 2 || !hasStorageAccess()
                || pot.getPotLevel() < recipeMinTier) return false;
        if (recipe instanceof CrockPotCookingRecipe expected && CrockPotRecipeHandler.hasCategoryConstraints(expected)
                && !CrockPotCategoryPlanning.matchesPreparedRecipe(expected, materials, pot.getPotLevel(), myLevel)) {
            return false;
        }
        if (!acquireInventory(inv, pot)) return false;

        int simSlot = 0;
        for (ItemStack mat : materials) {
            for (int i = 0; i < mat.getCount(); i++) {
                if (!inv.insertItem(simSlot++, mat.copyWithCount(1), true).isEmpty()) {
                    resetInventoryOwnership();
                    return false;
                }
            }
        }
        forceMachineChunk(myLevel, myPos, true);

        int slot = 0;
        for (ItemStack mat : materials) {
            if (mat.isEmpty()) continue;
            for (int i = 0; i < mat.getCount() && slot < inputSlots; i++) {
                ItemStack single = mat.copyWithCount(1);
                if (!inv.insertItem(slot, single, false).isEmpty()) return rollbackRejectedStart(pot);
                suppliedInputTypes[slot] = single;
                suppliedInputCounts[slot]++;
                slot++;
            }
        }
        pot.setChanged();

        if (!topUpFuel(inv) && !pot.isBurning()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crockpot.no_fuel"));
            return rollbackRejectedStart(pot);
        }
        pot.setChanged();
        markCraftStarted();
        return true;
    }

    @NotNull @Override
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        CrockPotBlockEntity pot = leasedPot;
        if (pot == null || be != pot) return failObservation("Crock Pot changed during cooking");
        IItemHandler inv = getItemHandler(pot);
        if (inv == null || inv.getSlots() != inputSlots + 2) return failObservation("Crock Pot item handler unavailable");
        if (!inv.getStackInSlot(inputSlots + 1).isEmpty()) return doneObservation();
        if (!pot.isBurning()) {
            if (topUpFuel(inv)) be.setChanged();
            else warnOnce("fuel-empty", "[RSI-Batch-CrockPot] Waiting for fuel at {}", myPos);
        }
        return workingObservation();
    }

    @Override public OperationOutputSource outputSource() {
        return p -> {
            List<ItemStack> accepted = new ArrayList<>();
            slotOutput.receive(extractOutput(), getExpectedProduction(), IBatchDelegate::matchesProducedItem,
                    accepted::add, stack -> returnPhysicalItem(p, stack));
            return slotOutput.finish(accepted, outputContract());
        };
    }

    private List<ItemStack> extractOutput() {
        if (myLevel == null || !myLevel.hasChunkAt(myPos)) return List.of();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || be != leasedPot || be.isRemoved()) return List.of();
        IItemHandler inv = getItemHandler(be);
        if (inv == null || inv.getSlots() != inputSlots + 2) return List.of();
        List<ItemStack> result = MachineSlotExtraction.extractVisibleContents(inv, inputSlots + 1);
        if (!result.isEmpty()) be.setChanged();
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        recordFailureRecoveredInputs(clearMachineSlotsAndRefund(be));
        forceMachineChunk(myLevel, myPos, false);
        resetInventoryOwnership();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (myLevel != null && myLevel.hasChunkAt(myPos)) clearMachineSlotsAndRefund(myLevel.getBlockEntity(myPos));
        forceMachineChunk(myLevel, myPos, false);
        resetInventoryOwnership();
        resetState();
    }

    @Nullable @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack result = recipe == null || myLevel == null ? ItemStack.EMPTY
                : CrockPotRecipeHandler.declaredOutput(recipe, myLevel.registryAccess());
        return result.isEmpty() ? null : new ExpectedProduction(result, result.getCount());
    }

    @Nullable
    private Component buildBlockedCategoriesMessage() {
        var list = Component.empty();
        int count = 0;
        for (int c = 0; c < CrockPotRecipeHandler.CAT_COUNT; c++) {
            if (catMaxs[c] <= 0.001f) {
                if (count++ > 0) list.append(", ");
                list.append(Component.translatable("rsi.crockpot.category." + CAT_KEYS[c]));
            }
        }
        return count == 0 ? null : Component.translatable("rsi.crockpot.error.blocked_categories", list);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        int blockPotLevel = getBlockPotLevel(level, pos);
        if (blockPotLevel <= 0) blockPotLevel = CrockPotRecipeHandler.INPUT_SLOT_COUNT;
        int remaining = blockPotLevel - CrockPotRecipeHandler.countSlotRequirements(recipe);
        if (CrockPotRecipeHandler.hasCategoryConstraints(recipe)) {
            float[][] c = CrockPotRecipeHandler.parseCategoryConstraints(recipe);
            if (remaining > 0) warnings.add(Component.translatable("rsi.crockpot.food_value_filler", remaining));
            for (int i = 0; i < c[0].length; i++) {
                String name = i < CAT_KEYS.length ? CAT_KEYS[i].toUpperCase() : "?";
                if (c[0][i] > 0) warnings.add(Component.translatable("rsi.crockpot.cat_min", name, String.format("%.1f", c[0][i])));
                if (c[1][i] < Float.MAX_VALUE) warnings.add(Component.translatable("rsi.crockpot.cat_max", name, String.format("%.1f", c[1][i])));
            }
        } else if (remaining > 0) {
            warnings.add(Component.translatable("rsi.crockpot.filler_needed", remaining, RSIntegrationConfig.CROCKPOT_FILLER_ITEM.get()));
        }
        warnings.add(Component.translatable("rsi.crockpot.fuel_warning"));
        return warnings;
    }

    private static boolean isFuel(ItemStack stack) { return !stack.isEmpty() && ForgeHooks.getBurnTime(stack, null) > 0; }

    private boolean topUpFuel(IItemHandler handler) {
        int fuelSlot = inputSlots;
        ItemStack current = handler.getStackInSlot(fuelSlot);
        if (!current.isEmpty() && !isFuel(current)) return false;
        if (current.isEmpty() && !suppliedFuelType.isEmpty()) { suppliedFuelType = ItemStack.EMPTY; suppliedFuelCount = 0; }
        if (!hasStorageAccess()) return isFuel(current);
        ItemStack fuelType = current.isEmpty() ? selectFuelFromStorage() : current.copyWithCount(1);
        if (fuelType.isEmpty()) return isFuel(current);
        if (!suppliedFuelType.isEmpty() && !ItemStack.isSameItemSameTags(suppliedFuelType, fuelType)) {
            suppliedFuelType = ItemStack.EMPTY; suppliedFuelCount = 0;
        }
        int room = CrockPotFuelPolicy.insertionRoom(current, fuelType, handler.getSlotLimit(fuelSlot));
        if (room <= 0) return isFuel(current);
        int burnTime = Math.max(1, ForgeHooks.getBurnTime(fuelType, null));
        int required = FuelMath.requiredItems(RecipeConsumption.estimatedFuelBurnUnits(recipe, 1), burnTime, Integer.MAX_VALUE);
        int missing = Math.max(0, required - current.getCount());
        if (missing <= 0) return isFuel(current);
        ItemStack extracted = extractExactFromStorage(player, fuelType.copyWithCount(1), Math.min(room, missing), false);
        if (extracted.isEmpty()) return isFuel(current);
        ItemStack rem = handler.insertItem(fuelSlot, extracted, false);
        int inserted = extracted.getCount() - rem.getCount();
        if (!rem.isEmpty()) refundMaterial(player, rem);
        if (inserted > 0) {
            if (suppliedFuelType.isEmpty()) suppliedFuelType = extracted.copyWithCount(1);
            suppliedFuelCount += inserted;
        }
        return isFuel(handler.getStackInSlot(fuelSlot));
    }

    private ItemStack selectFuelFromStorage() {
        var endpoint = storageEndpoint();
        if (endpoint == null) return ItemStack.EMPTY;
        var snapshot = materialAccess().snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return ItemStack.EMPTY;
        List<CrockPotFuelPolicy.Candidate> candidates = new ArrayList<>(snapshot.items().size());
        for (var e : snapshot.items()) candidates.add(new CrockPotFuelPolicy.Candidate(e.stack(), e.amount()));
        return CrockPotFuelPolicy.select(candidates);
    }

    private List<ItemStack> clearMachineSlotsAndRefund(@Nullable BlockEntity be) {
        List<ItemStack> recovered = new ArrayList<>();
        CrockPotBlockEntity pot = leasedPot;
        if (pot == null || be != pot || pot.isRemoved()) return recovered;
        IItemHandler handler = getItemHandler(pot);
        if (handler == null || handler.getSlots() != inputSlots + 2) return recovered;
        for (int slot = 0; slot < inputSlots; slot++) {
            int rem = MachineSlotOwnershipPolicy.removableAddedCount(
                    ItemStack.EMPTY, suppliedInputTypes[slot], suppliedInputCounts[slot], handler.getStackInSlot(slot));
            if (rem <= 0) continue;
            ItemStack s = handler.extractItem(slot, rem, false);
            if (!s.isEmpty()) {
                recovered.add(s.copy());
                if (!usingSharedLedger) returnPhysicalItem(player, s);
            }
        }
        for (ItemStack out : MachineSlotExtraction.extractVisibleContents(handler, inputSlots + 1)) {
            returnPhysicalItem(player, out);
        }
        if (!pot.isCooking()) refundSuppliedFuel(handler);
        pot.setChanged();
        return recovered;
    }

    private boolean rollbackRejectedStart(CrockPotBlockEntity pot) {
        clearMachineSlotsAndRefund(pot);
        forceMachineChunk(myLevel, myPos, false);
        resetInventoryOwnership();
        return false;
    }

    private void refundSuppliedFuel(IItemHandler handler) {
        int refundable = MachineSlotOwnershipPolicy.removableAddedCount(
                baselineFuel, suppliedFuelType, suppliedFuelCount, handler.getStackInSlot(inputSlots));
        if (refundable > 0) {
            ItemStack refund = handler.extractItem(inputSlots, refundable, false);
            if (!refund.isEmpty()) {
                ItemStack rem = refundMaterial(player, refund);
                if (!rem.isEmpty()) returnPhysicalItem(player, rem);
            }
        }
        suppliedFuelType = ItemStack.EMPTY;
        suppliedFuelCount = 0;
    }

    private boolean acquireInventory(IItemHandler handler, CrockPotBlockEntity pot) {
        if (leasedPot != null || pot.isCooking()) return false;
        for (int slot = 0; slot < inputSlots; slot++) if (!handler.getStackInSlot(slot).isEmpty()) return false;
        List<ItemStack> prior = MachineSlotExtraction.extractVisibleContents(handler, inputSlots + 1);
        if (!prior.isEmpty()) pot.setChanged();
        for (ItemStack out : prior) returnPhysicalItem(player, out);
        if (!handler.getStackInSlot(inputSlots + 1).isEmpty()) return false;
        baselineFuel = handler.getStackInSlot(inputSlots).copy();
        suppliedInputTypes = new ItemStack[inputSlots];
        suppliedInputCounts = new int[inputSlots];
        Arrays.fill(suppliedInputTypes, ItemStack.EMPTY);
        suppliedFuelType = ItemStack.EMPTY;
        suppliedFuelCount = 0;
        leasedPot = pot;
        return true;
    }

    private void resetInventoryOwnership() {
        leasedPot = null; baselineFuel = ItemStack.EMPTY;
        suppliedFuelType = ItemStack.EMPTY; suppliedFuelCount = 0;
        suppliedInputTypes = new ItemStack[0]; suppliedInputCounts = new int[0];
    }
}
