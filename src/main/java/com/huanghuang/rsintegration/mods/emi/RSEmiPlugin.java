package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.PhoebeJourney;
import com.huanghuang.rsintegration.crafting.client.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressScreen;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryClient;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeScreen;
import com.huanghuang.rsintegration.machine.client.BeyondDimensionsMachineHubClient;
import com.huanghuang.rsintegration.mods.apotheosis.client.ApotheosisLibraryClientEvents;
import com.huanghuang.rsintegration.mods.tetra.client.TetraJeiSortExclusion;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import com.huanghuang.rsintegration.util.ModIds;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.EmiDragDropHandler;
import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.Bounds;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Function;

@EmiEntrypoint
public final class RSEmiPlugin implements EmiPlugin {

    @Override
    public void register(EmiRegistry registry) {
        ResourceLocation disk = new ResourceLocation("rs_integration", "unified_storage_disk");
        if (!UnifiedDiskVisibility.visible()) registry.removeEmiStacks(stack -> disk.equals(stack.getId()));
        ResourceLocation huangLoveDoll = new ResourceLocation(RsiCore.MOD_ID, "huang_love_doll");
        ResourceLocation lovin = RsiItems.LOVIN_DOLL.getId();
        ResourceLocation mobModel = RsiItems.MOB_MODEL_DOLL.getId();
        registry.removeEmiStacks(stack -> huangLoveDoll.equals(stack.getId())
                || lovin.equals(stack.getId()) || mobModel.equals(stack.getId()));
        registry.removeRecipes(lovin);
        if (!PhoebeJourney.loaded()) registry.removeEmiStacks(stack -> RsiItems.PHOEBE_DOLL.getId().equals(stack.getId()));
        if (RSIntegrationConfig.ENABLE_BOTANIA.get()
                && ModList.get().isLoaded(ModIds.BOTANIA)
                && RsiItems.RESONANT_MANA_POOL != null) {
            ResourceLocation manaPool = new ResourceLocation("botania", "mana_pool");
            EmiStack pool = EmiStack.of(new ItemStack(RsiItems.RESONANT_MANA_POOL.get()));
            var manager = EmiApi.getRecipeManager();
            if (manager != null) {
                for (var category : manager.getCategories()) {
                    if (manaPool.equals(category.getId())) {
                        registry.addWorkstation(category, pool);
                    }
                }
            }
        }

        // 非容器类自定义界面的主边界与防遮挡（兼容 EMI 1.1.20 与 1.1.24+）。
        registerScreenBounds(registry, PlanningTasksScreen.class, PlanningTasksScreen::panelBounds);
        registerScreenBounds(registry, CraftProgressScreen.class, CraftProgressScreen::panelBounds);
        registerScreenBounds(registry, MachineManagementScreen.class, MachineManagementScreen::panelBounds);

        // Recipe decorators are hidden by EMI's default show-recipe-decorators=false
        // setting. RecipeDisplayMixin attaches the player-facing buttons instead.
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            registry.addGenericExclusionArea((screen, consumer) -> {
                for (var area : BeyondDimensionsMachineHubClient.getFavoriteExtraAreas(screen)) {
                    consumer.accept(toBounds(area));
                }
                for (var area : AutoEatClientEvents.getGuiExtraAreas(screen)) {
                    consumer.accept(toBounds(area));
                }
            });
        }
        registry.addGenericExclusionArea((screen, consumer) -> {
            var area = AnvilMemoryClient.extraArea(screen);
            if (area != null) consumer.accept(toBounds(area));
        });
        registerOptionalContainerExclusions(registry);

        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            registerVoidUpgradeIntegration(registry);
            try {
                Class<?> hooks = Class.forName(
                        "com.huanghuang.rsintegration.mods.emi.RSEmiOptionalHooks");
                hooks.getMethod("registerRefinedStorage", EmiRegistry.class)
                        .invoke(null, registry);
            } catch (ReflectiveOperationException exception) {
                RsiCore.LOGGER.debug(
                        "[RSI-EMI] Refined Storage hooks unavailable", exception);
            }
        }
        EmiCustomCategories.register(registry);
    }

    private static void registerVoidUpgradeIntegration(EmiRegistry registry) {
        registerScreenBounds(registry, VoidUpgradeScreen.class,
                screen -> new Rect2i(screen.getPanelLeft(), screen.getPanelTop(),
                        screen.getPanelWidth(), screen.getPanelHeight()));
        registry.addDragDropHandler(VoidUpgradeScreen.class, new EmiDragDropHandler<>() {
            @Override
            public boolean dropStack(VoidUpgradeScreen screen, EmiIngredient stack, int x, int y) {
                ItemStack item = firstItemStack(stack);
                if (item.isEmpty()) return false;
                Rect2i area = screen.getGhostIngredientArea();
                if (!contains(area, x, y)) return false;
                screen.acceptGhostIngredient(item);
                return true;
            }

            @Override
            public void render(VoidUpgradeScreen screen, EmiIngredient dragged, GuiGraphics graphics,
                               int mouseX, int mouseY, float delta) {
                if (firstItemStack(dragged).isEmpty()) return;
                Rect2i area = screen.getGhostIngredientArea();
                int color = contains(area, mouseX, mouseY) ? 0x5546E0C8 : 0x3346E0C8;
                graphics.fill(area.getX(), area.getY(),
                        area.getX() + area.getWidth(), area.getY() + area.getHeight(), color);
            }
        });
    }

    private static void registerOptionalContainerExclusions(EmiRegistry registry) {
        if (ModList.get().isLoaded(ModIds.APOTHEOSIS)) {
            registerReflectiveExclusion(registry,
                    "dev.shadowsoffire.apotheosis.ench.library.EnchLibraryScreen",
                    ApotheosisLibraryClientEvents::getJeiExtraAreas);
        }
        if (ModList.get().isLoaded(ModIds.TETRA)) {
            registerReflectiveExclusion(registry,
                    "se.mickelus.tetra.blocks.workbench.gui.WorkbenchScreen",
                    TetraJeiSortExclusion::getGuiExtraAreas);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void registerReflectiveExclusion(
            EmiRegistry registry, String className,
            Function<AbstractContainerScreen<?>, List<Rect2i>> areaProvider) {
        try {
            Class<?> raw = Class.forName(className);
            if (!AbstractContainerScreen.class.isAssignableFrom(raw)) return;
            registry.addExclusionArea((Class) raw, (screen, consumer) -> {
                if (screen instanceof AbstractContainerScreen<?> containerScreen) {
                    for (Rect2i area : areaProvider.apply(containerScreen)) {
                        consumer.accept(toBounds(area));
                    }
                }
            });
        } catch (ReflectiveOperationException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Optional exclusion unavailable for {}", className, exception);
        }
    }

    static <T extends Screen> void registerScreenBounds(
            EmiRegistry registry, Class<T> screenClass, Function<T, Rect2i> boundsSupplier) {
        registry.addExclusionArea(screenClass, (screen, consumer) -> {
            Rect2i rect = boundsSupplier.apply(screen);
            if (rect != null && rect.getWidth() > 0 && rect.getHeight() > 0) {
                consumer.accept(toBounds(rect));
            }
        });
        try {
            Class<?> providerType = Class.forName("dev.emi.emi.api.EmiScreenBoundsProvider");
            Method addMethod = EmiRegistry.class.getMethod("addScreenBoundsProvider", Class.class, providerType);
            Object proxy = Proxy.newProxyInstance(providerType.getClassLoader(), new Class<?>[]{providerType},
                    (p, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "equals" -> p == args[0];
                                case "hashCode" -> System.identityHashCode(p);
                                case "toString" -> "RSI bounds for " + screenClass.getName();
                                default -> throw new UnsupportedOperationException(method.toString());
                            };
                        }
                        if ("getBounds".equals(method.getName()) && args != null && args.length == 1
                                && screenClass.isInstance(args[0])) {
                            Rect2i rect = boundsSupplier.apply(screenClass.cast(args[0]));
                            return rect == null ? Bounds.EMPTY : toBounds(rect);
                        }
                        return Bounds.EMPTY;
                    });
            addMethod.invoke(registry, screenClass, proxy);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // EMI 1.1.20~1.1.23 无 EmiScreenBoundsProvider，回退使用上方排除区。
        }
    }

    static Bounds toBounds(Rect2i rect) {
        return new Bounds(rect.getX(), rect.getY(), rect.getWidth(), rect.getHeight());
    }

    static ItemStack firstItemStack(EmiIngredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) return ItemStack.EMPTY;
        for (EmiStack entry : ingredient.getEmiStacks()) {
            ItemStack item = entry.getItemStack();
            if (!item.isEmpty()) return item.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    private static boolean contains(Rect2i area, int x, int y) {
        return x >= area.getX() && x < area.getX() + area.getWidth()
                && y >= area.getY() && y < area.getY() + area.getHeight();
    }
}
