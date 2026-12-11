package com.huanghuang.rsintegration.mixin.sophisticatedbackpacks;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.StorageBackpackUtils;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.p3pp3rf1y.sophisticatedbackpacks.upgrades.refill.RefillUpgradeItem;
import net.p3pp3rf1y.sophisticatedbackpacks.upgrades.refill.RefillUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.FilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.UpgradeWrapperBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

@Mixin(value = RefillUpgradeWrapper.class)
public abstract class RefillUpgradeWrapperMixin
        extends UpgradeWrapperBase<RefillUpgradeWrapper, RefillUpgradeItem> {

    @Unique
    private StorageReference rsi$storageReference;

    @Unique
    private static volatile boolean rsi$bcChecked;
    @Unique
    private static volatile boolean rsi$bcLoaded;
    @Unique
    private static volatile Method rsi$isTwoHandedMethod;
    @Unique
    private static volatile boolean rsi$tsReflectionFailed;

    protected RefillUpgradeWrapperMixin(IStorageWrapper storageWrapper, ItemStack upgrade,
                                        Consumer<ItemStack> upgradeSaveHandler) {
        super(storageWrapper, upgrade, upgradeSaveHandler);
    }

    @Shadow(remap = false)
    public abstract FilterLogic getFilterLogic();

    @Shadow(remap = false)
    public abstract Map<Integer, RefillUpgradeWrapper.TargetSlot> getTargetSlots();

    @Inject(method = "<init>", at = @At(value = "RETURN"), remap = false)
    private void onInit(IStorageWrapper storageWrapper, ItemStack upgrade,
                        Consumer<ItemStack> upgradeSaveHandler, CallbackInfo ci) {
        CompoundTag tag = upgrade.getTag();
        this.rsi$storageReference = StorageBackpackUtils.readReference(tag);
    }

    @Inject(method = "refillItemFor", at = @At(value = "HEAD"), remap = false, cancellable = true)
    private void onRefillItemFor(Entity entity, CallbackInfo ci) {
        if (this.rsi$storageReference == null) {
            if (entity instanceof Player player && rsi$checkTwoHanded(player)) {
                ci.cancel();
            }
            return;
        }
        if (!(entity instanceof Player player)) return;

        player.getCapability(ForgeCapabilities.ITEM_HANDLER, null).ifPresent(playerInv -> {
            rsi$rsRefill(player, playerInv);
        });
        ci.cancel();
    }

    @Unique
    private static volatile Field rsi$tsMcgField;
    @Unique
    private static volatile Field rsi$tsFillerField;
    @Unique
    private static volatile Method rsi$mcgMethod;
    @Unique
    private static volatile Method rsi$fillerMethod;

    @Unique
    private void rsi$rsRefill(Player player, IItemHandler playerInv) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        FilterLogic filter = getFilterLogic();
        IItemHandler filterHandler = filter.getFilterHandler();
        if (filterHandler == null) return;

        rsi$initTargetSlotReflection();
        if (rsi$tsReflectionFailed) return;

        // 先统计真正缺货的过滤槽，全部满足时零存储访问、零快照。
        Map<Integer, RefillUpgradeWrapper.TargetSlot> targetSlots = getTargetSlots();
        ItemStack carried = player.containerMenu.getCarried();
        List<ItemStack> missingStacks = null;
        List<RefillUpgradeWrapper.TargetSlot> missingTargets = null;
        int[] missingCounts = null;
        int missingCountSize = 0;
        Set<Item> neededItems = null;

        int slots = filterHandler.getSlots();
        for (int filterSlot = 0; filterSlot < slots; filterSlot++) {
            ItemStack filterStack = filterHandler.getStackInSlot(filterSlot);
            if (filterStack.isEmpty()) continue;

            RefillUpgradeWrapper.TargetSlot targetSlot = targetSlots.getOrDefault(
                    filterSlot, RefillUpgradeWrapper.TargetSlot.ANY);

            int missing;
            try {
                Object mcg = rsi$tsMcgField.get(targetSlot);
                missing = (int) rsi$mcgMethod.invoke(mcg, player, playerInv, filterStack);
            } catch (Exception e) {
                continue;
            }

            if (!carried.isEmpty() && ItemHandlerHelper.canItemStacksStack(carried, filterStack)) {
                missing -= Math.min(missing, carried.getCount());
            }
            if (missing <= 0) continue;

            if (missingStacks == null) {
                missingStacks = new ArrayList<>(4);
                missingTargets = new ArrayList<>(4);
                missingCounts = new int[slots];
                neededItems = new HashSet<>(4);
            }
            missingStacks.add(filterStack);
            missingTargets.add(targetSlot);
            missingCounts[missingCountSize++] = missing;
            neededItems.add(filterStack.getItem());
        }
        if (missingCountSize == 0) return;

        StorageSession session = StorageBackpackUtils.resolve(serverPlayer, this.rsi$storageReference);
        if (session == null) return;
        StorageSnapshotResult snapshotResult = session.snapshotItems(serverPlayer, neededItems);
        if (!snapshotResult.successful()) return;
        var snapshot = snapshotResult.snapshot().orElseThrow();

        for (int i = 0; i < missingCountSize; i++) {
            ItemStack filterStack = missingStacks.get(i);
            RefillUpgradeWrapper.TargetSlot targetSlot = missingTargets.get(i);
            int missing = missingCounts[i];

            for (StoredItem storedItem : snapshot.itemsOfType(filterStack.getItem())) {
                ItemStack rsStack = storedItem.stack();
                if (rsStack.isEmpty()) continue;
                if (!ItemHandlerHelper.canItemStacksStack(rsStack, filterStack)) continue;
                if (!filter.matchesFilter(rsStack)) continue;

                int toExtract = Math.min(missing, rsStack.getMaxStackSize());
                StorageOperationResult extraction = StorageBackpackUtils.extractExact(
                        session, serverPlayer, rsStack, toExtract, false);
                if (extraction == null || extraction.status() == StorageOperationStatus.FAILED
                        || extraction.status() == StorageOperationStatus.INVALID_RESPONSE
                        || extraction.extractedStacks().isEmpty()) continue;
                ItemStack extracted = extraction.extractedStacks().get(0);

                ItemStack toFill = extracted.copy();
                ItemStack remainder;
                try {
                    Object filler = rsi$tsFillerField.get(targetSlot);
                    remainder = (ItemStack) rsi$fillerMethod.invoke(filler, player, playerInv, toFill);
                } catch (Exception e) {
                    // 补货可能已消耗一部分，只返还当前剩余量。
                    StorageBackpackUtils.returnExtracted(session, serverPlayer, toFill);
                    continue;
                }

                int filled = toFill.getCount() - remainder.getCount();
                missing -= filled;

                StorageBackpackUtils.returnExtracted(session, serverPlayer, remainder);
                if (missing <= 0) break;
            }
        }
    }

    @Unique
    private static void rsi$initTargetSlotReflection() {
        if (rsi$tsMcgField != null) return;
        try {
            Class<?> tsClass = RefillUpgradeWrapper.TargetSlot.class;
            rsi$tsMcgField = tsClass.getDeclaredField("missingCountGetter");
            rsi$tsMcgField.setAccessible(true);
            rsi$tsFillerField = tsClass.getDeclaredField("filler");
            rsi$tsFillerField.setAccessible(true);

            rsi$mcgMethod = rsi$tsMcgField.getType().getMethod(
                    "getMissingCount", Player.class, IItemHandler.class, ItemStack.class);
            rsi$fillerMethod = rsi$tsFillerField.getType().getMethod(
                    "fill", Player.class, IItemHandler.class, ItemStack.class);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-SB] TargetSlot reflection unavailable — RS refill disabled", e);
            rsi$tsReflectionFailed = true;
        }
    }

    @Unique
    private static boolean rsi$checkTwoHanded(Player player) {
        if (!rsi$bcChecked) {
            rsi$bcChecked = true;
            try {
                Class<?> cls = Class.forName("net.bettercombat.logic.PlayerAttackHelper");
                rsi$isTwoHandedMethod = cls.getMethod("isTwoHandedWielding", Player.class);
                rsi$bcLoaded = true;
            } catch (Exception e) {
                rsi$bcLoaded = false;
            }
        }
        if (!rsi$bcLoaded) return false;
        try {
            return (boolean) rsi$isTwoHandedMethod.invoke(null, player);
        } catch (Exception e) {
            return false;
        }
    }
}
