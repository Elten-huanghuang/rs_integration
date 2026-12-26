package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.machine.MachineInteractionCheckEvent;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BindingInteractionTest extends BootstrapTest {
    private static final BlockPos MACHINE = new BlockPos(3, 64, 5);
    private ServerPlayer player;
    private ServerLevel level;
    private ItemStack connector;
    private MachineBindingSavedData data;
    private BindingEventHandler.MachineBindingTarget target;
    private List<BindingEventHandler.MachineBindingTarget> targets;
    private MockedStatic<ModList> mods;
    private MockedStatic<ServerLifecycleHooks> lifecycle;
    private MockedStatic<MachineBindingSavedData> saved;
    private MockedStatic<MachineFavoritesSavedData> favorites;
    private MockedStatic<AltarBindingRegistry> registry;
    private MockedStatic<RSIntegrationNetwork> networks;
    private MockedStatic<MachineBindingSyncBridge> sync;

    @BeforeAll
    static void initializeModContext() {
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(config);
        RSIntegrationConfig.COMMON_SPEC.setConfig(config);
        ModList modList = mock(ModList.class);
        when(modList.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(true);
        mods = mockStatic(ModList.class);
        mods.when(ModList::get).thenReturn(modList);
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getBlockState(MACHINE)).thenReturn(Blocks.STONE.defaultBlockState());
        player = mock(ServerPlayer.class);
        Field serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.level()).thenReturn(level);
        when(player.isShiftKeyDown()).thenReturn(true);
        when(player.getInventory()).thenReturn(new Inventory(player));
        connector = new ItemStack(Items.APPLE);
        when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(connector);
        lifecycle = mockStatic(ServerLifecycleHooks.class);
        lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
        data = new MachineBindingSavedData();
        saved = mockStatic(MachineBindingSavedData.class);
        saved.when(() -> MachineBindingSavedData.get(server)).thenReturn(data);
        saved.when(() -> MachineBindingSavedData.peek(server)).thenReturn(data);
        favorites = mockStatic(MachineFavoritesSavedData.class);
        favorites.when(() -> MachineFavoritesSavedData.get(server))
                .thenReturn(mock(MachineFavoritesSavedData.class));
        registry = mockStatic(AltarBindingRegistry.class);
        IBindingHook hook = mock(IBindingHook.class);
        when(hook.createBinding(connector)).thenReturn(Optional.of(new AltarBinding(
                AltarBinding.RS_NETWORK, Component.literal("test"), new CompoundTag())));
        registry.when(() -> AltarBindingRegistry.findHook(connector)).thenReturn(Optional.of(hook));
        networks = mockStatic(RSIntegrationNetwork.class);
        sync = mockStatic(MachineBindingSyncBridge.class);
        Field targetField = BindingEventHandler.class.getDeclaredField("TARGETS");
        targetField.setAccessible(true);
        targets = (List<BindingEventHandler.MachineBindingTarget>) targetField.get(null);
        target = new BindingEventHandler.MachineBindingTarget("minecraft", ModType.CUSTOM_GUI,
                RSIntegrationConfig.ENABLE_BINDING, List.of(Blocks.STONE.getClass().getName()),
                "test", true);
        targets.add(target);
    }

    @AfterEach
    void tearDown() {
        if (targets != null) targets.remove(target);
        if (sync != null) sync.close();
        if (networks != null) networks.close();
        if (registry != null) registry.close();
        if (favorites != null) favorites.close();
        if (saved != null) saved.close();
        if (lifecycle != null) lifecycle.close();
        if (mods != null) mods.close();
        RSIntegrationConfig.COMMON_SPEC.setConfig(null);
    }

    @Test
    void bindingConsumesTheNativeInteractionInsteadOfFallingThroughToOtherHand() {
        PlayerInteractEvent.RightClickBlock event = mock(PlayerInteractEvent.RightClickBlock.class);
        when(event.getEntity()).thenReturn(player);
        when(event.getLevel()).thenReturn(level);
        when(event.getPos()).thenReturn(MACHINE);
        when(event.getHand()).thenReturn(InteractionHand.MAIN_HAND);

        BindingEventHandler.onRightClickBlock(event);

        assertBound();
        verify(event).setCancellationResult(InteractionResult.CONSUME);
        verify(event).setCanceled(true);
    }

    @Test
    void legacyImportIsExplicitAndRepeatedQueriesLeaveBothStoresUntouched() {
        var tag = connector.getOrCreateTag();
        tag.putString("aec_bound_dim", Level.OVERWORLD.location().toString());
        tag.putInt("aec_bound_x", MACHINE.getX());
        tag.putInt("aec_bound_y", MACHINE.getY());
        tag.putInt("aec_bound_z", MACHINE.getZ());
        tag.putString("aec_bound_block", "stone");
        var legacy = tag.copy();
        assertFalse(BindingStorage.removeBinding(null, connector, Level.OVERWORLD.location(), MACHINE));
        assertTrue(BindingStorage.getBindings(player.server, connector).isEmpty());
        assertEquals(legacy, connector.getTag());
        MachineBindingService.prepareHeldBook(player, connector);
        var book = MachineBindingService.bookId(connector);
        var endpoints = data.endpoints(book);
        assertEquals(1, endpoints.size());
        assertFalse(connector.getTag().contains("aec_bound_x"));
        data.setDirty(false);
        MachineBindingService.prepareHeldBook(player, connector);
        assertEquals(book, MachineBindingService.bookId(connector));
        assertEquals(endpoints, data.endpoints(book));
        assertEquals(1, BindingStorage.getBindings(player.server, connector).size());
        assertFalse(data.isDirty());
    }

    @Test
    void remotePermissionProbeWhileSneakingCannotUnbindTheMachine() {
        BindingEventHandler.handleExplicitBind(player, MACHINE, InteractionHand.MAIN_HAND);
        assertBound();
        MachineEndpointId endpoint = MachineBindingService.endpointId(
                player.server, connector, Level.OVERWORLD.location(), MACHINE);
        clearInvocations(player);

        BindingEventHandler.onRightClickBlock(new MachineInteractionCheckEvent(player, MACHINE));

        assertBound();
        assertEquals(endpoint, MachineBindingService.endpointId(
                player.server, connector, Level.OVERWORLD.location(), MACHINE));
        verify(player, never()).displayClientMessage(any(), anyBoolean());
    }

    @Test
    void permissionProbeCanStillBeCanceledByProtectionHandlers() {
        MachineInteractionCheckEvent event = new MachineInteractionCheckEvent(player, MACHINE);
        assertInstanceOf(PlayerInteractEvent.RightClickBlock.class, event);
        assertTrue(event.isCancelable());
        event.setCanceled(true);
        assertTrue(event.isCanceled());
    }

    @Test
    void intentionalUnbindThenRebindWorksWithTheSameTerminalBook() {
        BindingEventHandler.handleExplicitBind(player, MACHINE, InteractionHand.MAIN_HAND);
        assertBound();
        UUID book = MachineBindingService.bookId(connector);
        BindingEventHandler.handleExplicitBind(player, MACHINE, InteractionHand.MAIN_HAND);
        assertFalse(BindingStorage.hasBinding(player.server, connector, Level.OVERWORLD.location(), MACHINE));
        assertEquals(0, data.size(book));

        BindingEventHandler.handleExplicitBind(player, MACHINE, InteractionHand.MAIN_HAND);

        assertBound();
        assertEquals(book, MachineBindingService.bookId(connector));
        assertEquals(1, data.size(book));
    }

    private void assertBound() {
        assertTrue(BindingStorage.hasBinding(player.server, connector, Level.OVERWORLD.location(), MACHINE));
        assertNotNull(MachineBindingService.bookId(connector));
        assertEquals(1, data.size(MachineBindingService.bookId(connector)));
    }

    @Nested
    class InscriptionTableRootResolutionTests {
        @Test
        void leftHalfResolvesToRightRootAcrossAllHorizontalFacings() {
            ResourceLocation blockKey = ForgeRegistries.BLOCKS.getKey(Blocks.CHEST);
            for (Direction facing : Direction.Plane.HORIZONTAL) {
                BlockPos rightPos = new BlockPos(481, 63, -296);
                // 与铁魔法 InscriptionTableBlock.setPlacedBy 一致：LEFT 位于 RIGHT 的 facing.getClockWise() 方向。
                BlockPos leftPos = rightPos.relative(facing.getClockWise());
                BlockState rightState = Blocks.CHEST.defaultBlockState()
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                        .setValue(BlockStateProperties.CHEST_TYPE, ChestType.RIGHT);
                BlockState leftState = Blocks.CHEST.defaultBlockState()
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                        .setValue(BlockStateProperties.CHEST_TYPE, ChestType.LEFT);
                ServerLevel testLevel = mock(ServerLevel.class);
                when(testLevel.getBlockState(rightPos)).thenReturn(rightState);
                when(testLevel.getBlockState(leftPos)).thenReturn(leftState);

                assertEquals(rightPos, BindingEventHandler.resolveInscriptionTableRootPos(testLevel, leftPos, blockKey),
                        "facing=" + facing + " 时左半格应归并到右半格主坐标");
                assertEquals(rightPos, BindingEventHandler.resolveInscriptionTableRootPos(testLevel, rightPos, blockKey),
                        "facing=" + facing + " 时右半格应保持为主坐标");
            }
        }

        @Test
        void adjacentTableWithDifferentFacingOrSamePartIsNotMerged() {
            ResourceLocation blockKey = ForgeRegistries.BLOCKS.getKey(Blocks.CHEST);
            BlockPos leftPos = new BlockPos(481, 63, -297);
            BlockPos neighbourPos = leftPos.relative(Direction.NORTH.getCounterClockWise());
            BlockState leftNorth = Blocks.CHEST.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(BlockStateProperties.CHEST_TYPE, ChestType.LEFT);
            BlockState neighbourSouthRight = Blocks.CHEST.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH)
                    .setValue(BlockStateProperties.CHEST_TYPE, ChestType.RIGHT);
            ServerLevel testLevel = mock(ServerLevel.class);
            when(testLevel.getBlockState(leftPos)).thenReturn(leftNorth);
            when(testLevel.getBlockState(neighbourPos)).thenReturn(neighbourSouthRight);

            assertEquals(leftPos, BindingEventHandler.resolveInscriptionTableRootPos(testLevel, leftPos, blockKey));

            BlockState neighbourNorthLeft = Blocks.CHEST.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(BlockStateProperties.CHEST_TYPE, ChestType.LEFT);
            when(testLevel.getBlockState(neighbourPos)).thenReturn(neighbourNorthLeft);
            assertEquals(leftPos, BindingEventHandler.resolveInscriptionTableRootPos(testLevel, leftPos, blockKey));
        }
    }
}
