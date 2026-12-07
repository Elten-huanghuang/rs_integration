package com.huanghuang.rsintegration.mods.crabbersdelight;

import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.reflection.probes.CrabbersDelightReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.ItemHandlerHelper;
import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Crabber's Delight Crab Traps. */
public final class CrabTrapBatchDelegate extends AbstractBatchDelegate {

    private static final int BAIT_SLOT = 0;
    private static final int OUTPUT_START = 1;
    private static final int OUTPUT_END = 28;
    private static final int TOTAL_SLOTS = 28;

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private CrabTrapLootWrapper wrapper;
    private boolean craftDone;
    private ItemStack placedBait = ItemStack.EMPTY;

    private static volatile Field inventoryField;
    private static volatile boolean reflectionProbed;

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

        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrabTrap] Not a CrabTrapBlockEntity at {}", pos);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crabtrap.error.not_crab_trap"));
            return false;
        }

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found instanceof CrabTrapLootWrapper cbw) {
            this.wrapper = cbw;
        } else {
            // Try resolver directly
            found = CrabTrapRecipeResolver.resolveRecipe(level, recipeId);
            if (found instanceof CrabTrapLootWrapper cbw2) {
                this.wrapper = cbw2;
            } else {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found",
                        recipeId.toString()));
                return false;
            }
        }

        this.craftDone = false;
        this.placedBait = ItemStack.EMPTY;
        return true;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;

        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            if (storageEndpoint() == null) setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            if (storageEndpoint() == null && !hasStorageAccess()) return false;
            ledger.setStorageEndpoint(storageEndpoint());

            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) {
                    return false;
                }
                materials.add(reserved.copy());
            }

            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;

            this.usingSharedLedger = false;
            if (!startPreparedOperation(player, materials, ledger)) {
                for (ItemStack mat : materials) {
                    if (!mat.isEmpty())
                        insertIntoStorage(player, mat.copy(), false);
                }
                return false;
            }
            return true;
        }
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        if (wrapper == null) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        specs.add(new IngredientSpec(Ingredient.of(wrapper.baitItem()), 1));
        return specs;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.player = player;
        this.craftDone = false;

        if (materials.isEmpty() || wrapper == null) return false;

        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrabTrap] BlockEntity missing at {}", myPos);
            return false;
        }

        IItemHandler itemHandler = getInventory(be);
        if (itemHandler == null || itemHandler.getSlots() < TOTAL_SLOTS) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrabTrap] Cannot access item handler");
            return false;
        }

        forceChunkLoad(true);

        // Insert bait into slot 0
        ItemStack baitStack = materials.get(0).copyWithCount(1);
        ItemStack remainder = itemHandler.insertItem(BAIT_SLOT, baitStack, false);
        if (!remainder.isEmpty()) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrabTrap] Failed to insert bait: {}",
                    remainder.getHoverName().getString());
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crabtrap.error.bait_insert_failed"));
            forceChunkLoad(false);
            return false;
        }
        be.setChanged();
        placedBait = baitStack.copy();

        RSIntegrationMod.LOGGER.debug("[RSI-CrabTrap] Bait inserted, waiting for loot");
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (craftDone) return true;
        if (!CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) return false;

        IItemHandler itemHandler = getInventory(be);
        if (itemHandler == null) return false;

        // Bait consumed = slot 0 empty
        ItemStack baitSlot = itemHandler.getStackInSlot(BAIT_SLOT);
        if (!baitSlot.isEmpty()) {
            // Still waiting — bait not consumed yet
            return false;
        }

        // Check if any output slots have items
        for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
            if (!itemHandler.getStackInSlot(slot).isEmpty()) {
                return true;
            }
        }

        return false;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null) return ItemStack.EMPTY;

        IItemHandler itemHandler = getInventory(be);
        if (itemHandler == null) return ItemStack.EMPTY;

        // Collect all output items
        List<ItemStack> outputs = new ArrayList<>();
        for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
            ItemStack s = itemHandler.extractItem(slot, 64, false);
            if (!s.isEmpty()) {
                outputs.add(s);
            }
        }
        be.setChanged();
        craftDone = true;

        if (outputs.isEmpty()) return ItemStack.EMPTY;

        // Return first item as the "result", deposit rest to RS
        ItemStack primary = outputs.get(0);
        if (storageEndpoint() != null || storageEndpoint() != null) {
            for (int i = 1; i < outputs.size(); i++) {
                insertIntoStorage(player, outputs.get(i), false);
            }
        }
        return primary;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (!CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) return;

        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < TOTAL_SLOTS) return;

        // Only the exact bait still present is eligible for input refund.
        ItemStack visibleBait = handler.getStackInSlot(BAIT_SLOT);
        ItemStack bait = ItemStack.EMPTY;
        if (!visibleBait.isEmpty() && ItemStack.isSameItemSameTags(visibleBait, placedBait)) {
            bait = handler.extractItem(BAIT_SLOT,
                    Math.min(visibleBait.getCount(), placedBait.getCount()), false);
        }
        if (!bait.isEmpty() && !usingSharedLedger) refundToRSNetwork(bait);
        recordFailureRecoveredInputs(bait.isEmpty() ? List.of() : List.of(bait));
        placedBait = ItemStack.EMPTY;
        be.setChanged();
        forceChunkLoad(false);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceChunkLoad(false);
        clearMachineSlotsAndRefund();
        craftDone = false;
        placedBait = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }

    private void clearMachineSlotsAndRefund() {
        if (!myLevel.hasChunkAt(myPos)) return;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null) return;
        if (!CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) return;

        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < TOTAL_SLOTS) return;

        // Refund unconsumed bait
        ItemStack bait = handler.extractItem(BAIT_SLOT, 64, false);
        if (!bait.isEmpty() && !usingSharedLedger) refundToRSNetwork(bait);

        // Refund uncollected output
        for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
            ItemStack s = handler.extractItem(slot, 64, false);
            if (!s.isEmpty() && !usingSharedLedger) refundToRSNetwork(s);
        }
        be.setChanged();
    }

    private void refundToRSNetwork(ItemStack stack) {
        ItemStack leftover = insertIntoStorage(player, stack, false);
        if (!leftover.isEmpty() && player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    @Override
    public BlockPos getMachinePos() { return myPos; }

    private static void probeReflection() {
        if (reflectionProbed) return;
        reflectionProbed = true;
        try {
            inventoryField = CrabbersDelightReflection.crabTrapBEClass.getDeclaredField("inventory");
            inventoryField.setAccessible(true);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrabTrap] Reflection probe failed", e);
        }
    }

    private static IItemHandler getInventory(BlockEntity be) {
        probeReflection();
        if (inventoryField != null) {
            try {
                return (IItemHandler) inventoryField.get(be);
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-CrabTrap] field access failed", e); }
        }
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER)
                .resolve().orElse(null);
    }

    private void forceChunkLoad(boolean load) {
        forceMachineChunk(myLevel, myPos, load);
    }
}
