package com.huanghuang.rsintegration.testutil;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
