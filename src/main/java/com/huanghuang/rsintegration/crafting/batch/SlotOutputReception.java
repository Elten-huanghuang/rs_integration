package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.ExpectedProduction;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** 分流已取出的槽位产物，并为最终结算保留首条不符证据。 */
public final class SlotOutputReception {
    private boolean capturedOutput;
    @Nullable
    private String mismatch;

    public void receive(List<ItemStack> extracted, @Nullable ExpectedProduction expected,
                        BiPredicate<ItemStack, ItemStack> matchesIdentity,
                        Consumer<ItemStack> accept, Consumer<ItemStack> putBack) {
        for (ItemStack actual : extracted) {
            capturedOutput = true;
            if (expected != null && matchesIdentity.test(actual, expected.item())) {
                accept.accept(actual);
            } else {
                if (mismatch == null) mismatch = OutputAccounting.describeMismatch(expected, actual);
                putBack.accept(actual);
            }
        }
    }

    public boolean hasCapturedOutput() {
        return capturedOutput;
    }

    public OperationOutputSource.Handoff finish(List<ItemStack> accepted, OutputContract contract) {
        var actual = OperationOutputSource.Handoff.physical(accepted, contract);
        return new OperationOutputSource.Handoff(actual.stacks(), actual.ports(), mismatch);
    }
}
