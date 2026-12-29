package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingBatchDelegate;
import com.huanghuang.rsintegration.mods.apprenticecodex.ApprenticeCodexWorkbenchBatchDelegate;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksBatchDelegate;
import com.huanghuang.rsintegration.mods.isscsw.IssCswSpellForgeBatchDelegate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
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
import static org.mockito.Mockito.eq;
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
        // reserveAssigned 先领取账户实物，后续缺料时 close 必须准确退回该笔预留。
        var reserved = ArgumentCaptor.forClass(ItemStack.class);
        var restored = ArgumentCaptor.forClass(ItemStack.class);
        verify(fixture.account).take(reserved.capture(), eq(3));
        verify(fixture.account).add(restored.capture());
        assertTrue(ItemStack.matches(reserved.getValue(), restored.getValue()));
        assertEquals(Items.IRON_INGOT, restored.getValue().getItem());
        assertEquals(3, restored.getValue().getCount());
        when(fixture.account.heldMaterials()).thenReturn(fixture.stock);
        assertTrue(fixture.start((p, materials) -> true));
        verify(fixture.account, times(3)).take(any(), anyInt());
        verify(fixture.account).add(any());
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


    @Test void actualMenuDelegatesPublishExactResultsOnceAndResetBatchCapacity() {
        var player = mockEnv().player();
        List<MenuMachineBatchDelegate> delegates = List.of(new ApotheosisGemCuttingBatchDelegate(),
                new IronSpellBooksBatchDelegate(), new ApprenticeCodexWorkbenchBatchDelegate(),
                new IssCswSpellForgeBatchDelegate());
        for (MenuMachineBatchDelegate delegate : delegates) {
            delegate.expected = new ItemStack(Items.DIAMOND, 2);
            delegate.prepareGraphBatch(3);
            assertEquals(6, delegate.getExpectedProduction().count());
            var received = new ItemStack(Items.DIAMOND, 6);
            received.getOrCreateTag().putString("probe", "native-result");
            delegate.results.add(received);
            delegate.done = true;
            var source = delegate.outputSource();
            var first = source.collectFinal(player);
            assertEquals(1, first.stacks().size());
            assertTrue(ItemStack.matches(received, first.stacks().get(0)));
            first.stacks().get(0).shrink(1);
            assertEquals(6, received.getCount(), "移交不能共享菜单中的可变堆引用");
            assertTrue(source.collectFinal(player).stacks().isEmpty());
            assertFalse(delegate.done);
            assertEquals(2, delegate.getExpectedProduction().count());
        }
    }

    @Test void reflectiveMenuPrivateOutputSettlesButSharedLedgerRemainsAuthoritative() {
        Fixture f = new Fixture(false);
        ProbeMenu menu = new ProbeMenu(f, true);
        try (var outer = new ExtractionLedger(null)) {
            assertTrue(menu.machineOperation().start(OperationStartContext.delegateExtracted(f.player, outer)));
            assertEquals(2, menu.activeLedgerSize());
            assertEquals(1, menu.outputSource().collectFinal(f.player).stacks().size());
            assertEquals(0, menu.activeLedgerSize(), "反射菜单的私有账本原本在产物移交后结算");
            assertTrue(menu.outputSource().collectFinal(f.player).stacks().isEmpty());
            verify(f.account, never()).add(any());
        }
        Fixture shared = new Fixture(false);
        ProbeMenu sharedMenu = new ProbeMenu(shared, true);
        try (var ledger = new ExtractionLedger(shared.account)) {
            var plan = MaterialPlan.graphSlots(shared.specs);
            var reserved = plan.entries().stream().map(slot -> new OperationStartContext.ReservedMaterial(
                    slot.id(), ledger.reserveAssigned(slot.spec().ingredient(), slot.spec().count(),
                    shared.player, shared.endpoint))).toList();
            assertTrue(ledger.commitToEndpoint(shared.endpoint, shared.player));
            assertTrue(sharedMenu.machineOperation().start(OperationStartContext.chainReserved(
                    shared.player, ledger, plan, reserved, null)));
            assertEquals(1, sharedMenu.outputSource().collectFinal(shared.player).stacks().size());
            assertEquals(2, ledger.size(), "共享账本须由执行链单独结算");
            verify(shared.account, never()).add(any());
        }
    }

    @Test void reflectiveMenuRejectedPrivateStartRefundsCommittedMaterialsExactlyOnce() {
        Fixture f = new Fixture(false);
        ProbeMenu menu = new ProbeMenu(f, false);
        try (var outer = new ExtractionLedger(null)) {
            assertFalse(menu.machineOperation().start(OperationStartContext.delegateExtracted(f.player, outer)));
            assertRefundedBoth(f.account);
            assertTrue(menu.outputSource().collectFinal(f.player).stacks().isEmpty());
        }
    }

    /** 仅替换原生菜单动作，真实取料、启动入口、产物移交及账本结算仍走生产反射菜单类型。 */
    private static final class ProbeMenu extends ReflectiveMenuBatchDelegate {
        private final Fixture fixture;
        private final boolean accepts;
        ProbeMenu(Fixture fixture, boolean accepts) {
            super("unused", "unused", "unused", 2, 2, false);
            this.fixture = fixture;
            this.accepts = accepts;
            dimension = Level.OVERWORLD;
            pos = BlockPos.ZERO;
            expected = new ItemStack(Items.DIAMOND);
            setStorageEndpoint(fixture.endpoint);
            setMaterialAccess(new MaterialAccess(fixture.account));
        }
        @Override List<IngredientSpec> recipeSlots() { return fixture.specs; }
        @Override protected boolean startMenuOperation(ServerPlayer player, List<ItemStack> materials) {
            assertEquals(List.of(3, 2), materials.stream().map(ItemStack::getCount).toList());
            if (!accepts) return false;
            done = true;
            results.add(new ItemStack(Items.DIAMOND));
            return true;
        }
        int activeLedgerSize() { return ledger.size(); }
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
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final Map<StackKey, Long> stock = Map.of(StackKey.plain(Items.IRON_INGOT), 3L,
                StackKey.plain(Items.GOLD_INGOT), 2L);
        final List<IngredientSpec> specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3),
                new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 2));
        final AbstractBatchDelegate delegate;

        Fixture(boolean worldDrop) {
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
