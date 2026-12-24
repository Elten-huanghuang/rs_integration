package com.huanghuang.rsintegration.storage;
import com.huanghuang.rsintegration.storage.service.ContainerTransferLogic;

import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.feature.containertransfer.ContainerTransferProcessing;
import com.huanghuang.rsintegration.network.transfer.StoreAllPacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.SlotItemHandler;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerTransferLogicTest extends BootstrapTest {

    private static final String TETRA_WORKBENCH_MENU =
            "se.mickelus.tetra.blocks.workbench.WorkbenchContainer";

    @Nested
    class Settlement {
        private final ContainerTransferProcessing processing =
                new ContainerTransferProcessing(ItemStackUtils::sameSerializedIdentity);
        private final ItemStack original = new ItemStack(Items.IRON_INGOT, 8);
        private final ArrayList<ItemStack> recovered = new ArrayList<>();

        @Test
        void retainsExtractedItemsEvenWhenSlotSynchronouslyRefills() {
            var handler = new ItemStackHandler(1) {
                @Override
                protected void onContentsChanged(int slot) {
                    if (stacks.get(slot).isEmpty()) stacks.set(slot, original.copy());
                }
            };
            var slot = filledSlot(handler);
            ItemStack detached = processing.detach(slot, original, 8, recovered::add);

            assertEquals(8, detached.getCount());
            assertEquals(8, slot.getItem().getCount());
            assertTrue(recovered.isEmpty());
        }

        @Test
        void declinedExtractionReturnsItemsWithoutOverwritingReplacement() {
            var handler = new ItemStackHandler(1) {
                @Override
                protected void onContentsChanged(int slot) {
                    if (stacks.get(slot).isEmpty()) stacks.set(slot, new ItemStack(Items.GOLD_INGOT, 8));
                }
            };
            var slot = filledSlot(handler);
            ItemStack detached = processing.detach(slot, original, 8, recovered::add);

            assertFalse(processing.restore(slot, original, detached, recovered::add));
            assertTrue(slot.getItem().is(Items.GOLD_INGOT));
            assertEquals(8, recovered.get(0).getCount());
            assertTrue(recovered.get(0).is(Items.IRON_INGOT));
        }

        @Test
        void restoresShortExtractionToUnchangedSource() {
            var handler = new ItemStackHandler(1) {
                @Override
                public ItemStack extractItem(int slot, int amount, boolean simulate) {
                    return super.extractItem(slot, Math.min(amount, 2), simulate);
                }
            };
            var slot = filledSlot(handler);
            assertTrue(processing.detach(slot, original, 4, recovered::add).isEmpty());
            assertEquals(8, slot.getItem().getCount());
            assertTrue(recovered.isEmpty());
        }

        private SlotItemHandler filledSlot(ItemStackHandler handler) {
            handler.setStackInSlot(0, original.copy());
            return new SlotItemHandler(handler, 0, 0, 0);
        }

        @Test
        void rejectsReturnedCopyWhenOriginalSlotWasNotDebited() {
            var handler = new ItemStackHandler(1) {
                @Override
                public ItemStack extractItem(int slot, int amount, boolean simulate) {
                    return original.copyWithCount(amount);
                }
            };
            var slot = filledSlot(handler);

            assertTrue(processing.detach(slot, original, 8, recovered::add).isEmpty());
            assertEquals(8, slot.getItem().getCount());
            assertTrue(recovered.isEmpty());
        }

        @Test
        void doesNotRestoreSourceWhenDestinationMutatesButReturnsNoReceipt() {
            var slot = filledSlot(new ItemStackHandler(1));
            var stored = new ArrayList<ItemStack>();
            var audit = new ArrayList<ItemStack>();
            int inserted = processing.transfer(slot, original, offered -> {
                assertTrue(slot.getItem().isEmpty());
                stored.add(offered.copyWithCount(3));
                return Optional.empty();
            }, recovered::add, audit::add);

            assertEquals(-1, inserted);
            assertTrue(slot.getItem().isEmpty());
            assertTrue(recovered.isEmpty());
            assertEquals(3, stored.get(0).getCount());
            assertEquals(8, audit.get(0).getCount());
        }

        @Test
        void restoresOnlyConfirmedRemainderAfterPartialInsertion() {
            var slot = filledSlot(new ItemStackHandler(1));
            int inserted = processing.transfer(slot, original, offered -> Optional.of(offered.copyWithCount(5)),
                    recovered::add, stack -> { throw new AssertionError("Unexpected audit"); });
            assertEquals(3, inserted);
            assertEquals(5, slot.getItem().getCount());
            assertTrue(recovered.isEmpty());
        }
    }

    @Nested
    class WireOptions {
        @Test
        void preservesDestinationAndCombinedModifiersAcrossTheWire() {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var modifiers = Set.of(Modifier.SHIFT, Modifier.ALT, Modifier.SPACE);
                StoreAllPacket.encode(new StoreAllPacket(Target.SOPHISTICATED_BACKPACK, modifiers), buf);

                assertEquals(2, buf.readableBytes());
                assertEquals(1, buf.getUnsignedByte(0));
                assertEquals(0b10101, buf.getUnsignedByte(1));
                var decoded = StoreAllPacket.decode(buf);
                assertTrue(decoded.hasKnownOptions());
                assertEquals(Target.SOPHISTICATED_BACKPACK, decoded.target());
                assertEquals(modifiers, decoded.modifiers());
            } finally {
                buf.release();
            }
        }

        @Test
        void rejectsUnknownDestinationOrModifierBits() {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                buf.writeByte(0xFF).writeByte(0);
                buf.writeByte(0).writeByte(0x80);
                assertFalse(StoreAllPacket.decode(buf).hasKnownOptions());
                assertFalse(StoreAllPacket.decode(buf).hasKnownOptions());
            } finally {
                buf.release();
            }
        }
    }

    @Test
    void identifiesWrappedPlayerInventoryAtEndOfTetraWorkbenchMenu() {
        assertFalse(ContainerTransferLogic.isTetraWorkbenchPlayerSlot(
                TETRA_WORKBENCH_MENU, 3, 40));
        assertTrue(ContainerTransferLogic.isTetraWorkbenchPlayerSlot(
                TETRA_WORKBENCH_MENU, 4, 40));
        assertTrue(ContainerTransferLogic.isTetraWorkbenchPlayerSlot(
                TETRA_WORKBENCH_MENU, 39, 40));
    }

    @Test
    void doesNotApplyTetraSlotLayoutToOtherMenus() {
        assertFalse(ContainerTransferLogic.isTetraWorkbenchPlayerSlot(
                "net.minecraft.world.inventory.ChestMenu", 4, 40));
    }

    @Test
    void identifiesWrappedPlayerInventoryInTetraForgedContainer() {
        String menu = "se.mickelus.tetra.blocks.forged.container.ForgedContainerMenu";
        assertFalse(ContainerTransferLogic.isTetraWrappedPlayerSlot(menu, 161, 198));
        assertTrue(ContainerTransferLogic.isTetraWrappedPlayerSlot(menu, 162, 198));
        assertTrue(ContainerTransferLogic.isTetraWrappedPlayerSlot(menu, 197, 198));
    }

    @Test
    void recognizesFurnaceLikeMenus() {
        assertTrue(ContainerTransferLogic.isFurnaceLikeMenu(
                "net.minecraft.world.inventory.FurnaceMenu"));
        assertTrue(ContainerTransferLogic.isFurnaceLikeMenu(
                "example.machine.AlloySmelterContainer"));
        assertFalse(ContainerTransferLogic.isFurnaceLikeMenu(
                "net.minecraft.world.inventory.ChestMenu"));
    }

    @Test
    void blocksMenusWhoseStorageCanBeMountedByTheDestinationNetwork() {
        assertTrue(ContainerTransferLogic.isSelfNetworkStorageMenu(
                "com.refinedmods.refinedstorage.container.DiskDriveContainerMenu"));
        assertTrue(ContainerTransferLogic.isSelfNetworkStorageMenu(
                "com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer"));
        assertFalse(ContainerTransferLogic.isSelfNetworkStorageMenu(
                "net.minecraft.world.inventory.ChestMenu"));
    }

    @Test
    void blocksBeyondDimensionsStorageMenusWhenBdIsTheDestination() {
        assertTrue(ContainerTransferLogic.isBeyondDimensionsSelfStorageMenu(
                "com.wintercogs.beyonddimensions.common.menu.DimensionsNetMenu"));
        assertTrue(ContainerTransferLogic.isBeyondDimensionsSelfStorageMenu(
                "com.wintercogs.beyonddimensions.common.menu.DimensionsNetTerminalMenu"));
        assertTrue(ContainerTransferLogic.isBeyondDimensionsSelfStorageMenu(
                "com.wintercogs.beyonddimensions.common.menu.DimensionsCraftMenuTerminal"));
        assertFalse(ContainerTransferLogic.isBeyondDimensionsSelfStorageMenu(
                "com.wintercogs.beyonddimensions.common.menu.NetFurnaceMenu"));
        assertFalse(ContainerTransferLogic.isBeyondDimensionsSelfStorageMenu(
                "net.minecraft.world.inventory.ChestMenu"));
    }

    @Test
    void blocksBeyondDimensionsVirtualConfigurationMenus() {
        assertTrue(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.wintercogs.beyonddimensions.common.menu.NetFeederMenu"));
        assertTrue(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.wintercogs.beyonddimensions.common.menu.NetMagnetMenu"));
        assertTrue(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.wintercogs.beyonddimensions.common.menu.NetRestockerMenu"));
        assertFalse(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.wintercogs.beyonddimensions.common.menu.DimensionsNetTerminalMenu"));
        assertFalse(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.wintercogs.beyonddimensions.common.menu.DimensionsCraftMenuTerminal"));
        assertFalse(ContainerTransferLogic.isBeyondDimensionsVirtualMenu(
                "com.example.OtherMenu"));
    }

    @Test
    void recognizesBetterBeyondDimensionsVirtualSlotsInjectedIntoAnyMenu() {
        assertTrue(ContainerTransferLogic.isBetterBeyondDimensionsNetworkSlotClass(
                "net.xuwu.betterbeyonddimensions.common.NetworkStorageSlot"));
        assertFalse(ContainerTransferLogic.isBetterBeyondDimensionsNetworkSlotClass(
                "net.minecraft.world.inventory.Slot"));
    }

    @Test
    void identifiesSophisticatedBackpackUpgradeSlots() {
        assertTrue(ContainerTransferLogic.isUpgradeSlotClass(
                "net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase$StorageUpgradeSlot"));
        assertTrue(ContainerTransferLogic.isUpgradeSlotClass(
                "net.p3pp3rf1y.sophisticatedbackpacks.common.gui.BackpackContainer$BackpackUpgradeSlot"));
        assertFalse(ContainerTransferLogic.isUpgradeSlotClass(
                "net.minecraft.world.inventory.Slot"));
    }

    @Test
    void rejectsCommonFakeAndFilterSlotImplementations() {
        assertTrue(ContainerTransferLogic.isVirtualSlotClass(
                "net.p3pp3rf1y.sophisticatedcore.common.gui.IFilterSlot"));
        assertTrue(ContainerTransferLogic.isVirtualSlotClass(
                "example.menu.GhostSlot"));
        assertTrue(ContainerTransferLogic.isVirtualSlotClass(
                "example.menu.SlotPhantom"));
        assertTrue(ContainerTransferLogic.isVirtualSlotClass(
                "example.menu.TemplateSlot"));
        assertTrue(ContainerTransferLogic.isVirtualSlotClass(
                "example.menu.PreviewSlot"));
        assertFalse(ContainerTransferLogic.isVirtualSlotClass(
                "net.minecraft.world.inventory.Slot"));
        assertFalse(ContainerTransferLogic.isVirtualSlotClass(
                "example.menu.FluidInputSlot"));
    }

    @Test
    void rejectsVirtualBackingInventoriesWithoutBlockingRealContainers() {
        assertTrue(ContainerTransferLogic.isVirtualBackingClass(
                "example.menu.GhostInventory"));
        assertTrue(ContainerTransferLogic.isVirtualBackingClass(
                "example.menu.FakeItemHandler"));
        assertFalse(ContainerTransferLogic.isVirtualBackingClass(
                "net.minecraft.world.SimpleContainer"));
        assertFalse(ContainerTransferLogic.isVirtualBackingClass(
                "example.inventory.FilteredItemHandler"));
    }

    @Test
    void protectsOnlyFullyBoundRsNetworkUpgrades() {
        assertTrue(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "rs_integration:rs_magnet_upgrade", true, true));
        assertTrue(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "rs_integration:rs_pickup_upgrade", true, true));
        assertTrue(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "rs_integration:rs_refill_upgrade", true, true));
        assertTrue(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "rs_integration:rs_feeding_upgrade", true, true));
        assertFalse(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "rs_integration:rs_magnet_upgrade", true, false));
        assertFalse(ContainerTransferLogic.isProtectedBoundNetworkUpgrade(
                "minecraft:diamond", true, true));
    }
}
