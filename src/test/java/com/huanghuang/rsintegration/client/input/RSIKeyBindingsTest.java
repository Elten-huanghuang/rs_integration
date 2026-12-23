package com.huanghuang.rsintegration.client.input;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.feature.curios.client.CuriosHover;
import com.huanghuang.rsintegration.feature.curios.client.CuriosSlotSearch;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.AltarBinding;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.ExplicitMachineBindingPacket;
import com.huanghuang.rsintegration.network.binding.IBindingHook;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.platform.InputConstants;
import mezz.jei.api.runtime.IIngredientFilter;
import mezz.jei.api.runtime.IIngredientListOverlay;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.mockito.MockedStatic;
import top.theillusivec4.curios.common.inventory.CurioSlot;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RSIKeyBindingsTest extends BootstrapTest {
    private static final BlockPos MACHINE = new BlockPos(3, 64, 5);
    private final List<ExplicitMachineBindingPacket> requests = new ArrayList<>();
    private Minecraft minecraft;
    private LocalPlayer player;
    private KeyMapping previousKey;
    private MockedStatic<AltarBindingRegistry> registry;
    private BindingEventHandler.MachineBindingTarget target;
    private List<BindingEventHandler.MachineBindingTarget> targets;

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
        previousKey = RSIKeyBindings.KEY_BIND_MACHINE;
        RSIKeyBindings.KEY_BIND_MACHINE = mock(KeyMapping.class);
        minecraft = mock(Minecraft.class);
        player = mock(LocalPlayer.class);
        minecraft.player = player;
        minecraft.hitResult = new BlockHitResult(Vec3.atCenterOf(MACHINE), Direction.UP, MACHINE, false);
        ItemStack connector = new ItemStack(Items.APPLE);
        when(player.getMainHandItem()).thenReturn(connector);
        when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(connector);
        when(player.getItemInHand(InteractionHand.OFF_HAND)).thenReturn(ItemStack.EMPTY);
        registry = mockStatic(AltarBindingRegistry.class);
        IBindingHook hook = mock(IBindingHook.class);
        when(hook.createBinding(connector)).thenReturn(Optional.of(new AltarBinding(
                AltarBinding.RS_NETWORK, Component.literal("test"), new CompoundTag())));
        registry.when(() -> AltarBindingRegistry.findHook(connector)).thenReturn(Optional.of(hook));
        Field targetField = BindingEventHandler.class.getDeclaredField("TARGETS");
        targetField.setAccessible(true);
        targets = (List<BindingEventHandler.MachineBindingTarget>) targetField.get(null);
        target = new BindingEventHandler.MachineBindingTarget("minecraft", ModType.CUSTOM_GUI,
                RSIntegrationConfig.ENABLE_BINDING, List.of(), List.of("minecraft:stone"),
                "test", true);
        targets.add(target);
        Level level = mock(Level.class);
        when(player.level()).thenReturn(level);
        when(level.getBlockState(MACHINE)).thenReturn(Blocks.STONE.defaultBlockState());
    }

    @AfterEach
    void tearDown() {
        if (targets != null) targets.remove(target);
        if (registry != null) registry.close();
        RSIKeyBindings.KEY_BIND_MACHINE = previousKey;
        RSIntegrationConfig.COMMON_SPEC.setConfig(null);
    }

    @Test
    void altClickConsumesThePressAndReleaseDoesNotSendAnotherRequest() {
        when(RSIKeyBindings.KEY_BIND_MACHINE.isActiveAndMatches(any())).thenReturn(true);
        InputEvent.MouseButton.Pre press = input(GLFW.GLFW_PRESS);
        RSIKeyBindings.handleBindingMouseInput(press, minecraft, requests::add);
        RSIKeyBindings.handleBindingMouseInput(input(GLFW.GLFW_RELEASE), minecraft, requests::add);

        assertEquals(List.of(new ExplicitMachineBindingPacket(MACHINE, InteractionHand.MAIN_HAND)), requests);
        verify(press).setCanceled(true);
    }

    @Test
    void shiftClickUsesOneConsumedRequestEvenWithTwoTerminalsInHand() {
        when(player.isShiftKeyDown()).thenReturn(true);
        ItemStack connector = player.getMainHandItem();
        when(player.getItemInHand(InteractionHand.OFF_HAND)).thenReturn(connector);
        InputEvent.MouseButton.Pre press = input(GLFW.GLFW_PRESS);
        RSIKeyBindings.handleBindingMouseInput(press, minecraft, requests::add);

        assertEquals(1, requests.size());
        assertEquals(InteractionHand.MAIN_HAND, requests.get(0).hand());
        verify(press).setCanceled(true);
    }

    @Test
    void offhandTerminalUsesTheOffhandInItsSingleRequest() {
        when(RSIKeyBindings.KEY_BIND_MACHINE.isActiveAndMatches(any())).thenReturn(true);
        ItemStack connector = player.getMainHandItem();
        when(player.getMainHandItem()).thenReturn(ItemStack.EMPTY);
        when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(ItemStack.EMPTY);
        when(player.getItemInHand(InteractionHand.OFF_HAND)).thenReturn(connector);

        InputEvent.MouseButton.Pre press = input(GLFW.GLFW_PRESS);
        RSIKeyBindings.handleBindingMouseInput(press, minecraft, requests::add);

        assertEquals(List.of(new ExplicitMachineBindingPacket(MACHINE, InteractionHand.OFF_HAND)), requests);
        verify(press).setCanceled(true);
    }

    @Test
    void bdTerminalKeepsItsNativeShiftAction() {
        when(player.isShiftKeyDown()).thenReturn(true);
        ItemStack connector = player.getMainHandItem();
        IBindingHook hook = mock(IBindingHook.class);
        when(hook.createBinding(connector)).thenReturn(Optional.of(new AltarBinding(
                AltarBinding.BD_NETWORK, Component.literal("test"), new CompoundTag())));
        registry.when(() -> AltarBindingRegistry.findHook(connector)).thenReturn(Optional.of(hook));
        InputEvent.MouseButton.Pre press = input(GLFW.GLFW_PRESS);

        RSIKeyBindings.handleBindingMouseInput(press, minecraft, requests::add);

        assertTrue(requests.isEmpty());
        verify(press, never()).setCanceled(true);
    }

    @Test
    void separateIntentionalClicksStillSendSeparateToggleRequests() {
        when(RSIKeyBindings.KEY_BIND_MACHINE.isActiveAndMatches(any())).thenReturn(true);
        RSIKeyBindings.handleBindingMouseInput(input(GLFW.GLFW_PRESS), minecraft, requests::add);
        RSIKeyBindings.handleBindingMouseInput(input(GLFW.GLFW_RELEASE), minecraft, requests::add);
        RSIKeyBindings.handleBindingMouseInput(input(GLFW.GLFW_PRESS), minecraft, requests::add);
        assertEquals(2, requests.size());
    }

    @Test
    void ordinaryRightClickAndShiftClickOnOtherBlocksRemainNative() {
        InputEvent.MouseButton.Pre ordinary = input(GLFW.GLFW_PRESS);
        RSIKeyBindings.handleBindingMouseInput(ordinary, minecraft, requests::add);
        when(player.isShiftKeyDown()).thenReturn(true);
        when(player.level().getBlockState(MACHINE)).thenReturn(Blocks.DIRT.defaultBlockState());
        InputEvent.MouseButton.Pre otherBlock = input(GLFW.GLFW_PRESS);
        RSIKeyBindings.handleBindingMouseInput(otherBlock, minecraft, requests::add);

        assertTrue(requests.isEmpty());
        verify(ordinary, never()).setCanceled(true);
        verify(otherBlock, never()).setCanceled(true);
    }

    @Nested
    class CuriosSearch {
        private final AbstractContainerScreen<?> screen = mock(AbstractContainerScreen.class);
        private final CurioSlot slot = mock(CurioSlot.class);
        private final ItemStackHandler stacks = new ItemStackHandler(3);
        private final KeyMapping binding = mock(KeyMapping.class);
        private final IIngredientFilter filter = mock(IIngredientFilter.class);
        private final IIngredientListOverlay overlay = mock(IIngredientListOverlay.class);
        private final CuriosSlotSearch search = new CuriosSlotSearch(binding);
        private MockedStatic<RecipeBrowserBridge> browser;
        private MockedStatic<I18n> translations;

        @BeforeEach
        void prepareSlot() {
            when(screen.getSlotUnderMouse()).thenReturn(slot);
            when(slot.getIdentifier()).thenReturn("ring");
            when(slot.getItemHandler()).thenReturn(stacks);
            IJeiRuntime runtime = mock(IJeiRuntime.class);
            when(runtime.getIngredientFilter()).thenReturn(filter);
            when(runtime.getIngredientListOverlay()).thenReturn(overlay);
            browser = mockStatic(RecipeBrowserBridge.class);
            browser.when(RecipeBrowserBridge::getJeiRuntime).thenReturn(runtime);
            translations = mockStatic(I18n.class);
            translations.when(() -> I18n.get("curios.tooltip.slot")).thenReturn("栏位:");
            translations.when(() -> I18n.get("curios.identifier.ring")).thenReturn("戒指");
        }

        @AfterEach
        void closeMocks() {
            translations.close();
            browser.close();
        }

        @Test
        void removingExtraHeadSlotsClearsTheHoverBeforeTooltipReadsTheStack() {
            class InventoryScreen extends AbstractContainerScreen<AbstractContainerMenu> {
                InventoryScreen() {
                    super(mock(AbstractContainerMenu.class), mock(Inventory.class), Component.empty());
                }

                void hover(Slot slot) { hoveredSlot = slot; }

                @Override
                protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {}
            }
            var inventory = new InventoryScreen();
            when(slot.getIdentifier()).thenReturn("head");
            when(slot.getSlotIndex()).thenReturn(1);
            ((Slot) slot).index = 42;
            inventory.hover(slot);
            assertSame(slot, CuriosHover.current(inventory));
            assertSame(slot, inventory.getSlotUnderMouse());

            stacks.setSize(1);
            minecraft.screen = inventory;
            try (var client = mockStatic(Minecraft.class)) {
                client.when(Minecraft::getInstance).thenReturn(minecraft);
                CuriosHover.onRenderTick(new TickEvent.RenderTickEvent(TickEvent.Phase.START, 0));
            }
            assertNull(inventory.getSlotUnderMouse());
            verify(slot, never()).hasItem();
            verify(slot, never()).getItem();

            when(slot.getSlotIndex()).thenReturn(0);
            inventory.hover(slot);
            assertSame(slot, CuriosHover.current(inventory));
            var ordinary = mock(Slot.class);
            inventory.hover(ordinary);
            assertNull(CuriosHover.current(inventory));
            assertSame(ordinary, inventory.getSlotUnderMouse());
        }

        @Test
        void shortcutSkipsRemovedSlotBeforeReadingItsContents() {
            var click = mock(ScreenEvent.MouseButtonPressed.Pre.class);
            when(click.getScreen()).thenReturn(screen);
            when(binding.isActiveAndMatches(any())).thenReturn(true);
            stacks.setSize(0);
            search.onMousePressed(click);
            verify(slot, never()).hasItem();
            verifyNoInteractions(filter);
            verify(click, never()).setCanceled(true);
        }

        @Test
        void onlyEmptyCurioSlotConsumesMatchingClick() {
            var click = mock(ScreenEvent.MouseButtonPressed.Pre.class);
            when(click.getScreen()).thenReturn(screen);
            when(click.getButton()).thenReturn(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            search.onMousePressed(click);
            when(binding.isActiveAndMatches(InputConstants.Type.MOUSE.getOrCreate(GLFW.GLFW_MOUSE_BUTTON_RIGHT)))
                    .thenReturn(true);
            when(slot.hasItem()).thenReturn(true);
            search.onMousePressed(click);
            when(screen.getSlotUnderMouse()).thenReturn(mock(Slot.class));
            search.onMousePressed(click);
            verifyNoInteractions(filter);
            verify(click, never()).setCanceled(true);

            when(screen.getSlotUnderMouse()).thenReturn(slot);
            when(slot.hasItem()).thenReturn(false);
            search.onMousePressed(click);
            verify(filter).setFilterText("栏位: 戒指");
            verify(click).setCanceled(true);
        }

        @Test
        void reboundKeyboardShortcutRespectsJeiTypingAndRuntimeAvailability() {
            var key = mock(ScreenEvent.KeyPressed.Pre.class);
            when(key.getScreen()).thenReturn(screen);
            when(key.getKeyCode()).thenReturn(GLFW.GLFW_KEY_G);
            when(binding.isActiveAndMatches(InputConstants.getKey(GLFW.GLFW_KEY_G, 0))).thenReturn(true);
            when(overlay.hasKeyboardFocus()).thenReturn(true, false);
            search.onKeyPressed(key);
            verifyNoInteractions(filter);
            search.onKeyPressed(key);
            browser.when(RecipeBrowserBridge::getJeiRuntime).thenReturn(null);
            search.onKeyPressed(key);
            verify(filter).setFilterText("栏位: 戒指");
            verify(key).setCanceled(true);
        }
    }

    private static InputEvent.MouseButton.Pre input(int action) {
        InputEvent.MouseButton.Pre event = mock(InputEvent.MouseButton.Pre.class);
        when(event.getButton()).thenReturn(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        when(event.getAction()).thenReturn(action);
        return event;
    }
}
