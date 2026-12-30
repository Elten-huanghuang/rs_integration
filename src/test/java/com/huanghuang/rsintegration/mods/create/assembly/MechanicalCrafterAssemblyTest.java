package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.Cell;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.CrafterNode;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementPlan;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyError;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.recipe.GenericRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Comprehensive tests for Create 6.0.8 Mechanical Crafter topology, >3×3 (5×5 Crushing Wheel)
 * coordinate projection, mirror vs strict-forward matching, slot covers, cycle detection,
 * handler claim priority (never degrading to vanilla GENERIC), and delegate IO/rollback.
 */
class MechanicalCrafterAssemblyTest extends BootstrapTest {

    @BeforeAll
    static void initRegistrations() {
        CreateAssemblyRegistration.registerModTypes();
        CreateAssemblyRegistration.registerHandlers();
        CreateAssemblyRegistration.registerExclusions();
    }

    @AfterEach
    void tearDown() {
        CreateWorkstationLocks.clearAll();
    }

    // -------------------------------------------------------------------------
    // 1. >3x3 (5x5 Crushing Wheel 21-slot cross) coordinate mapping across all 4 facings
    // -------------------------------------------------------------------------

    @Test
    void fiveByFiveCrushingWheelCrossMapsExact2DCoordinatesAcrossAllFourFacings() {
        // 5x5 Crushing Wheel pattern (21 cells: 5x5 missing the 4 corners):
        //   . A A A .
        //   A P P P A
        //   A P S P A
        //   A P P P A
        //   . A A A .
        MechanicalCraftingRecipe crushingWheelRecipe = buildCrushingWheel5x5Recipe(true);
        List<IngredientSpec> specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(crushingWheelRecipe);
        assertNotNull(specs);
        assertEquals(21, specs.size());

        for (Direction front : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
            Direction right = front.getCounterClockWise();
            BlockPos origin = new BlockPos(10, 70, 20);
            Map<BlockPos, CrafterNode> graph = new LinkedHashMap<>();

            // Build all 21 cells pointing inward toward center terminal (col=2, row=2).
            BlockPos terminalPos = cellWorldPos(origin, right, 2, 2);
            for (int row = 0; row < 5; row++) {
                for (int col = 0; col < 5; col++) {
                    if (isCorner(col, row, 5, 5)) continue;
                    BlockPos p = cellWorldPos(origin, right, col, row);
                    BlockPos target;
                    if (col == 2 && row == 2) {
                        target = null;
                    } else if (col < 2) {
                        target = cellWorldPos(origin, right, col + 1, row);
                    } else if (col > 2) {
                        target = cellWorldPos(origin, right, col - 1, row);
                    } else if (row < 2) {
                        target = cellWorldPos(origin, right, col, row + 1);
                    } else {
                        target = cellWorldPos(origin, right, col, row - 1);
                    }
                    graph.put(p, new CrafterNode(p, target, front, false, false, null));
                }
            }

            // Starting from ANY cell (e.g. top-most col=1, row=0) resolves to the single terminal!
            BlockPos anyStart = cellWorldPos(origin, right, 1, 0);
            TopologyResult result = MechanicalCrafterTopology.analyzeGraph(graph, anyStart, front);
            assertTrue(result.valid(), "Front " + front + " should be valid, got " + result.error());

            GridLayout layout = result.layout();
            assertEquals(terminalPos, layout.terminalPos(), "Unique terminal for front " + front);
            assertEquals(5, layout.width());
            assertEquals(5, layout.height());
            assertEquals(21, layout.cells().size());

            // Verify Y-flip (+row = DOWN) and +col = front.getCounterClockWise():
            Cell topMiddle = layout.cellAt(2, 0);
            assertNotNull(topMiddle);
            assertEquals(origin.getY(), topMiddle.pos().getY());
            Cell bottomMiddle = layout.cellAt(2, 4);
            assertNotNull(bottomMiddle);
            assertEquals(origin.getY() - 4, bottomMiddle.pos().getY());

            // Verify 5x5 Crushing Wheel fits the 21-slot cross with exact 21 placements!
            Optional<PlacementPlan> plan = MechanicalCrafterTopology.fitRecipe(layout, crushingWheelRecipe, specs);
            assertTrue(plan.isPresent(), "Crushing wheel must fit 21-slot cross for front " + front);
            assertEquals(21, plan.get().slots().size());
            assertFalse(MechanicalCrafterTopology.hasUncoveredEmptyCells(layout, plan.get()));
        }
    }

