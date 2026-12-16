package com.huanghuang.rsintegration.mods.sophisticatedbackpacks;

import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.transfer.InsertedStackDelta;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ExternalItemProgressHooks;
import com.huanghuang.rsintegration.util.ExternalItemProgressSuppression;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper;
import net.p3pp3rf1y.sophisticatedcore.common.gui.UpgradeContainerType;
import net.p3pp3rf1y.sophisticatedcore.upgrades.ContentsFilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.FilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeCountLimitConfig;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeContainer;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.voiding.VoidUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.settings.memory.MemorySettingsCategory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RSMagnetUpgradeTest extends BootstrapTest {
    private static synchronized RSMagnetUpgradeItem item() throws Exception {
        ResourceLocation id = new ResourceLocation("rs_integration_test", "rs_magnet");
        if (ForgeRegistries.ITEMS.getValue(id) instanceof RSMagnetUpgradeItem item) return item;
        ForgeRegistry<Item> registry = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean locked = registry.isLocked();
        registry.unfreeze();
        try {
            Method unfreeze = BuiltInRegistries.ITEM.getClass().getMethod("unfreeze");
            unfreeze.setAccessible(true);
            unfreeze.invoke(BuiltInRegistries.ITEM);
            var item = new RSMagnetUpgradeItem(() -> 5, () -> 16, mock(IUpgradeCountLimitConfig.class));
            registry.register(id, item);
            return item;
        } finally {
            BuiltInRegistries.ITEM.freeze();
            if (locked) registry.freeze();
        }
    }

    @Test
    void fluidSwitchDefaultsOffPersistsAndIsIndependentOfItemsAndXp() throws Exception {
        var item = item();
        ItemStack stack = new ItemStack(item);
        IStorageWrapper storage = storage();
        Consumer<ItemStack> save = mock(Consumer.class);
        var wrapper = new RSMagnetUpgradeWrapper(storage, stack, save);
        assertFalse(wrapper.shouldPickupFluids());
        wrapper.setPickupItems(false);
        wrapper.setPickupXp(false);
        wrapper.setPickupFluids(true);
        verify(save, atLeastOnce()).accept(stack);
        ItemStack reloaded = ItemStack.of(stack.save(new CompoundTag()));
        var loaded = new RSMagnetUpgradeWrapper(storage, reloaded, save);
        assertTrue(loaded.shouldPickupFluids());
        assertFalse(loaded.shouldPickupItems());
        assertFalse(loaded.shouldPickupXp());
        loaded.setPickupFluids(false);
        assertFalse(loaded.shouldPickupFluids());
    }

    @Test
    void clientSendsFluidSwitchAndServerContainerAppliesIt() throws Exception {
        IStorageWrapper storage = storage();
        var clientWrapper = new RSMagnetUpgradeWrapper(storage, new ItemStack(item()), stack -> {});
        ServerPlayer client = mock(ServerPlayer.class);
        Level clientLevel = mock(Level.class);
        Field clientSide = Level.class.getDeclaredField("isClientSide");
        clientSide.setAccessible(true);
        clientSide.setBoolean(clientLevel, true);
        when(client.level()).thenReturn(clientLevel);
        UpgradeContainerType<MagnetUpgradeWrapper, MagnetUpgradeContainer> type =
                new UpgradeContainerType<>((player, id, wrapper, containerType) -> null);
        var container = spy(new RSMagnetUpgradeContainer(client, 3, clientWrapper, type));
        doNothing().when(container).sendDataToServer(any());
        container.setPickupFluids(true);
        ArgumentCaptor<Supplier<CompoundTag>> packet = ArgumentCaptor.forClass(Supplier.class);
        verify(container).sendDataToServer(packet.capture());
        CompoundTag message = packet.getValue().get();
        assertTrue(message.getBoolean(RSMagnetUpgradeWrapper.PICKUP_FLUIDS));
        ServerPlayer server = mock(ServerPlayer.class);
        when(server.level()).thenReturn(mock(Level.class));
        var serverWrapper = new RSMagnetUpgradeWrapper(storage, new ItemStack(item()), stack -> {});
        var serverContainer = new RSMagnetUpgradeContainer(server, 3, serverWrapper, type);
        serverContainer.handleMessage(message);
        assertTrue(serverContainer.shouldPickupFluids());
        message.putString(RSMagnetUpgradeWrapper.PICKUP_FLUIDS, "invalid");
        serverContainer.handleMessage(message);
        assertTrue(serverContainer.shouldPickupFluids());
    }

    private IStorageWrapper storage() {
        IStorageWrapper storage = mock(IStorageWrapper.class, RETURNS_DEEP_STUBS);
        var settings = storage.getSettingsHandler();
        var memory = mock(MemorySettingsCategory.class);
        doReturn(memory).when(settings)
                .getTypeCategory(MemorySettingsCategory.class);
        return storage;
    }

    @Nested
    class StorageBackpackVoidTest {
        @AfterEach
        void resetHooks() {
            ExternalItemProgressHooks.register((p, s) -> {}, (p, s) -> {});
            while (ExternalItemProgressSuppression.consume()) {
                // 清空测试残留的线程本地状态
            }
        }

        @Test
        void alwaysVoidDestroysBeforeNetworkInsert() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper alwaysVoid = voidUpgrade(true, false, true);
            StorageSession session = mock(StorageSession.class);
            ItemEntity entity = mock(ItemEntity.class);
            when(entity.getItem()).thenReturn(new ItemStack(Items.COBBLESTONE, 16));

            ExternalItemProgressSuppression.beginOperation();
            boolean inserted = StorageBackpackUtils.insertItem(
                    filter, entity, mock(ServerPlayer.class), () -> session, List.of(alwaysVoid), true);

            assertTrue(inserted);
            assertTrue(ExternalItemProgressSuppression.consume());
            verify(entity).setItem(argThat(ItemStack::isEmpty));
            verify(entity).discard();
            verifyNoInteractions(session);
        }

        @Test
        void overflowVoidDoesNotInterceptWhenNetworkAcceptsItem() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper overflowVoid = voidUpgrade(true, true, true);
            ServerPlayer player = mock(ServerPlayer.class);
            StorageSession session = mock(StorageSession.class);
            ItemStack stack = new ItemStack(Items.COBBLESTONE, 16);
            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY));

            ExternalItemProgressSuppression.beginOperation();
            ItemStack remainder = StorageBackpackUtils.pickupItem(
                    filter, stack, false, player, () -> session, List.of(overflowVoid), true);

            assertTrue(remainder.isEmpty());
            assertFalse(ExternalItemProgressSuppression.consume());
            verify(session).insert(eq(player), any(), eq(false));
        }

        @Test
        void overflowVoidDestroysRemainderWhenNetworkRejectedOrPartial() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper overflowVoid = voidUpgrade(true, true, true);
            ServerPlayer player = mock(ServerPlayer.class);
            StorageSession session = mock(StorageSession.class);
            List<ItemStack> reported = new ArrayList<>();
            ExternalItemProgressHooks.register((p, s) -> reported.add(s.copy()), (p, s) -> {});

            ItemStack fullInput = new ItemStack(Items.COBBLESTONE, 64);
            ItemStack partialRemainder = new ItemStack(Items.COBBLESTONE, 44);
            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, fullInput, partialRemainder));

            // 部分入网：20 个入网被汇报，44 个溢出被销毁，外层补报被抑制
            ExternalItemProgressSuppression.beginOperation();
            ItemStack pickupRemainder = StorageBackpackUtils.pickupItem(
                    filter, fullInput, false, player, () -> session, List.of(overflowVoid), true);
            InsertedStackDelta.report(player, fullInput, pickupRemainder);

            assertTrue(pickupRemainder.isEmpty());
            assertEquals(1, reported.size());
            assertEquals(20, reported.get(0).getCount());

            // 网络已满被拒：0 个入网，整组销毁且不汇报
            reported.clear();
            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, fullInput, fullInput));
            ItemEntity entity = mock(ItemEntity.class);
            when(entity.getItem()).thenReturn(fullInput.copy());

            ExternalItemProgressSuppression.beginOperation();
            boolean handled = StorageBackpackUtils.insertItem(
                    filter, entity, player, () -> session, List.of(overflowVoid), true);
            InsertedStackDelta.report(player, fullInput, ItemStack.EMPTY);

            assertTrue(handled);
            assertTrue(reported.isEmpty());
            verify(entity).setItem(argThat(ItemStack::isEmpty));
            verify(entity).discard();
        }

        @Test
        void overflowVoidDoesNotDestroyOnNetworkUnavailableOrDenied() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper overflowVoid = voidUpgrade(true, true, true);
            ServerPlayer player = mock(ServerPlayer.class);
            StorageSession session = mock(StorageSession.class);
            ItemStack stack = new ItemStack(Items.DIAMOND, 8);
            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.failedInsert(
                            StorageOperationMode.PERFORM, stack, StorageOperationStatus.UNAVAILABLE));

            ExternalItemProgressSuppression.beginOperation();
            ItemStack remainder = StorageBackpackUtils.pickupItem(
                    filter, stack, false, player, () -> session, List.of(overflowVoid), true);

            assertEquals(8, remainder.getCount());
            assertFalse(ExternalItemProgressSuppression.consume());

            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.failedInsert(
                            StorageOperationMode.PERFORM, stack, StorageOperationStatus.FAILED,
                            StorageDiagnosticCode.BACKEND_EXCEPTION));
            ItemEntity entity = mock(ItemEntity.class);
            when(entity.getItem()).thenReturn(stack.copy());

            boolean handled = StorageBackpackUtils.insertItem(
                    filter, entity, player, () -> session, List.of(overflowVoid), true);

            assertFalse(handled);
            verify(entity, never()).discard();
        }

        @Test
        void simulatePickupDoesNotSuppressProgress() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper alwaysVoid = voidUpgrade(true, false, true);
            ItemStack stack = new ItemStack(Items.COBBLESTONE, 10);

            ExternalItemProgressSuppression.beginOperation();
            ItemStack remainder = StorageBackpackUtils.pickupItem(
                    filter, stack, true, mock(ServerPlayer.class), () -> null, List.of(alwaysVoid), true);

            assertTrue(remainder.isEmpty());
            assertFalse(ExternalItemProgressSuppression.consume());
        }

        @Test
        void disabledVoidUpgradeIsIgnored() {
            ContentsFilterLogic filter = allowAllContents();
            VoidUpgradeWrapper disabled = voidUpgrade(false, false, true);
            ServerPlayer player = mock(ServerPlayer.class);
            StorageSession session = mock(StorageSession.class);
            ItemStack stack = new ItemStack(Items.COBBLESTONE, 4);
            when(session.insert(eq(player), any(), eq(false)))
                    .thenReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, stack));

            ItemStack remainder = StorageBackpackUtils.pickupItem(
                    filter, stack, false, player, () -> session, List.of(disabled), true);

            assertEquals(4, remainder.getCount());
            verify(session).insert(eq(player), any(), eq(false));
        }

        private ContentsFilterLogic allowAllContents() {
            ContentsFilterLogic filter = mock(ContentsFilterLogic.class);
            when(filter.matchesFilter(any())).thenReturn(true);
            return filter;
        }

        private VoidUpgradeWrapper voidUpgrade(boolean enabled, boolean overflow, boolean matches) {
            VoidUpgradeWrapper upgrade = mock(VoidUpgradeWrapper.class);
            FilterLogic logic = mock(FilterLogic.class);
            when(upgrade.isEnabled()).thenReturn(enabled);
            when(upgrade.shouldVoidOverflow()).thenReturn(overflow);
            when(upgrade.getFilterLogic()).thenReturn(logic);
            when(logic.matchesFilter(any())).thenReturn(matches);
            return upgrade;
        }
    }
}
