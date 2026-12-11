package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 已编译配方图代际索引的只读发布仓库，避免 PlanningLookupCache 反向依赖 ImmutableRecipeGraphProjector。 */
public final class PublishedProjectionStore {
    private static volatile CompiledIndexes compiledIndexes;

    private PublishedProjectionStore() {}

    static CompiledIndexes build(ImmutableRecipeGraph graph) {
        return CompiledIndexes.build(graph);
    }

    static void publish(CompiledIndexes indexes) {
        compiledIndexes = indexes;
    }

    static void clear() {
        compiledIndexes = null;
    }

    @Nullable
    static CompiledIndexes current() {
        return compiledIndexes;
    }

    @Nullable
    static RecipeProducerIndex publishedProducerIndex(ImmutableRecipeGraph graph) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes found = indexes == null ? null : indexes.forGraph(graph);
        return found == null ? null : found.producers();
    }

    @Nullable
    static List<RecipeNode> publishedProducers(ImmutableRecipeGraph graph, ResourceLocation itemId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null : graphIndexes.producers().producers(itemId);
    }

    @Nullable
    static List<MaterialRef> publishedRecipeOutputs(ImmutableRecipeGraph graph, ResourceLocation recipeId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null : graphIndexes.producers().outputs(graph, recipeId);
    }

    @Nullable
    static List<MaterialRef> publishedOutputVariants(ImmutableRecipeGraph graph, ResourceLocation itemId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null : graphIndexes.outputs().getOrDefault(itemId, List.of());
    }

    record CompiledIndexes(ImmutableRecipeGraph graph, GraphIndexes root,
                           DependencyGraphCache dependencies) {
        static CompiledIndexes build(ImmutableRecipeGraph graph) {
            GraphIndexes root = GraphIndexes.build(graph);
            return new CompiledIndexes(graph, root, new DependencyGraphCache(graph, root));
        }

        GraphIndexes forGraph(ImmutableRecipeGraph candidate) {
            return candidate == graph ? root : dependencies.indexesFor(candidate);
        }
    }

    record GraphIndexes(RecipeProducerIndex producers,
                        Map<ResourceLocation, List<MaterialRef>> outputs) {
        static GraphIndexes build(ImmutableRecipeGraph graph) {
            Map<ResourceLocation, List<MaterialRef>> outputs = new HashMap<>();
            for (MaterialRef output : graph.recipesByOutput().keySet()) {
                outputs.computeIfAbsent(output.itemId(), ignored -> new ArrayList<>()).add(output);
            }
            outputs.replaceAll((ignored, variants) -> List.copyOf(variants));
            return new GraphIndexes(RecipeProducerIndex.build(graph), Map.copyOf(outputs));
        }
    }

    static final class DependencyGraphCache {
        private static final int MAX_ENTRIES = 32;

        private final ImmutableRecipeGraph rootGraph;
        private final GraphIndexes rootIndexes;
        private final LinkedHashMap<ResourceLocation, DependencyEntry> entries =
                new LinkedHashMap<>(16, 0.75f, true);
        private volatile Map<ImmutableRecipeGraph, GraphIndexes> indexesByGraph =
                new IdentityHashMap<>();

        DependencyGraphCache(ImmutableRecipeGraph rootGraph, GraphIndexes rootIndexes) {
            this.rootGraph = rootGraph;
            this.rootIndexes = rootIndexes;
        }

        ImmutableRecipeGraph getOrBuild(ResourceLocation recipeId, Supplier<ImmutableRecipeGraph> builder) {
            synchronized (this) {
                DependencyEntry cached = entries.get(recipeId);
                if (cached != null) return cached.graph();
            }

            ImmutableRecipeGraph graph = builder.get();
            GraphIndexes indexes = graph == rootGraph ? rootIndexes : GraphIndexes.build(graph);
            synchronized (this) {
                DependencyEntry concurrent = entries.get(recipeId);
                if (concurrent != null) return concurrent.graph();
                entries.put(recipeId, new DependencyEntry(graph, indexes));
                if (entries.size() > MAX_ENTRIES) {
                    var eldest = entries.entrySet().iterator();
                    eldest.next();
                    eldest.remove();
                }
                IdentityHashMap<ImmutableRecipeGraph, GraphIndexes> snapshot = new IdentityHashMap<>();
                for (DependencyEntry entry : entries.values()) {
                    snapshot.put(entry.graph(), entry.indexes());
                }
                indexesByGraph = snapshot;
                return graph;
            }
        }

        GraphIndexes indexesFor(ImmutableRecipeGraph graph) {
            return indexesByGraph.get(graph);
        }
    }

    private record DependencyEntry(ImmutableRecipeGraph graph, GraphIndexes indexes) {}
}
