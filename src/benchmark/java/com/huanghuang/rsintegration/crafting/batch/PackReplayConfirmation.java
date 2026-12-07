package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.model.ActiveRootRecipe;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSources.AvailabilityLoad;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanningCoverage;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Function;
import java.util.Set;
import java.util.HashSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.planning.CheckedRecipeBranches;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator.StalePlanningResultException;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;
import java.util.function.UnaryOperator;
import com.huanghuang.rsintegration.crafting.CraftingResolver;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** 使用回放库存替代网络读数，保留正式确认流程的材料复验与预览编号校验。 */
public final class PackReplayConfirmation {
    private PackReplayConfirmation() {}

    public record RouteEvidence(ImmutableRecipeGraph projected, PureDemandTreeInspector.Result inspection,
                                @Nullable PureRecipePlanner.Result pure, PurePlanningCoverage.Probe coverage,
                                long inspectNanos, long proofNanos, long searchNanos) {}

    public static CraftingResolver.TypedPreview start(RouteEvidence evidence, PlanningSnapshot snapshot, PlanRequestService requests,
            Executor server, IntSupplier tick, List<ScaledIngredientSpec> roots, Level level, ServerPlayer player,
            List<String> missing, int timeout, ActiveRootRecipe root, UnaryOperator<MaterialRef> outputAlias) {
        var route = CraftPlanDecisionRules.completedRoute(snapshot, false, true, evidence.inspection(),
                evidence.pure(), evidence.coverage(), false);
        if (route.action() != CraftPlanDecisionRules.PlannerAction.RUN_TYPED) {
            throw new IllegalStateException("创造之心未触发兼容路由：" + route);
        }
        System.out.printf("legacy_baseline_route recipe=%s action=%s reason=%s pure=%s coverage=%s witness=%s%n",
                snapshot.recipeId(), route.action(), route.reason(),
                evidence.pure() == null ? "SKIPPED" : evidence.pure().status(), evidence.coverage().status(),
                evidence.coverage().noSupply());
        var branches = route.reason() == CraftPlanDecisionRules.RouteReason.UNPROJECTED_DEPENDENCY
                || route.reason() == CraftPlanDecisionRules.RouteReason.PROVEN_NO_PURE_SUPPLY
                ? evidence.inspection().checkedBranches() : CheckedRecipeBranches.EMPTY;
        return startLegacyBaseline(snapshot, requests, server, tick,
                types -> snapshot.availableItems(), roots, level, player, null, missing, true, timeout, root, Map.of(),
                branches.mapOutputs(outputAlias));
    }

