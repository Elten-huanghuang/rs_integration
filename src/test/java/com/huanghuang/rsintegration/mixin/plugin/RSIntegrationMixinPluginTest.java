package com.huanghuang.rsintegration.mixin.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.LoadingModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.forgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** 校验 JEI 输入 API 探测能区分旧版和 15.74+。 */
class RSIntegrationMixinPluginTest {

    @Test
    void gridSortChoosesTheVerifiedLegacyInjectionOnlyForActualRs1123() {
        var loading = mock(LoadingModList.class);
        var file = mock(ModFileInfo.class);
        var mod = mock(IModInfo.class);
        when(loading.getModFileById("refinedstorage")).thenReturn(file);
        when(file.getMods()).thenReturn(List.of(mod));
        when(mod.getModId()).thenReturn("refinedstorage");
        var plugin = new RSIntegrationMixinPlugin();
        String target = "com.refinedmods.refinedstorage.screen.grid.view.GridViewImpl";
        String base = "com.huanghuang.rsintegration.mixin.refinedstorage.";
        try (var loader = mockStatic(FMLLoader.class)) {
            loader.when(FMLLoader::getLoadingModList).thenReturn(loading);
            for (String version : List.of("1.12.3", "1.12.4", "1.12.5")) {
                when(mod.getVersion()).thenReturn(new DefaultArtifactVersion(version));
                boolean legacy = "1.12.3".equals(version);
                assertEquals(legacy, plugin.shouldApplyMixin(target, base + "GridViewImplLegacySortMixin"));
                assertEquals(!legacy, plugin.shouldApplyMixin(target, base + "GridViewImplForceSortMixin"));
                assertTrue(plugin.shouldApplyMixin(target, base + "GridViewImplSearchMixin"));
            }
        }
    }

    @Test
    void skipsPersonalityHooksWithoutCompatibleTargets() {
        var plugin = new RSIntegrationMixinPlugin();
        for (String hook : List.of("BattleDevice", "Memories", "Records", "Vow", "VowExistence")) {
            String mixin = "com.huanghuang.rsintegration.mixin.touhoulittlemaid.Personality" + hook + "Mixin";
            assertFalse(plugin.shouldApplyMixin("missing.Personality", mixin), hook);
            assertFalse(plugin.shouldApplyMixin(getClass().getName(), mixin), hook);
        }
    }

    @Test
    void nativeOutputHooksMatchTheSupportedModBytecode() {
        var plugin = new RSIntegrationMixinPlugin();
        String mixin = "com.huanghuang.rsintegration.mixin.";
        assertTrue(plugin.shouldApplyMixin("elucent.eidolon.common.tile.BrazierTileEntity",
                mixin + "eidolon.BrazierOutputMixin"));
        assertTrue(plugin.shouldApplyMixin("elucent.eidolon.common.ritual.CraftingRitual",
                mixin + "eidolon.CraftingRitualOutputMixin"));
        assertTrue(plugin.shouldApplyMixin("vazkii.botania.common.block.block_entity.BreweryBlockEntity",
                mixin + "botania.BreweryOutputMixin"));
        assertTrue(plugin.shouldApplyMixin(
                "com.sammy.malum.common.block.curiosities.spirit_crucible.SpiritCrucibleCoreBlockEntity",
                mixin + "malum.SpiritCrucibleOutputMixin"));
    }

    @Test
    void mergedJeiFilterRequiresAllThreeHookSignatures() {
        var plugin = new RSIntegrationMixinPlugin();
        String mixin = "com.huanghuang.rsintegration.mixin.jei.IngredientFilterMixin";
        assertFalse(plugin.shouldApplyMixin(IncompatibleFilter.class.getName(), mixin));
        assertTrue(plugin.shouldApplyMixin(CompatibleFilter.class.getName(), mixin));
    }

    // 本地契约探针，不依赖特定 JEI 发行包的缓存字段名。
    private static class CompatibleFilter {
        public void invalidateCache() {}
        private void notifyListenersOfChange() {}
        public List<?> getElements() { return List.of(); }
    }

