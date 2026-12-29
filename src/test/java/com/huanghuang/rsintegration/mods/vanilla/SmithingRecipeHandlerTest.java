package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.VanillaSmithingSupport;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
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

import static org.junit.jupiter.api.Assertions.*;

class SmithingRecipeHandlerTest extends BootstrapTest {
    private static final SmithingRecipeHandler HANDLER = new SmithingRecipeHandler();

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
        base.setTag(TagParser.parseTag("{Unbreakable:1b,RepairCost:8,Damage:0,itemModifier:\"celestial_forge:vicious\"}"));
        CompoundTag original = base.getTag().copy();
        for (var item : List.of(Items.STONE_SWORD, Items.IRON_SWORD, Items.DIAMOND_SWORD, Items.NETHERITE_SWORD)) {
            var recipe = transform("modified_upgrade", base.getItem(), item);
            base = SmithingRecipeHandler.assembleWithBase(recipe, base, RegistryAccess.EMPTY);
            assertEquals(original, base.getTag());
        }
    }

    @Test
    void eachActualVanillaAssemblyCopiesTheUnbreakableBaseState() {
        var upgrades = List.of(Items.STONE_SWORD, Items.IRON_SWORD, Items.DIAMOND_SWORD, Items.NETHERITE_SWORD);
        ItemStack base = new ItemStack(Items.WOODEN_SWORD);
        base.getOrCreateTag().putBoolean("Unbreakable", true);
        base.setDamageValue(0);
        for (var outputItem : upgrades) {
            var transform = transform("upgrade_" + upgrades.indexOf(outputItem), base.getItem(), outputItem);
            ItemStack demanded = new ItemStack(outputItem);
            demanded.getOrCreateTag().putInt("Unbreakable", 1);
            var specs = requireDemanded(transform, demanded);
            assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), base));
            assertFalse(IngredientMatcher.test(specs.get(1).ingredient(), new ItemStack(base.getItem())));
            base = SmithingRecipeHandler.assembleTransform(transform, List.of(template(), base, addition()), RegistryAccess.EMPTY);
            assertTrue(base.getTag().getBoolean("Unbreakable"));
            assertEquals(0, base.getDamageValue());
        }
    }

    @Test
    void actualBaseNbtIsRenderedAndPreservedByAssembly() {
        ItemStack result = SmithingRecipeHandler.assembleTransform(
                recipe(), List.of(addition(), taggedChestplate("bound-variant"), template()), RegistryAccess.EMPTY);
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
        List<IngredientSpec> exact = SmithingRecipeHandler.requireExactBase(recipe, HANDLER.getIngredients(recipe), actual);
        ItemStack previewOutput = SmithingRecipeHandler.assembleWithBase(recipe, actual, RegistryAccess.EMPTY);

        assertEquals("selected", actual.getTag().getString("rsi_test_variant"));
        assertTrue(exact.get(1).ingredient().test(actual));
        assertFalse(exact.get(1).ingredient().test(taggedChestplate("wrong")));
        assertEquals("selected", previewOutput.getTag().getString("rsi_test_variant"));
    }

    @Test
    void implicitBaseRespectsTheOutputTagAndMaterialLockBeforeStockOnlySearch() {
        var allowedBase = Ingredient.of(Items.DIAMOND_CHESTPLATE, Items.GOLDEN_CHESTPLATE);
        var recipe = transform("implicit_base", allowedBase, new ItemStack(Items.NETHERITE_CHESTPLATE));
        var chosen = taggedChestplate("chosen");
        var other = taggedChestplate("other");
        var requested = SmithingRecipeHandler.assembleWithBase(recipe, chosen, RegistryAccess.EMPTY);
        var declared = HANDLER.getIngredients(recipe);
        var key = MaterialLocks.key(recipe.getId(), allowedBase);
        var locked = MaterialLocks.narrowSpecs(recipe.getId(), declared, Map.of(key, chosen));
        assertNull(SmithingRecipeHandler.requireExecutionBase(recipe, locked, other, requested));
        var goldLock = MaterialLocks.narrowSpecs(recipe.getId(), declared, Map.of(key, new ItemStack(Items.GOLDEN_CHESTPLATE)));
        var specs = SmithingRecipeHandler.requireExecutionBase(recipe, locked, null, requested);
        assertNotNull(specs);
        var goldSpecs = SmithingRecipeHandler.requireExecutionBase(recipe, goldLock, null, requested);
        assertNotNull(goldSpecs);
        assertFalse(goldSpecs.get(1).ingredient().test(chosen));
        var goldWithRequestedTag = new ItemStack(Items.GOLDEN_CHESTPLATE);
        goldWithRequestedTag.setTag(chosen.getTag().copy());
        assertTrue(goldSpecs.get(1).ingredient().test(goldWithRequestedTag));

        var stock = new HashMap<>(Map.of(StackKey.of(template(), true), 1L, StackKey.of(addition(), true), 1L,
                StackKey.of(other, true), 1L));
        assertFalse(resolveEmpty(specs, stock).feasible());
        stock.put(StackKey.of(chosen, true), 1L);
        var result = resolveEmpty(specs, stock);
        assertTrue(result.feasible());
        var graph = PurePlanGraphAdapter.toOutputGraph(result, stock);
        assertTrue(ItemStack.isSameItemSameTags(chosen, graph.rootDemands().get(1).allocations().get(0).material().toStack(1)));
    }

    @Test
    void frozenTransformPreservesTheLockedBaseFromPlanningThroughRealAssembly() {
        var allowedBase = Ingredient.of(Items.DIAMOND_CHESTPLATE, Items.GOLDEN_CHESTPLATE);
        var recipe = transform("frozen_transform", allowedBase, new ItemStack(Items.NETHERITE_CHESTPLATE));
        var chosen = taggedChestplate("chosen");
        var wrong = taggedChestplate("wrong");
        String key = MaterialLocks.key(recipe.getId(), allowedBase);
        var locks = Map.of(key, new ItemStack(Items.DIAMOND_CHESTPLATE));
        assertThrows(IllegalArgumentException.class, () -> SmithingRecipeHandler.freezeTransformInputs(
                recipe, chosen, null, Map.of(key, new ItemStack(Items.GOLDEN_CHESTPLATE)), RegistryAccess.EMPTY));
        var frozen = SmithingRecipeHandler.freezeTransformInputs(recipe, chosen, null, locks, RegistryAccess.EMPTY);
        var absent = Map.of(StackKey.of(template(), true), 1L, StackKey.of(addition(), true), 1L,
                StackKey.of(wrong, true), 1L);
        assertFalse(resolveEmpty(frozen.terminalInputs(), absent).feasible());
        var stock = new HashMap<>(absent);
        stock.put(StackKey.of(chosen, true), 1L);
        var result = resolveEmpty(frozen.terminalInputs(), stock);
        var inputs = PurePlanGraphAdapter.toOutputGraph(result, stock).rootDemands().stream()
                .flatMap(root -> root.allocations().stream())
                .map(a -> a.material().toStack((int) a.quantity())).toList();

        var env = RsiTestKit.mockEnv();
        var inventory = env.inventory();
        inventory.setItem(0, template());
        inventory.setItem(1, wrong.copy());
        inventory.setItem(2, chosen.copy());
        inventory.setItem(3, addition());
        try (var ledger = ExtractionLedger.external()) {
            var reserved = inputs.stream().map(stack -> ledger.reserveExactToEndpoint(
                    stack, stack.getCount(), null, env.player(), Level.OVERWORLD, BlockPos.ZERO)).toList();
            assertEquals(3, reserved.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(ledger.commitToEndpoint(null, env.player()));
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
        assertTrue(HANDLER.hasRuntimeDependentPrimaryNbt(recipe()));
    }

    @Test
    void smithingSubclassUsesTheSmithingExecutionType() {
        SmithingTransformRecipe wrapped = new SmithingTransformRecipe(
                new ResourceLocation("test", "wrapped_smithing"), Ingredient.of(template()),
                Ingredient.of(Items.DIAMOND_CHESTPLATE), Ingredient.of(addition()), new ItemStack(Items.NETHERITE_CHESTPLATE)) {};
        assertEquals(ModType.byId("smithing"), ModType.classifyRecipe(wrapped));
    }

    @Test
    void demandedOutputTagPinsTheSmithingBaseVariant() {
        ItemStack demanded = new ItemStack(Items.NETHERITE_CHESTPLATE);
        demanded.getOrCreateTag().putString("rsi_test_variant", "selected");
        List<IngredientSpec> exact = requireDemanded(recipe(), demanded);
        assertTrue(exact.get(1).ingredient().test(taggedChestplate("selected")));
        assertFalse(exact.get(1).ingredient().test(taggedChestplate("other")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{Damage:1325,Enchantments:[{id:\"minecraft:sharpness\",lvl:2s}]}",
            "{Damage:1026,Enchantments:[{id:\"minecraft:sharpness\",lvl:2s}],apoth.equipment:1b}"
    })
    void defaultDamageOnlyDisplayOutputAllowsThePreselectedEnchantedDamagedBase(String selectedTag) throws Exception {
        SmithingTransformRecipe recipe = transform("damage_only_upgrade", Items.DIAMOND_SWORD, Items.NETHERITE_SWORD);
        ItemStack displayedOutput = new ItemStack(Items.NETHERITE_SWORD);
        displayedOutput.getOrCreateTag().putInt("Damage", 0);
        ItemStack selectedSword = new ItemStack(Items.DIAMOND_SWORD);
        selectedSword.setTag(TagParser.parseTag(selectedTag));

        List<IngredientSpec> specs = requireDemanded(recipe, displayedOutput);
        assertFalse(IngredientMatcher.requiresNbt(specs.get(1).ingredient()));
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), selectedSword));

        CountedOperationMaterials materials = new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(0, specs.get(0)), pool(template()))
                .add(MaterialPlan.graphSlot(1, specs.get(1)), pool(selectedSword))
                .add(MaterialPlan.graphSlot(2, specs.get(2)), pool(addition()))
                .build();
        List<ItemStack> batch = materials.batchMaterials(0, 0, 1).stream().map(ReservedMaterial::stack).toList();
        ItemStack assembled = SmithingRecipeHandler.assembleTransform(recipe, batch, RegistryAccess.EMPTY);

        assertTrue(assembled.is(Items.NETHERITE_SWORD));
        assertEquals(selectedSword.getTag(), batch.get(1).getTag());
        assertEquals(selectedSword.getTag(), assembled.getTag());
        assertTrue(IngredientMatcher.matchesProducedOutput(displayedOutput, assembled));

        List<IngredientSpec> exactSelection = SmithingRecipeHandler.requireExactBase(recipe, specs, selectedSword);
        assertSame(exactSelection, SmithingRecipeHandler.requireDemandedOutputTag(recipe, exactSelection, displayedOutput));
        ItemStack otherSword = selectedSword.copy();
        otherSword.getTag().putInt("Damage", 1324);
        assertTrue(IngredientMatcher.test(exactSelection.get(1).ingredient(), selectedSword));
        assertFalse(IngredientMatcher.test(exactSelection.get(1).ingredient(), otherSword));
        assertThrows(IllegalArgumentException.class, () -> new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(1, exactSelection.get(1)), pool(otherSword)));
    }

    @Test
    void defaultDamageDisplayPreservesTheRecipesStrictBaseRequirement() {
        ItemStack pristineBase = new ItemStack(Items.DIAMOND_SWORD);
        pristineBase.setDamageValue(0);
        ItemStack displayedOutput = new ItemStack(Items.NETHERITE_SWORD);
        displayedOutput.setDamageValue(0);
        SmithingTransformRecipe recipe = transform("strict_pristine_upgrade", StrictNBTIngredient.of(pristineBase), displayedOutput);
        List<IngredientSpec> original = HANDLER.getIngredients(recipe);

        List<IngredientSpec> specs = SmithingRecipeHandler.requireDemandedOutputTag(recipe, original, displayedOutput);

        assertSame(original, specs);
        assertTrue(IngredientMatcher.requiresNbt(specs.get(1).ingredient()));
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), pristineBase));
        ItemStack damagedBase = pristineBase.copy();
        damagedBase.setDamageValue(1);
        assertFalse(IngredientMatcher.test(specs.get(1).ingredient(), damagedBase));
        assertThrows(IllegalArgumentException.class, () -> new CountedOperationMaterials.Builder(1, 1)
                .add(MaterialPlan.graphSlot(1, specs.get(1)), pool(damagedBase)));
    }

    @Test
    void oldSmithingEntrypointsShareTheExactBaseAndKeepLongScaledCounts() {
        var recipe = recipe();
        var base = taggedChestplate("shared_base");
        var other = taggedChestplate("other_base");
        var declared = HANDLER.getIngredients(recipe);
        assertEquals(3, declared.size());
        assertTrue(declared.get(0).ingredient().test(template()));
        assertTrue(declared.get(1).ingredient().test(base));
        assertTrue(declared.get(2).ingredient().test(addition()));
        long amount = 3_000_000_000L;
        var scaled = List.of(ScaledIngredientSpec.of(declared.get(0), amount),
                ScaledIngredientSpec.of(new IngredientSpec(declared.get(1).ingredient(), 1, DemandRole.CATALYST), amount),
                ScaledIngredientSpec.of(declared.get(2), amount));
        for (var specs : List.of(SmithingRecipeHandler.requireExactScaledBase(recipe, scaled, base),
                VanillaSmithingSupport.requireExactScaledBase(recipe, scaled, base))) {
            assertEquals(amount, specs.get(1).count());
            assertEquals(DemandRole.CATALYST, specs.get(1).role());
            assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), base));
            assertFalse(IngredientMatcher.test(specs.get(1).ingredient(), other));
            assertSame(scaled.get(0), specs.get(0));
            assertSame(scaled.get(2), specs.get(2));
        }
        var legacy = SmithingRecipeHandler.assembleTransform(recipe, List.of(addition(), base, template()), RegistryAccess.EMPTY);
        var shared = VanillaSmithingSupport.assembleTransform(recipe, List.of(template(), addition(), base), RegistryAccess.EMPTY);
        assertTrue(legacy.is(Items.NETHERITE_CHESTPLATE));
        assertTrue(ItemStack.isSameItemSameTags(legacy, shared));
        assertEquals(base.getTag(), legacy.getTag());
        assertEquals(1, base.getCount());
        assertTrue(SmithingRecipeHandler.assembleTransform(recipe, List.of(base, template()), RegistryAccess.EMPTY).isEmpty());
    }

    private static ItemStack template() { return new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE); }
    private static ItemStack addition() { return new ItemStack(Items.NETHERITE_INGOT); }
    private static Pool pool(ItemStack stack) { return new Pool().add(Origin.INITIAL, stack, 1); }

    private static SmithingTransformRecipe transform(String path, Item base, Item output) {
        return transform(path, Ingredient.of(base), new ItemStack(output));
    }

    private static SmithingTransformRecipe transform(String path, Ingredient base, ItemStack output) {
        return new SmithingTransformRecipe(new ResourceLocation("test", path),
                Ingredient.of(template()), base, Ingredient.of(addition()), output);
    }

    private static List<IngredientSpec> requireDemanded(SmithingTransformRecipe recipe, ItemStack output) {
        return SmithingRecipeHandler.requireDemandedOutputTag(recipe, HANDLER.getIngredients(recipe), output);
    }

    private static PureRecipePlanner.Result resolveEmpty(List<IngredientSpec> specs, Map<StackKey, Long> stock) {
        return PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()),
                ImmutableRecipeGraphProjector.projectAvailability(stock),
                specs.stream().map(ImmutableRecipeGraphProjector::projectIngredient).toList(), 20);
    }

    private static SmithingTransformRecipe recipe() {
        return transform("tagged_chestplate_upgrade", Items.DIAMOND_CHESTPLATE, Items.NETHERITE_CHESTPLATE);
    }

    private static ItemStack taggedChestplate(String variant) {
        ItemStack stack = new ItemStack(Items.DIAMOND_CHESTPLATE);
        stack.getOrCreateTag().putString("rsi_test_variant", variant);
        return stack;
    }
}
