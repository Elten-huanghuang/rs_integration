package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;

/** 高速搬盘中的一次转移。源端回收失败的实物交给持久恢复队列。 */
public final class DiskManipulatorMove {
    private DiskManipulatorMove() {}

    public static int item(MinecraftServer server, UUID owner, IStorageDisk<ItemStack> disk, INetwork network,
                           ItemStack source, int amount, int compare, boolean toDisk) {
        if (owner == null) return 0;
        BiFunction<Integer, Action, ItemStack> extract = toDisk
                ? (count, action) -> network.extractItem(source.copy(), count, compare, action)
                : (count, action) -> disk.extract(source.copy(), count, compare, action);
        return move(amount, extract,
                (stack, action) -> toDisk ? disk.insert(stack, stack.getCount(), action)
                        : network.insertItem(stack, stack.getCount(), action),
                stack -> toDisk ? network.insertItem(stack, stack.getCount(), Action.PERFORM)
                        : disk.insert(stack, stack.getCount(), Action.PERFORM),
                ItemStack::copy, ItemStack::getCount, ItemStack::isSameItemSameTags,
                stack -> CraftItemRecovery.get(server).retain(owner, stack),
                stack -> MaterialTransferAuditLedger.get(server).recordUnknownStack(
                        UUID.randomUUID(), owner, stack, "disk_manipulator_item_insert_unknown"));
    }

    public static int fluid(MinecraftServer server, UUID owner, IStorageDisk<FluidStack> disk, INetwork network,
                            FluidStack source, int amount, int compare, boolean toDisk) {
        if (owner == null) return 0;
        BiFunction<Integer, Action, FluidStack> extract = toDisk
                ? (count, action) -> network.extractFluid(source.copy(), count, compare, action)
                : (count, action) -> disk.extract(source.copy(), count, compare, action);
        return move(amount, extract,
                (stack, action) -> toDisk ? disk.insert(stack, stack.getAmount(), action)
                        : network.insertFluid(stack, stack.getAmount(), action),
                stack -> toDisk ? network.insertFluid(stack, stack.getAmount(), Action.PERFORM)
                        : disk.insert(stack, stack.getAmount(), Action.PERFORM),
                FluidStack::copy, FluidStack::getAmount, FluidStack::isFluidEqual,
                stack -> FluidRecoveryStore.get(server).retain(owner, stack),
                stack -> MaterialTransferAuditLedger.get(server).recordUnknownFluid(
                        UUID.randomUUID(), owner, stack, stack.getAmount(),
                        "disk_manipulator_fluid_insert_unknown", System.currentTimeMillis()));
    }

    private static <T> int move(int request, BiFunction<Integer, Action, T> extract,
                                BiFunction<T, Action, T> insert, UnaryOperator<T> returnToSource,
                                UnaryOperator<T> copy, ToIntFunction<T> amount, BiPredicate<T, T> sameIdentity,
                                Consumer<T> recover, Consumer<T> audit) {
        T preview = extract.apply(request, Action.SIMULATE);
        if (preview == null || amount.applyAsInt(preview) <= 0 || amount.applyAsInt(preview) > request) return 0;
        T previewRemainder = insert.apply(copy.apply(preview), Action.SIMULATE);
        if (!validRemainder(preview, previewRemainder, amount, sameIdentity)) return 0;
        int allowed = amount.applyAsInt(preview) - amount.applyAsInt(previewRemainder);
        if (allowed <= 0) return 0;

        T extracted = extract.apply(allowed, Action.PERFORM);
        if (extracted == null || amount.applyAsInt(extracted) <= 0) return 0;
        T remainder = write(extracted, stack -> insert.apply(stack, Action.PERFORM),
                copy, amount, sameIdentity, audit);
        if (remainder == null) return 0;
        if (amount.applyAsInt(remainder) > 0) {
            T unreturned = write(remainder, stack -> InternalStorageWrite.run(() -> returnToSource.apply(stack)),
                    copy, amount, sameIdentity, audit);
            if (unreturned != null && amount.applyAsInt(unreturned) > 0) recover.accept(unreturned);
        }
        return amount.applyAsInt(extracted) - amount.applyAsInt(remainder);
    }

    private static <T> T write(T input, UnaryOperator<T> write, UnaryOperator<T> copy, ToIntFunction<T> amount,
                               BiPredicate<T, T> sameIdentity, Consumer<T> audit) {
        try {
            T result = write.apply(copy.apply(input));
            if (validRemainder(input, result, amount, sameIdentity)) return result;
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.error("[RSI-Disk] 搬运写入失败", failure);
        }
        audit.accept(input);
        RsiCore.LOGGER.error("[RSI-Disk] 搬运写入结果不明，已登记对账");
        return null;
    }

    private static <T> boolean validRemainder(T input, T remainder, ToIntFunction<T> amount,
                                              BiPredicate<T, T> sameIdentity) {
        if (remainder == null) return false;
        int left = amount.applyAsInt(remainder);
        return left == 0 || left > 0 && left <= amount.applyAsInt(input) && sameIdentity.test(input, remainder);
    }
}