    private static class IncompatibleFilter {
        private List<?> ingredientListCached;
        private void notifyListenersOfChange() {}
        public List<?> getElements(int page) { return List.of(); }
    }

    @Test
    void fluidLookupRefreshMatchesJeiRecipeLogic() {
        var plugin = new RSIntegrationMixinPlugin();
        var mixin = "com.huanghuang.rsintegration.mixin.jei.FluidContainerRecipeGuiLogicMixin";
        assertTrue(plugin.shouldApplyMixin("mezz.jei.gui.recipes.RecipeGuiLogic", mixin));
        assertFalse(plugin.shouldApplyMixin("mezz.jei.gui.recipes.RecipesGui", mixin));
    }

    @Test
    void allRegisteredOptionalModMixinsHaveMatchingRules() throws Exception {
        List<Path> configs = List.of(
                Path.of("src/main/resources/rs_integration.mixins.json"),
                Path.of("src/main/resources/rs_integration.craftflow_compat.mixins.json"));
        List<String> uncovered = new ArrayList<>();
        for (Path config : configs) {
            JsonObject json = JsonParser.parseString(Files.readString(config, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            String pkg = json.get("package").getAsString();
            for (String section : List.of("mixins", "client", "server")) {
                if (!json.has(section)) continue;
                for (JsonElement entry : json.getAsJsonArray(section)) {
                    String full = pkg + "." + entry.getAsString();
                    if (full.contains(".minecraft.") || full.contains(".core.")) continue;
                    if (!RSIntegrationMixinPlugin.hasMatchingRule(full)) {
                        uncovered.add(full);
                    }
                }
            }
        }
        assertEquals(List.of(), uncovered, "以下可选模组 Mixin 缺少防护规则");
    }

    @Test
    void specializedRefinedStorageRulesAreNotShadowedByWildcard() {
        var plugin = new RSIntegrationMixinPlugin();
        String base = "com.huanghuang.rsintegration.mixin.refinedstorage.";
        // 目标类不含期望字段时必须由特化规则拦截，不能被宽泛 .refinedstorage. 规则放行。
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "CraftingTaskMixin"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "PatternCraftingManagerMixin"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "OwnedPatternTaskMixin"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "NativePatternWriteNetworkMixin"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "PatternNetworkIdentityMixin"));
        assertTrue(plugin.shouldApplyMixin("com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager",
                base + "PatternCraftingManagerMixin"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "accessor.PatternTaskAccessor"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "accessor.PatternNodeRequirementsAccessor"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "accessor.PatternRecipeAccessor"));
        assertTrue(plugin.shouldApplyMixin("com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask",
                base + "accessor.PatternTaskAccessor"));
        assertTrue(plugin.shouldApplyMixin("com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeRequirements",
                base + "accessor.PatternNodeRequirementsAccessor"));
        assertTrue(plugin.shouldApplyMixin("com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingPattern",
                base + "accessor.PatternRecipeAccessor"));
        assertFalse(plugin.shouldApplyMixin(getClass().getName(), base + "GridTransferMessageAccessor"));
        assertTrue(plugin.shouldApplyMixin(
                "com.refinedmods.refinedstorage.network.grid.GridTransferMessage",
                base + "GridTransferMessageAccessor"));
        // yzzzfix 避让规则与 RS+JEI 联动规则同样需要校验目标类存在。
        assertFalse(plugin.shouldApplyMixin("missing.Target", base + "CraftingGridBehaviorMixin"));
        assertFalse(plugin.shouldApplyMixin("missing.Target", base + "IngredientTrackerMixin"));
        assertFalse(plugin.shouldApplyMixin("missing.Target", base + "UnifiedGridIngredientTrackerMixin"));
        assertFalse(plugin.shouldApplyMixin("missing.Target", base + "GridRecipeTransferSmithingMixin"));
        assertTrue(plugin.shouldApplyMixin(
                "com.refinedmods.refinedstorage.apiimpl.network.grid.CraftingGridBehavior",
                base + "CraftingGridBehaviorMixin"));
        assertTrue(plugin.shouldApplyMixin(
                "com.refinedmods.refinedstorage.integration.jei.IngredientTracker",
                base + "IngredientTrackerMixin"));
        assertTrue(plugin.shouldApplyMixin(
                "com.refinedmods.refinedstorage.integration.jei.IngredientTracker",
                base + "UnifiedGridIngredientTrackerMixin"));
        assertTrue(plugin.shouldApplyMixin(
                "com.refinedmods.refinedstorage.integration.jei.GridRecipeTransferHandler",
                base + "GridRecipeTransferSmithingMixin"));
    }

