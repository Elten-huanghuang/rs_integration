package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.ItemEntityAccessor;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.Cell;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.CrafterNode;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementPlan;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyError;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.recipe.GenericRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import net.createmod.catnip.math.Pointing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;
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
        CreateMultiMachineLifecycle.clearAllOnServerStop();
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

            // Verify targetDirectionOf matches Create's MechanicalCrafterBlock.getTargetDirection(state)
            // for all 4 Pointing values (UP/DOWN/RIGHT=front.getCounterClockWise()/LEFT=front.getClockWise())
            // AND agrees with pointingFromFacing(clickedFace, front) where clickedFace = targetDir.getOpposite()!
            for (Direction targetDir : new Direction[]{Direction.UP, Direction.DOWN, front.getCounterClockWise(), front.getClockWise()}) {
                Pointing pointing = pointingForTargetDirection(front, targetDir);
                assertEquals(pointing,
                        MechanicalCrafterBlock
                                .pointingFromFacing(targetDir.getOpposite(), front),
                        "pointingFromFacing(clickedFace, front) mismatch for front=" + front + " targetDir=" + targetDir);
                BlockState probeState = mock(BlockState.class);
                when(probeState.hasProperty(HorizontalKineticBlock.HORIZONTAL_FACING)).thenReturn(true);
                when(probeState.getValue(HorizontalKineticBlock.HORIZONTAL_FACING)).thenReturn(front);
                when(probeState.hasProperty(MechanicalCrafterBlock.POINTING)).thenReturn(true);
                when(probeState.getValue(MechanicalCrafterBlock.POINTING)).thenReturn(pointing);
                assertEquals(targetDir, MechanicalCrafterTopology.targetDirectionOf(probeState),
                        "targetDirectionOf mismatch for front=" + front + " pointing=" + pointing);
            }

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
        CakeCraft fixture = startCakeCraft();
        MechanicalCrafterBatchDelegate delegate = fixture.delegate();
        ServerLevel level = fixture.level();
        MechanicalCrafterBlockEntity termBe = fixture.terminal();
        AtomicReference<String> termPhase = fixture.phase();
        AtomicReference<String> leftPhase = fixture.leftPhase();
        AtomicInteger termCountdown = fixture.countdown();
        ItemStackHandler depotInv = fixture.depot();

        // During CRAFTING (countdown 1000/2000), isProcessingFinished refreshes snapshot once and
        // sampleCycleProgress reuses it cleanly -> 2000/3000
        termCountdown.set(1000);
        assertFalse(delegate.isProcessingFinished(level, termBe));
        MachineCycleProgress progress = delegate.sampleCycleProgress(level, termBe);
        assertTrue(progress.known());
        assertEquals(2000L, progress.completedTicks());
        assertEquals(3000L, progress.totalTicks());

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
        when(level.dimension()).thenReturn(Level.OVERWORLD);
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
        when(level.dimension()).thenReturn(Level.OVERWORLD);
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
                PreparationState.FATAL,
                delegate.validateMachinePreconditions(null).state());
    }

    // -------------------------------------------------------------------------
    // 7. Wave 2 P1-3: 共享箱子归属验证——非空箱子拒单 + 合成途中外部塞入 64 颗钻石绝不被误取
    // -------------------------------------------------------------------------

    @Test
    void outputContainerRejectsPreOccupiedChestAndNeverStealsExternalDiamondsInsertedMidCraft() {
        NonNullList<Ingredient> grid = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.MILK_BUCKET));
        MechanicalCraftingRecipe milkRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/budget_guard_cake"),
                1, 1, grid, new ItemStack(Items.CAKE, 1), true);

        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        BlockPos termPos = new BlockPos(0, 64, 0);
        BlockPos chestPos = new BlockPos(1, 64, 0);

        AtomicReference<String> termPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        AtomicInteger termCountdown = new AtomicInteger(0);
        MechanicalCrafterBlockEntity termBe = mockCrafter(termPos, Direction.SOUTH, Direction.EAST, termPhase, termCountdown);
        doAnswer(inv -> {
            if (Boolean.TRUE.equals(inv.getArgument(0))) {
                termPhase.set(MechanicalCrafterTopology.PHASE_CRAFTING);
                termCountdown.set(2000);
            }
            return null;
        }).when(termBe).checkCompletedRecipe(true);

        // 普通容器（非 Depot）：先放满杂物测试准备期拒绝
        BlockEntity chestBe = mock(BlockEntity.class);
        ItemStackHandler chestInv = new ItemStackHandler(9);
        chestInv.setStackInSlot(0, new ItemStack(Items.DIAMOND, 64));
        when(chestBe.isRemoved()).thenReturn(false);
        when(chestBe.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(inv -> LazyOptional.of(() -> chestInv));

        when(level.getBlockEntity(termPos)).thenReturn(termBe);
        when(level.getBlockEntity(chestPos)).thenReturn(chestBe);

        MechanicalCrafterBatchDelegate delegate = new MechanicalCrafterBatchDelegate();
        delegate.initForTest(level, termPos, milkRecipe,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(milkRecipe));
        assertTrue(delegate.bindMachine(level, termBe));

        // 箱子非空 -> inputsIdle 为 false 且 validateMachinePreconditions 返回 RETRY（拒绝在共享杂物箱启动）
        assertFalse(delegate.inputsIdle());
        assertEquals(PreparationState.RETRY, delegate.validateMachinePreconditions(null).state());

        // 清空箱子后准备通过，启动投料
        chestInv.setStackInSlot(0, ItemStack.EMPTY);
        assertTrue(delegate.inputsIdle());
        assertEquals(PreparationState.READY, delegate.validateMachinePreconditions(null).state());
        assertTrue(delegate.canCollectResultWithoutWorldCapture());

        delegate.addRemainingForTest(new ItemStack(Items.MILK_BUCKET));
        assertTrue(delegate.placeInputs(List.of(new ItemStack(Items.MILK_BUCKET))));
        delegate.markStartedForTest();

        // 模拟加工期间：外部玩家往箱子槽 0 塞入 64 颗钻石、槽 3 塞入额外 5 个蛋糕（超预算！）
        // Create 则在槽 1 放入 1 个蛋糕（主产物）和槽 2 放入 1 个空桶（craftingRemainingItem）
        chestInv.setStackInSlot(0, new ItemStack(Items.DIAMOND, 64));
        chestInv.setStackInSlot(1, new ItemStack(Items.CAKE, 1));
        chestInv.setStackInSlot(2, new ItemStack(Items.BUCKET, 1));
        chestInv.setStackInSlot(3, new ItemStack(Items.CAKE, 5));

        termPhase.set(MechanicalCrafterTopology.PHASE_INSERTING);
        assertFalse(delegate.isProcessingFinished(level, termBe));

        // 模拟 Create 合成完成时清空了 crafter 槽位并回到 IDLE
        termBe.getInventory().setStackInSlot(0, ItemStack.EMPTY);
        termPhase.set(MechanicalCrafterTopology.PHASE_IDLE);
        assertTrue(delegate.isProcessingFinished(level, termBe));

        List<ItemStack> outputs = delegate.collectPhysicalOutputs(null);
        // 严格只拿走预算内的 1 蛋糕 + 1 空桶
        assertEquals(2, outputs.size());
        assertEquals(Items.CAKE, outputs.get(0).getItem());
        assertEquals(1, outputs.get(0).getCount());
        assertEquals(Items.BUCKET, outputs.get(1).getItem());
        assertEquals(1, outputs.get(1).getCount());

        // 外部玩家的 64 颗钻石与超预算的 5 个蛋糕原封不动留在箱子中！
        assertEquals(Items.DIAMOND, chestInv.getStackInSlot(0).getItem());
        assertEquals(64, chestInv.getStackInSlot(0).getCount());
        assertEquals(Items.CAKE, chestInv.getStackInSlot(3).getItem());
        assertEquals(5, chestInv.getStackInSlot(3).getCount());
    }

    // -------------------------------------------------------------------------
    // 8. Wave 2 P1-4: 开放空气无通配捕获、含剩余物拒绝开放空气、关闭捕获区绝不丢物
    // -------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(ints = {2, 4, 9})
    void openAirCollectsWholeStackInFrontEvenWhenCrafterSkipsInserting(int count) {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
        BlockPos pos = new BlockPos(13, -60, -37);
        var phase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        var countdown = new AtomicInteger();
        var terminal = mockCrafter(pos, Direction.WEST, Direction.SOUTH, phase, countdown);
        when(terminal.getSpeed()).thenReturn(256.0f);
        when(level.getBlockEntity(pos)).thenReturn(terminal);
        doAnswer(call -> {
            terminal.getInventory().setStackInSlot(0, ItemStack.EMPTY);
            phase.set(MechanicalCrafterTopology.PHASE_CRAFTING);
            countdown.set(2000);
            return null;
        }).when(terminal).checkCompletedRecipe(true);
        var recipe = testMechanicalRecipe(ResourceLocation.parse("create:mechanical_crafting/open_air"),
                1, 1, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)),
                new ItemStack(Items.IRON_NUGGET, count), true);
        var delegate = new MechanicalCrafterBatchDelegate();
        delegate.initForTest(level, pos, recipe, MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(recipe));
        assertTrue(delegate.bindMachine(level, terminal));
        assertEquals(PreparationState.READY, delegate.validateMachinePreconditions(null).state());
        var input = new ItemStack(Items.IRON_INGOT);
        delegate.addRemainingForTest(input);
        assertTrue(delegate.placeInputs(List.of(input)));
        delegate.markStartedForTest();
        int before = CraftOutputInterceptor.activeZoneCount();
        try {
            // 上次观测后可在几刻内完成出料，直接从 CRAFTING 进入 IDLE。
            countdown.set(750);
            assertFalse(delegate.isProcessingFinished(level, terminal));
            assertEquals(before + 1, CraftOutputInterceptor.activeZoneCount());
            var entity = mock(ItemEntity.class, withSettings().extraInterfaces(ItemEntityAccessor.class));
            when(entity.getItem()).thenReturn(new ItemStack(Items.IRON_NUGGET, count));
            when(entity.position()).thenReturn(Vec3.atCenterOf(pos.south()));
            var unrelated = new EntityJoinLevelEvent(entity, level);
            CraftOutputInterceptor.onEntityJoin(unrelated);
            assertFalse(unrelated.isCanceled(), "不要拦截箭头指向格的外来掉落物");
            when(entity.position()).thenReturn(new Vec3(12.75, -59.5, -36.5));
            var output = new EntityJoinLevelEvent(entity, level);
            CraftOutputInterceptor.onEntityJoin(output);
            assertTrue(output.isCanceled());
            phase.set(MechanicalCrafterTopology.PHASE_IDLE);
            countdown.set(0);
            assertTrue(delegate.isProcessingFinished(level, terminal));
            assertEquals(before, CraftOutputInterceptor.activeZoneCount());
            var collection = new OperationLifecycle(delegate).collect(null, 1, List::of);
            assertNotNull(collection.settlement());
            assertTrue(collection.settlement().complete());
            assertEquals(1, collection.stacks().size());
            assertEquals(count, collection.stacks().get(0).getCount());
            assertTrue(delegate.collectPhysicalOutputs(null).isEmpty());
        } finally {
            delegate.clearMissingMachineState(null);
        }
    }

    @Test
    void openAirRejectsRemainderRecipesUsesNarrowExactCaptureAndReturnsBufferedItemsOnClose() {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        BlockPos termPos = new BlockPos(10, 64, 10);
        BlockPos airOutPos = new BlockPos(11, 64, 10);
        AtomicReference<String> termPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        AtomicInteger termCountdown = new AtomicInteger(0);
        MechanicalCrafterBlockEntity termBe = mockCrafter(termPos, Direction.SOUTH, Direction.EAST, termPhase, termCountdown);
        doAnswer(inv -> {
            if (Boolean.TRUE.equals(inv.getArgument(0))) {
                termPhase.set(MechanicalCrafterTopology.PHASE_CRAFTING);
                termCountdown.set(2000);
            }
            return null;
        }).when(termBe).checkCompletedRecipe(true);

        when(level.getBlockEntity(termPos)).thenReturn(termBe);
        when(level.getBlockEntity(airOutPos)).thenReturn(null);

        // Case A: 含牛奶桶剩余物的配方指向开放空气 -> 必须 FATAL 拒绝（不能用单一精确输出捕获多类掉落）
        MechanicalCraftingRecipe milkOpenAir = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/open_air_milk"),
                1, 1, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.MILK_BUCKET)),
                new ItemStack(Items.CAKE, 1), true);
        MechanicalCrafterBatchDelegate milkDelegate = new MechanicalCrafterBatchDelegate();
        milkDelegate.initForTest(level, termPos, milkOpenAir,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(milkOpenAir));
        assertTrue(milkDelegate.bindMachine(level, termBe));
        assertFalse(milkDelegate.canCollectResultWithoutWorldCapture());
        assertEquals(PreparationState.FATAL, milkDelegate.validateMachinePreconditions(null).state());

        // Case B: 无剩余物单产物指向开放空气 -> 延迟到 CRAFTING 尾声才以精确 expectedOutput + 窄盒 arm，
        // 且提前取消/关闭捕获句柄时必须经 CreatePhysicalRecovery 归还已捕获物品，绝不丢弃！
        MechanicalCraftingRecipe singleOpenAir = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/open_air_exact"),
                1, 1, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)),
                new ItemStack(Items.GOLD_INGOT, 1), true);
        AtomicBoolean handleClosed = new AtomicBoolean(false);
        MechanicalCrafterOutputCollector.WorldCaptureHandle fakeHandle = () ->
                handleClosed.compareAndSet(false, true)
                        ? List.of(new ItemStack(Items.GOLD_INGOT, 1))
                        : List.of();
        AtomicReference<ItemStack> armedExpected = new AtomicReference<>(ItemStack.EMPTY);
        AtomicReference<AABB> armedBox = new AtomicReference<>();

        MechanicalCrafterBatchDelegate exactDelegate = new MechanicalCrafterBatchDelegate(
                null,
                (dim, box, expected, allowOverlap) -> {
                    armedBox.set(box);
                    armedExpected.set(expected.copy());
                    assertFalse(allowOverlap);
                    return fakeHandle;
                });
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        List<ItemStack> returnedToStorage = new ArrayList<>();
        when(endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack st = inv.getArgument(0);
            returnedToStorage.add(st.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, st, ItemStack.EMPTY);
        });
        exactDelegate.setStorageEndpoint(endpoint);
        exactDelegate.initForTest(level, termPos, singleOpenAir,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(singleOpenAir));
        assertTrue(exactDelegate.bindMachine(level, termBe));
        assertEquals(PreparationState.READY, exactDelegate.validateMachinePreconditions(null).state());

        exactDelegate.addRemainingForTest(new ItemStack(Items.IRON_INGOT));
        assertTrue(exactDelegate.placeInputs(List.of(new ItemStack(Items.IRON_INGOT))));
        exactDelegate.markStartedForTest();

        // 刚进入 CRAFTING (countdown=2000) 时不得提前 arm 捕获区！
        assertFalse(exactDelegate.outputCollectorForTest().isWorldCaptureArmed());

        // 仅在尾声监听终端正面，使用真实产物过滤。
        termCountdown.set(40);
        assertFalse(exactDelegate.isProcessingFinished(level, termBe));
        assertTrue(exactDelegate.outputCollectorForTest().isWorldCaptureArmed());
        assertFalse(armedExpected.get().isEmpty(), "严禁使用 ItemStack.EMPTY 通配捕获");
        assertEquals(Items.GOLD_INGOT, armedExpected.get().getItem());
        assertEquals(1, armedExpected.get().getCount());
        assertNotNull(armedBox.get());
        assertTrue(armedBox.get().contains(10.5, 64.5, 11.25));
        assertFalse(armedBox.get().contains(Vec3.atCenterOf(airOutPos)));

        // 模拟区块/实体丢失清理（player == null）：closeAndReturnWorldCapture 绝不丢弃缓冲中的金锭！
        exactDelegate.clearMissingMachineState(null);
        assertEquals(1, returnedToStorage.size());
        assertEquals(Items.GOLD_INGOT, returnedToStorage.get(0).getItem());
        assertFalse(exactDelegate.outputCollectorForTest().isWorldCaptureArmed());
    }

    // -------------------------------------------------------------------------
    // 9. Wave 2 P1-5: 动力合成器全阵列 + 出口容器领地权限拒绝与跨区块多票据不覆盖
    // -------------------------------------------------------------------------

    @Test
    void crafterArrayChecksProtectionOnEveryCellAndOutputAndRetainsMultiChunkTickets() {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
        when(level.hasChunkAt(any(BlockPos.class))).thenReturn(true);

        // 跨越两个相邻区块：(15, 64, 0) 在 chunk (0,0)，(16, 64, 0) 在 chunk (1,0)，出口箱 (17, 64, 0) 在 chunk (1,0)
        BlockPos leftPos = new BlockPos(15, 64, 0);
        BlockPos termPos = new BlockPos(16, 64, 0);
        BlockPos chestPos = new BlockPos(17, 64, 0);

        AtomicReference<String> leftPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        AtomicReference<String> termPhase = new AtomicReference<>(MechanicalCrafterTopology.PHASE_IDLE);
        MechanicalCrafterBlockEntity leftBe = mockCrafter(leftPos, Direction.SOUTH, Direction.EAST, leftPhase, new AtomicInteger(0));
        MechanicalCrafterBlockEntity termBe = mockCrafter(termPos, Direction.SOUTH, Direction.EAST, termPhase, new AtomicInteger(0));
        BlockEntity chestBe = mock(BlockEntity.class);
        ItemStackHandler emptyChest = new ItemStackHandler(9);
        when(chestBe.isRemoved()).thenReturn(false);
        when(chestBe.getCapability(eq(ForgeCapabilities.ITEM_HANDLER), any()))
                .thenAnswer(inv -> LazyOptional.of(() -> emptyChest));

        when(level.getBlockEntity(leftPos)).thenReturn(leftBe);
        when(level.getBlockEntity(termPos)).thenReturn(termBe);
        when(level.getBlockEntity(chestPos)).thenReturn(chestBe);

        MechanicalCraftingRecipe twoCellRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/cross_chunk_perm"),
                2, 1,
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.GOLD_INGOT)),
                new ItemStack(Items.COMPASS, 1), true);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(twoCellRecipe)).when(manager).byKey(twoCellRecipe.getId());
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mock(ServerPlayer.class);
        MinecraftServer server = mock(MinecraftServer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.hasDisconnected()).thenReturn(false);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(server.getLevel(Level.OVERWORLD)).thenReturn(level);

        // 模拟出口箱位于他人领地（禁止访问 chestPos），其他格子允许
        AtomicBoolean allowChest = new AtomicBoolean(false);
        CreateMultiMachineLifecycle.InteractionPolicy policy =
                (p, l, target) -> !target.equals(chestPos) || allowChest.get();

        MechanicalCrafterBatchDelegate delegate = new MechanicalCrafterBatchDelegate(policy);
        delegate.setStorageEndpoint(mock(CraftStorageEndpoint.class));
        delegate.initForTest(level, termPos, twoCellRecipe,
                MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(twoCellRecipe));
        assertTrue(delegate.bindMachine(level, termBe));

        // 出口箱无权限 -> FATAL 拒绝！
        assertEquals(PreparationState.FATAL, delegate.validateMachinePreconditions(player).state());

        // 放行出口箱权限 -> READY，且 additionalChunkPositions 涵盖全部 2 个区块并能同时保活互不覆盖
        allowChest.set(true);
        assertEquals(PreparationState.READY, delegate.validateMachinePreconditions(player).state());
        List<BlockPos> chunkPositions = delegate.additionalChunkPositions(level, termPos);
        assertTrue(chunkPositions.containsAll(List.of(leftPos, termPos, chestPos)));

        try (MockedStatic<ForcedChunkTicketManager> tickets = mockStatic(ForcedChunkTicketManager.class)) {
            tickets.when(() -> ForcedChunkTicketManager.retain(any(), any())).thenReturn(true);
            tickets.when(() -> ForcedChunkTicketManager.release(any(), any())).thenReturn(true);
            assertTrue(delegate.lifecycleForTest().retainChunks(level, chunkPositions));
            assertEquals(2, delegate.lifecycleForTest().retainedChunkCount(), "跨区块阵列必须同时持有 2 个不同区块票据且互不覆盖");
            assertTrue(delegate.lifecycleForTest().isChunkRetained(level, leftPos));
            assertTrue(delegate.lifecycleForTest().isChunkRetained(level, termPos));

            delegate.cleanup(player);
            assertEquals(0, delegate.lifecycleForTest().retainedChunkCount(), "清理后全部区块票据必须归零");
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static IBatchDelegate.PreparationState IBatchDelegateReady() {
        return IBatchDelegate.PreparationState.READY;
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

        BlockState state = mock(BlockState.class);
        when(state.hasProperty(HorizontalKineticBlock.HORIZONTAL_FACING))
                .thenReturn(true);
        when(state.getValue(HorizontalKineticBlock.HORIZONTAL_FACING))
                .thenReturn(front);
        when(state.hasProperty(MechanicalCrafterBlock.POINTING))
                .thenReturn(true);
        when(state.getValue(MechanicalCrafterBlock.POINTING))
                .thenReturn(pointingForTargetDirection(front, targetDir));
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

    /**
     * Exact inverse of Create's {@code MechanicalCrafterBlock.getTargetDirection(state)}
     * (and verified against {@code pointingFromFacing(clickedFace, front)} for all 4 facings).
     */
    private static Pointing pointingForTargetDirection(Direction front, Direction targetDir) {
        if (targetDir == Direction.UP) return Pointing.UP;
        if (targetDir == Direction.DOWN) return Pointing.DOWN;
        if (targetDir == front.getCounterClockWise()) return Pointing.RIGHT;
        if (targetDir == front.getClockWise()) return Pointing.LEFT;
        throw new IllegalArgumentException("targetDir " + targetDir + " is not planar for front " + front);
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
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void returnsBufferedOutputsExactlyOnceWhenCrafterDisappearsOrUnloads(boolean unloaded) {
        var fixture = startCakeCraft();
        fixture.phase().set(MechanicalCrafterTopology.PHASE_INSERTING);
        fixture.depot().setStackInSlot(0, new ItemStack(Items.CAKE));
        assertFalse(fixture.delegate().isProcessingFinished(fixture.level(), fixture.terminal()));
        assertTrue(fixture.depot().getStackInSlot(0).isEmpty());
        BlockPos terminalPos = fixture.terminal().getBlockPos();
        if (unloaded) {
            when(fixture.level().hasChunkAt(terminalPos)).thenReturn(false);
        } else {
            when(fixture.level().getBlockEntity(terminalPos)).thenReturn(null);
        }
        ServerPlayer owner = mock(ServerPlayer.class);
        when(owner.serverLevel()).thenReturn(fixture.level());
        when(owner.hasDisconnected()).thenReturn(true);
        fixture.delegate().recover(owner, "cancel");
        fixture.delegate().recover(owner, "repeat");
        assertEquals(1, fixture.returned().size(), "已取出的成品只能退回一次");
        assertTrue(fixture.returned().get(0).is(Items.CAKE));
    }

    @Test
    void cancelDuringCraftingLeavesIdenticalExternalOutputInDepot() {
        var fixture = startCakeCraft();
        assertEquals(MechanicalCrafterTopology.PHASE_CRAFTING, fixture.phase().get());
        fixture.depot().setStackInSlot(0, new ItemStack(Items.CAKE));
        assertFalse(fixture.delegate().isProcessingFinished(fixture.level(), fixture.terminal()));
        ServerPlayer owner = mock(ServerPlayer.class);
        when(owner.serverLevel()).thenReturn(fixture.level());
        fixture.delegate().recover(owner, "cancel");
        assertTrue(fixture.returned().isEmpty());
        assertEquals(1, fixture.depot().getStackInSlot(0).getCount(), "外部放入的同款蛋糕应留在置物台");
    }

    private record CakeCraft(MechanicalCrafterBatchDelegate delegate, ServerLevel level,
                             MechanicalCrafterBlockEntity terminal, AtomicReference<String> phase,
                             AtomicReference<String> leftPhase, AtomicInteger countdown,
                             ItemStackHandler depot, List<ItemStack> returned) {}

    private CakeCraft startCakeCraft() {
        // 2x1 array (left -> right) running a 1x1 recipe with 1 uncovered empty slot + bucket remainder!
        NonNullList<Ingredient> grid = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.MILK_BUCKET));
        MechanicalCraftingRecipe bucketRecipe = testMechanicalRecipe(
                new ResourceLocation("create", "mechanical_crafting/milk_test"),
                1, 1, grid, new ItemStack(Items.CAKE, 1), true);

        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);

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

        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        List<ItemStack> returnedToStorage = new ArrayList<>();
        when(endpoint.insert(any(ItemStack.class), eq(false))).thenAnswer(inv -> {
            ItemStack st = inv.getArgument(0);
            returnedToStorage.add(st.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, st, ItemStack.EMPTY);
        });
        delegate.setStorageEndpoint(endpoint);
        return new CakeCraft(delegate, level, termBe, termPhase, leftPhase, termCountdown, depotInv, returnedToStorage);
    }
}
