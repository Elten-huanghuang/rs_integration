package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.kinetics.crafter.RecipeGridHandler;
import net.createmod.catnip.math.Pointing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.crafting.IShapedRecipe;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure topology analysis, cycle detection, terminal root normalization, 2D grid projection,
 * and layout fitting for Create 6.0.8 Mechanical Crafter arrays.
 *
 * <p>Coordinate mapping matches Create's {@code GroupedItems.mergeOnto} and
 * {@code MechanicalCraftingInventory}: looking at the front face ({@code HORIZONTAL_FACING}),
 * {@code +col} goes along {@code front.getCounterClockWise()} and {@code +row} goes
 * {@code Direction.DOWN} (highest world Y is {@code row = 0}).</p>
 */
public final class MechanicalCrafterTopology {
    public static final int MAX_CRAFTING_SIZE = 9;
    public static final String PHASE_IDLE = "IDLE";
    public static final String PHASE_ACCEPTING = "ACCEPTING";
    public static final String PHASE_ASSEMBLING = "ASSEMBLING";
    public static final String PHASE_EXPORTING = "EXPORTING";
    public static final String PHASE_WAITING = "WAITING";
    public static final String PHASE_CRAFTING = "CRAFTING";
    public static final String PHASE_INSERTING = "INSERTING";

    private static final String NBT_PHASE = "Phase";
    private static final String NBT_COUNTDOWN = "CountDown";

    private MechanicalCrafterTopology() {}

    public enum TopologyError {
        EMPTY_CHAIN,
        CYCLE_DETECTED,
        NO_TERMINAL,
        MULTIPLE_TERMINALS,
        CHUNK_UNLOADED,
        INVALID_FACING
    }

    public record GridCoord(int col, int row) {}

    public record CrafterNode(
            BlockPos pos,
            @Nullable BlockPos targetPos,
            Direction front,
            boolean covered,
            boolean hasItem,
            @Nullable MechanicalCrafterBlockEntity blockEntity) {
        public CrafterNode {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(front, "front");
            pos = pos.immutable();
            targetPos = targetPos == null ? null : targetPos.immutable();
        }
    }

    public record Cell(
            BlockPos pos,
            int col,
            int row,
            boolean covered,
            boolean hasItem,
            @Nullable MechanicalCrafterBlockEntity blockEntity) {
        public Cell {
            Objects.requireNonNull(pos, "pos");
            pos = pos.immutable();
        }
    }

    public record GridLayout(
            BlockPos terminalPos,
            Direction front,
            int width,
            int height,
            List<Cell> cells,
            Map<GridCoord, Cell> byCoord) {
        public GridLayout {
            Objects.requireNonNull(terminalPos, "terminalPos");
            Objects.requireNonNull(front, "front");
            terminalPos = terminalPos.immutable();
            cells = List.copyOf(cells);
            byCoord = Map.copyOf(byCoord);
        }

        @Nullable
        public Cell cellAt(int col, int row) {
            return byCoord.get(new GridCoord(col, row));
        }

        public List<BlockPos> allPositions() {
            List<BlockPos> out = new ArrayList<>(cells.size());
            for (Cell cell : cells) out.add(cell.pos());
            return List.copyOf(out);
        }
    }

    public record TopologyResult(@Nullable GridLayout layout, @Nullable TopologyError error) {
        public boolean valid() {
            return layout != null && error == null;
        }

        public static TopologyResult ok(GridLayout layout) {
            return new TopologyResult(Objects.requireNonNull(layout, "layout"), null);
        }

        public static TopologyResult fail(TopologyError error) {
            return new TopologyResult(null, Objects.requireNonNull(error, "error"));
        }
    }

    public record PlacementSlot(
            BlockPos pos,
            int col,
            int row,
            int ingredientIndex,
            IngredientSpec spec,
            @Nullable MechanicalCrafterBlockEntity blockEntity) {
        public PlacementSlot {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(spec, "spec");
            pos = pos.immutable();
        }
    }

    public record PlacementPlan(
            List<PlacementSlot> slots,
            boolean mirrored,
            int offsetCol,
            int offsetRow) {
        public PlacementPlan {
            slots = List.copyOf(slots);
        }
    }

