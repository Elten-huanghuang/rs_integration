package com.huanghuang.rsintegration.feature.goety;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.feature.goety.integration.BrewMaterialPlan;
import com.huanghuang.rsintegration.feature.goety.integration.MissingMaterialOrders.MaterialNeed;
import com.huanghuang.rsintegration.feature.goety.network.BrewNetwork.PlanAction;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BrewMaterialPlanTest extends BootstrapTest {
    @BeforeAll
    static void loadConfig() {
        var config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.set(5000);
        var context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            RSIntegrationMod.modBus().getClass();
        }
    }

    @AfterAll
    static void restoreTimeout() {
        RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.set(
                RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.getDefault());
    }

    @Test
    void missingRawMaterialKeepsBothRecursiveLevelsAndSurvivesTransport() {
        var plan = plan(Map.of(), PlanningPreferences.empty());
        assertFalse(plan.success());
        assertTrue(plan.executionBlocked());
        assertEquals(2, plan.graph().nodes().size());
        assertEquals(2, plan.graph().roots().size());
        assertFalse(plan.graph().unresolved().isEmpty());
        var raw = plan.materials().entrySet().stream()
                .filter(entry -> entry.getKey().item() == Items.OAK_LOG).findFirst().orElseThrow();
        assertTrue(raw.getValue().missingCount() > 0);

        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new PlanResponsePacket(plan, 73L).encode(buf);
            var decoded = PlanResponsePacket.decode(buf);
            assertEquals(73L, decoded.requestId());
            var tree = PlanTreeModel.from(decoded.plan());
            assertTrue(contains(tree.root, Items.STICK));
            assertTrue(contains(tree.root, Items.OAK_PLANKS));
            assertTrue(contains(tree.root, Items.OAK_LOG));
            assertTrue(contains(tree.root, Items.REDSTONE));
        } finally {
            buf.release();
        }
    }

    @Test
    void availableBaseMaterialsMakeTheWholeBatchExecutable() {
        var plan = plan(Map.of(new StackKey(Items.OAK_LOG, null), 1L,
                new StackKey(Items.REDSTONE, null), 1L), PlanningPreferences.empty());
        assertTrue(plan.success(), plan.missing().toString());
        assertFalse(plan.executionBlocked());
        assertEquals(2, plan.graph().nodes().size());
        assertTrue(plan.materials().values().stream().allMatch(value -> value.missingCount() == 0));
    }

    @Test
    void stockOnlyPreferenceCannotBecomeAnExecutableRecursiveOrder() {
        var preferences = new PlanningPreferences(Map.of(
                "minecraft:oak_planks", RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of());
        var plan = plan(Map.of(new StackKey(Items.OAK_LOG, null), 1L,
                new StackKey(Items.REDSTONE, null), 1L), preferences);
        assertFalse(plan.success());
        assertTrue(plan.executionBlocked());
        assertTrue(plan.graph().nodes().stream().noneMatch(node ->
                node.primaryOutput().is(Items.OAK_PLANKS)));
    }

    @Test
    void lockedRootAndForcedProducerStillShowMissingInputWhenAnotherRouteIsStocked() {
        var alternatives = List.of(new ItemStack(Items.STICK), new ItemStack(Items.IRON_INGOT));
        var key = MaterialLocks.key(BrewMaterialPlan.ID, Ingredient.of(alternatives.stream()));
        var needs = List.of(new MaterialNeed(alternatives, 2));
        var stock = Map.of(new StackKey(Items.OAK_LOG, null), 1L, new StackKey(Items.IRON_INGOT, null), 2L);
        var locked = Map.of(key, new ItemStack(Items.STICK));
        var forced = Map.of("minecraft:stick", "test:sticks_from_bamboo");
        var result = plan(stock, PlanningPreferences.empty(), needs, locked, forced);
        assertFalse(result.success());
        assertTrue(result.graph().nodes().stream().anyMatch(node -> node.recipeId().toString().equals("test:sticks_from_bamboo")));
        assertTrue(result.materials().entrySet().stream().anyMatch(entry ->
                entry.getKey().item() == Items.BAMBOO && entry.getValue().missingCount() > 0));
        assertTrue(plan(stock, PlanningPreferences.empty(), needs, locked, Map.of()).success());
    }

    @Test
    void planRequestsCarryTheMenuRevisionAndBranchPreferences() {
        var preferences = new PlanningPreferences(Map.of(
                "minecraft:oak_planks", RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of());
        var request = new PlanAction(9, 17, true, 73L,
                Map.of("minecraft:stick", "test:sticks"), Map.of(), preferences);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            request.write(buf);
            var decoded = PlanAction.read(buf);
            assertEquals(request, decoded);
        } finally {
            buf.release();
        }
        assertNotEquals(BrewMaterialPlan.targetId(9, 17), BrewMaterialPlan.targetId(9, 18));
        assertTrue(BrewMaterialPlan.isTarget(BrewMaterialPlan.targetId(9, 17).toString()));
        assertFalse(BrewMaterialPlan.isTarget("minecraft:crafting"));
        assertThrows(IllegalArgumentException.class, () ->
                new PlanAction(9, 17, true, -1L, Map.of(), Map.of(), preferences));
    }

    private static PlanResponse plan(Map<StackKey, Long> available, PlanningPreferences preferences) {
        return plan(available, preferences, List.of(new MaterialNeed(List.of(new ItemStack(Items.STICK)), 2),
                new MaterialNeed(List.of(new ItemStack(Items.REDSTONE)), 1)), Map.of(), Map.of());
    }

    private static PlanResponse plan(Map<StackKey, Long> available, PlanningPreferences preferences,
            List<MaterialNeed> needs, Map<String, ItemStack> locks, Map<String, String> forced) {
        var planks = recipe("planks", Items.OAK_PLANKS, 4, Items.OAK_LOG);
        var sticks = recipe("sticks", Items.STICK, 4, Items.OAK_PLANKS, Items.OAK_PLANKS);
        var bamboo = recipe("sticks_from_bamboo", Items.STICK, 4, Items.BAMBOO);
        var level = mock(Level.class);
        var manager = mock(RecipeManager.class);
        var server = mock(MinecraftServer.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getRecipeManager()).thenReturn(manager);
        when(server.isSameThread()).thenReturn(true);
        var planksNode = ImmutableRecipeGraphProjector.projectCraftingRecipe(planks, planks.getResultItem(RegistryAccess.EMPTY));
        var sticksNode = ImmutableRecipeGraphProjector.projectCraftingRecipe(sticks, sticks.getResultItem(RegistryAccess.EMPTY));
        var bambooNode = ImmutableRecipeGraphProjector.projectCraftingRecipe(bamboo, bamboo.getResultItem(RegistryAccess.EMPTY));
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            ImmutableRecipeGraphProjector.publishCompiled(manager, CraftPlanningRevision.current(),
                    new ImmutableRecipeGraph(Map.of(planksNode.output(), List.of(planksNode),
                            sticksNode.output(), forced.isEmpty() ? List.of(sticksNode) : List.of(sticksNode, bambooNode))), 0);
            return BrewMaterialPlan.create(BrewMaterialPlan.targetId(9, 17), needs,
                    new ItemStack(Items.POTION), available, level, null, null,
                    forced, locks, preferences);
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }

    private static ShapelessRecipe recipe(String path, Item output, int count, Item... inputs) {
        var ingredients = NonNullList.<Ingredient>create();
        for (var input : inputs) ingredients.add(Ingredient.of(input));
        return new ShapelessRecipe(ResourceLocation.fromNamespaceAndPath("test", path), "",
                CraftingBookCategory.MISC, new ItemStack(output, count), ingredients);
    }

    private static boolean contains(PlanTreeNode node, Item item) {
        return node.displayStack.is(item) || node.children.stream().anyMatch(child -> contains(child, item));
    }
}
