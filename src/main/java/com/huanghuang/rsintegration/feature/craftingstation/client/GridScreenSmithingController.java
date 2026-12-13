package com.huanghuang.rsintegration.feature.craftingstation.client;

import com.huanghuang.rsintegration.feature.craftingstation.AnvilTerminalState;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAccess;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAvailability;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationInputSlot;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationMode;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationResultSlot;
import com.huanghuang.rsintegration.feature.craftingstation.SmithingTerminalState;
import com.huanghuang.rsintegration.feature.craftingstation.StonecutterTerminalState;
import com.huanghuang.rsintegration.network.craftingstation.AnvilNamePacket;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationModePacket;
import com.huanghuang.rsintegration.network.craftingstation.StonecutterRecipeSelectPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.CyclingSlotBackground;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SmithingTemplateItem;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/** RS 合成终端底部工作站区域（切石机/锻造台/铁砧）的客户端绘制与交互协作者。 */
@OnlyIn(Dist.CLIENT)
public final class GridScreenSmithingController {
    private static final ResourceLocation SMITHING_TEXTURE =
            new ResourceLocation("minecraft", "textures/gui/container/smithing.png");
    private static final ResourceLocation STONECUTTER_TEXTURE =
            new ResourceLocation("minecraft", "textures/gui/container/stonecutter.png");
    private static final ResourceLocation RS_CRAFTING_TEXTURE =
            new ResourceLocation("refinedstorage", "textures/gui/crafting_grid.png");
    private static final ResourceLocation RS_ICONS_TEXTURE =
            new ResourceLocation("refinedstorage", "textures/icons.png");

    private static final int PANEL_WIDTH = 140;
    private static final int PANEL_HEIGHT = 60;
    // RS 工作台图集中的纯底色、单个九宫格槽框和合成箭头。
    private static final int PANEL_BACKGROUND_U = 100;
    private static final int PANEL_BACKGROUND_V = 137;
    private static final int CRAFTING_SLOT_U = 24;
    private static final int CRAFTING_SLOT_V = 77;
    private static final int CRAFTING_ARROW_U = 95;
    private static final int CRAFTING_ARROW_V = 96;
    private static final int CRAFTING_ARROW_WIDTH = 22;
    private static final int CRAFTING_ARROW_HEIGHT = 15;

    private static final int BUTTON_SIZE = 18;
    private static final int BUTTON_GAP = 2;
    // 与 RS 原生滚动条（x=174，宽度=12）的右边缘对齐。
    private static final int BUTTON_X = 174;
    private static final int BUTTON_TOP_OFFSET = 4;
    // 工作站区域右上角的 RS 清空按钮（区域右边界约为 158，图标宽 7）。
    private static final int CLEAR_X = 151;
    private static final int CLEAR_Y = 4;

    private static final int ANVIL_NAME_X = 59;
    private static final int ANVIL_NAME_Y = 20;
    private static final int ANVIL_NAME_WIDTH = 110;
    private static final int ANVIL_NAME_HEIGHT = 16;

    // 切石机原版配方选择面板的局部裁切。
    private static final int STONECUTTER_PANEL_U = 51;
    private static final int STONECUTTER_PANEL_V = 14;
    private static final int STONECUTTER_PANEL_WIDTH = 81;
    private static final int STONECUTTER_PANEL_HEIGHT = 54;
    // 配方列表整体向左上微调，图标、滚动条和交互区域使用同一组坐标。
    private static final int STONECUTTER_LIST_X = 49;
    private static final int STONECUTTER_LIST_Y = 11;
    private static final int STONECUTTER_RECIPE_X = STONECUTTER_LIST_X + 1;
    private static final int STONECUTTER_RECIPE_Y = STONECUTTER_LIST_Y + 1;
    private static final int STONECUTTER_TRACK_X = STONECUTTER_LIST_X + 68;
    private static final int STONECUTTER_TRACK_Y = STONECUTTER_LIST_Y + 1;

