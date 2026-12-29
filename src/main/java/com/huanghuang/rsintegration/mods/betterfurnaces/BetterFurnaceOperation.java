package com.huanghuang.rsintegration.mods.betterfurnaces;

import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 单炉独占一批。原生熔炼负责倍率、耐久、经验和燃料，任务只接收这批新生成的实物。 */
public final class BetterFurnaceOperation {
    private final Container inventory;
    private final AbstractCookingRecipe recipe;
    private final ItemStack input;
    private final ItemStack result;
    private final TaskOutputReception.Writer writer;
    private final int[] owned;
    private final List<ItemStack> recovered = new ArrayList<>();
    private int remaining;
    private boolean failed;

    BetterFurnaceOperation(Container inventory, AbstractCookingRecipe recipe, ItemStack input,
                           ItemStack result, TaskOutputReception.Writer writer) {
        this.inventory = inventory;
        this.recipe = recipe;
        this.input = input;
        this.result = result;
        this.writer = writer;
        owned = new int[inventory.getContainerSize()];
    }

    void place(InputBufferPlan plan) {
        for (var slot : plan.inputs()) {
            owned[slot.slot()] = slot.stack().getCount();
            remaining += slot.stack().getCount();
            inventory.setItem(slot.slot(), slot.stack().copy());
        }
    }

    public void modeChanged(int mode) {
        if (remaining > 0 && !BetterFurnaceBinding.supports(mode, recipe.getType())) {
            failed = true;
            recover();
        }
    }

    public boolean beforeSmelt(@Nullable AbstractCookingRecipe actual, int from, int to) {
        if (failed || from < 0 || from >= owned.length || owned[from] == 0) return false;
        if (actual == null || !recipe.getId().equals(actual.getId()) || !intact(from)
                || to < 0 || to >= owned.length || !inventory.getItem(to).isEmpty()) {
            failed = true;
            return false;
        }
        return true;
    }

    public void afterSmelt(int from, int to) {
        if (failed || owned[from] == 0) return;
        ItemStack output = inventory.getItem(to);
        if (inventory.getItem(from).getCount() != owned[from] - 1) {
            failed = true;
            return;
        }
        owned[from]--;
        remaining--;
        // 端口需求只登记配方基础量。直接移交的超额实物走任务的余产物结算，
        // 物理完成仍取决于每一路实际消耗的输入，不能按已收到的锭数提前结束。
        if (!ItemStack.isSameItemSameTags(output, result) || output.getCount() < result.getCount()
                || writer.current() == null || writer.current().closed() || !writer.tryHold(output)) {
            failed = true;
            return;
        }
        inventory.setItem(to, ItemStack.EMPTY);
    }

    int remaining() { return remaining; }

    boolean valid() {
        if (failed) return false;
        for (int slot = 0; slot < owned.length; slot++) {
            if (owned[slot] > 0 && !intact(slot)) return false;
        }
        return true;
    }

    private boolean intact(int slot) {
        ItemStack current = inventory.getItem(slot);
        return current.getCount() == owned[slot] && ItemStack.isSameItemSameTags(current, input);
    }

    List<ItemStack> recover() {
        for (int slot = 0; slot < owned.length; slot++) {
            if (owned[slot] == 0 || !intact(slot)) continue;
            recovered.add(inventory.getItem(slot).copy());
            inventory.setItem(slot, ItemStack.EMPTY);
            owned[slot] = 0;
        }
        return recovered;
    }

    List<ItemStack> alreadyRecovered() { return recovered; }
}
