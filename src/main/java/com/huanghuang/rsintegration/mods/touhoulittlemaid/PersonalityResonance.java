package com.huanghuang.rsintegration.mods.touhoulittlemaid;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageMenu;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.RecordItem;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** 只扩展性格模组本来就会检查的普通背包，不改变饰品栏和手持判定。 */
public final class PersonalityResonance {
    private static final ResourceLocation DEVICE = ResourceLocation.parse(
            "touhou_little_maid_personality:monster_battle_device");
    private static final ResourceLocation BOW = ResourceLocation.parse(
            "touhou_little_maid_personality:ripple_bow");

    private PersonalityResonance() {}

    @Nullable
    public static Device findDevice(ServerPlayer player) {
        for (var disk : ResonanceInventoryBridge.getViews(player)) {
            for (var stored : disk.storedStacks()) {
                var stack = stored.stack();
                if (stack.getCount() != 1 || !DEVICE.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()))) continue;
                var free = Reflect.methodHandle(stack.getItem().getClass(), "hasFreeSlot", ItemStack.class);
                if (Boolean.TRUE.equals(Reflect.callWithArgs(free, null, stack))) {
                    return new Device(player, disk, stored.slot(), stack);
                }
            }
        }
        return null;
    }

    public record Device(ServerPlayer player, ResonanceStorageView disk, int slot, ItemStack template) {
        /** 原模组收纳成功后会立即移除女仆，必须先取得战斗仪实物，不能让它写入查询副本。 */
        public boolean store(Predicate<ItemStack> storeMaid) {
            var device = disk.extractExactView(slot, template, 1, false);
            if (device.isEmpty()) return false;
            try {
                return storeMaid.test(device);
            } finally {
                var remainder = disk.insertView(slot, device, 1, false);
                if (!remainder.isEmpty()) player.getInventory().placeItemBackInInventory(device);
                disk.markDirty(player);
            }
        }
    }

    public static void visitBows(ServerPlayer player, Consumer<ItemStack> visit) {
        if (player.containerMenu instanceof ResonanceStorageMenu) return;
        for (var disk : ResonanceInventoryBridge.getViews(player)) {
            for (var stored : disk.storedStacks()) {
                var before = stored.stack();
                if (before.getCount() != 1 || !BOW.equals(BuiltInRegistries.ITEM.getKey(before.getItem()))) continue;
                var after = before.copy();
                visit.accept(after);
                if (ItemStack.matches(before, after)) continue;
                var result = disk.reconcileSlotView(stored.slot(), before, after);
                if (result == ResonanceStorageView.SlotMutationResult.SUCCESS) {
                    disk.markDirty(player);
                } else {
                    RsiCore.LOGGER.warn("[RSI-Passive] 涟漪之弓见证记录写回失败，槽位 {}：{}", stored.slot(), result);
                }
            }
        }
    }

    public static List<ItemStack> records(ServerPlayer player) {
        List<ItemStack> records = new ArrayList<>();
        for (var disk : ResonanceInventoryBridge.getViews(player)) {
            for (var stored : disk.storedStacks()) {
                if (stored.stack().getItem() instanceof RecordItem) records.add(stored.stack());
            }
        }
        return records;
    }
}
