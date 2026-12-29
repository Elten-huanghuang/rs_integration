package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.crafting.fluid.token.ExperienceFluidNormalization;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternNodeRequirementsAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternRecipeAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.StorageIdentityBytes;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingPattern;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTaskFactory;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.CraftingNode;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.ProcessingNode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.fluids.FluidStack;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * 只验证 RS 已经选出的标准 v6 节点，不查询候选、不搜索、不生成第二份执行图。
 * 原生 int 正数回绕也可能返回 OK；只有实际端口账、宽算术及可供料证书均通过才开放联合外料核算。
 */
final class NativePatternQuantityProof {
    private static final int MAX_NODES = 4096;
    private static final int MAX_RESOURCE_REFERENCES = 65536;
    private static final long MAX_TAG_BYTES = 8L * 1024 * 1024;

    private NativePatternQuantityProof() {}

    private record Batch(Set<FrozenKey> consumed, Set<FrozenKey> produced) {}

    record Evidence(String fingerprint, @Nullable NativePatternPreview.RouteScope routes) {}

    @Nullable
    static Evidence prove(PatternTaskAccessor access, ItemStack requested, int amount,
                          Map<FrozenKey, Long> external, boolean captureRoutes) {
        try {
            var nodeList = access.rsi$getNodes();
            if (nodeList == null) return null;
            var nodes = nodeList.all();
            if (nodes.isEmpty() || nodes.size() > MAX_NODES) return null;
            var network = access.rsi$getPatternNetwork();
            if (network == null || network.getLevel() == null) return null;

            var budget = new Budget();
            FrozenKey target = itemKey(requested, budget);
            var consumed = new HashMap<FrozenKey, Long>();
            var produced = new HashMap<FrozenKey, Long>();
            var batches = new ArrayList<Batch>(nodes.size());
            var signatures = new ArrayList<String>(nodes.size());
            Set<FrozenKey> rootOutputs = null;
            Set<NativePatternPreview.ProducedRoute> routes = captureRoutes ? new HashSet<>() : null;
            long steps = 0;
            for (var node : nodes) {
                var pattern = node.getPattern();
                long crafts = node.getQuantity();
                if (crafts <= 0 || crafts >= Integer.MAX_VALUE || pattern.getClass() != CraftingPattern.class
                        || !CraftingTaskFactory.ID.equals(pattern.getCraftingTaskFactoryId())) return null;
                steps = Math.addExact(steps, crafts);
                positiveNative(steps);
                if (!(node.getRequirements() instanceof PatternNodeRequirementsAccessor requirements)) return null;
                var actualInputs = new HashMap<FrozenKey, Long>();
                if (!actual(requirements.rsi$getItemRequirements(), requirements.rsi$getItemsNeededPerCraft(),
                        crafts, raw -> itemKey(raw, budget), ItemStack::getCount, actualInputs)
                        || !actual(requirements.rsi$getFluidRequirements(), requirements.rsi$getFluidsNeededPerCraft(),
                        crafts, raw -> fluidKey(raw, budget), FluidStack::getAmount, actualInputs)) return null;
                var declaredInputs = new HashMap<FrozenKey, Long>();
                if (!declaredInputs(pattern.getInputs(), crafts, ItemStack::isEmpty,
                        raw -> itemKey(raw, budget), ItemStack::getCount, declaredInputs)
                        || !declaredInputs(pattern.getFluidInputs(), crafts, FluidStack::isEmpty,
                        raw -> fluidKey(raw, budget), FluidStack::getAmount, declaredInputs)
                        || !declaredInputs.equals(actualInputs)) return null;

                ResourceLocation recipeId = null;
                if (pattern.isProcessing()) {
                    if (node.getClass() != ProcessingNode.class) return null;
                } else {
                    // 普通合成只证明实际原生选定的标准静态工作台配方；动态合成、副产物返还另行验证。
                    if (node.getClass() != CraftingNode.class || !(pattern instanceof PatternRecipeAccessor recipeAccess)
                            || !staticCraftingOutput(recipeAccess, pattern, network.getLevel().registryAccess(), budget)) {
                        return null;
                    }
                    recipeId = recipeAccess.rsi$getRecipe().getId();
                }
                var outputs = new HashMap<FrozenKey, Long>();
                output(pattern.getOutputs(), crafts, ItemStack::isEmpty,
                        raw -> itemKey(raw, budget), ItemStack::getCount, outputs);
                output(pattern.getFluidOutputs(), crafts, FluidStack::isEmpty,
                        raw -> fluidKey(raw, budget), FluidStack::getAmount, outputs);
                if (outputs.isEmpty()) return null;
                if (routes != null) {
                    // 遍历本节点已经验证的实际产出，不枚举其它样板。无历史偏好时不生成摘要。
                    for (ItemStack raw : pattern.getOutputs()) {
                        if (raw.isEmpty()) continue;
                        var itemId = ForgeRegistries.ITEMS.getKey(raw.getItem());
                        if (itemId == null) {
                            routes = null;
                            break;
                        }
                        var preferred = MaterialKey.planningPreferenceKey(itemId,
                                raw.hasTag() ? raw.getTag().toString() : null);
                        routes.add(new NativePatternPreview.ProducedRoute(itemId, preferred, recipeId));
                        if (routes.size() > NativePatternPreview.RouteScope.MAX_OUTPUTS) {
                            routes = null;
                            break;
                        }
                    }
                }

                if (node.isRoot()) {
                    if (rootOutputs != null) return null;
                    long rootTotal = outputs.getOrDefault(target, 0L);
                    long perCraft = rootTotal / crafts;
                    if (rootTotal < amount || perCraft <= 0 || rootTotal % crafts != 0
                            || ((amount - 1L) / perCraft + 1) != crafts) return null;
                    rootOutputs = Set.copyOf(outputs.keySet());
                }
                actualInputs.forEach((key, value) -> merge(consumed, key, value));
                outputs.forEach((key, value) -> merge(produced, key, value));
                batches.add(new Batch(Set.copyOf(actualInputs.keySet()), Set.copyOf(outputs.keySet())));
                signatures.add(nodeFingerprint(pattern, node.isRoot(), crafts, actualInputs, outputs, budget));
            }
            if (rootOutputs == null) return null;
            // 根产物原生实际写回公共网：不得再假定它是本原生任务内部的供料。
            for (FrozenKey root : rootOutputs) if (consumed.containsKey(root)) return null;
            for (var entry : external.entrySet()) {
                if (entry.getValue() <= 0 || entry.getValue() > consumed.getOrDefault(entry.getKey(), 0L)) return null;
            }
            // 精确键总供料必须满足实际全树消耗，不允许任何原生中间累计触达饱和值。
            var supply = new HashMap<>(produced);
            external.forEach((key, value) -> merge(supply, key, value));
            for (var entry : consumed.entrySet()) {
                if (supply.getOrDefault(entry.getKey(), 0L) < entry.getValue()) return null;
            }
            if (!acyclicSupplyCertificate(batches)) return null;
            signatures.sort(String::compareTo);
            ListTag actual = new ListTag();
            for (String signature : signatures) actual.add(StringTag.valueOf(signature));
            CompoundTag identity = new CompoundTag();
            identity.putString("Target", budget.identity(target));
            identity.putInt("Amount", amount);
            identity.put("Nodes", actual);
            identity.put("External", counts(external, budget));
            // 精确外料仍可只读展示；没有可保真回写的身份或原网目的地则不签发执行指纹。
            String fingerprint = budget.writeSafe && NativePatternWriteFence.canWriteKnown(network, budget.needFluid)
                    ? hash(identity) : "";
            var scope = routes == null || routes.isEmpty() ? null : new NativePatternPreview.RouteScope(routes);
            return new Evidence(fingerprint, scope);
        } catch (RuntimeException | LinkageError unverified) {
            return null;
        }
    }