    public record CrafterState(String phase, int countDown) {}

    // -------------------------------------------------------------------------
    // Zero-NBT & NBT state readers (no reflection, server-safe)
    // -------------------------------------------------------------------------

    /**
     * Zero-NBT slot-cover check using Create's public {@code craftingItemPresent()} and
     * {@code craftingItemOrCoverPresent()} methods.
     */
    public static boolean isCovered(@Nullable MechanicalCrafterBlockEntity crafter) {
        return crafter != null && !crafter.craftingItemPresent() && crafter.craftingItemOrCoverPresent();
    }

    public static CrafterState readState(@Nullable MechanicalCrafterBlockEntity crafter) {
        if (crafter == null) return new CrafterState(PHASE_IDLE, 0);
        CompoundTag tag = new CompoundTag();
        crafter.write(tag, false);
        String phase = tag.getString(NBT_PHASE);
        if (phase.isEmpty()) phase = PHASE_IDLE;
        return new CrafterState(phase, tag.getInt(NBT_COUNTDOWN));
    }

    public static String readPhase(@Nullable MechanicalCrafterBlockEntity crafter) {
        return readState(crafter).phase();
    }

    // -------------------------------------------------------------------------
    // Root resolution & binding validation hooks
    // -------------------------------------------------------------------------

    /**
     * Resolves any clicked crafter in a cycle-free array to the unique terminal crafter's
     * {@link BlockPos}. Returns {@code null} when the chain has a cycle, unloaded chunks,
     * or no unique terminal so {@link #validateBinding} can reject the invalid array.
     */
    @Nullable
    public static BlockPos resolveRootPos(@Nullable Level level, @Nullable BlockPos clickedPos) {
        if (!CreateKineticSupport.isPosLoaded(level, clickedPos)) return null;
        BlockEntity be = level.getBlockEntity(clickedPos);
        if (!(be instanceof MechanicalCrafterBlockEntity anchor)) return null;
        TopologyResult result = analyzeChain(level, anchor);
        return result.valid() ? result.layout().terminalPos() : null;
    }

