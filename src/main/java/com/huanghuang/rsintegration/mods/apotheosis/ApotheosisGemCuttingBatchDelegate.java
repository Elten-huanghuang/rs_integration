package com.huanghuang.rsintegration.mods.apotheosis;

import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Executes one dynamic Apotheosis gem rarity upgrade through the real menu. */
public final class ApotheosisGemCuttingBatchDelegate extends InstantBatchDelegate {
    private static final String BLOCK_ID = "apotheosis:gem_cutting_table";

    private ServerLevel level;
    private ResourceKey<Level> dimension;
    private BlockPos pos;
    private ApotheosisGemCuttingInputs inputs;
    private GemCuttingMenu menu;
    private ItemStack expected = ItemStack.EMPTY;
    private final List<ItemStack> results = new ArrayList<>();
    private boolean done;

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
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.delegateResult();
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (inputs == null) return false;
        List<IngredientSpec> specs = inputs.reservationSlots();
        ExtractionLedger privateLedger = materialAccess().newLedger();
        this.ledger = privateLedger;
        this.usingSharedLedger = false;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, dimension, pos).orElse(null));
        }
        privateLedger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(specs.size());
        for (IngredientSpec spec : specs) {
            ItemStack stack = MaterialAccess.ensureMaterialAvailable(
                    player, dimension, pos, spec.ingredient(), spec.count(), privateLedger);
            if (stack.isEmpty()) {
                privateLedger.close();
                return false;
            }
            materials.add(stack.copy());
        }
        if (!privateLedger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (start(player, materials)) return true;
        privateLedger.refundCommittedToEndpoint(storageEndpoint(), player);
        return false;
    }

    @Override
    public boolean startPreparedOperation(@Nonnull ServerPlayer player,
                                         @Nonnull List<ItemStack> materials,
                                         @Nonnull ExtractionLedger sharedLedger) {
        this.ledger = sharedLedger;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return start(player, materials);
    }

    private boolean start(ServerPlayer player, List<ItemStack> materials) {
        if (inputs == null || !isTable(level, pos)) return false;
        var menuInputs = inputs.forBatch(materials, preparedExecutions());
        if (menuInputs == null) return false;
        AbstractContainerMenu created = createMenu(player);
        if (!(created instanceof GemCuttingMenu cutting)) return false;
        this.menu = cutting;
        for (int i = 0; i < 4; i++) if (cutting.getSlot(i).hasItem()) return failStart();

        results.clear();
        for (int execution = 0; execution < preparedExecutions(); execution++) {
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

    @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) { return done; }
    @Override protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return done ? doneObservation() : workingObservation();
    }
    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract());
    }
    private List<ItemStack> takeResults(@Nonnull ServerPlayer player) {
        List<ItemStack> output = results.stream().map(ItemStack::copy).toList();
        results.clear();
        done = false;
        resetInstantBatch();
        return output;
    }
    @Override public ExpectedProduction getExpectedProduction() {
        return expected.isEmpty() ? null : new ExpectedProduction(
                expected, scaledCount(expected.getCount(), preparedExecutions()));
    }
    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        clearMenu(); results.clear(); done = false; resetInstantBatch(); resetState();
    }
    @Override public void cleanup(@Nonnull ServerPlayer player) {
        clearMenu(); results.clear(); done = false; resetInstantBatch(); resetState();
    }
    @Override public @Nonnull BlockPos getMachinePos() { return pos; }

    private void clearMenu() {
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
