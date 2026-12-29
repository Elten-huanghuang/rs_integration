package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class PrivateMachineLedgerTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void privateStartCannotTakeUnassignedPublicStock(boolean worldDrop) {
        var player = mockEnv().player();
        var endpoint = mock(CraftStorageEndpoint.class);
        var account = mock(MaterialAccountView.class);
        when(account.belongsTo(player)).thenReturn(true);
        when(account.usesEndpoint(endpoint)).thenReturn(true);
        when(account.usable()).thenReturn(true);
        var key = StackKey.plain(Items.IRON_INGOT);
        when(account.heldMaterials()).thenReturn(Map.of(key, 1L));
        when(account.available(player)).thenReturn(Map.of(key, 64L));
        var specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2));

        Class<? extends AbstractBatchDelegate> delegateClass = worldDrop
                ? WorldDropRitualDelegate.class : BufferedSlotMachineDelegate.class;
        var delegate = mock(delegateClass, withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        delegate.setStorageEndpoint(endpoint);
        delegate.setMaterialAccess(new MaterialAccess(account));
        BiPredicate<ServerPlayer, List<ItemStack>> starter = (p, materials) -> fail("未分配足量材料时不能启动");

        assertFalse(delegate instanceof WorldDropRitualDelegate ritual
                ? ritual.runSingleWithPrivateLedger(player, specs, starter)
                : ((BufferedSlotMachineDelegate) delegate).runSingleWithPrivateLedger(player, specs, starter));
        verify(account, never()).available(any());
        verify(account, never()).ensure(any(), any(), any());
        verify(account, never()).take(any(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void commitsBothExactMaterialsBeforeCallingMachineAndRefundsOnlyRejectedStart(boolean worldDrop) {
        var accepted = new Fixture(worldDrop);
        assertTrue(accepted.start((p, materials) -> {
            assertSame(accepted.player, p);
            verify(accepted.account, times(2)).take(any(), anyInt());
            assertEquals(List.of(3, 2), materials.stream().map(ItemStack::getCount).toList());
            assertEquals(List.of(Items.IRON_INGOT, Items.GOLD_INGOT), materials.stream().map(ItemStack::getItem).toList());
            return true;
        }));
        verify(accepted.account, never()).add(any());
        var rejected = new Fixture(worldDrop);
        assertFalse(rejected.start((p, materials) -> false));
        assertRefundedBoth(rejected.account);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void laterShortageNeverCommitsFirstReservationAndRetryIsPossible(boolean worldDrop) {
        var fixture = new Fixture(worldDrop);
        when(fixture.account.heldMaterials()).thenReturn(Map.of(StackKey.plain(Items.IRON_INGOT), 3L));
        assertFalse(fixture.start((p, materials) -> fail("后续缺料不得投放已预留材料")));
        verify(fixture.account, never()).take(any(), anyInt());
        verify(fixture.account, never()).add(any());
        when(fixture.account.heldMaterials()).thenReturn(fixture.stock);
        assertTrue(fixture.start((p, materials) -> true));
        verify(fixture.account, times(2)).take(any(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exceptionalNativeStartDoesNotInventARefund(boolean worldDrop) {
        var fixture = new Fixture(worldDrop);
        var failure = new IllegalStateException("原生投放结果不明");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> fixture.start((p, materials) -> { throw failure; })));
        verify(fixture.account, times(2)).take(any(), anyInt());
        verify(fixture.account, never()).add(any());
    }

    @Test void recoverablePrivateLedgerUsesActualCommittedFragmentsOnRejection() {
        var fixture = new Fixture(false);
        assertFalse(((BufferedSlotMachineDelegate) fixture.delegate).runSingleWithRecoverablePrivateLedger(
                fixture.player, fixture.specs, (p, materials) -> false));
        assertRefundedBoth(fixture.account);
    }

    private static void assertRefundedBoth(MaterialAccountView account) {
        var refunded = ArgumentCaptor.forClass(ItemStack.class);
        verify(account, times(2)).add(refunded.capture());
        assertEquals(List.of(3, 2), refunded.getAllValues().stream().map(ItemStack::getCount).toList());
        assertEquals(List.of(Items.IRON_INGOT, Items.GOLD_INGOT),
                refunded.getAllValues().stream().map(ItemStack::getItem).toList());
        verify(account, never()).available(any());
        verify(account, never()).ensure(any(), any(), any());
    }

    private static final class Fixture {
        final ServerPlayer player = mockEnv().player();
        final MaterialAccountView account = mock(MaterialAccountView.class);
        final Map<StackKey, Long> stock = Map.of(StackKey.plain(Items.IRON_INGOT), 3L,
                StackKey.plain(Items.GOLD_INGOT), 2L);
        final List<IngredientSpec> specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3),
                new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 2));
        final AbstractBatchDelegate delegate;

        Fixture(boolean worldDrop) {
            var endpoint = mock(CraftStorageEndpoint.class);
            when(account.belongsTo(player)).thenReturn(true);
            when(account.usesEndpoint(endpoint)).thenReturn(true);
            when(account.usable()).thenReturn(true);
            when(account.heldMaterials()).thenReturn(stock);
            when(account.take(any(), anyInt())).thenAnswer(call -> {
                ItemStack stack = call.getArgument(0);
                int count = call.getArgument(1);
                return StorageOperationResult.extracted(StorageOperationMode.PERFORM, count,
                        List.of(stack.copyWithCount(count)));
            });
            Class<? extends AbstractBatchDelegate> type = worldDrop ? WorldDropRitualDelegate.class : BufferedSlotMachineDelegate.class;
            delegate = mock(type, withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
            delegate.setStorageEndpoint(endpoint);
            delegate.setMaterialAccess(new MaterialAccess(account));
        }

        boolean start(BiPredicate<ServerPlayer, List<ItemStack>> starter) {
            return delegate instanceof WorldDropRitualDelegate ritual
                    ? ritual.runSingleWithPrivateLedger(player, specs, starter)
                    : ((BufferedSlotMachineDelegate) delegate).runSingleWithPrivateLedger(player, specs, starter);
        }
    }

}