    private static String nodeFingerprint(ICraftingPattern pattern, boolean root, long crafts,
                                          Map<FrozenKey, Long> actual, Map<FrozenKey, Long> outputs, Budget budget) {
        var container = pattern.getContainer();
        ItemStack encoded = pattern.getStack();
        if (container == null || container.getPosition() == null || encoded.isEmpty()
                || !encoded.areCapsCompatible((CapabilityDispatcher) null)) {
            throw new IllegalArgumentException("原生样板载体身份不可复验");
        }
        budget.use(encoded.getTag());
        var content = encoded.copyWithCount(1).save(new CompoundTag());
        CompoundTag identity = new CompoundTag();
        identity.put("Pattern", content);
        identity.putLong("Container", container.getPosition().asLong());
        identity.putBoolean("Root", root);
        identity.putLong("Crafts", crafts);
        identity.put("Consumed", counts(actual, budget));
        identity.put("Produced", counts(outputs, budget));
        if (!pattern.isProcessing()) {
            var recipe = ((PatternRecipeAccessor) pattern).rsi$getRecipe();
            identity.putString("Recipe", recipe.getId().toString());
        }
        return hash(identity);
    }

    private static CompoundTag counts(Map<FrozenKey, Long> entries, Budget budget) {
        CompoundTag identity = new CompoundTag();
        for (var entry : entries.entrySet()) {
            String key = budget.identity(entry.getKey());
            if (identity.contains(key)) throw new IllegalArgumentException("原生证明身份冲突");
            identity.putLong(key, entry.getValue());
        }
        return identity;
    }

