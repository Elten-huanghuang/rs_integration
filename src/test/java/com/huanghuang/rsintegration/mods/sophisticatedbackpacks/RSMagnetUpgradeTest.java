package com.huanghuang.rsintegration.mods.sophisticatedbackpacks;

import com.google.gson.JsonParser;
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
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper;
import net.p3pp3rf1y.sophisticatedcore.common.gui.UpgradeContainerType;
import net.p3pp3rf1y.sophisticatedcore.upgrades.ContentsFilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.FilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeCountLimitConfig;
import net.p3pp3rf1y.sophisticatedcore.upgrades.UpgradeHandler;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeContainer;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.voiding.VoidUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.settings.memory.MemorySettingsCategory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RSMagnetUpgradeTest extends BootstrapTest {
    private static RSMagnetUpgradeItem item() throws Exception {
        return registeredItem(new ResourceLocation("rs_integration_test", "rs_magnet"),
                RSMagnetUpgradeItem.class,
                () -> new RSMagnetUpgradeItem(() -> 5, () -> 16, mock(IUpgradeCountLimitConfig.class)));
    }

    private static synchronized <T extends Item> T registeredItem(
            ResourceLocation id, Class<T> type, Supplier<T> factory) throws Exception {
        if (ForgeRegistries.ITEMS.containsKey(id) && type.isInstance(ForgeRegistries.ITEMS.getValue(id))) {
            return type.cast(ForgeRegistries.ITEMS.getValue(id));
        }
        ForgeRegistry<Item> registry = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean locked = registry.isLocked();
        registry.unfreeze();
        try {
            Method unfreeze = BuiltInRegistries.ITEM.getClass().getMethod("unfreeze");
            unfreeze.setAccessible(true);
            unfreeze.invoke(BuiltInRegistries.ITEM);
            T item = factory.get();
            registry.register(id, item);
            return item;
        } finally {
            BuiltInRegistries.ITEM.freeze();
            if (locked) registry.freeze();
        }
    }

    @Nested
    class UpgradeSlotValidationTest {
        @Test
        void noMixinBypassesNativeUpgradeSlotValidation() throws Exception {
            try (var input = getClass().getClassLoader().getResourceAsStream("rs_integration.mixins.json")) {
                assertNotNull(input);
                var config = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                for (String section : List.of("mixins", "client", "server")) {
                    if (!config.has(section)) continue;
                    for (var mixin : config.getAsJsonArray(section)) {
                        assertNotEquals("sophisticatedbackpacks.StorageUpgradeSlotMixin", mixin.getAsString(),
                                "升级槽必须保留精妙核心的类型、冲突和替换校验");
                    }
                }
            }
        }

        @Test
        void nativeUpgradeHandlerRejectsResonantSourceTankAndOrdinaryItems() throws Exception {
            // 与共振魔源罐一样，使用 RSI 命名空间中的普通 BlockItem。
            Item sourceTank = registeredItem(new ResourceLocation("rs_integration", "test_resonant_source_tank"),
                    BlockItem.class, () -> new BlockItem(
                            Blocks.AMETHYST_BLOCK, new Item.Properties()));
            Item ordinaryItem = registeredItem(new ResourceLocation("rs_integration", "test_ordinary_item"),
                    Item.class, () -> new Item(new Item.Properties()));
            UpgradeHandler handler = upgradeHandler();

            for (ItemStack stack : List.of(new ItemStack(sourceTank), new ItemStack(ordinaryItem),
                    new ItemStack(Items.COBBLESTONE))) {
                assertFalse(stack.isEmpty(), "测试物品栈不能为空：" + stack.getItem());
                assertFalse(assertDoesNotThrow(() -> handler.isItemValid(0, stack)),
                        "应拒绝非升级物品：" + stack.getItem());
            }
            assertTrue(handler.getStackInSlot(0).isEmpty());
        }

        @Test
        void allFourRsUpgradesPassNativeItemTypeValidation() throws Exception {
            IUpgradeCountLimitConfig limits = mock(IUpgradeCountLimitConfig.class);
            List<Item> upgrades = List.of(item(),
                    registeredItem(new ResourceLocation("rs_integration", "test_pickup_upgrade"),
                            RSPickupUpgradeItem.class, () -> new RSPickupUpgradeItem(() -> 16, limits)),
                    registeredItem(new ResourceLocation("rs_integration", "test_feeding_upgrade"),
                            RSFeedingUpgradeItem.class, () -> new RSFeedingUpgradeItem(() -> 16, limits)),
                    registeredItem(new ResourceLocation("rs_integration", "test_refill_upgrade"),
                            RSRefillUpgradeItem.class, () -> new RSRefillUpgradeItem(() -> 16)));
            UpgradeHandler handler = upgradeHandler();

            for (Item upgrade : upgrades) {
                assertTrue(handler.isItemValid(0, new ItemStack(upgrade)),
                        upgrade.getClass().getSimpleName() + " 应由原生升级接口识别");
            }
        }

        @Test
        void allFourRsUpgradesAreTaggedForSophisticatedBackpacks324() throws Exception {
            try (var input = getClass().getClassLoader()
                    .getResourceAsStream("data/sophisticatedbackpacks/tags/items/upgrade.json")) {
                assertNotNull(input, "缺少精妙背包 3.24+ 要求的 sophisticatedbackpacks:upgrade 物品标签");
                var root = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                assertFalse(root.get("replace").getAsBoolean(), "标签不能覆盖精妙背包或其他模组条目");
                var ids = new ArrayList<String>();
                for (var element : root.getAsJsonArray("values")) {
                    var entry = element.getAsJsonObject();
                    assertFalse(entry.get("required").getAsBoolean(),
                            "未安装精妙背包时升级物品不存在，标签项必须标记为 optional");
                    ids.add(entry.get("id").getAsString());
                }
                assertTrue(ids.containsAll(List.of(
                        "rs_integration:rs_pickup_upgrade",
                        "rs_integration:rs_magnet_upgrade",
                        "rs_integration:rs_refill_upgrade",
                        "rs_integration:rs_feeding_upgrade")),
                        "全部 4 个 RS 背包升级都必须加入 #sophisticatedbackpacks:upgrade，实际: " + ids);
            }
        }

        private UpgradeHandler upgradeHandler() {
            return new UpgradeHandler(1, mock(IStorageWrapper.class), new CompoundTag(), () -> {}, () -> {});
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
