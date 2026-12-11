package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.machine.bd.BeyondDimensionsMachineOperations;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class MachinePacketCodecTest extends BootstrapTest {
    @Test
    void roundTripsChunkHeaderAndStableEndpointId() {
        UUID bookId = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        BindingInfo binding = new BindingInfo(
                "example:terminal",
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(4, 65, -9),
                "block.example.machine",
                "Machine",
                "example:machine",
                null,
                bookId,
                endpointId, "北侧机器");
        RSBindingSyncPacket original =
                new RSBindingSyncPacket(List.of(binding), 42L, 1, 3);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        original.encode(buffer);
        RSBindingSyncPacket decoded = RSBindingSyncPacket.decode(buffer);

        assertEquals(42L, decoded.generation());
        assertEquals(1, decoded.chunkIndex());
        assertEquals(3, decoded.totalChunks());
        assertEquals(bookId, decoded.bindings().get(0).bindingBookId());
        assertEquals(endpointId, decoded.bindings().get(0).endpointId());
        assertEquals("北侧机器", decoded.bindings().get(0).customName());
    }

    @Test
    void dimensionAndPositionRoundTrip() {
        UnbindMachinePacket packet = new UnbindMachinePacket(
                new ResourceLocation("minecraft", "the_nether"),
                new BlockPos(-12345, 87, 654321));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        packet.encode(buffer);
        UnbindMachinePacket decoded = UnbindMachinePacket.decode(buffer);

        assertEquals(packet.dim(), decoded.dim());
        assertEquals(packet.pos(), decoded.pos());
    }

    @Test
    void renameRequestRoundTripsTheExactBindingAndResetName() {
        UUID bookId = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        for (String name : List.of("一楼熔炉", "")) {
            MachineRenamePacket packet = new MachineRenamePacket(bookId, endpointId, name);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                MachineRenamePacket.encode(packet, buffer);
                assertEquals(packet, MachineRenamePacket.decode(buffer));
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void roundTripsFavoritesAndAutomationBlocklist() {
        MachineFavoriteKey favorite = key(1);
        MachineFavoriteKey blocked = key(2);
        MachineFavoritesSyncPacket original =
                new MachineFavoritesSyncPacket(List.of(favorite), List.of(blocked));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        MachineFavoritesSyncPacket.encode(original, buffer);
        MachineFavoritesSyncPacket decoded = MachineFavoritesSyncPacket.decode(buffer);

        assertEquals(List.of(favorite), decoded.favorites());
        assertEquals(List.of(blocked), decoded.blocked());
    }

    @Test
    void roundTripsBoxSelectionKeysAndDesiredState() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        MachineFavoriteKey first = new MachineFavoriteKey(
                overworld, new BlockPos(1, 64, 2), "example||block.example.first");
        MachineFavoriteKey second = new MachineFavoriteKey(
                overworld, new BlockPos(3, 64, 4), "example||block.example.second");
        MachineAutomationBlockBatchPacket original =
                new MachineAutomationBlockBatchPacket(List.of(first, second), true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        MachineAutomationBlockBatchPacket.encode(original, buffer);
        MachineAutomationBlockBatchPacket decoded =
                MachineAutomationBlockBatchPacket.decode(buffer);

        assertEquals(List.of(first, second), decoded.keys());
        assertTrue(decoded.blocked());
    }

    @Test
    void collectRequestPreservesTheSelectedBinding() {
        MachineCollectPacket request = new MachineCollectPacket(
                ResourceLocation.parse("minecraft:overworld"), new BlockPos(1, 64, 2),
                UUID.randomUUID(), MachineEndpointId.create(), true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            request.encode(buffer);
            assertEquals(request, MachineCollectPacket.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void recipeOpenDoesNotPrefillFromRsWhenTheTargetHasABdBinding() {
        ServerPlayer player = mock(ServerPlayer.class);
        ModList mods = mock(ModList.class);
        ResourceLocation dim = ResourceLocation.parse("minecraft:overworld");
        BlockPos bdMachine = new BlockPos(1, 64, 2);
        BlockPos rsMachine = new BlockPos(3, 64, 4);
        try (var modList = mockStatic(ModList.class);
             var bdBindings = mockStatic(BeyondDimensionsMachineOperations.class)) {
            modList.when(ModList::get).thenReturn(mods);
            when(mods.isLoaded(ModIds.BEYOND_DIMENSIONS)).thenReturn(true);
            when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(true);
            bdBindings.when(() -> BeyondDimensionsMachineOperations.hasBinding(player, dim, bdMachine))
                    .thenReturn(true);

            assertFalse(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, bdMachine));
            assertTrue(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, rsMachine));
            when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(false);
            assertFalse(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, rsMachine));
        }
    }

    private static MachineFavoriteKey key(int index) {
        return new MachineFavoriteKey(new ResourceLocation("minecraft", "overworld"),
                new BlockPos(index, 64, -index), "block.example.machine_" + index);
    }
}
