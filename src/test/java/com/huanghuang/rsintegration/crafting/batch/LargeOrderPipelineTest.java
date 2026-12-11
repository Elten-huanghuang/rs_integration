package com.huanghuang.rsintegration.crafting.batch;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.*;
import com.huanghuang.rsintegration.crafting.planning.*;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacketCodec;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.LockHelper;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Timeout(60)
class LargeOrderPipelineTest extends BootstrapTest {
    private static final ResourceLocation RAW_RECIPE = id("bulk_intermediate"), TARGET_RECIPE = id("bulk_target");
    private static final int RAW_PER_OPERATION = 64, INTERMEDIATES_PER_TARGET = 50_000, MACHINE_CAPACITY = 65_536;

    @BeforeAll @SuppressWarnings("unchecked")
    static void initialize() throws Exception {
        RsiTestKit.initModConfigs();
        var cache = (LockHelper<Class<?>, ListenerList>) RsiTestKit.findField(EventListenerHelper.class, "listeners").get(null);
        cache.computeIfAbsent(NetworkEvent.class, ListenerList::new);
        cache.computeIfAbsent(NetworkEvent.GatherLoginPayloadsEvent.class, ListenerList::new);
        var ch = BatchCraftNetworkHandler.CHANNEL;
        ch.registerMessage(NetworkPacketIds.CRAFT_STARTED, CraftStartedPacket.class, CraftStartedPacket::encode, CraftStartedPacket::decode, CraftStartedPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_PROGRESS, CraftProgressPacket.class, CraftProgressPacket::encode, CraftProgressPacket::decode, CraftProgressPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_PROGRESS_DELTA, CraftProgressDeltaPacket.class, CraftProgressDeltaPacket::encode, CraftProgressDeltaPacket::decode, CraftProgressDeltaPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    @BeforeEach @AfterEach void defaults() {
        CommentedConfig cfg = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(cfg); RSIntegrationConfig.SERVER_SPEC.setConfig(cfg);
    }

    @ParameterizedTest @ValueSource(ints = {10_001, 50_000_000, Integer.MAX_VALUE})
    void clientPreservesCountAndServerEnforcesItsConfiguredLimit(int requested) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new GenericCraftPacket(TARGET_RECIPE, true, Map.of(), null, null, requested, false, null).encode(buf);
            assertThrows(IllegalArgumentException.class, () -> GenericCraftPacket.decode(buf));
            buf.readerIndex(0); RSIntegrationConfig.REPEAT_COUNT_MAX.set(requested);
            var dec = GenericCraftPacket.decode(buf); buf.clear(); dec.encode(buf);
            assertEquals(requested, GenericCraftPacketCodec.read(buf).repeatCount());
        } finally { buf.release(); }
    }

    @ParameterizedTest @ValueSource(ints = {1, 20, 1000})
    void admittedRequestRunsToCompletionWithLongMaterialsAndExactFinalDelivery(int repeats) throws Exception {
        try (var f = new Fixture(repeats)) {
            f.start(); f.finish();
            long ops = (long) repeats * INTERMEDIATES_PER_TARGET;
            assertEquals(AsyncCraftChain.State.COMPLETED, f.chain.state(), f.chain.abortReason());
            assertEquals(ops, f.completed.getOrDefault(RAW_RECIPE, 0L));
            assertEquals((long) repeats, f.completed.getOrDefault(TARGET_RECIPE, 0L));
            assertEquals(0L, f.store.amount(Items.IRON_INGOT)); assertEquals(0L, f.store.amount(Items.DIAMOND));
            assertEquals((long) repeats, f.store.amount(Items.EMERALD));
            assertEquals(ops * RAW_PER_OPERATION, f.store.extracted); assertTrue(f.store.extractCalls <= 2);
            int expStarts = (int) ((ops + MACHINE_CAPACITY - 1L) / MACHINE_CAPACITY) + 1;
            assertEquals(expStarts, f.starts); assertEquals((long) repeats, f.chain.outputProgress().completed());
            var settled = Map.copyOf(f.store.stock);
            f.chain.cancel("late cancel", Component.literal("late cancel")); f.chain.tick();
            assertEquals(settled, f.store.stock); assertEquals(expStarts, f.starts);
        }
    }

