package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Package-private collaborator owning the entire held-item lifecycle for {@link DeployerBatchDelegate}:
 * <ul>
 *     <li>Pre-installed {@code keepHeldItem} catalyst reuse vs. safe swap &amp; restoration of the
 *         Deployer's original held item;</li>
 *     <li>1-durability tool queue management and Resonance Disk slot borrowing/return;</li>
 *     <li>Complete draining of {@code DeployerBlockEntity.overflowItems} and non-mainhand
 *         {@code DeployerFakePlayer} inventory slots;</li>
 *     <li>Offline-safe fallback recovery via {@link CreatePhysicalRecovery} (never silently drops
 *         items when {@code player == null} and never drops cross-dimension to Overworld spawn).</li>
 * </ul>
 */
final class DeployerHeldItemSession {
    private boolean keepHeldItem;
    private boolean durabilityHeld;
    private boolean reusingInstalledCatalyst;
    private boolean needsHeldItem = true;

    private ItemStack initialHeld = ItemStack.EMPTY;
    private ItemStack placedHeldItem = ItemStack.EMPTY;
    private ItemStack replacedHeldItem = ItemStack.EMPTY;
    private final List<ItemStack> reusableTools = new ArrayList<>();
    private boolean toolStockInitialized;
    private boolean heldInstalledByUs;

    @Nullable
    private ResonanceStorageView resonanceToolView;
    private int resonanceToolSlot = -1;
    @Nullable
    private CraftStorageEndpoint heldReturnEndpoint;

    void configure(
            boolean keepHeldItem,
            boolean durabilityHeld,
            ItemStack currentHeld,
            Ingredient heldIngredient) {
        this.keepHeldItem = keepHeldItem;
        this.durabilityHeld = durabilityHeld;
        this.initialHeld = currentHeld == null ? ItemStack.EMPTY : currentHeld.copy();
        if (keepHeldItem && !this.initialHeld.isEmpty() && heldIngredient.test(this.initialHeld)) {
            this.reusingInstalledCatalyst = true;
            this.needsHeldItem = false;
        } else {
            this.reusingInstalledCatalyst = false;
            this.needsHeldItem = true;
        }
    }

    void reset() {
        keepHeldItem = false;
        durabilityHeld = false;
        reusingInstalledCatalyst = false;
        needsHeldItem = true;
        initialHeld = ItemStack.EMPTY;
        placedHeldItem = ItemStack.EMPTY;
        replacedHeldItem = ItemStack.EMPTY;
        reusableTools.clear();
        toolStockInitialized = false;
        heldInstalledByUs = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        heldReturnEndpoint = null;
    }

    boolean isKeepHeldItem() {
        return keepHeldItem;
    }

    boolean isDurabilityHeld() {
        return durabilityHeld;
    }

    boolean isReusingInstalledCatalyst() {
        return reusingInstalledCatalyst;
    }

    boolean needsHeldItem() {
        return needsHeldItem;
    }

    boolean isToolStockInitialized() {
        return toolStockInitialized;
    }

    boolean isHeldInstalledByUs() {
        return heldInstalledByUs;
    }

    ItemStack initialHeld() {
        return initialHeld;
    }

    ItemStack placedHeldItem() {
        return placedHeldItem;
    }

    boolean hasReplacedHeldItem() {
        return !replacedHeldItem.isEmpty();
    }

    void setHeldReturnEndpoint(@Nullable CraftStorageEndpoint endpoint) {
        this.heldReturnEndpoint = endpoint;
    }

    @Nullable
    CraftStorageEndpoint effectiveReturnEndpoint(@Nullable CraftStorageEndpoint fallback) {
        return heldReturnEndpoint != null ? heldReturnEndpoint : fallback;
    }

    // -------------------------------------------------------------------------
    // Installing / rolling back held item on the Deployer
    // -------------------------------------------------------------------------

    record InstallOutcome(boolean ok, boolean consumedHeldSlot, ItemStack activeHeld) {
        static InstallOutcome fail() {
            return new InstallOutcome(false, false, ItemStack.EMPTY);
        }
    }

