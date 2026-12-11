package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;

import com.huanghuang.rsintegration.network.binding.MachineBindingService.PlayerEndpoint;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MachineBindingInfoFactoryTest extends BootstrapTest {
    @Test
    void mapsEndpointWithStableEndpointIdentity() {
        UUID bookId = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        PlayerEndpoint endpoint = new PlayerEndpoint(
                bookId, ResourceLocation.tryParse("minecraft:stone"),
                endpointId,
                new BindingStorage.BindingEntry(
                        ResourceLocation.tryParse("minecraft:overworld"),
                        new BlockPos(4, 5, 6), "block.minecraft.stone",
                        "minecraft:stone", ItemStack.EMPTY),
                17L);

        BindingInfo info = MachineBindingInfoFactory.fromEndpoint(
                endpoint, null);

        assertEquals("minecraft:stone", info.itemKey());
        assertEquals(bookId, info.bindingBookId());
        assertEquals(endpointId, info.endpointId());
        assertEquals("block.minecraft.stone", info.displayName());
    }

    @Test
    void backendSpecificItemKeyOverridesSourceItem() {
        PlayerEndpoint endpoint = new PlayerEndpoint(
                UUID.randomUUID(), ResourceLocation.tryParse("refinedstorage:grid"),
                MachineEndpointId.create(),
                new BindingStorage.BindingEntry(
                        ResourceLocation.tryParse("minecraft:overworld"),
                        BlockPos.ZERO, "block.minecraft.stone",
                        "minecraft:stone", ItemStack.EMPTY),
                1L);

        BindingInfo info = MachineBindingInfoFactory.fromEndpoint(
                endpoint, "beyonddimensions:net_terminal_item");

        assertEquals("beyonddimensions:net_terminal_item", info.itemKey());
    }

    @Test
    void preservesDynamicMachineNameFromDisplayStack() {
        ItemStack displayStack = new ItemStack(Items.STONE);
        displayStack.setHoverName(Component.literal("自定义机器"));
        PlayerEndpoint endpoint = new PlayerEndpoint(
                UUID.randomUUID(), ResourceLocation.tryParse("minecraft:stone"),
                MachineEndpointId.create(),
                new BindingStorage.BindingEntry(
                        ResourceLocation.tryParse("minecraft:overworld"),
                        BlockPos.ZERO, "block.minecraft.stone",
                        "minecraft:stone", displayStack),
                1L);

        BindingInfo info = MachineBindingInfoFactory.fromEndpoint(endpoint, null);

        assertEquals("自定义机器", info.displayName());
        assertEquals("自定义机器", BindingEventHandler.resolveBlockName(
                info.blockKey(), info.blockRegKey(), info.displayStack()).getString());
    }

    @Test
    void bindingLookupEntryIsProjectedFromTheSameSyncedIdentity() {
        BindingInfo info = new BindingInfo(
                "example:terminal",
                ResourceLocation.tryParse("minecraft:overworld"),
                new BlockPos(7, 8, 9),
                "example||block.example.machine",
                "Machine", "example:machine", ItemStack.EMPTY);

        BindingStorage.BindingEntry entry =
                MachineBindingInfoFactory.toEntry(info);

        assertEquals(info.dim(), entry.dim());
        assertEquals(info.pos(), entry.pos());
        assertEquals(info.blockKey(), entry.blockKey());
        assertEquals(info.blockRegKey(), entry.blockRegKey());
        assertEquals(info.displayStack(), entry.displayStack());
    }

    @Test
    void customNameSurvivesEndpointAndCacheProjection() {
        PlayerEndpoint endpoint = new PlayerEndpoint(
                UUID.randomUUID(), ResourceLocation.tryParse("minecraft:stone"),
                MachineEndpointId.create(),
                new BindingStorage.BindingEntry(
                        ResourceLocation.tryParse("minecraft:overworld"),
                        BlockPos.ZERO, "block.minecraft.stone", "minecraft:stone",
                        new ItemStack(Items.STONE), "一楼机器"), 1L);

        BindingInfo info = MachineBindingInfoFactory.fromEndpoint(endpoint, null);

        assertEquals("一楼机器", info.customName());
        assertEquals("一楼机器", MachineBindingInfoFactory.toEntry(info).customName());
        assertEquals("一楼机器", info.withBookIds(UUID.randomUUID(), endpoint.endpointId()).customName());
        assertEquals("block.minecraft.stone", info.displayName());
    }
}
