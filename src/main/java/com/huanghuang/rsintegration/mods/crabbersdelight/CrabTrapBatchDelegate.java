package com.huanghuang.rsintegration.mods.crabbersdelight;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.reflection.probes.CrabbersDelightReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Crabber's Delight Crab Traps (backed by {@link BufferedSlotMachineDelegate}). */
public final class CrabTrapBatchDelegate extends BufferedSlotMachineDelegate {
    private static final int BAIT_SLOT = 0;
    private static final int OUTPUT_START = 1;
    private static final int OUTPUT_END = 28;
    private static final int TOTAL_SLOTS = 28;

    private CrabTrapLootWrapper wrapper;
    private ItemStack placedBait = ItemStack.EMPTY;

    @Override
    protected Recipe<?> resolveRecipe(ServerLevel level, ResourceLocation recipeId) {
        Recipe<?> found = super.resolveRecipe(level, recipeId);
        return found instanceof CrabTrapLootWrapper ? found : CrabTrapRecipeResolver.resolveRecipe(level, recipeId);
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, r -> r instanceof CrabTrapLootWrapper)) return false;
        BlockEntity be = myLevel.getBlockEntity(pos);
        if (be == null || !CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) {
            RsiCore.LOGGER.warn("[RSI-CrabTrap] Not a CrabTrapBlockEntity at {}", pos);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crabtrap.error.not_crab_trap"));
            return false;
        }
        this.wrapper = (CrabTrapLootWrapper) recipe;
        this.placedBait = ItemStack.EMPTY;
        return true;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        return wrapper == null ? null : List.of(new IngredientSpec(Ingredient.of(wrapper.baitItem()), 1));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.player = player;
        this.craftDone = false;
        if (materials.isEmpty() || wrapper == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be != null && CrabbersDelightReflection.crabTrapBEClass.isInstance(be)
                ? findItemHandler(be, "inventory") : null;
        if (handler == null || handler.getSlots() < TOTAL_SLOTS) return false;

        forceMachineChunk(myLevel, myPos, true);
        ItemStack baitStack = materials.get(0).copyWithCount(1);
        ItemStack remainder = handler.insertItem(BAIT_SLOT, baitStack, false);
        if (!remainder.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.crabtrap.error.bait_insert_failed"));
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        be.setChanged();
        placedBait = baitStack.copy();
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (craftDone) return true;
        if (!CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) return false;
        IItemHandler handler = findItemHandler(be, "inventory");
        if (handler == null || !handler.getStackInSlot(BAIT_SLOT).isEmpty()) return false;
        for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
            if (!handler.getStackInSlot(slot).isEmpty()) return true;
        }
        return false;
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : findItemHandler(be, "inventory");
        if (handler == null) return ItemStack.EMPTY;
        List<ItemStack> outputs = new ArrayList<>();
        for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
            ItemStack s = handler.extractItem(slot, 64, false);
            if (!s.isEmpty()) outputs.add(s);
        }
        be.setChanged();
        craftDone = true;
        if (outputs.isEmpty()) return ItemStack.EMPTY;
        if (storageEndpoint() != null) {
            for (int i = 1; i < outputs.size(); i++) insertIntoStorage(player, outputs.get(i), false);
        }
        return outputs.get(0);
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (!CrabbersDelightReflection.crabTrapBEClass.isInstance(be)) return;
        IItemHandler handler = findItemHandler(be, "inventory");
        if (handler == null || handler.getSlots() < TOTAL_SLOTS) return;
        ItemStack bait = extractOwnedFromSlot(handler, BAIT_SLOT, placedBait);
        if (!bait.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(bait);
        recordFailureRecoveredInputs(bait.isEmpty() ? List.of() : List.of(bait));
        placedBait = ItemStack.EMPTY;
        be.setChanged();
        forceMachineChunk(myLevel, myPos, false);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        if (myLevel != null && myPos != null && myLevel.hasChunkAt(myPos)) {
            BlockEntity be = myLevel.getBlockEntity(myPos);
            IItemHandler handler = be != null && CrabbersDelightReflection.crabTrapBEClass.isInstance(be)
                    ? findItemHandler(be, "inventory") : null;
            if (handler != null && handler.getSlots() >= TOTAL_SLOTS) {
                ItemStack bait = handler.extractItem(BAIT_SLOT, 64, false);
                if (!bait.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(bait);
                for (int slot = OUTPUT_START; slot < OUTPUT_END; slot++) {
                    ItemStack s = handler.extractItem(slot, 64, false);
                    if (!s.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(s);
                }
                be.setChanged();
            }
        }
        craftDone = false;
        placedBait = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }
}