    /**
     * Binding validator registered on {@code BindingEventHandler} for
     * {@code create_mechanical_crafter}. Rejects cycles and malformed arrays with localized errors.
     */
    @Nullable
    public static Component validateBinding(@Nullable Level level, @Nullable BlockPos rootPos) {
        if (!CreateKineticSupport.isPosLoaded(level, rootPos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        BlockEntity be = level.getBlockEntity(rootPos);
        if (!(be instanceof MechanicalCrafterBlockEntity anchor)) {
            return Component.translatable("rsi.create.error.crafter_structure");
        }
        TopologyResult result = analyzeChain(level, anchor);
        if (result.valid()) return null;
        return errorComponent(result.error());
    }

    public static Component errorComponent(@Nullable TopologyError error) {
        if (error == TopologyError.CYCLE_DETECTED) {
            return Component.translatable("rsi.create.error.crafter_cycle");
        }
        if (error == TopologyError.CHUNK_UNLOADED) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        if (error == TopologyError.MULTIPLE_TERMINALS || error == TopologyError.NO_TERMINAL) {
            return Component.translatable("rsi.create.error.crafter_terminal_invalid");
        }
        return Component.translatable("rsi.create.error.crafter_structure");
    }

    // -------------------------------------------------------------------------
    // World chain discovery (strictly chunk-safe, no forced chunk loads)
    // -------------------------------------------------------------------------

    public static TopologyResult analyzeChain(
            @Nullable Level level, @Nullable MechanicalCrafterBlockEntity anchor) {
        if (level == null || anchor == null || anchor.isRemoved()) {
            return TopologyResult.fail(TopologyError.EMPTY_CHAIN);
        }
        BlockPos startPos = anchor.getBlockPos().immutable();
        if (!CreateKineticSupport.isPosLoaded(level, startPos)) {
            return TopologyResult.fail(TopologyError.CHUNK_UNLOADED);
        }
        BlockState startState = anchor.getBlockState();
        if (!startState.hasProperty(HorizontalKineticBlock.HORIZONTAL_FACING)) {
            return TopologyResult.fail(TopologyError.INVALID_FACING);
        }
        Direction front = startState.getValue(HorizontalKineticBlock.HORIZONTAL_FACING);
        if (front.getAxis().isVertical()) {
            return TopologyResult.fail(TopologyError.INVALID_FACING);
        }

        // BFS over the connected component of same-front crafters linked by POINTING edges
        // without ever force-loading unloaded neighbor chunks.
        Map<BlockPos, CrafterNode> nodes = new LinkedHashMap<>();
        Deque<MechanicalCrafterBlockEntity> queue = new ArrayDeque<>();
        Set<BlockPos> discovered = new HashSet<>();
        queue.add(anchor);
        discovered.add(startPos);

        Direction rightDir = front.getCounterClockWise();
        Direction[] planarDirs = {Direction.UP, Direction.DOWN, rightDir, rightDir.getOpposite()};

        while (!queue.isEmpty()) {
            MechanicalCrafterBlockEntity current = queue.poll();
            BlockPos pos = current.getBlockPos().immutable();
            Direction targetDir = targetDirectionOf(current.getBlockState());
            BlockPos targetPos = pos.relative(targetDir);

            BlockPos linkedTarget = null;
            if (CreateKineticSupport.isPosLoaded(level, targetPos)) {
                MechanicalCrafterBlockEntity targetBe = CreateKineticSupport.loadedBlockEntity(
                        level, targetPos, MechanicalCrafterBlockEntity.class);
                if (targetBe != null && !targetBe.isRemoved() && sameFront(targetBe, front)) {
                    linkedTarget = targetPos.immutable();
                    if (discovered.add(linkedTarget)) {
                        queue.add(targetBe);
                    }
                }
            } else {
                return TopologyResult.fail(TopologyError.CHUNK_UNLOADED);
            }

            nodes.put(pos, new CrafterNode(
                    pos,
                    linkedTarget,
                    front,
                    isCovered(current),
                    current.craftingItemPresent(),
                    current));

            // Discover all preceding crafters in the same plane pointing into `pos`.
            for (Direction dir : planarDirs) {
                BlockPos neighborPos = pos.relative(dir);
                if (!CreateKineticSupport.isPosLoaded(level, neighborPos)) {
                    return TopologyResult.fail(TopologyError.CHUNK_UNLOADED);
                }
                MechanicalCrafterBlockEntity neighborBe = CreateKineticSupport.loadedBlockEntity(
                        level, neighborPos, MechanicalCrafterBlockEntity.class);
                if (neighborBe == null || neighborBe.isRemoved() || !sameFront(neighborBe, front)) {
                    continue;
                }
                Direction neighborTargetDir = targetDirectionOf(neighborBe.getBlockState());
                if (neighborPos.relative(neighborTargetDir).equals(pos)
                        && discovered.add(neighborPos.immutable())) {
                    queue.add(neighborBe);
                }
            }
        }

        // Cross-check with Create's own RecipeGridHandler when possible (detects any subtle cycle).
        try {
            List<MechanicalCrafterBlockEntity> nativeChain = RecipeGridHandler.getAllCraftersOfChain(anchor);
            if (nativeChain == null) {
                return TopologyResult.fail(TopologyError.CYCLE_DETECTED);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless tests may use lightweight mocked BlockEntities; graph analysis below is authoritative.
        }

        return analyzeGraph(nodes, startPos, front);
    }

    /**
     * Exact server-safe equivalent of {@code MechanicalCrafterBlock.getTargetDirection(BlockState)}
     * using {@code HORIZONTAL_FACING} and {@code POINTING} directly so headless unit tests never
     * trigger {@code AllBlocks.<clinit>} and dedicated servers never reference {@code VecHelper}.
     */
    public static Direction targetDirectionOf(@Nullable BlockState state) {
        if (state == null
                || !state.hasProperty(HorizontalKineticBlock.HORIZONTAL_FACING)
                || !state.hasProperty(MechanicalCrafterBlock.POINTING)) {
            return Direction.UP;
        }
        Direction facing = state.getValue(HorizontalKineticBlock.HORIZONTAL_FACING);
        Pointing pointing = state.getValue(MechanicalCrafterBlock.POINTING);
        if (facing == null || pointing == null || facing.getAxis().isVertical()) {
            return Direction.UP;
        }
        return switch (pointing) {
            case UP -> Direction.UP;
            case DOWN -> Direction.DOWN;
            case RIGHT -> facing.getCounterClockWise();
            case LEFT -> facing.getClockWise();
        };
    }

    private static boolean sameFront(MechanicalCrafterBlockEntity be, Direction front) {
        BlockState state = be.getBlockState();
        return state != null
                && state.hasProperty(HorizontalKineticBlock.HORIZONTAL_FACING)
                && state.getValue(HorizontalKineticBlock.HORIZONTAL_FACING) == front;
    }

    // -------------------------------------------------------------------------
    // Pure graph cycle detection, unique terminal validation & 2D projection
    // -------------------------------------------------------------------------

    /**
     * Pure deterministic analyzer operating on an explicit crafter graph.
     * Validates: non-empty, same {@code front} facing, zero cycles, unique terminal crafter,
     * and computes exact {@code (col, row)} coordinates matching Create's {@code MechanicalCraftingInventory}.
     */
    public static TopologyResult analyzeGraph(
            Map<BlockPos, CrafterNode> nodes, BlockPos startPos, Direction front) {
        if (nodes == null || nodes.isEmpty() || startPos == null || !nodes.containsKey(startPos)) {
            return TopologyResult.fail(TopologyError.EMPTY_CHAIN);
        }
        if (front == null || front.getAxis().isVertical()) {
            return TopologyResult.fail(TopologyError.INVALID_FACING);
        }

        // Restrict to the undirected connected component of startPos with matching front facing.
        Map<BlockPos, List<BlockPos>> predecessors = new HashMap<>();
        for (CrafterNode node : nodes.values()) {
            if (node.front() != front) continue;
            if (node.targetPos() != null) {
                CrafterNode target = nodes.get(node.targetPos());
                if (target != null && target.front() == front) {
                    predecessors.computeIfAbsent(node.targetPos(), k -> new ArrayList<>()).add(node.pos());
                }
            }
        }

        Set<BlockPos> component = new HashSet<>();
        Deque<BlockPos> bfs = new ArrayDeque<>();
        component.add(startPos.immutable());
        bfs.add(startPos.immutable());
        while (!bfs.isEmpty()) {
            BlockPos current = bfs.poll();
            CrafterNode node = nodes.get(current);
            if (node == null || node.front() != front) continue;
            if (node.targetPos() != null) {
                CrafterNode target = nodes.get(node.targetPos());
                if (target != null && target.front() == front && component.add(target.pos())) {
                    bfs.add(target.pos());
                }
            }
            for (BlockPos pred : predecessors.getOrDefault(current, List.of())) {
                if (component.add(pred)) {
                    bfs.add(pred);
                }
            }
        }
        if (component.isEmpty()) {
            return TopologyResult.fail(TopologyError.EMPTY_CHAIN);
        }

        // Cycle detection (3-color DFS over directed target edges) + terminal collection.
        // state: 0 = unvisited, 1 = visiting (on stack), 2 = done
        Map<BlockPos, Integer> color = new HashMap<>(component.size());
        List<BlockPos> terminals = new ArrayList<>();
        for (BlockPos pos : component) {
            CrafterNode node = nodes.get(pos);
            BlockPos target = node.targetPos();
            if (target == null || !component.contains(target)) {
                terminals.add(pos);
            }
            if (color.getOrDefault(pos, 0) != 0) continue;
            BlockPos cursor = pos;
            List<BlockPos> trail = new ArrayList<>();
            while (cursor != null && component.contains(cursor)) {
                int c = color.getOrDefault(cursor, 0);
                if (c == 1) {
                    return TopologyResult.fail(TopologyError.CYCLE_DETECTED);
                }
                if (c == 2) break;
                color.put(cursor, 1);
                trail.add(cursor);
                CrafterNode cn = nodes.get(cursor);
                cursor = cn == null ? null : cn.targetPos();
            }
            for (BlockPos visited : trail) {
                color.put(visited, 2);
            }
        }

        if (terminals.isEmpty()) {
            return TopologyResult.fail(TopologyError.NO_TERMINAL);
        }
        if (terminals.size() > 1) {
            return TopologyResult.fail(TopologyError.MULTIPLE_TERMINALS);
        }

        // Project 3D coordinates onto the crafter front plane:
        // +col = front.getCounterClockWise(), +row = Direction.DOWN (Y flipped).
        Direction rightDir = front.getCounterClockWise();
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        Map<BlockPos, int[]> projected = new HashMap<>(component.size());
        for (BlockPos pos : component) {
            int gx = projectColAxis(pos, rightDir);
            int gy = pos.getY();
            projected.put(pos, new int[]{gx, gy});
            minX = Math.min(minX, gx);
            maxX = Math.max(maxX, gx);
            minY = Math.min(minY, gy);
            maxY = Math.max(maxY, gy);
        }

        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        List<Cell> cells = new ArrayList<>(component.size());
        Map<GridCoord, Cell> byCoord = new LinkedHashMap<>(component.size());

        for (BlockPos pos : component) {
            CrafterNode node = nodes.get(pos);
            int[] xy = projected.get(pos);
            int col = xy[0] - minX;
            int row = maxY - xy[1];
            Cell cell = new Cell(pos, col, row, node.covered(), node.hasItem(), node.blockEntity());
            cells.add(cell);
            byCoord.put(new GridCoord(col, row), cell);
        }
        cells.sort(Comparator.comparingInt(Cell::row).thenComparingInt(Cell::col));

        return TopologyResult.ok(new GridLayout(
                terminals.get(0), front, width, height, cells, byCoord));
    }

    public static int projectColAxis(BlockPos pos, Direction rightDir) {
        return pos.getX() * rightDir.getStepX() + pos.getZ() * rightDir.getStepZ();
    }

    // -------------------------------------------------------------------------
    // Recipe layout fitting (shaped >3x3 up to 9x9, mirror/strict, covers, shapeless)
    // -------------------------------------------------------------------------

    /**
     * Computes a valid cell-to-ingredient placement plan for {@code recipe} on {@code layout}.
     *
     * <p>For {@link IShapedRecipe} (including {@link MechanicalCraftingRecipe} up to 9×9),
     * enforces exact shape, rejects slot-cover conflicts on required cells, and allows
     * horizontal mirroring ONLY when {@code !(recipe instanceof MechanicalCraftingRecipe mcr) || mcr.acceptsMirrored()}.
     * For shapeless recipes, assigns non-empty ingredients to distinct uncovered cells.</p>
     */
    public static Optional<PlacementPlan> fitRecipe(
            @Nullable GridLayout layout,
            @Nullable Recipe<?> recipe,
            @Nullable List<IngredientSpec> nonEmptySpecs) {
        if (layout == null || recipe == null || nonEmptySpecs == null || nonEmptySpecs.isEmpty()) {
            return Optional.empty();
        }
        if (recipe instanceof IShapedRecipe<?> shaped) {
            boolean allowMirrored = !(recipe instanceof MechanicalCraftingRecipe mcr) || mcr.acceptsMirrored();
            return fitShapedLayout(
                    layout,
                    shaped.getRecipeWidth(),
                    shaped.getRecipeHeight(),
                    recipe.getIngredients(),
                    nonEmptySpecs,
                    allowMirrored);
        }
        return fitShapelessLayout(layout, nonEmptySpecs);
    }

    /**
     * Pure shaped-grid fitting helper, directly testable with arbitrary widths/heights (e.g. 5×5 Crushing Wheel).
     */
    public static Optional<PlacementPlan> fitShapedLayout(
            GridLayout layout,
            int recipeWidth,
            int recipeHeight,
            List<Ingredient> rawGridIngredients,
            List<IngredientSpec> nonEmptySpecs,
            boolean allowMirrored) {
        if (layout == null || recipeWidth <= 0 || recipeHeight <= 0
                || recipeWidth > MAX_CRAFTING_SIZE || recipeHeight > MAX_CRAFTING_SIZE
                || recipeWidth > layout.width() || recipeHeight > layout.height()) {
            return Optional.empty();
        }
        if (rawGridIngredients == null || rawGridIngredients.size() < recipeWidth * recipeHeight) {
            return Optional.empty();
        }

        // Map each non-empty recipe grid slot (r * recipeWidth + c) to its sequential index in nonEmptySpecs.
        List<int[]> requiredCells = new ArrayList<>(nonEmptySpecs.size());
        int specIndex = 0;
        for (int r = 0; r < recipeHeight; r++) {
            for (int c = 0; c < recipeWidth; c++) {
                Ingredient ing = rawGridIngredients.get(r * recipeWidth + c);
                if (ing != null && !ing.isEmpty()) {
                    if (specIndex >= nonEmptySpecs.size()) return Optional.empty();
                    requiredCells.add(new int[]{c, r, specIndex++});
                }
            }
        }
        if (requiredCells.isEmpty() || specIndex != nonEmptySpecs.size()) {
            return Optional.empty();
        }

        boolean[] mirrorChoices = allowMirrored ? new boolean[]{false, true} : new boolean[]{false};
        for (boolean mirrored : mirrorChoices) {
            for (int oy = 0; oy <= layout.height() - recipeHeight; oy++) {
                for (int ox = 0; ox <= layout.width() - recipeWidth; ox++) {
                    List<PlacementSlot> slots = tryPlaceAt(
                            layout, recipeWidth, ox, oy, mirrored, requiredCells, nonEmptySpecs);
                    if (slots != null) {
                        return Optional.of(new PlacementPlan(slots, mirrored, ox, oy));
                    }
                }
            }
        }
        return Optional.empty();
    }

    @Nullable
    private static List<PlacementSlot> tryPlaceAt(
            GridLayout layout,
            int recipeWidth,
            int ox,
            int oy,
            boolean mirrored,
            List<int[]> requiredCells,
            List<IngredientSpec> nonEmptySpecs) {
        List<PlacementSlot> placed = new ArrayList<>(requiredCells.size());
        for (int[] entry : requiredCells) {
            int recipeCol = entry[0];
            int recipeRow = entry[1];
            int specIdx = entry[2];
            int mappedCol = ox + (mirrored ? (recipeWidth - 1 - recipeCol) : recipeCol);
            int mappedRow = oy + recipeRow;
            Cell cell = layout.cellAt(mappedCol, mappedRow);
            if (cell == null || cell.covered()) {
                return null;
            }
            placed.add(new PlacementSlot(
                    cell.pos(),
                    mappedCol,
                    mappedRow,
                    specIdx,
                    nonEmptySpecs.get(specIdx),
                    cell.blockEntity()));
        }
        return placed;
    }

    private static Optional<PlacementPlan> fitShapelessLayout(
            GridLayout layout, List<IngredientSpec> nonEmptySpecs) {
        List<Cell> uncovered = new ArrayList<>();
        for (Cell cell : layout.cells()) {
            if (!cell.covered()) uncovered.add(cell);
        }
        if (uncovered.size() < nonEmptySpecs.size()) {
            return Optional.empty();
        }
        List<PlacementSlot> slots = new ArrayList<>(nonEmptySpecs.size());
        for (int i = 0; i < nonEmptySpecs.size(); i++) {
            Cell cell = uncovered.get(i);
            slots.add(new PlacementSlot(
                    cell.pos(), cell.col(), cell.row(), i, nonEmptySpecs.get(i), cell.blockEntity()));
        }
        return Optional.of(new PlacementPlan(slots, false, 0, 0));
    }

    /**
     * Checks whether the array contains uncovered empty crafters outside the placed recipe slots
     * (meaning Create will stay in {@code IDLE} after placement until redstone-pulsed via
     * {@code terminal.checkCompletedRecipe(true)}).
     */
    public static boolean hasUncoveredEmptyCells(GridLayout layout, PlacementPlan plan) {
        Set<BlockPos> placedPositions = new HashSet<>(plan.slots().size());
        for (PlacementSlot slot : plan.slots()) {
            placedPositions.add(slot.pos());
        }
        for (Cell cell : layout.cells()) {
            if (!cell.covered() && !placedPositions.contains(cell.pos())) {
                return true;
            }
        }
        return false;
    }
}
