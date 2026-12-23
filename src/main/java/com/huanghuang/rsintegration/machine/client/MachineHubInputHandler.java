package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.machine.MachineInteractType;
import com.huanghuang.rsintegration.machine.MachineSlotType;
import com.huanghuang.rsintegration.machine.MachineState;
import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

/**
 * Handles mouse and keyboard input for the Terminal Hub overlay.
 */
public final class MachineHubInputHandler {

    private MachineHubInputHandler() {}

    /**
     * Handle a mouse click within the hub area.
     *
     * @param mouseX  gui-scaled mouse X
     * @param mouseY  gui-scaled mouse Y
     * @param button  GLFW mouse button
     * @return true if the click was consumed by the hub
     */
    public static boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!MachineHub.isVisible()) return false;

        // Only handle clicks within the hub panel bounds.
        // Clicks outside (e.g. grid interaction) pass through without closing the hub.
        if (!MachineHub.isWithinBounds(mouseX, mouseY)) {
            return false;
        }

        // Close button — must be checked BEFORE tryStartDrag, otherwise
        // drag consumes all title bar clicks and the button is unreachable.
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && MachineHub.isCloseButtonAt(mouseX, mouseY)) {
            MachineHub.hideImmediate();
            return true;
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && MachineHub.clickFilter(mouseX, mouseY)) return true;

        // Title bar drag
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && MachineHub.tryStartDrag(mouseX, mouseY)) {
            return true;
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && MachineHub.scroll().beginDrag(
                MachineHub.scrollTrack(), MachineHub.scroll().thumbHeight(MachineHub.listHeight(), 16), mouseX, mouseY)) {
            MachineHub.setHoveredIndex(-1);
            MachineHub.setFavoriteHoveredIndex(-1);
            return true;
        }

        int idx = MachineHub.getHoveredIndex();
        if (idx < 0 || idx >= MachineHub.getMachines().size()) {
            // Clicked inside hub but outside the machine grid — ignore
            return true;
        }

        BindingInfo info = MachineHub.getMachines().get(idx);

        int favoriteIndex = MachineHub.getFavoriteHoveredIndex();
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && favoriteIndex >= 0 && favoriteIndex < MachineHub.getMachines().size()) {
            // RS 通过偏好服务同步收藏，单独安装 BD 时仍使用本地收藏。
            if (ModList.get().isLoaded("refinedstorage")) {
                MachinePreferenceClient.requestFavoriteToggle(
                        MachineHub.getMachines().get(favoriteIndex));
            } else {
                MachineHub.toggleLocalFavorite(MachineHub.getMachines().get(favoriteIndex));
            }
            return true;
        }

        // Shift already means collect-to-RS / fuel insertion in this UI.
        // Control-click is therefore reserved for the destructive unbind action.
        var screen = Minecraft.getInstance().screen;
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && screen != null
                && screen.hasControlDown()) {
            if (MachineTabHandler.onUnbind(info)) {
                MachineHub.removeMachine(info);
            }
            return true;
        }

        // Right-click always opens GUI
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            MachineTabHandler.onClick(info);
            MachineHub.hide();
            return true;
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            MachineInteractType type = MachineInteractType.fromBlockKey(info.blockKey());

            // GUI type: always open GUI
            if (type == MachineInteractType.GUI) {
                MachineTabHandler.onClick(info);
                MachineHub.hide();
                return true;
            }

            // Quick type: differentiate by cursor + state
            boolean shift = screen != null && screen.hasShiftDown();
            Minecraft mc = Minecraft.getInstance();
            ItemStack carried = mc.player != null
                ? mc.player.containerMenu.getCarried()
                : ItemStack.EMPTY;
            MachineStatus status = MachineStatusCache.getInstance().get(info);

            if (carried.isEmpty() && status.state() == MachineState.HAS_OUTPUT) {
                MachineTabHandler.onCollect(info, shift);
                MachineHub.hide();
            } else if (!carried.isEmpty()) {
                MachineSlotType slot = shift ? MachineSlotType.FUEL : MachineSlotType.INPUT;
                MachineTabHandler.onInsert(info, slot);
                // Keep Hub open so player can insert multiple items (fuel + input)
            } else {
                MachineTabHandler.onClick(info);
                MachineHub.hide();
            }
            return true;
        }

        return true; // Consume any click within hub area
    }

    /**
     * Handle a key press while the hub is visible.
     *
     * @param keyCode GLFW key code
     * @return true if the key was consumed by the hub
     */
    public static boolean keyPressed(int keyCode) {
        if (!MachineHub.isVisible()) return false;

        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            MachineHub.hideImmediate();
            return true;
        }

        // Backspace in filter
        if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            MachineHub.backspaceFilter();
            return true;
        }

        // Number keys 1-9 for quick selection
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9) {
            int idx = keyCode - GLFW.GLFW_KEY_1;
            var machines = MachineHub.getMachines();
            if (idx < machines.size()) {
                MachineTabHandler.onClick(machines.get(idx));
                MachineHub.hide();
            }
            return true;
        }

        return true; // Consume all keys while hub is visible
    }

    /**
     * Handle a typed character while the hub is visible — feeds the filter.
     */
    public static boolean charTyped(char codePoint, int modifiers) {
        if (!MachineHub.isVisible()) return false;

        if (codePoint >= 0x20 && codePoint != 0x7F) {
            MachineHub.appendFilterChar(codePoint);
        }
        return true;
    }

    /**
     * Handle mouse scroll within the hub area.
     */
    public static boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!MachineHub.isVisible()) return false;
        if (!MachineHub.isWithinBounds(mouseX, mouseY)) return false;
        if (MachineHub.scroll().wheel(delta, MachineHub.ROW_HEIGHT)) {
            MachineHub.setHoveredIndex(-1);
            MachineHub.setFavoriteHoveredIndex(-1);
        }
        // 列表滚到尽头后也不能让底下的 JEI 或终端接着翻页。
        return true;
    }

    public static boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || !MachineHub.isVisible()) return false;
        if (MachineHub.scroll().drag(mouseY)) {
            MachineHub.setHoveredIndex(-1);
            MachineHub.setFavoriteHoveredIndex(-1);
            return true;
        }
        if (MachineHub.isDragging()) { MachineHub.updateDrag((int) mouseX, (int) mouseY); return true; }
        return false;
    }

    /** Handle mouse release to end drag. */
    public static boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        if (MachineHub.scroll().endDrag()) return true;
        if (MachineHub.isDragging()) {
            MachineHub.endDrag();
            return true;
        }
        return false;
    }

    /** Hub consumes all mouse events while visible. */
    public static boolean isConsumingInput() {
        return MachineHub.isVisible();
    }
}