    private static String hash(CompoundTag identity) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(StorageIdentityBytes.exact(identity)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("缺少SHA-256", failure);
        }
    }
    private static boolean staticCraftingOutput(PatternRecipeAccessor access, ICraftingPattern pattern,
                                                 RegistryAccess registries, Budget budget) {
        var recipe = access.rsi$getRecipe();
        if (recipe == null || recipe.getClass() != ShapedRecipe.class && recipe.getClass() != ShapelessRecipe.class
                || pattern.getByproducts().stream().anyMatch(stack -> !stack.isEmpty())
                || pattern.getFluidInputs().stream().flatMap(List::stream).anyMatch(stack -> !stack.isEmpty())
                || pattern.getFluidOutputs().stream().anyMatch(stack -> !stack.isEmpty())) return false;
        ItemStack expected = recipe.getResultItem(registries);
        var outputs = pattern.getOutputs();
        return !expected.isEmpty() && outputs.size() == 1 && !outputs.get(0).isEmpty()
                && expected.getCount() == outputs.get(0).getCount()
                && itemKey(expected, budget).equals(itemKey(outputs.get(0), budget));
    }

    private static <T> boolean actual(Map<Integer, IStackList<T>> ports, Map<Integer, Integer> perCraft,
                                      long crafts, Function<T, FrozenKey> key, ToIntFunction<T> amount,
                                      Map<FrozenKey, Long> materials) {
        if (!ports.keySet().equals(perCraft.keySet())) return false;
        for (var port : ports.entrySet()) {
            long expected = positiveNative(Math.multiplyExact(crafts, (long) perCraft.get(port.getKey())));
            long actual = 0;
            for (var entry : port.getValue().getStacks()) {
                T raw = entry.getStack();
                long units = positiveNative(amount.applyAsInt(raw));
                actual = positiveNative(Math.addExact(actual, units));
                merge(materials, key.apply(raw), units);
            }
            if (actual != expected) return false;
        }
        return true;
    }

    /** 冻结的单一精确物料才有确定数量；多选/动态路线不在此处另做原生配方搜索。 */
    private static <T> boolean declaredInputs(List<? extends List<T>> slots, long crafts, Predicate<T> empty,
                                              Function<T, FrozenKey> key, ToIntFunction<T> amount,
                                              Map<FrozenKey, Long> materials) {
        for (List<T> choices : slots) {
            FrozenKey selected = null;
            int count = 0;
            boolean hadEmpty = false;
            for (T raw : choices) {
                if (empty.test(raw)) {
                    hadEmpty = true;
                    continue;
                }
                FrozenKey exact = key.apply(raw);
                int units = amount.applyAsInt(raw);
                if (units <= 0 || selected != null && (!selected.equals(exact) || units != count)) return false;
                selected = exact;
                count = units;
            }
            if (selected != null) {
                if (hadEmpty) return false;
                merge(materials, selected, Math.multiplyExact(crafts, (long) count));
            }
        }
        return true;
    }

    private static <T> void output(List<T> values, long crafts, Predicate<T> empty, Function<T, FrozenKey> key,
                                   ToIntFunction<T> amount, Map<FrozenKey, Long> materials) {
        for (T raw : values) if (!empty.test(raw)) {
            merge(materials, key.apply(raw), Math.multiplyExact(crafts, (long) amount.applyAsInt(raw)));
        }
    }

    private static void merge(Map<FrozenKey, Long> target, FrozenKey key, long units) {
        positiveNative(units);
        target.merge(key, units, (a, b) -> positiveNative(Math.addExact(a, b)));
    }

    private static long positiveNative(long value) {
        if (value <= 0 || value >= Integer.MAX_VALUE) throw new ArithmeticException("原生数量无法无损核准");
        return value;
    }

    private static FrozenKey itemKey(ItemStack stack, Budget budget) {
        if (stack.isEmpty() || !stack.areCapsCompatible((CapabilityDispatcher) null)) {
            throw new IllegalArgumentException("原生物品能力身份不确定");
        }
        budget.use(stack.getTag());
        FrozenKey key = FrozenKey.queryItem(stack);
        budget.remember(key, stack.getTag());
        return key;
    }

    private static FrozenKey fluidKey(FluidStack stack, Budget budget) {
        if (stack.isEmpty()) throw new IllegalArgumentException("空流体");
        if (ExperienceFluidNormalization.canNormalize(stack)) budget.writeSafe = false;
        budget.use(stack.getTag());
        FrozenKey key = FrozenKey.queryFluid(stack);
        budget.remember(key, stack.getTag());
        return key;
    }

    private static final class Budget {
        private int references;
        private long bytes;
        private boolean writeSafe = true;
        private boolean needFluid;
        private final Map<FrozenKey, String> identities = new HashMap<>();
        void remember(FrozenKey key, CompoundTag tag) {
            if (tag != null && tag.isEmpty()) writeSafe = false;
            needFluid |= key.kind() == FrozenKey.Kind.FLUID;
            identities.computeIfAbsent(key, ignored -> {
                CompoundTag identity = new CompoundTag();
                identity.putString("Kind", key.kind().name());
                identity.putString("Resource", key.resourceId().toString());
                if (tag != null) identity.put("RawTag", tag);
                return hash(identity);
            });
        }
        String identity(FrozenKey key) {
            String known = identities.get(key);
            if (known == null) throw new IllegalArgumentException("原生证书身份未登记");
            return known;
        }
        void use(CompoundTag tag) {
            if (++references > MAX_RESOURCE_REFERENCES) throw new IllegalArgumentException("原生证明资源过多");
            int size = tag == null ? 0 : tag.sizeInBytes();
            if (size < 0) throw new IllegalArgumentException("原生证明标签大小无效");
            bytes = Math.addExact(bytes, size);
            if (bytes < 0 || bytes > MAX_TAG_BYTES) throw new IllegalArgumentException("原生证明标签过大");
        }
    }

    /**
     * 精确资源作为桥接计数器，每个已选批次的全部生产者完成后才允许消费。
     * 只验证存在整批可供料的无环次序；循环、共享副产物导致无法证明时，不生成替代路线。
     */
    private static boolean acyclicSupplyCertificate(List<Batch> batches) {
        var producers = new HashMap<FrozenKey, Integer>();
        for (Batch batch : batches) for (FrozenKey key : batch.produced()) {
            producers.merge(key, 1, Integer::sum);
        }
        var waiters = new HashMap<FrozenKey, List<Integer>>();
        int[] pending = new int[batches.size()];
        var ready = new ArrayDeque<Integer>();
        for (int i = 0; i < batches.size(); i++) {
            for (FrozenKey key : batches.get(i).consumed()) {
                if (producers.containsKey(key)) {
                    pending[i]++;
                    waiters.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
                }
            }
            if (pending[i] == 0) ready.addLast(i);
        }
        int completed = 0;
        while (!ready.isEmpty()) {
            Batch batch = batches.get(ready.removeFirst());
            completed++;
            for (FrozenKey key : batch.produced()) {
                int remaining = producers.compute(key, (ignored, value) -> value - 1);
                if (remaining == 0) {
                    var dependent = waiters.get(key);
                    if (dependent != null) for (int index : dependent) {
                        if (--pending[index] == 0) ready.addLast(index);
                    }
                }
            }
        }
        return completed == batches.size();
    }
}