    // -------------------------------------------------------------------------
    // 2. acceptMirrored == true vs acceptMirrored == false (strict forward only!)
    // -------------------------------------------------------------------------

    @Test
    void asymmetricCrafterRespectsAcceptMirroredFlag() {
        // Asymmetric L-shaped recipe (2x2):
        //   [IRON, EMPTY]
        //   [IRON, GOLD ]
        NonNullList<Ingredient> lIngredients = NonNullList.of(
                Ingredient.EMPTY,
                Ingredient.of(Items.IRON_INGOT), Ingredient.EMPTY,
                Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.GOLD_INGOT));

        MechanicalCraftingRecipe mirroredAllowed = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/asym_mirrored"),
                2, 2, lIngredients, new ItemStack(Items.COMPASS), true);
        MechanicalCraftingRecipe strictForward = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/asym_strict"),
                2, 2, lIngredients, new ItemStack(Items.COMPASS), false);

        List<IngredientSpec> specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(strictForward);
        assertNotNull(specs);
        assertEquals(3, specs.size());

        // Physical crafter wall shaped ONLY as the HORIZONTALLY MIRRORED L:
        //   [EMPTY, cell(1,0)]
        //   [cell(0,1), cell(1,1)]
        Direction front = Direction.SOUTH;
        Direction right = front.getCounterClockWise(); // EAST (+X)
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos p10 = cellWorldPos(origin, right, 1, 0);
        BlockPos p01 = cellWorldPos(origin, right, 0, 1);
        BlockPos p11 = cellWorldPos(origin, right, 1, 1);
        Map<BlockPos, CrafterNode> mirroredWall = new LinkedHashMap<>();
        mirroredWall.put(p10, new CrafterNode(p10, p11, front, false, false, null));
        mirroredWall.put(p01, new CrafterNode(p01, p11, front, false, false, null));
        mirroredWall.put(p11, new CrafterNode(p11, null, front, false, false, null));

        GridLayout layout = MechanicalCrafterTopology.analyzeGraph(mirroredWall, p10, front).layout();
        assertNotNull(layout);
        assertEquals(2, layout.width());
        assertEquals(2, layout.height());

        // acceptMirrored == true -> FITS using horizontal mirror!
        Optional<PlacementPlan> allowedPlan = MechanicalCrafterTopology.fitRecipe(layout, mirroredAllowed, specs);
        assertTrue(allowedPlan.isPresent());
        assertTrue(allowedPlan.get().mirrored());

        // acceptMirrored == false -> REJECTED!
        Optional<PlacementPlan> strictPlan = MechanicalCrafterTopology.fitRecipe(layout, strictForward, specs);
        assertTrue(strictPlan.isEmpty(), "Strict non-mirrored recipe MUST NOT fit mirrored-only array");
    }

    // -------------------------------------------------------------------------
    // 3. Empty slots & slot covers (covered) conflict vs valid covered holes
    // -------------------------------------------------------------------------

    @Test
    void slotCoversAllowedOnEmptyPositionsButRejectedOnRequiredIngredientCells() {
        // 3x3 recipe with empty center:
        //   [P, P, P]
        //   [P, ., P]
        //   [P, P, P]
        NonNullList<Ingredient> chestGrid = NonNullList.of(
                Ingredient.EMPTY,
                Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS),
                Ingredient.of(Items.OAK_PLANKS), Ingredient.EMPTY,                Ingredient.of(Items.OAK_PLANKS),
                Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS));
        MechanicalCraftingRecipe ringRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/ring"),
                3, 3, chestGrid, new ItemStack(Items.CHEST), true);
        List<IngredientSpec> specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(ringRecipe);

        // Case A: 3x3 wall with slot cover at center (1,1) -> VALID and NO uncovered empty slots!
        GridLayout coveredCenter = buildRectangularLayout(3, 3, Set.of(new int[]{1, 1}));
        Optional<PlacementPlan> centerPlan = MechanicalCrafterTopology.fitRecipe(coveredCenter, ringRecipe, specs);
        assertTrue(centerPlan.isPresent());
        assertFalse(MechanicalCrafterTopology.hasUncoveredEmptyCells(coveredCenter, centerPlan.get()));

        // Case B: 3x3 wall with NO slot cover at center (1,1) -> VALID, marks uncovered empty cell!
        GridLayout uncoveredCenter = buildRectangularLayout(3, 3, Set.of());
        Optional<PlacementPlan> uncoveredPlan = MechanicalCrafterTopology.fitRecipe(uncoveredCenter, ringRecipe, specs);
        assertTrue(uncoveredPlan.isPresent());
        assertTrue(MechanicalCrafterTopology.hasUncoveredEmptyCells(uncoveredCenter, uncoveredPlan.get()));

        // Case C: 3x3 wall with slot cover on required cell (0,0) -> REJECTED!
        GridLayout coveredCorner = buildRectangularLayout(3, 3, Set.of(new int[]{0, 0}));
        assertTrue(MechanicalCrafterTopology.fitRecipe(coveredCorner, ringRecipe, specs).isEmpty());
    }

    // -------------------------------------------------------------------------
    // 4. Cycle detection & unique terminal root resolution
    // -------------------------------------------------------------------------

    @Test
    void cycleDetectionAndNonUniqueTerminalsAreRejected() {
        Direction front = Direction.NORTH;
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(1, 64, 0);
        BlockPos c = new BlockPos(1, 63, 0);
        BlockPos d = new BlockPos(0, 63, 0);

        // 4-cycle: a -> b -> c -> d -> a
        Map<BlockPos, CrafterNode> cycleGraph = new LinkedHashMap<>();
        cycleGraph.put(a, new CrafterNode(a, b, front, false, false, null));
        cycleGraph.put(b, new CrafterNode(b, c, front, false, false, null));
        cycleGraph.put(c, new CrafterNode(c, d, front, false, false, null));
        cycleGraph.put(d, new CrafterNode(d, a, front, false, false, null));

        TopologyResult cycleResult = MechanicalCrafterTopology.analyzeGraph(cycleGraph, a, front);
        assertFalse(cycleResult.valid());
        assertEquals(TopologyError.CYCLE_DETECTED, cycleResult.error());

        // Cycle in an upstream branch feeding into a node: x <-> y, with z -> y
        BlockPos x = new BlockPos(5, 64, 0);
        BlockPos y = new BlockPos(6, 64, 0);
        BlockPos z = new BlockPos(7, 64, 0);
        Map<BlockPos, CrafterNode> branchCycle = new LinkedHashMap<>();
        branchCycle.put(x, new CrafterNode(x, y, front, false, false, null));
        branchCycle.put(y, new CrafterNode(y, x, front, false, false, null));
        branchCycle.put(z, new CrafterNode(z, y, front, false, false, null));

        TopologyResult branchCycleResult = MechanicalCrafterTopology.analyzeGraph(branchCycle, z, front);
        assertFalse(branchCycleResult.valid());
        assertEquals(TopologyError.CYCLE_DETECTED, branchCycleResult.error());
    }

    // -------------------------------------------------------------------------
    // 5. High-priority claim: MechanicalCraftingRecipe NEVER degrades to vanilla GENERIC
    // -------------------------------------------------------------------------

    @Test
    void mechanicalCraftingRecipeNeverDegradesToVanillaGenericWhileRegularShapedStaysVanilla() {
        MechanicalCraftingRecipe crushingWheel = buildCrushingWheel5x5Recipe(true);

        // ModType.classifyRecipe MUST classify MechanicalCraftingRecipe as create_mechanical_crafter
        ModType classified = ModType.classifyRecipe(crushingWheel);
        assertNotNull(classified);
        assertEquals(CreateModIds.ID_MECHANICAL_CRAFTER, classified.id());

        // ModRecipeHandlers.claimFor MUST pick MechanicalCrafterRecipeHandler (priority 0 > Generic -1000)
        ModRecipeHandlers.Claim claim = ModRecipeHandlers.claimFor(crushingWheel);
        assertFalse(claim.ambiguous());
        assertNotNull(claim.winner());
        assertEquals(MechanicalCrafterRecipeHandler.class, claim.winner().getClass());
        assertEquals(ModRecipeHandler.CLAIM_PRIORITY_SPECIALIZED, claim.winner().claimPriority());
        assertEquals(CreateModIds.ID_MECHANICAL_CRAFTER, claim.winner().modType(crushingWheel).id());
        assertTrue(claim.winner().supportsDeterministicProjection(crushingWheel));
        assertTrue(claim.winner().hasCustomSecondaryOutputs(crushingWheel));
        assertTrue(claim.winner().hasStructuredOutputContract(crushingWheel));
        assertEquals(21, claim.winner().getIngredients(crushingWheel).size());
        assertEquals(2, claim.winner().getResultItem(crushingWheel, RegistryAccess.EMPTY).getCount());

        // Regular vanilla ShapedRecipe MUST stay owned by GenericRecipeHandler (crafting table!)
        ShapedRecipe vanillaChest = new ShapedRecipe(
                new ResourceLocation("minecraft", "chest"),
                "",
                CraftingBookCategory.MISC,
                3, 3,
                NonNullList.of(
                        Ingredient.EMPTY,
                        Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS),
                        Ingredient.of(Items.OAK_PLANKS), Ingredient.EMPTY,                Ingredient.of(Items.OAK_PLANKS),
                        Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS)),
                new ItemStack(Items.CHEST));

        ModRecipeHandlers.Claim vanillaClaim = ModRecipeHandlers.claimFor(vanillaChest);
        assertNotNull(vanillaClaim.winner());
        assertEquals(GenericRecipeHandler.class, vanillaClaim.winner().getClass());
        assertNull(ModType.classifyRecipe(vanillaChest));

        // Automatic shaped eligibility respects allowRegularCraftingInCrafter & maxFireworkIngredientsInCrafter
        assertTrue(MechanicalCrafterRecipeHandler.isAutomaticShapedCandidate(vanillaChest, true, 9));
        assertFalse(MechanicalCrafterRecipeHandler.isAutomaticShapedCandidate(vanillaChest, false, 9));

        ShapelessRecipe singleShapeless = new ShapelessRecipe(
                new ResourceLocation("minecraft", "oak_planks"),
                "",
                CraftingBookCategory.BUILDING,
                new ItemStack(Items.OAK_PLANKS, 4),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG)));
        assertTrue(MechanicalCrafterRecipeHandler.isAutomaticShapedCandidate(singleShapeless, true, 9));

        FireworkRocketRecipe firework = new FireworkRocketRecipe(
                new ResourceLocation("minecraft", "firework_rocket"), CraftingBookCategory.MISC);
        assertTrue(MechanicalCrafterRecipeHandler.isAllowedByFireworkLimit(firework, 9, 9));
        assertFalse(MechanicalCrafterRecipeHandler.isAllowedByFireworkLimit(firework, 10, 9));
    }

    // -------------------------------------------------------------------------
    // 6. Real delegate IO: direct getInventory().insertItem (never Capability!),
    //    redstone trigger on empty slots, INSERTING continuous drain of primary + remainders,
    //    and IDLE rollback via setStackInSlot(0, EMPTY)
    // -------------------------------------------------------------------------

    @Test
    void delegateInsertsPerCellDirectlyTriggersRedstoneAndDrainsPrimaryPlusRemaindersDuringInserting() {
        // 2x1 array (left -> right) running a 1x1 recipe with 1 uncovered empty slot + bucket remainder!
        NonNullList<Ingredient> grid = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.MILK_BUCKET));
        MechanicalCraftingRecipe bucketRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/milk_test"),
                1, 1, grid, new ItemStack(Items.CAKE, 1), true);

        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(net.minecraft.world.level.Level.OVERWORLD);

        BlockPos leftPos = new BlockPos(0, 64, 0);
        BlockPos termPos = new BlockPos(1, 64, 0);
        BlockPos depotPos = new BlockPos(2, 64, 0);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        AtomicReference<String> leftPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        AtomicReference<String> termPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        AtomicInteger termCountdown = new AtomicInteger(0);
        AtomicBoolean redstonePulsed = new AtomicBoolean(false);

        MechanicalCrafterBlockEntity leftBe = mockCrafter(leftPos, Direction.SOUTH, Direction.EAST, leftPhase, new AtomicInteger(0));
        MechanicalCrafterBlockEntity termBe = mockCrafter(termPos, Direction.SOUTH, Direction.EAST, termPhase, termCountdown);

        // When terminal.checkCompletedRecipe(true) is called, transition into CRAFTING (2000 countdown).
        doAnswer(inv -> {
            if (Boolean.TRUE.equals(inv.getArgument(0))) {
                redstonePulsed.set(true);
                leftPhase.set(MechanicalCrafterTopology.PHASE_WAITING);
                termPhase.set(MechanicalCrafterTopology.PHASE_CRAFTING);
                termCountdown.set(2000);
            }
            return null;
        }).when(termBe).checkCompletedRecipe(true);

        // Output Depot at (2, 64, 0) backed by a 1-slot ItemStackHandler
        DepotBlockEntity depotBe = mock(DepotBlockEntity.class);
        DepotBehaviour depotBehaviour = mock(DepotBehaviour.class);
        ItemStackHandler depotInv = new ItemStackHandler(1);
        when(depotBe.getBlockPos()).thenReturn(depotPos);
        when(depotBe.isRemoved()).thenReturn(false);
        when(depotBe.getBehaviour(DepotBehaviour.TYPE)).thenReturn(depotBehaviour);
        when(depotBehaviour.isEmpty()).thenAnswer(inv -> depotInv.getStackInSlot(0).isEmpty());
        when(depotBehaviour.getHeldItemStack()).thenAnswer(inv -> depotInv.getStackInSlot(0));
        when(depotBe.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(inv -> LazyOptional.of(() -> depotInv));

        when(level.getBlockEntity(leftPos)).thenReturn(leftBe);
        when(level.getBlockEntity(termPos)).thenReturn(termBe);
        when(level.getBlockEntity(depotPos)).thenReturn(depotBe);

        // Configure delegate via package-private test hooks
        MechanicalCrafterBatchDelegate delegate = new MechanicalCrafterBatchDelegate();
        delegate.initForTest(level, termPos, bucketRecipe,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(bucketRecipe));

        assertTrue(delegate.bindMachine(level, leftBe));
        assertTrue(delegate.structureValid());
        assertTrue(delegate.inputsIdle());
        assertTrue(delegate.isPowered());
        assertEquals(IBatchDelegateReady(), delegate.validateMachinePreconditions(null).state());

        // Lock positions MUST include BOTH crafters AND the output Depot!
        List<BlockPos> locks = delegate.auxiliaryLockPositions(level, termPos);
        assertTrue(locks.containsAll(List.of(leftPos, termPos, depotPos)));

        // Place inputs -> must call getInventory().insertItem directly and NEVER getCapability(ITEM_HANDLER)!
        delegate.addRemainingForTest(new ItemStack(Items.MILK_BUCKET));
        assertTrue(delegate.placeInputs(List.of(new ItemStack(Items.MILK_BUCKET))));
        delegate.markStartedForTest();

        assertTrue(redstonePulsed.get(), "Uncovered empty cell must trigger terminal.checkCompletedRecipe(true)");
        verify(leftBe, never()).getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any());
        verify(termBe, never()).getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any());
        verify(leftBe.getInventory()).insertItem(eq(0), any(ItemStack.class), eq(false));

        // During CRAFTING (countdown 1000/2000), progress should report 2000/3000
        termCountdown.set(1000);
        MachineCycleProgress progress = delegate.sampleCycleProgress(level, termBe);
        assertTrue(progress.known());
        assertEquals(2000L, progress.completedTicks());
        assertEquals(3000L, progress.totalTicks());
        assertFalse(delegate.isProcessingFinished(level, termBe));

        // Terminal enters INSERTING with CAKE in 1-slot Depot -> delegate drains CAKE while still INSERTING!
        termPhase.set(MechanicalCrafterTopology.PHASE_INSERTING);
        depotInv.setStackInSlot(0, new ItemStack(Items.CAKE));
        assertFalse(delegate.isProcessingFinished(level, termBe));
        assertTrue(depotInv.getStackInSlot(0).isEmpty(), "Delegate must drain Depot during INSERTING");

        // Next tick Create pushes craftingRemainingItem (EMPTY BUCKET) and returns chain to IDLE!
        depotInv.setStackInSlot(0, new ItemStack(Items.BUCKET));
        leftPhase.set(MechanicalCrafterTopology.PHASE_IDLE);
        termPhase.set(MechanicalCrafterTopology.PHASE_IDLE);
        assertTrue(delegate.isProcessingFinished(level, termBe));

        List<ItemStack> outputs = delegate.collectPhysicalOutputs(null);
        assertEquals(2, outputs.size());
        assertEquals(Items.CAKE, outputs.get(0).getItem());
        assertEquals(Items.BUCKET, outputs.get(1).getItem());
    }

    @Test
    void idleRollbackRecoversItemsViaSetStackInSlotBecauseInventoryForbidsExtraction() {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(net.minecraft.world.level.Level.OVERWORLD);
        BlockPos pos = new BlockPos(0, 64, 0);
        BlockPos outPos = new BlockPos(0, 63, 0);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        AtomicReference<String> phase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        MechanicalCrafterBlockEntity crafter = mockCrafter(pos, Direction.SOUTH, Direction.DOWN, phase, new AtomicInteger(0));
        when(level.getBlockEntity(pos)).thenReturn(crafter);
        when(level.getBlockEntity(outPos)).thenReturn(null);

        // Simulate checkCompletedRecipe(true) NOT leaving IDLE -> placeInputs must roll back via setStackInSlot(0, EMPTY)!
        NonNullList<Ingredient> grid = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT));
        MechanicalCraftingRecipe singleRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/single_rollback"),
                1, 1, grid, new ItemStack(Items.IRON_NUGGET), true);

        MechanicalCrafterBatchDelegate delegate = new MechanicalCrafterBatchDelegate();
        delegate.initForTest(level, pos, singleRecipe,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(singleRecipe));

        assertTrue(delegate.bindMachine(level, crafter));
        assertEquals(IBatchDelegateReady(), delegate.validateMachinePreconditions(null).state());

        delegate.addRemainingForTest(new ItemStack(Items.IRON_INGOT));
        assertFalse(delegate.placeInputs(List.of(new ItemStack(Items.IRON_INGOT))));

        // Must have cleared slot 0 via setStackInSlot(0, EMPTY) (NOT extractItem!) and restored remaining!
        verify(crafter.getInventory()).setStackInSlot(eq(0), eq(ItemStack.EMPTY));
        verify(crafter.getInventory(), never()).extractItem(anyInt(), anyInt(), anyBoolean());
        assertFalse(delegate.remainingForTest().get(0).isEmpty());
        assertEquals(Items.IRON_INGOT, delegate.remainingForTest().get(0).getItem());
    }

    @Test
    void terminalPointingIntoBeltFailsClosedEvenWhenBeltExposesItemHandlerCapability() {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(net.minecraft.world.level.Level.OVERWORLD);
        BlockPos pos = new BlockPos(0, 64, 0);
        BlockPos beltPos = new BlockPos(1, 64, 0);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        AtomicReference<String> phase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        MechanicalCrafterBlockEntity crafter = mockCrafter(pos, Direction.SOUTH, Direction.EAST, phase, new AtomicInteger(0));
        BeltBlockEntity belt = mock(BeltBlockEntity.class);
        ItemStackHandler beltHandler = new ItemStackHandler(1);
        when(belt.isRemoved()).thenReturn(false);
        when(belt.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(inv -> LazyOptional.of(() -> beltHandler));

        when(level.getBlockEntity(pos)).thenReturn(crafter);
        when(level.getBlockEntity(beltPos)).thenReturn(belt);

        NonNullList<Ingredient> grid = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT));
        MechanicalCraftingRecipe singleRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/belt_guard"),
                1, 1, grid, new ItemStack(Items.IRON_NUGGET), true);

        MechanicalCrafterBatchDelegate delegate = new MechanicalCrafterBatchDelegate();
        delegate.initForTest(level, pos, singleRecipe,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(singleRecipe));

        assertTrue(delegate.bindMachine(level, crafter));
        assertEquals(
                com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState.FATAL,
                delegate.validateMachinePreconditions(null).state());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState IBatchDelegateReady() {
        return com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState.READY;
    }

    private static MechanicalCrafterBlockEntity mockCrafter(
            BlockPos pos,
            Direction front,
            Direction targetDir,
            AtomicReference<String> phaseRef,
            AtomicInteger countdownRef) {
        MechanicalCrafterBlockEntity be = mock(MechanicalCrafterBlockEntity.class);
        MechanicalCrafterBlockEntity.Inventory inv = mock(MechanicalCrafterBlockEntity.Inventory.class);
        AtomicReference<ItemStack> slot = new AtomicReference<>(ItemStack.EMPTY);

        when(be.getBlockPos()).thenReturn(pos);
        when(be.isRemoved()).thenReturn(false);
        when(be.getSpeed()).thenReturn(64.0F);
        when(be.isOverStressed()).thenReturn(false);
        when(be.getTargetDirection()).thenReturn(targetDir);
        when(be.getInventory()).thenReturn(inv);
        when(be.craftingItemPresent()).thenAnswer(i -> !slot.get().isEmpty());
        when(be.craftingItemOrCoverPresent()).thenAnswer(i -> !slot.get().isEmpty());

        net.minecraft.world.level.block.state.BlockState state = mock(net.minecraft.world.level.block.state.BlockState.class);
        when(state.hasProperty(com.simibubi.create.content.kinetics.base.HorizontalKineticBlock.HORIZONTAL_FACING))
                .thenReturn(true);
        when(state.getValue(com.simibubi.create.content.kinetics.base.HorizontalKineticBlock.HORIZONTAL_FACING))
                .thenReturn(front);
        when(state.hasProperty(com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock.POINTING))
                .thenReturn(true);
        when(state.getValue(com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock.POINTING))
                .thenReturn(com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock
                        .pointingFromFacing(targetDir.getOpposite(), front));
        assertEquals(targetDir, MechanicalCrafterTopology.targetDirectionOf(state));
        when(be.getBlockState()).thenReturn(state);

        when(inv.getStackInSlot(0)).thenAnswer(i -> slot.get());
        when(inv.insertItem(eq(0), any(ItemStack.class), eq(false))).thenAnswer(i -> {
            ItemStack incoming = i.getArgument(1);
            if (!slot.get().isEmpty()) return incoming;
            slot.set(incoming.copyWithCount(1));
            return ItemStack.EMPTY;
        });
        doAnswer(i -> {
            slot.set(i.getArgument(1));
            return null;
        }).when(inv).setStackInSlot(eq(0), any(ItemStack.class));

        doAnswer(i -> {
            CompoundTag tag = i.getArgument(0);
            tag.putString("Phase", phaseRef.get());
            tag.putInt("CountDown", countdownRef.get());
            return null;
        }).when(be).write(any(CompoundTag.class), anyBoolean());

        return be;
    }

    private static BlockPos cellWorldPos(BlockPos origin, Direction right, int col, int row) {
        return origin.relative(right, col).below(row);
    }

    private static boolean isCorner(int col, int row, int w, int h) {
        return (col == 0 || col == w - 1) && (row == 0 || row == h - 1);
    }

    private static GridLayout buildRectangularLayout(int width, int height, Set<int[]> coveredCoords) {
        Direction front = Direction.SOUTH;
        Direction right = front.getCounterClockWise();
        BlockPos origin = new BlockPos(0, 64, 0);
        Map<BlockPos, CrafterNode> graph = new LinkedHashMap<>();
        for (int r = 0; r < height; r++) {
            for (int c = 0; c < width; c++) {
                boolean covered = false;
                for (int[] cc : coveredCoords) {
                    if (cc[0] == c && cc[1] == r) {
                        covered = true;
                        break;
                    }
                }
                BlockPos p = cellWorldPos(origin, right, c, r);
                BlockPos target;
                if (c == width - 1 && r == height - 1) target = null;
                else if (c < width - 1) target = cellWorldPos(origin, right, c + 1, r);
                else target = cellWorldPos(origin, right, c, r + 1);
                graph.put(p, new CrafterNode(p, target, front, covered, false, null));
            }
        }
        return MechanicalCrafterTopology.analyzeGraph(graph, origin, front).layout();
    }

    private static final RecipeType<MechanicalCraftingRecipe> TEST_MECH_TYPE = new RecipeType<>() {
        @Override
        public String toString() {
            return "create:mechanical_crafting";
        }
    };

    private static MechanicalCraftingRecipe testMechanicalRecipe(
            ResourceLocation id, int width, int height,
            NonNullList<Ingredient> grid, ItemStack result, boolean acceptMirrored) {
        return new MechanicalCraftingRecipe(id, "", width, height, grid, result, acceptMirrored) {
            @Override
            public RecipeType<?> getType() {
                return TEST_MECH_TYPE;
            }

            @Override
            public RecipeSerializer<?> getSerializer() {
                return null;
            }
        };
    }

    private static MechanicalCraftingRecipe buildCrushingWheel5x5Recipe(boolean acceptMirrored) {
        Ingredient a = Ingredient.of(Items.ANDESITE);
        Ingredient p = Ingredient.of(Items.OAK_PLANKS);
        Ingredient s = Ingredient.of(Items.STONE);
        Ingredient e = Ingredient.EMPTY;
        NonNullList<Ingredient> grid = NonNullList.of(
                Ingredient.EMPTY,
                e, a, a, a, e,
                a, p, p, p, a,
                a, p, s, p, a,
                a, p, p, p, a,
                e, a, a, a, e);
        return testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/crushing_wheel"),
                5,
                5,
                grid,
                new ItemStack(Items.GRINDSTONE, 2),
                acceptMirrored);
    }
}
