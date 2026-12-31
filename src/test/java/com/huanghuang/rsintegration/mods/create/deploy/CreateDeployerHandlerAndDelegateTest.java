package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningGraphSupport;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.funnel.AbstractFunnelBlock;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Create 6.0.8 Deployer handler, support rules, lookup, and physical batch delegate:
 * consumables, keepHeldItem catalysts (reuse & swap/restore), durability tools, container
 * remainders, overflowItems draining, FilteringBehaviour rejection, PUNCH/redstone/Belt blocking,
 * native recipe preemption guard, per-tick single NBT snapshot, ProtectionChecker enforcement,
 * offline recovery without item loss, real EXPANDING -> RETRACTING -> WAITING observation,
 * workstation locks, and 3-family priority.
 */
class CreateDeployerHandlerAndDelegateTest extends BootstrapTest {
    private MockedStatic<ProtectionChecker> protectionMock;

    @BeforeAll
    static void registerDeployTypes() {
        CreateDeployRegistration.registerModTypes();
        CreateDeployRegistration.registerHandlers();
    }

    @BeforeEach
    void allowProtectionByDefault() {
        protectionMock = mockStatic(ProtectionChecker.class);
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDownLocks() {
        if (protectionMock != null) {
            protectionMock.close();
            protectionMock = null;
        }
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
    }

    @Test
    void handlerClassifiesConsumableKeepHeldCatalystAndDurabilityToolCorrectly() {
        DeployerRecipeHandler handler = new DeployerRecipeHandler();

        // 1) Normal consumable
        DeployerApplicationRecipe consumable = mockDeployingRecipe(
                "create:deploying/cogwheel",
                Ingredient.of(Items.STICK),
                Ingredient.of(Items.OAK_PLANKS),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.OAK_BUTTON), 1.0F)));
        assertTrue(handler.canHandle(consumable));
        List<IngredientSpec> cSpecs = handler.getIngredients(consumable);
        assertNotNull(cSpecs);
        assertEquals(2, cSpecs.size());
        assertEquals(DemandRole.CONSUMED, cSpecs.get(0).role());
        assertEquals(DemandRole.CONSUMED, cSpecs.get(1).role());
        assertTrue(handler.hasCustomSecondaryOutputs(consumable));
        assertTrue(handler.hasStructuredOutputContract(consumable));
        assertNull(handler.projectImmutableRecipes(consumable)); // uses standard deterministic projection

        // 2) keepHeldItem == true -> DemandRole.CATALYST
        DeployerApplicationRecipe catalyst = mockDeployingRecipe(
                "create:deploying/stamped_plate",
                Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.GOLD_INGOT),
                true,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_BLOCK), 1.0F)));
        List<IngredientSpec> catSpecs = handler.getIngredients(catalyst);
        assertNotNull(catSpecs);
        assertEquals(DemandRole.CONSUMED, catSpecs.get(0).role());
        assertEquals(DemandRole.CATALYST, catSpecs.get(1).role());

        // 3) !keepHeldItem && damageable tool -> DURABILITY(1L) + projectFixedMachineWear
        DeployerApplicationRecipe toolRecipe = mockDeployingRecipe(
                "create:deploying/carved_wood",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_OAK_LOG), 1.0F)));
        List<IngredientSpec> toolSpecs = handler.getIngredients(toolRecipe);
        assertNotNull(toolSpecs);
        assertEquals(DemandRole.DURABILITY, toolSpecs.get(1).role());
        assertEquals(1L, toolSpecs.get(1).consumption().unitsPerOperation());
        assertTrue(handler.usesFrozenTerminalPrefix(toolRecipe));
        List<RecipeNode> nodes = handler.projectImmutableRecipes(toolRecipe);
        assertNotNull(nodes);
        assertEquals(1, nodes.size());
        assertNotNull(nodes.get(0).inputs().get(1).transition());

        // 4) _manual_only is excluded from DeployerRecipeHandler
        DeployerApplicationRecipe manualOnly = mockDeployingRecipe(
                "create:deploying/secret_manual_only",
                Ingredient.of(Items.STONE),
                Ingredient.of(Items.STICK),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.COBBLESTONE), 1.0F)));
        assertFalse(handler.canHandle(manualOnly));
    }

    @Test
    void planningIngredientsOmitsKeepHeldCatalystWhenBoundDeployerAlreadyHoldsMatch() {
        DeployerRecipeHandler handler = new DeployerRecipeHandler();
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/reuse_mold",
                Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.NETHER_STAR),
                true,
                List.of(new ProcessingOutput(new ItemStack(Items.BEACON), 1.0F)));

        DeployerFixture fixture = new DeployerFixture();
        fixture.heldSlot.set(new ItemStack(Items.NETHER_STAR));
        List<IngredientSpec> full = handler.getIngredients(recipe);
        assertEquals(2, full.size());

        ModType deployerType = ModType.byId(CreateModIds.ID_DEPLOYER);
        AltarBindingRegistry.BoundMachine bound = new AltarBindingRegistry.BoundMachine(
                Level.OVERWORLD.location(), fixture.deployerPos, deployerType, CreateModIds.ID_DEPLOYER);
        try (MockedStatic<AltarBindingRegistry> bindings = mockStatic(AltarBindingRegistry.class)) {
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(
                            fixture.player, deployerType, recipe.getId()))
                    .thenReturn(List.of(bound));

            List<IngredientSpec> planned = handler.getPlanningIngredients(recipe, fixture.player, full);
            assertEquals(1, planned.size());
            assertEquals(DemandRole.CONSUMED, planned.get(0).role());

            // If held item does NOT match, catalyst remains required in planning
            fixture.heldSlot.set(new ItemStack(Items.DIAMOND));
            List<IngredientSpec> plannedMismatch = handler.getPlanningIngredients(recipe, fixture.player, full);
            assertEquals(2, plannedMismatch.size());
            assertEquals(DemandRole.CATALYST, plannedMismatch.get(1).role());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void differentHandsReuseOnlyTheMatchingDeployerRegardlessOfBindingOrder(boolean matchingFirst) {
        var first = new DeployerFixture();
        var second = new DeployerFixture(first.level, first.deployerPos.east(3));
        var recipe = mockDeployingRecipe("create:deploying/copper_tiles_from_removing_wax",
                Ingredient.of(Items.WAXED_COPPER_BLOCK), Ingredient.of(Items.STONE_AXE, Items.IRON_AXE),
                true, List.of(new ProcessingOutput(new ItemStack(Items.COPPER_BLOCK), 1.0F)));
        first.registerRecipe(recipe);
        second.registerRecipe(recipe);
        var player = first.player;
        var type = ModType.byId(CreateModIds.ID_DEPLOYER);
        var dim = Level.OVERWORLD.location();
        var left = new AltarBindingRegistry.BoundMachine(dim, first.deployerPos, type, CreateModIds.ID_DEPLOYER);
        var right = new AltarBindingRegistry.BoundMachine(dim, second.deployerPos, type, CreateModIds.ID_DEPLOYER);
        var order = matchingFirst ? List.of(right, left) : List.of(left, right);
        var handler = new DeployerRecipeHandler();
        var full = handler.getIngredients(recipe);
        var output = ImmutableRecipeGraphProjector.material(new ItemStack(Items.COPPER_BLOCK), true);
        var boundary = new PatternBoundary(PatternTarget.of(new ItemStack(Items.WAXED_COPPER_BLOCK)), false);
        var base = ImmutableRecipeGraphProjector.projectIngredient(full.get(0)).withPatternBoundary(boundary);
        var catalyst = ImmutableRecipeGraphProjector.projectIngredient(full.get(1));
        var node = new RecipeNode(recipe.getId(), output, 1, List.of(base, catalyst),
                type.id(), CreateModIds.RECIPE_TYPE_DEPLOYING);
        var graph = new ImmutableRecipeGraph(Map.of(output, List.of(node)), Map.of(node.recipeId(), node), true);
        var other = new ItemStack(Items.IRON_PICKAXE);
        var axe = new ItemStack(Items.IRON_AXE);
        axe.setDamageValue(7);
        first.heldSlot.set(other.copy());
        second.heldSlot.set(axe.copy());
        when(first.server.isSameThread()).thenReturn(true);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var bindings = mockStatic(AltarBindingRegistry.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(first.server);
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(player, type, recipe.getId()))
                    .thenReturn(order);
            assertEquals(1, handler.getPlanningIngredients(recipe, player, full).size());
            var withAxe = CraftPlanningGraphSupport.scopedBindingAwareGraph(
                    player, graph, recipe.getId(), false, true, true).graph();
            assertEquals(List.of(base), withAxe.recipesById().get(recipe.getId()).inputs());
            // 换手、切换拳击模式、过滤器排斥时，不能继续沿用上一次命中的手持工具。
            second.heldSlot.set(new ItemStack(Items.STICK));
            assertEquals(2, handler.getPlanningIngredients(recipe, player, full).size());
            var withoutAxe = CraftPlanningGraphSupport.scopedBindingAwareGraph(
                    player, graph, recipe.getId(), false, true, true).graph();
            assertEquals(List.of(base, catalyst), withoutAxe.recipesById().get(recipe.getId()).inputs());
            second.heldSlot.set(axe.copy());
            second.mode = "PUNCH";
            assertEquals(2, handler.getPlanningIngredients(recipe, player, full).size());
            second.mode = "USE";
            when(second.filter.getFilter()).thenReturn(new ItemStack(Items.STONE_AXE));
            when(second.filter.test(any(ItemStack.class))).thenAnswer(inv -> inv.<ItemStack>getArgument(0).is(Items.STONE_AXE));
            assertEquals(2, handler.getPlanningIngredients(recipe, player, full).size());
            when(second.filter.getFilter()).thenReturn(ItemStack.EMPTY);
            assertEquals(1, handler.getPlanningIngredients(recipe, player, full).size());

            var wrong = first.newDelegate();
            assertEquals(IBatchDelegate.PreparationState.RETRY,
                    wrong.prepare(player, recipe.getId(), dim, first.deployerPos).state());
            var matching = second.newDelegate();
            assertEquals(IBatchDelegate.PreparationState.READY,
                    matching.prepare(player, recipe.getId(), dim, second.deployerPos).state());
            assertTrue(matching.startPreparedOperation(player, List.of(new ItemStack(Items.WAXED_COPPER_BLOCK)),
                    ExtractionLedger.external()));
            assertTrue(first.depotInv.getStackInSlot(0).isEmpty());
            assertTrue(second.depotInv.getStackInSlot(0).is(Items.WAXED_COPPER_BLOCK));
            assertTrue(ItemStack.matches(other, first.heldSlot.get()));
            assertTrue(ItemStack.matches(axe, second.heldSlot.get()));
            matching.recover(player, "cancel");
            assertTrue(ItemStack.matches(other, first.heldSlot.get()));
            assertTrue(ItemStack.matches(axe, second.heldSlot.get()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waxAndUnwaxUseSeparateHandsWithThreeBindingsAndAnUnrelatedPreviewAnchor(boolean filtered) {
        var axe = new DeployerFixture();
        var waxA = new DeployerFixture(axe.level, axe.deployerPos.south());
        var waxB = new DeployerFixture(axe.level, axe.deployerPos.south(2));
        var machines = List.of(axe, waxA, waxB);
        var wax = mockDeployingRecipe("create:deploying/wax", Ingredient.of(Items.OXIDIZED_COPPER),
                Ingredient.of(Items.HONEYCOMB_BLOCK), true,
                List.of(new ProcessingOutput(new ItemStack(Items.WAXED_OXIDIZED_COPPER), 1.0F)));
        var unwax = mockDeployingRecipe("create:deploying/unwax", Ingredient.of(Items.WAXED_OXIDIZED_COPPER),
                Ingredient.of(Items.STONE_AXE, Items.IRON_AXE), true,
                List.of(new ProcessingOutput(new ItemStack(Items.OXIDIZED_COPPER), 1.0F)));
        var player = axe.player;
        var dim = Level.OVERWORLD.location();
        var type = ModType.byId(CreateModIds.ID_DEPLOYER);
        var bound = machines.stream().map(m -> new AltarBindingRegistry.BoundMachine(
                dim, m.deployerPos, type, CreateModIds.ID_DEPLOYER)).toList();
        for (var machine : machines) {
            Item held = machine == axe ? Items.IRON_AXE : Items.HONEYCOMB_BLOCK;
            machine.heldSlot.set(new ItemStack(held));
            doReturn(machine == axe ? unwax : wax).when(machine.deployer).getRecipe(any(ItemStack.class));
            if (filtered) {
                when(machine.filter.getFilter()).thenReturn(new ItemStack(held));
                when(machine.filter.test(any(ItemStack.class))).thenAnswer(inv -> inv.<ItemStack>getArgument(0).is(held));
            }
        }
        var handler = new DeployerRecipeHandler();
        try (var bindings = mockStatic(AltarBindingRegistry.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            for (var recipe : List.of(wax, unwax)) {
                var id = recipe.getId();
                var manager = axe.level.getRecipeManager();
                doReturn(Optional.of(recipe)).when(manager).byKey(id);
                bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(player, type, id)).thenReturn(bound);
                var anchor = recipe == wax ? axe : waxA;
                var preview = CreateDeployRegistration.inspectDeployerPreview(
                        new CraftPrerequisiteChecks.Binding(player, recipe, dim, anchor.deployerPos, axe.endpoint), List.of());
                assertFalse(preview.blocked(), () -> id + " " + preview.warnings());
                assertTrue(preview.warnings().isEmpty());
                var inputs = handler.getPlanningIngredients(recipe, player, handler.getIngredients(recipe));
                Item base = recipe == wax ? Items.OXIDIZED_COPPER : Items.WAXED_OXIDIZED_COPPER;
                assertEquals(1, inputs.size());
                assertEquals(DemandRole.CONSUMED, inputs.get(0).role());
                var active = new ArrayList<DeployerBatchDelegate>();
                for (var machine : machines) {
                    var delegate = machine.newDelegate();
                    var result = delegate.prepare(player, id, dim, machine.deployerPos);
                    boolean matches = (recipe == unwax) == (machine == axe);
                    assertEquals(matches, result.state() == IBatchDelegate.PreparationState.READY);
                    if (matches) {
                        assertTrue(delegate.startPreparedOperation(player, List.of(new ItemStack(base)), ExtractionLedger.external()));
                        active.add(delegate);
                    }
                    assertEquals(matches, machine.depotInv.getStackInSlot(0).is(base));
                }
                assertEquals(recipe == wax ? 2 : 1, active.size());
                active.forEach(delegate -> delegate.recover(player, "cancel"));
                for (var machine : machines) {
                    assertTrue(machine.depotBehaviour.isEmpty());
                    assertTrue(machine.heldSlot.get().is(machine == axe ? Items.IRON_AXE : Items.HONEYCOMB_BLOCK));
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void consumablePreviewRequiresOneCompatibleEmptyHandEvenWithoutAnAnchor(boolean anchored) {
        var axe = new DeployerFixture();
        var wax = new DeployerFixture(axe.level, axe.deployerPos.south());
        var recipe = mockDeployingRecipe("create:item_application/copper_casing_from_wood_using_deployer",
                Ingredient.of(Items.STRIPPED_OAK_WOOD), Ingredient.of(Items.COPPER_INGOT), false,
                List.of(new ProcessingOutput(new ItemStack(Items.COPPER_BLOCK), 1.0F)));
        var id = recipe.getId();
        var dim = Level.OVERWORLD.location();
        var type = ModType.byId(CreateModIds.ID_DEPLOYER);
        var machines = List.of(axe, wax).stream().map(m -> new AltarBindingRegistry.BoundMachine(
                dim, m.deployerPos, type, CreateModIds.ID_DEPLOYER)).toList();
        var binding = new CraftPrerequisiteChecks.Binding(axe.player, recipe, anchored ? dim : null,
                anchored ? axe.deployerPos : null, axe.endpoint);
        axe.heldSlot.set(new ItemStack(Items.IRON_AXE));
        wax.heldSlot.set(new ItemStack(Items.HONEYCOMB, 3));
        try (var bindings = mockStatic(AltarBindingRegistry.class)) {
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(axe.player, type, id)).thenReturn(machines);
            var busy = CreateDeployRegistration.inspectDeployerPreview(binding, List.of());
            assertTrue(busy.blocked());
            assertEquals(List.of(Component.translatable("rsi.create.deploy.error.deployer_hand_occupied")), busy.warnings());
            assertEquals(3, wax.heldSlot.get().getCount());
            assertTrue(CreateWorkstationLocks.tryAcquire(dim, wax.depotPos, this));
            try {
                assertEquals(busy, CreateDeployRegistration.inspectDeployerPreview(binding, List.of()),
                        "其他订单占用主手时也不能把这一台算成空手");
            } finally {
                CreateWorkstationLocks.release(dim, wax.depotPos, this);
            }
            wax.heldSlot.set(ItemStack.EMPTY);
            when(wax.filter.getFilter()).thenReturn(new ItemStack(Items.HONEYCOMB));
            when(wax.filter.test(any(ItemStack.class))).thenReturn(false);
            assertTrue(CreateDeployRegistration.inspectDeployerPreview(binding, List.of()).blocked());
            when(wax.filter.getFilter()).thenReturn(ItemStack.EMPTY);
            wax.state = "EXPANDING";
            var ready = CreateDeployRegistration.inspectDeployerPreview(binding, List.of());
            assertFalse(ready.blocked());
            assertTrue(ready.warnings().isEmpty());
            assertTrue(axe.heldSlot.get().is(Items.IRON_AXE));
            wax.heldSlot.set(new ItemStack(Items.COPPER_INGOT));
            assertTrue(CreateDeployRegistration.inspectDeployerPreview(binding, List.of()).blocked());
        }
    }

    @Test
    void intermediateWearToolRequiresFreeHandButToolSupplyBelongsToWholePlan() {
        var fixture = new DeployerFixture();
        var recipe = mockDeployingRecipe("create:deploying/wear_tool", Ingredient.of(Items.STONE),
                Ingredient.of(Items.IRON_AXE), false,
                List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL), 1.0F)));
        var id = recipe.getId();
        var type = ModType.byId(CreateModIds.ID_DEPLOYER);
        var machine = new AltarBindingRegistry.BoundMachine(
                Level.OVERWORLD.location(), fixture.deployerPos, type, CreateModIds.ID_DEPLOYER);
        var binding = new CraftPrerequisiteChecks.Binding(fixture.player, recipe, null, null, fixture.endpoint);
        try (var bindings = mockStatic(AltarBindingRegistry.class)) {
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(fixture.player, type, id))
                    .thenReturn(List.of(machine));
            fixture.heldSlot.set(new ItemStack(Items.IRON_AXE));
            var occupied = CreateDeployRegistration.inspectDeployerPreview(binding, List.of());
            assertTrue(occupied.blocked());
            assertEquals(List.of(Component.translatable("rsi.create.deploy.error.deployer_hand_occupied")), occupied.warnings());
            fixture.heldSlot.set(ItemStack.EMPTY);
            assertFalse(CreateDeployRegistration.inspectDeployerPreview(binding, List.of()).blocked());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"deployer_hand_occupied", "deployer_overflow_not_empty", "inputs_occupied"})
    void deferredFeedReportsTheChangedSlotAndLeavesForeignItemsAlone(String reason) {
        var fixture = new DeployerFixture();
        var recipe = mockDeployingRecipe("create:deploying/late_occupant", Ingredient.of(Items.STICK),
                Ingredient.of(Items.COPPER_INGOT), false,
                List.of(new ProcessingOutput(new ItemStack(Items.COPPER_BLOCK), 1.0F)));
        fixture.registerRecipe(recipe);
        fixture.state = "EXPANDING";
        var delegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY, delegate.prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(delegate.startPreparedOperation(fixture.player,
                    List.of(new ItemStack(Items.STICK), new ItemStack(Items.COPPER_INGOT)), ExtractionLedger.external()));
            var foreign = new ItemStack(Items.HONEYCOMB, 3);
            switch (reason) {
                case "deployer_hand_occupied" -> fixture.heldSlot.set(foreign);
                case "deployer_overflow_not_empty" -> fixture.overflowItems.add(foreign);
                default -> fixture.depotInv.setStackInSlot(0, foreign);
            }
            fixture.gameTime++;
            fixture.state = "WAITING";
            var observation = delegate.observe(fixture.level);
            assertEquals(MachineOperation.CraftPhase.FAILED, observation.phase());
            var key = (reason.equals("inputs_occupied") ? "rsi.create.error." : "rsi.create.deploy.error.") + reason;
            assertEquals(Component.translatable(key), delegate.craftFailureMessage(observation));
            delegate.recover(fixture.player, "late_occupant");
            var refunded = delegate.failureRecoveredInputs();
            assertEquals(2, refunded.size());
            assertTrue(refunded.stream().anyMatch(stack -> stack.is(Items.STICK)));
            assertTrue(refunded.stream().anyMatch(stack -> stack.is(Items.COPPER_INGOT)));
            var remaining = switch (reason) {
                case "deployer_hand_occupied" -> fixture.heldSlot.get();
                case "deployer_overflow_not_empty" -> fixture.overflowItems.get(0);
                default -> fixture.depotInv.getStackInSlot(0);
            };
            assertTrue(remaining.is(Items.HONEYCOMB));
            assertEquals(3, remaining.getCount());
        }
    }

    @Test
    void changedHandAfterPreparationCannotReceiveBaseOrSupplyWearAndConsumableInputs() {
        var fixture = new DeployerFixture();
        var player = fixture.player;
        var dim = Level.OVERWORLD.location();
        var axe = new ItemStack(Items.IRON_AXE);
        for (var held : List.of(Items.IRON_AXE, Items.GOLD_INGOT)) {
            var recipe = mockDeployingRecipe("create:deploying/consume_held", Ingredient.of(Items.STONE),
                    Ingredient.of(held), false, List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL), 1.0F)));
            fixture.registerRecipe(recipe);
            fixture.heldSlot.set(new ItemStack(held));
            assertEquals(IBatchDelegate.PreparationState.RETRY,
                    fixture.newDelegate().prepare(player, recipe.getId(), dim, fixture.deployerPos).state());
            assertTrue(fixture.heldSlot.get().is(held));
        }
        var recipe = mockDeployingRecipe("create:deploying/keep_axe", Ingredient.of(Items.WAXED_COPPER_BLOCK),
                Ingredient.of(Items.IRON_AXE), true, List.of(new ProcessingOutput(new ItemStack(Items.COPPER_BLOCK), 1.0F)));
        fixture.registerRecipe(recipe);
        fixture.heldSlot.set(axe);
        var delegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(player, recipe.getId(), dim, fixture.deployerPos).state());
        fixture.heldSlot.set(new ItemStack(Items.STICK));
        try (var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertFalse(delegate.startPreparedOperation(player, List.of(new ItemStack(Items.WAXED_COPPER_BLOCK)),
                    ExtractionLedger.external()));
            assertTrue(fixture.depotBehaviour.isEmpty());
            assertTrue(fixture.heldSlot.get().is(Items.STICK));
        }
    }

    @Test
    void deployerRecipePriorityAlignsWithCreate608AndLookupConvertsServerSafely() {
        SandPaperItem sandPaper = DeployTestFixtures.createSandPaperItem(8);
        ItemStack base = new ItemStack(Items.QUARTZ);
        ItemStack heldSandPaper = new ItemStack(sandPaper);
        ItemStack heldIngot = new ItemStack(Items.IRON_INGOT);

        SandPaperPolishingRecipe polishing = mock(SandPaperPolishingRecipe.class);
        when(polishing.getId()).thenReturn(new ResourceLocation("create", "sandpaper_polishing/rose_quartz"));
        when(polishing.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.QUARTZ)));
        when(polishing.getRollableResults()).thenReturn(List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND), 1.0F)));

        DeployerApplicationRecipe deploying = mockDeployingRecipe(
                "create:deploying/quartz_test",
                Ingredient.of(Items.QUARTZ),
                Ingredient.of(sandPaper, Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.EMERALD), 1.0F)));

        ManualApplicationRecipe manual = mockManualRecipe(
                "create:item_application/quartz_manual",
                Ingredient.of(Items.QUARTZ),
                Ingredient.of(sandPaper, Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT), 1.0F)));

        // Priority ranks: SandPaperPolishing > Deploying > ItemApplication
        assertTrue(CreateDeployerSupport.deployerRecipePriority(polishing)
                > CreateDeployerSupport.deployerRecipePriority(deploying));
        assertTrue(CreateDeployerSupport.deployerRecipePriority(deploying)
                > CreateDeployerSupport.deployerRecipePriority(manual));

        // When holding Iron Ingot: Deploying beats ItemApplication (and SandPaperPolishing doesn't trigger)
        Recipe<?> winnerIngot = CreateDeployerSupport.selectHighestPriorityRecipe(
                List.of(manual, deploying, polishing), base, heldIngot);
        assertSame(deploying, winnerIngot);

        // When holding SandPaperItem: SandPaperPolishing wins highest priority
        try (MockedStatic<CreateDeployToolSemantics> sem = mockStatic(CreateDeployToolSemantics.class)) {
            sem.when(CreateDeployToolSemantics::sandPaperIngredient).thenReturn(Ingredient.of(sandPaper));
            Recipe<?> winnerPaper = CreateDeployerSupport.selectHighestPriorityRecipe(
                    List.of(manual, deploying, polishing), base, heldSandPaper);
            assertSame(polishing, winnerPaper);
        }

        // Server-safe *_using_deployer conversion works for ManualApplicationRecipe without touching client classes
        ResourceLocation syntheticId = new ResourceLocation("create", "item_application/quartz_manual_using_deployer");
        assertTrue(CreateDeployRecipeLookup.isSyntheticDeployingId(syntheticId));
        assertEquals(manual.getId(), CreateDeployRecipeLookup.stripUsingDeployerSuffix(syntheticId));
        DeployerApplicationRecipe converted = CreateDeployRecipeLookup.convertServerSafe(
                manual, syntheticId, DeployTestFixtures::createDeployerRecipeFromParams);
        assertNotNull(converted);
        assertEquals(syntheticId, converted.getId());
        assertFalse(converted.shouldKeepHeldItem());
        assertEquals(1, converted.getRollableResults().size());
        assertEquals(Items.GOLD_INGOT, converted.getRollableResults().get(0).getStack().getItem());

        // _manual_only and LogStrippingFakeRecipes are NEVER converted for Deployer
        ManualApplicationRecipe manualOnly = mockManualRecipe(
                "create:item_application/secret_manual_only",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)));
        assertNull(CreateDeployRecipeLookup.convertServerSafe(
                manualOnly,
                new ResourceLocation("create", "item_application/secret_manual_only_using_deployer"),
                DeployTestFixtures::createDeployerRecipeFromParams));

        ManualApplicationRecipe fakeStrip = mockManualRecipe(
                "minecraft:stripped_oak_log_via_vanilla_stripping",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_OAK_LOG), 1.0F)));
        assertNull(CreateDeployRecipeLookup.convertServerSafe(
                fakeStrip,
                new ResourceLocation("minecraft", "stripped_oak_log_via_vanilla_stripping_using_deployer"),
                DeployTestFixtures::createDeployerRecipeFromParams));
    }

    @Test
    void hardPreFeedChecksBlockPunchRedstoneOverflowFilterMismatchBeltFacingAndFunnel() {
        DeployerFixture fixture = new DeployerFixture();
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/iron_plate_cog",
                Ingredient.of(Items.STICK),
                Ingredient.of(Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_NUGGET), 1.0F)));
        fixture.registerRecipe(recipe);

        // 1) PUNCH mode -> FATAL with deployer_punch_mode
        fixture.mode = "PUNCH";
        DeployerBatchDelegate punchDelegate = fixture.newDelegate();
        IBatchDelegate.PreparationResult punchRes = punchDelegate.prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, punchRes.state());
        assertTrue(punchRes.userMessage().toString().contains("rsi.create.deploy.error.deployer_punch_mode"));
        fixture.mode = "USE";

        // 2) Redstone locked -> WAITING (RETRY) with deployer_redstone_locked
        fixture.redstoneLocked = true;
        DeployerBatchDelegate rsDelegate = fixture.newDelegate();
        IBatchDelegate.PreparationResult rsRes = rsDelegate.prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, rsRes.state());
        assertTrue(rsRes.userMessage().toString().contains("rsi.create.deploy.wait.deployer_redstone_locked"));
        fixture.redstoneLocked = false;

        // 3) Unpowered (speed == 0) / overstressed -> WAITING (RETRY)
        when(fixture.deployer.getSpeed()).thenReturn(0.0F);
        IBatchDelegate.PreparationResult noPowerRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, noPowerRes.state());
        assertTrue(noPowerRes.userMessage().toString().contains("rsi.create.error.no_power"));
        when(fixture.deployer.getSpeed()).thenReturn(32.0F);
        when(fixture.deployer.isOverStressed()).thenReturn(true);
        IBatchDelegate.PreparationResult overstressRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, overstressRes.state());
        when(fixture.deployer.isOverStressed()).thenReturn(false);

        // 4) Non-empty overflowItems -> RETRY with deployer_overflow_not_empty
        fixture.overflowItems.add(new ItemStack(Items.BUCKET));
        IBatchDelegate.PreparationResult overflowRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, overflowRes.state());
        assertTrue(overflowRes.userMessage().toString().contains("rsi.create.deploy.error.deployer_overflow_not_empty"));
        fixture.overflowItems.clear();

        // 5) FilteringBehaviour rejects held item -> FATAL with deployer_filter_mismatch (prevents WAITING kick-out!)
        when(fixture.filter.getFilter()).thenReturn(new ItemStack(Items.DIAMOND));
        when(fixture.filter.test(any(ItemStack.class))).thenAnswer(
                inv -> ((ItemStack) inv.getArgument(0)).is(Items.DIAMOND));
        IBatchDelegate.PreparationResult filterRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, filterRes.state());
        assertTrue(filterRes.userMessage().toString().contains("rsi.create.deploy.error.deployer_filter_mismatch"));
        when(fixture.filter.getFilter()).thenReturn(ItemStack.EMPTY);
        when(fixture.filter.test(any(ItemStack.class))).thenReturn(true);

        // 6) BeltBlockEntity below Deployer -> FATAL before taking any materials with Depot hint!
        BeltBlockEntity belt = mock(BeltBlockEntity.class);
        when(fixture.level.getBlockEntity(fixture.depotPos)).thenReturn(belt);
        IBatchDelegate.PreparationResult beltRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, beltRes.state());
        assertTrue(beltRes.userMessage().toString().contains("rsi.create.deploy.error.use_depot_instead_of_belt"));
        when(fixture.level.getBlockEntity(fixture.depotPos)).thenReturn(fixture.depot);

        // 7) Deployer not facing DOWN -> FATAL with deployer_facing_down
        when(fixture.deployerState.getValue(DirectionalKineticBlock.FACING)).thenReturn(Direction.NORTH);
        IBatchDelegate.PreparationResult facingRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, facingRes.state());
        assertTrue(facingRes.userMessage().toString().contains("rsi.create.deploy.error.deployer_facing_down"));
        when(fixture.deployerState.getValue(DirectionalKineticBlock.FACING)).thenReturn(Direction.DOWN);

        // 8) Funnel in middle gap -> FATAL with depot_funnel
        AbstractFunnelBlock funnelBlock = mock(AbstractFunnelBlock.class);
        BlockState funnelState = mock(BlockState.class);
        when(funnelState.getBlock()).thenReturn(funnelBlock);
        when(fixture.level.getBlockState(fixture.deployerPos.below())).thenReturn(funnelState);
        IBatchDelegate.PreparationResult funnelRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.FATAL, funnelRes.state());
        assertTrue(funnelRes.userMessage().toString().contains("rsi.create.deploy.error.depot_funnel"));
        when(fixture.level.getBlockState(fixture.deployerPos.below())).thenReturn(Blocks.AIR.defaultBlockState());

        // 9) Depot locked by another Create machine family via CreateWorkstationLocks -> RETRY
        Object otherMachine = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(Level.OVERWORLD.location(), fixture.depotPos, otherMachine));
        IBatchDelegate.PreparationResult lockRes = fixture.newDelegate().prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.RETRY, lockRes.state());
        assertTrue(lockRes.userMessage().toString().contains("rsi.create.error.workstation_busy"));
        CreateWorkstationLocks.releaseAllByOwner(otherMachine);

        // 10) All preconditions clean -> READY and BOTH Deployer + Depot locked!
        DeployerBatchDelegate readyDelegate = fixture.newDelegate();
        IBatchDelegate.PreparationResult ok = readyDelegate.prepare(
                fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos);
        assertEquals(IBatchDelegate.PreparationState.READY, ok.state());
        assertTrue(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.deployerPos));
        assertTrue(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
        readyDelegate.releasePreparationResources();
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.deployerPos));
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
    }

    @Test
    void consumableCycleObservesExpandingRetractingWaitingAndDrainsRemaindersAndOverflow() {
        DeployerFixture fixture = new DeployerFixture();
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/bucket_recipe",
                Ingredient.of(Items.SPONGE),
                Ingredient.of(Items.WATER_BUCKET),
                false,
                List.of(
                        new ProcessingOutput(new ItemStack(Items.WET_SPONGE), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.KELP), 0.5F)));
        fixture.registerRecipe(recipe);

        DeployerBatchDelegate delegate = fixture.newDelegate();
        assertTrue(delegate.concurrencyCapabilities().supportOffsets().contains(new BlockPos(0, -2, 0)));
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());

        OutputContract contract = delegate.outputContract();
        assertEquals(2, contract.ports().size());
        assertFalse(contract.permitsEmptyResult());

        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(delegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.SPONGE), new ItemStack(Items.WATER_BUCKET)),
                    ExtractionLedger.external()));
        }

        // Inputs placed: water bucket in Deployer main hand, sponge on Depot slot 0
        assertEquals(Items.WATER_BUCKET, fixture.heldSlot.get().getItem());
        assertEquals(Items.SPONGE, fixture.depotInv.getStackInSlot(0).getItem());

        // Tick 1: EXPANDING timer=600 -> WORKING, observedCycle = 400/2000 (single write(tag, false) snapshot!)
        clearInvocations(fixture.deployer);
        fixture.gameTime = 101L;
        fixture.state = "EXPANDING";
        fixture.timer = 600;
        MachineOperation.CraftObservation obs1 = delegate.observe(fixture.level);
        assertEquals(MachineOperation.CraftPhase.WORKING, obs1.phase());
        MachineCycleProgress p1 = delegate.monitorCycleProgress();
        assertTrue(p1.known());
        assertEquals(400L, p1.completedTicks());
        assertEquals(2000L, p1.totalTicks());
        verify(fixture.deployer, times(1)).write(any(CompoundTag.class), eq(false));

        // Tick 2a: RETRACTING timer=1000 -> Depot may not have ticked yet, so NOT prematurely marked consumed!
        fixture.gameTime = 102L;
        fixture.state = "RETRACTING";
        fixture.timer = 1000;
        MachineOperation.CraftObservation obs2a = delegate.observe(fixture.level);
        assertEquals(MachineOperation.CraftPhase.WORKING, obs2a.phase());
        assertEquals(1000L, delegate.monitorCycleProgress().completedTicks());
        assertEquals(Boolean.FALSE, DeployTestFixtures.getField(delegate, "consumed"),
                "RETRACTING && timer == 1000 must not prematurely mark consumed before Depot ticks");

        // Tick 2b: RETRACTING timer<1000 -> BeltDeployerCallbacks settlement guaranteed done!
        fixture.gameTime = 103L;
        fixture.timer = 800;
        fixture.depotInv.setStackInSlot(0, new ItemStack(Items.WET_SPONGE));
        fixture.depotInv.setStackInSlot(1, new ItemStack(Items.KELP));
        fixture.heldSlot.set(new ItemStack(Items.BUCKET));
        fixture.overflowItems.add(new ItemStack(Items.GLASS_BOTTLE));
        fixture.fakeInv.items.set(3, new ItemStack(Items.BOWL));

        MachineOperation.CraftObservation obs2b = delegate.observe(fixture.level);
        assertEquals(MachineOperation.CraftPhase.WORKING, obs2b.phase());
        assertEquals(1200L, delegate.monitorCycleProgress().completedTicks());
        assertEquals(Boolean.TRUE, DeployTestFixtures.getField(delegate, "consumed"),
                "RETRACTING && timer < 1000 confirms settlement");

        // Tick 3: WAITING timer=500 -> DONE!
        fixture.gameTime = 104L;
        fixture.state = "WAITING";
        fixture.timer = 500;
        MachineOperation.CraftObservation obs3 = delegate.observe(fixture.level);
        assertEquals(MachineOperation.CraftPhase.DONE, obs3.phase());

        // Collect physical outputs -> gets Depot slot 0 + slot 1 + main-hand bucket + overflow bottle + fake-player bowl
        List<ItemStack> collected = delegate.outputSource().collectFinal(fixture.player).stacks();
        assertEquals(5, collected.size());
        assertTrue(collected.stream().anyMatch(s -> s.is(Items.WET_SPONGE)));
        assertTrue(collected.stream().anyMatch(s -> s.is(Items.KELP)));
        assertTrue(collected.stream().anyMatch(s -> s.is(Items.BUCKET)));
        assertTrue(collected.stream().anyMatch(s -> s.is(Items.GLASS_BOTTLE)));
        assertTrue(collected.stream().anyMatch(s -> s.is(Items.BOWL)));

        // Deployer main hand, overflowItems, fakePlayer inventory, and Depot are ALL completely clean!
        assertTrue(fixture.heldSlot.get().isEmpty());
        assertTrue(fixture.overflowItems.isEmpty());
        assertTrue(fixture.fakeInv.items.get(3).isEmpty());
        assertTrue(fixture.depotInv.getStackInSlot(0).isEmpty());
        assertTrue(fixture.depotInv.getStackInSlot(1).isEmpty());

        delegate.cleanup(fixture.player);
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
    }

    @Test
    void keepHeldCatalystSwapRestoresOriginalHeldItemOnCompletionAndCancellationAndMissingMachineFallback() {
        DeployerFixture fixture = new DeployerFixture();
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/catalyst_swap",
                Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.GOLD_INGOT),
                true,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 1.0F)));
        fixture.registerRecipe(recipe);

        // Case 1: Original item in Deployer hand (Diamond with custom tag) is swapped for Gold Ingot, then restored on completion!
        ItemStack originalPlayerItem = new ItemStack(Items.DIAMOND);
        originalPlayerItem.getOrCreateTag().putString("owner", "player_tool");
        fixture.heldSlot.set(originalPlayerItem.copy());

        DeployerBatchDelegate delegate = fixture.newDelegate();
        assertTrue(delegate.concurrencyCapabilities().supportOffsets().contains(new BlockPos(0, -2, 0)));
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(delegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()));
        }
        assertEquals(Items.GOLD_INGOT, fixture.heldSlot.get().getItem());

        // Complete cycle
        fixture.gameTime = 101L;
        fixture.state = "EXPANDING";
        fixture.timer = 500;
        delegate.observe(fixture.level);
        fixture.gameTime = 102L;
        fixture.state = "RETRACTING";
        fixture.timer = 800;
        fixture.depotInv.setStackInSlot(0, new ItemStack(Items.GOLD_NUGGET));
        delegate.observe(fixture.level);
        fixture.gameTime = 103L;
        fixture.state = "WAITING";
        fixture.timer = 500;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(fixture.level).phase());

        List<ItemStack> outputs = delegate.outputSource().collectFinal(fixture.player).stacks();
        assertEquals(1, outputs.size());
        assertEquals(Items.GOLD_NUGGET, outputs.get(0).getItem());

        // Releasing reusable catalyst removes gold ingot, returns it to storage, and restores player's original diamond!
        delegate.releaseReusableMaterials(fixture.player);
        assertTrue(ItemStack.isSameItemSameTags(originalPlayerItem, fixture.heldSlot.get()));
        verify(fixture.endpoint).insert(eq(fixture.player), any(ItemStack.class), eq(false));
        delegate.cleanup(fixture.player);

        // Case 2: Cancel BEFORE RETRACTING -> recovers Depot base + catalyst AND restores original diamond to hand!
        fixture.heldSlot.set(originalPlayerItem.copy());
        DeployerBatchDelegate cancelDelegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelDelegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(cancelDelegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()));
        }
        fixture.gameTime = 104L;
        fixture.state = "EXPANDING";
        fixture.timer = 800;
        cancelDelegate.observe(fixture.level);
        cancelDelegate.recover(fixture.player, "user_cancelled");

        assertTrue(ItemStack.isSameItemSameTags(originalPlayerItem, fixture.heldSlot.get()));
        assertTrue(fixture.depotInv.getStackInSlot(0).isEmpty());
        List<ItemStack> recovered = cancelDelegate.failureRecoveredInputs();
        assertNotNull(recovered);
        assertEquals(2, recovered.size());
        assertTrue(recovered.stream().anyMatch(s -> s.is(Items.IRON_INGOT)));
        assertTrue(recovered.stream().anyMatch(s -> s.is(Items.GOLD_INGOT)));

        // Case 3: Machine broken/missing before cleanup -> original diamond returned safely to original storage endpoint!
        fixture.state = "WAITING";
        fixture.timer = 0;
        fixture.heldSlot.set(originalPlayerItem.copy());
        DeployerBatchDelegate brokenDelegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                brokenDelegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(brokenDelegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()));
        }
        when(fixture.level.getBlockEntity(fixture.deployerPos)).thenReturn(null);
        brokenDelegate.recover(fixture.player, "machine_broken");
        verify(fixture.endpoint).insert(eq(fixture.player),
                ArgumentMatchers.argThat(s -> ItemStack.isSameItemSameTags(originalPlayerItem, s)),
                eq(false));
    }

    @Test
    void durabilityToolOnDeployerWearsByOneAndReturnsToResonanceSlot() {
        DeployerFixture fixture = new DeployerFixture();
        SandPaperItem sandPaper = DeployTestFixtures.createSandPaperItem(8);
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/sandpaper_wear",
                Ingredient.of(Items.QUARTZ),
                Ingredient.of(sandPaper),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND), 1.0F)));
        fixture.registerRecipe(recipe);

        ItemStack freshPaper = new ItemStack(sandPaper);
        ResonanceStorageView resonanceView = mock(ResonanceStorageView.class);
        when(resonanceView.insertView(eq(2), any(ItemStack.class), anyInt(), eq(false)))
                .thenReturn(ItemStack.EMPTY);
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        when(ledger.storageEndpoint()).thenReturn(fixture.endpoint);
        when(ledger.resonanceReturnTarget(any(ItemStack.class), any(Ingredient.class)))
                .thenReturn(new ExtractionLedger.ResonanceReturnTarget(resonanceView, 2));

        DeployerBatchDelegate delegate = fixture.newDelegate();
        assertTrue(delegate.concurrencyCapabilities().supportOffsets().contains(new BlockPos(0, -2, 0)));
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        assertTrue(delegate.supportsMixedReusableStock(1));
        assertTrue(delegate.acceptReusableStock(1, List.of(freshPaper.copy()), ledger));

        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(delegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.QUARTZ), freshPaper.copy()),
                    ledger));
        }

        // Simulate Create wearing the held sandpaper by 1 durability during RETRACTING settlement
        fixture.gameTime = 101L;
        fixture.state = "EXPANDING";
        fixture.timer = 400;
        delegate.observe(fixture.level);
        fixture.gameTime = 102L;
        fixture.state = "RETRACTING";
        fixture.timer = 800;
        ItemStack wornPaper = fixture.heldSlot.get().copy();
        wornPaper.setDamageValue(1);
        fixture.heldSlot.set(wornPaper);
        fixture.depotInv.setStackInSlot(0, new ItemStack(Items.DIAMOND));
        delegate.observe(fixture.level);
        fixture.gameTime = 103L;
        fixture.state = "WAITING";
        fixture.timer = 500;
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(fixture.level).phase());

        List<ItemStack> outs = delegate.outputSource().collectFinal(fixture.player).stacks();
        assertEquals(1, outs.size());
        assertEquals(Items.DIAMOND, outs.get(0).getItem());
        assertTrue(fixture.heldSlot.get().isEmpty());

        // Releasing reusable tool inserts worn sandpaper (damage=1) back into Resonance slot 2!
        delegate.releaseReusableMaterials(fixture.player);
        verify(resonanceView).insertView(eq(2),
                ArgumentMatchers.argThat(s -> s.is(sandPaper) && s.getDamageValue() == 1),
                eq(1), eq(false));
        verify(resonanceView).markDirty(fixture.player);
    }

    @Test
    void nativePreemptionProtectionDenialMultiChunkRetentionAndOfflineRecoveryWorkCleanly() {
        DeployerFixture fixture = new DeployerFixture();
        DeployerApplicationRecipe target = mockDeployingRecipe(
                "create:deploying/target_gear",
                Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.GOLD_INGOT),
                true,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 1.0F)));
        DeployerApplicationRecipe preempting = mockDeployingRecipe(
                "create:sequenced_assembly/higher_priority_step",
                Ingredient.of(Items.IRON_INGOT),
                Ingredient.of(Items.GOLD_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.EMERALD), 1.0F)));
        fixture.registerRecipe(target);

        // 1) Native DeployerBlockEntity.getRecipe preemption blocks placement and restores original held item!
        ItemStack playerOriginal = new ItemStack(Items.DIAMOND);
        fixture.heldSlot.set(playerOriginal.copy());
        doReturn(preempting).when(fixture.deployer).getRecipe(any(ItemStack.class));

        DeployerBatchDelegate preemptDel = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                preemptDel.prepare(fixture.player, target.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertFalse(preemptDel.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()));
        }
        assertTrue(ItemStack.isSameItemSameTags(playerOriginal, fixture.heldSlot.get()),
                "Original held item must be restored immediately when native recipe is preempted");
        assertTrue(fixture.depotInv.getStackInSlot(0).isEmpty(), "Base item must NOT be placed on Depot on preemption");
        preemptDel.releasePreparationResources();
        doReturn(target).when(fixture.deployer).getRecipe(any(ItemStack.class));

        // 2) ProtectionChecker denial on either Deployer OR Depot blocks prepare() before locking!
        protectionMock.when(() -> ProtectionChecker.canInteract(eq(fixture.player), eq(fixture.level), eq(fixture.depotPos)))
                .thenReturn(false);
        assertEquals(IBatchDelegate.PreparationState.FATAL,
                fixture.newDelegate().prepare(fixture.player, target.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.deployerPos));
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);

        // 3) Offline recovery (player == null) AFTER RETRACTING settlement returns finished outputs
        //    AND replaced held item safely via CreatePhysicalRecovery (never silently drops)!
        fixture.heldSlot.set(playerOriginal.copy());
        DeployerBatchDelegate offlineDel = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                offlineDel.prepare(fixture.player, target.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
            assertTrue(offlineDel.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()));

            fixture.gameTime = 101L;
            fixture.state = "EXPANDING";
            fixture.timer = 500;
            offlineDel.observe(fixture.level);
            fixture.gameTime = 102L;
            fixture.state = "RETRACTING";
            fixture.timer = 800;
            fixture.depotInv.setStackInSlot(0, new ItemStack(Items.GOLD_NUGGET));
            offlineDel.observe(fixture.level);

            // Simulate offline failure recovery (player == null)
            offlineDel.recover(null, "player_disconnected");
        }
        // Output gold nugget and installed gold ingot returned via offline endpoint.insert(stack, false),
        // and player's original diamond restored into Deployer hand!
        assertTrue(ItemStack.isSameItemSameTags(playerOriginal, fixture.heldSlot.get()));
        verify(fixture.endpoint, atLeastOnce()).insert(
                ArgumentMatchers.argThat(s -> s != null && s.is(Items.GOLD_NUGGET)),
                eq(false));
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.deployerPos));
        assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
    }

    @Test
    void emptyHandDryCyclingDeployerPreparesDefersFeedUntilWaitingAndRefundsFullyIfCancelledBeforeFeed() {
        DeployerFixture fixture = new DeployerFixture();
        DeployerApplicationRecipe recipe = mockDeployingRecipe(
                "create:deploying/dry_cycle_cogwheel",
                Ingredient.of(Items.STICK),
                Ingredient.of(Items.OAK_PLANKS),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.OAK_BUTTON), 1.0F)));
        fixture.registerRecipe(recipe);

        // 1) Empty-handed Deployer dry-cycling in EXPANDING over an empty Depot MUST prepare READY
        //    (avoiding 256 RPM 7-tick vs 6-tick busy retry phase-lock) and defer actual feed until WAITING!
        fixture.state = "EXPANDING";
        fixture.timer = 600;
        fixture.heldSlot.set(ItemStack.EMPTY);

        DeployerBatchDelegate delegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
            assertTrue(delegate.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.STICK), new ItemStack(Items.OAK_PLANKS)),
                    ExtractionLedger.external()));

            // Still dry-cycling -> nothing placed on hand or Depot yet!
            assertTrue(fixture.heldSlot.get().isEmpty());
            assertTrue(fixture.depotInv.getStackInSlot(0).isEmpty());

            // Dry cycle moves into RETRACTING -> still waiting for WAITING before feeding
            fixture.gameTime = 101L;
            fixture.state = "RETRACTING";
            fixture.timer = 500;
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(fixture.level).phase());
            assertTrue(fixture.heldSlot.get().isEmpty());
            assertTrue(fixture.depotInv.getStackInSlot(0).isEmpty());

            // Dry cycle reaches WAITING -> immediately feeds held item + Depot base!
            fixture.gameTime = 102L;
            fixture.state = "WAITING";
            fixture.timer = 0;
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(fixture.level).phase());
            assertEquals(Items.OAK_PLANKS, fixture.heldSlot.get().getItem());
            assertEquals(Items.STICK, fixture.depotInv.getStackInSlot(0).getItem());

            // Real processing cycle completes cleanly: EXPANDING -> RETRACTING(<1000) -> WAITING
            fixture.gameTime = 103L;
            fixture.state = "EXPANDING";
            fixture.timer = 500;
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(fixture.level).phase());
            fixture.gameTime = 104L;
            fixture.state = "RETRACTING";
            fixture.timer = 700;
            fixture.heldSlot.set(ItemStack.EMPTY);
            fixture.depotInv.setStackInSlot(0, new ItemStack(Items.OAK_BUTTON));
            assertEquals(MachineOperation.CraftPhase.WORKING, delegate.observe(fixture.level).phase());
            fixture.gameTime = 105L;
            fixture.state = "WAITING";
            fixture.timer = 0;
            assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(fixture.level).phase());

            List<ItemStack> outs = delegate.outputSource().collectFinal(fixture.player).stacks();
            assertEquals(1, outs.size());
            assertEquals(Items.OAK_BUTTON, outs.get(0).getItem());
            delegate.cleanup(fixture.player);
        }

        // 2) Cancel while still awaiting WAITING -> 100% of unplaced materials refunded, machine untouched!
        fixture.state = "RETRACTING";
        fixture.timer = 400;
        fixture.heldSlot.set(ItemStack.EMPTY);
        DeployerBatchDelegate cancelDel = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                cancelDel.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(cancelDel.startPreparedOperation(
                    fixture.player,
                    List.of(new ItemStack(Items.STICK), new ItemStack(Items.OAK_PLANKS)),
                    ExtractionLedger.external()));
            cancelDel.recover(fixture.player, "cancelled_before_waiting");
        }
        List<ItemStack> refunded = cancelDel.failureRecoveredInputs();
        assertNotNull(refunded);
        assertEquals(2, refunded.size());
        assertTrue(refunded.stream().anyMatch(s -> s.is(Items.STICK)));
        assertTrue(refunded.stream().anyMatch(s -> s.is(Items.OAK_PLANKS)));

        // 3) Non-empty hand while EXPANDING is NOT dry-cycling -> prepare() MUST still return RETRY (busy)!
        fixture.state = "EXPANDING";
        fixture.timer = 500;
        fixture.heldSlot.set(new ItemStack(Items.DIAMOND));
        assertEquals(IBatchDelegate.PreparationState.RETRY,
                fixture.newDelegate().prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
    }

    // -------------------------------------------------------------------------
    // Test helpers & DeployerFixture
    // -------------------------------------------------------------------------

    static DeployerApplicationRecipe mockDeployingRecipe(
            String id, Ingredient base, Ingredient held, boolean keepHeld, List<ProcessingOutput> results) {
        DeployerApplicationRecipe recipe = mock(DeployerApplicationRecipe.class);
        when(recipe.getId()).thenReturn(ResourceLocation.parse(id));
        when(recipe.getProcessedItem()).thenReturn(base);
        when(recipe.getRequiredHeldItem()).thenReturn(held);
        when(recipe.shouldKeepHeldItem()).thenReturn(keepHeld);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, base, held));
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getRollableResults()).thenReturn(results);
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        return recipe;
    }

    static ManualApplicationRecipe mockManualRecipe(
            String id, Ingredient base, Ingredient held, boolean keepHeld, List<ProcessingOutput> results) {
        return DeployTestFixtures.createManualRecipe(id, base, held, keepHeld, results);
    }

    private static final class DeployerFixture {
        final MinecraftServer server = mock(MinecraftServer.class);
        final ServerLevel level;
        final ServerPlayer player = mock(ServerPlayer.class);
        final Inventory playerInv = new Inventory(player);
        final RecipeManager recipeManager = mock(RecipeManager.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final DeployerBlockEntity deployer = mock(DeployerBlockEntity.class);
        final Inventory fakeInv = mock(Inventory.class);
        final DeployerItemHandler deployerHandler = mock(DeployerItemHandler.class);
        final FilteringBehaviour filter = mock(FilteringBehaviour.class);
        final DepotBlockEntity depot = mock(DepotBlockEntity.class);
        final DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        final ItemStackHandler depotInv = new ItemStackHandler(9);
        final BlockState deployerState = mock(BlockState.class);

        final BlockPos deployerPos;
        final BlockPos depotPos;
        final AtomicReference<ItemStack> heldSlot = new AtomicReference<>(ItemStack.EMPTY);
        final DeployerFakePlayer fakePlayer = DeployTestFixtures.createFakePlayer(fakeInv, heldSlot::get);
        final List<ItemStack> overflowItems = new ArrayList<>();

        String state = "WAITING";
        String mode = "USE";
        int timer = 0;
        boolean redstoneLocked = false;
        long gameTime = 100L;

        DeployerFixture() {
            this(mock(ServerLevel.class), new BlockPos(10, 66, 10));
        }

        DeployerFixture(ServerLevel level, BlockPos pos) {
            this.level = level;
            this.deployerPos = pos;
            this.depotPos = pos.below(2);
            // Player & server wiring
            setFieldQuietly(player, "server", server);
            when(player.getServer()).thenReturn(server);
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            when(player.getInventory()).thenReturn(playerInv);
            when(player.serverLevel()).thenReturn(level);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(level.getRecipeManager()).thenReturn(recipeManager);
            when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
            when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
            when(level.getGameTime()).thenAnswer(inv -> gameTime);

            // Blocks & BlockStates
            when(level.getBlockState(deployerPos.below())).thenReturn(Blocks.AIR.defaultBlockState());
            when(level.getBlockState(depotPos)).thenReturn(Blocks.AIR.defaultBlockState());
            when(deployerState.hasProperty(DirectionalKineticBlock.FACING)).thenReturn(true);
            when(deployerState.getValue(DirectionalKineticBlock.FACING)).thenReturn(Direction.DOWN);
            when(deployer.getBlockState()).thenReturn(deployerState);
            when(deployer.getBlockPos()).thenReturn(deployerPos);
            when(deployer.getLevel()).thenReturn(level);
            when(deployer.isRemoved()).thenReturn(false);
            when(deployer.getSpeed()).thenReturn(32.0F);
            when(deployer.isOverStressed()).thenReturn(false);
            when(deployer.getPlayer()).thenReturn(fakePlayer);
            when(deployer.getBehaviour(FilteringBehaviour.TYPE)).thenReturn(filter);
            when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
            when(filter.test(any(ItemStack.class))).thenReturn(true);
            when(filter.isActive()).thenReturn(true);

            // Fake player inventory
            fakeInv.selected = 0;
            setFieldQuietly(fakeInv, "items", NonNullList.withSize(36, ItemStack.EMPTY));
            setFieldQuietly(fakeInv, "offhand", NonNullList.withSize(1, ItemStack.EMPTY));

            // Deployer write(CompoundTag, boolean) snapshot
            doAnswer(inv -> {
                CompoundTag tag = inv.getArgument(0);
                tag.putString("State", state);
                tag.putString("Mode", mode);
                tag.putInt("Timer", timer);
                tag.putBoolean("Powered", redstoneLocked);
                return null;
            }).when(deployer).write(any(CompoundTag.class), eq(false));

            // DeployerItemHandler simulation (slots 0..overflow-1 = overflowItems, last slot = main hand)
            when(deployerHandler.getSlots()).thenAnswer(inv -> 1 + overflowItems.size());
            when(deployerHandler.getHeld()).thenAnswer(inv -> heldSlot.get());
            doAnswer(inv -> {
                ItemStack s = inv.getArgument(0);
                heldSlot.set(s == null ? ItemStack.EMPTY : s.copy());
                return null;
            }).when(deployerHandler).set(any(ItemStack.class));
            when(deployerHandler.extractItem(anyInt(), anyInt(), eq(false))).thenAnswer(inv -> {
                int slot = inv.getArgument(0);
                if (slot < overflowItems.size()) {
                    return overflowItems.remove(slot);
                }
                return ItemStack.EMPTY;
            });
            when(deployer.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                    .thenAnswer(inv -> LazyOptional.of(() -> deployerHandler));

            // Depot & DepotBehaviour simulation
            when(depot.getBlockPos()).thenReturn(depotPos);
            when(depot.isRemoved()).thenReturn(false);
            when(depot.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
            when(depot.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                    .thenAnswer(inv -> LazyOptional.of(() -> depotInv));
            when(depotBehaviour.isEmpty()).thenAnswer(inv -> {
                for (int i = 0; i < depotInv.getSlots(); i++) {
                    if (!depotInv.getStackInSlot(i).isEmpty()) return false;
                }
                return true;
            });
            when(depotBehaviour.getHeldItemStack()).thenAnswer(inv -> depotInv.getStackInSlot(0));
            doAnswer(inv -> {
                TransportedItemStack tis = inv.getArgument(0);
                depotInv.setStackInSlot(0, tis == null ? ItemStack.EMPTY : tis.stack.copy());
                return null;
            }).when(depotBehaviour).setCenteredHeldItem(any(TransportedItemStack.class));
            doAnswer(inv -> {
                depotInv.setStackInSlot(0, ItemStack.EMPTY);
                return null;
            }).when(depotBehaviour).removeHeldItem();

            when(level.getBlockEntity(deployerPos)).thenReturn(deployer);
            when(level.getBlockEntity(depotPos)).thenReturn(depot);

            StorageOperationResult okInsert = mock(StorageOperationResult.class);
            when(okInsert.remainder()).thenReturn(Optional.of(ItemStack.EMPTY));
            when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean())).thenReturn(okInsert);
            when(endpoint.insert(any(ItemStack.class), anyBoolean())).thenReturn(okInsert);
        }

        void registerRecipe(Recipe<?> recipe) {
            ResourceLocation id = recipe.getId();
            doReturn(Optional.of(recipe)).when(recipeManager).byKey(id);
            doReturn(recipe).when(deployer).getRecipe(any(ItemStack.class));
        }

        DeployerBatchDelegate newDelegate() {
            DeployerBatchDelegate d = new DeployerBatchDelegate();
            d.setStorageEndpoint(endpoint);
            return d;
        }

        private static void setFieldQuietly(Object target, String name, Object value) {
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    f.set(target, value);
                    return;
                } catch (NoSuchFieldException ignored) {
                } catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void manualApplicationRefundsBothMaterialsBeforeAndAfterDeployerFeed(boolean deferred) {
        DeployerFixture fixture = new DeployerFixture();
        ManualApplicationRecipe recipe = mockManualRecipe("create:item_application/cancellation",
                Ingredient.of(Items.STONE), Ingredient.of(Items.GOLD_INGOT), false,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_BLOCK), 1.0F)));
        fixture.registerRecipe(recipe);
        if (deferred) {
            fixture.state = "RETRACTING";
            fixture.timer = 400;
        }
        ItemApplicationBatchDelegate delegate = new ItemApplicationBatchDelegate();
        delegate.setStorageEndpoint(fixture.endpoint);
        ModType type = ModType.byId(CreateModIds.ID_DEPLOYER);
        var machine = new AltarBindingRegistry.BoundMachine(
                Level.OVERWORLD.location(), fixture.deployerPos, type, CreateModIds.ID_DEPLOYER);
        try (var bindings = mockStatic(AltarBindingRegistry.class); var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(fixture.player, type, recipe.getId())).thenReturn(List.of(machine));
            assertEquals(IBatchDelegate.PreparationState.READY,
                    delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
            assertTrue(delegate.isUsingBoundDeployer());
            assertTrue(delegate.startPreparedOperation(fixture.player,
                    List.of(new ItemStack(Items.STONE), new ItemStack(Items.GOLD_INGOT)), ExtractionLedger.external()));
            assertEquals(deferred, fixture.depotBehaviour.isEmpty());
            delegate.recover(null, "cancel");
            assertNotNull(delegate.failureRecoveredInputs());
            assertEquals(2, delegate.failureRecoveredInputs().size());
            assertTrue(delegate.failureRecoveredInputs().stream().anyMatch(stack -> stack.is(Items.STONE)));
            assertTrue(delegate.failureRecoveredInputs().stream().anyMatch(stack -> stack.is(Items.GOLD_INGOT)));
            assertTrue(fixture.depotBehaviour.isEmpty());
            assertTrue(fixture.heldSlot.get().isEmpty());
            assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.deployerPos));
            assertFalse(CreateWorkstationLocks.isLocked(Level.OVERWORLD.location(), fixture.depotPos));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "exception", "linkage"})
    void rejectsUnverifiedNativeRecipeAndRollsBackHeldItem(String failure) {
        DeployerFixture fixture = new DeployerFixture();
        var recipe = mockDeployingRecipe("create:deploying/cancellation", Ingredient.of(Items.STONE), Ingredient.of(Items.GOLD_INGOT), false,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_BLOCK), 1.0F)));
        fixture.registerRecipe(recipe);
        var delegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                    delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        switch (failure) {
            case "missing" -> doReturn(null).when(fixture.deployer).getRecipe(any(ItemStack.class));
            case "exception" -> when(fixture.deployer.getRecipe(any(ItemStack.class))).thenThrow(new IllegalStateException());
            case "linkage" -> when(fixture.deployer.getRecipe(any(ItemStack.class))).thenThrow(new NoSuchMethodError());
        }
        try (var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertFalse(delegate.startPreparedOperation(fixture.player,
                    List.of(new ItemStack(Items.STONE), new ItemStack(Items.GOLD_INGOT)),
                    ExtractionLedger.external()), "选方失败时不得投料");
            assertTrue(fixture.depotBehaviour.isEmpty());
            assertTrue(fixture.heldSlot.get().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationAtRetractionBoundaryDistinguishesInputFromOutput(boolean transformed) {
        DeployerFixture fixture = new DeployerFixture();
        var recipe = mockDeployingRecipe("create:deploying/cancellation", Ingredient.of(Items.STONE), Ingredient.of(Items.GOLD_INGOT), false,
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_BLOCK), 1.0F)));
        fixture.registerRecipe(recipe);
        var delegate = fixture.newDelegate();
        assertEquals(IBatchDelegate.PreparationState.READY,
                    delegate.prepare(fixture.player, recipe.getId(), Level.OVERWORLD.location(), fixture.deployerPos).state());
        try (var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            assertTrue(delegate.startPreparedOperation(fixture.player,
                    List.of(new ItemStack(Items.STONE), new ItemStack(Items.GOLD_INGOT)), ExtractionLedger.external()));
            fixture.gameTime++;
            fixture.state = "EXPANDING";
            delegate.observe(fixture.level);
            fixture.gameTime++;
            fixture.state = "RETRACTING";
            fixture.timer = 1000;
            // 同一计时值下，置物台可能尚未执行本轮转换，也可能已经产出。
            if (transformed) {
                fixture.heldSlot.set(ItemStack.EMPTY);
                fixture.depotInv.setStackInSlot(0, new ItemStack(Items.GOLD_BLOCK));
            }
            List<ItemStack> returns = new ArrayList<>();
            when(fixture.endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
                ItemStack stack = inv.getArgument(0);
                returns.add(stack.copy());
                return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
            });
            delegate.recover(null, "cancel");
            assertEquals(transformed ? 0 : 2, delegate.failureRecoveredInputs().size());
            assertEquals(transformed ? 1 : 0, returns.size());
            if (transformed) {
                assertTrue(returns.get(0).is(Items.GOLD_BLOCK));
                assertEquals(1, returns.get(0).getCount());
            }
            assertTrue(fixture.depotBehaviour.isEmpty());
        }
    }
}