    // RS 主物品区右侧的完整滚动槽：外框 14x54，内部 12x52。
    private static final int RS_SCROLLBAR_TRACK_U = 173;
    private static final int RS_SCROLLBAR_TRACK_V = 19;
    private static final int RS_SCROLLBAR_TRACK_WIDTH = 12;
    private static final int RS_SCROLLBAR_TRACK_HEIGHT = 52;
    private static final int RS_SCROLLBAR_THUMB_ENABLED_U = 232;
    private static final int RS_SCROLLBAR_THUMB_DISABLED_U = 244;
    private static final int RS_SCROLLBAR_THUMB_HEIGHT = 15;

    private static final List<ResourceLocation> TEMPLATE_ICONS = List.of(
            new ResourceLocation("item/empty_slot_smithing_template_armor_trim"),
            new ResourceLocation("item/empty_slot_smithing_template_netherite_upgrade"));

    private static final CraftingStationMode[] MODE_ORDER = {
            CraftingStationMode.CRAFTING,
            CraftingStationMode.STONECUTTER,
            CraftingStationMode.SMITHING,
            CraftingStationMode.ANVIL
    };

    private CyclingSlotBackground[] slotBackgrounds;
    private int stonecutterStartIndex;
    // 铁砧名称输入框：用原版 EditBox，复用输入法提交、剪贴板粘贴和光标编辑。
    private EditBox anvilNameBox;
    // EditBox 记录的顶部偏移，工作区行数变化时据此重建输入框。
    private int anvilNameBoxTop = Integer.MIN_VALUE;
    // 最近一次同步到服务端的名称，用于逐帧检测 EditBox 内容变化。
    private String anvilNameSent = "";

    public int stonecutterStartIndex() {
        return stonecutterStartIndex;
    }

