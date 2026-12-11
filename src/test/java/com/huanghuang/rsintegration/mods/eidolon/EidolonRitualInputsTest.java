package com.huanghuang.rsintegration.mods.eidolon;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EidolonRitualInputsTest extends BootstrapTest {
    @Test
    void unreadableProvidersAreSkippedWithoutOverwritingExistingItems() {
        var inputs = staged(new ItemStack(Items.IRON_INGOT));
        var throwsOnRead = new Provider(new ItemStack(Items.GOLD_INGOT), true);
        var unexpectedResult = new Provider(new ItemStack(Items.DIAMOND), "空槽未知");
        var empty = new Provider(ItemStack.EMPTY, false);

        assertTrue(inputs.install(List.of(throwsOnRead, unexpectedResult, empty), false, 0));
        assertEquals(Items.GOLD_INGOT, throwsOnRead.stack.getItem());
        assertEquals(Items.DIAMOND, unexpectedResult.stack.getItem());
        assertEquals(Items.IRON_INGOT, empty.stack.getItem());
    }

    @Test
    void partialInstallAndRejectedClearRefundOnlyMaterialThatWasNeverPlacedOrWasTakenBack() {
        var player = mockEnv().player();
        var account = mock(MaterialAccountView.class);
        when(account.belongsTo(player)).thenReturn(true);
        when(account.usable()).thenReturn(true);
        var ingot = new ItemStack(Items.IRON_INGOT);
        when(account.heldMaterials()).thenReturn(Map.of(StackKey.plain(Items.IRON_INGOT), 3L));
        when(account.take(any(), eq(3))).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 3, List.of(ingot.copyWithCount(3))));
        try (var ledger = new ExtractionLedger(account)) {
            assertEquals(3, ledger.reserveAssigned(Ingredient.of(ingot), 3, player, null).getCount());
            assertTrue(ledger.commitToEndpoint(null, player));
            var inputs = staged(ingot, ingot, ingot);
            var normal = new Provider(ItemStack.EMPTY, false);
            var refuseClear = new Provider(ItemStack.EMPTY, false);
            refuseClear.rejectClear = true;
            var refuseInstall = new Provider(ItemStack.EMPTY, false);
            refuseInstall.rejectInstall = true;

            assertTrue(inputs.install(List.of(normal), false, 0));
            assertTrue(inputs.install(List.of(refuseClear), true, 1));
            assertFalse(inputs.install(List.of(refuseInstall), false, 2));
            var recovered = inputs.recover(provider -> true);
            assertEquals(2, recovered.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(normal.stack.isEmpty());
            assertTrue(refuseInstall.stack.isEmpty());
            assertEquals(1, refuseClear.stack.getCount());

            ledger.retainCommittedRefunds(recovered);
            ledger.refundCommittedToEndpoint(null, player);
            assertTrue(inputs.recover(provider -> true).isEmpty());
            ledger.refundCommittedToEndpoint(null, player);
            var refund = org.mockito.ArgumentCaptor.forClass(ItemStack.class);
            verify(account, times(1)).add(refund.capture());
            assertEquals(Items.IRON_INGOT, refund.getValue().getItem());
            assertEquals(2, refund.getValue().getCount());
        }
    }

    @Test
    void aThirdPartyReplacingTheInputWithAnIdenticalStackDoesNotTransferOwnership() {
        var input = new ItemStack(Items.IRON_INGOT);
        var inputs = staged(input);
        var provider = new Provider(ItemStack.EMPTY, false);
        assertTrue(inputs.install(List.of(provider), false, 0));
        provider.stack = input.copy();

        assertTrue(inputs.recover(ignored -> true).isEmpty());
        assertEquals(1, provider.stack.getCount());
    }

    @Test
    void storageIsRecheckedWhenWriterThrowsAfterActuallyWriting() {
        var inputs = staged(new ItemStack(Items.IRON_INGOT));
        var provider = new Provider(ItemStack.EMPTY, false);
        provider.throwAfterWrite = true;
        assertFalse(inputs.install(List.of(provider), false, 0));
        assertEquals(1, provider.stack.getCount());
        assertEquals(1, inputs.recover(ignored -> true).size());
        assertTrue(provider.stack.isEmpty());
        assertTrue(inputs.recover(ignored -> true).isEmpty());
    }

    private static EidolonRitualInputs staged(ItemStack... stacks) {
        var inputs = new EidolonRitualInputs();
        inputs.stage(List.of(stacks));
        return inputs;
    }

    private static final class Provider {
        private ItemStack stack;
        private final Object readBehavior;
        private boolean rejectInstall;
        private boolean rejectClear;
        private boolean throwAfterWrite;

        Provider(ItemStack stack, Object readBehavior) {
            this.stack = stack;
            this.readBehavior = readBehavior;
        }

        public Object provide() {
            if (Boolean.TRUE.equals(readBehavior)) throw new IllegalStateException("读取失败");
            return Boolean.FALSE.equals(readBehavior) ? stack.copy() : readBehavior;
        }

        public void setStack(ItemStack next) {
            if (!next.isEmpty() && rejectInstall) throw new IllegalStateException("拒绝装料");
            if (next.isEmpty() && rejectClear) return;
            stack = next;
            if (throwAfterWrite) throw new IllegalStateException("同步失败");
        }

        public void replace(ItemStack next) { setStack(next); }
    }
}