    @Test void compresses258NinthTierBlocksThroughTheVanillaExecutionGraph() throws Exception {
        int repeats = 258; long reqCopper = 99_954_486_162L, surplus = 17L;
        List<Item> tiers = List.of(Items.COPPER_BLOCK, Items.RAW_COPPER_BLOCK, Items.STONE, Items.DEEPSLATE,
                Items.BRICKS, Items.NETHER_BRICKS, Items.PRISMARINE, Items.PURPUR_BLOCK, Items.QUARTZ_BLOCK, Items.IRON_BLOCK);
        ResourceLocation crafting = ResourceLocation.parse("minecraft:crafting"), target = id("compress_9");
        try (var f = new Fixture(repeats); var mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            f.store.stock.clear(); f.store.stock.put(tiers.get(0), reqCopper + surplus);
            when(f.level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            RecipeManager mgr = f.level.getRecipeManager(); Map<MaterialRef, List<RecipeNode>> recs = new HashMap<>();
            for (int t = 1; t < tiers.size(); t++) {
                Item in = tiers.get(t - 1), out = tiers.get(t); ResourceLocation rid = id("compress_" + t);
                doReturn(Optional.of(new ShapedRecipe(rid, "", CraftingBookCategory.MISC, 3, 3, NonNullList.withSize(9, Ingredient.of(in)), new ItemStack(out)))).when(mgr).byKey(rid);
                if (!rid.equals(target)) recs.put(mat(out), List.of(new RecipeNode(rid, mat(out), 1, List.of(new IngredientRef(List.of(mat(in)), 9)), ModType.GENERIC.id(), crafting)));
            }
            long termDem = 9L * repeats;
            var plan = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(mat(tiers.get(0)), reqCopper + surplus), List.of(new IngredientRef(List.of(mat(tiers.get(8))), termDem)), 64);
            assertTrue(plan.feasible(), plan.toString());
            var inGraph = PurePlanGraphAdapter.toInputGraph(plan, Map.of(new StackKey(tiers.get(0), null), reqCopper + surplus),
                    List.of(new ScaledIngredientSpec(Ingredient.of(tiers.get(8)), termDem, InputConsumption.consumed())));
            ItemStack tgtStack = new ItemStack(tiers.get(9));
            f.graph = TerminalGraphComposer.compose(inGraph, new ResolutionStep(target, ModType.GENERIC, crafting, List.of(), List.of(), false, repeats),
                    List.of(TerminalGraphComposer.TerminalOutput.item(MaterialKey.of(tgtStack), 1, OutputKind.PRIMARY)));
            CraftPlanValidator.validate(f.graph);
            assertTrue(f.graph.nodes().stream().anyMatch(n -> n.executions() == Integer.MAX_VALUE));
            f.chain = new AsyncCraftChain(f.owner, f.server, () -> f.store, f.graph); f.chain.setTargetOutput(tgtStack);
            AsyncCraftManager.getInstance().submit(f.chain); f.finish();
            assertEquals(AsyncCraftChain.State.COMPLETED, f.chain.state(), f.chain.abortReason());
            assertEquals((long) repeats, f.chain.outputProgress().completed()); assertEquals((long) repeats, f.store.amount(tiers.get(9)));
            assertEquals(surplus, f.store.amount(tiers.get(0))); assertEquals(reqCopper, f.store.extracted);
        }
    }

    @Test void monitorReadsFiftyMillionOperationsWithoutExtractingOrChangingSettlement() throws Exception {
        try (var f = new Fixture(1000)) {
            f.start();
            var init = f.chain.monitorMaterialView();
            assertEquals(f.initialRaw, row(init, Items.IRON_INGOT).toExtract()); assertEquals(0, row(init, Items.IRON_INGOT).available());
            f.advanceUntil(() -> f.starts > 0);
            long ext = f.store.extracted; int st = f.starts;
            var view = f.chain.monitorMaterialView(); var iron = row(view, Items.IRON_INGOT);
            assertEquals(f.initialRaw, iron.available() + iron.processing()); assertEquals(0, iron.toExtract());
            assertTrue(iron.processing() > 0); assertEquals(3, view.rows().size());
            for (int i = 0; i < 10; i++) assertEquals(view, f.chain.monitorMaterialView());
            assertEquals(ext, f.store.extracted); assertEquals(st, f.starts);
            f.chain.cancel("monitor cancellation", Component.literal("cancel")); f.finish();
            assertEquals(f.initialRaw, f.store.amount(Items.IRON_INGOT) + f.completed.getOrDefault(RAW_RECIPE, 0L) * RAW_PER_OPERATION);
        }
    }

