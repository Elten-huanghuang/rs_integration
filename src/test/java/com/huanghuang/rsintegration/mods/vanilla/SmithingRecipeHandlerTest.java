package com.huanghuang.rsintegration.mods.vanilla;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;

import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;

import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SmithingRecipeHandlerTest extends BootstrapTest {

    @BeforeAll
    static void registerSmithingTypeForClassificationTest() {
        if (ModType.findById("smithing") == null) {
            BatchDelegateRegistry.register("smithing", new String[]{
                    "net.minecraft.world.item.crafting.SmithingTransformRecipe",
                    "net.minecraft.world.item.crafting.SmithingTrimRecipe"
            }, new String[]{"smithing_table"}, new String[]{"smithing"}, () -> null);
        }
    }

    @Test
    void actualAssemblyPreservesRepairCostAndModifierInsteadOfRebuildingABareTool() throws Exception {
        ItemStack base = new ItemStack(Items.WOODEN_SWORD);
        base.setTag(net.minecraft.nbt.TagParser.parseTag(
                "{Unbreakable:1b,RepairCost:8,Damage:0,itemModifier:\"celestial_forge:vicious\"}"));
        CompoundTag original = base.getTag().copy();
        for (var item : List.of(Items.STONE_SWORD, Items.IRON_SWORD,
                Items.DIAMOND_SWORD, Items.NETHERITE_SWORD)) {
            var recipe = new SmithingTransformRecipe(new ResourceLocation("test:modified_upgrade"),
                    Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                    Ingredient.of(base.getItem()), Ingredient.of(Items.NETHERITE_INGOT), new ItemStack(item));
            base = SmithingRecipeHandler.assembleWithBase(recipe, base, RegistryAccess.EMPTY);
            assertEquals(original, base.getTag());
        }
    }

    @Test
    void eachActualVanillaAssemblyCopiesTheUnbreakableBaseState() {
        var upgrades = List.of(Items.STONE_SWORD, Items.IRON_SWORD,
                Items.DIAMOND_SWORD, Items.NETHERITE_SWORD);
        ItemStack base = new ItemStack(Items.WOODEN_SWORD);
        base.getOrCreateTag().putBoolean("Unbreakable", true);
        base.setDamageValue(0);
        for (var outputItem : upgrades) {
            var transform = new SmithingTransformRecipe(
                    new ResourceLocation("test", "upgrade_" + upgrades.indexOf(outputItem)),
                    Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                    Ingredient.of(base.getItem()), Ingredient.of(Items.NETHERITE_INGOT),
                    new ItemStack(outputItem));
            ItemStack demanded = new ItemStack(outputItem);
            demanded.getOrCreateTag().putInt("Unbreakable", 1);
            var specs = requireDemanded(transform, demanded);
            assertTrue(com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher.test(
                    specs.get(1).ingredient(), base));
            assertFalse(com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher.test(
                    specs.get(1).ingredient(), new ItemStack(base.getItem())));
            base = SmithingRecipeHandler.assembleTransform(transform, List.of(
                    new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), base,
                    new ItemStack(Items.NETHERITE_INGOT)), RegistryAccess.EMPTY);
            assertTrue(base.getTag().getBoolean("Unbreakable"));
            assertEquals(0, base.getDamageValue());
        }
    }

    private static List<IngredientSpec> requireDemanded(SmithingTransformRecipe recipe, ItemStack output) {
        return SmithingRecipeHandler.requireDemandedOutputTag(recipe,
                new SmithingRecipeHandler().getIngredients(recipe), output);
    }

    @Test
    void actualBaseNbtIsRenderedAndPreservedByAssembly() {
        SmithingTransformRecipe recipe = recipe();
        ItemStack base = taggedChestplate("bound-variant");
        ItemStack result = SmithingRecipeHandler.assembleTransform(recipe, List.of(
                new ItemStack(Items.NETHERITE_INGOT),
                base,
                new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)),
                RegistryAccess.EMPTY);

        assertTrue(result.is(Items.NETHERITE_CHESTPLATE));
        assertEquals("bound-variant", result.getTag().getString("rsi_test_variant"));
    }

    @Test
    void previewSelectsTheConcreteTaggedBaseAndPinsItsNbt() {
        SmithingTransformRecipe recipe = recipe();
        ItemStack selected = taggedChestplate("selected");
        CompoundTag otherTag = new CompoundTag();
        otherTag.putString("rsi_test_variant", "other");
        Map<StackKey, Integer> available = Map.of(
                new StackKey(selected.getItem(), selected.getTag().toString()), 1,
                new StackKey(Items.DIAMOND_CHESTPLATE, otherTag.toString()), 0);

        ItemStack actual = SmithingRecipeHandler.selectAvailableBase(recipe, available, 1);
        List<IngredientSpec> exact = SmithingRecipeHandler.requireExactBase(
                recipe, new SmithingRecipeHandler().getIngredients(recipe), actual);
        ItemStack previewOutput = SmithingRecipeHandler.assembleWithBase(
                recipe, actual, RegistryAccess.EMPTY);
        ItemStack wrongVariant = taggedChestplate("wrong");

        assertEquals("selected", actual.getTag().getString("rsi_test_variant"));
        assertTrue(exact.get(1).ingredient().test(actual));
        assertFalse(exact.get(1).ingredient().test(wrongVariant));
        assertEquals("selected", previewOutput.getTag().getString("rsi_test_variant"));
    }

    @Test
    void implicitBaseRespectsTheOutputTagAndMaterialLockBeforeStockOnlySearch() {
        var template = new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE);
        var addition = new ItemStack(Items.NETHERITE_INGOT);
        var allowedBase = Ingredient.of(Items.DIAMOND_CHESTPLATE, Items.GOLDEN_CHESTPLATE);
        var recipe = new SmithingTransformRecipe(ResourceLocation.parse("test:implicit_base"),
                Ingredient.of(template), allowedBase, Ingredient.of(addition), new ItemStack(Items.NETHERITE_CHESTPLATE));
        var chosen = taggedChestplate("chosen");
        var other = taggedChestplate("other");
        var requested = SmithingRecipeHandler.assembleWithBase(recipe, chosen, RegistryAccess.EMPTY);
        var declared = new SmithingRecipeHandler().getIngredients(recipe);
        var key = MaterialLocks.key(recipe.getId(), allowedBase);
        var locked = MaterialLocks.narrowSpecs(recipe.getId(), declared, Map.of(key, chosen));
        assertNull(SmithingRecipeHandler.requireExecutionBase(recipe, locked, other, requested));
        var goldLock = MaterialLocks.narrowSpecs(recipe.getId(), declared,
                Map.of(key, new ItemStack(Items.GOLDEN_CHESTPLATE)));
        var specs = SmithingRecipeHandler.requireExecutionBase(recipe, locked, null, requested);
        assertNotNull(specs);
        var goldSpecs = SmithingRecipeHandler.requireExecutionBase(recipe, goldLock, null, requested);
        assertNotNull(goldSpecs);
        assertFalse(goldSpecs.get(1).ingredient().test(chosen));
        var goldWithRequestedTag = new ItemStack(Items.GOLDEN_CHESTPLATE);
        goldWithRequestedTag.setTag(chosen.getTag().copy());
        assertTrue(goldSpecs.get(1).ingredient().test(goldWithRequestedTag));
        var roots = specs.stream().map(ImmutableRecipeGraphProjector::projectIngredient).toList();
        var stock = new HashMap<>(Map.of(StackKey.of(template, true), 1L, StackKey.of(addition, true), 1L,
                StackKey.of(other, true), 1L));
        var empty = new ImmutableRecipeGraph(Map.of());
        assertFalse(PureRecipePlanner.resolve(empty, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20).feasible());
        stock.put(StackKey.of(chosen, true), 1L);
        var result = PureRecipePlanner.resolve(empty, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20);
        assertTrue(result.feasible());
        var graph = PurePlanGraphAdapter.toOutputGraph(result, stock);
        assertTrue(ItemStack.isSameItemSameTags(chosen,
                graph.rootDemands().get(1).allocations().get(0).material().toStack(1)));
    }

    @Test
    void frozenTransformPreservesTheLockedBaseFromPlanningThroughRealAssembly() throws Exception {
        var template = new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE);
        var addition = new ItemStack(Items.NETHERITE_INGOT);
        var allowedBase = Ingredient.of(Items.DIAMOND_CHESTPLATE, Items.GOLDEN_CHESTPLATE);
        var recipe = new SmithingTransformRecipe(new ResourceLocation("test:frozen_transform"),
                Ingredient.of(template), allowedBase, Ingredient.of(addition), new ItemStack(Items.NETHERITE_CHESTPLATE));
        var chosen = taggedChestplate("chosen");
        var wrong = taggedChestplate("wrong");
        String key = MaterialLocks.key(recipe.getId(), allowedBase);
        var locks = Map.of(key, new ItemStack(Items.DIAMOND_CHESTPLATE));
        assertThrows(IllegalArgumentException.class, () -> SmithingRecipeHandler.freezeTransformInputs(
                recipe, chosen, null, Map.of(key, new ItemStack(Items.GOLDEN_CHESTPLATE)), RegistryAccess.EMPTY));
        var frozen = SmithingRecipeHandler.freezeTransformInputs(recipe, chosen, null, locks, RegistryAccess.EMPTY);
        var roots = frozen.terminalInputs().stream().map(ImmutableRecipeGraphProjector::projectIngredient).toList();
        var absent = Map.of(StackKey.of(template, true), 1L, StackKey.of(addition, true), 1L,
                StackKey.of(wrong, true), 1L);
        var empty = new ImmutableRecipeGraph(Map.of());
        assertFalse(PureRecipePlanner.resolve(empty, ImmutableRecipeGraphProjector.projectAvailability(absent),
                roots, 20).feasible());
        var stock = new HashMap<>(absent);
        stock.put(StackKey.of(chosen, true), 1L);
        var result = PureRecipePlanner.resolve(empty, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20);
        var graph = PurePlanGraphAdapter.toOutputGraph(result, stock);
        var inputs = graph.rootDemands().stream().flatMap(root -> root.allocations().stream())
                .map(allocation -> allocation.material().toStack((int) allocation.quantity())).toList();
        var player = mock(ServerPlayer.class);
        var inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);
        var menu = mock(InventoryMenu.class);
        var menuField = Player.class.getField("inventoryMenu");
        menuField.setAccessible(true);
        menuField.set(player, menu);
        player.containerMenu = menu;
        inventory.setItem(0, template.copy());
        inventory.setItem(1, wrong.copy());
        inventory.setItem(2, chosen.copy());
        inventory.setItem(3, addition.copy());
        try (var ledger = ExtractionLedger.external()) {
            var reserved = inputs.stream().map(stack -> ledger.reserveExactToEndpoint(
                    stack, stack.getCount(), null, player, Level.OVERWORLD, BlockPos.ZERO)).toList();
            assertEquals(3, reserved.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(ledger.commitToEndpoint(null, player));
            var output = SmithingRecipeHandler.assembleTransform(recipe, reserved, RegistryAccess.EMPTY);
            assertTrue(ItemStack.isSameItemSameTags(frozen.output(), output));
            assertEquals(chosen.getTag(), output.getTag());
            assertTrue(inventory.getItem(0).isEmpty());
            assertTrue(ItemStack.isSameItemSameTags(wrong, inventory.getItem(1)));
            assertTrue(inventory.getItem(2).isEmpty());
            assertTrue(inventory.getItem(3).isEmpty());
            ledger.settleAllCommitted();
        }
    }

    @Test
    void transformOutputNbtIsDeclaredAsRuntimeDependent() {
        assertTrue(new SmithingRecipeHandler().hasRuntimeDependentPrimaryNbt(recipe()));
    }

    @Test
    void smithingSubclassUsesTheSmithingExecutionType() {
        SmithingTransformRecipe wrapped = new SmithingTransformRecipe(
                new ResourceLocation("test", "wrapped_smithing"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.DIAMOND_CHESTPLATE),
                Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_CHESTPLATE)) {};

        assertEquals(ModType.byId("smithing"), ModType.classifyRecipe(wrapped));
    }

    @Test
    void demandedOutputTagPinsTheSmithingBaseVariant() {
        SmithingTransformRecipe recipe = recipe();
        ItemStack demanded = new ItemStack(Items.NETHERITE_CHESTPLATE);
        demanded.getOrCreateTag().putString("rsi_test_variant", "selected");

        List<IngredientSpec> exact = SmithingRecipeHandler.requireDemandedOutputTag(
                recipe, new SmithingRecipeHandler().getIngredients(recipe), demanded);

        assertTrue(exact.get(1).ingredient().test(taggedChestplate("selected")));
        assertFalse(exact.get(1).ingredient().test(taggedChestplate("other")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{Damage:1325,Enchantments:[{id:\"minecraft:sharpness\",lvl:2s}]}",
            "{Damage:1026,Enchantments:[{id:\"minecraft:sharpness\",lvl:2s}],apoth.equipment:1b}"
    })
    void defaultDamageOnlyDisplayOutputAllowsThePreselectedEnchantedDamagedBase(String selectedTag) throws Exception {
        SmithingTransformRecipe recipe = new SmithingTransformRecipe(
                new ResourceLocation("test", "damage_only_upgrade"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.DIAMOND_SWORD), Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_SWORD));
        ItemStack displayedOutput = new ItemStack(Items.NETHERITE_SWORD);
        displayedOutput.getOrCreateTag().putInt("Damage", 0);
        ItemStack selectedSword = new ItemStack(Items.DIAMOND_SWORD);
        selectedSword.setTag(TagParser.parseTag(selectedTag));

        List<IngredientSpec> specs = SmithingRecipeHandler.requireDemandedOutputTag(
                recipe, new SmithingRecipeHandler().getIngredients(recipe), displayedOutput);

        assertFalse(IngredientMatcher.requiresNbt(specs.get(1).ingredient()));
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), selectedSword));

        CountedOperationMaterials materials = new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(0, specs.get(0)), new Pool().add(Origin.INITIAL,
                        new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1))
                .add(MaterialPlan.graphSlot(1, specs.get(1)), new Pool().add(Origin.INITIAL, selectedSword, 1))
                .add(MaterialPlan.graphSlot(2, specs.get(2)), new Pool().add(Origin.INITIAL, new ItemStack(Items.NETHERITE_INGOT), 1))
                .build();
        List<ItemStack> batch = materials.batchMaterials(0, 0, 1).stream().map(ReservedMaterial::stack).toList();
        ItemStack assembled = SmithingRecipeHandler.assembleTransform(recipe, batch, RegistryAccess.EMPTY);

        assertTrue(assembled.is(Items.NETHERITE_SWORD));
        assertEquals(selectedSword.getTag(), batch.get(1).getTag());
        assertEquals(selectedSword.getTag(), assembled.getTag());
        assertTrue(IngredientMatcher.matchesProducedOutput(displayedOutput, assembled));

        List<IngredientSpec> exactSelection = SmithingRecipeHandler.requireExactBase(
                recipe, specs, selectedSword);
        assertSame(exactSelection, SmithingRecipeHandler.requireDemandedOutputTag(
                recipe, exactSelection, displayedOutput));
        ItemStack otherSword = selectedSword.copy();
        otherSword.getTag().putInt("Damage", 1324);
        assertTrue(IngredientMatcher.test(exactSelection.get(1).ingredient(), selectedSword));
        assertFalse(IngredientMatcher.test(exactSelection.get(1).ingredient(), otherSword));
        assertThrows(IllegalArgumentException.class, () -> new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(1, exactSelection.get(1)), new Pool().add(Origin.INITIAL, otherSword, 1)));
    }

    @Test
    void defaultDamageDisplayPreservesTheRecipesStrictBaseRequirement() {
        ItemStack pristineBase = new ItemStack(Items.DIAMOND_SWORD);
        pristineBase.setDamageValue(0);
        ItemStack displayedOutput = new ItemStack(Items.NETHERITE_SWORD);
        displayedOutput.setDamageValue(0);
        SmithingTransformRecipe recipe = new SmithingTransformRecipe(
                new ResourceLocation("test", "strict_pristine_upgrade"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                StrictNBTIngredient.of(pristineBase), Ingredient.of(Items.NETHERITE_INGOT), displayedOutput);
        List<IngredientSpec> original = new SmithingRecipeHandler().getIngredients(recipe);

        List<IngredientSpec> specs = SmithingRecipeHandler.requireDemandedOutputTag(
                recipe, original, displayedOutput);

        assertSame(original, specs);
        assertTrue(IngredientMatcher.requiresNbt(specs.get(1).ingredient()));
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), pristineBase));
        ItemStack damagedBase = pristineBase.copy();
        damagedBase.setDamageValue(1);
        assertFalse(IngredientMatcher.test(specs.get(1).ingredient(), damagedBase));
        assertThrows(IllegalArgumentException.class, () -> new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(1, specs.get(1)), new Pool().add(Origin.INITIAL, damagedBase, 1)));
    }

    private static SmithingTransformRecipe recipe() {
        return new SmithingTransformRecipe(
                new ResourceLocation("test", "tagged_chestplate_upgrade"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.DIAMOND_CHESTPLATE),
                Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_CHESTPLATE));
    }

    private static ItemStack taggedChestplate(String variant) {
        ItemStack stack = new ItemStack(Items.DIAMOND_CHESTPLATE);
        stack.getOrCreateTag().putString("rsi_test_variant", variant);
        return stack;
    }
}
