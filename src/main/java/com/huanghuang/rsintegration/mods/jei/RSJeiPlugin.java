package com.huanghuang.rsintegration.mods.jei;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryClient;
import com.huanghuang.rsintegration.mods.jei.support.TetraWorkbenchJeiFilterRefreshRegistry;
import com.huanghuang.rsintegration.mods.jei.support.TetraJeiItemBridge;
import com.huanghuang.rsintegration.mods.tetra.client.TetraJeiSortExclusion;

import java.lang.reflect.Field;

import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestJeiRuntime;
import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestSubmissionCategory;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.client.recipe.FluidContainerRecipeCategory;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserJeiAdapter;
import com.huanghuang.rsintegration.crafting.client.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressScreen;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.machine.client.BeyondDimensionsMachineHubClient;
import com.huanghuang.rsintegration.feature.villager.tradelock.client.VillagerTradeLockClient;
import com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeGhostIngredientHandler;
import com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeJeiScreenHandler;
import com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeScreen;
import java.util.ArrayList;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.PhoebeJourney;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.AlchemistCauldronRecipeCategory;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.subtypes.UidContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.jei.client.JeiCheatShortcuts;
import com.huanghuang.rsintegration.mods.tetra.client.TetraWorkbenchMaterialState;
import com.huanghuang.rsintegration.mods.rs.RSGridSearchCache;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageAccess;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageJeiBridge;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipeCategory;
import com.huanghuang.rsintegration.mods.apotheosis.client.ApotheosisLibraryClientEvents;
import com.huanghuang.rsintegration.mods.goety.GoetyRSModule;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeResolver;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeWrapper;
import com.huanghuang.rsintegration.mods.distantworlds.client.LithumAltarFironRecipeCategory;
import com.huanghuang.rsintegration.feature.sidepanel.RSInventoryTransferHandler;
import com.huanghuang.rsintegration.util.ModIds;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.List;

@JeiPlugin
public final class RSJeiPlugin implements IModPlugin {
    static {
        RecipePreviewHooks.setJeiRuntimeSupplier(RSJeiPlugin::getRuntime);
        RecipeBrowserBridge.registerJeiProvider(new RecipeBrowserJeiAdapter(RSJeiPlugin::getRuntime));
        com.huanghuang.rsintegration.client.storage.UnifiedDiskClientVisibility.registerJeiRefreshHook(
                RSJeiPlugin::refreshUnifiedDiskVisibility);
    }

    private static final ResourceLocation UID = new ResourceLocation(RsiCore.MOD_ID, "main");

    @Nullable
    private static IJeiRuntime cachedRuntime;
    private static boolean unifiedDiskRemoved;
    private FluidContainerJeiRuntime fluidContainerRuntime;

    @Nullable
    public static IJeiRuntime getRuntime() {
        return cachedRuntime;
    }

    @Override
    public @NotNull ResourceLocation getPluginUid() {
        return UID;
    }

