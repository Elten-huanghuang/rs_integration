package com.huanghuang.rsintegration.crafting.recipe;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class KubeJsCraftingSemanticsTest extends BootstrapTest {

    @Test
    void fixedPlanningRequiresAllScriptHooksToBeAbsent() {
        assertTrue(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of(), "", null)));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of(), "locked", null)));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of(), " ", null)));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of(), null, null)));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of("keep"), "", null)));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(new HookedGrid(List.of(), "", new Object())));
        assertFalse(KubeJsCraftingSemantics.hasNoPlanningHooks(recipe("missing_bridge", Ingredient.of(Items.STICK))));
        assertFalse(CraftingGridOperations.isFixedCraftingGrid(new HookedGrid(List.of(), "", null)));
    }

    @Test
    void resultCallbackCannotBeTreatedAsFrozenOutput() {
        assertFalse(KubeJsCraftingSemantics.hasResultHook(new HookedGrid(List.of(), "", null)));
        assertTrue(KubeJsCraftingSemantics.hasResultHook(new HookedGrid(List.of(), "", (Runnable) () -> {
            throw new AssertionError("判断能否冻结时不运行脚本");
        })));
        assertTrue(KubeJsCraftingSemantics.hasResultHook(recipe("missing_bridge_result", Ingredient.of(Items.STICK))));
        assertFalse(KubeJsCraftingSemantics.hasUnfrozenResult(recipe("ordinary_result", Ingredient.of(Items.STICK))));
    }

    public static final class HookedGrid extends ShapelessRecipe {
        private final List<?> actions;
        private final String stage;
        private final Object result;

        HookedGrid(List<?> actions, String stage, Object result) {
            super(ResourceLocation.parse("test:hooked"), "", CraftingBookCategory.MISC,
                    new ItemStack(Items.COPPER_INGOT), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.STICK)));
            this.actions = actions;
            this.stage = stage;
            this.result = result;
        }

        public List<?> kjs$getIngredientActions() { return actions; }
        public String kjs$getStage() { return stage; }
        public Object kjs$getModifyResult() { return result; }
    }

    @Test
    void keepActionRequiresOneCatalystForLargeBatch() {
        ShapelessRecipe recipe = recipe("keep", Ingredient.of(Items.BLAZE_ROD));

        IngredientSpec spec = apply(recipe, new FakeAction("keep", -1, Items.BLAZE_ROD)).get(0);

        assertEquals(DemandRole.CATALYST, spec.role());
        assertEquals(1, RecipeConsumption.requiredCount(spec, 64));
    }

    @Test
    void realPyrotheumDustRecipeKeepsOneFocusAcross64Executions() {
        // kubejs:kjs/thaumjourney_pyrotheum_dust from thaumcraft.js:
        // focus_fire + gunpowder + coal + blaze_powder, with focus_fire kept.
        ShapelessRecipe recipe = recipe("thaumjourney_pyrotheum_dust",
                Ingredient.of(Items.BLAZE_ROD), Ingredient.of(Items.GUNPOWDER),
                Ingredient.of(Items.COAL), Ingredient.of(Items.BLAZE_POWDER));

        List<IngredientSpec> specs = apply(recipe,
                new FakeAction("keep", -1, Items.BLAZE_ROD));

        assertEquals(List.of(1, 64, 64, 64), specs.stream()
                .map(spec -> RecipeConsumption.requiredCount(spec, 64)).toList());
        assertEquals(DemandRole.CATALYST, specs.get(0).role());
    }

    @Test
    void realLightningBottleRecipeKeepsTeslaBulbAcross64Executions() {
        // alexs_cave.js: tesla_bulb + glass_bottle -> lightning_bottle.
        ShapelessRecipe recipe = recipe("lightning_bottle",
                Ingredient.of(Items.REDSTONE_TORCH), Ingredient.of(Items.GLASS_BOTTLE));

        List<IngredientSpec> specs = apply(recipe,
                new FakeAction("keep", -1, Items.REDSTONE_TORCH));

        assertEquals(1, RecipeConsumption.requiredCount(specs.get(0), 64));
        assertEquals(64, RecipeConsumption.requiredCount(specs.get(1), 64));
    }

    @Test
    void realTransformTagRecipeKeepsOneOfTwoReusableCandidates() {
        // thaumcraft.js uses #thaumcraft:transform in the centre slot. The tag
        // contains primordial_pearl, salis_mundus and material_impetus_cell;
        // only the first and third have keepIngredient actions.
        Ingredient transform = Ingredient.of(
                Items.ENDER_PEARL, Items.GLOWSTONE_DUST, Items.ENDER_EYE);
        NonNullList<Ingredient> ingredients = NonNullList.withSize(9, Ingredient.of(Items.PAPER));
        ingredients.set(4, transform);
        ShapedRecipe recipe = new ShapedRecipe(new ResourceLocation("test", "transform_tag"), "",
                CraftingBookCategory.MISC, 3, 3, ingredients,
                new ItemStack(Items.KNOWLEDGE_BOOK));

        List<IngredientSpec> specs = KubeJsCraftingSemantics.applyIngredientActions(recipe, List.of(
                new FakeAction("keep", -1, Items.ENDER_PEARL),
                new FakeAction("keep", -1, Items.ENDER_EYE)));
        IngredientSpec transformSpec = specs.get(4);

        assertEquals(DemandRole.CATALYST, transformSpec.role());
        assertEquals(1, RecipeConsumption.requiredCount(transformSpec, 64));
        assertTrue(transformSpec.ingredient().test(new ItemStack(Items.ENDER_PEARL)));
        assertTrue(transformSpec.ingredient().test(new ItemStack(Items.ENDER_EYE)));
        assertFalse(transformSpec.ingredient().test(new ItemStack(Items.GLOWSTONE_DUST)));
    }

    @Test
    void filteredKeepNarrowsMixedIngredientToReusableCandidates() {
        Ingredient mixed = Ingredient.of(Items.BLAZE_ROD, Items.BLAZE_POWDER);
        ShapelessRecipe recipe = recipe("mixed_keep", mixed);

        IngredientSpec spec = apply(recipe, new FakeAction("keep", -1, Items.BLAZE_ROD)).get(0);

        assertEquals(DemandRole.CATALYST, spec.role());
        assertTrue(spec.ingredient().test(new ItemStack(Items.BLAZE_ROD)));
        assertFalse(spec.ingredient().test(new ItemStack(Items.BLAZE_POWDER)));
    }

    @Test
    void consumeActionOverridesNativeContainerRemainder() {
        ShapelessRecipe recipe = recipe("consume", Ingredient.of(Items.WATER_BUCKET));

        IngredientSpec spec = apply(recipe, new FakeAction("consume", -1, Items.WATER_BUCKET)).get(0);

        assertEquals(DemandRole.CONSUMED, spec.role());
        assertEquals(16, RecipeConsumption.requiredCount(spec, 16));
    }

    @Test
    void replaceConsumesPerOperationAndDamageUsesDurability() {
        IngredientSpec replaced = apply(recipe("replace", Ingredient.of(Items.POTION)),
                new FakeAction("replace", -1, Items.POTION)).get(0);
        IngredientSpec damaged = apply(recipe("damage", Ingredient.of(Items.IRON_PICKAXE)),
                new FakeAction("damage", -1, Items.IRON_PICKAXE)).get(0);

        assertEquals(DemandRole.CONTAINER_RETURNING, replaced.role());
        assertEquals(DemandRole.DURABILITY, damaged.role());
        assertEquals(32, RecipeConsumption.requiredCount(replaced, 32));
        assertEquals(1, RecipeConsumption.requiredCount(damaged, 32));
        assertEquals(2, RecipeConsumption.requiredCount(damaged, 500));

        IngredientSpec heavilyDamaged = apply(recipe("heavy_damage", Ingredient.of(Items.IRON_PICKAXE)),
                new FakeAction("damage", -1, Items.IRON_PICKAXE, 5)).get(0);
        assertEquals(10, RecipeConsumption.requiredCount(heavilyDamaged, 500));
    }

    @Test
    void damageAccessorsKeepTryingUntilAnInstanceReturnsAPositiveValue() {
        var grid = recipe("damage_fallback", Ingredient.of(Items.IRON_PICKAXE));
        for (int amount : new int[]{0, 3, -1}) {
            var action = new DamageAction(amount, 5, 7, 9);
            var spec = KubeJsCraftingSemantics.applyIngredientActions(grid, List.of(action)).get(0);
            assertEquals(amount > 0 ? amount : 5, spec.consumption().unitsPerOperation());
        }
        var fields = new DamageAction(0, 0, 0, 5);
        var spec = KubeJsCraftingSemantics.applyIngredientActions(grid, List.of(fields)).get(0);
        assertEquals(10, RecipeConsumption.requiredCount(spec, 500));
    }

    public record DamageAction(int getterAmount, int getterDamage, int amount, int damage) {
        public int getAmount() { return getterAmount; }
        public int getDamage() { return getterDamage; }
        public boolean checkFilter(int slot, ItemStack stack) { return true; }
    }

    public interface StageBridge {
        Object kjs$getStages();
    }

    @Test
    void missingStageBridgeAndUnavailablePlayerDataAreDifferent() {
        var grid = new HookedGrid(List.of(), "locked", null);
        var player = mock(ServerPlayer.class, withSettings().extraInterfaces(StageBridge.class));
        try (var semantics = mockStatic(KubeJsCraftingSemantics.class, CALLS_REAL_METHODS)) {
            semantics.when(() -> KubeJsCraftingSemantics.isKubeJsRecipe(grid)).thenReturn(true);
            assertFalse(KubeJsCraftingSemantics.hasRequiredStage(grid, player));
            assertTrue(KubeJsCraftingSemantics.hasRequiredStage(grid, mock(ServerPlayer.class)));
        }
    }

    @Test
    void customActionUsesRecipeRemainderBehavior() {
        ShapelessRecipe recipe = new ShapelessRecipe(new ResourceLocation("test", "custom"), "",
                CraftingBookCategory.MISC, new ItemStack(Items.COPPER_INGOT),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.BLAZE_ROD))) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
                NonNullList<ItemStack> result = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
                result.set(0, container.getItem(0).copyWithCount(1));
                return result;
            }
        };

        IngredientSpec spec = apply(recipe, new FakeAction("custom", -1, Items.BLAZE_ROD)).get(0);

        assertEquals(DemandRole.CATALYST, spec.role());
    }

    private static List<IngredientSpec> apply(ShapelessRecipe recipe, FakeAction action) {
        return KubeJsCraftingSemantics.applyIngredientActions(recipe, List.of(action));
    }

    private static ShapelessRecipe recipe(String path, Ingredient ingredient) {
        return recipe(path, new Ingredient[]{ingredient});
    }

    private static ShapelessRecipe recipe(String path, Ingredient... ingredients) {
        return new ShapelessRecipe(new ResourceLocation("test", path), "",
                CraftingBookCategory.MISC, new ItemStack(Items.COPPER_INGOT),
                NonNullList.of(Ingredient.EMPTY, ingredients));
    }

    public static final class FakeAction {
        private final String type;
        private final int index;
        private final Item item;
        private final int amount;

        private FakeAction(String type, int index, Item item) {
            this(type, index, item, 1);
        }

        private FakeAction(String type, int index, Item item, int amount) {
            this.type = type;
            this.index = index;
            this.item = item;
            this.amount = amount;
        }

        public String getType() {
            return type;
        }

        public boolean checkFilter(int gridIndex, ItemStack candidate) {
            return (index < 0 || gridIndex == index) && candidate.is(item);
        }

        public int getAmount() {
            return amount;
        }
    }
}
