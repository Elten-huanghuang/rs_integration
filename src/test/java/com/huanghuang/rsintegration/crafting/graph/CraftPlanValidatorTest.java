package com.huanghuang.rsintegration.crafting.graph;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladeRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CraftPlanValidatorTest extends BootstrapTest {
    private static final MaterialKey IRON = key(Items.IRON_INGOT), STICK = key(Items.STICK), BUCKET = key(Items.BUCKET);
    private static final ResourceLocation CRAFTING = ResourceLocation.parse("minecraft:crafting");

    private static MaterialKey key(Item item) { return MaterialKey.of(new ItemStack(item)); }
    private static InputDemand in(InputPortId p, Item i, long q) { return in(p, i, q, DemandRole.CONSUMED); }
    private static InputDemand in(InputPortId p, Item i, long q, DemandRole r) { return new InputDemand(p, Ingredient.of(i), q, r, new ItemStack(i)); }
    private static OutputDeclaration out(OutputPortId p, MaterialKey m, long q, OutputKind k) { return OutputDeclaration.item(p, m, q, k); }
    private static MaterialAllocation alloc(int id, InputPortId ip, MaterialSource src, MaterialKey m, long q) { return new MaterialAllocation(new AllocationId(id), ip, src, m, q); }
    private static RootDemand root(Item i, long q) { return root(i, q, 0, q); }
    private static RootDemand root(Item i, long need, long unres, long alloc) {
        MaterialKey m = key(i); return new RootDemand(Ingredient.of(i), need, unres, new ItemStack(i), List.of(new RootAllocation(new MaterialSource.InitialPool(m), m, alloc)));
    }
    private static CraftNode node(NodeId id, String path, List<InputDemand> ins, List<OutputDeclaration> outs) {
        return new CraftNode(id, ResourceLocation.fromNamespaceAndPath("rsintegration", path), ModType.GENERIC.id(), CRAFTING, 1, List.of(), List.of(), false, null, null, ins, outs);
    }
    private static MaterialKey taggedDiamond(String v) {
        ItemStack s = new ItemStack(Items.DIAMOND); CompoundTag t = new CompoundTag(); t.putString("variant", v); s.setTag(t); return MaterialKey.of(s);
    }

    @Test void matchesUnbreakableToolWithDefaultDamageTag() {
        ItemStack exp = new ItemStack(Items.WOODEN_SWORD); CompoundTag et = new CompoundTag(); et.putInt("Unbreakable", 1); exp.setTag(et);
        ItemStack st = new ItemStack(Items.WOODEN_SWORD); CompoundTag tt = new CompoundTag(); tt.putInt("Damage", 0); tt.putBoolean("Unbreakable", true); st.setTag(tt);
        assertTrue(IngredientMatcher.test(StrictNBTIngredient.of(exp), st));
        assertFalse(IngredientMatcher.test(StrictNBTIngredient.of(exp), new ItemStack(Items.WOODEN_SWORD)));
    }

    @Test void acceptsDiamondWithQuantifiedSharedOutput() {
        NodeId p = new NodeId(0), l = new NodeId(1), r = new NodeId(2);
        OutputPortId pOut = new OutputPortId(p, 0); InputPortId lIn = new InputPortId(l, 0), rIn = new InputPortId(r, 0);
        var g = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(
                node(p, "producer", List.of(), List.of(out(pOut, IRON, 3, OutputKind.PRIMARY))),
                node(l, "left", List.of(in(lIn, Items.IRON_INGOT, 1)), List.of(out(new OutputPortId(l, 0), key(Items.IRON_SWORD), 1, OutputKind.PRIMARY))),
                node(r, "right", List.of(in(rIn, Items.IRON_INGOT, 2)), List.of(out(new OutputPortId(r, 0), key(Items.IRON_PICKAXE), 1, OutputKind.PRIMARY)))),
                List.of(alloc(0, lIn, new MaterialSource.ProducerOutput(pOut), IRON, 1), alloc(1, rIn, new MaterialSource.ProducerOutput(pOut), IRON, 2)),
                List.of(root(Items.STICK, 1)), List.of(), List.of(p, l, r));
        CraftPlanValidator.validate(g);
        assertEquals(List.of(p), g.dependenciesOf(l).stream().toList()); assertEquals(List.of(p), g.dependenciesOf(r).stream().toList());
    }

    @Test void rejectsOverallocatedProducerOutput() {
        NodeId p = new NodeId(0), c = new NodeId(1); OutputPortId po = new OutputPortId(p, 0); InputPortId ci = new InputPortId(c, 0);
        var g = new CraftPlanGraph(1, List.of(node(p, "producer", List.of(), List.of(out(po, IRON, 1, OutputKind.PRIMARY))), node(c, "consumer", List.of(in(ci, Items.IRON_INGOT, 2)), List.of())),
                List.of(alloc(0, ci, new MaterialSource.ProducerOutput(po), IRON, 2)), List.of(root(Items.IRON_INGOT, 1)), List.of(), List.of(p, c));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void rejectsConsumerBeforeProducer() {
        NodeId p = new NodeId(0), c = new NodeId(1); OutputPortId po = new OutputPortId(p, 0); InputPortId ci = new InputPortId(c, 0);
        var g = new CraftPlanGraph(1, List.of(node(p, "producer", List.of(), List.of(out(po, IRON, 1, OutputKind.PRIMARY))), node(c, "consumer", List.of(in(ci, Items.IRON_INGOT, 1)), List.of())),
                List.of(alloc(0, ci, new MaterialSource.ProducerOutput(po), IRON, 1)), List.of(root(Items.IRON_INGOT, 1)), List.of(), List.of(c, p));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void unresolvedQuantityCanCloseAnInputDemand() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0);
        CraftPlanValidator.validate(new CraftPlanGraph(1, List.of(node(n, "node", List.of(in(ip, Items.DIAMOND, 3)), List.of())), List.of(),
                List.of(root(Items.STICK, 1)), List.of(new UnresolvedDemand(ip, Ingredient.of(Items.DIAMOND), 3, new ItemStack(Items.DIAMOND))), List.of(n)));
    }

    @Test void rejectsCyclicDependency() {
        NodeId a = new NodeId(0), b = new NodeId(1); InputPortId ai = new InputPortId(a, 0), bi = new InputPortId(b, 0); OutputPortId ao = new OutputPortId(a, 0), bo = new OutputPortId(b, 0);
        var g = new CraftPlanGraph(1, List.of(node(a, "a", List.of(in(ai, Items.IRON_INGOT, 1)), List.of(out(ao, IRON, 1, OutputKind.PRIMARY))),
                node(b, "b", List.of(in(bi, Items.IRON_INGOT, 1)), List.of(out(bo, IRON, 1, OutputKind.PRIMARY)))),
                List.of(alloc(0, ai, new MaterialSource.ProducerOutput(bo), IRON, 1), alloc(1, bi, new MaterialSource.ProducerOutput(ao), IRON, 1)),
                List.of(root(Items.STICK, 1)), List.of(), List.of(a, b));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void rejectsAllocationWithMissingConsumer() {
        NodeId n = new NodeId(0);
        var g = new CraftPlanGraph(1, List.of(node(n, "node", List.of(), List.of())),
                List.of(alloc(0, new InputPortId(new NodeId(99), 0), new MaterialSource.InitialPool(IRON), IRON, 1)), List.of(root(Items.IRON_INGOT, 1)), List.of(), List.of(n));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void rejectsAllocationReferencingMissingProducerOutput() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0);
        var g = new CraftPlanGraph(1, List.of(node(n, "node", List.of(in(ip, Items.IRON_INGOT, 1)), List.of())),
                List.of(alloc(0, ip, new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(99), 0)), IRON, 1)), List.of(root(Items.IRON_INGOT, 1)), List.of(), List.of(n));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void rejectsRootQuantityShortfall() {
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(new CraftPlanGraph(1, List.of(), List.of(), List.of(root(Items.STICK, 5, 0, 1)), List.of(), List.of())));
    }

    @Test void rejectsInputQuantityShortfall() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0);
        var g = new CraftPlanGraph(1, List.of(node(n, "node", List.of(in(ip, Items.IRON_INGOT, 3)), List.of())),
                List.of(alloc(0, ip, new MaterialSource.InitialPool(IRON), IRON, 1)), List.of(root(Items.IRON_INGOT, 1)), List.of(), List.of(n));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void acceptsMixedInitialAndProducerSupplyWithSecondaryAndRemainderPorts() {
        NodeId p = new NodeId(0), c = new NodeId(1); OutputPortId sec = new OutputPortId(p, 0), rem = new OutputPortId(p, 1);
        InputPortId ii = new InputPortId(c, 0), bi = new InputPortId(c, 1);
        var g = new CraftPlanGraph(1, List.of(
                node(p, "same_recipe", List.of(), List.of(out(sec, IRON, 2, OutputKind.SECONDARY), out(rem, BUCKET, 1, OutputKind.REMAINDER))),
                node(c, "same_recipe", List.of(in(ii, Items.IRON_INGOT, 3), in(bi, Items.BUCKET, 1, DemandRole.CATALYST)), List.of())),
                List.of(alloc(0, ii, new MaterialSource.InitialPool(IRON), IRON, 1), alloc(1, ii, new MaterialSource.ProducerOutput(sec), IRON, 2), alloc(2, bi, new MaterialSource.ProducerOutput(rem), BUCKET, 1)),
                List.of(root(Items.STICK, 1)), List.of(), List.of(p, c));
        CraftPlanValidator.validate(g); assertEquals(2, g.nodesById().size()); assertEquals(List.of(p, c), g.topologicalOrder());
    }

    @Test void acceptsPartialAllocationClosedByUnresolvedQuantity() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0);
        CraftPlanValidator.validate(new CraftPlanGraph(1, List.of(node(n, "partial", List.of(in(ip, Items.IRON_INGOT, 3)), List.of())),
                List.of(alloc(0, ip, new MaterialSource.InitialPool(IRON), IRON, 1)), List.of(root(Items.STICK, 2, 1, 1)),
                List.of(new UnresolvedDemand(ip, Ingredient.of(Items.IRON_INGOT), 2, new ItemStack(Items.IRON_INGOT))), List.of(n)));
    }

    @Test void rejectsProducerOverallocatedAcrossInputAndRoot() {
        NodeId p = new NodeId(0), c = new NodeId(1); OutputPortId po = new OutputPortId(p, 0); InputPortId ci = new InputPortId(c, 0);
        var g = new CraftPlanGraph(1, List.of(node(p, "producer", List.of(), List.of(out(po, IRON, 2, OutputKind.PRIMARY))), node(c, "consumer", List.of(in(ci, Items.IRON_INGOT, 1)), List.of())),
                List.of(alloc(0, ci, new MaterialSource.ProducerOutput(po), IRON, 1)),
                List.of(new RootDemand(Ingredient.of(Items.IRON_INGOT), 2, 0, new ItemStack(Items.IRON_INGOT), List.of(new RootAllocation(new MaterialSource.ProducerOutput(po), IRON, 2)))),
                List.of(), List.of(p, c));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void nbtDistinctMaterialsCannotCrossAllocations() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0); MaterialKey red = taggedDiamond("red"), blue = taggedDiamond("blue");
        var g = new CraftPlanGraph(1, List.of(node(n, "nbt", List.of(new InputDemand(ip, Ingredient.of(red.toStack(1)), 1, DemandRole.CONSUMED, red.toStack(1))), List.of())),
                List.of(alloc(0, ip, new MaterialSource.InitialPool(red), blue, 1)), List.of(root(Items.STICK, 1)), List.of(), List.of(n));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(g));
    }

    @Test void validatesMaterialFlowAboveIntegerRange() {
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0); long q = (long) Integer.MAX_VALUE + 123L;
        CraftPlanValidator.validate(new CraftPlanGraph(1, List.of(node(n, "long_material", List.of(in(ip, Items.IRON_INGOT, q)), List.of())),
                List.of(alloc(0, ip, new MaterialSource.InitialPool(IRON), IRON, q)), List.of(root(Items.IRON_INGOT, q)), List.of(), List.of(n)));
    }

    @Test void acceptsSerializedSlashBladeMaterialForInputAndRootAllocations() {
        SlashBladeRecipeHandler.registerHooks();
        NodeId n = new NodeId(0); InputPortId ip = new InputPortId(n, 0);
        JsonObject req = new JsonObject(); req.addProperty("name", "minecraft:diamond"); req.addProperty("kill", 400); req.addProperty("refine", 4);
        JsonObject json = new JsonObject(); json.addProperty("type", "slashblade:blade"); json.add("request", req);
        Ingredient ing = new Ingredient(Stream.of(new Ingredient.ItemValue(new ItemStack(Items.DIAMOND)))) {
            @Override public boolean test(ItemStack s) { return false; }
            @Override public JsonElement toJson() { return json; }
        };
        CompoundTag bs = new CompoundTag(); bs.putString("translationKey", "item.minecraft.diamond"); bs.putInt("killCount", 400); bs.putInt("RepairCounter", 4);
        ItemStack st = new ItemStack(Items.DIAMOND); st.getOrCreateTag().put("bladeState", bs); MaterialKey blade = MaterialKey.of(st);
        assertFalse(IngredientMatcher.test(ing, blade.toStack(1))); assertTrue(IngredientMatcher.test(ing, blade));
        CraftPlanValidator.validate(new CraftPlanGraph(1, List.of(node(n, "slashblade", List.of(new InputDemand(ip, ing, 1, DemandRole.CONSUMED, new ItemStack(Items.DIAMOND))), List.of())),
                List.of(alloc(0, ip, new MaterialSource.InitialPool(blade), blade, 1)),
                List.of(new RootDemand(ing, 1, 0, new ItemStack(Items.DIAMOND), List.of(new RootAllocation(new MaterialSource.InitialPool(blade), blade, 1)))),
                List.of(), List.of(n)));
    }

    @Test void rejectsMissingAndDuplicateTopologicalNodes() {
        NodeId f = new NodeId(0), s = new NodeId(1); var nodes = List.of(node(f, "first", List.of(), List.of()), node(s, "second", List.of(), List.of()));
        var r = List.of(root(Items.STICK, 1));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(new CraftPlanGraph(1, nodes, List.of(), r, List.of(), List.of(f))));
        assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(new CraftPlanGraph(1, nodes, List.of(), r, List.of(), List.of(f, f))));
    }

    @Test void preparationTerminalCanBeTheGoalWithoutAnItemRoot() {
        NodeId t = new NodeId(0);
        var g = new CraftPlanGraph(1, List.of(node(t, "preparation", List.of(), List.of())), List.of(), List.of(), List.of(), List.of(t));
        CraftPlanValidator.validate(g); assertTrue(g.rootDemands().isEmpty());
    }

    @Test void productionGraphStillRequiresAnItemRoot() {
        NodeId p = new NodeId(0);
        assertThrows(IllegalArgumentException.class, () -> new CraftPlanGraph(1, List.of(node(p, "production", List.of(), List.of(out(new OutputPortId(p, 0), key(Items.DIAMOND), 1, OutputKind.PRIMARY)))), List.of(), List.of(), List.of(), List.of(p)));
    }
}