    @Test
    void newlyProtectedOptionalMixinsRejectMissingTargets() {
        var plugin = new RSIntegrationMixinPlugin();
        String base = "com.huanghuang.rsintegration.mixin.";
        for (String rel : List.of(
                "obscuretooltips.ObscureTooltipConfigMixin",
                "obscuretooltips.ObscureTooltipLegacyStyleMixin",
                "wizardterracurios.BuffItemMixin",
                "enigmaticaddons.AvariceRingMixin",
                "enigmaticlegacy.SuperpositionHandlerMixin",
                "enigmaticlegacy.AddonEventHandlerMixin",
                "malum.AbstractSpiritListMalumRecipeMixin",
                "malum.TouchOfDarknessHandlerMixin",
                "malum.VoidConduitBlockEntityMixin",
                "sophisticatedbackpacks.InventoryInteractionHelperMixin",
                "reliquary.PyromancerStaffMixin",
                "moonstone.NineSwordBooksMixin",
                "yuusha.YuushaNineSwordBooksMixin",
                "jei.AlchemistCauldronRecipeCategoryMixin",
                "jei.RecipeBookmarkMixin",
                "distantworlds.DistantWorldsItemHelperMixin",
                "majruszsdifficulty.MajruszTreasureBagItemEntityMixin")) {
            assertFalse(plugin.shouldApplyMixin("missing.Target", base + rel), rel);
        }
        assertTrue(plugin.shouldApplyMixin(LegacyObscureStyleStub.class.getName(),
                base + "obscuretooltips.ObscureTooltipLegacyStyleMixin"));
        assertFalse(plugin.shouldApplyMixin(ModernObscureConfigStub.class.getName(),
                base + "obscuretooltips.ObscureTooltipLegacyStyleMixin"));
        assertTrue(plugin.shouldApplyMixin(ModernObscureConfigStub.class.getName(),
                base + "obscuretooltips.ObscureTooltipConfigMixin"));
        assertFalse(plugin.shouldApplyMixin(LegacyObscureStyleStub.class.getName(),
                base + "obscuretooltips.ObscureTooltipConfigMixin"));
    }

    private static final class LegacyObscureStyleStub {
        @SuppressWarnings("unused")
        public static Optional<?> getStyleFor(ItemStack stack) {
            return Optional.empty();
        }
    }

    private static final class ModernObscureConfigStub {
        @SuppressWarnings("unused")
        public static boolean isIgnored(Item item) {
            return false;
        }
    }

    @Test
    void legacyJeiInputApiMatchesEachDistributionJar() throws Exception {
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("libs"))) {
            files.filter(path -> path.getFileName().toString()
                            .matches("jei-1\\.20\\.1-forge-.*\\.jar"))
                    .sorted().forEach(jars::add);
        }
        String configured = System.getProperty("rsintegration.jei.compatibilityJar");
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured);
            if (Files.isRegularFile(path)) jars.add(path);
        }
        assumeTrue(!jars.isEmpty(), "没有找到 JEI 发行 jar，跳过版本探测校验");

        for (Path path : jars) {
            try (JarFile jar = new JarFile(path.toFile());
                 URLClassLoader loader = new URLClassLoader(
                         new URL[] {path.toUri().toURL()}, null)) {
                boolean expected = jar.getEntry(
                        "mezz/jei/gui/input/IUserInputHandler.class") != null
                        && jar.getEntry("mezz/jei/gui/input/UserInput.class") != null
                        && jar.getEntry("mezz/jei/gui/input/handlers/CombinedInputHandler.class") != null;
                assertEquals(expected, RSIntegrationMixinPlugin.hasLegacyJeiInputApi(loader),
                        path + " 的 JEI 输入 API 探测结果错误");
            }
        }
    }
}
