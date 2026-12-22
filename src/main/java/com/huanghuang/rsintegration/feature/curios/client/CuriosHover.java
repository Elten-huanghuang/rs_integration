package com.huanghuang.rsintegration.feature.curios.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
import top.theillusivec4.curios.common.inventory.CurioSlot;

import javax.annotation.Nullable;
import java.lang.reflect.Field;

/** Curios 收回额外栏位时，容器界面可能仍悬停在上一帧的槽位上。 */
public final class CuriosHover {
    private CuriosHover() {}

    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        // 提示框模组在界面重绘前就会读取悬停物品，不能等到 Screen 渲染事件再处理。
        current(Minecraft.getInstance().screen);
    }

    @Nullable
    public static CurioSlot current(@Nullable Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)
                || !(container.getSlotUnderMouse() instanceof CurioSlot slot)) return null;
        // 用饰品栏内的索引判断，菜单中的全局编号与栏位容量无关。
        int index = slot.getSlotIndex();
        if (index >= 0 && index < slot.getItemHandler().getSlots()) return slot;
        try {
            HoverField.VALUE.set(container, null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("无法清理已失效的饰品悬停槽位", e);
        }
        return null;
    }

    // Forge 只提供了悬停槽位的读取接口。首次遇到失效槽位时才解析字段。
    private static final class HoverField {
        static final Field VALUE = resolve();

        private static Field resolve() {
            try {
                Field field = AbstractContainerScreen.class.getDeclaredField("hoveredSlot");
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                return ObfuscationReflectionHelper.findField(AbstractContainerScreen.class, "f_97734_");
            }
        }
    }
}
