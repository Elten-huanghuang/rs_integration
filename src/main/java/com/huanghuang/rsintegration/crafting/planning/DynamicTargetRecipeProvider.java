package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.function.Supplier;

/** 主线程按请求目标取候选。各模组负责自己的规则，后台只得到冻结节点。 */
@FunctionalInterface
public interface DynamicTargetRecipeProvider {
    @Nullable
    Target freeze(Recipe<?> recipe, @Nullable ItemStack output, @Nullable ServerLevel level,
                  @Nullable ItemStack base);

    @Nullable
    default Target freeze(Recipe<?> recipe, @Nullable ItemStack output, @Nullable ServerLevel level) {
        return freeze(recipe, output, level, null);
    }

    /** 确认与卡片展示只需验证选中产物及其单步材料。 */
    @Nullable
    default Target freeze(Recipe<?> recipe, @Nullable ItemStack output) {
        return freeze(recipe, output, null);
    }

    record Target(ItemStack output, List<IngredientSpec> terminalInputs, List<RecipeNode> candidates) {
        public Target {
            output = output.copy();
            terminalInputs = List.copyOf(terminalInputs);
            candidates = List.copyOf(candidates);
        }

        @Override
        public ItemStack output() {
            return output.copy();
        }
    }

    /** 同步调用有总耗时保护；分片预览只对不可让步的回调计时，动态计数跨 tick 保留。 */
    final class CaptureBudget {
        private final LongSupplier nanoTime;
        private final long started;
        private final int maxNodes = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS);
        private int visited;
        private int traversed;
        private int capturedNodes;
        private boolean sliced;
        private boolean inNativeCall;
        private long nativeStarted;

        public CaptureBudget() {
            this(System::nanoTime);
        }

        CaptureBudget(LongSupplier nanoTime) {
            this.nanoTime = nanoTime;
            this.started = nanoTime.getAsLong();
        }

        public void checkpoint() {
            PlanningThreadContext.throwIfCancelled();
            if (++visited > 20_000) throw limit("扫描工作量");
            checkTime();
        }

        /** 已冻结图的值遍历与绑定过滤不占用动态候选扫描额度。 */
        public void checkpointTraversal() {
            PlanningThreadContext.throwIfCancelled();
            traversed++;
            checkTime();
        }

        private void checkTime() {
            if ((!sliced || inNativeCall) && elapsedNanos() >= TimeUnit.MILLISECONDS.toNanos(100)) {
                throw limit("主线程耗时", true);
            }
        }

        public void allowSlicing() {
            checkTime();
            sliced = true;
        }

        public <T> T runNative(Supplier<T> callback) {
            if (!sliced || inNativeCall) return callback.get();
            nativeStarted = nanoTime.getAsLong();
            inNativeCall = true;
            try {
                T result = callback.get();
                checkTime();
                return result;
            } finally {
                inNativeCall = false;
            }
        }

        private long elapsedNanos() {
            if (inNativeCall) return nanoTime.getAsLong() - nativeStarted;
            return sliced ? 0L : nanoTime.getAsLong() - started;
        }

        public void captureNode() {
            checkpoint();
            if (++capturedNodes > maxNodes) throw limit("冻结节点数");
        }

        private FreezeLimit limit(String reason) {
            return limit(reason, false);
        }