    InstallOutcome installHeldForCraft(
            DeployerBlockEntity deployer,
            DeployerItemHandler handler,
            CreateDeployerSupport.RecipeInputs recipeInputs,
            List<ItemStack> materials,
            @Nullable ExtractionLedger sharedLedger,
            @Nullable CraftStorageEndpoint endpoint) {
        if (reusingInstalledCatalyst) {
            ItemStack heldToVerify;
            boolean consumedHeldSlot = false;
            if (!placedHeldItem.isEmpty()) {
                if (!CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) {
                    return InstallOutcome.fail();
                }
                heldToVerify = placedHeldItem;
                consumedHeldSlot = materials.size() > 1;
            } else {
                ItemStack current = handler.getHeld();
                if (current.isEmpty() || !recipeInputs.held().test(current)) {
                    return InstallOutcome.fail();
                }
                heldToVerify = current;
            }
            if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldToVerify)) {
                return InstallOutcome.fail();
            }
            return new InstallOutcome(true, consumedHeldSlot, heldToVerify.copy());
        }

        if (materials.size() < 2) return InstallOutcome.fail();
        ItemStack heldMaterial = materials.get(1);
        if (heldMaterial == null || heldMaterial.isEmpty()) return InstallOutcome.fail();

        ItemStack heldToVerify;
        if (durabilityHeld) {
            ItemStack activeTool = acquireNextDurabilityTool(heldMaterial);
            if (activeTool.isEmpty() || CreateDeployToolSemantics.remainingDurability(activeTool) <= 0) {
                return InstallOutcome.fail();
            }
            if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, activeTool) || !handler.getHeld().isEmpty()) {
                putToolBackInFront(activeTool);
                return InstallOutcome.fail();
            }
            handler.set(activeTool.copy());
            placedHeldItem = activeTool.copy();
            heldInstalledByUs = true;
            heldReturnEndpoint = endpoint;
            heldToVerify = activeTool;
        } else if (keepHeldItem) {
            if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldMaterial)) return InstallOutcome.fail();
            ItemStack current = handler.getHeld();
            if (!CreateDeployerSupport.sameStack(current, initialHeld)) return InstallOutcome.fail();
            replacedHeldItem = current.copy();
            handler.set(heldMaterial.copyWithCount(1));
            placedHeldItem = heldMaterial.copyWithCount(1);
            heldInstalledByUs = true;
            heldReturnEndpoint = endpoint;
            heldToVerify = placedHeldItem;
        } else {
            if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldMaterial) || !handler.getHeld().isEmpty()) {
                return InstallOutcome.fail();
            }
            handler.set(heldMaterial.copyWithCount(1));
            placedHeldItem = heldMaterial.copyWithCount(1);
            heldInstalledByUs = true;
            heldToVerify = placedHeldItem;
        }

        if (durabilityHeld && sharedLedger != null && resonanceToolView == null) {
            bindResonanceTarget(sharedLedger, recipeInputs.held(), List.of(heldToVerify));
        }
        return new InstallOutcome(true, true, heldToVerify.copy());
    }

    /**
     * Atomically undoes {@link #installHeldForCraft} when native recipe verification fails before
     * placing the base item on the Depot (zero material deducted, original held item restored).
     */
    void rollbackFreshInstall(DeployerItemHandler handler, boolean wasPreviouslyInitialized) {
        if (!heldInstalledByUs) return;
        ItemStack inHand = handler.getHeld().copy();
        if (durabilityHeld) {
            handler.set(ItemStack.EMPTY);
            if (wasPreviouslyInitialized) {
                putToolBackInFront(inHand.isEmpty() ? placedHeldItem.copy() : inHand);
            } else {
                reusableTools.clear();
                toolStockInitialized = false;
            }
        } else if (keepHeldItem) {
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
        } else {
            handler.set(ItemStack.EMPTY);
        }
        placedHeldItem = ItemStack.EMPTY;
        heldInstalledByUs = false;
    }

    // -------------------------------------------------------------------------
    // Post-cycle collection & overflow / fake-player draining
    // -------------------------------------------------------------------------

    void harvestCompletedMainHand(
            @Nullable DeployerItemHandler handler,
            boolean plannedDurabilityReturn,
            List<ItemStack> collected) {
        if (handler == null || !heldInstalledByUs) return;
        if (durabilityHeld) {
            ItemStack remainingTool = handler.getHeld().copy();
            handler.set(ItemStack.EMPTY);
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
            if (!remainingTool.isEmpty()) {
                reusableTools.add(0, remainingTool);
            }
            if (plannedDurabilityReturn) {
                collected.addAll(reusableTools);
                reusableTools.clear();
                toolStockInitialized = false;
            }
        } else if (!keepHeldItem) {
            // Normal consumable: main hand may hold getCraftingRemainingItem() (empty bucket / bottle).
            ItemStack remainder = handler.getHeld().copy();
            if (!remainder.isEmpty()) {
                collected.add(remainder);
            }
            handler.set(ItemStack.EMPTY);
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
        }
        // keepHeldItem remains in hand for transferReusableMaterialsTo / releaseReusableMaterials.
    }

    void collectPhysicalHeldForRecovery(@Nullable DeployerItemHandler handler, List<ItemStack> target) {
        if (handler != null && heldInstalledByUs && (!placedHeldItem.isEmpty() || durabilityHeld || !keepHeldItem)) {
            ItemStack inHand = handler.getHeld().copy();
            if (!inHand.isEmpty()) {
                target.add(inHand);
            }
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
        }
        for (ItemStack unusedTool : reusableTools) {
            if (!unusedTool.isEmpty()) target.add(unusedTool.copy());
        }
        reusableTools.clear();
        toolStockInitialized = false;
    }

    /**
     * Drains EVERY item in {@code DeployerBlockEntity.overflowItems} (handler slots {@code 0..slots-2})
     * and non-mainhand {@code DeployerFakePlayer} inventory slots so container remainders never
     * deadlock the next cycle.
     */
    static void drainOverflowAndFakePlayerExtras(
            @Nullable DeployerBlockEntity deployer, List<ItemStack> target) {
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler != null) {
            int guard = 0;
            while (handler.getSlots() > 1 && guard++ < 128) {
                ItemStack overflow = handler.extractItem(0, 64, false);
                if (overflow.isEmpty()) break;
                target.add(overflow.copy());
            }
        }
        DeployerFakePlayer fakePlayer = deployer == null ? null : deployer.getPlayer();
        if (fakePlayer != null && fakePlayer.getInventory() != null) {
            var inv = fakePlayer.getInventory();
            int selected = inv.selected;
            for (int i = 0; i < inv.items.size(); i++) {
                if (i == selected) continue;
                ItemStack extra = inv.items.get(i);
                if (!extra.isEmpty()) {
                    target.add(extra.copy());
                    inv.items.set(i, ItemStack.EMPTY);
                }
            }
            for (int i = 0; i < inv.offhand.size(); i++) {
                ItemStack extra = inv.offhand.get(i);
                if (!extra.isEmpty()) {
                    target.add(extra.copy());
                    inv.offhand.set(i, ItemStack.EMPTY);
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Reusable stock, transfer & Resonance return
    // -------------------------------------------------------------------------

    boolean acceptReusableStock(
            int inputSlot,
            List<ItemStack> stock,
            ExtractionLedger sourceLedger,
            @Nullable CreateDeployerSupport.RecipeInputs recipeInputs) {
        if (inputSlot != 1 || !durabilityHeld || toolStockInitialized || !reusableTools.isEmpty()) {
            return false;
        }
        for (ItemStack tool : stock) {
            if (tool != null && !tool.isEmpty()) {
                reusableTools.add(tool.copy());
            }
        }
        toolStockInitialized = true;
        heldReturnEndpoint = sourceLedger.storageEndpoint();
        if (recipeInputs != null) {
            bindResonanceTarget(sourceLedger, recipeInputs.held(), stock);
        }
        return true;
    }

    List<ItemStack> collectReusableMaterials(@Nullable DeployerItemHandler handler) {
        if (durabilityHeld) {
            List<ItemStack> out = new ArrayList<>();
            if (handler != null && heldInstalledByUs && !placedHeldItem.isEmpty()) {
                ItemStack inHand = handler.getHeld().copy();
                handler.set(ItemStack.EMPTY);
                if (!inHand.isEmpty()) out.add(inHand);
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
            }
            for (ItemStack tool : reusableTools) {
                if (!tool.isEmpty()) out.add(tool.copy());
            }
            reusableTools.clear();
            toolStockInitialized = false;
            return List.copyOf(out);
        }

        if (keepHeldItem && heldInstalledByUs && !placedHeldItem.isEmpty()) {
            if (handler == null || !CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) {
                return List.of();
            }
            ItemStack extracted = placedHeldItem.copy();
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
            return List.of(extracted);
        }
        return List.of();
    }

    boolean transferDurabilityTo(DeployerHeldItemSession next) {
        if (!toolStockInitialized && !heldInstalledByUs) return true;
        if (!next.durabilityHeld || next.toolStockInitialized || !next.reusableTools.isEmpty()) {
            return false;
        }
        next.reusableTools.addAll(reusableTools);
        next.toolStockInitialized = true;
        next.resonanceToolView = resonanceToolView;
        next.resonanceToolSlot = resonanceToolSlot;
        next.heldReturnEndpoint = heldReturnEndpoint;
        reusableTools.clear();
        toolStockInitialized = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        heldReturnEndpoint = null;
        return true;
    }

    boolean transferCatalystTo(DeployerHeldItemSession next, @Nullable DeployerItemHandler handler) {
        if (!keepHeldItem || placedHeldItem.isEmpty()) return true;
        if (!next.keepHeldItem || next.needsHeldItem || !next.placedHeldItem.isEmpty()) {
            return false;
        }
        if (handler == null || !CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) {
            return false;
        }
        next.placedHeldItem = placedHeldItem;
        next.replacedHeldItem = replacedHeldItem;
        next.heldInstalledByUs = heldInstalledByUs;
        next.heldReturnEndpoint = heldReturnEndpoint;
        placedHeldItem = ItemStack.EMPTY;
        replacedHeldItem = ItemStack.EMPTY;
        heldInstalledByUs = false;
        heldReturnEndpoint = null;
        return true;
    }

    void releaseReusableMaterials(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint fallbackEndpoint,
            @Nullable ServerLevel dropLevel,
            @Nullable BlockPos dropPos,
            @Nullable DeployerItemHandler handler) {
        CraftStorageEndpoint endpoint = effectiveReturnEndpoint(fallbackEndpoint);
        ServerPlayer online = CreatePhysicalRecovery.resolveOnlinePlayer(player, server, ownerPlayerId);
        if (durabilityHeld) {
            boolean resonanceAvailable = resonanceToolView != null && resonanceToolSlot >= 0;
            for (ItemStack stored : collectReusableMaterials(handler)) {
                ItemStack leftover = stored.copy();
                if (resonanceAvailable) {
                    leftover = resonanceToolView.insertView(resonanceToolSlot, leftover, leftover.getCount(), false);
                    if (online != null) {
                        resonanceToolView.markDirty(online);
                    }
                    resonanceAvailable = false;
                }
                if (!leftover.isEmpty()) {
                    CreatePhysicalRecovery.returnPhysicalItemSafely(
                            online, server, ownerPlayerId, endpoint, dropLevel, dropPos, leftover);
                }
            }
            resonanceToolView = null;
            resonanceToolSlot = -1;
            heldReturnEndpoint = null;
            return;
        }

        for (ItemStack catalyst : collectReusableMaterials(handler)) {
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    online, server, ownerPlayerId, endpoint, dropLevel, dropPos, catalyst);
        }
        if (placedHeldItem.isEmpty()) {
            heldReturnEndpoint = null;
        }
    }

    void restoreOrReturnReplacedHeld(
            @Nullable DeployerItemHandler handler,
            boolean structureValid,
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint fallbackEndpoint,
            @Nullable ServerLevel dropLevel,
            @Nullable BlockPos dropPos) {
        if (replacedHeldItem.isEmpty()) return;
        if (structureValid && handler != null && (handler.getHeld().isEmpty()
                || CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem))) {
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
            return;
        }
        returnReplacedHeldItemFallback(player, server, ownerPlayerId, fallbackEndpoint, dropLevel, dropPos);
    }

    void returnReplacedHeldItemFallback(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint fallbackEndpoint,
            @Nullable ServerLevel dropLevel,
            @Nullable BlockPos dropPos) {
        if (replacedHeldItem.isEmpty()) return;
        ItemStack toReturn = replacedHeldItem.copy();
        replacedHeldItem = ItemStack.EMPTY;
        CraftStorageEndpoint endpoint = effectiveReturnEndpoint(fallbackEndpoint);
        // Strictly use CreatePhysicalRecovery: tries offline-safe storage insertion first, then
        // online player inventory, then loaded original machine pos — NEVER drops cross-dimension to Overworld spawn!
        CreatePhysicalRecovery.returnPhysicalItemSafely(
                player, server, ownerPlayerId, endpoint, dropLevel, dropPos, toReturn);
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private ItemStack acquireNextDurabilityTool(ItemStack fallbackMaterial) {
        if (toolStockInitialized) {
            for (int i = 0; i < reusableTools.size(); i++) {
                ItemStack candidate = reusableTools.get(i);
                if (!candidate.isEmpty() && CreateDeployToolSemantics.remainingDurability(candidate) > 0) {
                    ItemStack one = candidate.split(1);
                    if (candidate.isEmpty()) reusableTools.remove(i);
                    return one;
                }
            }
            return ItemStack.EMPTY;
        }
        toolStockInitialized = true;
        ItemStack copy = fallbackMaterial.copy();
        ItemStack one = copy.split(1);
        if (!copy.isEmpty()) reusableTools.add(copy);
        return one;
    }

    private void putToolBackInFront(ItemStack tool) {
        if (tool != null && !tool.isEmpty()) {
            reusableTools.add(0, tool);
        }
    }

    private void bindResonanceTarget(
            ExtractionLedger sourceLedger, Ingredient ingredient, List<ItemStack> candidates) {
        for (ItemStack tool : candidates) {
            if (tool == null || tool.isEmpty()) continue;
            var target = sourceLedger.resonanceReturnTarget(tool, ingredient);
            if (target != null) {
                resonanceToolView = target.view();
                resonanceToolSlot = target.slot();
                return;
            }
        }
    }

    static ItemStack readFakePlayerMainHand(@Nullable DeployerBlockEntity deployer) {
        DeployerFakePlayer fakePlayer = deployer == null ? null : deployer.getPlayer();
        return fakePlayer == null ? ItemStack.EMPTY : fakePlayer.getMainHandItem().copy();
    }
}
