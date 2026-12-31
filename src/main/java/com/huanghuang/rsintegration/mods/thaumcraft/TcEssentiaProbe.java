package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.util.ModIds;
import dev.tc4port.thaumcraft.api.aspect.AspectAmounts;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.essentia.EssentiaApi;
import dev.tc4port.thaumcraft.api.essentia.EssentiaSearch;
import dev.tc4port.thaumcraft.api.essentia.EssentiaSourceRef;
import dev.tc4port.thaumcraft.api.essentia.EssentiaStorageView;
import dev.tc4port.thaumcraft.api.essentia.EssentiaTransferMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 神秘时代源质探测与两阶段原子扣除工具。
 *
 * <p>统一汇总本地容器、周围已加载的 {@code EssentiaCapabilities.SOURCE}
 * 以及可选的 Thaumic Storage RS 流体库存；跳过未加载区块，去重同一 RS 网络上的多个共振要素罐
 * 及同网注魔供给器，并在 {@link #consumeAll} 中严格执行先全量 SIMULATE、后统一 EXECUTE。
 * 所有 Refined Storage 类引用均隔离在 {@link RsBridge} 内，无 RS 环境下零类加载依赖。</p>
 */
public final class TcEssentiaProbe {
    private static final int DEFAULT_TRAIL_TICKS = 20;

    private TcEssentiaProbe() {}

    public static Map<AspectId, Long> scanAvailable(
            ServerLevel level, BlockPos origin, int range,
            @Nullable Object rsNetwork,
            @Nullable Map<AspectId, Integer> localAspects) {
        Map<AspectId, Long> totals = new LinkedHashMap<>();
        if (localAspects != null) {
            for (Map.Entry<AspectId, Integer> entry : localAspects.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    totals.merge(entry.getKey(), (long) entry.getValue(), SaturatingLongMath::add);
                }
            }
        }

        boolean rsLoaded = isRefinedStorageLoaded();
        if (level != null && origin != null) {
            int clampedRange = clampRange(range);
            List<EssentiaSourceRef> sources = EssentiaApi.findSources(
                    level, origin, EssentiaSearch.nearby(clampedRange),
                    ref -> isSourceLoaded(level, ref));
            Set<EssentiaSourceRef> seenRefs = new HashSet<>();
            Map<Object, Set<AspectId>> seenResonantAspects = new IdentityHashMap<>();

            for (EssentiaSourceRef ref : sources) {
                if (!seenRefs.add(ref)) continue;
                ServerLevel targetLevel = resolveLoadedLevel(level, ref);
                if (targetLevel == null) continue;
                BlockEntity be = targetLevel.getBlockEntity(ref.position());
                if (be == null) continue;
                if (rsLoaded && RsBridge.isSameNetworkProvider(be, rsNetwork)) {
                    continue;
                }
                EssentiaStorageView view = EssentiaApi.storage(targetLevel, ref.position(), null);
                if (view == null) continue;
                AspectAmounts visible = view.visibleAspects();
                if (visible == null || visible.amounts().isEmpty()) continue;

                Object resonantNet = rsLoaded ? RsBridge.resonantNetworkOf(be) : null;
                for (Map.Entry<AspectId, Integer> entry : visible.amounts().entrySet()) {
                    AspectId aspect = entry.getKey();
                    Integer amount = entry.getValue();
                    if (aspect == null || amount == null || amount <= 0) continue;
                    if (resonantNet != null) {
                        Set<AspectId> counted = seenResonantAspects.computeIfAbsent(
                                resonantNet, ignored -> new HashSet<>());
                        if (!counted.add(aspect)) continue;
                    }
                    totals.merge(aspect, (long) amount, SaturatingLongMath::add);
                }
            }
        }

        if (rsLoaded && rsNetwork != null) {
            for (Map.Entry<AspectId, Long> entry : RsBridge.scanNetwork(rsNetwork).entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0L) {
                    totals.merge(entry.getKey(), entry.getValue(), SaturatingLongMath::add);
                }
            }
        }
        return totals.isEmpty() ? Map.of() : Collections.unmodifiableMap(totals);
    }

    public static boolean hasAll(@Nullable Map<AspectId, Long> available,
                                 @Nullable Map<AspectId, Integer> required) {
        if (required == null || required.isEmpty()) return true;
        for (Map.Entry<AspectId, Integer> entry : required.entrySet()) {
            AspectId aspect = entry.getKey();
            Integer need = entry.getValue();
            if (aspect == null || need == null || need <= 0) continue;
            long have = available == null ? 0L : Math.max(0L, available.getOrDefault(aspect, 0L));
            if (have < need) return false;
        }
        return true;
    }

    public static Map<AspectId, Integer> missing(@Nullable Map<AspectId, Long> available,
                                                 @Nullable Map<AspectId, Integer> required) {
        if (required == null || required.isEmpty()) return Map.of();
        Map<AspectId, Integer> deficit = new LinkedHashMap<>();
        for (Map.Entry<AspectId, Integer> entry : required.entrySet()) {
            AspectId aspect = entry.getKey();
            Integer need = entry.getValue();
            if (aspect == null || need == null || need <= 0) continue;
            long have = available == null ? 0L : Math.max(0L, available.getOrDefault(aspect, 0L));
            if (have < need) {
                long diff = (long) need - have;
                deficit.put(aspect, diff > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) diff);
            }
        }
        return deficit.isEmpty() ? Map.of() : Collections.unmodifiableMap(deficit);
    }

    public static boolean consumeAll(
            ServerLevel level, BlockPos origin, int range,
            @Nullable Object rsNetwork,
            @Nullable Consumer<Map<AspectId, Integer>> localDrainer,
            @Nullable Map<AspectId, Integer> localAspects,
            @Nullable Map<AspectId, Integer> required) {
        Map<AspectId, Integer> normalized = normalizeRequired(required);
        if (normalized.isEmpty()) return true;
        if (level == null || origin == null) return false;

        boolean rsLoaded = isRefinedStorageLoaded();
        int clampedRange = clampRange(range);
        List<EssentiaSourceRef> rawSources = EssentiaApi.findSources(
                level, origin, EssentiaSearch.nearby(clampedRange),
                ref -> isSourceLoaded(level, ref));
        List<ResolvedSource> sources = new ArrayList<>(rawSources.size());
        Set<EssentiaSourceRef> seenRefs = new HashSet<>();
        for (EssentiaSourceRef ref : rawSources) {
            if (!seenRefs.add(ref)) continue;
            ServerLevel targetLevel = resolveLoadedLevel(level, ref);
            if (targetLevel == null) continue;
            BlockEntity be = targetLevel.getBlockEntity(ref.position());
            if (be == null) continue;
            if (rsLoaded && RsBridge.isSameNetworkProvider(be, rsNetwork)) {
                continue;
            }
            Object resonantNet = rsLoaded ? RsBridge.resonantNetworkOf(be) : null;
            sources.add(new ResolvedSource(ref, resonantNet));
        }

        // 阶段 1：严格只读 SIMULATE，确认全部需求 100% 可满足
        Map<AspectId, Integer> localPlan = new LinkedHashMap<>();
        List<SourceDraw> sourcePlan = new ArrayList<>();
        Map<AspectId, Integer> bridgePlan = new LinkedHashMap<>();
        Map<Object, Map<AspectId, Long>> resonantPlannedByNetwork = new IdentityHashMap<>();

        for (Map.Entry<AspectId, Integer> req : normalized.entrySet()) {
            AspectId aspect = req.getKey();
            int remaining = req.getValue();

            if (localAspects != null && localDrainer != null) {
                int localHave = Math.max(0, localAspects.getOrDefault(aspect, 0));
                int takeLocal = Math.min(remaining, localHave);
                if (takeLocal > 0) {
                    localPlan.put(aspect, takeLocal);
                    remaining -= takeLocal;
                }
            }

            if (remaining > 0) {
                for (ResolvedSource source : sources) {
                    if (remaining <= 0) break;
                    int sim = EssentiaApi.extract(
                            level, source.ref(), aspect, remaining, EssentiaTransferMode.SIMULATE);
                    if (sim <= 0) continue;
                    int usable = sim;
                    if (source.resonantNetwork() != null) {
                        Map<AspectId, Long> netPlanned = resonantPlannedByNetwork.computeIfAbsent(
                                source.resonantNetwork(), ignored -> new LinkedHashMap<>());
                        long alreadyPlanned = netPlanned.getOrDefault(aspect, 0L);
                        int probeAmount = (int) Math.min(Integer.MAX_VALUE, (long) remaining + alreadyPlanned);
                        long netAvailable = EssentiaApi.extract(
                                level, source.ref(), aspect, probeAmount,
                                EssentiaTransferMode.SIMULATE);
                        long netRemaining = Math.max(0L, netAvailable - alreadyPlanned);
                        usable = (int) Math.min(usable, netRemaining);
                        if (usable > 0) {
                            netPlanned.put(aspect, SaturatingLongMath.add(alreadyPlanned, usable));
                        }
                    }
                    if (usable > 0) {
                        sourcePlan.add(new SourceDraw(source.ref(), aspect, usable));
                        remaining -= usable;
                    }
                }
            }

            if (remaining > 0 && rsLoaded && rsNetwork != null) {
                int simBridge = RsBridge.extract(rsNetwork, aspect, remaining, true);
                if (simBridge > 0) {
                    int takeBridge = Math.min(remaining, simBridge);
                    bridgePlan.put(aspect, takeBridge);
                    remaining -= takeBridge;
                }
            }

            if (remaining > 0) {
                return false;
            }
        }

        // 阶段 2：全量满足，执行实际扣减与源质光轨动画
        if (!localPlan.isEmpty() && localDrainer != null) {
            localDrainer.accept(Collections.unmodifiableMap(localPlan));
        }
        Vec3 targetPoint = Vec3.atCenterOf(origin);
        for (SourceDraw draw : sourcePlan) {
            EssentiaApi.extractWithTrail(
                    level, draw.ref(), draw.aspect(), draw.amount(),
                    EssentiaTransferMode.EXECUTE, targetPoint, DEFAULT_TRAIL_TICKS);
        }
        if (!bridgePlan.isEmpty() && rsLoaded && rsNetwork != null) {
            for (Map.Entry<AspectId, Integer> entry : bridgePlan.entrySet()) {
                RsBridge.extract(rsNetwork, entry.getKey(), entry.getValue(), false);
            }
        }
        return true;
    }

    private static boolean isRefinedStorageLoaded() {
        ModList modList = ModList.get();
        return modList != null && modList.isLoaded(ModIds.REFINED_STORAGE);
    }

    private static Map<AspectId, Integer> normalizeRequired(@Nullable Map<AspectId, Integer> required) {
        if (required == null || required.isEmpty()) return Map.of();
        Map<AspectId, Integer> normalized = new LinkedHashMap<>();
        for (Map.Entry<AspectId, Integer> entry : required.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                normalized.merge(entry.getKey(), entry.getValue(),
                        (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
            }
        }
        return normalized;
    }

    private static int clampRange(int range) {
        return Math.max(0, Math.min(range, EssentiaSearch.MAX_RANGE));
    }

    private static boolean isSourceLoaded(ServerLevel originLevel, EssentiaSourceRef ref) {
        return resolveLoadedLevel(originLevel, ref) != null;
    }

    @Nullable
    private static ServerLevel resolveLoadedLevel(ServerLevel originLevel, EssentiaSourceRef ref) {
        if (ref == null || ref.position() == null) return null;
        ServerLevel targetLevel = originLevel.dimension().equals(ref.dimension())
                ? originLevel
                : originLevel.getServer().getLevel(ref.dimension());
        if (targetLevel == null || !targetLevel.isLoaded(ref.position())) {
            return null;
        }
        return targetLevel;
    }

    /** 仅在 Refined Storage 已加载时才会触发类加载的隔离桥。 */
    private static final class RsBridge {
        private RsBridge() {}

        static boolean isSameNetworkProvider(BlockEntity be, @Nullable Object rsNetwork) {
            return TcThaumicStorageFluidBridge.isSameNetworkProviderObject(be, rsNetwork);
        }

        @Nullable
        static Object resonantNetworkOf(BlockEntity be) {
            return be instanceof TcResonantEssentiaJarBlockEntity jar ? jar.resolvedNetwork() : null;
        }

        static Map<AspectId, Long> scanNetwork(@Nullable Object rsNetwork) {
            return TcThaumicStorageFluidBridge.isEnabled()
                    ? TcThaumicStorageFluidBridge.scanNetworkObject(rsNetwork) : Map.of();
        }

        static int extract(@Nullable Object rsNetwork, AspectId aspect, int amount, boolean simulate) {
            return TcThaumicStorageFluidBridge.isEnabled()
                    ? TcThaumicStorageFluidBridge.extractObject(rsNetwork, aspect, amount, simulate) : 0;
        }
    }

    private record ResolvedSource(EssentiaSourceRef ref, @Nullable Object resonantNetwork) {}

    private record SourceDraw(EssentiaSourceRef ref, AspectId aspect, int amount) {}
}
