package com.huanghuang.rsintegration.mods.arsnouveau;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.enchantment.Enchantment;

import java.util.List;
import java.util.Map;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;

class ArsDynamicApparatusRecipeTest extends BootstrapTest {
    @Test
    void preparedInputRecoveryRestoresOnlyRsiAddedMetadataAndUsesActualCount() {
        ItemStack material = new ItemStack(Items.DIAMOND_HELMET, 3);
        material.getOrCreateTag().putString("owner", "original");
        ItemStack prepared = material.copy();
        prepared.getOrCreateTag().put("an_stack_perks", new CompoundTag());

        ItemStack recovered = ArsDynamicApparatusRecipe.restorePreparedInput(
                material, prepared, prepared.copyWithCount(1));

        assertEquals(1, recovered.getCount());
        assertTrue(ItemStack.isSameItemSameTags(material, recovered));
    }

    @Test
    void preparedInputRecoveryDoesNotNormalizeOutputOrForeignMetadata() {
        ItemStack material = new ItemStack(Items.DIAMOND_HELMET);
        ItemStack prepared = material.copy();
        prepared.getOrCreateTag().putInt("tier", 0);
        ItemStack output = prepared.copy();
        output.getOrCreateTag().putInt("tier", 1);

        ItemStack recovered = ArsDynamicApparatusRecipe.restorePreparedInput(
                material, prepared, output);

        assertTrue(ItemStack.isSameItemSameTags(output, recovered));
        assertEquals(1, recovered.getTag().getInt("tier"));
    }

    @Test
    void levelOneEnchantStartsFromPlainBook() {
        var input = ArsDynamicApparatusRecipe.buildEnchantmentInput(Enchantments.FIRE_ASPECT, 1);
        var output = ArsDynamicApparatusRecipe.buildEnchantmentOutput(
                input, Enchantments.FIRE_ASPECT, 1);

        assertTrue(input.is(Items.BOOK));
        assertTrue(output.is(Items.ENCHANTED_BOOK));
        assertEquals(1, EnchantmentHelper.getEnchantments(output)
                .getOrDefault(Enchantments.FIRE_ASPECT, 0));
    }

    @Test
    void levelFourEnchantRequiresTheExactLevelThreeBook() {
        var input = ArsDynamicApparatusRecipe.buildEnchantmentInput(Enchantments.BLOCK_EFFICIENCY, 4);
        var output = ArsDynamicApparatusRecipe.buildEnchantmentOutput(
                input, Enchantments.BLOCK_EFFICIENCY, 4);

        assertTrue(input.getItem() instanceof EnchantedBookItem);
        assertEquals(3, EnchantmentHelper.getEnchantments(input)
                .getOrDefault(Enchantments.BLOCK_EFFICIENCY, 0));
        assertEquals(4, EnchantmentHelper.getEnchantments(output)
                .getOrDefault(Enchantments.BLOCK_EFFICIENCY, 0));
    }

    @Test
    void tierZeroArmorMaterialUsesTheNormalTaglessPerkRepresentation() {
        var input = new net.minecraft.world.item.ItemStack(Items.DIAMOND_HELMET);
        input.getOrCreateTag().putInt("Damage", 0);
        CompoundTag perkData = new CompoundTag();
        perkData.putInt("tier", 0);
        perkData.putString("color", "");
        perkData.put("perks", new net.minecraft.nbt.ListTag());
        input.getOrCreateTag().put("an_stack_perks", perkData);

        ArsDynamicApparatusRecipe.stripDefaultTierZeroPerkData(input);

        assertTrue(input.hasTag());
        assertEquals(1, input.getTag().size());
        assertTrue(input.getTag().contains("Damage"));
    }
    @Test
    void arsFreezesDistinctPredecessorRecipesAndReusesAnExactIntermediate() {
        var one = new EnchantmentRecipe(1, Enchantments.BLOCK_EFFICIENCY);
        var two = new EnchantmentRecipe(2, Enchantments.BLOCK_EFFICIENCY);
        var three = new EnchantmentRecipe(3, Enchantments.BLOCK_EFFICIENCY);
        var unrelated = new EnchantmentRecipe(2, Enchantments.SHARPNESS);
        var huge = new EnchantmentRecipe(65, Enchantments.BLOCK_EFFICIENCY);
        try (var access = mockStatic(ArsTileAccess.class)) {
            for (var recipe : List.of(one, two, three, unrelated, huge)) {
                access.when(() -> ArsTileAccess.recipeTypeId(recipe))
                        .thenReturn(ArsRecipeClassifier.TYPE_ENCHANTMENT);
            }
            var output = ArsDynamicApparatusRecipe.canonicalEnchantmentOutput(three);
            var target = ArsDynamicApparatusRecipe.freezeTarget(three, output, null);
            var intermediate = target.terminalInputs().get(0).ingredient().getItems()[0];
            var variants = ArsDynamicApparatusRecipe.freezePredecessors(
                    three, intermediate, List.of(unrelated, two, one));
            assertEquals(List.of(two.getId(), one.getId()),
                    variants.stream().map(ImmutableRecipeGraph.RecipeNode::recipeId).toList());
            var root = ImmutableRecipeGraphProjector.projectRecipe(three.getId(), output,
                    target.terminalInputs(), ModIds.ID_ARS_APPARATUS, three.getId());
            var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                    new ImmutableRecipeGraph(Map.of()), root, variants);
            var book = ImmutableRecipeGraphProjector.material(new ItemStack(Items.BOOK), false);
            var coal = ImmutableRecipeGraphProjector.material(new ItemStack(Items.COAL), false);
            var exactTwo = ImmutableRecipeGraphProjector.material(intermediate, true);
            var demand = List.of(new IngredientRef(List.of(root.output()), 1));

            var full = PureRecipePlanner.resolve(graph, Map.of(book, 1, coal, 3), demand, 32);
            assertTrue(full.feasible(), full.toString());
            assertEquals(List.of(one.getId(), two.getId(), three.getId()),
                    full.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
            var reuse = PureRecipePlanner.resolve(graph, Map.of(exactTwo, 1, coal, 1), demand, 32);
            assertTrue(reuse.feasible(), reuse.toString());
            assertEquals(1, reuse.steps().size());
            assertFalse(PureRecipePlanner.resolve(graph, Map.of(book, 1, coal, 2), demand, 32).feasible());
            assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class,
                    () -> ArsDynamicApparatusRecipe.freezePredecessors(huge, intermediate, List.of()));
        }
    }

    static final class EnchantmentRecipe extends ShapelessRecipe {
        final Enchantment enchantment;
        final int enchantLevel;
        final List<Ingredient> pedestalItems = List.of(Ingredient.of(Items.COAL));

        EnchantmentRecipe(int level, Enchantment enchantment) {
            super(new ResourceLocation("test", "ars_" + enchantment.getDescriptionId().replace('.', '_') + level),
                    "", CraftingBookCategory.MISC, new ItemStack(Items.ENCHANTED_BOOK), NonNullList.create());
            this.enchantment = enchantment;
            this.enchantLevel = level;
        }
    }
}