    public void renderBackground(GridScreen screen, GuiGraphics graphics, int guiLeft, int guiTop,
                                 int mouseX, int mouseY) {
        GridContainerMenu menu = screen.getMenu();
        CraftingStationMode mode = CraftingStationAccess.access(menu).rsi$getCraftingStationMode();
        if (mode == CraftingStationMode.CRAFTING) return;
        int y = guiTop + screen.getTopHeight() + screen.getVisibleRows() * 18;
        if (mode == CraftingStationMode.STONECUTTER) {
            renderStonecutterBackground(graphics, guiLeft, guiTop, y, mouseX - guiLeft, mouseY - y,
                    CraftingStationAccess.access(menu).rsi$getCraftingStationState(), menu);
            graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + CLEAR_X, y + CLEAR_Y, 82, 77, 7, 7, 256, 256);
            return;
        }
        if (mode == CraftingStationMode.ANVIL) {
            renderAnvilBackground(graphics, guiLeft, guiTop, y, menu);
            graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + CLEAR_X, y + CLEAR_Y, 82, 77, 7, 7, 256, 256);
            return;
        }
        renderCraftingStationPanel(graphics, guiLeft, y);
        renderCraftingStationSlotFrames(graphics, guiLeft, guiTop, menu);
        renderCraftingArrow(graphics, guiLeft + 87, y + 22);
        // 保留 RS 自带的清空图标及资源包贴图，坐标与 RS 原生 isOverClear 一致。
        graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + CLEAR_X, y + CLEAR_Y, 82, 77, 7, 7, 256, 256);
        ensureSlotBackgrounds(menu);
        if (slotBackgrounds != null) {
            for (CyclingSlotBackground background : slotBackgrounds) {
                background.render(menu, graphics, Minecraft.getInstance().getFrameTime(), guiLeft, guiTop);
            }
        }
        if (hasRecipeError(menu)) {
            graphics.blit(SMITHING_TEXTURE, guiLeft + 83, y + 20, 176, 0, 28, 21, 256, 256);
        }
    }

    public void tick(GridContainerMenu menu) {
        // EditBox 不在 RS 的控件列表里，需要手动推进光标闪烁。
        if (anvilNameBox != null) anvilNameBox.tick();
        if (CraftingStationAccess.access(menu).rsi$getCraftingStationMode() != CraftingStationMode.SMITHING) return;
        ensureSlotBackgrounds(menu);
        if (slotBackgrounds == null) return;
        slotBackgrounds[0].tick(TEMPLATE_ICONS);
        Slot templateSlot = findSlot(menu, 0);
        if (templateSlot == null) return;
        ItemStack template = templateSlot.getItem();
        Item item = template.getItem();
        if (item instanceof SmithingTemplateItem smithingTemplate) {
            slotBackgrounds[1].tick(smithingTemplate.getBaseSlotEmptyIcons());
            slotBackgrounds[2].tick(smithingTemplate.getAdditionalSlotEmptyIcons());
        } else {
            slotBackgrounds[1].tick(List.of());
            slotBackgrounds[2].tick(List.of());
        }
    }

    public void renderForeground(GridScreen screen, GuiGraphics graphics, int mouseX, int mouseY) {
        CraftingStationMode mode = CraftingStationAccess.access(screen.getMenu()).rsi$getCraftingStationMode();
        if (mode != CraftingStationMode.ANVIL) blurAnvilName();
        if (mode == CraftingStationMode.ANVIL
                && CraftingStationAccess.access(screen.getMenu()).rsi$getCraftingStationState()
                instanceof AnvilTerminalState anvil) {
            int y = screen.getTopHeight() + screen.getVisibleRows() * 18;
            renderAnvilNameBox(anvil, graphics, y, mouseX, mouseY);
            if (!anvil.result().isEmpty()) {
                int color = screen.getMenu().getPlayer().experienceLevel >= anvil.cost() ? 0x80FF20 : 0xFF3030;
                graphics.drawString(Minecraft.getInstance().font,
                        Component.translatable("container.repair.cost", anvil.cost()),
                        110, y + 64, color, false);
            }
        }
        int top = screen.getTopHeight() + screen.getVisibleRows() * 18 + BUTTON_TOP_OFFSET;
        int buttonIndex = 0;
        buttonIndex = drawAvailableModeButton(graphics, mouseX, mouseY, top, buttonIndex,
                mode, CraftingStationMode.CRAFTING, new ItemStack(Items.CRAFTING_TABLE));
        buttonIndex = drawAvailableModeButton(graphics, mouseX, mouseY, top, buttonIndex,
                mode, CraftingStationMode.STONECUTTER, new ItemStack(Items.STONECUTTER));
        buttonIndex = drawAvailableModeButton(graphics, mouseX, mouseY, top, buttonIndex,
                mode, CraftingStationMode.SMITHING, new ItemStack(Items.SMITHING_TABLE));
        drawAvailableModeButton(graphics, mouseX, mouseY, top, buttonIndex,
                mode, CraftingStationMode.ANVIL, new ItemStack(Items.ANVIL));
    }

    public boolean mouseClicked(GridScreen screen, double mouseX, double mouseY) {
        GridContainerMenu menu = screen.getMenu();
        CraftingStationAccess access = CraftingStationAccess.access(menu);
        if (access.rsi$getCraftingStationMode() == CraftingStationMode.ANVIL) {
            int stationY = screen.getTopHeight() + screen.getVisibleRows() * 18;
            double localX = mouseX - screen.getGuiLeft();
            double localY = mouseY - screen.getGuiTop();
            if (inside(localX, localY, ANVIL_NAME_X, stationY + ANVIL_NAME_Y,
                    ANVIL_NAME_WIDTH, ANVIL_NAME_HEIGHT)) {
                focusAnvilName(access, stationY, localX, localY - stationY);
                return true;
            }
        }
        blurAnvilName();
        if (access.rsi$getCraftingStationMode() == CraftingStationMode.STONECUTTER
                && access.rsi$getCraftingStationState() instanceof StonecutterTerminalState stonecutter) {
            int stationTop = screen.getTopHeight() + screen.getVisibleRows() * 18;
            double stationX = mouseX - screen.getGuiLeft();
            double stationY = mouseY - screen.getGuiTop();
            for (int index = stonecutterStartIndex;
                 index < Math.min(stonecutter.recipes().size(), stonecutterStartIndex + 12); index++) {
                int relative = index - stonecutterStartIndex;
                int recipeX = STONECUTTER_RECIPE_X + relative % 4 * 16;
                int recipeY = stationTop + STONECUTTER_RECIPE_Y + relative / 4 * 18;
                if (inside(stationX, stationY, recipeX, recipeY, 16, 18)) {
                    stonecutter.selectRecipe(index);
                    NetworkHandler.CHANNEL.sendToServer(new StonecutterRecipeSelectPacket(index));
                    return true;
                }
            }
        }
        if (access.rsi$getCraftingStationMode() != CraftingStationMode.CRAFTING) {
            int clearX = screen.getGuiLeft() + CLEAR_X;
            int clearY = screen.getGuiTop() + screen.getTopHeight() + screen.getVisibleRows() * 18 + CLEAR_Y;
            if (mouseX >= clearX && mouseX < clearX + 7 && mouseY >= clearY && mouseY < clearY + 7) {
                NetworkHandler.CHANNEL.sendToServer(CraftingStationModePacket.clear());
                return true;
            }
        }
        int y = screen.getTopHeight() + screen.getVisibleRows() * 18 + BUTTON_TOP_OFFSET;
        double relX = mouseX - screen.getGuiLeft();
        double relY = mouseY - screen.getGuiTop();
        int step = BUTTON_SIZE + BUTTON_GAP;
        CraftingStationMode mode = null;
        int buttonIndex = 0;
        for (CraftingStationMode candidate : MODE_ORDER) {
            if (!CraftingStationAvailability.isAvailable(candidate)) continue;
            if (inside(relX, relY, BUTTON_X, y + buttonIndex * step)) {
                mode = candidate;
                break;
            }
            buttonIndex++;
        }
        if (mode == null) return false;
        if (access.rsi$getCraftingStationMode() == mode) return true;
        // 服务端包负责权威状态；客户端先同步本地容器，避免等待槽位包时界面仍显示旧合成区。
        access.rsi$setCraftingStationMode(mode);
        access.rsi$refreshCraftingStationSlots();
        slotBackgrounds = null;
        stonecutterStartIndex = 0;
        NetworkHandler.CHANNEL.sendToServer(new CraftingStationModePacket(mode));
        return true;
    }

    public boolean keyPressed(GridScreen screen, int keyCode, int scanCode, int modifiers) {
        if (!isAnvilNameFocused()
                || CraftingStationAccess.access(screen.getMenu()).rsi$getCraftingStationMode()
                != CraftingStationMode.ANVIL) {
            return false;
        }
        // 退格、Delete、方向键、Home/End 以及 Ctrl+A/C/V/X 全部交给 EditBox。
        return anvilNameBox.keyPressed(keyCode, scanCode, modifiers);
    }

    public boolean charTyped(GridScreen screen, char character, int modifiers) {
        if (!isAnvilNameFocused()
                || CraftingStationAccess.access(screen.getMenu()).rsi$getCraftingStationMode()
                != CraftingStationMode.ANVIL || Character.isISOControl(character)) {
            return false;
        }
        // 中文等非 ASCII 字符同样经 EditBox 写入，长度按字符而不是字节截断。
        return anvilNameBox.charTyped(character, modifiers);
    }

    public boolean mouseScrolled(GridScreen screen, double mouseX, double mouseY, double scroll) {
        GridContainerMenu menu = screen.getMenu();
        if (CraftingStationAccess.access(menu).rsi$getCraftingStationMode() != CraftingStationMode.STONECUTTER
                || !(CraftingStationAccess.access(menu).rsi$getCraftingStationState()
                instanceof StonecutterTerminalState stonecutter)) {
            return false;
        }
        int top = screen.getTopHeight() + screen.getVisibleRows() * 18;
        double relativeX = mouseX - screen.getGuiLeft();
        double relativeY = mouseY - screen.getGuiTop();
        if (!inside(relativeX, relativeY, STONECUTTER_RECIPE_X, top + STONECUTTER_RECIPE_Y, 79, 54)
                || stonecutter.recipes().size() <= 12) {
            return false;
        }
        int rows = (stonecutter.recipes().size() + 3) / 4;
        int maxStart = Math.max(0, rows - 3) * 4;
        stonecutterStartIndex = Math.max(0, Math.min(maxStart,
                stonecutterStartIndex - (scroll > 0 ? 4 : -4)));
        return true;
    }

    private static int drawAvailableModeButton(GuiGraphics graphics, double mouseX, double mouseY,
                                               int top, int buttonIndex, CraftingStationMode selectedMode,
                                               CraftingStationMode mode, ItemStack icon) {
        if (!CraftingStationAvailability.isAvailable(mode)) return buttonIndex;
        int y = top + buttonIndex * (BUTTON_SIZE + BUTTON_GAP);
        drawModeButton(graphics, BUTTON_X, y, icon, selectedMode == mode, inside(mouseX, mouseY, BUTTON_X, y));
        return buttonIndex + 1;
    }

    private static void drawModeButton(GuiGraphics graphics, int x, int y,
                                       ItemStack icon, boolean selected, boolean hovered) {
        // 直接复用 RS 侧边按钮背景（普通态 v=16，高亮态 v=35）。
        int backgroundV = selected || hovered ? 35 : 16;
        graphics.blit(BaseScreen.ICONS_TEXTURE, x, y, 238, backgroundV, BUTTON_SIZE, BUTTON_SIZE, 256, 256);
        graphics.renderItem(icon, x + 1, y + 1);
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y) {
        return inside(mouseX, mouseY, x, y, BUTTON_SIZE, BUTTON_SIZE);
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private void setAnvilName(AnvilTerminalState state, String name) {
        String clamped = AnvilNamePacket.clampName(name);
        state.setItemName(clamped);
        NetworkHandler.CHANNEL.sendToServer(new AnvilNamePacket(clamped));
    }

    private boolean isAnvilNameFocused() {
        return anvilNameBox != null && anvilNameBox.isFocused();
    }

    private void blurAnvilName() {
        if (anvilNameBox != null) anvilNameBox.setFocused(false);
    }

    private void focusAnvilName(CraftingStationAccess access, int stationY, double localX, double localY) {
        EditBox box = anvilNameBox(stationY);
        if (!box.isFocused()) {
            if (access.rsi$getCraftingStationState() instanceof AnvilTerminalState anvil) {
                syncAnvilName(box, anvil.itemName());
            }
            anvilNameSent = box.getValue();
            box.setFocused(true);
        }
        // 把点击位置换算成控件内坐标，用于把光标放到点中的位置。
        box.mouseClicked(localX, localY, 0);
    }

    private EditBox anvilNameBox(int stationY) {
        if (anvilNameBox != null && anvilNameBoxTop == stationY) return anvilNameBox;
        String previous = anvilNameBox == null ? "" : anvilNameBox.getValue();
        boolean wasFocused = isAnvilNameFocused();
        EditBox box = new EditBox(Minecraft.getInstance().font,
                ANVIL_NAME_X + 4, stationY + ANVIL_NAME_Y + 3,
                ANVIL_NAME_WIDTH - 8, 9, Component.empty());
        box.setBordered(false);
        box.setMaxLength(50);
        box.setTextColor(0xFFFFFFFF);
        box.setTextColorUneditable(0xFFFFFFFF);
        if (!previous.isEmpty()) box.setValue(previous);
        box.setFocused(wasFocused);
        anvilNameBox = box;
        anvilNameBoxTop = stationY;
        return box;
    }

    private void renderAnvilNameBox(AnvilTerminalState anvil, GuiGraphics graphics,
                                    int stationY, int mouseX, int mouseY) {
        EditBox box = anvilNameBox(stationY);
        if (box.isFocused()) {
            // 聚焦时以输入框内容为准，内容变化即同步给服务端。
            if (!box.getValue().equals(anvilNameSent)) {
                anvilNameSent = box.getValue();
                setAnvilName(anvil, box.getValue());
            }
        } else {
            // 未聚焦时跟随菜单状态，物品变化后能显示新的默认名称。
            syncAnvilName(box, anvil.itemName());
            anvilNameSent = box.getValue();
        }
        box.render(graphics, mouseX, mouseY, 0.0F);
    }

    private static void syncAnvilName(EditBox box, String name) {
        String clamped = AnvilNamePacket.clampName(name);
        if (!box.getValue().equals(clamped)) box.setValue(clamped);
    }

    private void renderStonecutterBackground(GuiGraphics graphics, int guiLeft, int guiTop, int y,
                                             int mouseX, int mouseY, Object state, GridContainerMenu menu) {
        renderCraftingStationPanel(graphics, guiLeft, y);
        graphics.blit(STONECUTTER_TEXTURE, guiLeft + STONECUTTER_LIST_X, y + STONECUTTER_LIST_Y,
                STONECUTTER_PANEL_U, STONECUTTER_PANEL_V, STONECUTTER_PANEL_WIDTH, STONECUTTER_PANEL_HEIGHT, 256, 256);
        renderCraftingStationSlotFrames(graphics, guiLeft, guiTop, menu);
        if (!(state instanceof StonecutterTerminalState stonecutter)) return;
        clampStonecutterStartIndex(stonecutter);
        boolean canScroll = stonecutter.recipes().size() > 12;
        int thumbOffset = 0;
        if (canScroll) {
            int rows = (stonecutter.recipes().size() + 3) / 4;
            int maxOffsetRows = Math.max(1, rows - 3);
            int offsetRows = stonecutterStartIndex / 4;
            thumbOffset = Math.round((RS_SCROLLBAR_TRACK_HEIGHT - RS_SCROLLBAR_THUMB_HEIGHT)
                    * (float) offsetRows / maxOffsetRows);
        }
        graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + STONECUTTER_TRACK_X - 1, y + STONECUTTER_TRACK_Y - 1,
                RS_SCROLLBAR_TRACK_U, RS_SCROLLBAR_TRACK_V,
                RS_SCROLLBAR_TRACK_WIDTH + 2, RS_SCROLLBAR_TRACK_HEIGHT + 2, 256, 256);
        graphics.blit(RS_ICONS_TEXTURE, guiLeft + STONECUTTER_TRACK_X, y + STONECUTTER_TRACK_Y + thumbOffset,
                canScroll ? RS_SCROLLBAR_THUMB_ENABLED_U : RS_SCROLLBAR_THUMB_DISABLED_U,
                0, RS_SCROLLBAR_TRACK_WIDTH, RS_SCROLLBAR_THUMB_HEIGHT, 256, 256);
        int end = Math.min(stonecutter.recipes().size(), stonecutterStartIndex + 12);
        for (int index = stonecutterStartIndex; index < end; index++) {
            int relative = index - stonecutterStartIndex;
            int x = guiLeft + STONECUTTER_RECIPE_X + relative % 4 * 16;
            int row = relative / 4;
            int buttonY = y + STONECUTTER_RECIPE_Y + row * 18;
            int sourceY = index == stonecutter.selectedRecipeIndex() ? 184
                    : inside(mouseX, mouseY, x - guiLeft, buttonY - y, 16, 18) ? 202 : 166;
            graphics.blit(STONECUTTER_TEXTURE, x, buttonY - 1, 0, sourceY, 16, 18, 256, 256);
            graphics.renderItem(stonecutter.recipes().get(index).getResultItem(
                    Minecraft.getInstance().level.registryAccess()), x, buttonY);
        }
    }

    private void renderAnvilBackground(GuiGraphics graphics, int guiLeft, int guiTop, int y,
                                       GridContainerMenu menu) {
        renderCraftingStationPanel(graphics, guiLeft, y);
        renderCraftingStationSlotFrames(graphics, guiLeft, guiTop, menu);
        graphics.drawCenteredString(Minecraft.getInstance().font, "+", guiLeft + 61, y + 50, 0x404040);
        renderCraftingArrow(graphics, guiLeft + 103, y + 48);
        // 名称框与 RS 清空按钮错开，输入状态使用更亮的边框提示。
        int nameX = guiLeft + ANVIL_NAME_X;
        int nameY = y + ANVIL_NAME_Y;
        boolean editing = isAnvilNameFocused();
        int nameBackground = editing ? 0xFFB0A184 : 0xFF4B4639;
        graphics.fill(nameX - 1, nameY - 1,
                nameX + ANVIL_NAME_WIDTH + 1, nameY + ANVIL_NAME_HEIGHT + 1, 0xFF37332B);
        graphics.fill(nameX, nameY, nameX + ANVIL_NAME_WIDTH, nameY + ANVIL_NAME_HEIGHT, nameBackground);
        graphics.fill(nameX + 1, nameY + 1, nameX + ANVIL_NAME_WIDTH - 1, nameY + 2,
                editing ? 0xFFC5B99D : 0xFF625B49);
        graphics.fill(nameX + ANVIL_NAME_WIDTH - 1, nameY + 1,
                nameX + ANVIL_NAME_WIDTH, nameY + ANVIL_NAME_HEIGHT - 1,
                editing ? 0xFFE7DEC9 : 0xFF777062);
        graphics.drawCenteredString(Minecraft.getInstance().font,
                Component.translatable("container.repair"), guiLeft + 88, y + 6, 0x404040);
    }

    private static void renderCraftingStationPanel(GuiGraphics graphics, int guiLeft, int y) {
        graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + 18, y, PANEL_WIDTH, PANEL_HEIGHT,
                PANEL_BACKGROUND_U, PANEL_BACKGROUND_V, 1, 1, 256, 256);
    }

    private static void renderCraftingStationSlotFrames(GuiGraphics graphics, int guiLeft, int guiTop,
                                                        GridContainerMenu menu) {
        for (Slot slot : menu.slots) {
            if ((slot instanceof CraftingStationInputSlot input && input.isActive())
                    || slot instanceof CraftingStationResultSlot) {
                graphics.blit(RS_CRAFTING_TEXTURE, guiLeft + slot.x - 1, guiTop + slot.y - 1, 18, 18,
                        CRAFTING_SLOT_U, CRAFTING_SLOT_V, 18, 18, 256, 256);
            }
        }
    }

    private static void renderCraftingArrow(GuiGraphics graphics, int x, int y) {
        graphics.blit(RS_CRAFTING_TEXTURE, x, y, CRAFTING_ARROW_U, CRAFTING_ARROW_V,
                CRAFTING_ARROW_WIDTH, CRAFTING_ARROW_HEIGHT, 256, 256);
    }

    private void clampStonecutterStartIndex(StonecutterTerminalState stonecutter) {
        int rows = (stonecutter.recipes().size() + 3) / 4;
        int maxStart = Math.max(0, (rows - 3) * 4);
        stonecutterStartIndex = Math.max(0, Math.min(maxStart,
                stonecutterStartIndex - stonecutterStartIndex % 4));
    }

    private void ensureSlotBackgrounds(GridContainerMenu menu) {
        if (slotBackgrounds != null) return;
        Slot template = findSlot(menu, 0);
        Slot base = findSlot(menu, 1);
        Slot addition = findSlot(menu, 2);
        if (template == null || base == null || addition == null) return;
        slotBackgrounds = new CyclingSlotBackground[]{
                new CyclingSlotBackground(template.index),
                new CyclingSlotBackground(base.index),
                new CyclingSlotBackground(addition.index)
        };
    }

    private static Slot findSlot(GridContainerMenu menu, int smithingIndex) {
        for (Slot slot : menu.slots) {
            if (slot instanceof CraftingStationInputSlot input
                    && input.stationState() instanceof SmithingTerminalState
                    && input.isActive()
                    && input.getSlotIndex() == smithingIndex) {
                return input;
            }
        }
        return null;
    }

    private static boolean hasRecipeError(GridContainerMenu menu) {
        for (int index = 0; index < 3; index++) {
            Slot slot = findSlot(menu, index);
            if (slot == null || !slot.hasItem()) return false;
        }
        return CraftingStationAccess.access(menu).rsi$getCraftingStationState().result().isEmpty();
    }
}