        private FreezeLimit limit(String reason, boolean timedOut) {
            return new FreezeLimit(reason + "，动态检查=" + visited + "，遍历与绑定检查=" + traversed
                    + "，冻结节点=" + capturedNodes
                    + "，耗时毫秒=" + TimeUnit.NANOSECONDS.toMillis(elapsedNanos()), timedOut);
        }
    }

    final class FreezeLimit extends RuntimeException {
        private final boolean timedOut;

        public FreezeLimit() {
            this("配方特化上限", false);
        }

        private FreezeLimit(String reason, boolean timedOut) {
            super(reason, null, false, false);
            this.timedOut = timedOut;
        }

        public boolean timedOut() {
            return timedOut;
        }
    }

    static void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider) {
        register(supports, provider, (recipe, registries, outputs, carried) ->
                outputs.stream().filter(stack -> !stack.isEmpty()).map(Variant::new).toList());
    }

    static void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider,
                         DisplayOptions options) {
        Registry.register(supports, provider, options);
    }

    /** 只读取可展示选项，预览和执行仍调用服务端冻结器。 */
    @FunctionalInterface
    interface DisplayOptions {
        List<Variant> collect(Recipe<?> recipe, RegistryAccess registries,
                              List<ItemStack> shownOutputs, List<ItemStack> carried);
    }

    record Variant(ItemStack base, ItemStack output) {
        public Variant {
            base = base.copy();
            output = output.copy();
        }

        public Variant(ItemStack output) { this(ItemStack.EMPTY, output); }
    }

    static boolean hasVariantSelection(Recipe<?> recipe) {
        return Registry.find(recipe) != null;
    }

    static List<Variant> displayVariants(Recipe<?> recipe, RegistryAccess registries,
                                         List<ItemStack> shownOutputs, List<ItemStack> carried) {
        var entry = Registry.find(recipe);
        if (entry == null) return List.of();
        record VariantKey(StackKey base, StackKey output) {}
        var variants = new LinkedHashMap<VariantKey, Variant>();
        for (var variant : entry.options().collect(recipe, registries, shownOutputs, carried)) {
            if (variant.output().isEmpty()) continue;
            variants.putIfAbsent(new VariantKey(StackKey.of(variant.base(), true),
                    StackKey.of(variant.output(), true)), variant);
        }
        return List.copyOf(variants.values());
    }

    static boolean needsDisplayedVariant(Recipe<?> recipe, @Nullable ItemStack output, @Nullable ItemStack base) {
        return hasVariantSelection(recipe) && (output == null || output.isEmpty())
                && (base == null || base.isEmpty());
    }

    /** 配方目录访问端口，由 RecipeIndex 启动时安装，避免 planning 层回指 crafting 根包。 */
    interface CatalogLookup {
        Map<Item, ? extends List<? extends RecipeCatalogEntry>> recipesByItem(ServerLevel level);
        Set<ResourceLocation> pureIncompatibleOutputIds(ServerLevel level);
    }

    static void installCatalogLookup(CatalogLookup lookup) {
        Registry.catalogLookup = lookup;
    }

    /** 库存相关的候选与点选目标共用主线程冻结边界，均不写回全局配方目录。 */
    @FunctionalInterface
    interface Dependency {
        List<RecipeNode> freeze(RecipeCatalogEntry entry, ServerPlayer player,
                                Map<StackKey, ? extends Number> stock, CaptureBudget budget);
    }

    static void registerDependency(Predicate<Recipe<?>> supports, Dependency provider) {
        Registry.registerDependency(supports, provider);
    }

    @Nullable
    static Function<ResourceLocation, List<RecipeNode>> dependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> stock, CaptureBudget budget) {
        var providers = Registry.dependencies;
        var catalog = Registry.catalogLookup;
        if (providers.isEmpty() || catalog == null) return null;
        var index = catalog.recipesByItem(player.serverLevel());
        var outputs = catalog.pureIncompatibleOutputIds(player.serverLevel());
        return id -> {
            if (!outputs.contains(id)) return List.of();
            var item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
            if (item == null) return List.of();
            List<RecipeNode> nodes = new ArrayList<>();
            List<? extends RecipeCatalogEntry> entries = index.get(item);
            if (entries == null) return List.of();
            for (var entry : entries) {
                for (var registered : providers) {
                    if (registered.supports().test(entry.recipe())) {
                        try {
                            budget.checkpoint();
                            for (var node : registered.provider().freeze(entry, player, stock, budget)) {
                                if (node.output().itemId().equals(id)) {
                                    budget.captureNode();
                                    nodes.add(node);
                                }
                            }
                        } catch (FreezeLimit limit) {
                            RsiCore.LOGGER.warn("[RSI-plan] 前置配方冻结超限 recipe={} output={} detail={}",
                                    entry.recipe().getId(), id, limit.getMessage());
                            throw limit;
                        }
                        break;
                    }
                }
            }
            return nodes;
        };
    }

    @Nullable
    static DynamicTargetRecipeProvider find(Recipe<?> recipe) {
        PlanningThreadContext.requireMainThread("动态配方目标");
        var entry = Registry.find(recipe);
        return entry == null ? null : entry.provider();
    }

    final class Registry {
        private record Entry(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider,
                             DisplayOptions options) {}
        private record DependencyEntry(Predicate<Recipe<?>> supports, Dependency provider) {}
        private static volatile CatalogLookup catalogLookup;
        private static volatile List<Entry> providers = List.of();
        private static volatile List<DependencyEntry> dependencies = List.of();

        private Registry() {}

        @Nullable
        private static Entry find(Recipe<?> recipe) {
            for (var entry : providers) if (entry.supports().test(recipe)) return entry;
            return null;
        }

        private static synchronized void register(Predicate<Recipe<?>> supports, DynamicTargetRecipeProvider provider,
                                                  DisplayOptions options) {
            var updated = new ArrayList<>(providers);
            updated.add(new Entry(supports, provider, options));
            providers = List.copyOf(updated);
        }

        private static synchronized void registerDependency(Predicate<Recipe<?>> supports, Dependency provider) {
            var updated = new ArrayList<>(dependencies);
            updated.add(new DependencyEntry(supports, provider));
            dependencies = List.copyOf(updated);
        }
    }
}
