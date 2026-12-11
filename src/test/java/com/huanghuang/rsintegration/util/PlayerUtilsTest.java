package com.huanghuang.rsintegration.util;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlayerUtilsTest extends BootstrapTest {
    private ServerPlayer player;
    private Inventory inventory, clientInventory;
    private InventoryMenu inventoryMenu, clientInventoryMenu;
    private AbstractContainerMenu clientMenu;
    private final List<ClientboundContainerSetSlotPacket> slotPackets = new ArrayList<>();
    private ItemStack clientCarried;

    @BeforeAll static void initializeRuntime() { RsiTestKit.initModConfigs(); }

    @BeforeEach void setUp() {
        player = mock(ServerPlayer.class); when(player.getUUID()).thenReturn(UUID.randomUUID()); when(player.getAbilities()).thenReturn(new Abilities());
        inventory = new Inventory(player); when(player.getInventory()).thenReturn(inventory);
        Player cp = mock(Player.class); Level cl = mock(Level.class); RsiTestKit.setField(cl, "isClientSide", true); when(cp.level()).thenReturn(cl);
        clientInventory = new Inventory(cp); clientInventoryMenu = new InventoryMenu(clientInventory, false, cp);
        inventoryMenu = new InventoryMenu(inventory, true, player); RsiTestKit.setField(player, "inventoryMenu", inventoryMenu);
        player.connection = mock(ServerGamePacketListenerImpl.class);
        doAnswer(c -> { receive(c.getArgument(0)); return null; }).when(player.connection).send(any(Packet.class));
        inventoryMenu.setSynchronizer(new TestSynchronizer());
        player.containerMenu = new MenuWithoutInventory(7); clientMenu = new MenuWithoutInventory(7);
        player.containerMenu.setSynchronizer(new TestSynchronizer()); slotPackets.clear();
    }

    @Test void insertsIntoEmptyInventoryWithoutChangingTheSourceStack() {
        ItemStack src = new ItemStack(Items.IRON_INGOT, 20);
        assertTrue(PlayerUtils.insertIntoPlayerInventory(player, src).isEmpty());
        assertEquals(20, src.getCount()); assertEquals(20, inventory.getItem(0).getCount()); assertInventoriesMatch();
    }
    @Test void mergesExistingStackAndSplitsAnOversizedOutput() {
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 60));
        assertTrue(PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 130)).isEmpty());
        assertEquals(64, inventory.getItem(0).getCount()); assertEquals(64, inventory.getItem(1).getCount()); assertEquals(62, inventory.getItem(2).getCount()); assertInventoriesMatch();
    }
    @Test void returnsOnlyTheUninsertedRemainderWhenInventoryIsAlmostFull() {
        fillMain(); inventory.setItem(10, new ItemStack(Items.IRON_INGOT, 60));
        assertEquals(126, PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 130)).getCount());
        assertEquals(64, inventory.getItem(10).getCount()); assertEquals(64, clientInventory.getItem(10).getCount());
    }
    @Test void fullInventoryDoesNotClaimAnOutputWasInserted() {
        fillMain(); ItemStack rem = PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 130));
        assertEquals(130, rem.getCount()); assertTrue(rem.is(Items.IRON_INGOT));
        assertFalse(slotPackets.stream().anyMatch(p -> p.getItem().is(Items.IRON_INGOT)));
    }
    @Test void fullInventoryRefundOverflowIsInsertedIntoStorage() {
        fillMain(); loadedLevel(); StorageSession s = mock(StorageSession.class);
        when(s.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(c -> StorageOperationResult.inserted(StorageOperationMode.PERFORM, c.getArgument(1), ItemStack.EMPTY));
        assertTrue(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.IRON_INGOT, 3), () -> s));
        verify(s).insert(eq(player), argThat(st -> st.is(Items.IRON_INGOT) && st.getCount() == 3), eq(false));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fullInventoryWithoutStorageDropsOutputsInNormalSizedStacks(boolean unstackable) {
        fillMain(); Level lvl = loadedLevel(); when(lvl.addFreshEntity(any(ItemEntity.class))).thenReturn(true);
        ItemStack src = new ItemStack(unstackable ? Items.IRON_SWORD : Items.IRON_INGOT, unstackable ? 3 : 130); src.getOrCreateTag().putString("delivery", "preserved");
        try (var drops = mockDrops(); var rec = mockStatic(CraftItemRecovery.class)) {
            assertFalse(PlayerUtils.safeGiveToStorage(player, src, null));
            assertEquals(3, drops.constructed().size());
            assertEquals(unstackable ? List.of(1, 1, 1) : List.of(64, 64, 2), drops.constructed().stream().map(d -> d.getItem().getCount()).toList());
            for (var d : drops.constructed()) { assertTrue(ItemStack.isSameItemSameTags(src, d.getItem())); verify(d).setThrower(player.getUUID()); verify(d).setDefaultPickUpDelay(); verify(lvl).addFreshEntity(d); }
            assertEquals(unstackable ? 3 : 130, src.getCount()); rec.verifyNoInteractions();
        }
    }
    @Test void almostFullInventoryDropsOnlyTheRemainder() {
        fillMain(); inventory.setItem(10, new ItemStack(Items.IRON_INGOT, 60)); when(loadedLevel().addFreshEntity(any(ItemEntity.class))).thenReturn(true);
        try (var drops = mockDrops()) {
            assertFalse(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.IRON_INGOT, 130), null));
            assertEquals(64, inventory.getItem(10).getCount()); assertEquals(64, clientInventory.getItem(10).getCount());
            assertEquals(List.of(64, 62), drops.constructed().stream().map(d -> d.getItem().getCount()).toList());
        }
    }
    @Test void dropsOnlyTheRemainderRejectedByStorage() {
        fillMain(); when(loadedLevel().addFreshEntity(any(ItemEntity.class))).thenReturn(true); StorageSession s = mock(StorageSession.class);
        when(s.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(c -> StorageOperationResult.inserted(StorageOperationMode.PERFORM, c.getArgument(1), new ItemStack(Items.IRON_INGOT, 2)));
        try (var drops = mockDrops()) {
            assertFalse(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.IRON_INGOT, 5), () -> s));
            assertEquals(1, drops.constructed().size()); assertEquals(2, drops.constructed().get(0).getItem().getCount());
        }
    }
    @Test void rejectedDropRetainsOnlyItemsThatHaveNotSpawnedAndNotifiesOnce() {
        fillMain(); when(loadedLevel().addFreshEntity(any(ItemEntity.class))).thenReturn(true, false);
        MinecraftServer srv = mock(MinecraftServer.class); when(player.getServer()).thenReturn(srv);
        var rec = mock(CraftItemRecovery.class); when(rec.hasPending(player.getUUID())).thenReturn(false, true);
        try (var drops = mockDrops(); var data = mockStatic(CraftItemRecovery.class)) {
            data.when(() -> CraftItemRecovery.get(srv)).thenReturn(rec);
            assertFalse(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.IRON_INGOT, 130), null));
            assertEquals(2, drops.constructed().size());
            verify(rec).retain(eq(player.getUUID()), argThat(s -> s.is(Items.IRON_INGOT) && s.getCount() == 66));
            assertFalse(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.GOLD_INGOT, 3), null));
            verify(rec).retain(eq(player.getUUID()), argThat(s -> s.is(Items.GOLD_INGOT) && s.getCount() == 3));
            verify(player).sendSystemMessage(argThat(m -> m.getString().contains("rsi.item_recovery.pending")));
        }
    }
    @Test void unloadedPlayerChunkRetainsOutputWithoutSpawningDrops() {
        fillMain(); Level lvl = mock(Level.class); when(player.level()).thenReturn(lvl); when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        MinecraftServer srv = mock(MinecraftServer.class); when(player.getServer()).thenReturn(srv); var rec = mock(CraftItemRecovery.class);
        try (var m = mockStatic(CraftItemRecovery.class)) {
            m.when(() -> CraftItemRecovery.get(srv)).thenReturn(rec);
            assertFalse(PlayerUtils.safeGiveToStorage(player, new ItemStack(Items.IRON_INGOT, 3), null));
        }
        verify(rec).retain(eq(player.getUUID()), argThat(s -> s.is(Items.IRON_INGOT) && s.getCount() == 3)); verify(lvl, never()).addFreshEntity(any());
    }
    @Test void respectsTheStackLimitOfUnstackableOutputs() {
        assertTrue(PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_SWORD, 3)).isEmpty());
        for (int i = 0; i < 3; i++) assertEquals(1, inventory.getItem(i).getCount());
        assertInventoriesMatch();
    }
    @Test void consumingDeliveredItemsAlsoSyncsWhenTheOpenMenuHasNoPlayerSlots() {
        inventory.selected = 0; for (int i = 0; i < 9; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 8));
        assertEquals(8, clientInventory.getItem(9).getCount()); slotPackets.clear();
        try (var l = ExtractionLedger.external()) {
            assertEquals(8, l.reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 8, player).getCount());
            assertTrue(l.commitToEndpoint(null, player));
        }
        assertTrue(inventory.getItem(9).isEmpty()); assertTrue(clientInventory.getItem(9).isEmpty());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void inventorySyncMustNotBroadcastTheInactiveInventoryMenusCursor(boolean fullSync) {
        inventoryMenu.setRemoteCarried(new ItemStack(Items.DIAMOND));
        player.containerMenu.setCarried(new ItemStack(Items.EMERALD, 3)); player.containerMenu.sendAllDataToRemote();
        assertEquals(3, clientCarried.getCount()); slotPackets.clear();
        if (fullSync) PlayerUtils.broadcastInventoryChanges(player); else PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT));
        assertTrue(clientCarried.is(Items.EMERALD)); assertEquals(3, clientCarried.getCount());
        assertTrue(slotPackets.stream().noneMatch(p -> p.getContainerId() == -1));
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void inactiveInventoryMenuCannotCreateAGhostCursorStack(boolean fullSync) {
        inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 5)); assertTrue(player.containerMenu.getCarried().isEmpty());
        if (fullSync) PlayerUtils.broadcastInventoryChanges(player); else PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT));
        assertTrue(clientCarried.isEmpty());
    }
    @Test void broadcastsTheInventoryMenusCursorWhenItIsActuallyActive() {
        player.containerMenu = inventoryMenu; clientMenu = clientInventoryMenu; inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 5));
        PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT));
        assertTrue(clientCarried.is(Items.DIAMOND)); assertEquals(5, clientCarried.getCount()); assertInventoriesMatch();
    }
    @Test void stillSyncsChangesToTheActiveMenusCursor() {
        player.containerMenu.setCarried(new ItemStack(Items.EMERALD, 3)); PlayerUtils.broadcastInventoryChanges(player);
        assertTrue(clientCarried.is(Items.EMERALD)); assertEquals(3, clientCarried.getCount());
    }
    @Test void deferredSyncUsesTheLatestInventoryInsteadOfTheDeliveredSnapshot() {
        PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 8)); inventory.removeItem(0, 8); slotPackets.clear();
        PlayerUtils.flushDeferredInventorySync(player);
        assertTrue(clientInventory.getItem(0).isEmpty()); assertTrue(slotPackets.stream().anyMatch(p -> p.getSlot() == 0 && p.getItem().isEmpty()));
        slotPackets.clear(); PlayerUtils.flushDeferredInventorySync(player); assertTrue(slotPackets.isEmpty());
    }
    @Test void deferredSyncSurvivesSwitchingToAChestMenu() {
        PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 8));
        player.containerMenu = ChestMenu.threeRows(8, inventory); clientMenu = ChestMenu.threeRows(8, clientInventory);
        player.containerMenu.setSynchronizer(new TestSynchronizer()); inventory.getItem(0).shrink(3); slotPackets.clear();
        PlayerUtils.flushDeferredInventorySync(player);
        assertEquals(5, clientInventory.getItem(0).getCount()); assertEquals(5, clientMenu.getSlot(54).getItem().getCount());
    }
    @Test void deferredSyncDoesNotSendPacketsAfterDisconnect() {
        PlayerUtils.insertIntoPlayerInventory(player, new ItemStack(Items.IRON_INGOT, 8)); when(player.hasDisconnected()).thenReturn(true); slotPackets.clear();
        PlayerUtils.flushDeferredInventorySync(player); assertTrue(slotPackets.isEmpty());
        when(player.hasDisconnected()).thenReturn(false); PlayerUtils.flushDeferredInventorySync(player); assertTrue(slotPackets.isEmpty());
    }

    private void fillMain() { for (int s = 0; s < inventory.items.size(); s++) inventory.setItem(s, new ItemStack(Items.COBBLESTONE, 64)); }
    private Level loadedLevel() {
        Level l = mock(Level.class); when(player.level()).thenReturn(l); when(player.blockPosition()).thenReturn(BlockPos.ZERO); when(l.hasChunkAt(BlockPos.ZERO)).thenReturn(true); return l;
    }
    private MockedConstruction<ItemEntity> mockDrops() {
        return mockConstruction(ItemEntity.class, (d, ctx) -> {
            assertEquals(player.level(), ctx.arguments().get(0)); assertEquals(player.getX(), ctx.arguments().get(1));
            assertEquals(player.getY() + 0.5, ctx.arguments().get(2)); assertEquals(player.getZ(), ctx.arguments().get(3));
            when(d.getItem()).thenReturn((ItemStack) ctx.arguments().get(4));
        });
    }
    private void assertInventoriesMatch() {
        for (int s = 0; s < inventory.getContainerSize(); s++) assertTrue(ItemStack.matches(inventory.getItem(s), clientInventory.getItem(s)), "slot " + s);
    }
    private void receive(Packet<?> packet) {
        if (packet instanceof ClientboundContainerSetSlotPacket sp) {
            slotPackets.add(sp); int cid = sp.getContainerId();
            if (cid == ClientboundContainerSetSlotPacket.PLAYER_INVENTORY) clientInventory.setItem(sp.getSlot(), sp.getItem().copy());
            else if (cid == -1) clientCarried = sp.getItem().copy();
            else if (cid == clientMenu.containerId) clientMenu.setItem(sp.getSlot(), sp.getStateId(), sp.getItem().copy());
            else if (cid == 0 && InventoryMenu.isHotbarSlot(sp.getSlot())) clientInventory.setItem(sp.getSlot() - 36, sp.getItem().copy());
        } else if (packet instanceof ClientboundContainerSetContentPacket c) {
            if (c.getContainerId() == 0) { clientInventoryMenu.initializeContents(c.getStateId(), c.getItems(), c.getCarriedItem()); if (clientMenu == clientInventoryMenu) clientCarried = c.getCarriedItem().copy(); }
            else if (clientMenu != null && c.getContainerId() == clientMenu.containerId) { clientMenu.initializeContents(c.getStateId(), c.getItems(), c.getCarriedItem()); clientCarried = c.getCarriedItem().copy(); }
        }
    }
    private final class TestSynchronizer implements ContainerSynchronizer {
        @Override public void sendInitialData(AbstractContainerMenu m, NonNullList<ItemStack> items, ItemStack c, int[] d) { receive(new ClientboundContainerSetContentPacket(m.containerId, m.incrementStateId(), items, c)); }
        @Override public void sendSlotChange(AbstractContainerMenu m, int s, ItemStack st) { receive(new ClientboundContainerSetSlotPacket(m.containerId, m.incrementStateId(), s, st)); }
        @Override public void sendCarriedChange(AbstractContainerMenu m, ItemStack st) { receive(new ClientboundContainerSetSlotPacket(-1, m.incrementStateId(), -1, st)); }
        @Override public void sendDataChange(AbstractContainerMenu m, int id, int v) {}
    }
    private static final class MenuWithoutInventory extends AbstractContainerMenu {
        MenuWithoutInventory(int id) { super(null, id); }
        @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player p) { return true; }
    }
}