    /** 旧版本差分对照，生产服务不调用此路径。 */
    private static CraftingResolver.TypedPreview startLegacyBaseline(
            PlanningSnapshot snapshot, PlanRequestService requests, Executor server, IntSupplier tick,
            Function<Set<Item>, Map<StackKey, Long>> readStock, List<ScaledIngredientSpec> roots, Level level,
            ServerPlayer player, CraftStorageEndpoint endpoint, List<String> missing, boolean physical,
            int timeout, ActiveRootRecipe activeRoot, Map<String, ItemStack> locks,
            CheckedRecipeBranches checkedBranches) {
        // 同一 tick 内共享精确物品的只读库存探针。账本中的中间产物没有对应的实物扣款。
        var validate = new CraftingResolver.BranchStockValidator() {
            int lastTick = Integer.MIN_VALUE;
            final Map<StackKey, Long> checked = new HashMap<>();
            final Set<Item> checkedItems = new HashSet<>();
            final Map<StackKey, Long> corrections = new HashMap<>();

            public boolean check(Set<StackKey> touched, CraftingResolver.StockCorrection correction) {
                if (!requests.isCurrent(snapshot.playerId(), snapshot.requestGeneration())
                        || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision())) throw new StalePlanningResultException(snapshot);
                int current = tick.getAsInt();
                if (current != lastTick) {
                    checked.clear();
                    checkedItems.clear();
                    lastTick = current;
                }
                Set<Item> needed = new HashSet<>();
                for (StackKey key : touched) if (checkedItems.add(key.item())) needed.add(key.item());
                if (!needed.isEmpty()) checked.putAll(readStock.apply(needed));
                boolean unchanged = true;
                for (StackKey key : touched) {
                    long previous = corrections.getOrDefault(key, snapshot.availableItems().getOrDefault(key, 0L));
                    long live = checked.getOrDefault(key, 0L);
                    if (live == previous) continue;
                    if (!correction.apply(key, previous, live)) throw new StalePlanningResultException(snapshot);
                    corrections.put(key, live);
                    unchanged = false;
                }
                return unchanged;
            }
        };
        return CraftingResolver.startHybridPreview(roots, snapshot.availableItems(), level, player, endpoint,
                missing, snapshot.forcedRecipes(), physical, timeout, activeRoot, locks, snapshot.preferences(),
                requests.branchDispatcher(snapshot, server), validate, snapshot.extensionPlanning()
                        ? snapshot.extensionStock() : RegisteredMaterialSources.StockSnapshot.EMPTY, checkedBranches);
    }

    public static void verify(RecipeManager recipes, PlanResponse plan, PlanResponse displayed, long requestId,
                              CraftPlanGraph graph, Map<StackKey, Long> stock,
                              Map<ResourceLocation, ResourceLocation> overrides) {
        var player = mock(ServerPlayer.class);
        var playerId = UUID.randomUUID();
        var level = mock(ServerLevel.class);
        when(player.getUUID()).thenReturn(playerId);
        when(player.serverLevel()).thenReturn(level);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getRecipeManager()).thenReturn(recipes);

        var recipeId = ResourceLocation.parse(plan.recipeId());
        Map<String, String> forced = new HashMap<>();
        overrides.forEach((item, recipe) -> forced.put(item.toString(), recipe.toString()));
        var output = displayed.targetResult();
        var key = CraftPlanCacheKeys.key(playerId, recipeId, forced, 1, output, null);
        var cache = CraftPlanningRuntime.planCache();
        var currentStock = new HashMap<>(stock);
        var favorites = mock(MachineFavoritesSavedData.class);
        when(favorites.getBlocked(playerId)).thenReturn(List.of());
        try (var storage = mockStatic(CraftEndpointSelection.class);
             var materials = mockStatic(MaterialSources.class);
             var machines = mockStatic(MachineFavoritesSavedData.class);
             var resonance = mockStatic(ResonanceInventoryBridge.class)) {
            storage.when(() -> CraftEndpointSelection.resolveEndpointForCraft(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn(Optional.empty());
            materials.when(() -> MaterialSources.readAvailableForTypes(eq(player), isNull(), any(), any()))
                    .thenAnswer(unused -> new AvailabilityLoad(currentStock, true));
            machines.when(() -> MachineFavoritesSavedData.get(null)).thenReturn(favorites);
            resonance.when(() -> ResonanceInventoryBridge.getViews(player)).thenReturn(List.of());
            var snapshot = new PlanningSnapshot(playerId, 1L, key.recipeRevision(), recipeId, stock, overrides,
                    new ImmutableRecipeGraph(Map.of()), PlanningStateValidator.networkFingerprint(null, stock),
                    PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, null), true)
                    .withBindingAnchor(Level.OVERWORLD, null);
            cache.put(key, plan, snapshot, null, graph, System.nanoTime());
            cache.retainForRequest(playerId, requestId, snapshot);
            var packet = new GenericCraftPacket(recipeId, false, forced, null, null, 1,
                    false, null, output, requestId + 1, OutputDestination.RS_NETWORK).withConfirmedPreview(requestId);
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            GenericCraftPacketCodec.WireData confirmation;
            try {
                packet.encode(buffer);
                confirmation = GenericCraftPacketCodec.read(buffer);
            } finally {
                buffer.release();
            }
            if (!displayed.outcome().ready()) {
                if (cache.peekForRequest(key, requestId) == null || !confirm(player, recipeId, confirmation).rejected()) {
                    throw new IllegalStateException("缺料预览没有进入确认复检或被误接受");
                }
                return;
            }
            var material = plan.graph().edges().stream().filter(edge -> edge.source().initial())
                    .findFirst().orElseThrow().material();
            var materialKey = StackKey.of(material, true);
            Long removed = currentStock.remove(materialKey);
            if (removed == null || !confirm(player, recipeId, confirmation).rejected()
                    || cache.peekForRequest(key, requestId) == null) {
                throw new IllegalStateException("缺料时确认没有拒绝或保留原预览");
            }
            currentStock.put(materialKey, removed);
            var accepted = confirm(player, recipeId, confirmation);
            if (accepted.rejected() || accepted.entry() == null
                    || accepted.entry().plan() != plan || accepted.entry().resolvedGraph() != graph
                    || !confirm(player, recipeId, confirmation).rejected()) {
                throw new IllegalStateException("确认没有只消费一次原预览和原执行图");
            }
        } finally {
            cache.removePlayer(playerId);
        }
    }

    private static CraftPlanningApplicationService.ExecutionPlanLookup confirm(
            ServerPlayer player, ResourceLocation recipe, GenericCraftPacketCodec.WireData confirmation) {
        return CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipe,
                confirmation.forcedRecipes(), confirmation.repeatCount(), confirmation.targetOutput(),
                null, null, null, null, confirmation.materialLocks(), confirmation.confirmedPreviewRequestId());
    }
}