    @Test void cancellationAfterFirstDeliveryRefundsOnlyUnprocessedLongOrder() throws Exception {
        try (var f = new Fixture(1000)) {
            f.start(); f.advanceUntil(() -> f.completed.getOrDefault(RAW_RECIPE, 0L) > 0L);
            long done = f.completed.get(RAW_RECIPE);
            f.chain.cancel("cancel after delivery", Component.literal("cancel"));
            var first = Map.copyOf(f.store.stock);
            f.chain.cancel("duplicate cancel", Component.literal("cancel")); f.chain.tick();
            assertEquals(AsyncCraftChain.State.ABORTED, f.chain.state()); assertEquals(first, f.store.stock);
            assertEquals(f.initialRaw - done * RAW_PER_OPERATION, f.store.amount(Items.IRON_INGOT));
            assertEquals(done, f.store.amount(Items.DIAMOND)); assertEquals(0L, f.store.amount(Items.EMERALD));
        }
    }

    @Test void failedStartAfterPartialConsumptionDoesNotRefundConsumedInputsOrRetry() throws Exception {
        try (var f = new Fixture(1000)) {
            f.failFirstStart = true; f.start(); f.finish();
            assertEquals(AsyncCraftChain.State.ABORTED, f.chain.state()); assertEquals(1, f.starts);
            assertEquals(f.initialRaw - RAW_PER_OPERATION, f.store.amount(Items.IRON_INGOT)); assertEquals(0L, f.store.amount(Items.DIAMOND));
            var settled = Map.copyOf(f.store.stock); f.chain.cancel("duplicate cancel", Component.literal("cancel"));
            assertEquals(settled, f.store.stock);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void partialMachineInsertionRecoversAcceptedAndRejectedMaterialsExactlyOnce(boolean throwAfterInsert) throws Exception {
        try (var f = new Fixture(1000)) {
            f.rejectPartialInput = true; f.throwOnPartialInput = throwAfterInsert; f.start(); f.finish();
            assertEquals(AsyncCraftChain.State.ABORTED, f.chain.state()); assertEquals(1, f.starts);
            assertEquals(Items.IRON_INGOT.getMaxStackSize(), f.acceptedBeforeFailure);
            assertEquals((long) MACHINE_CAPACITY * RAW_PER_OPERATION - f.acceptedBeforeFailure, f.rejectedBeforeFailure);
            assertEquals(f.initialRaw, f.store.amount(Items.IRON_INGOT)); assertEquals(0L, f.store.amount(Items.DIAMOND)); assertEquals(0L, f.store.amount(Items.EMERALD));
            var settled = Map.copyOf(f.store.stock); f.chain.cancel("duplicate cancel", Component.literal("cancel")); f.chain.tick();
            assertEquals(settled, f.store.stock); assertEquals(1, f.starts);
        }
    }

    @Test void twoChainsOnSameNetworkBothAcquireBeforeMachineAvailability() throws Exception {
        try (var f = new Fixture(1)) {
            f.start(); f.store.stock.put(Items.IRON_INGOT, f.initialRaw * 2);
            var second = new AsyncCraftChain(f.owner, f.server, () -> f.store, f.graph);
            second.setTargetOutput(new ItemStack(Items.EMERALD)); AsyncCraftManager.getInstance().submit(second);
            try {
                f.tick.incrementAndGet(); f.chain.tick(); second.tick();
                assertEquals(0L, f.store.amount(Items.IRON_INGOT)); assertFalse(f.chain.isDone()); assertFalse(second.isDone());
                for (int i = 0; i < 100 && (!f.chain.isDone() || !second.isDone()); i++) { f.tick.incrementAndGet(); f.chain.tick(); second.tick(); }
                assertEquals(AsyncCraftChain.State.COMPLETED, f.chain.state()); assertEquals(AsyncCraftChain.State.COMPLETED, second.state());
                assertEquals(2L, f.store.amount(Items.EMERALD));
            } finally { if (!second.isDone()) second.cancel("cleanup", Component.literal("cleanup")); }
        }
    }

    @Test void competingChainWaitsBeforeStartingAndDoesNotDoubleRefund() throws Exception {
        try (var f = new Fixture(1)) {
            f.start(); var second = new AsyncCraftChain(f.owner, f.server, () -> f.store, f.graph);
            AsyncCraftManager.getInstance().submit(second);
            f.tick.incrementAndGet(); f.chain.tick(); second.tick();
            assertEquals(AsyncCraftChain.State.PENDING, second.state()); assertEquals(0L, f.store.amount(Items.IRON_INGOT));
            second.cancel("cancel waiting task", Component.literal("cancel")); assertEquals(0L, f.store.amount(Items.IRON_INGOT));
            f.finish(); assertEquals(1L, f.store.amount(Items.EMERALD));
        }
    }

    @Test void waitingChainStartsAfterRestockWithoutResubmission() throws Exception {
        try (var f = new Fixture(1)) {
            f.start(); f.store.stock.put(Items.IRON_INGOT, 0L); f.tick.incrementAndGet(); f.chain.tick();
            assertEquals(AsyncCraftChain.State.PENDING, f.chain.state()); assertEquals(0, f.starts);
            f.store.stock.put(Items.IRON_INGOT, f.initialRaw); f.tick.addAndGet(20); f.finish();
            assertEquals(AsyncCraftChain.State.COMPLETED, f.chain.state()); assertEquals(1L, f.store.amount(Items.EMERALD)); assertEquals(0L, f.store.amount(Items.IRON_INGOT));
        }
    }

    @Test void materialWaitTimeoutDoesNotStartMachineOrRefundUnacquiredStock() throws Exception {
        try (var f = new Fixture(1)) {
            f.start(); f.store.stock.put(Items.IRON_INGOT, f.initialRaw - 1); f.tick.incrementAndGet(); f.chain.tick();
            f.tick.addAndGet(600); f.chain.tick();
            assertEquals(AsyncCraftChain.State.ABORTED, f.chain.state()); assertEquals(0, f.starts);
            assertEquals(f.initialRaw - 1, f.store.amount(Items.IRON_INGOT));
        }
    }

    private static CraftMaterialView.Row row(CraftMaterialView v, Item item) { return v.rows().stream().filter(r -> r.material().item() == item).findFirst().orElseThrow(); }
    private static MaterialRef mat(Item item) { return new MaterialRef(BuiltInRegistries.ITEM.getKey(item), ""); }
    private static List<ItemStack> split(Item item, long count) {
        List<ItemStack> out = new ArrayList<>();
        while (count > 0L) { int p = (int) Math.min(Integer.MAX_VALUE, count); out.add(new ItemStack(item, p)); count -= p; }
        return out;
    }

    private static final class Fixture implements AutoCloseable {
        final int repeats; final long initialRaw;
        final CountingStorage store = new CountingStorage();
        final AtomicInteger tick = new AtomicInteger();
        final Map<ResourceLocation, Long> completed = new HashMap<>();
        final MinecraftServer server; final ServerLevel level; final ServerPlayer player; final UUID owner;
        final ModType type; final MockedStatic<AltarBindingRegistry> bindings; final MockedStatic<ProtectionChecker> protection;
        AsyncCraftChain chain; CraftPlanGraph graph;
        boolean failFirstStart, rejectPartialInput, throwOnPartialInput;
        long acceptedBeforeFailure, rejectedBeforeFailure; int starts;

        Fixture(int repeats) {
            this.repeats = repeats; initialRaw = (long) repeats * INTERMEDIATES_PER_TARGET * RAW_PER_OPERATION;
            store.stock.put(Items.IRON_INGOT, initialRaw);
            var env = RsiTestKit.mockEnv("capacity-test").withOverworld();
            server = env.server(); level = env.level(); player = env.player(); owner = env.playerId();
            when(player.getName()).thenReturn(Component.literal("capacity-test"));
            player.connection = mock(ServerGamePacketListenerImpl.class);
            RsiTestKit.setField(player.connection, "connection", mock(Connection.class));
            PlayerList players = mock(PlayerList.class); when(server.getPlayerList()).thenReturn(players); when(players.getPlayer(owner)).thenReturn(player);
            when(server.getLevel(any())).thenReturn(level);
            when(server.getTickCount()).thenAnswer(c -> tick.get()); when(level.getGameTime()).thenAnswer(c -> (long) tick.get());
            when(level.isLoaded(any())).thenReturn(true); when(level.getBlockEntity(any())).thenReturn(mock(BlockEntity.class));
            when(env.recipes().byKey(any())).thenReturn(Optional.empty()); when(server.getRecipeManager()).thenReturn(env.recipes());
            type = BatchDelegateRegistry.register("large_order_pipeline", new String[0], new String[0], new String[0], () -> new CountingMachine(this));
            bindings = mockStatic(AltarBindingRegistry.class);
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(any(), any(), any()))
                    .thenReturn(List.of(new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test")));
            protection = mockStatic(ProtectionChecker.class);
            protection.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
        }

        void start() throws Exception {
            var buf = new FriendlyByteBuf(Unpooled.buffer()); GenericCraftPacketCodec.WireData dec;
            try {
                new GenericCraftPacket(TARGET_RECIPE, true, Map.of(), null, null, repeats, false, null).encode(buf);
                var req = GenericCraftPacket.decode(buf); assertEquals(0, buf.readableBytes());
                buf.clear(); req.encode(buf); dec = GenericCraftPacketCodec.read(buf); assertEquals(repeats, dec.repeatCount());
            } finally { buf.release(); }
            Map<StackKey, Long> avail = Map.of(new StackKey(Items.IRON_INGOT, null), initialRaw);
            RecipeNode raw = new RecipeNode(RAW_RECIPE, mat(Items.DIAMOND), 1L, List.of(new IngredientRef(List.of(mat(Items.IRON_INGOT)), RAW_PER_OPERATION)), type.id(), RAW_RECIPE);
            RecipeNode tgt = new RecipeNode(TARGET_RECIPE, mat(Items.EMERALD), 1L, List.of(new IngredientRef(List.of(mat(Items.DIAMOND)), INTERMEDIATES_PER_TARGET)), type.id(), TARGET_RECIPE);
            var snap = new PlanningSnapshot(owner, 1L, 1L, dec.recipeId(), avail, Map.of(), new ImmutableRecipeGraph(Map.of(raw.output(), List.of(raw), tgt.output(), List.of(tgt))), "capacity-storage", "capacity-machine", false);
            CompletableFuture<AsyncPurePlanningService.RoutedPlan> ans = new CompletableFuture<>();
            try (var coord = new AsyncPlanningCoordinator(1, 8)) {
                new AsyncPurePlanningService(coord).submitRouted(snap, AsyncPurePlanningService.RouteInputs.fromItems(snap.availableItems(), 512, Set.of(), Set.of(), Set.of()),
                        dec.repeatCount(), Runnable::run, RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_STATES.get(),
                        RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_MEMOIZED_FAILURES.get(), RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS.get(), ans::complete, ans::completeExceptionally);
                var routed = ans.get(10, TimeUnit.SECONDS); assertNotNull(routed.plan()); assertTrue(routed.plan().feasible());
                var in = PurePlanGraphAdapter.toInputGraph(routed.plan(), avail, List.of(new ScaledIngredientSpec(Ingredient.of(Items.DIAMOND), (long) repeats * INTERMEDIATES_PER_TARGET, InputConsumption.consumed())));
                graph = TerminalGraphComposer.compose(in, new ResolutionStep(TARGET_RECIPE, type, TARGET_RECIPE, List.of(), List.of(), false, repeats),
                        List.of(TerminalGraphComposer.TerminalOutput.item(MaterialKey.of(new ItemStack(Items.EMERALD)), 1, OutputKind.PRIMARY)));
                CraftPlanValidator.validate(graph); assertEquals(2, graph.nodes().size()); assertEquals(initialRaw, graph.nodes().get(0).inputs().get(0).quantity());
                chain = new AsyncCraftChain(owner, server, () -> store, graph); chain.setTargetOutput(new ItemStack(Items.EMERALD));
                assertTrue(chain.isGraphExecution()); assertEquals(AsyncCraftChain.State.PENDING, chain.state());
                AsyncCraftManager.getInstance().submit(chain);
            }
        }

        void advanceUntil(BooleanSupplier cond) {
            for (int i = 0; i < 2000 && !cond.getAsBoolean() && !chain.isDone(); i++) { tick.incrementAndGet(); chain.tick(); }
            assertTrue(cond.getAsBoolean(), () -> "state=" + chain.state() + " reason=" + chain.abortReason());
        }
        void finish() { advanceUntil(chain::isDone); }
        @Override public void close() { try { if (chain != null && !chain.isDone()) chain.cancel("fixture cleanup", Component.literal("cleanup")); } finally { protection.close(); bindings.close(); } }
    }

    private static final class CountingMachine implements IBatchDelegate, MachineOperation {
        final Fixture fixture; ResourceLocation recipe; int batch, rawPerOp; Item input, output; long held; boolean ready;
        final ItemStackHandler inputSlot = new ItemStackHandler(1); final List<ItemStack> rejectedInputs = new ArrayList<>();
        CountingMachine(Fixture f) { this.fixture = f; }
        @Override public MachineOperation machineOperation() { return this; }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation rid, ResourceLocation dim, BlockPos pos) {
            recipe = rid; input = RAW_RECIPE.equals(rid) ? Items.IRON_INGOT : Items.DIAMOND; output = RAW_RECIPE.equals(rid) ? Items.DIAMOND : Items.EMERALD;
            rawPerOp = RAW_RECIPE.equals(rid) ? RAW_PER_OPERATION : INTERMEDIATES_PER_TARGET; return true;
        }
        @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(input), rawPerOp))); }
        @Override public int preferredParallelBatchSize(int t, int w) { return MACHINE_CAPACITY; }
        @Override public void prepareGraphBatch(int e) { batch = e; }
        @Override public boolean start(OperationStartContext ctx) {
            held = ctx.inputSlots().stream().mapToLong(ItemStack::getCount).sum();
            assertEquals((long) batch * rawPerOp, held); assertTrue(ctx.inputSlots().stream().allMatch(s -> s.is(input)));
            fixture.starts++;
            if (fixture.rejectPartialInput) {
                held = 0;
                for (ItemStack s : ctx.inputSlots()) { ItemStack rej = inputSlot.insertItem(0, s, false); if (!rej.isEmpty()) rejectedInputs.add(rej); }
                fixture.acceptedBeforeFailure = inputSlot.getStackInSlot(0).getCount();
                fixture.rejectedBeforeFailure = rejectedInputs.stream().mapToLong(ItemStack::getCount).sum();
                if (fixture.throwOnPartialInput) throw new IllegalStateException("partial insertion");
                return false;
            }
            if (fixture.failFirstStart) { held -= rawPerOp; return false; }
            ready = true; return true;
        }
        @Override public CraftObservation observe(ServerLevel l) { return new CraftObservation(ready ? CraftPhase.DONE : CraftPhase.WORKING); }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(p -> { if (!ready) return ItemStack.EMPTY; ready = false; held = 0; fixture.completed.merge(recipe, (long) batch, Long::sum); return new ItemStack(output, batch); }, outputContract());
        }
        @Override public ExpectedProduction getExpectedProduction() { return new ExpectedProduction(new ItemStack(output), batch); }
        @Override public List<ItemStack> failureRecoveredInputs() {
            List<ItemStack> rec = split(input, held); held = 0; rec.addAll(rejectedInputs); rejectedInputs.clear();
            ItemStack s = inputSlot.extractItem(0, Integer.MAX_VALUE, false); if (!s.isEmpty()) rec.add(s);
            return rec;
        }
        @Override public void recover(ServerPlayer p, String r) { ready = false; }
        @Override public void cleanup(ServerPlayer p) { assertEquals(0L, held); }
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }

    private static final class CountingStorage implements StorageSession {
        final StorageBackendId backend = new StorageBackendId("capacity-test");
        final Map<Item, Long> stock = new HashMap<>(); long extracted; int extractCalls;
        long amount(Item i) { return stock.getOrDefault(i, 0L); }
        @Override public StorageReference reference() { return new StorageReference(backend, "network"); }
        @Override public StoragePermissionResult checkPermission(ServerPlayer p, StoragePermission perm) { return StoragePermissionResult.allowed(); }
        @Override public StorageSnapshotResult snapshotItems(ServerPlayer p) {
            return StorageSnapshotResult.success(new StorageSnapshot(backend, stock.entrySet().stream().filter(e -> e.getValue() > 0L).map(e -> new StoredItem(itemKey(new ItemStack(e.getKey())), e.getValue())).toList()));
        }
        @Override public StorageOperationResult extractExact(ServerPlayer p, StorageItemKey k, long amt, boolean sim) {
            Item i = k.displayStack().getItem(); long taken = Math.min(amt, amount(i));
            if (!sim) { stock.put(i, amount(i) - taken); extracted += taken; extractCalls++; }
            return StorageOperationResult.extracted(sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, amt, split(i, taken));
        }
        @Override public StorageOperationResult extractMatching(ServerPlayer p, Ingredient i, long a, boolean s) { throw new AssertionError("exact only"); }
        @Override public StorageOperationResult insert(ServerPlayer p, ItemStack s, boolean sim) {
            if (!sim) stock.merge(s.getItem(), (long) s.getCount(), Math::addExact);
            return StorageOperationResult.inserted(sim ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, s, ItemStack.EMPTY);
        }
    }
}
