package com.huanghuang.rsintegration.feature.curios.client;

import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import top.theillusivec4.curios.common.inventory.CurioSlot;

import javax.annotation.Nullable;

public final class CuriosSlotSearch {
    // 与 JEI 物品列表的“领取一组”共用默认按键，两者的悬停区域互斥。
    public static final IKeyConflictContext CONTEXT = new IKeyConflictContext() {
        @Override
        public boolean isActive() {
            return emptySlot(Minecraft.getInstance().screen) != null;
        }

        @Override
        public boolean conflicts(IKeyConflictContext other) {
            return other == this;
        }
    };

    private CuriosSlotSearch() {}

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        search(event, InputConstants.Type.MOUSE.getOrCreate(event.getButton()));
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        search(event, InputConstants.getKey(event.getKeyCode(), event.getScanCode()));
    }

    private static void search(ScreenEvent event, InputConstants.Key input) {
        var binding = RSIKeyBindings.KEY_SEARCH_CURIO_SLOT;
        if (binding == null || !binding.isActiveAndMatches(input)) return;
        CurioSlot slot = emptySlot(event.getScreen());
        if (slot == null) return;
        var runtime = RecipeBrowserBridge.getJeiRuntime();
        if (runtime == null) return;
        if (event instanceof ScreenEvent.KeyPressed && runtime.getIngredientListOverlay().hasKeyboardFocus()) return;

        // 与 Curios 物品提示使用同一组翻译键，外观槽也按基础槽位名搜索。
        String query = I18n.get("curios.tooltip.slot") + " " + I18n.get("curios.identifier." + slot.getIdentifier());
        runtime.getIngredientFilter().setFilterText(query);
        event.setCanceled(true);
    }

    @Nullable
    private static CurioSlot emptySlot(@Nullable Screen screen) {
        if (screen instanceof AbstractContainerScreen<?> container
                && container.getSlotUnderMouse() instanceof CurioSlot slot && !slot.hasItem()) {
            return slot;
        }
        return null;
    }
}
