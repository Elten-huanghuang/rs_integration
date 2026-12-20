package com.huanghuang.rsintegration.mixin.refinedstorage;


import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.rsdrag.RSDragQueue;
import com.huanghuang.rsintegration.feature.rsdrag.RSGridSwipePacket;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.feature.unifiedgrid.client.UnifiedGridClient;
import com.huanghuang.rsintegration.machine.client.MachineHub;
import com.huanghuang.rsintegration.machine.client.MachineHubInputHandler;
import com.huanghuang.rsintegration.machine.client.MachineTabHandler;
import com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeClient;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Mixin(value = GridScreen.class, remap = false)
public abstract class GridScreenMouseMixin {

    @Unique
    private boolean rsi$swipeActive;
    @Unique
    private final Set<UUID> rsi$swipedIds = new LinkedHashSet<>();
    @Unique
    private final List<ItemStack> rsi$swipedItems = new ArrayList<>();

    static {
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST,
                GridScreenMouseMixin::onMousePressedPre);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH,
                GridScreenMouseMixin::onMouseDraggedPre);
    }

    @Unique
    private static void onMousePressedPre(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof GridScreen screen)) return;
        if (screen.getGrid().getGridType() == GridType.PATTERN) return;
        if (MachineHubInputHandler.isConsumingInput()
                && MachineHub.isWithinBounds((int) event.getMouseX(), (int) event.getMouseY())) {
            MachineHubInputHandler.mouseClicked(event.getMouseX(), event.getMouseY(), event.getButton());
            event.setCanceled(true);
            return;
        }
        if (event.getButton() == 1 && Screen.hasShiftDown()
                && RsiItems.RS_VOID_UPGRADE != null) {
            Slot slot = screen.getSlotUnderMouse();
            if (slot != null && slot.getItem().is(RsiItems.RS_VOID_UPGRADE.get())) {
                int slotId = screen.getMenu().slots.indexOf(slot);
                if (slotId >= 0) {
                    VoidUpgradeClient.openMenuSlot(slotId, slot.getItem(), screen);
                    event.setCanceled(true);
                    return;
                }
            }
        }
    }

    @Unique
    private static void onMouseDraggedPre(ScreenEvent.MouseDragged.Pre event) {
        if (!(event.getScreen() instanceof GridScreen screen)) return;
        if (screen.getGrid().getGridType() == GridType.PATTERN) return;
        GridScreenMouseMixin self = (GridScreenMouseMixin) (Object) screen;
        if (!self.rsi$swipeActive) return;

        double relX = event.getMouseX() - screen.getGuiLeft();
        double relY = event.getMouseY() - screen.getGuiTop();
        if (screen.isOverSlotArea(relX, relY)) {
            int slot = screen.getSlotNumber();
            List<IGridStack> stacks = screen.getView().getStacks();
            if (stacks != null && slot >= 0 && slot < stacks.size()) {
                IGridStack gs = stacks.get(slot);
                if (gs.getIngredient() instanceof ItemStack is && !is.isEmpty()
                        && self.rsi$swipedItems.size() < RSDragQueue.MAX_ITEMS
                        && self.rsi$swipedIds.add(gs.getId())) {
                    self.rsi$swipedItems.add(is.copyWithCount(1));
                }
            }
        }
        event.setCanceled(true);
    }

    @Inject(method = "m_6375_", at = @At("HEAD"), cancellable = true)
    private void rsi$onMouseClicked(double mouseX, double mouseY, int button,
                                     CallbackInfoReturnable<Boolean> cir) {
        GridScreen currentScreen = (GridScreen) (Object) this;
        if (currentScreen.getGrid().getGridType() == GridType.PATTERN) return;
        if (MachineHubInputHandler.isConsumingInput()) {
            boolean consumed = MachineHubInputHandler.mouseClicked(mouseX, mouseY, button);
            if (consumed) {
                cir.setReturnValue(true);
                return;
            }
        }

        if ((ClientSyncedConfig.isSynced() ? ClientSyncedConfig.ENABLE_GRID_SWIPE_EXTRACT
                : RSIntegrationConfig.ENABLE_RS_GRID_SWIPE_EXTRACT.get())
                && Screen.hasControlDown() && button == 0
                && !UnifiedGridClient.wantsBulkExtract(currentScreen, mouseX, mouseY, button)
                && !MachineTabHandler.isMachineCenterHovered()) {
            GridScreen screen = currentScreen;
            double relX = mouseX - screen.getGuiLeft();
            double relY = mouseY - screen.getGuiTop();
            if (screen.isOverSlotArea(relX, relY)) {
                int slot = screen.getSlotNumber();
                List<IGridStack> stacks = screen.getView().getStacks();
                if (stacks != null && slot >= 0 && slot < stacks.size()) {
                    IGridStack gs = stacks.get(slot);
                    if (gs.getIngredient() instanceof ItemStack is && !is.isEmpty()) {
                        rsi$swipeActive = true;
                        rsi$swipedIds.clear();
                        rsi$swipedItems.clear();
                        rsi$swipedIds.add(gs.getId());
                        rsi$swipedItems.add(is.copyWithCount(1));
                        cir.setReturnValue(true);
                        return;
                    }
                }
            }
        }

        // Machine Center side button click → toggle Hub overlay
        if (button == 0 && MachineTabHandler.isMachineCenterHovered()) {
            MachineTabHandler.toggleMachineCenter();
            cir.setReturnValue(true);
            return;
        }

        // Resonance Backpack side button click → open backpack GUI
        if (button == 0 && MachineTabHandler.isResonanceBackpackHovered()) {
            MachineTabHandler.toggleResonanceBackpack();
            cir.setReturnValue(true);
            return;
        }

    }

    @Inject(method = "m_6348_", at = @At("HEAD"), cancellable = true)
    private void rsi$onMouseReleased(double mouseX, double mouseY, int button,
                                     CallbackInfoReturnable<Boolean> cir) {
        if (((GridScreen) (Object) this).getGrid().getGridType() == GridType.PATTERN) {
            rsi$swipeActive = false;
            rsi$swipedIds.clear();
            rsi$swipedItems.clear();
            return;
        }
        if (MachineHubInputHandler.isConsumingInput()) {
            boolean consumed = MachineHubInputHandler.mouseReleased(mouseX, mouseY, button);
            if (consumed) {
                cir.setReturnValue(true);
            }
            return;
        }

        if (rsi$swipeActive) {
            rsi$swipeActive = false;
            if (!rsi$swipedItems.isEmpty()) {
                GridScreen screen = (GridScreen) (Object) this;
                PacketRegistrar.sendToServer(new RSGridSwipePacket(screen.getMenu().containerId, rsi$swipedItems));
            }
            rsi$swipedIds.clear();
            rsi$swipedItems.clear();
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_7979_", at = @At("HEAD"), cancellable = true)
    private void rsi$onMouseDragged(double mouseX, double mouseY, int button,
                                     double dragX, double dragY,
                                     CallbackInfoReturnable<Boolean> cir) {
        if (((GridScreen) (Object) this).getGrid().getGridType() == GridType.PATTERN) return;
        if (MachineHubInputHandler.isConsumingInput()) {
            MachineHub.updateDrag((int) mouseX, (int) mouseY);
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_6050_", at = @At("HEAD"), cancellable = true)
    private void rsi$onMouseScrolled(double mouseX, double mouseY, double delta,
                                      CallbackInfoReturnable<Boolean> cir) {
        if (((GridScreen) (Object) this).getGrid().getGridType() == GridType.PATTERN) return;
        if (MachineHubInputHandler.isConsumingInput()) {
            boolean consumed = MachineHubInputHandler.mouseScrolled(mouseX, mouseY, delta);
            if (consumed) {
                cir.setReturnValue(true);
            }
        }
    }
}
