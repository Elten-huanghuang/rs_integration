package com.huanghuang.rsintegration.recipe.catalog;

import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.RecipeIndex.Entry;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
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
import java.util.Set;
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

    public record Capture(Level level, Map<Item, List<Entry>> knownIndex,
                          Map<Item, List<Entry>> entries, Set<ResourceLocation> seen,
                          Map<MaterialRef, List<RecipeNode>> projected, BooleanSupplier current) {
        public void addDeterministicEntry(Entry entry, ItemStack output) {
            if (output.isEmpty()) return;
            RecipeNode node = RecipeIndex.projectCatalogRecipe(entry, output);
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

    @FunctionalInterface
    public interface Resolver {
        @Nullable Recipe<?> resolve(Level level, ResourceLocation id);
    }

    private record Source(String id, int order, Start start, Runnable invalidate, @Nullable BooleanSupplier drift) {}
    private record Published(RecipeManager manager, long revision, Map<ResourceLocation, Recipe<?>> byId) {}

    public void register(String id, int order, Start start) {
        register(id, order, start, () -> {}, null);
    }

    public void register(String id, int order, Start start, Runnable invalidate, @Nullable BooleanSupplier drift) {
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

    public boolean hasDriftChecks() {
        return sources.values().stream().anyMatch(source -> source.drift() != null);
    }

    public boolean hasRuntimeDrift() {
        for (Source source : sources.values()) {
            try {
                if (source.drift() != null && source.drift().getAsBoolean()) return true;
            } catch (RuntimeException | LinkageError failure) {
                logFailure(source.id(), failure);
            }
        }
        return false;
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

    public CollectionSession collect(Level level, Map<Item, List<Entry>> index, Set<ResourceLocation> seen,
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

    public final class CollectionSession {
        private final List<Source> ordered;
        private final Level level;
        private final Map<Item, List<Entry>> index;
        private final Set<ResourceLocation> seen;
        private final Map<MaterialRef, List<RecipeNode>> projected;
        private final BooleanSupplier current;
        private final long startEpoch = epoch;
        private final Map<ResourceLocation, Recipe<?>> byId = new HashMap<>();
        private int sourceIndex;
        private Work work;
        private Capture stage;
        private Iterator<Map.Entry<Item, List<Entry>>> entryGroups;
        private Iterator<Entry> entries = Collections.emptyIterator();
        private Item output;
        private Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> graphGroups;
        private Iterator<RecipeNode> nodes = Collections.emptyIterator();
        private MaterialRef material;
        private Set<ResourceLocation> accepted = new HashSet<>();

        private CollectionSession(List<Source> ordered, Level level, Map<Item, List<Entry>> index,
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
                Entry entry = entries.next();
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
