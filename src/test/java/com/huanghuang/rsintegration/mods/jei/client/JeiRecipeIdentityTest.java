package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class JeiRecipeIdentityTest extends BootstrapTest {
    public record BrewingDisplay(Object primary, ItemStack input, ItemStack reagent, ItemStack output) {
        public Object getInput() { return primary; }
        public List<ItemStack> getInputs() { return List.of(input); }
        public Object getIngredient() { return null; }
        public ItemStack getReagent() { return reagent; }
        public List<?> getOutput() { return List.of(); }
        public ItemStack getResult() { return output; }
    }

    @Test void brewingUsesFallbackOnlyWhenNoStackWasReturned() {
        ItemStack input = new ItemStack(Items.POTION);
        ItemStack reagent = new ItemStack(Items.REDSTONE);
        ItemStack output = new ItemStack(Items.SPLASH_POTION);
        var id = ResourceLocation.parse("test:brewing");
        Minecraft client = mock(Minecraft.class);
        try (var minecraft = mockStatic(Minecraft.class); var catalog = mockStatic(VanillaBrewingCatalog.class)) {
            minecraft.when(Minecraft::getInstance).thenReturn(client);
            catalog.when(() -> VanillaBrewingCatalog.findId(input, reagent, output)).thenReturn(id);
            assertEquals(id, JeiRecipeIdentity.getRecipeId(new BrewingDisplay(Ingredient.EMPTY, input, reagent, output)));
            assertNull(JeiRecipeIdentity.getRecipeId(new BrewingDisplay(ItemStack.EMPTY, input, reagent, output)));
        }
    }

    public record Essence(int aureal, int souls, int blood, int experience) {}
    public record Result(ItemStack getResult) {}
    public record Ritual(Essence essences, Result result) {
        public Ingredient mainIngredient() { return Ingredient.of(Items.STICK); }
        public List<?> inputs() { return List.of(); }
    }
    public record Wrapper(Ritual ritual) {
        public Object getRitual() { throw new IllegalStateException("旧访问器不可用"); }
    }

    @Test void ritualFallbackHandlesMissingTierTypeAmbiguityAndRegistryReplacement() {
        Class<?> ritual = FAReflection.ritualClass;
        Class<?> essence = FAReflection.essencesDefinitionClass;
        Class<?> item = FAReflection.createItemResultClass;
        Class<?> tier = FAReflection.upgradeTierResultClass;
        try {
            FAReflection.ritualClass = Ritual.class;
            FAReflection.essencesDefinitionClass = Essence.class;
            FAReflection.createItemResultClass = Result.class;
            FAReflection.upgradeTierResultClass = null;
            var cost = new Essence(1, 2, 3, 4);
            var target = new Wrapper(new Ritual(cost, new Result(new ItemStack(Items.APPLE))));
            var a = new Ritual(cost, new Result(new ItemStack(Items.APPLE)));
            var b = new Ritual(cost, new Result(new ItemStack(Items.BREAD)));
            var oldId = ResourceLocation.parse("test:old");
            var newId = ResourceLocation.parse("test:new");
            assertEquals(oldId, JeiForbiddenRitualIdentity.resolveRitual(registry(Map.of(oldId, a)), target));
            assertEquals(newId, JeiForbiddenRitualIdentity.resolveRitual(registry(Map.of(newId, a)), target));
            assertEquals(newId, JeiForbiddenRitualIdentity.resolveRitual(registry(Map.of(oldId, b, newId, a)), target));
            assertNull(JeiForbiddenRitualIdentity.resolveRitual(registry(Map.of(oldId, a, newId, a)), target));
        } finally {
            FAReflection.ritualClass = ritual;
            FAReflection.essencesDefinitionClass = essence;
            FAReflection.createItemResultClass = item;
            FAReflection.upgradeTierResultClass = tier;
        }
    }

    @SuppressWarnings("unchecked")
    private static Registry<Object> registry(Map<ResourceLocation, Ritual> rituals) {
        Registry<Object> registry = mock(Registry.class);
        ResourceKey<Registry<Object>> type = ResourceKey.createRegistryKey(ResourceLocation.parse("test:rituals"));
        var entries = rituals.entrySet().stream()
                .map(entry -> Map.entry(ResourceKey.create(type, entry.getKey()), (Object) entry.getValue()))
                .toList();
        when(registry.entrySet()).thenReturn(Set.copyOf(entries));
        return registry;
    }

    public static final class BrokenPrimaryLayoutWrapper {
        private final boolean throwFirst;
        private final IRecipeLayoutDrawable<?> fallback;

        BrokenPrimaryLayoutWrapper(boolean throwFirst, IRecipeLayoutDrawable<?> fallback) {
            this.throwFirst = throwFirst;
            this.fallback = fallback;
        }

        public Object getRecipeLayout() {
            if (throwFirst) throw new IllegalStateException("主访问器失败");
            return "not-a-drawable";
        }

        public IRecipeLayoutDrawable<?> recipeLayout() {
            return fallback;
        }
    }

    abstract static class ParentRecipeLayout implements IRecipeLayoutDrawable<Object> {
        @SuppressWarnings("unused")
        private final Object recipe;

        ParentRecipeLayout(Object recipe) {
            this.recipe = recipe;
        }

        @Override public Object getRecipe() { return null; }
    }

    abstract static class ShadowingRecipeLayout extends ParentRecipeLayout {
        @SuppressWarnings("unused")
        private final Object recipe = null;

        ShadowingRecipeLayout(Object parentRecipe) {
            super(parentRecipe);
        }
    }

    @Test void layoutAccessorFallsBackToSecondMethodWhenFirstFailsOrReturnsWrongType() {
        IRecipeLayoutDrawable<?> drawable = mock(IRecipeLayoutDrawable.class);
        assertEquals(drawable, JeiRecipeLayoutAccess.getRecipeLayout(new BrokenPrimaryLayoutWrapper(true, drawable)));
        assertEquals(drawable, JeiRecipeLayoutAccess.getRecipeLayout(new BrokenPrimaryLayoutWrapper(false, drawable)));
    }

    @Test void recipeFieldFallsBackToSuperclassWhenSubclassShadowsWithNull() {
        Object expected = new Object();
        ShadowingRecipeLayout layout = mock(ShadowingRecipeLayout.class,
                withSettings().useConstructor(expected).defaultAnswer(CALLS_REAL_METHODS));
        assertEquals(expected, JeiRecipeLayoutAccess.getRecipeFromLayout(layout));
    }
}
