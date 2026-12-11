package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons;
import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons.ButtonBounds;
import com.huanghuang.rsintegration.mods.jei.support.JeiRecipeButtonPlacement;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Rect2i;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** 以 JEI 转移按钮为锚点计算合成和机器按钮位置。 */
final class JeiRecipeButtonLayout {
    private JeiRecipeButtonLayout() {}

    private static final int MIN_BUTTON_W = 10;
    private static final int MIN_BUTTON_H = 10;
    private static final int BUTTON_GAP = 2;

    static void refreshButtonPositions(List<?> layouts, List<Integer> layoutIndices,
                                       List<ButtonBounds> positions, List<Boolean> hasMachineGuiButtons) {
        AltarCraftButtons.clearTransferPositions();
        int mgIdx = 0;
        int screenWidth = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int screenHeight = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        for (int i = 0; i < layoutIndices.size(); i++) {
            int layoutIdx = layoutIndices.get(i);
            if (layoutIdx >= layouts.size()) continue;

            Object layout = layouts.get(layoutIdx);
            IRecipeLayoutDrawable<?> recipeLayout = JeiRecipeLayoutAccess.getRecipeLayout(layout);
            if (recipeLayout == null) continue;
            Rect2i area = getTransferButtonArea(layout, recipeLayout);
            if (area == null) continue;
            int bw = Math.max(area.getWidth(), MIN_BUTTON_W);
            int bh = Math.max(area.getHeight(), MIN_BUTTON_H);
            boolean hasMachineGui = hasMachineGuiButtons.size() > i && hasMachineGuiButtons.get(i);
            int groupWidth = bw + (hasMachineGui ? BUTTON_GAP + bw : 0);
            int[] placement = JeiRecipeButtonPlacement.place(
                    area, groupWidth, bh, screenWidth, screenHeight);
            int bx = placement[0];
            int by = placement[1];

            positions.set(i, new ButtonBounds(bx, by, bw, bh));

            AltarCraftButtons.updateBounds(i, bx, by, bw, bh);

            AltarCraftButtons.addTransferPos(area.getX(), area.getY(), bw, bh);

            if (hasMachineGui
                    && mgIdx < AltarCraftButtons.getMachineGuiCount()) {
                AltarCraftButtons.updateMachineGuiBounds(
                        mgIdx, bx + bw + BUTTON_GAP, by, bw, bh);
                mgIdx++;
            }
        }
    }

    private static Rect2i getTransferButtonArea(Object layout, IRecipeLayoutDrawable<?> recipeLayout) {
        if (layout == null || recipeLayout == null) return null;

        Rect2i recipeArea = recipeLayout.getRect();
        Rect2i declaredArea = recipeLayout.getRecipeTransferButtonArea();
        if (declaredArea != null && declaredArea.getWidth() > 0 && declaredArea.getHeight() > 0) {
            return JeiRecipeButtonPlacement.resolveTransferArea(recipeArea, declaredArea, null);
        }

        Rect2i cachedButtonArea = null;
        try {
            Method method = layout.getClass().getMethod("transferButton");
            Object transferButton = method.invoke(layout);
            cachedButtonArea = readButtonArea(transferButton);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Errored layouts may not expose transferButton().
        }

        // The public JEI area is relative to the current recipe rectangle and
        // remains correct after layout moves. The internal button area is only
        // a fallback because it can still contain its pre-layout coordinates.
        return JeiRecipeButtonPlacement.resolveTransferArea(
                recipeArea,
                declaredArea,
                cachedButtonArea);
    }

    private static Rect2i readButtonArea(Object transferButton) {
        if (transferButton == null) return null;
        Rect2i direct = invokeArea(transferButton);
        if (direct != null) return direct;
        Class<?> type = transferButton.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField("button");
                field.setAccessible(true);
                Rect2i area = invokeArea(field.get(transferButton));
                if (area != null) return area;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Continue through the superclass chain.
            }
            type = type.getSuperclass();
        }
        return null;
    }

    private static Rect2i invokeArea(Object value) {
        if (value == null) return null;
        try {
            Method method = value.getClass().getMethod("getArea");
            Object area = method.invoke(value);
            if (area == null) return null;
            Method x = area.getClass().getMethod("getX");
            Method y = area.getClass().getMethod("getY");
            Method width = area.getClass().getMethod("getWidth");
            Method height = area.getClass().getMethod("getHeight");
            return new Rect2i(
                    (Integer) x.invoke(area), (Integer) y.invoke(area),
                    (Integer) width.invoke(area), (Integer) height.invoke(area));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
