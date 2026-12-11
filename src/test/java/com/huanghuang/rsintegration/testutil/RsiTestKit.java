package com.huanghuang.rsintegration.testutil;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureDemandNormalizer;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Shared test utilities, deterministic wire-format capture helpers, and seeded
 * planner equivalence corpus used across refactoring phases P0–P6.
 */
public final class RsiTestKit {
    private static final HexFormat HEX = HexFormat.of();

    private RsiTestKit() {}

    public static ResourceLocation id(String path) {
        return path.contains(":") ? ResourceLocation.parse(path) : ResourceLocation.fromNamespaceAndPath("test", path);
    }

    public static MaterialRef mat(String name) {
        return new MaterialRef(id(name), null);
    }

    public static MaterialRef mat(String name, String snbt) {
        return new MaterialRef(id(name), snbt);
    }

    public static IngredientRef ing(long count, MaterialRef... alternatives) {
        return new IngredientRef(List.of(alternatives), count);
    }

    public static IngredientRef fuzzyIng(long count, MaterialRef... alternatives) {
        return new IngredientRef(List.of(alternatives), count, NbtMatchMode.ANY);
    }

    public static RecipeNode recipe(String name, MaterialRef output, long outputCount, IngredientRef... inputs) {
        return new RecipeNode(id(name), output, outputCount, List.of(inputs), "generic", id("crafting"));
    }

    public static ImmutableRecipeGraph graph(RecipeNode... nodes) {
        Map<MaterialRef, List<RecipeNode>> byOutput = new LinkedHashMap<>();
        for (RecipeNode node : nodes) {
            byOutput.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
            for (MaterialRef extra : node.guaranteedOutputs().keySet()) {
                if (!extra.equals(node.output())) {
                    byOutput.computeIfAbsent(extra, ignored -> new ArrayList<>()).add(node);
                }
            }
        }
        return new ImmutableRecipeGraph(byOutput);
    }

