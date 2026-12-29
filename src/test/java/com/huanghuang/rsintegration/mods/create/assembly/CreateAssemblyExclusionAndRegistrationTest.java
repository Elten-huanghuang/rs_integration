package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.recipe.GenericRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.compat.jei.ConversionRecipe;
import com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies {@link CreateAssemblyRegistration}'s full public API, idempotency,
 * display-only &amp; fan exclusion rules via {@link ModType#registerRecipeExclusion},
 * and preservation of vanilla smelting/smoking/blasting and Encased Fan crafting.
 */
class CreateAssemblyExclusionAndRegistrationTest extends BootstrapTest {

    @Test
    void allSevenRegistrationEntrypointsAreIdempotentAndWireTypesHandlersHintsAndExclusions() {
        // Call all 7 entrypoints twice to verify strict idempotency
        for (int pass = 0; pass < 2; pass++) {
            CreateAssemblyRegistration.registerModTypes();
            CreateAssemblyRegistration.registerBindings();
            CreateAssemblyRegistration.registerHandlers();
            CreateAssemblyRegistration.registerExclusions();
            CreateAssemblyRegistration.registerStateRules();
            CreateAssemblyRegistration.registerPrerequisiteChecks();
            CreateAssemblyRegistration.registerHints();
        }

        ModType crafter = ModType.findById(CreateModIds.ID_MECHANICAL_CRAFTER);
        ModType assembly = ModType.findById(CreateModIds.ID_SEQUENCED_ASSEMBLY);
        assertNotNull(crafter);
        assertNotNull(assembly);
        assertEquals(ModType.PureProjectionAudit.CONDITIONAL, crafter.pureProjectionAudit());
        assertEquals(ModType.PureProjectionAudit.CONDITIONAL, assembly.pureProjectionAudit());

        // JEI UID mappings
        assertEquals(CreateModIds.ID_MECHANICAL_CRAFTER,
                ModType.filterForJeiUid(CreateModIds.JEI_MECHANICAL_CRAFTING));
        assertEquals(CreateModIds.ID_MECHANICAL_CRAFTER,
                ModType.filterForJeiUid(CreateModIds.JEI_AUTOMATIC_SHAPED));
        assertNotNull(ModType.filterForJeiUid(CreateModIds.JEI_SEQUENCED_ASSEMBLY));

        // Delegates instantiate cleanly on server (zero client classloading)
        assertNotNull(BatchDelegateRegistry.createDelegate(crafter));
        assertEquals(MechanicalCrafterBatchDelegate.class,
                BatchDelegateRegistry.createDelegate(crafter).getClass());
        assertNotNull(BatchDelegateRegistry.createDelegate(assembly));
        assertEquals(SequencedAssemblyBatchDelegate.class,
                BatchDelegateRegistry.createDelegate(assembly).getClass());

        // Hints registered via CreateMachineHints
        List<String> crafterHints = CreateMachineHints.tooltipKeys(crafter);
        List<String> assemblyHints = CreateMachineHints.tooltipKeys(assembly);
        assertFalse(crafterHints.isEmpty());
        assertFalse(assemblyHints.isEmpty());
        assertTrue(crafterHints.contains("rsi.create.hint.crafter_topology"));
        assertTrue(assemblyHints.contains("rsi.create.hint.assembly_machines"));

        // SequencedAssemblyRecipe classified and claimed cleanly
        SequencedAssemblyRecipe seq = new SequencedAssemblyPipelineTest.TestSequencedAssemblyRecipe(
                new ResourceLocation("create", "sequenced_assembly/reg_check"),
                Ingredient.of(Items.IRON_INGOT),
                new ItemStack(Items.IRON_NUGGET),
                1,
                List.of(SequencedAssemblyPipelineTest.mockPressingStep("reg_press", Items.IRON_NUGGET)),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)));
        assertEquals(assembly, ModType.classifyRecipe(seq));
        assertEquals(SequencedAssemblyRecipeHandler.class, ModRecipeHandlers.claimFor(seq).winner().getClass());
    }

    @Test
    void exclusionsBlockFanAndDisplayRecipesWhilePreservingVanillaFurnacesAndEncasedFanCrafting() {
        CreateAssemblyRegistration.registerModTypes();
        CreateAssemblyRegistration.registerHandlers();
        CreateAssemblyRegistration.registerExclusions();

        // Excluded Create fan recipes -> ModType.classifyRecipe MUST return null and no handler claims them
        SplashingRecipe splashing = mock(SplashingRecipe.class);
        when(splashing.getId()).thenReturn(new ResourceLocation("create", "splashing/gravel"));
        assertNull(ModType.classifyRecipe(splashing));
        assertNull(ModRecipeHandlers.claimFor(splashing).winner());

        HauntingRecipe haunting = mock(HauntingRecipe.class);
        when(haunting.getId()).thenReturn(new ResourceLocation("create", "haunting/soul_sand"));
        assertNull(ModType.classifyRecipe(haunting));
        assertNull(ModRecipeHandlers.claimFor(haunting).winner());

        // Excluded display-only recipes (conversion / mystery_conversion / log stripping fake)
        ConversionRecipe conversion = mock(ConversionRecipe.class);
        when(conversion.getId()).thenReturn(new ResourceLocation("create", "conversion/mystery_blaze_burner"));
        assertNull(ModType.classifyRecipe(conversion));
        assertNull(ModRecipeHandlers.claimFor(conversion).winner());

        SequencedAssemblyRecipe manualOnlySeq = new SequencedAssemblyPipelineTest.TestSequencedAssemblyRecipe(
                new ResourceLocation("create", "sequenced_assembly/secret_manual_only"),
                Ingredient.of(Items.GOLD_INGOT),
                new ItemStack(Items.GOLD_NUGGET),
                1,
                List.of(SequencedAssemblyPipelineTest.mockPressingStep("manual_press", Items.GOLD_NUGGET)),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_BLOCK), 1.0F)));
        // _manual_only is excluded from automated SequencedAssemblyRecipeHandler/classifier,
        // while NOT globally excluded by ModType so ManualApplicationRecipe & Occultism rituals stay intact!
        assertNull(ModType.classifyRecipe(manualOnlySeq));
        assertNull(ModRecipeHandlers.claimFor(manualOnlySeq).winner());

        // A non-Create recipe carrying _manual_only MUST NOT be killed by global ModType exclusions
        // (protects ManualApplicationRecipe & Occultism #create:automation_ignore recipes).
        SmithingTransformRecipe manualNonCreate = new SmithingTransformRecipe(
                new ResourceLocation("occultism", "ritual/test_manual_only"),
                Ingredient.EMPTY,
                Ingredient.of(Items.GOLD_INGOT),
                Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_INGOT));
        assertNotNull(ModType.classifyRecipe(manualNonCreate));

        // Vanilla Smelting / Smoking / Blasting remain completely unaffected!
        SmeltingRecipe smelting = new SmeltingRecipe(
                new ResourceLocation("minecraft", "iron_ingot_from_smelting"),
                "", CookingBookCategory.MISC,
                Ingredient.of(Items.RAW_IRON), new ItemStack(Items.IRON_INGOT), 0.7F, 200);
        SmokingRecipe smoking = new SmokingRecipe(
                new ResourceLocation("minecraft", "cooked_beef_from_smoking"),
                "", CookingBookCategory.FOOD,
                Ingredient.of(Items.BEEF), new ItemStack(Items.COOKED_BEEF), 0.35F, 100);
        BlastingRecipe blasting = new BlastingRecipe(
                new ResourceLocation("minecraft", "iron_ingot_from_blasting"),
                "", CookingBookCategory.MISC,
                Ingredient.of(Items.RAW_IRON), new ItemStack(Items.IRON_INGOT), 0.7F, 100);

        assertFalse(com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules.isExcludedRecipe(smelting));
        assertFalse(com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules.isExcludedRecipe(smoking));
        assertFalse(com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules.isExcludedRecipe(blasting));

        // Crafting the Create Encased Fan block itself MUST remain completely unobstructed!
        ShapedRecipe encasedFanCrafting = new ShapedRecipe(
                new ResourceLocation("create", "crafting/kinetics/encased_fan"),
                "", CraftingBookCategory.MISC,
                1, 3,
                NonNullList.of(
                        Ingredient.EMPTY,
                        Ingredient.of(Items.STICK),
                        Ingredient.of(Items.OAK_PLANKS),
                        Ingredient.of(Items.IRON_INGOT)),
                new ItemStack(Items.PISTON));
        assertFalse(com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules.isExcludedRecipe(encasedFanCrafting));
        assertEquals(GenericRecipeHandler.class, ModRecipeHandlers.claimFor(encasedFanCrafting).winner().getClass());
    }
}
