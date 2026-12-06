package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineSlotExtraction;
import com.huanghuang.rsintegration.crafting.batch.MachineSlotOwnershipPolicy;
import com.huanghuang.rsintegration.crafting.batch.SlotOutputReception;
import net.minecraftforge.registries.ForgeRegistries;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPacketUtils;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.sihenzhang.crockpot.block.entity.CrockPotBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.common.ForgeHooks;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import static com.huanghuang.rsintegration.mods.crockpot.CrockPotInventory.getBlockPotLevel;
import static com.huanghuang.rsintegration.mods.crockpot.CrockPotInventory.getItemHandler;

/** 执行各等级烹饪锅的批量合成。 */
public final class CrockPotBatchDelegate extends AbstractBatchDelegate {

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        // 每口锅独占自己的输入和产物槽，合成链先为每口锅预留一次合成用料。
        return BatchConcurrencyCapabilities.machineSlot();
    }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private int inputSlots;
    private int recipeMinTier;
    private ItemStack suppliedFuelType = ItemStack.EMPTY;
    private int suppliedFuelCount;
    private ItemStack baselineFuel = ItemStack.EMPTY;
    private ItemStack[] suppliedInputTypes = new ItemStack[0];
    private int[] suppliedInputCounts = new int[0];
    @Nullable
    private CrockPotBlockEntity leasedPot;
    private final SlotOutputReception slotOutput = new SlotOutputReception();

    // 食材属性的上下限
    private boolean hasCatConstraints;
    private final float[] catMins = new float[CrockPotRecipeHandler.CAT_COUNT];
    private final float[] catMaxs = new float[CrockPotRecipeHandler.CAT_COUNT];

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = CraftPacketUtils.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.machineDim = myDim.location();
        this.machineServer = level.getServer();
        this.myPos = pos;
        this.player = player;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftPacketUtils.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.recipeMinTier = CrockPotRecipeHandler.getMinimumPotTier(found);
        resetInventoryOwnership();

        if (!(level.getBlockEntity(pos) instanceof CrockPotBlockEntity pot) || pot.isCooking()) return false;
        if (pot.getPotLevel() < recipeMinTier) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.crockpot.error.pot_level_too_low", recipeMinTier, pot.getPotLevel()));
            return false;
        }

        IItemHandler inventory = getItemHandler(pot);
        if (inventory == null || inventory.getSlots() < 3) return false;
        this.inputSlots = inventory.getSlots() - 2;
        for (int slot = 0; slot < inputSlots; slot++) {
            if (!inventory.getStackInSlot(slot).isEmpty()) return false;
        }

        this.hasCatConstraints = CrockPotRecipeHandler.hasCategoryConstraints(found);
        if (hasCatConstraints) {
            float[][] constraints = CrockPotRecipeHandler.parseCategoryConstraints(found);
            System.arraycopy(constraints[0], 0, catMins, 0, CrockPotRecipeHandler.CAT_COUNT);
            System.arraycopy(constraints[1], 0, catMaxs, 0, CrockPotRecipeHandler.CAT_COUNT);
        }

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-CrockPot] validateAndInit OK: recipe={} potTier={} inputSlots={} hasCatConstraints={}",
                recipeId, pot.getPotLevel(), inputSlots, hasCatConstraints);
        return true;
    }

    public boolean usesPlannedCategoryMaterials() {
        return hasCatConstraints;
    }

    private CrockPotCategoryPlanning.Context categoryContext() {
        return CrockPotCategoryPlanning.capture(materialAccess(), recipe, null, storageEndpoint(), player, myLevel, inputSlots);
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        if (hasCatConstraints) {
            return CrockPotCategoryPlanning.ingredients(categoryContext());
        }

        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler != null) {
            return handler.getIngredients(recipe);
        }
        return CraftPacketUtils.extractIngredientSpecs(recipe);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftPacketUtils.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        if (!hasStorageAccess()) return false;

        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            ledger.setStorageEndpoint(storageEndpoint());
            List<ItemStack> materials = new ArrayList<>();

            // 提交前退出时，账本会在关闭时撤销预留。
            if (hasCatConstraints) {
                // 固定原料允许补产；补位按规划选定的库存身份预留。
                var plan = CrockPotCategoryPlanning.solve(categoryContext());
                if (plan == null) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.crockpot.error.food_values"));
                    Component blocked = buildBlockedCategoriesMessage();
                    if (blocked != null) {
                        CraftChatNotifier.sendError(player, blocked);
                    }
                    return false;
                }
                for (IngredientSpec spec : plan.fixed()) {
                    if (spec.isEmpty()) continue;
                    ItemStack reserved = CraftPacketUtils.ensureMaterialAvailable(
                            player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                    if (reserved.isEmpty()) return false;
                    materials.add(reserved.copy());
                }
                for (ItemStack want : plan.filler()) {
                    var endpoint = storageEndpoint();
                    ItemStack reserved = endpoint == null ? ItemStack.EMPTY
                            : ledger.reserveFromEndpoint(
                                    CrockPotCategoryPlanning.ingredient(want), 1, endpoint, player);
                    if (reserved.isEmpty()) return false;
                    materials.add(reserved.copy());
                }
            } else {
                // 没有属性限制的配方使用固定原料，空槽用配置的材料补齐。
                List<IngredientSpec> specs = getIngredients();
                if (specs != null) {
                    for (IngredientSpec spec : specs) {
                        if (spec.isEmpty()) continue;
                        ItemStack reserved = CraftPacketUtils.ensureMaterialAvailable(
                                player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                        if (reserved.isEmpty()) return false;
                        materials.add(reserved.copy());
                    }
                }
            }

            // 各项预留完成后提交账本，实际取出材料。
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;

            this.usingSharedLedger = false;
            if (!startPreparedOperationImpl(player, materials, ledger, false)) {
                for (ItemStack mat : materials) {
                    if (!mat.isEmpty())
                        insertIntoStorage(player, mat, false);
                }
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        return startPreparedOperationImpl(player, materials, sharedLedger, true);
    }

    private boolean startPreparedOperationImpl(ServerPlayer player, List<ItemStack> materials,
                                              ExtractionLedger sharedLedger,
                                              boolean shared) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = shared;

        long requestedSlots = materials.stream()
                .filter(stack -> !stack.isEmpty())
                .mapToLong(ItemStack::getCount)
                .sum();
        if (requestedSlots != inputSlots) return false;

        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-CrockPot] BlockEntity missing at {}", myPos);
            return false;
        }
        if (!(be instanceof CrockPotBlockEntity pot)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-CrockPot] Wrong BE type: {}", be.getClass().getName());
            return false;
        }

        IItemHandler itemHandler = getItemHandler(be);
        int expectedSlots = inputSlots + 2;
        if (itemHandler == null || itemHandler.getSlots() != expectedSlots) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-CrockPot] Unexpected item handler size: {}, expected {}",
                    itemHandler != null ? itemHandler.getSlots() : 0, expectedSlots);
            return false;
        }
        if (!hasStorageAccess() || pot.getPotLevel() < recipeMinTier || !acquireInventory(itemHandler, pot)) return false;

        int simulatedSlot = 0;
        for (ItemStack material : materials) {
            for (int i = 0; i < material.getCount(); i++) {
                ItemStack single = material.copyWithCount(1);
                if (!itemHandler.insertItem(simulatedSlot++, single, true).isEmpty()) {
                    resetInventoryOwnership();
                    return false;
                }
            }
        }

        forceChunkLoad(true);

        // 每份食材单独占一个输入槽。
        int slot = 0;
        for (ItemStack mat : materials) {
            if (mat.isEmpty()) continue;
            int count = mat.getCount();
            for (int i = 0; i < count; i++) {
                if (slot >= inputSlots) {
                    RSIntegrationMod.LOGGER.warn("[RSI-Batch-CrockPot] Too many items for inputSlots={}", inputSlots);
                    break;
                }
                ItemStack single = mat.copyWithCount(1);
                ItemStack remainder = itemHandler.insertItem(slot, single, false);
                if (!remainder.isEmpty()) {
                    RSIntegrationMod.LOGGER.warn("[RSI-Batch-CrockPot] Failed to insert into slot {}: {}", slot,
                            remainder);
                    return rollbackRejectedStart(pot);
                }
                suppliedInputTypes[slot] = single.copyWithCount(1);
                suppliedInputCounts[slot]++;
                slot++;
            }
        }
        be.setChanged();

        // 燃料单独结算。提前补足所需数量，避免短效燃料烧完后停煮。
        boolean fuelReady = topUpFuel(itemHandler);
        if (!fuelReady && !pot.isBurning()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crockpot.no_fuel"));
            return rollbackRejectedStart(pot);
        }
        be.setChanged();
        markCraftStarted();

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-CrockPot] Materials inserted, cooking should start next tick");
        return true;
    }

    @NotNull
    @Override
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        CrockPotBlockEntity pot = leasedPot;
        if (pot == null || be != pot) return failObservation("Crock Pot changed during cooking");

        IItemHandler itemHandler = getItemHandler(pot);
        if (itemHandler == null || itemHandler.getSlots() != inputSlots + 2) {
            return failObservation("Crock Pot item handler unavailable");
        }
        // 锅一次出完一整份，产物出现后就可以交接，品类和数量留给结算。
        if (!itemHandler.getStackInSlot(inputSlots + 1).isEmpty()) return doneObservation();
        if (!pot.isBurning()) {
            if (topUpFuel(itemHandler)) {
                be.setChanged();
            } else {
                warnOnce("fuel-empty", "[RSI-Batch-CrockPot] Waiting for fuel at {}", myPos);
            }
        }
        return workingObservation();
    }

    @Override public OperationOutputSource outputSource() {
        return this::collectFinishedOutput;
    }

    private OperationOutputSource.Handoff collectFinishedOutput(ServerPlayer player) {
        List<ItemStack> accepted = new ArrayList<>();
        ExpectedProduction expected = getExpectedProduction();
        slotOutput.receive(extractOutput(), expected, IBatchDelegate::matchesProducedItem,
                accepted::add, stack -> returnPhysicalItem(player, stack));
        return slotOutput.finish(accepted, outputContract());
    }

    private List<ItemStack> extractOutput() {
        if (myLevel == null || !myLevel.hasChunkAt(myPos)) return List.of();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || be != leasedPot || be.isRemoved()) return List.of();

        IItemHandler itemHandler = getItemHandler(be);
        if (itemHandler == null || itemHandler.getSlots() != inputSlots + 2) return List.of();

        List<ItemStack> result = MachineSlotExtraction.extractVisibleContents(itemHandler, inputSlots + 1);
        if (!result.isEmpty()) be.setChanged();
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        recordFailureRecoveredInputs(clearMachineSlotsAndRefund(be));
        forceChunkLoad(false);
        resetInventoryOwnership();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (myLevel != null && myLevel.hasChunkAt(myPos)) {
            clearMachineSlotsAndRefund(myLevel.getBlockEntity(myPos));
        }
        forceChunkLoad(false);
        resetInventoryOwnership();
        resetState();
    }

    @Override
    public BlockPos getMachinePos() { return myPos; }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack result = recipe == null || myLevel == null ? ItemStack.EMPTY
                : CrockPotRecipeHandler.declaredOutput(recipe, myLevel.registryAccess());
        return result.isEmpty() ? null : new ExpectedProduction(result, result.getCount());
    }

    /** 列出上限为零、不允许加入的食材属性。 */
    @Nullable
    private Component buildBlockedCategoriesMessage() {
        String[] keys = {"meat", "monster", "fish", "egg", "fruit",
                "veggie", "dairy", "sweetener", "frozen", "inedible"};
        var list = Component.empty();
        int count = 0;
        for (int c = 0; c < CrockPotRecipeHandler.CAT_COUNT; c++) {
            if (catMaxs[c] <= 0.001f) {
                if (count++ > 0) list.append(", ");
                list.append(Component.translatable("rsi.crockpot.category." + keys[c]));
            }
        }
        return count == 0 ? null : Component.translatable("rsi.crockpot.error.blocked_categories", list);
    }

    private List<IngredientSpec> getIngredients() {
        // 有属性限制时，空槽另按食材属性补齐。其他配方在这里补到实际槽数，
        // 因为烹饪锅必须填满输入槽才会开煮。未取得实际槽数时使用默认值。
        boolean pad = !hasCatConstraints;
        int targetSlots = inputSlots > 0 ? inputSlots : CrockPotRecipeHandler.INPUT_SLOT_COUNT;
        return CrockPotRecipeHandler.getSpecificIngredients(recipe, pad, targetSlots);
    }

    // ── 合成预览提示 ────────────────────────────────────────────

    public static void addFuelIfNeeded(@Nullable String recipeModTypeId,
                                       Map<Item, Long> itemAvailable,
                                       Map<Item, Ingredient> itemSource,
                                       Map<Item, Long> neededCounts,
                                       long requiredBurnUnits) {
        if (!"crockpot".equals(recipeModTypeId)) return;

        // 预览的燃料优先顺序与执行时一致。
        Item preferred = null;
        for (String id : RSIntegrationConfig.CROCKPOT_FUEL_PRIORITY.get()) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl == null) continue;
            Item item = ForgeRegistries.ITEMS.getValue(rl);
            if (item != null && item != Items.AIR && itemAvailable.getOrDefault(item, 0L) > 0
                    && ForgeHooks.getBurnTime(new ItemStack(item), null) > 0) {
                preferred = item;
                break;
            }
        }
        if (preferred != null) {
            int burnTime = Math.max(1,
                    ForgeHooks.getBurnTime(new ItemStack(preferred), null));
            int fuelNeeded = (int) Math.min(Integer.MAX_VALUE,
                    InputConsumption.fuel(1L).requiredPhysicalAmount(
                            requiredBurnUnits, 1L, burnTime));
            neededCounts.merge(preferred, (long) fuelNeeded, SaturatingLongMath::signedAdd);
            itemSource.putIfAbsent(preferred, Ingredient.of(preferred));
            return;
        }
        CraftPacketUtils.addFuelToMaterials(
                itemAvailable, itemSource, neededCounts, requiredBurnUnits);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                @Nullable ResourceLocation dim,
                                                @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        ServerLevel level = CraftPacketUtils.resolveLevel(player.server, dim, player);
        int blockPotLevel = getBlockPotLevel(level, pos);
        // 未指定锅时使用默认输入槽数；配方的锅等级只表示最低等级要求。
        if (blockPotLevel <= 0) blockPotLevel = CrockPotRecipeHandler.INPUT_SLOT_COUNT;
        int slotReqs = CrockPotRecipeHandler.countSlotRequirements(recipe);
        int remaining = blockPotLevel - slotReqs;

        if (CrockPotRecipeHandler.hasCategoryConstraints(recipe)) {
            float[][] constraints = CrockPotRecipeHandler.parseCategoryConstraints(recipe);
            float[] mins = constraints[0];
            float[] maxs = constraints[1];

            if (remaining > 0) {
                warnings.add(Component.translatable("rsi.crockpot.food_value_filler",
                        remaining));
            }

            for (int c = 0; c < mins.length; c++) {
                if (mins[c] > 0) {
                    String catName = getCategoryName(c);
                    warnings.add(Component.translatable("rsi.crockpot.cat_min",
                            catName, String.format("%.1f", mins[c])));
                }
            }
            for (int c = 0; c < maxs.length; c++) {
                if (maxs[c] < Float.MAX_VALUE) {
                    String catName = getCategoryName(c);
                    warnings.add(Component.translatable("rsi.crockpot.cat_max",
                            catName, String.format("%.1f", maxs[c])));
                }
            }
        } else if (remaining > 0) {
            String fillerId = RSIntegrationConfig.CROCKPOT_FILLER_ITEM.get();
            warnings.add(Component.translatable("rsi.crockpot.filler_needed",
                    remaining, fillerId));
        }

        warnings.add(Component.translatable("rsi.crockpot.fuel_warning"));

        return warnings;
    }

    private static String getCategoryName(int ordinal) {
        // 名称与模组 FoodCategory 枚举的顺序一致。
        String[] names = {"MEAT", "MONSTER", "FISH", "EGG", "FRUIT",
                "VEGGIE", "DAIRY", "SWEETENER", "FROZEN", "INEDIBLE"};
        return ordinal >= 0 && ordinal < names.length ? names[ordinal] : "?";
    }

    private static boolean isFuel(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return ForgeHooks.getBurnTime(stack, null) > 0;
    }

    private boolean topUpFuel(IItemHandler handler) {
        int fuelSlot = inputSlots;
        ItemStack current = handler.getStackInSlot(fuelSlot);
        if (!current.isEmpty() && !isFuel(current)) return false;

        if (current.isEmpty() && !suppliedFuelType.isEmpty()) {
            suppliedFuelType = ItemStack.EMPTY;
            suppliedFuelCount = 0;
        }
        if (!hasStorageAccess()) return isFuel(current);

        ItemStack fuelType = current.isEmpty() ? selectFuelFromStorage() : current.copyWithCount(1);
        if (fuelType.isEmpty()) return isFuel(current);

        if (!suppliedFuelType.isEmpty()
                && !ItemStack.isSameItemSameTags(suppliedFuelType, fuelType)) {
            suppliedFuelType = ItemStack.EMPTY;
            suppliedFuelCount = 0;
        }

        int room = CrockPotFuelPolicy.insertionRoom(
                current, fuelType, handler.getSlotLimit(fuelSlot));
        if (room <= 0) return isFuel(current);

        int burnTime = Math.max(1, ForgeHooks.getBurnTime(fuelType, null));
        long requiredBurnUnits = CraftPacketUtils.estimatedFuelBurnUnits(recipe, 1);
        int required = (int) Math.min(Integer.MAX_VALUE,
                InputConsumption.fuel(1L).requiredPhysicalAmount(
                        requiredBurnUnits, 1L, burnTime));
        int missing = Math.max(0, required - current.getCount());
        if (missing <= 0) return isFuel(current);
        room = Math.min(room, missing);

        ItemStack extracted = extractExactFromStorage(player, fuelType.copyWithCount(1), room, false);
        if (extracted.isEmpty()) return isFuel(current);

        ItemStack remainder = handler.insertItem(fuelSlot, extracted, false);
        int inserted = extracted.getCount() - remainder.getCount();
        if (!remainder.isEmpty()) {
            refundMaterial(player, remainder);
        }
        if (inserted > 0) {
            if (suppliedFuelType.isEmpty()) {
                suppliedFuelType = extracted.copyWithCount(1);
            }
            suppliedFuelCount += inserted;
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-Batch-CrockPot] Supplied {} fuel item(s) at {}", inserted, myPos);
        }
        return isFuel(handler.getStackInSlot(fuelSlot));
    }

    private ItemStack selectFuelFromStorage() {
        List<ItemStack> candidates = new ArrayList<>();
        var endpoint = storageEndpoint();
        if (endpoint == null) return ItemStack.EMPTY;
        var snapshot = materialAccess().snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return ItemStack.EMPTY;
        for (var entry : snapshot.items()) {
            candidates.add(entry.stack());
        }
        ItemStack selected = CrockPotFuelPolicy.select(
                candidates, RSIntegrationConfig.CROCKPOT_FUEL_PRIORITY.get(),
                stack -> ForgeHooks.getBurnTime(stack, null));
        return selected != null ? selected : ItemStack.EMPTY;
    }

    private List<ItemStack> clearMachineSlotsAndRefund(@Nullable BlockEntity be) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        CrockPotBlockEntity pot = leasedPot;
        if (pot == null || be != pot || pot.isRemoved()) return recoveredInputs;

        IItemHandler handler = getItemHandler(pot);
        if (handler == null || handler.getSlots() != inputSlots + 2) return recoveredInputs;

        for (int slot = 0; slot < inputSlots; slot++) {
            ItemStack current = handler.getStackInSlot(slot);
            int removable = MachineSlotOwnershipPolicy.removableAddedCount(
                    ItemStack.EMPTY, suppliedInputTypes[slot], suppliedInputCounts[slot], current);
            if (removable <= 0) continue;
            ItemStack s = handler.extractItem(slot, removable, false);
            if (!s.isEmpty()) recoveredInputs.add(s.copy());
            if (!s.isEmpty() && !usingSharedLedger) returnPhysicalItem(player, s);
        }
        // 产物槽在开始时已腾空。无论烹饪锅实际选中哪道菜，都要回收实物，
        // 但不能把它交给订单当作目标产物，也不能按它补退已消耗的原料。
        for (ItemStack output : MachineSlotExtraction.extractVisibleContents(handler, inputSlots + 1)) {
            returnPhysicalItem(player, output);
        }
        // 中途取消时保留仍在使用的燃料，让锅中的菜煮完。
        if (!pot.isCooking()) refundSuppliedFuel(handler);
        pot.setChanged();
        return recoveredInputs;
    }

    private boolean rollbackRejectedStart(CrockPotBlockEntity pot) {
        clearMachineSlotsAndRefund(pot);
        forceChunkLoad(false);
        resetInventoryOwnership();
        return false;
    }

    private void refundSuppliedFuel(IItemHandler handler) {
        ItemStack current = handler.getStackInSlot(inputSlots);
        int refundable = MachineSlotOwnershipPolicy.removableAddedCount(
                baselineFuel, suppliedFuelType, suppliedFuelCount, current);
        if (refundable > 0) {
            ItemStack refund = handler.extractItem(inputSlots, refundable, false);
            if (!refund.isEmpty()) {
                ItemStack remainder = refundMaterial(player, refund);
                if (!remainder.isEmpty()) returnPhysicalItem(player, remainder);
            }
        }
        suppliedFuelType = ItemStack.EMPTY;
        suppliedFuelCount = 0;
    }

    private boolean acquireInventory(IItemHandler handler, CrockPotBlockEntity pot) {
        // 锅开煮时已消耗输入，输入与产物槽都空也不代表空闲。
        if (leasedPot != null || pot.isCooking()) return false;
        for (int slot = 0; slot < inputSlots; slot++) {
            if (!handler.getStackInSlot(slot).isEmpty()) return false;
        }
        List<ItemStack> priorOutput = MachineSlotExtraction.extractVisibleContents(handler, inputSlots + 1);
        if (!priorOutput.isEmpty()) pot.setChanged();
        for (ItemStack output : priorOutput) returnPhysicalItem(player, output);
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
        leasedPot = null;
        baselineFuel = ItemStack.EMPTY;
        suppliedFuelType = ItemStack.EMPTY;
        suppliedFuelCount = 0;
        suppliedInputTypes = new ItemStack[0];
        suppliedInputCounts = new int[0];
    }

    private void forceChunkLoad(boolean load) {
        forceMachineChunk(myLevel, myPos, load);
    }
}
