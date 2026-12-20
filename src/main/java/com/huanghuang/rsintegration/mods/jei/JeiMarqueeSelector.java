package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserJeiAdapter;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen;
import com.huanghuang.rsintegration.util.Reflect;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.runtime.IBookmarkOverlay;
import mezz.jei.api.runtime.IEditModeConfig;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.runtime.IIngredientListOverlay;
import mezz.jei.api.runtime.IIngredientManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public final class JeiMarqueeSelector {
    private static final int FILL_COLOR = 0x33999999;
    private static final int BORDER_COLOR = 0xCCAAAAAA;
    private static final int HIGHLIGHT_COLOR = 0x44AAAAAA;
    private static final int DRAG_THRESHOLD = 3;

    private static boolean potentialDrag, selecting, dragging, dragOnBookmarks;
    private static int dragOriginX, dragOriginY, startX, startY, endX, endY;
    private static List<UiRect> selectedSlotAreas = Collections.emptyList();
    private static List<ITypedIngredient<?>> cachedIngredients = Collections.emptyList();

    private static volatile MethodHandle overlayContentsGetter;
    private static volatile MethodHandle bookmarkContentsGetter;
    private static volatile MethodHandle bookmarkListGetter;
    private static volatile Method bookmarkCreateMethod;
    private static volatile boolean reflectionProbed;

    private JeiMarqueeSelector() {}

    public static void register() {
        MinecraftForge.EVENT_BUS.register(JeiMarqueeSelector.class);
        RsiCore.LOGGER.debug("[RSI-JEI-Marquee] Registered");
    }

    public static void unregister() {
        MinecraftForge.EVENT_BUS.unregister(JeiMarqueeSelector.class);
        clearSelection();
    }

    @SubscribeEvent
    public static void onScreenInit(ScreenEvent.Init.Pre event) { clearSelection(); }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END && Minecraft.getInstance().screen == null
                && (selecting || dragging || potentialDrag)) {
            clearSelection();
        }
    }

    private static boolean dispatchShortcut(Screen screen, InputConstants.Key input, int mx, int my) {
        if (RecipeBrowserJeiAdapter.runtime() == null) return false;
        KeyMapping km = RSIKeyBindings.KEY_TRANSFER_RECIPE;
        if (km == null || !km.isActiveAndMatches(input) || isAnyEditBoxFocused(screen)
                || !hasClassName(screen, "RecipesGui")) return false;

        Button target = null;
        double best = Double.MAX_VALUE;
        for (var child : screen.children()) {
            if (child instanceof Button btn && btn.active && btn.visible && hasClassName(child, "RecipeTransferButton")) {
                double dx = btn.getX() - mx, dy = btn.getY() - my;
                double dist = dx * dx + dy * dy;
                if (dist < best) { best = dist; target = btn; }
            }
        }
        if (target == null) return false;
        target.onPress();
        return true;
    }

    private static boolean canStartDrag(Screen screen, int mx, int my) {
        if (!(screen instanceof AbstractContainerScreen)) return false;
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        if (runtime == null || isOverVanillaGui(screen, mx, my)) return false;

        if (RSIntegrationConfig.ENABLE_JEI_BOOKMARK_MARQUEE_SELECTION.get()) {
            IBookmarkOverlay bm = runtime.getBookmarkOverlay();
            Object bmGrid = activeGrid(runtime, true);
            if (bm != null && bmGrid != null && isNearAnySlot(bmGrid, mx, my)) {
                if (bm.getIngredientUnderMouse().isPresent()) return false;
                dragOnBookmarks = true;
                return true;
            }
        }

        if (!RSIntegrationConfig.ENABLE_JEI_MARQUEE_SELECTION.get()) return false;
        IIngredientListOverlay overlay = runtime.getIngredientListOverlay();
        Object grid = activeGrid(runtime, false);
        if (overlay == null || grid == null || overlay.getIngredientUnderMouse().isPresent()
                || !isNearAnySlot(grid, mx, my)) return false;
        dragOnBookmarks = false;
        return true;
    }

    private static boolean isNearAnySlot(Object grid, int mx, int my) {
        for (JeiSlotView slot : getGridSlots(grid)) {
            UiRect a = slot.area();
            if (mx >= a.x() - 5 && mx <= a.right() + 5 && my >= a.y() - 5 && my <= a.bottom() + 5) return true;
        }
        return false;
    }

    @Nullable
    private static Object activeGrid(IJeiRuntime runtime, boolean bookmarks) {
        probeReflection();
        if (bookmarks) return Reflect.read(bookmarkContentsGetter, runtime.getBookmarkOverlay());
        IIngredientListOverlay overlay = runtime.getIngredientListOverlay();
        return overlay != null && overlay.isListDisplayed()
                ? Reflect.read(overlayContentsGetter, overlay) : null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        Screen screen = event.getScreen();
        if (screen == null || screen instanceof CraftingPlanScreen) return;
        int mx = (int) event.getMouseX(), my = (int) event.getMouseY();
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        InputConstants.Key mouseKey = InputConstants.Type.MOUSE.getOrCreate(event.getButton());

        // Alt + middle-click over JEI area -> clear search
        KeyMapping clearKm = RSIKeyBindings.KEY_CLEAR_SEARCH;
        if (clearKm != null && clearKm.isActiveAndMatches(mouseKey) && !isOverVanillaGui(screen, mx, my)) {
            RecipeBrowserBridge.setSearchText("");
            event.setCanceled(true);
            return;
        }

        // Alt + left-click on ingredient -> filter by mod
        KeyMapping modKm = RSIKeyBindings.KEY_MOD_FILTER;
        if (modKm != null && modKm.isActiveAndMatches(mouseKey) && runtime != null) {
            String modId = getModIdUnderMouse(screen, mx, my, runtime);
            if (modId != null && !modId.isEmpty()) {
                RecipeBrowserBridge.setSearchText("@" + modId);
                clearSelection();
                event.setCanceled(true);
                return;
            }
        }

        if (event.getButton() != 0) return;

        // Ctrl+click toggles one slot without discarding the completed marquee selection
        if (selecting && !dragging && Screen.hasControlDown() && toggleSelectionAt(mx, my)) {
            event.setCanceled(true);
            return;
        }
        if (selecting && !dragging) clearSelection();

        if (canStartDrag(screen, mx, my)) {
            potentialDrag = true;
            dragOriginX = mx;
            dragOriginY = my;
        }
    }

    @SubscribeEvent
    public static void onMouseDrag(ScreenEvent.MouseDragged.Pre event) {
        if (!potentialDrag && !dragging) return;
        int mx = (int) event.getMouseX(), my = (int) event.getMouseY();

        if (potentialDrag && !dragging) {
            int dx = mx - dragOriginX, dy = my - dragOriginY;
            if (dx * dx + dy * dy < DRAG_THRESHOLD * DRAG_THRESHOLD) return;
            potentialDrag = false;
            selecting = dragging = true;
            startX = dragOriginX;
            startY = dragOriginY;
        }
        endX = mx;
        endY = my;
        updateRealTimeSelection();
        event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (event.getButton() != 0) return;
        if (potentialDrag) { potentialDrag = false; return; }
        if (dragging) {
            dragging = false;
            endX = (int) event.getMouseX();
            endY = (int) event.getMouseY();
            updateRealTimeSelection();
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onScroll(ScreenEvent.MouseScrolled.Pre event) {
        if (selecting && !dragging) clearSelection();
    }

    @SubscribeEvent
    public static void onScreenClose(ScreenEvent.Closing event) { clearSelection(); }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onKeyPress(ScreenEvent.KeyPressed.Pre event) {
        int key = event.getKeyCode();
        Screen screen = event.getScreen();
        boolean typingSafe = !isAnyEditBoxFocused(screen);

        if (selecting && !dragging && typingSafe
                && (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN
                || key == GLFW.GLFW_KEY_HOME || key == GLFW.GLFW_KEY_END)) {
            clearSelection();
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        int mx = (int) (mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / mc.getWindow().getScreenWidth());
        int my = (int) (mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / mc.getWindow().getScreenHeight());
        if (dispatchShortcut(screen, InputConstants.getKey(key, event.getScanCode()), mx, my)) {
            event.setCanceled(true);
            return;
        }

        if (selecting && !dragging && typingSafe) {
            switch (key) {
                case InputConstants.KEY_A -> mutateBookmarks(cachedIngredients, dragOnBookmarks ? "remove" : "add");
                case InputConstants.KEY_H -> batchHide(cachedIngredients);
                case InputConstants.KEY_ESCAPE -> { }
                default -> { return; }
            }
            clearSelection();
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRender(ScreenEvent.Render.Post event) {
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        boolean visible = runtime != null && (dragOnBookmarks
                ? runtime.getBookmarkOverlay() != null
                : runtime.getIngredientListOverlay() != null && runtime.getIngredientListOverlay().isListDisplayed());
        if (!visible) { clearSelection(); return; }
        if (selectedSlotAreas.isEmpty() && !dragging) return;

        GuiGraphics gfx = event.getGuiGraphics();
        var pose = gfx.pose();
        pose.pushPose();
        try {
            // Keep the marquee above JEI items and counts, below the tooltip.
            pose.translate(0, 0, 300);
            RenderSystem.enableBlend();
            for (UiRect area : selectedSlotAreas) drawSelectionRect(gfx, area, HIGHLIGHT_COLOR);
            if (dragging) {
                int x1 = Math.min(startX, endX), y1 = Math.min(startY, endY);
                int x2 = Math.max(startX, endX), y2 = Math.max(startY, endY);
                drawSelectionRect(gfx, new UiRect(x1, y1, Math.max(1, x2 - x1), Math.max(1, y2 - y1)), FILL_COLOR);
            }
        } finally {
            RenderSystem.disableBlend();
            pose.popPose();
        }
    }

    private static void drawSelectionRect(GuiGraphics gfx, UiRect r, int fill) {
        if (r.isEmpty()) return;
        gfx.fill(r.x(), r.y(), r.right(), r.bottom(), fill);
        UiDraw.outline(gfx, r.x(), r.y(), r.w(), r.h(), BORDER_COLOR);
    }

    private static void updateRealTimeSelection() {
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        Object grid = runtime == null ? null : activeGrid(runtime, dragOnBookmarks);
        if (grid == null) return;

        int x1 = Math.min(startX, endX), y1 = Math.min(startY, endY);
        int x2 = Math.max(startX, endX), y2 = Math.max(startY, endY);
        List<UiRect> areas = new ArrayList<>();
        List<ITypedIngredient<?>> ingredients = new ArrayList<>();
        for (JeiSlotView slot : getGridSlots(grid)) {
            if (slot.ingredient() == null) continue;
            UiRect area = slot.area();
            int cx = area.x() + area.w() / 2, cy = area.y() + area.h() / 2;
            if (cx >= x1 && cx <= x2 && cy >= y1 && cy <= y2) {
                areas.add(area);
                ingredients.add(slot.ingredient());
            }
        }
        selectedSlotAreas = areas;
        cachedIngredients = ingredients;
    }

    private static boolean toggleSelectionAt(int mx, int my) {
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        Object grid = runtime == null ? null : activeGrid(runtime, dragOnBookmarks);
        if (grid == null) return false;

        for (JeiSlotView slot : getGridSlots(grid)) {
            UiRect area = slot.area();
            ITypedIngredient<?> ingredient = slot.ingredient();
            if (ingredient == null || !area.contains(mx, my)) continue;

            List<UiRect> areas = new ArrayList<>(selectedSlotAreas);
            List<ITypedIngredient<?>> ingredients = new ArrayList<>(cachedIngredients);
            int idx = areas.indexOf(area);
            if (idx >= 0) { areas.remove(idx); ingredients.remove(idx); }
            else { areas.add(area); ingredients.add(ingredient); }
            if (areas.isEmpty()) clearSelection();
            else { selectedSlotAreas = areas; cachedIngredients = ingredients; }
            return true;
        }
        return false;
    }

    // ── Bulk operations ──────────────────────────────────────────

    private static void mutateBookmarks(List<ITypedIngredient<?>> ingredients, String operation) {
        if (ingredients.isEmpty()) return;
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return;
        probeReflection();
        if (bookmarkListGetter == null || bookmarkCreateMethod == null) return;

        Object list = Reflect.read(bookmarkListGetter, runtime.getBookmarkOverlay());
        if (list == null) return;

        IIngredientManager im = runtime.getIngredientManager();
        int changed = 0;
        for (ITypedIngredient<?> ing : ingredients) {
            if (ing == null) continue;
            try {
                Object bookmark = bookmarkCreateMethod.invoke(null, ing, im);
                if (bookmark != null && Boolean.TRUE.equals(Reflect.callWithArgs(
                        Reflect.methodHandle(list.getClass(), operation, bookmark.getClass()), list, bookmark))) {
                    changed++;
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                RsiCore.LOGGER.debug("[RSI-JEI-Marquee] bookmark {} failed", operation, e);
            }
        }
        RsiCore.LOGGER.debug("[RSI-JEI-Marquee] {} {} items", "add".equals(operation) ? "Bookmarked" : "Unbookmarked", changed);
    }

    private static void batchHide(List<ITypedIngredient<?>> ingredients) {
        if (ingredients.isEmpty()) return;
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return;
        IEditModeConfig config = runtime.getEditModeConfig();
        for (ITypedIngredient<?> ing : ingredients) {
            if (ing != null) config.hideIngredientUsingConfigFile(ing, IEditModeConfig.HideMode.SINGLE);
        }
    }

    // ── Helpers & JEI reflection ─────────────────────────────────

    private static boolean isOverVanillaGui(Screen screen, int mx, int my) {
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        return runtime != null && runtime.getScreenHelper().getGuiExclusionAreas(screen)
                .anyMatch(a -> new UiRect(a.getX(), a.getY(), a.getWidth(), a.getHeight()).contains(mx, my));
    }

    private static boolean isAnyEditBoxFocused(Screen screen) {
        if (screen == null) return false;
        var focused = screen.getFocused();
        if (focused instanceof EditBox) return true;
        if (focused != null) {
            for (Class<?> c = focused.getClass(); c != null; c = c.getSuperclass()) {
                if (c.getName().endsWith("EditBox") || c.getName().endsWith("TextField")) return true;
            }
        }
        return false;
    }

    private static boolean hasClassName(@Nullable Object value, String simpleName) {
        if (value == null) return false;
        for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
            if (simpleName.equals(type.getSimpleName())) return true;
        }
        return false;
    }

    private static List<JeiSlotView> getGridSlots(@Nullable Object grid) {
        if (grid == null) return List.of();
        Object slots = Reflect.call(Reflect.methodHandle(grid.getClass(), "getSlots"), grid);
        List<?> values;
        if (slots instanceof Stream<?> stream) {
            try (stream) { values = stream.toList(); }
        } else if (slots instanceof Collection<?> collection) {
            values = List.copyOf(collection);
        } else if (slots instanceof Iterable<?> iterable) {
            List<Object> copy = new ArrayList<>();
            iterable.forEach(copy::add);
            values = copy;
        } else {
            return List.of();
        }
        List<JeiSlotView> result = new ArrayList<>(values.size());
        for (Object slot : values) {
            JeiSlotView view = readSlot(slot);
            if (view != null) result.add(view);
        }
        return result;
    }

    @Nullable
    private static JeiSlotView readSlot(@Nullable Object slot) {
        if (slot == null) return null;
        UiRect area = readArea(Reflect.call(Reflect.methodHandle(slot.getClass(), "getArea"), slot));
        if (area == null) return null;
        Object optVal = Reflect.call(Reflect.methodHandle(slot.getClass(), "getOptionalElement"), slot);
        Object element = optVal instanceof Optional<?> opt ? opt.orElse(null) : optVal;
        ITypedIngredient<?> ingredient = readTypedIngredient(element);
        if (ingredient == null) ingredient = readTypedIngredient(slot);
        return new JeiSlotView(area, ingredient);
    }

    @Nullable
    private static UiRect readArea(@Nullable Object area) {
        if (area == null) return null;
        Class<?> c = area.getClass();
        Integer x = callInt(c, area, "x", "getX");
        Integer y = callInt(c, area, "y", "getY");
        Integer w = callInt(c, area, "width", "getWidth");
        Integer h = callInt(c, area, "height", "getHeight");
        return x != null && y != null && w != null && h != null ? new UiRect(x, y, w, h) : null;
    }

    @Nullable
    private static Integer callInt(Class<?> c, Object target, String... names) {
        Object value = Reflect.call(Reflect.methodHandleAny(c, names), target);
        return value instanceof Number n ? n.intValue() : null;
    }

    @Nullable
    private static ITypedIngredient<?> readTypedIngredient(@Nullable Object element) {
        if (element == null) return null;
        if (element instanceof ITypedIngredient<?> typed) return typed;
        Object value = Reflect.call(Reflect.methodHandle(element.getClass(), "getTypedIngredient"), element);
        return value instanceof ITypedIngredient<?> typed ? typed : null;
    }

    @Nullable
    private static String getModIdUnderMouse(Screen screen, int mx, int my, IJeiRuntime runtime) {
        ItemStack emiStack = RecipeBrowserBridge.hoveredEmiItem(mx, my).orElse(ItemStack.EMPTY);
        if (!emiStack.isEmpty()) {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(emiStack.getItem());
            if (id != null) return id.getNamespace();
        }
        IIngredientListOverlay overlay = runtime.getIngredientListOverlay();
        if (overlay != null) {
            var ing = overlay.getIngredientUnderMouse();
            if (ing.isPresent()) return getModId(ing.get());
        }
        IBookmarkOverlay bookmarks = runtime.getBookmarkOverlay();
        if (bookmarks != null) {
            var ing = bookmarks.getIngredientUnderMouse();
            if (ing.isPresent()) return getModId(ing.get());
        }
        if (screen instanceof AbstractContainerScreen<?> container) {
            Slot slot = container.getSlotUnderMouse();
            if (slot != null) return getModId(slot.getItem());
        }
        return null;
    }

    @Nullable
    private static String getModId(ITypedIngredient<?> ingredient) {
        Object ing = ingredient.getIngredient();
        if (ing instanceof ItemStack stack && !stack.isEmpty()) return getModId(stack);
        if (ing instanceof FluidStack fluid && !fluid.isEmpty()) {
            ResourceLocation key = ForgeRegistries.FLUIDS.getKey(fluid.getFluid());
            return key == null ? null : key.getNamespace();
        }
        return null;
    }

    @Nullable
    private static String getModId(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key == null ? null : key.getNamespace();
    }

    private static void clearSelection() {
        selecting = dragging = potentialDrag = dragOnBookmarks = false;
        startX = startY = endX = endY = 0;
        selectedSlotAreas = Collections.emptyList();
        cachedIngredients = Collections.emptyList();
    }

    private static void probeReflection() {
        if (reflectionProbed) return;
        IJeiRuntime runtime = RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return;
        reflectionProbed = true;
        try {
            Object overlay = runtime.getIngredientListOverlay();
            Object bookmarkOverlay = runtime.getBookmarkOverlay();
            overlayContentsGetter = findGridGetter(overlay);
            bookmarkContentsGetter = findGridGetter(bookmarkOverlay);
            bookmarkListGetter = bookmarkOverlay == null ? null
                    : Reflect.getterHandle(bookmarkOverlay.getClass(), "bookmarkList");
            bookmarkCreateMethod = findBookmarkCreateMethod();
        } catch (LinkageError | RuntimeException e) {
            RsiCore.LOGGER.warn("[RSI-JEI-Marquee] Reflection probe failed", e);
        }
    }

    @Nullable
    private static MethodHandle findGridGetter(@Nullable Object overlay) {
        if (overlay == null) return null;
        MethodHandle named = Reflect.getterHandle(overlay.getClass(), "contents");
        if (named != null) return named;
        for (Class<?> scan = overlay.getClass(); scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            Field[] fields;
            try { fields = scan.getDeclaredFields(); }
            catch (LinkageError | RuntimeException ignored) { continue; }
            for (Field field : fields) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                MethodHandle mh = Reflect.getterHandle(scan, field.getName());
                Object value = Reflect.read(mh, overlay);
                if (value != null && Reflect.methodHandle(value.getClass(), "getSlots") != null) return mh;
            }
        }
        return null;
    }

    @Nullable
    private static Method findBookmarkCreateMethod() {
        for (String className : new String[]{
                "mezz.jei.gui.bookmarks.IngredientBookmark",
                "mezz.jei.gui.overlay.elements.IngredientBookmarkElement"}) {
            Class<?> type = Reflect.forName(className).orElse(null);
            if (type == null) continue;
            Method m = Reflect.findMethod(type, "create",
                    new Class<?>[]{ITypedIngredient.class, IIngredientManager.class});
            if (m != null && Modifier.isStatic(m.getModifiers())) return m;
        }
        return null;
    }

    private record JeiSlotView(UiRect area, @Nullable ITypedIngredient<?> ingredient) {}
}
