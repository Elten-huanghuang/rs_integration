package com.huanghuang.rsintegration.recipe.catalog;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 服务端虚拟目录：分片采集、赢家去重，整代发布后按 ID 回查。 */
public final class VirtualRecipeCatalogs {
    private static final VirtualRecipeCatalogs SERVER = new VirtualRecipeCatalogs();
    public static VirtualRecipeCatalogs server() { return SERVER; }

    private static final Logger LOGGER = LogUtils.getLogger();

    private final Map<String, Source> sources = new LinkedHashMap<>();
    private final Map<String, Resolver> live = new LinkedHashMap<>();
    @Nullable private volatile Published published;
    private volatile long epoch;

    @Nullable
    private static volatile BiFunction<RecipeCatalogEntry, ItemStack, RecipeNode> catalogProjector;

    /** 在启动装配阶段显式安装；未安装时构建虚拟目录会立即失败，避免静默丢失图节点。 */
    public static void registerCatalogProjector(BiFunction<RecipeCatalogEntry, ItemStack, RecipeNode> projector) {
        catalogProjector = Objects.requireNonNull(projector, "catalogProjector");
    }

    public record Capture(Level level, Map<Item, List<RecipeCatalogEntry>> knownIndex,
                          Map<Item, List<RecipeCatalogEntry>> entries, Set<ResourceLocation> seen,
                          Map<MaterialRef, List<RecipeNode>> projected, BooleanSupplier current) {
        public void addDeterministicEntry(RecipeCatalogEntry entry, ItemStack output) {
            if (output.isEmpty()) return;
            BiFunction<RecipeCatalogEntry, ItemStack, RecipeNode> projector = catalogProjector;
            if (projector == null) {
                throw new IllegalStateException("VirtualRecipeCatalogs catalog projector is not installed");
            }
            RecipeNode node = projector.apply(entry, output);
            entries.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>()).add(entry);
            if (node != null) projected.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
        }
    }

    @FunctionalInterface
    public interface Start {
        Work open(Capture capture);
    }

    @FunctionalInterface
    public interface Work {
        boolean advance(BooleanSupplier shouldYield);
    }

    public enum DriftResult { PENDING, UNCHANGED, CHANGED }

    @FunctionalInterface
    public interface DriftProbe {
        DriftResult advance(BooleanSupplier shouldYield);
    }

    @FunctionalInterface
    public interface Resolver {
        @Nullable Recipe<?> resolve(Level level, ResourceLocation id);
    }

    private record Source(String id, int order, Start start, Runnable invalidate,
                          @Nullable Supplier<DriftProbe> drift) {}
    private record Published(RecipeManager manager, long revision, Map<ResourceLocation, Recipe<?>> byId) {}

    public void register(String id, int order, Start start) {
        register(id, order, start, () -> {}, null);
    }

    public void register(String id, int order, Start start, Runnable invalidate,
                         @Nullable Supplier<DriftProbe> drift) {
        if (sources.putIfAbsent(id, new Source(id, order, start, invalidate, drift)) != null) {
            throw new IllegalStateException("配方目录重复注册：" + id);
        }
    }

    /** 只提供按需配方的来源（如机器私有配方），不参与全索引。 */
    public void registerLookup(String id, Resolver lookup) {
        if (live.putIfAbsent(id, lookup) != null) {
            throw new IllegalStateException("配方回查重复注册：" + id);
        }
    }

    @Nullable
    public Recipe<?> published(Level level, ResourceLocation id) {
        var ready = published;
        return ready != null && level != null && ready.manager() == level.getRecipeManager()
                && ready.revision() == CraftPlanningRevision.current() ? ready.byId().get(id) : null;
    }

    @Nullable
    public Recipe<?> resolve(Level level, ResourceLocation id) {
        var recipe = published(level, id);
        if (recipe != null) return recipe;
        for (var entry : live.entrySet()) {
            try {
                recipe = entry.getValue().resolve(level, id);
                if (recipe != null) return recipe;
            } catch (RuntimeException | LinkageError failure) {
                logFailure(entry.getKey(), failure);
            }
        }
        return null;
    }

    @Nullable
    public DriftScan openDriftScan() {
        var candidates = sources.values().stream().filter(source -> source.drift() != null).toList();
        return candidates.isEmpty() ? null : new DriftScan(candidates.iterator());
    }

    public synchronized void invalidate() {
        epoch++;
        published = null;
        for (Source source : sources.values()) {
            try {
                source.invalidate().run();
            } catch (RuntimeException | LinkageError failure) {
                logFailure(source.id(), failure);
            }
        }
    }

    public CollectionSession collect(Level level, Map<Item, List<RecipeCatalogEntry>> index, Set<ResourceLocation> seen,
                                     Map<MaterialRef, List<RecipeNode>> projected, BooleanSupplier current) {
        var ordered = sources.values().stream()
                .sorted(Comparator.comparingInt(Source::order).thenComparing(Source::id)).toList();
        return new CollectionSession(ordered, level, index, seen, projected, current);
    }

    public static <T> Work entries(Supplier<Iterator<T>> supply, Consumer<T> consume) {
        return new Work() {
            private Iterator<T> iterator;

            @Override
            public boolean advance(BooleanSupplier shouldYield) {
                if (iterator == null) iterator = supply.get();
                if (shouldYield.getAsBoolean()) return false;
                if (!iterator.hasNext()) return true;
                consume.accept(iterator.next());
                return false;
            }
        };
    }

    private static void logFailure(String source, Throwable failure) {
        LOGGER.warn("[RecipeCatalog] 来源 {} 不可用，继续处理其他目录", source, failure);
    }

    public static final class DriftScan {
        private final Iterator<Source> remaining;
        private Source source;
        private DriftProbe probe;
        @Nullable private String changedSource;

        private DriftScan(Iterator<Source> remaining) {
            this.remaining = remaining;
        }

        /** 返回是否已完成检查；未完成时保留当前来源的进度。 */
        public boolean advance(BooleanSupplier shouldYield) {
            while (changedSource == null && (source != null || remaining.hasNext())) {
                if (shouldYield.getAsBoolean()) return false;
                if (source == null) source = remaining.next();
                try {
                    if (probe == null) {
                        probe = source.drift().get();
                        if (shouldYield.getAsBoolean()) return false;
                    }
                    DriftResult result = probe.advance(shouldYield);
                    if (result == DriftResult.PENDING) return false;
                    if (result == DriftResult.CHANGED) changedSource = source.id();
                } catch (RuntimeException | LinkageError failure) {
                    LOGGER.warn("[RecipeCatalog] 无法检查来源 {} 的运行时变化，保留现有目录", source.id(), failure);
                }
                source = null;
                probe = null;
            }
            return true;
        }

        @Nullable
        public String changedSource() {
            return changedSource;
        }
    }

    public final class CollectionSession {
        private final List<Source> ordered;
        private final Level level;
        private final Map<Item, List<RecipeCatalogEntry>> index;
        private final Set<ResourceLocation> seen;
        private final Map<MaterialRef, List<RecipeNode>> projected;
        private final BooleanSupplier current;
        private final long startEpoch = epoch;
        private final Map<ResourceLocation, Recipe<?>> byId = new HashMap<>();
        private int sourceIndex;
        private Work work;
        private Capture stage;
        private Iterator<Map.Entry<Item, List<RecipeCatalogEntry>>> entryGroups;
        private Iterator<RecipeCatalogEntry> entries = Collections.emptyIterator();
        private Item output;
        private Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> graphGroups;
        private Iterator<RecipeNode> nodes = Collections.emptyIterator();
        private MaterialRef material;
        private Set<ResourceLocation> accepted = new HashSet<>();

        private CollectionSession(List<Source> ordered, Level level, Map<Item, List<RecipeCatalogEntry>> index,
                                  Set<ResourceLocation> seen, Map<MaterialRef, List<RecipeNode>> projected,
                                  BooleanSupplier current) {
            this.ordered = ordered;
            this.level = level;
            this.index = index;
            this.seen = seen;
            this.projected = projected;
            this.current = current;
        }

        public String activeSource() {
            return sourceIndex < ordered.size() ? ordered.get(sourceIndex).id() : "virtual catalogs";
        }

        /** 一次调用只运行一个目录分片，或合入一条采集记录。 */
        public boolean advance(BooleanSupplier shouldYield) {
            if (sourceIndex == ordered.size()) return true;
            if (!isCurrent()) return false;
            Source source = ordered.get(sourceIndex);
            if (entryGroups != null) {
                mergeOne();
                return sourceIndex == ordered.size();
            }
            try {
                if (work == null) {
                    stage = new Capture(level, Collections.unmodifiableMap(index), new LinkedHashMap<>(),
                            new HashSet<>(), new LinkedHashMap<>(), this::isCurrent);
                    work = source.start().open(stage);
                } else if (work.advance(shouldYield)) {
                    entryGroups = stage.entries().entrySet().iterator();
                    graphGroups = stage.projected().entrySet().iterator();
                }
            } catch (RuntimeException | LinkageError failure) {
                logFailure(source.id(), failure);
                nextSource();
            }
            return sourceIndex == ordered.size();
        }

        private void mergeOne() {
            // 原版管理器先占用 ID；虚拟目录按明确顺序取第一个完成的来源。
            if (entries.hasNext()) {
                RecipeCatalogEntry entry = entries.next();
                ResourceLocation id = entry.recipe().getId();
                if (seen.add(id)) {
                    byId.put(id, entry.recipe());
                    accepted.add(id);
                    index.computeIfAbsent(output, key -> new ArrayList<>()).add(entry);
                }
            } else if (entryGroups.hasNext()) {
                var group = entryGroups.next();
                output = group.getKey();
                entries = group.getValue().iterator();
            } else if (nodes.hasNext()) {
                RecipeNode node = nodes.next();
                if (accepted.contains(node.recipeId())) {
                    projected.computeIfAbsent(material, key -> new ArrayList<>()).add(node);
                }
            } else if (graphGroups.hasNext()) {
                var group = graphGroups.next();
                material = group.getKey();
                nodes = group.getValue().iterator();
            } else {
                nextSource();
            }
        }

        private void nextSource() {
            sourceIndex++;
            work = null;
            stage = null;
            entryGroups = null;
            graphGroups = null;
            accepted = new HashSet<>();
        }

        public boolean publish(RecipeManager manager, long revision) {
            synchronized (VirtualRecipeCatalogs.this) {
                if (sourceIndex != ordered.size() || !isCurrent()
                        || !CraftPlanningRevision.isCurrent(revision)) return false;
                published = new Published(manager, revision, Collections.unmodifiableMap(byId));
                return true;
            }
        }

        private boolean isCurrent() {
            return epoch == startEpoch && current.getAsBoolean();
        }
    }
}
