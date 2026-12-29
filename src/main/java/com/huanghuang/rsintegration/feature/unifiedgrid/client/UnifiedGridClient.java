package com.huanghuang.rsintegration.feature.unifiedgrid.client;

import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.magic.MagicGridItemTransfer;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.magic.MagicResourceInteraction;
import com.huanghuang.rsintegration.mods.rs.RSGridSearchCache;
import com.huanghuang.rsintegration.mods.rs.RSGridSortCompat;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransfer;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransferPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.feature.unifiedgrid.GridResourceKind;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridActionPacket;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridUpdatePacket;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.handler.IItemGridHandler;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.grid.CraftingSettingsScreen;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.screen.grid.view.GridViewImpl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

/** 只由客户端分发器及客户端 Mixin 调用。 */
public final class UnifiedGridClient {
    private UnifiedGridClient() { }

    public static void apply(UnifiedGridUpdatePacket packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || !(minecraft.player.containerMenu instanceof GridContainerMenu menu)
                || menu.containerId != packet.containerId()) return;
        if (menu.getScreenInfoProvider() instanceof GridScreen screen) apply(screen, menu, packet);
        else BaseScreen.executeLater(GridScreen.class, screen -> apply(screen, menu, packet));
    }

    private static void apply(GridScreen screen, GridContainerMenu menu, UnifiedGridUpdatePacket packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.player.containerMenu != menu || screen.getMenu() != menu) return;
        if (!packet.enabled()) {
            screen.getView().removed();
            screen.setView(new GridViewImpl(screen, GridScreen.getDefaultSorter(), GridScreen.getSorters()));
            RSGridSortCompat.refresh(screen.getView());
            return;
        }
        UnifiedGridView view;
        if (screen.getView() instanceof UnifiedGridView mixed) view = mixed;
        else {
            if (!packet.begin()) return;
            screen.getView().removed();
            view = new UnifiedGridView(screen);
            screen.setView(view);
            RSGridSearchCache.onGridReset(screen, view);
        }
        view.apply(packet);
        addFilterButton(screen);
    }

    public static void tick(GridScreen screen) {
        if (screen.getGrid().getGridType() == GridType.PATTERN) return;
        if (screen.getView() instanceof UnifiedGridView view) {
            view.tick();
            addFilterButton(screen);
        }
        for (var button : screen.getSideButtons()) if (button instanceof UnifiedGridFilterButton)
            button.visible = button.active = screen.getView() instanceof UnifiedGridView;
    }

    private static void addFilterButton(GridScreen screen) {
        if (screen.getSideButtons().stream().noneMatch(UnifiedGridFilterButton.class::isInstance))
            screen.addSideButton(new UnifiedGridFilterButton(screen));
    }

    public static boolean wantsBulkExtract(GridScreen screen, double x, double y, int button) {
        return button == GLFW.GLFW_MOUSE_BUTTON_LEFT && RSBulkTransfer.supports(screen.getGrid())
                && screen.getGrid().isGridActive()
                && screen.isOverSlotArea(x - screen.getGuiLeft(), y - screen.getGuiTop())
                && RSIKeyBindings.isBulkTransferHeld();
    }

    public static boolean bulkExtract(GridScreen screen, double x, double y, int button) {
        if (!wantsBulkExtract(screen, x, y, button)) return false;
        IGridStack selected = selected(screen);
        if (selected == null || !(selected.getIngredient() instanceof ItemStack)) return false;
        if (screen.getView() instanceof UnifiedGridView view) {
            UnifiedGridView.Row row = view.row(selected);
            if (row == null || row.kind() != GridResourceKind.item()) return false;
            if (!row.primary().isCraftable()) {
                view.request(row.kind(), row.serial(), UnifiedGridActionPacket.Action.BULK_EXTRACT_ITEM, 0);
            }
        } else if (!selected.isCraftable()) {
            NetworkHandler.CHANNEL.sendToServer(
                    RSBulkTransferPacket.extract(screen.getMenu().containerId, selected.getId()));
        }
        // 只有合成配方的条目不发请求，也不把这个手势变成打开合成界面。
        screen.setFocused(null);
        return true;
    }

    public static boolean bulkDeposit(GridScreen screen, Slot slot, int button, ClickType type) {
        return bulkDeposit(screen, slot, button, type, packet -> NetworkHandler.CHANNEL.sendToServer(packet));
    }

    static boolean bulkDeposit(GridScreen screen, Slot slot, int button, ClickType type,
                               Consumer<RSBulkTransferPacket> sender) {
        // 数字键交换和拖拽也走 slotClicked，但它们不是鼠标左键单点或双击。
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || slot == null
                || (type != ClickType.PICKUP && type != ClickType.QUICK_MOVE && type != ClickType.PICKUP_ALL)
                || !RSIKeyBindings.isBulkTransferHeld() || !RSBulkTransfer.supports(screen.getGrid())
                || !screen.getGrid().isGridActive()) return false;
        GridContainerMenu menu = screen.getMenu();
        if (!RSBulkTransfer.isInventorySlot(menu.getPlayer().getInventory(), slot)) return false;
        sender.accept(RSBulkTransferPacket.deposit(menu.containerId, slot.index));
        return true;
    }

    public static boolean click(GridScreen screen, double x, double y, int button) {
        if (screen.getGrid().getGridType() == GridType.PATTERN) return false;
        if (!(screen.getView() instanceof UnifiedGridView view)
                || !screen.isOverSlotArea(x - screen.getGuiLeft(), y - screen.getGuiTop())) return false;
        if (!screen.getGrid().isGridActive() || button < 0 || button > 1) return true;
        IGridStack selected = selected(screen);
        UnifiedGridView.Row row = view.row(selected);
        ItemStack carried = screen.getMenu().getCarried();
        if (!carried.isEmpty()) {
            MagicResourceKind carriedMagic = MagicGridItemTransfer.kindOf(carried);
            if (carriedMagic != null && !carriedMagic.available()) carriedMagic = null;
            GridResourceKind itemKind = GridResourceKind.item();
            GridResourceKind fluidKind = GridResourceKind.fluid();
            // 右键排空容器，左键装填流体；魔法资源容器沿用相同的左右键充放规则。
            if (button == 1 && view.canEmptyCarried(carried)) {
                view.request(fluidKind, 0, UnifiedGridActionPacket.Action.INSERT_FLUID, 0);
            } else if (button == 0 && row != null && row.kind() == fluidKind) {
                view.request(fluidKind, row.serial(), UnifiedGridActionPacket.Action.FILL_FLUID,
                        Screen.hasShiftDown() ? IItemGridHandler.EXTRACT_SHIFT : 0);
            } else if (carriedMagic != null) {
                // 容器：右键倒出（悬停在哪一格都算，和流体容器一致），
                // 左键同类资源条目装填，其他情况存入容器物品
                if (MagicResourceInteraction.depositsFromHeldItem(button)) {
                    view.request(GridResourceKind.ofMagic(carriedMagic), 0,
                            UnifiedGridActionPacket.Action.INSERT_MAGIC, 0);
                } else if (button == 0 && row != null && row.kind().magicKind() == carriedMagic) {
                    view.request(row.kind(), row.serial(), UnifiedGridActionPacket.Action.FILL_MAGIC, 0);
                } else {
                    view.request(itemKind, 0, UnifiedGridActionPacket.Action.INSERT_ITEM,
                            button == 1 ? 1 : 0);
                }
            } else if (row == null || row.kind() == itemKind) {
                view.request(itemKind, 0, UnifiedGridActionPacket.Action.INSERT_ITEM,
                        button == 1 ? 1 : 0);
            }
        } else if (row != null) {
            if (view.canCraft() && (selected.isCraftable() || (row.crafting() != null
                    && Screen.hasShiftDown() && Screen.hasControlDown()))) {
                Minecraft minecraft = Minecraft.getInstance();
                minecraft.setScreen(new CraftingSettingsScreen(screen, minecraft.player, row.crafting()));
            } else if (row.kind() == GridResourceKind.fluid()) {
                if (button == 0) view.request(GridResourceKind.fluid(), row.serial(),
                        UnifiedGridActionPacket.Action.FILL_FLUID,
                        Screen.hasShiftDown() ? IItemGridHandler.EXTRACT_SHIFT : 0);
            } else if (row.kind().isMagic()) {
                if (button == 0) view.request(row.kind(), row.serial(),
                        UnifiedGridActionPacket.Action.FILL_MAGIC,
                        Screen.hasShiftDown() ? IItemGridHandler.EXTRACT_SHIFT : 0);
            } else {
                int flags = (button == 1 && row.kind() == GridResourceKind.item() ? IItemGridHandler.EXTRACT_HALF : 0)
                        | (Screen.hasShiftDown() ? IItemGridHandler.EXTRACT_SHIFT : 0);
                view.request(row.kind(), row.serial(), UnifiedGridActionPacket.Action.EXTRACT, flags);
            }
        }
        screen.setFocused(null);
        return true;
    }

    public static boolean scroll(GridScreen screen, double x, double y, double delta) {
        if (screen.getGrid().getGridType() == GridType.PATTERN) return false;
        if (!(screen.getView() instanceof UnifiedGridView view) || !(Screen.hasShiftDown() || Screen.hasControlDown())
                || !screen.isOverSlotArea(x - screen.getGuiLeft(), y - screen.getGuiTop())) return false;
        UnifiedGridView.Row row = view.row(selected(screen));
        if (row != null && row.kind() == GridResourceKind.item() && !row.primary().isCraftable())
            view.request(row.kind(), row.serial(), UnifiedGridActionPacket.Action.SCROLL,
                    (Screen.hasShiftDown() ? 1 : 0) | (delta > 0 ? 2 : 0));
        return true;
    }

    private static IGridStack selected(GridScreen screen) {
        int slot = screen.getSlotNumber();
        var stacks = screen.getView().getStacks();
        return stacks != null && slot >= 0 && slot < stacks.size() ? stacks.get(slot) : null;
    }
}