    public static void refreshUnifiedDiskVisibility() {
        if (cachedRuntime == null || RsiItems.UNIFIED_STORAGE_DISK == null) return;
        var stacks = List.of(new ItemStack(RsiItems.UNIFIED_STORAGE_DISK.get()));
        if (!UnifiedDiskVisibility.visible()) {
            cachedRuntime.getIngredientManager().removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, stacks);
            unifiedDiskRemoved = true;
        } else if (unifiedDiskRemoved) {
            cachedRuntime.getIngredientManager().addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, stacks);
            unifiedDiskRemoved = false;
        }
    }

    @Override
    public void onRuntimeAvailable(@NotNull IJeiRuntime jeiRuntime) {
        cachedRuntime = jeiRuntime;
        if (fluidContainerRuntime != null) {
            fluidContainerRuntime.start(jeiRuntime.getRecipeManager());
            MinecraftForge.EVENT_BUS.register(fluidContainerRuntime);
        }
        // JEI 可能已排除未加入创造模式物品栏的物品。
        var ingredients = jeiRuntime.getIngredientManager();
        var helper = ingredients.getIngredientHelper(VanillaTypes.ITEM_STACK);
        var hidden = new ArrayList<ItemStack>();
        for (var item : List.of(RsiItems.ALCHEMIST_INK_FLUID.get(), RsiItems.HUANG_LOVE_DOLL.get(),
                RsiItems.LOVIN_DOLL.get(), RsiItems.MOB_MODEL_DOLL.get())) {
            var uid = helper.getUniqueId(new ItemStack(item), UidContext.Ingredient);
            ingredients.getIngredientByUid(VanillaTypes.ITEM_STACK, uid).ifPresent(hidden::add);
        }
        if (!PhoebeJourney.loaded()) {
            var uid = helper.getUniqueId(new ItemStack(RsiItems.PHOEBE_DOLL.get()), UidContext.Ingredient);
            ingredients.getIngredientByUid(VanillaTypes.ITEM_STACK, uid).ifPresent(hidden::add);
        }
        if (!hidden.isEmpty()) ingredients.removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, hidden);
        var level = Minecraft.getInstance().level;
        if (level != null && level.getRecipeManager().byKey(RsiItems.LOVIN_DOLL.getId()).orElse(null)
                instanceof CraftingRecipe copy) {
            jeiRuntime.getRecipeManager().hideRecipes(RecipeTypes.CRAFTING, List.of(copy));
        }
        unifiedDiskRemoved = false;
        refreshUnifiedDiskVisibility();
        if (ModList.get().isLoaded(ModIds.TETRA)) TetraWorkbenchMaterialState.refreshForJei();
        TetraWorkbenchJeiFilterRefreshRegistry.refresh();
        VillagerTradeLockClient
                .onRuntimeAvailable();
        // RSGridSearchCache contains RS Grid types and is only registered in
        // RSOptionalBootstrap.  Keep BD-only JEI startup free of that class.
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSGridSearchCache.onJeiRuntimeAvailable();
        }
        if (ClientSyncedConfig.isSynced() ? !ClientSyncedConfig.ENABLE_JEI : !RSIntegrationConfig.ENABLE_JEI.get()) return;
        JeiMarqueeSelector.register();
        JeiCheatShortcuts.register();
        if (RSIntegrationConfig.ENABLE_GOETY.get() && ModList.get().isLoaded(ModIds.GOETY)) {
            GoetyRSModule.INSTANCE.onJeiRuntimeAvailable(jeiRuntime);
        }
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            FtbQuestJeiRuntime
                    .onRuntimeAvailable(jeiRuntime);
        }
        if (pmmoSalvageEnabled()) {
            PmmoSalvageJeiBridge.addLateSyncedRecipes(jeiRuntime);
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        stopFluidContainerRuntime();
        TetraJeiItemBridge.clear();
        TetraWorkbenchJeiFilterRefreshRegistry.clear();
        RecipeAvailabilityClient.clear();
        JeiMarqueeSelector.unregister();
        JeiCheatShortcuts.unregister();
        cachedRuntime = null;
        VillagerTradeLockClient
                .onRuntimeUnavailable();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSGridSearchCache.onJeiRuntimeUnavailable();
        }
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            FtbQuestJeiRuntime
                    .onRuntimeUnavailable();
        }
        if (RSIntegrationConfig.ENABLE_GOETY.get() && ModList.get().isLoaded(ModIds.GOETY)) {
            GoetyRSModule.INSTANCE.onJeiRuntimeUnavailable();
        }
        if (ModList.get().isLoaded(ModIds.PMMO)) {
            PmmoSalvageJeiBridge.clear();
        }
    }

    private void stopFluidContainerRuntime() {
        if (fluidContainerRuntime == null) return;
        MinecraftForge.EVENT_BUS.unregister(fluidContainerRuntime);
        fluidContainerRuntime.stop();
        fluidContainerRuntime = null;
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        stopFluidContainerRuntime();
        fluidContainerRuntime = new FluidContainerJeiRuntime(registration.getJeiHelpers().getIngredientManager());
        registration.addTypedRecipeManagerPlugin(FluidContainerRecipeCategory.TYPE, fluidContainerRuntime);
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        registration.addRecipeCategories(new FluidContainerRecipeCategory(registration.getJeiHelpers().getGuiHelper()));
        if (ironAlchemistEnabled()) registration.addRecipeCategories(
                new AlchemistCauldronRecipeCategory(registration.getJeiHelpers().getGuiHelper()));
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            registration.addRecipeCategories(
                    new FtbQuestSubmissionCategory(
                            registration.getJeiHelpers().getGuiHelper()));
        }
        if (RSIntegrationConfig.ENABLE_DISTANT_WORLDS.get()
                && ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) {
            registration.addRecipeCategories(new LithumAltarFironRecipeCategory(
                    registration.getJeiHelpers().getGuiHelper()));
        }
        if (pmmoSalvageEnabled()) {
            registration.addRecipeCategories(new PmmoSalvageRecipeCategory(
                    registration.getJeiHelpers().getGuiHelper(), PmmoSalvageAccess.salvageBlock()));
        }
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        if (ironAlchemistEnabled()) registration.addRecipes(AlchemistCauldronRecipeCategory.TYPE,
                IronSpellBooksRecipeCatalog.allRecipes(Minecraft.getInstance().level).stream()
                        .filter(IronSpellBooksRecipe::isBottling).toList());
        if (RSIntegrationConfig.ENABLE_DISTANT_WORLDS.get()
                && ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) {
            registration.addRecipes(LithumAltarFironRecipeCategory.TYPE,
                    LithumAltarRecipeResolver.definitions().stream()
                            .filter(LithumAltarRecipeResolver::isComplete)
                            .map(definition -> new LithumAltarRecipeWrapper(
                                    ResourceLocation.fromNamespaceAndPath("distant_worlds", definition.currentRecipe()),
                                    definition))
                            .toList());
        }
        if (pmmoSalvageEnabled()) {
            PmmoSalvageJeiBridge.registerRecipes(registration);
        }
        // FTB Quests client data is not guaranteed to exist during JEI's static
        // registration pass. Player-specific entries are added from
        // FtbQuestJeiRuntime once ClientQuestFile has synchronized.
    }

    @Override
    public void registerRecipeCatalysts(mezz.jei.api.registration.IRecipeCatalystRegistration registration) {
        if (ironAlchemistEnabled()) registration.addRecipeCatalyst(new ItemStack(ForgeRegistries.ITEMS.getValue(
                new ResourceLocation("irons_spellbooks", "alchemist_cauldron"))), AlchemistCauldronRecipeCategory.TYPE);
        if (RSIntegrationConfig.ENABLE_DISTANT_WORLDS.get()
                && ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) {
            var item = ForgeRegistries.ITEMS.getValue(
                    ResourceLocation.fromNamespaceAndPath(ModIds.DISTANT_WORLDS, "lithum_core"));
            if (item != null) registration.addRecipeCatalyst(item, LithumAltarFironRecipeCategory.TYPE);
        }
        if (pmmoSalvageEnabled()) {
            var salvageBlock = PmmoSalvageAccess.salvageBlock();
            if (!salvageBlock.isEmpty()) {
                registration.addRecipeCatalyst(salvageBlock, PmmoSalvageRecipeCategory.TYPE);
            }
        }
        if (RSIntegrationConfig.ENABLE_BOTANIA.get()
                && ModList.get().isLoaded(ModIds.BOTANIA)
                && RsiItems.RESONANT_MANA_POOL != null) {
            try {
                Class<?> helper = Class.forName(
                        "com.huanghuang.rsintegration.mods.jei.BotaniaManaPoolJeiWorkstations");
                helper.getMethod("register",
                                mezz.jei.api.registration.IRecipeCatalystRegistration.class)
                        .invoke(null, registration);
            } catch (ReflectiveOperationException | LinkageError exception) {
                RsiCore.LOGGER.warn(
                        "[RSI-JEI] 无法注册 Botania 共振魔力池催化剂", exception);
            }
        }
    }

    @Override
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        if (RSIntegrationConfig.ENABLE_GOETY.get() && ModList.get().isLoaded(ModIds.GOETY)) {
            GoetyRSModule.INSTANCE.registerRecipeTransferHandlers(registration);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            registration.addUniversalRecipeTransferHandler(
                    new SmithingJeiTransferHandler(registration.getTransferHelper()));
        }
        if (RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.get()
                && ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            registration.addUniversalRecipeTransferHandler(
                    new RSInventoryTransferHandler());
        }
        if (RSIntegrationConfig.ENABLE_EIDOLON.get() && ModList.get().isLoaded(ModIds.EIDOLON)) {
            registerEidolonTransferHandlers(registration);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void registerEidolonTransferHandlers(IRecipeTransferRegistration registration) {
        try {
            Class<?> containerClass = Class.forName("elucent.eidolon.gui.WorktableContainer");
            Class<?> regClass = Class.forName("elucent.eidolon.registries.Registry");
            Field wtField = regClass.getField("WORKTABLE_CONTAINER");
            var regObj = (RegistryObject<?>) wtField.get(null);
            MenuType<?> menuType = (MenuType<?>) regObj.get();

            Class<?> jeiRegClass = Class.forName("elucent.eidolon.gui.jei.JEIRegistry");
            Field catField = jeiRegClass.getField("WORKTABLE_CATEGORY");
            var recipeType = (mezz.jei.api.recipe.RecipeType<?>) catField.get(null);

            // WorktableContainer slots: 0=result, 1-9=core(3x3), 10-13=extras(4)
            // WorktableRecipe.getIngredients() returns 9 core + 4 extras = 13
            // Player inventory starts at slot 14 (36 slots: 27 inv + 9 hotbar)
            registration.addRecipeTransferHandler(
                    (Class) containerClass, menuType, recipeType,
                    1,   // first recipe slot (skip result)
                    13,  // recipe slot count (9 core + 4 extras)
                    14,  // first inventory slot
                    36   // inventory slot count
            );
            RsiCore.LOGGER.debug("[RSI-JEI] Registered Eidolon worktable transfer handler");
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-JEI] Failed to register Eidolon worktable transfer", e);
        }
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiScreenHandler(PlanningTasksScreen.class,
                screen -> CraftingGuiProperties.of(screen, screen.panelBounds()));
        registration.addGuiScreenHandler(CraftProgressScreen.class,
                screen -> CraftingGuiProperties.of(screen, screen.panelBounds()));
        registration.addGuiScreenHandler(MachineManagementScreen.class,
                screen -> CraftingGuiProperties.of(screen, screen.panelBounds()));
        registration.addGenericGuiContainerHandler(AbstractContainerScreen.class,
                new IGuiContainerHandler<AbstractContainerScreen<?>>() {
                    @Override
                    public List<Rect2i> getGuiExtraAreas(AbstractContainerScreen<?> screen) {
                        Rect2i area = AnvilMemoryClient.extraArea(screen);
                        return area == null ? List.of() : List.of(area);
                    }
                });
        registerOptionalTetraGuiHandler(registration);
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            registration.addGuiScreenHandler(
                    VoidUpgradeScreen.class,
                    new VoidUpgradeJeiScreenHandler());
            registration.addGhostIngredientHandler(
                    VoidUpgradeScreen.class,
                    new VoidUpgradeGhostIngredientHandler());
        }
        registerOptionalRefinedStorageGuiHandler(registration);
        registerOptionalBeyondDimensionsGuiHandlers(registration);
        if (!ModList.get().isLoaded(ModIds.APOTHEOSIS)) return;
        try {
            Class<?> raw = Class.forName(
                    "dev.shadowsoffire.apotheosis.ench.library.EnchLibraryScreen");
            if (!AbstractContainerScreen.class.isAssignableFrom(raw)) return;
            Class<? extends AbstractContainerScreen<?>> screenClass =
                    (Class<? extends AbstractContainerScreen<?>>) raw;
            registration.addGuiContainerHandler((Class) screenClass,
                    new IGuiContainerHandler<AbstractContainerScreen<?>>() {
                        @Override
                        public List<Rect2i> getGuiExtraAreas(
                                AbstractContainerScreen<?> screen) {
                            return ApotheosisLibraryClientEvents.getJeiExtraAreas(screen);
                        }
                    });
        } catch (ReflectiveOperationException exception) {
            RsiCore.LOGGER.warn(
                    "[RSI-JEI] Failed to register Apotheosis library exclusion area", exception);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerOptionalTetraGuiHandler(IGuiHandlerRegistration registration) {
        if (!ModList.get().isLoaded(ModIds.TETRA)) return;
        try {
            Class<?> raw = Class.forName(
                    "se.mickelus.tetra.blocks.workbench.gui.WorkbenchScreen");
            if (!AbstractContainerScreen.class.isAssignableFrom(raw)) return;
            registration.addGuiContainerHandler((Class) raw,
                    new IGuiContainerHandler<AbstractContainerScreen<?>>() {
                        @Override
                        public List<Rect2i> getGuiExtraAreas(
                                AbstractContainerScreen<?> screen) {
                            return TetraJeiSortExclusion.getGuiExtraAreas(screen);
                        }
                    });
            RsiCore.LOGGER.debug("[RSI-Tetra] Registered JEI sort menu exclusion handler");
        } catch (ReflectiveOperationException exception) {
            RsiCore.LOGGER.debug(
                    "[RSI-Tetra] Tetra workbench JEI exclusion handler unavailable", exception);
        }
    }

    private static void registerOptionalRefinedStorageGuiHandler(
            IGuiHandlerRegistration registration) {
        if (!ModList.get().isLoaded(ModIds.REFINED_STORAGE)) return;
        try {
            Class<?> hooks = Class.forName(
                    "com.huanghuang.rsintegration.mods.jei.RSJeiOptionalHooks");
            hooks.getMethod("registerGridGuiHandler", IGuiHandlerRegistration.class)
                    .invoke(null, registration);
        } catch (ReflectiveOperationException exception) {
            RsiCore.LOGGER.debug(
                    "[RSI-JEI] Refined Storage GUI handler unavailable", exception);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerOptionalBeyondDimensionsGuiHandlers(
            IGuiHandlerRegistration registration) {
        if (!ModList.get().isLoaded("beyonddimensions")) return;
        IGuiContainerHandler<AbstractContainerScreen<?>> handler =
                new IGuiContainerHandler<>() {
                    @Override
                    public List<Rect2i> getGuiExtraAreas(
                            AbstractContainerScreen<?> screen) {
                        List<Rect2i> areas =
                                new ArrayList<>();
                        areas.addAll(BeyondDimensionsMachineHubClient
                                .getFavoriteExtraAreas(screen));
                        areas.addAll(AutoEatClientEvents
                                .getGuiExtraAreas(screen));
                        return List.copyOf(areas);
                    }
                };
        for (String className : List.of(
                "com.wintercogs.beyonddimensions.client.gui.DimensionsCraftGUI",
                "com.wintercogs.beyonddimensions.client.gui.DimensionsTerminalCraftGUI",
                // 0.8 起终端与工作台界面合并到 StorageScreen，旧类已删除；
                // 不注册它的话，0.8 下 JEI 完全不知道收藏条占了哪块地方，配方会压在收藏图标上。
                "com.wintercogs.beyonddimensions.client.ui.storage.StorageScreen")) {
            try {
                Class<?> raw = Class.forName(className);
                if (AbstractContainerScreen.class.isAssignableFrom(raw)) {
                    registration.addGuiContainerHandler((Class) raw, handler);
                }
            } catch (ReflectiveOperationException exception) {
                RsiCore.LOGGER.debug(
                        "[RSI-JEI] BD terminal exclusion handler unavailable for {}",
                        className, exception);
            }
        }
    }

    private static boolean pmmoSalvageEnabled() {
        return RSIntegrationConfig.ENABLE_PMMO.get() && ModList.get().isLoaded(ModIds.PMMO);
    }

    private static boolean ironAlchemistEnabled() {
        return RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS.get() && ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS);
    }
}
