package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

/** 一次提交共用一份钱包快照。预留只修改快照，提交时才写回。 */
public final class QuestWallet {
    record Part(int slot, ItemStack stack) {}

    private static Function<ServerPlayer, QuestWallet> opener = player -> null;
    private final SimpleContainer inventory;
    private final Predicate<ItemStack> isCoin;
    private final BooleanSupplier save;

    public QuestWallet(SimpleContainer inventory, Predicate<ItemStack> isCoin, BooleanSupplier save) {
        this.inventory = inventory;
        this.isCoin = isCoin;
        this.save = save;
    }

    public static void register(Function<ServerPlayer, QuestWallet> provider) {
        opener = provider;
    }

    static QuestWallet open(ServerPlayer player) {
        return MaterialSourceSelection.current().inventory() ? opener.apply(player) : null;
    }

    static Map<StackKey, Long> mergeAvailable(ServerPlayer player, Map<StackKey, Long> available) {
        QuestWallet wallet = open(player);
        if (wallet == null) return available;
        Map<StackKey, Long> merged = new HashMap<>(available);
        for (int i = 0; i < wallet.inventory.getContainerSize(); i++) {
            ItemStack stack = wallet.inventory.getItem(i);
            if (!stack.isEmpty() && wallet.isCoin.test(stack)) {
                merged.merge(StackKey.of(stack, true), (long) stack.getCount(), MaterialSources::saturatedAdd);
            }
        }
        return merged;
    }

    List<Part> reserve(Ingredient ingredient, int remaining) {
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < inventory.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !isCoin.test(stack) || !ingredient.test(stack)) continue;
            ItemStack taken = stack.split(remaining);
            parts.add(new Part(i, taken));
            remaining -= taken.getCount();
        }
        return parts;
    }

    void restore(List<Part> parts) {
        for (Part part : parts) {
            ItemStack stack = inventory.getItem(part.slot());
            if (stack.isEmpty()) inventory.setItem(part.slot(), part.stack().copy());
            else stack.grow(part.stack().getCount());
        }
    }

    boolean commit() {
        return save.getAsBoolean();
    }
}
