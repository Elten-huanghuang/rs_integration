package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.RSIIntegrationServices;
import com.huanghuang.rsintegration.api.RegistrationOptions;
import com.huanghuang.rsintegration.api.machine.MachineBinding;
import com.huanghuang.rsintegration.api.machine.MachineIntegration;
import com.huanghuang.rsintegration.crafting.external.ExternalMachineBindingIndex;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.mods.dungeonsdelight.DungeonsDelightRSModule;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AltarBindingRegistryTest {

    @AfterEach
    void clearExternalMachineBindings() {
        ExternalMachineBindingIndex.clear();
    }

    @BeforeAll
    static void registerGoetyType() {
        if (ModType.byId("goety") == ModType.GENERIC) {
            BatchDelegateRegistry.register("goety", new String[0], new String[]{"goety"},
                    new String[]{"goety", "goety_altar", "goety_component"}, () -> null);
        }
        if (ModType.byId("goety_cursed_infuser") == ModType.GENERIC) {
            BatchDelegateRegistry.register("goety_cursed_infuser", new String[0], new String[]{"goety"},
                    new String[]{"goety_cursed_infuser"}, () -> null);
        }
        if (ModType.byId("pmmo_salvage") == ModType.GENERIC) {
            BatchDelegateRegistry.register("pmmo_salvage", new String[0], new String[]{"pmmo_salvage"},
                    new String[]{"pmmo_salvage"}, () -> null);
        }
        if (ModType.byId(ModIds.ID_ARS_APPARATUS) == ModType.GENERIC) {
            BatchDelegateRegistry.register(ModIds.ID_ARS_APPARATUS, new String[0], new String[]{"apparatus"},
                    new String[]{"apparatus"}, () -> null);
        }
        if (ModType.byId(ModIds.ID_ARS_IMBUEMENT) == ModType.GENERIC) {
            BatchDelegateRegistry.register(ModIds.ID_ARS_IMBUEMENT, new String[0], new String[]{"imbuement"},
                    new String[]{"imbuement"}, () -> null);
        }
        if (ModType.byId(ModIds.ID_FD_SKILLET) == ModType.GENERIC) {
            BatchDelegateRegistry.register(ModIds.ID_FD_SKILLET, new String[0],
                    new String[]{"skillet", "campfire"},
                    new String[]{ModIds.ID_FD_SKILLET}, () -> null);
        }
        if (ModType.byId("farmersdelight_cooking_pot") == ModType.GENERIC) {
            BatchDelegateRegistry.register("farmersdelight_cooking_pot", new String[0],
                    new String[]{"cooking_pot"},
                    new String[]{"farmersdelight_cooking_pot"}, () -> null);
        }
        if (ModType.byId(ModIds.ID_MD_COPPER_POT) == ModType.GENERIC) {
            BatchDelegateRegistry.register(ModIds.ID_MD_COPPER_POT, new String[0],
                    new String[]{"copper_pot"},
                    new String[]{ModIds.ID_MD_COPPER_POT}, () -> null);
        }
        if (ModType.byId(ModIds.ID_DD_MONSTER_POT) == ModType.GENERIC) {
            DungeonsDelightRSModule.INSTANCE.registerModType();
        }
        if (ModType.byId(ModIds.ID_FD_CUTTING_BOARD) == ModType.GENERIC) {
            BatchDelegateRegistry.register(ModIds.ID_FD_CUTTING_BOARD, new String[0],
                    new String[]{"cutting_board"},
                    new String[]{ModIds.ID_FD_CUTTING_BOARD}, () -> null);
        }
    }

    @Test
    void goetyComponentsAreNotExecutableMachines() {
        ModType goety = ModType.byId("goety");

        assertTrue(AltarBindingRegistry.isExecutableBinding(goety, "goety"));
        assertTrue(AltarBindingRegistry.isExecutableBinding(goety, "goety_altar"));
        assertFalse(AltarBindingRegistry.isExecutableBinding(goety, "goety_component"));
        assertFalse(AltarBindingRegistry.isExecutableBinding(
                goety, "goety_component||block.goety.cursed_cage"));
        assertFalse(AltarBindingRegistry.isExecutableBinding(
                goety, "goety_component||block.goety.soul_candlestick"));
    }

    @Test
    void legacyArsBindingCanServeExternalRecipeByBlockAndProcess() {
        ExternalIntegrationRuntime.registerBindingHook();
        ResourceLocation process =
                new ResourceLocation(
                        "rsi_api_smoke", "ars_nouveau/imbuement");
        MachineIntegration machine = mock(MachineIntegration.class);
        when(machine.bindings()).thenReturn(List.of(
                MachineBinding.blocks(
                        Set.of(process),
                        false,
                        new ResourceLocation(
                                "ars_nouveau", "imbuement_chamber")
                )
        ));
        ExternalMachineBindingIndex.install(List.of(
                new RSIIntegrationServices.MachineRegistration(
                        machine, RegistrationOptions.defaults())
        ));
        BindingStorage.BindingEntry legacy =
                new BindingStorage.BindingEntry(
                        new ResourceLocation("minecraft", "overworld"),
                        BlockPos.ZERO,
                        "ars_nouveau_imbuement||block.ars_nouveau.imbuement_chamber",
                        "ars_nouveau:imbuement_chamber",
                        null
                );

        assertTrue(AltarBindingRegistry.isExternalRecipeBinding(
                ModType.EXTERNAL_INTEGRATION,
                mock(Recipe.class),
                legacy,
                process
        ));
    }

    @Test
    void automationBlocklistMatchesDimensionPositionAndBlockIdentity() {
        BindingStorage.BindingEntry entry = new BindingStorage.BindingEntry(
                new ResourceLocation("minecraft", "overworld"), new BlockPos(12, 64, -3),
                "example||block.example.machine", "example:machine", null);
        MachineFavoriteKey key = new MachineFavoriteKey(
                entry.dim(), entry.pos(), entry.blockKey());

        assertTrue(AltarBindingRegistry.isAutomationBlocked(Set.of(key), entry));
        assertFalse(AltarBindingRegistry.isAutomationBlocked(Set.of(), entry));
        assertFalse(AltarBindingRegistry.isAutomationBlocked(Set.of(new MachineFavoriteKey(
                entry.dim(), entry.pos().offset(1, 0, 0), entry.blockKey())), entry));
    }

    @Test
    void biomancyRecipeFoldersDoNotOverrideConcreteMachineTypes() {
        String[][] types = {
                {ModIds.ID_BIOMANCY_DIGESTER, "digesting"},
                {ModIds.ID_BIOMANCY_BIO_LAB, "bio_brewing"},
                {ModIds.ID_BIOMANCY_DECOMPOSER, "decomposing"},
                {ModIds.ID_BIOMANCY_BIO_FORGE, "bio_forging"}
        };
        for (String[] mapping : types) {
            registerLeafType(mapping[0]);
            ModType type = ModType.byId(mapping[0]);
            assertNull(AltarBindingRegistry.normalizeSubType(mapping[1], type));
            assertNull(AltarBindingRegistry.normalizeSubType("third_party", type));
            Recipe<?> recipe = new BiomancyFolderRecipe(new ResourceLocation("biomancy", mapping[1] + "/test"));
            assertNull(AltarBindingRegistry.recipeMachineSubType(recipe, type));
        }
    }

    @Test
    void eidolonMachineCategoriesDistinguishBrazierAndCrucible() {
        registerLeafType(ModIds.EIDOLON);
        assertEquals("brazier", AltarBindingRegistry.normalizeSubType(
                "rituals", ModType.byId(ModIds.EIDOLON)));
        assertEquals("brazier", AltarBindingRegistry.normalizeSubType(
                "ritual", ModType.byId(ModIds.EIDOLON)));
        assertEquals("crucible", AltarBindingRegistry.normalizeSubType(
                "crucible", ModType.byId(ModIds.EIDOLON)));
    }

    @Test
    void kubeJsGeneratedFolderIsNeverTreatedAsMachineSubtype() {
        assertNull(AltarBindingRegistry.normalizeSubType("kjs", ModType.GENERIC));
        assertNull(AltarBindingRegistry.normalizeSubType("kjs", ModType.byId("goety")));
        assertNull(AltarBindingRegistry.normalizeSubType("kjs", null));
    }

    @Test
    void nativeRecipeFoldersStillExposeMachineSubtypes() {
        org.junit.jupiter.api.Assertions.assertEquals("wissen_crystallizer",
                AltarBindingRegistry.recipeSubTypeHint(new ResourceLocation(
                        "wizards_reborn", "wissen_crystallizer/earth_crystal_seed")));
    }

    @Test
    void wizardCrystalInfusionUsesCrystalRitualBinding() {
        registerLeafType(ModIds.WIZARDS_REBORN);
        ModType wr = ModType.byId(ModIds.WIZARDS_REBORN);
        ResourceLocation recipeId = new ResourceLocation(
                "wizards_reborn", "crystal_infusion/apotheosis_ancient_material");
        ModType.configureJei(ModIds.WIZARDS_REBORN, null,
                new String[][]{{CrystalInfusionRecipe.class.getName(), "crystal_ritual"}});

        assertEquals("crystal_ritual", AltarBindingRegistry.normalizeSubType(
                AltarBindingRegistry.recipeSubTypeHint(recipeId), wr));
        String resolved = AltarBindingRegistry.recipeMachineSubType(
                new CrystalInfusionRecipe(recipeId), wr);
        assertEquals("crystal_ritual", resolved);
        assertEquals("crystal_ritual", AltarBindingRegistry.bindingSubTypeFilter(
                resolved, wr, true));
        assertEquals("arcane_iterator", AltarBindingRegistry.bindingSubTypeFilter(
                "crystal_ritual", wr, false));
    }

    @Test
    void monsterCookingAndIntegrationFoldersKeepMonsterPotBindings() {
        ModType type = ModType.byId(ModIds.ID_DD_MONSTER_POT);
        for (String path : List.of("cooking/meals/monster_stew",
                "integration/twilightforest/cooking/drinks/liveroot_beer")) {
            ResourceLocation recipeId = new ResourceLocation("dungeonsdelight", path);
            assertNull(AltarBindingRegistry.normalizeSubType(
                    AltarBindingRegistry.recipeSubTypeHint(recipeId), type));
        }
        assertTrue(AltarBindingRegistry.isExecutableBinding(type,
                "dungeonsdelight_monster_pot||block.dungeonsdelight.monster_pot"));
        assertEquals(ModIds.ID_FD_COOKING_POT, ModType.fromBlockKey(
                "farmersdelight_cooking_pot||block.farmersdelight.cooking_pot").id());
    }

    @Test
    void sharedCookingRecipeLeavesAreNotFilteredByRecipeClassSubtype() {
        assertTrue(AltarBindingRegistry.isSharedCookingPotLeaf(
                ModType.byId("farmersdelight_cooking_pot")));
        assertTrue(AltarBindingRegistry.isSharedCookingPotLeaf(
                ModType.byId(ModIds.ID_MD_COPPER_POT)));
        assertTrue(AltarBindingRegistry.isSharedCookingPotLeaf(
                ModType.byId(ModIds.ID_DD_MONSTER_POT)));
        assertFalse(AltarBindingRegistry.isSharedCookingPotLeaf(
                ModType.byId("farmersdelight")));
    }

    @Test
    void leafSpellWorkstationsIgnoreRecipeGroupingPaths() {
        registerLeafType("iss_csw_spell_forge");
        registerLeafType("irons_spellbooks_scroll_forge");
        registerLeafType("irons_spellbooks_arcane_anvil");

        assertNull(AltarBindingRegistry.normalizeSubType("amalgamator",
                ModType.byId("iss_csw_spell_forge")));
        assertNull(AltarBindingRegistry.normalizeSubType("irons_spellbooks",
                ModType.byId("irons_spellbooks_scroll_forge")));
        assertNull(AltarBindingRegistry.normalizeSubType("irons_spellbooks",
                ModType.byId("irons_spellbooks_arcane_anvil")));
    }

    private static void registerLeafType(String id) {
        if (ModType.byId(id) == ModType.GENERIC) {
            BatchDelegateRegistry.register(id, new String[0], new String[]{id}, new String[]{id}, () -> null);
        }
    }

    @Test
    void altarRecipeFoldersDoNotOverrideTheirOnlyMachineType() {
        for (String id : List.of(ModIds.TOUHOU_LITTLE_MAID, ModIds.ID_CTHULHU_FLESH_ALTAR)) {
            registerLeafType(id);
            ModType type = ModType.byId(id);
            assertNull(AltarBindingRegistry.normalizeSubType("altar", type));
            assertNull(AltarBindingRegistry.normalizeSubType("custom_recipes", type));
            assertNull(AltarBindingRegistry.recipeMachineSubType(new BiomancyFolderRecipe(
                    new ResourceLocation("test", "custom_recipes/altar_output")), type));
        }
    }

    private record BiomancyFolderRecipe(ResourceLocation id) implements Recipe<Container> {
        @Override public boolean matches(Container container, Level level) { return false; }
        @Override public ItemStack assemble(Container container, RegistryAccess access) { return ItemStack.EMPTY; }
        @Override public boolean canCraftInDimensions(int width, int height) { return false; }
        @Override public ItemStack getResultItem(RegistryAccess access) { return ItemStack.EMPTY; }
        @Override public ResourceLocation getId() { return id; }
        @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        @Override public RecipeType<?> getType() { return RecipeType.CRAFTING; }
    }

    private static final class CrystalInfusionRecipe implements Recipe<Container> {
        private final ResourceLocation id;

        private CrystalInfusionRecipe(ResourceLocation id) {
            this.id = id;
        }

        @Override public boolean matches(Container container, Level level) { return false; }
        @Override public ItemStack assemble(Container container, RegistryAccess access) { return ItemStack.EMPTY; }
        @Override public boolean canCraftInDimensions(int width, int height) { return false; }
        @Override public ItemStack getResultItem(RegistryAccess access) { return ItemStack.EMPTY; }
        @Override public ResourceLocation getId() { return id; }
        @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        @Override public RecipeType<?> getType() { return RecipeType.CRAFTING; }
    }
}
