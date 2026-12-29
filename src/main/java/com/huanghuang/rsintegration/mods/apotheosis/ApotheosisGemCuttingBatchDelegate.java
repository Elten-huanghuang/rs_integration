package com.huanghuang.rsintegration.mods.apotheosis;

import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.MenuMachineBatchDelegate;
import dev.shadowsoffire.apotheosis.adventure.socket.gem.GemInstance;
import dev.shadowsoffire.apotheosis.adventure.socket.gem.cutting.GemCuttingMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/** Executes one dynamic Apotheosis gem rarity upgrade through the real menu. */
public final class ApotheosisGemCuttingBatchDelegate extends MenuMachineBatchDelegate {
    private static final String BLOCK_ID = "apotheosis:gem_cutting_table";

    private ResourceKey<Level> dimension;
    private ApotheosisGemCuttingInputs inputs;
    private GemCuttingMenu menu;

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (resolved == null || !isTable(resolved, pos)) return false;
        ApotheosisGemCuttingRecipe found = ApotheosisGemCuttingCatalog.byId(recipeId);
        if (found == null) return false;
        this.level = resolved;
        this.dimension = resolved.dimension();
        this.pos = pos.immutable();
        this.inputs = new ApotheosisGemCuttingInputs(
                new ApotheosisGemCuttingRecipeHandler().getIngredients(found));
        this.expected = found.getResultItem(resolved.registryAccess());
        this.results.clear();
        this.done = false;
        this.menu = null;
        resetInstantBatch();
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        markCraftStarted();
        return !expected.isEmpty();
    }

    @Override
    public boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return isTable(level, pos);
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(inputs == null ? null : inputs.reservationSlots());
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (inputs == null) return false;
        List<IngredientSpec> specs = inputs.reservationSlots();
        return startPrivateMenuOperation(player, specs, dimension);
    }

    @Override
    protected boolean startMenuOperation(ServerPlayer player, List<ItemStack> materials) {
        if (inputs == null || !isTable(level, pos)) return false;
        var menuInputs = inputs.forBatch(materials, preparedExecutions());
        if (menuInputs == null) return false;
        AbstractContainerMenu created = createMenu(player);
        if (!(created instanceof GemCuttingMenu cutting)) return false;
        results.clear();
        for (int execution = 0; execution < preparedExecutions(); execution++) {
            for (int i = 0; i < 4; i++) {
                if (cutting.getSlot(i).hasItem()) {
                    menu = null;
                    return failStart();
                }
            }
            menu = cutting;
            cutting.getSlot(0).set(menuInputs.gem().copy());
            cutting.getSlot(1).set(menuInputs.dust().copy());
            cutting.getSlot(2).set(menuInputs.gem().copy());
            cutting.getSlot(3).set(menuInputs.rarityMaterial().copy());

            if (!cutting.clickMenuButton(player, 0)) return failStart();
            ItemStack produced = cutting.getSlot(0).getItem().copy();
            if (!matchesTarget(produced, expected)) {
                RsiCore.LOGGER.warn(
                        "[RSI-Apotheosis] Gem cutting output mismatch at {}", pos);
                return failStart();
            }
            results.add(cutting.getSlot(0).remove(produced.getCount()));
            clearCraftingSlots();
        }
        clearMenu();
        done = true;
        return true;
    }

    private boolean failStart() {
        results.clear();
        clearMenu();
        return false;
    }

    private AbstractContainerMenu createMenu(ServerPlayer player) {
        MenuProvider provider = level.getBlockState(pos).getMenuProvider(level, pos);
        return provider == null ? null : provider.createMenu(-1, player.getInventory(), player);
    }

    @Override
    protected void clearMenu() {
        if (menu == null) return;
        clearCraftingSlots();
        menu = null;
    }

    private void clearCraftingSlots() {
        if (menu == null) return;
        for (int i = 0; i < 4; i++) {
            if (menu.getSlot(i).hasItem()) menu.getSlot(i).remove(menu.getSlot(i).getItem().getCount());
        }
    }

    private static boolean matchesTarget(ItemStack actual, ItemStack target) {
        GemInstance a = GemInstance.unsocketed(actual);
        GemInstance b = GemInstance.unsocketed(target);
        return a.isValidUnsocketed() && b.isValidUnsocketed()
                && a.gem().getId().equals(b.gem().getId())
                && a.rarity().get().ordinal() == b.rarity().get().ordinal();
    }

    private static boolean isTable(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        return id != null && BLOCK_ID.equals(id.toString());
    }
}