    public static byte[] encodeBytes(Consumer<FriendlyByteBuf> writer) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            writer.accept(buf);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally {
            buf.release();
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String hex(byte[] bytes) {
        return HEX.formatHex(bytes);
    }

    public static <T> String roundTripAndSha256(T value,
                                                Consumer<FriendlyByteBuf> writer,
                                                Function<FriendlyByteBuf, T> reader) {
        byte[] encoded = encodeBytes(writer);
        FriendlyByteBuf readBuf = new FriendlyByteBuf(Unpooled.wrappedBuffer(encoded));
        try {
            T decoded = reader.apply(readBuf);
            assertEquals(value, decoded, "round-trip equality failed");
            assertEquals(0, readBuf.readableBytes(), "trailing unread wire bytes");
        } finally {
            readBuf.release();
        }
        return sha256Hex(encoded);
    }

    public record PlannerCase(
            int index,
            String kind,
            ImmutableRecipeGraph graph,
            Map<MaterialRef, Long> stock,
            List<IngredientRef> roots) {}

    /**
     * Generates a deterministic 250-case corpus covering DAGs, diamonds, multi-producer
     * choices, co-products, cyclic conversions, NBT exact/fuzzy matching, and shortages.
     */
    public static List<PlannerCase> buildPlannerGoldenCorpus() {
        Random rnd = new Random(0x525349_5030_434F52L);
        List<PlannerCase> cases = new ArrayList<>(250);

        for (int i = 0; i < 250; i++) {
            int bucket = i % 5;
            if (bucket == 0) {
                cases.add(generateDagDiamondCase(i, rnd));
            } else if (bucket == 1) {
                cases.add(generateMultiProducerCase(i, rnd));
            } else if (bucket == 2) {
                cases.add(generateCoProductCase(i, rnd));
            } else if (bucket == 3) {
                cases.add(generateCyclicConversionCase(i, rnd));
            } else {
                cases.add(generateNbtAndAlternativeCase(i, rnd));
            }
        }
        return List.copyOf(cases);
    }

    private static PlannerCase generateDagDiamondCase(int idx, Random rnd) {
        int layers = 4 + rnd.nextInt(5);
        List<MaterialRef> mats = new ArrayList<>();
        for (int m = 0; m < layers * 2; m++) {
            mats.add(mat("dag_" + idx + "_m" + m));
        }
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        for (int m = 2; m < mats.size(); m++) {
            int p1 = rnd.nextInt(m);
            int p2 = rnd.nextInt(m);
            List<IngredientRef> ins = new ArrayList<>();
            ins.add(ing(1 + rnd.nextInt(3), mats.get(p1)));
            if (p2 != p1) {
                ins.add(ing(1 + rnd.nextInt(2), mats.get(p2)));
            }
            long outCount = 1 + rnd.nextInt(3);
            RecipeNode node = new RecipeNode(id("dag_" + idx + "_r" + m), mats.get(m), outCount, ins, "generic", id("crafting"));
            byOut.put(mats.get(m), List.of(node));
        }
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(mats.get(0), (long) (rnd.nextInt(30)));
        stock.put(mats.get(1), (long) (rnd.nextInt(30)));
        if (rnd.nextBoolean()) {
            stock.put(mats.get(2), (long) (1 + rnd.nextInt(4)));
        }
        List<IngredientRef> roots = List.of(ing(1 + rnd.nextInt(4), mats.get(mats.size() - 1)));
        return new PlannerCase(idx, "dag_diamond", new ImmutableRecipeGraph(byOut), stock, roots);
    }

    private static PlannerCase generateMultiProducerCase(int idx, Random rnd) {
        MaterialRef baseA = mat("mp_" + idx + "_a");
        MaterialRef baseB = mat("mp_" + idx + "_b");
        MaterialRef mid = mat("mp_" + idx + "_mid");
        MaterialRef goal = mat("mp_" + idx + "_goal");
        List<RecipeNode> midProducers = new ArrayList<>();
        int count = 2 + rnd.nextInt(4);
        for (int p = 0; p < count; p++) {
            MaterialRef src = (p % 2 == 0) ? baseA : baseB;
            midProducers.add(recipe("mp_" + idx + "_mid_" + p, mid, 1 + rnd.nextInt(3),
                    ing(1 + rnd.nextInt(4), src)));
        }
        RecipeNode goalRecipe = recipe("mp_" + idx + "_goal_r", goal, 1,
                ing(2 + rnd.nextInt(4), mid));
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        byOut.put(mid, midProducers);
        byOut.put(goal, List.of(goalRecipe));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(baseA, (long) rnd.nextInt(15));
        stock.put(baseB, (long) rnd.nextInt(15));
        if (rnd.nextInt(3) == 0) stock.put(mid, (long) (1 + rnd.nextInt(2)));
        return new PlannerCase(idx, "multi_producer", new ImmutableRecipeGraph(byOut), stock,
                List.of(ing(1 + rnd.nextInt(3), goal)));
    }

    private static PlannerCase generateCoProductCase(int idx, Random rnd) {
        MaterialRef a = mat("co_" + idx + "_a");
        MaterialRef b = mat("co_" + idx + "_b");
        MaterialRef c = mat("co_" + idx + "_c");
        MaterialRef d = mat("co_" + idx + "_d");
        RecipeNode r1 = recipe("co_" + idx + "_r1", c, 1 + rnd.nextInt(2), ing(1 + rnd.nextInt(2), a))
                .withAdditionalGuaranteedOutputs(Map.of(d, (long) (1 + rnd.nextInt(2))));
        RecipeNode r2 = recipe("co_" + idx + "_r2", d, 1 + rnd.nextInt(2), ing(1 + rnd.nextInt(2), b))
                .withAdditionalGuaranteedOutputs(Map.of(c, (long) (1 + rnd.nextInt(2))));
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        byOut.put(c, List.of(r1, r2));
        byOut.put(d, List.of(r1, r2));
        Map<MaterialRef, Long> stock = Map.of(a, (long) rnd.nextInt(10), b, (long) rnd.nextInt(10));
        List<IngredientRef> roots = List.of(ing(1 + rnd.nextInt(5), c), ing(1 + rnd.nextInt(5), d));
        return new PlannerCase(idx, "co_product", new ImmutableRecipeGraph(byOut), stock, roots);
    }

    private static PlannerCase generateCyclicConversionCase(int idx, Random rnd) {
        MaterialRef m0 = mat("cy_" + idx + "_0");
        MaterialRef m1 = mat("cy_" + idx + "_1");
        MaterialRef m2 = mat("cy_" + idx + "_2");
        MaterialRef ore = mat("cy_" + idx + "_ore");
        RecipeNode c01 = recipe("cy_" + idx + "_01", m1, 1, ing(1, m0));
        RecipeNode c12 = recipe("cy_" + idx + "_12", m2, 1, ing(1, m1));
        RecipeNode c20 = recipe("cy_" + idx + "_20", m0, 1, ing(1, m2));
        RecipeNode fromOre = recipe("cy_" + idx + "_ore_to_0", m0, 2, ing(1, ore));
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        byOut.put(m0, List.of(c20, fromOre));
        byOut.put(m1, List.of(c01));
        byOut.put(m2, List.of(c12));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(m0, (long) rnd.nextInt(4));
        stock.put(m1, (long) rnd.nextInt(4));
        stock.put(ore, (long) rnd.nextInt(4));
        return new PlannerCase(idx, "cyclic", new ImmutableRecipeGraph(byOut), stock,
                List.of(ing(2 + rnd.nextInt(6), m2)));
    }

    private static PlannerCase generateNbtAndAlternativeCase(int idx, Random rnd) {
        MaterialRef plain = mat("nbt_" + idx + "_gem");
        MaterialRef taggedA = mat("nbt_" + idx + "_gem", "{tier:1}");
        MaterialRef taggedB = mat("nbt_" + idx + "_gem", "{tier:2}");
        MaterialRef alt = mat("nbt_" + idx + "_alt");
        MaterialRef out = mat("nbt_" + idx + "_out");
        IngredientRef first = rnd.nextBoolean()
                ? fuzzyIng(1 + rnd.nextInt(2), plain)
                : ing(1 + rnd.nextInt(2), taggedA, alt);
        RecipeNode rOut = recipe("nbt_" + idx + "_r_out", out, 1, first);
        RecipeNode rAlt = recipe("nbt_" + idx + "_r_alt", alt, 1, ing(1, taggedB));
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        byOut.put(out, List.of(rOut));
        byOut.put(alt, List.of(rAlt));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(plain, (long) rnd.nextInt(3));
        stock.put(taggedA, (long) rnd.nextInt(3));
        stock.put(taggedB, (long) rnd.nextInt(3));
        return new PlannerCase(idx, "nbt_alt", new ImmutableRecipeGraph(byOut), stock,
                List.of(ing(1 + rnd.nextInt(3), out)));
    }

    // ── P6 Shared Test Infrastructure (Config, Reflection, MockEnv, Planner DSL) ──

    /** Initializes in-memory SERVER/COMMON/CLIENT ForgeConfigSpecs and RSIntegrationMod class under a mocked FML context. */
    public static void initModConfigs() {
        for (var spec : List.of(RSIntegrationConfig.SERVER_SPEC, RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.CLIENT_SPEC)) {
            CommentedConfig cfg = CommentedConfig.inMemory();
            spec.correct(cfg);
            spec.setConfig(cfg);
        }
        FMLJavaModLoadingContext ctx = mock(FMLJavaModLoadingContext.class);
        when(ctx.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(ctx);
            Class.forName(RSIntegrationMod.class.getName());
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    public static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new AssertionError("No field '" + name + "' on " + type.getName());
    }

    public static void setField(Object target, String name, Object value) {
        try { findField(target.getClass(), name).set(target, value); }
        catch (IllegalAccessException e) { throw new AssertionError(e); }
    }

    public static void setStaticField(Class<?> type, String name, Object value) {
        try { findField(type, name).set(null, value); }
        catch (IllegalAccessException e) { throw new AssertionError(e); }
    }

    @SuppressWarnings("unchecked")
    public static <T> T getStaticField(Class<?> type, String name) {
        try { return (T) findField(type, name).get(null); }
        catch (IllegalAccessException e) { throw new AssertionError(e); }
    }

    @SuppressWarnings("unchecked")
    public static <T> T getField(Object target, String name) {
        try { return (T) findField(target.getClass(), name).get(target); }
        catch (IllegalAccessException e) { throw new AssertionError(e); }
    }

    @SuppressWarnings("unchecked")
    public static <T> T callStatic(Class<?> type, String name, Object... args) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                if (paramsMatch(m.getParameterTypes(), args)) {
                    m.setAccessible(true);
                    try { return (T) m.invoke(null, args); }
                    catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                }
            }
        }
        throw new AssertionError("No matching static method '" + name + "' on " + type.getName());
    }

    @SuppressWarnings("unchecked")
    public static <T> T call(Object target, String name, Object... args) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                if (paramsMatch(m.getParameterTypes(), args)) {
                    m.setAccessible(true);
                    try { return (T) m.invoke(target, args); }
                    catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                }
            }
        }
        throw new AssertionError("No matching method '" + name + "' on " + target.getClass().getName());
    }

    private static boolean paramsMatch(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            Object a = args[i];
            if (a == null) { if (types[i].isPrimitive()) return false; continue; }
            Class<?> t = types[i];
            if (t.isPrimitive()) {
                if (t == int.class && a instanceof Integer) continue;
                if (t == long.class && a instanceof Long) continue;
                if (t == boolean.class && a instanceof Boolean) continue;
                if (t == double.class && a instanceof Double) continue;
                if (t == float.class && a instanceof Float) continue;
                return false;
            }
            if (!t.isInstance(a)) return false;
        }
        return true;
    }

    /** Pre-wired MinecraftServer + ServerLevel + ServerPlayer + Inventory + InventoryMenu + RecipeManager mock bundle. */
    public record MockEnv(
            MinecraftServer server,
            ServerLevel level,
            ServerPlayer player,
            UUID playerId,
            Inventory inventory,
            RecipeManager recipes,
            InventoryMenu menu
    ) {
        public MockEnv withBlockEntity(BlockPos pos, BlockEntity be) {
            when(level.hasChunkAt(pos)).thenReturn(true);
            when(level.getBlockEntity(pos)).thenReturn(be);
            return this;
        }

        public MockEnv withOverworld() {
            when(server.overworld()).thenReturn(level);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            return this;
        }

        public LinkedBlockingQueue<Runnable> withCallbackQueue() {
            LinkedBlockingQueue<Runnable> q = new LinkedBlockingQueue<>();
            doAnswer(c -> { q.add(c.getArgument(0)); return null; }).when(server).execute(any(Runnable.class));
            doAnswer(c -> { q.add(c.getArgument(0)); return null; }).when(server).tell(any());
            return q;
        }
    }

    public static MockEnv mockEnv() { return mockEnv("rsi_test"); }

    public static MockEnv mockEnv(String playerName) {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        ServerPlayer player = mock(ServerPlayer.class);
        RecipeManager recipes = mock(RecipeManager.class);
        InventoryMenu menu = mock(InventoryMenu.class);
        UUID playerId = UUID.randomUUID();
        Inventory inv = new Inventory(player);

        when(server.isSameThread()).thenReturn(true);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(recipes);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getGameProfile()).thenReturn(new GameProfile(playerId, playerName));
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(player.getInventory()).thenReturn(inv);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        setField(player, "server", server);
        setField(player, "inventoryMenu", menu);
        player.containerMenu = menu;
        return new MockEnv(server, level, player, playerId, inv, recipes, menu);
    }

    public static MaterialRef mcMat(String path) { return new MaterialRef(ResourceLocation.fromNamespaceAndPath("minecraft", path), ""); }
    public static MaterialRef fluidMat(String path) { return MaterialRef.fluid(id(path)); }
    public static IngredientRef partialIng(long count, MaterialRef... alts) { return new IngredientRef(List.of(alts), count, NbtMatchMode.PARTIAL); }
    public static IngredientRef catalyst(long count, MaterialRef... alts) { return new IngredientRef(List.of(alts), count, NbtMatchMode.EXACT, DemandRole.CATALYST); }
    public static IngredientRef durability(long count, MaterialRef... alts) { return new IngredientRef(List.of(alts), count, NbtMatchMode.EXACT, DemandRole.DURABILITY); }
    public static RecipeNode smithing(String name, MaterialRef output, IngredientRef... inputs) {
        return new RecipeNode(id(name), output, 1, List.of(inputs), "smithing", ResourceLocation.fromNamespaceAndPath("minecraft", "smithing"));
    }

    /** Independently replays stock and recipe ports against a PureRecipePlanner material flow to verify conservation. */
    public static void assertPlannerFlow(Map<MaterialRef, Long> initialStock, PureRecipePlanner.Result result) {
        Map<MaterialRef, Long> stock = new HashMap<>(initialStock);
        Map<Integer, Map<Integer, IngredientRef>> ports = new HashMap<>();
        Map<Integer, IngredientRef> roots = new HashMap<>();
        for (var event : result.materialFlow().events()) {
            if (event instanceof PureRecipePlanner.MaterialUse use) {
                assertEquals(use.demand().count(), use.materials().values().stream().mapToLong(Long::longValue).sum());
                use.materials().forEach((material, count) -> {
                    assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(material, use.demand()),
                            "allocated material must satisfy original demand");
                    long left = stock.getOrDefault(material, 0L) - count;
                    assertTrue(left >= 0L, material.toString());
                    if (use.demand().role() != DemandRole.CATALYST) {
                        if (left == 0L) stock.remove(material); else stock.put(material, left);
                    }
                });
                Map<Integer, IngredientRef> target = use.consumer() < 0 ? roots
                        : ports.computeIfAbsent(use.consumer(), ignored -> new HashMap<>());
                assertNull(target.put(use.port(), use.demand()));
            } else {
                PureRecipePlanner.Production prod = (PureRecipePlanner.Production) event;
                List<IngredientRef> inputs = callStatic(PureDemandNormalizer.class, "mergeEquivalent", prod.recipe().inputs());
                var supplied = ports.remove(prod.node());
                assertEquals(inputs.size(), supplied == null ? 0 : supplied.size());
                for (int port = 0; port < inputs.size(); port++) {
                    long count = inputs.get(port).role() == DemandRole.CATALYST ? inputs.get(port).count()
                            : Math.multiplyExact(inputs.get(port).count(), prod.batches());
                    assertEquals(inputs.get(port).withCount(count), supplied.get(port));
                }
                prod.recipe().guaranteedOutputs().forEach((material, count) ->
                        stock.merge(material, Math.multiplyExact(count, prod.batches()), Math::addExact));
            }
        }
        assertTrue(ports.isEmpty());
        assertEquals(result.materialFlow().roots().size(), roots.size());
        for (int port = 0; port < roots.size(); port++) assertEquals(result.materialFlow().roots().get(port), roots.get(port));
        assertEquals(result.remaining(), stock);
    }
}
