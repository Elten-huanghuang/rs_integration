package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/** Executes an instant external crafting recipe through the machine's real server menu. */
public abstract class ReflectiveMenuBatchDelegate extends MenuMachineBatchDelegate {
    private final String recipeClass;
    private final String menuClass;
    private final String blockId;
    private final int inputCount;
    private final int resultSlotIndex;
    private final boolean strictResultNbt;

    protected ResourceKey<Level> dimension;
    protected Recipe<?> recipe;
    protected AbstractContainerMenu menu;

    protected ReflectiveMenuBatchDelegate(String recipeClass, String menuClass, String blockId,
                                          int inputCount, int resultSlotIndex, boolean strictResultNbt) {
        this.recipeClass = recipeClass;
        this.menuClass = menuClass;
        this.blockId = blockId;
        this.inputCount = inputCount;
        this.resultSlotIndex = resultSlotIndex;
        this.strictResultNbt = strictResultNbt;
    }

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        Recipe<?> found = resolved == null ? null : resolved.getRecipeManager().byKey(recipeId).orElse(null);
        if (resolved == null || found == null || !found.getClass().getName().equals(recipeClass)
                || !isMachine(resolved, pos)) return false;
        this.level = resolved;
        this.dimension = resolved.dimension();
        this.pos = pos.immutable();
        this.recipe = found;
        this.expected = found.getResultItem(resolved.registryAccess()).copy();
        this.menu = null;
        this.results.clear();
        this.done = false;
        resetInstantBatch();
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        markCraftStarted();
        List<IngredientSpec> specs = recipeSlots();
        return !expected.isEmpty() && specs != null && !specs.isEmpty() && specs.size() <= inputCount;
    }

    @Override public boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return isMachine(level, pos);
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        return recipe == null ? null : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() > inputCount) return false;
        return startPrivateMenuOperation(player, specs, dimension);
    }

    @Override
    protected boolean startMenuOperation(ServerPlayer player, List<ItemStack> materials) {
        done = false;
        results.clear();
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || materials.size() != specs.size() || specs.size() > inputCount
                || !isMachine(level, pos)) return false;
        MenuProvider provider = level.getBlockState(pos).getMenuProvider(level, pos);
        if (provider == null) return false;
        AbstractContainerMenu created;
        try {
            created = provider.createMenu(-1, player.getInventory(), player);
        } catch (RuntimeException e) {
            RsiCore.LOGGER.warn("[RSI-MenuCraft] Cannot create {} at {}", menuClass, pos, e);
            return false;
        }
        if (created == null || !created.getClass().getName().equals(menuClass)) return false;
        int[] remaining = new int[materials.size()];
        for (int i = 0; i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            if (material == null || material.isEmpty() || material.getCount() < specs.get(i).count()
                    || !IngredientMatcher.test(specs.get(i).ingredient(), material)) {
                return false;
            }
            remaining[i] = material.getCount();
        }

        for (int execution = 0; execution < preparedExecutions(); execution++) {
            // 启动前已在槽里的物品不属于本次操作，拒绝时也不能由 cleanup 清空。
            if (!machineSlotsEmpty(created)) {
                results.clear();
                menu = null;
                return false;
            }
            menu = created;
            for (int i = 0; i < specs.size(); i++) {
                IngredientSpec spec = specs.get(i);
                if (remaining[i] < spec.count()) {
                    results.clear();
                    clearMenu();
                    return false;
                }
                menu.getSlot(menuInputSlotIndex(i)).set(
                        materials.get(i).copyWithCount(spec.count()));
                remaining[i] -= spec.count();
            }
            menu.slotsChanged(menu.getSlot(0).container);
            Slot resultSlot = menu.getSlot(resultSlotIndex);
            ItemStack displayed = resultSlot.getItem().copy();
            if (!matchesExpected(displayed)) {
                RsiCore.LOGGER.warn(
                        "[RSI-MenuCraft] Output mismatch for {} at {}: expected={}, actual={}",
                        recipe.getId(), pos, expected, displayed);
                results.clear();
                clearMenu();
                return false;
            }
            ItemStack taken = resultSlot.remove(displayed.getCount());
            if (!matchesExpected(taken)) {
                results.clear();
                clearMenu();
                return false;
            }
            InventoryDeltaCapture inventory = InventoryDeltaCapture.snapshot(player);
            resultSlot.onTake(player, taken);
            results.add(taken.copy());
            results.addAll(inventory.removeAdded(player));
            collectRemainingInputs();
            clearCraftingSlots();
        }
        clearMenu();
        done = true;
        return true;
    }

    private boolean matchesExpected(ItemStack actual) {
        if (actual.isEmpty() || actual.getCount() != expected.getCount()
                || !ItemStack.isSameItem(actual, expected)) return false;
        return !strictResultNbt || IngredientMatcher.matchesProducedOutput(expected, actual);
    }

    private boolean machineSlotsEmpty(AbstractContainerMenu menu) {
        for (int i = 0; i < inputCount; i++) {
            if (menu.getSlot(menuInputSlotIndex(i)).hasItem()) return false;
        }
        return !menu.getSlot(resultSlotIndex).hasItem();
    }

    private void collectRemainingInputs() {
        for (int i = 0; i < inputCount; i++) {
            Slot slot = menu.getSlot(menuInputSlotIndex(i));
            if (slot.hasItem()) results.add(slot.remove(slot.getItem().getCount()).copy());
        }
    }

    private void clearCraftingSlots() {
        if (menu == null) return;
        for (int i = 0; i < inputCount; i++) clearSlot(menu.getSlot(menuInputSlotIndex(i)));
        clearSlot(menu.getSlot(resultSlotIndex));
    }

    @Override
    protected void clearMenu() {
        if (menu == null) return;
        clearCraftingSlots();
        menu = null;
    }

    /** Maps recipe input order to the physical menu slot order. */
    protected int menuInputSlotIndex(int recipeInputIndex) {
        return recipeInputIndex;
    }

    private static void clearSlot(Slot slot) {
        if (slot.hasItem()) slot.remove(slot.getItem().getCount());
    }

    private boolean isMachine(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        return id != null && blockId.equals(id.toString());
    }

    @Override protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        if (!isMachine(level, pos)) return failObservation("menu machine replaced");
        return done ? doneObservation() : workingObservation();
    }

    @Override protected void afterMenuOutput() {
        if (ledger != null && !usingSharedLedger && ledger.isCommitted()) ledger.settleAllCommitted();
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        resetMenuOperation();
    }

    @Override public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        clearMenu(); results.clear(); done = false; resetInstantBatch();
        expected = ItemStack.EMPTY; resetState();
    }

}
