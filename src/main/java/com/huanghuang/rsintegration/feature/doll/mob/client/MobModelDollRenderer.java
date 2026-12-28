package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToLongFunction;

/**
 * Renders a temporary, client-only entity instance for both item icons and placed figurine pedestals.
 * High-volume contexts (GUI, ground, item frames, distant pedestals) replay single-pass baked static 3D
 * meshes when available, while held items, nearby pedestals, and active showcase previews stay live.
 * Instances and baked meshes are discarded on level change, logout, or resource reload.
 */
public final class MobModelDollRenderer extends BlockEntityWithoutLevelRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger("RSIntegration/MobModelDoll");
    private static final int CACHE_LIMIT = 256;
    private static final int FAILED_CACHE_LIMIT = 512;
    /** Global heap budget across all cached baked static 3D meshes (item + placed variants). */
    static final long MAX_BAKED_MESH_BYTES = 24L * 1024L * 1024L;
    static final int MAX_BAKED_MESH_ENTRIES = 1024;
    private static final int PREVIEW_TICK_OFFSET = 100;
    private static final int MAX_EMPTY_PROBE_ATTEMPTS = 2;
    private static final float ITEM_YAW = 25.0F;
    private static final ResourceLocation FALLBACK_TEXTURE = ResourceLocation.fromNamespaceAndPath(
            "rs_integration", "textures/item/mob_model_doll.png");

    private static Level cacheLevel;
    private static boolean rendering;
    private static int liveItemPreviewDepth;
    private static final MobModelBoundsCollector BOUNDS_COLLECTOR = new MobModelBoundsCollector();
    private static final MobModelPreviewCache<CachedPreview> ENTITIES = new MobModelPreviewCache<>(CACHE_LIMIT, 4);
    private static final BakedMeshCache<BakedEntry> MESH_CACHE =
            new BakedMeshCache<>(MAX_BAKED_MESH_BYTES, MAX_BAKED_MESH_ENTRIES,
                    entry -> entry.mesh().estimatedBytes());
    private static final Map<ResourceLocation, Boolean> FAILED_ENTITIES = new LinkedHashMap<>(16, .75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ResourceLocation, Boolean> eldest) {
            return size() > FAILED_CACHE_LIMIT;
        }
    };
    private static final Map<MeshKey, Boolean> FAILED_MESHES = new LinkedHashMap<>(16, .75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<MeshKey, Boolean> eldest) {
            return size() > FAILED_CACHE_LIMIT;
        }
    };

    record MeshKey(ResourceLocation entityId, boolean placed) {}

    record BakedEntry(MobModelMesh mesh, MobModelPreview.Bounds bounds, float bbWidth, float bbHeight) {}

    private record ProbeOutcome(@Nullable MobModelPreview.Bounds bounds, @Nullable MobModelMesh mesh) {
        static final ProbeOutcome EMPTY = new ProbeOutcome(null, null);
    }

    /**
     * Access-order LRU cache bounded by both approximate heap bytes and entry count.
     * All mutations update {@code totalBytes} centrally so eviction/removal never drifts.
     */
    static final class BakedMeshCache<T> {
        private final long maxBytes;
        private final int maxEntries;
        private final ToLongFunction<T> sizeEstimator;
        private final LinkedHashMap<MeshKey, T> entries = new LinkedHashMap<>(64, 0.75F, true);
        private long totalBytes;

        BakedMeshCache(long maxBytes, int maxEntries, ToLongFunction<T> sizeEstimator) {
            this.maxBytes = Math.max(0L, maxBytes);
            this.maxEntries = Math.max(0, maxEntries);
            this.sizeEstimator = Objects.requireNonNull(sizeEstimator, "sizeEstimator");
        }

        @Nullable
        T get(MeshKey key) {
            return entries.get(key);
        }

        boolean put(MeshKey key, T value) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(value, "value");
            long bytes = sanitizedBytes(value);
            if (maxBytes <= 0L || maxEntries <= 0 || bytes > maxBytes) {
                remove(key);
                return false;
            }
            T previous = entries.remove(key);
            if (previous != null) {
                totalBytes -= sanitizedBytes(previous);
                if (totalBytes < 0L) totalBytes = 0L;
            }
            Iterator<Map.Entry<MeshKey, T>> iterator = entries.entrySet().iterator();
            while ((bytes > maxBytes - totalBytes || entries.size() >= maxEntries) && iterator.hasNext()) {
                T evicted = iterator.next().getValue();
                iterator.remove();
                totalBytes -= sanitizedBytes(evicted);
                if (totalBytes < 0L) totalBytes = 0L;
            }
            if (bytes > maxBytes - totalBytes || entries.size() >= maxEntries) {
                return false;
            }
            entries.put(key, value);
            totalBytes += bytes;
            return true;
        }

        @Nullable
        T remove(MeshKey key) {
            T removed = entries.remove(key);
            if (removed != null) {
                totalBytes -= sanitizedBytes(removed);
                if (totalBytes < 0L) totalBytes = 0L;
            }
            return removed;
        }

        void removeEntity(ResourceLocation id) {
            remove(new MeshKey(id, false));
            remove(new MeshKey(id, true));
        }

        void clear() {
            entries.clear();
            totalBytes = 0L;
        }

        long totalBytes() {
            return totalBytes;
        }

        int size() {
            return entries.size();
        }

        private long sanitizedBytes(T value) {
            long raw = sizeEstimator.applyAsLong(value);
            return Math.max(0L, raw);
        }
    }

    static final class CachedPreview {
        final Entity entity;
        @Nullable MobModelPreview.Bounds itemBounds;
        int itemProbeAttempts;
        long itemLastProbeTick = Long.MIN_VALUE;
        long itemLastRebakeTick = Long.MIN_VALUE;
        @Nullable MobModelPreview.Bounds placedBounds;
        int placedProbeAttempts;
        long placedLastProbeTick = Long.MIN_VALUE;
        long placedLastRebakeTick = Long.MIN_VALUE;

        CachedPreview(Entity entity) {
            this.entity = entity;
        }

        @Nullable
        MobModelPreview.Bounds bounds(boolean placed) {
            return placed ? placedBounds : itemBounds;
        }

        void setBounds(boolean placed, MobModelPreview.Bounds bounds) {
            if (placed) {
                placedBounds = bounds;
            } else {
                itemBounds = bounds;
            }
        }

        boolean canAttemptProbe(boolean placed, long gameTime) {
            if (placed) {
                return placedBounds == null
                        && placedProbeAttempts < MAX_EMPTY_PROBE_ATTEMPTS
                        && placedLastProbeTick != gameTime;
            }
            return itemBounds == null
                    && itemProbeAttempts < MAX_EMPTY_PROBE_ATTEMPTS
                    && itemLastProbeTick != gameTime;
        }

        void recordProbe(boolean placed, long gameTime, @Nullable MobModelPreview.Bounds bounds) {
            if (placed) {
                placedProbeAttempts++;
                placedLastProbeTick = gameTime;
                placedBounds = bounds;
            } else {
                itemProbeAttempts++;
                itemLastProbeTick = gameTime;
                itemBounds = bounds;
            }
        }

        boolean canRebakeMesh(boolean placed, long gameTime) {
            return placed ? placedLastRebakeTick != gameTime : itemLastRebakeTick != gameTime;
        }

        void recordRebakeAttempt(boolean placed, long gameTime) {
            if (placed) {
                placedLastRebakeTick = gameTime;
            } else {
                itemLastRebakeTick = gameTime;
            }
        }
    }

    public MobModelDollRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(),
                Minecraft.getInstance().getEntityModels());
    }

    /**
     * Forces live entity rendering for item previews inside a {@code try / finally} scope
     * (used by showcase UIs such as GooseBookScreen's rotating right-hand gallery).
     */
    public static void pushLiveItemPreview() {
        liveItemPreviewDepth++;
    }

    /** Ends a live-preview scope opened by {@link #pushLiveItemPreview()}. */
    public static void popLiveItemPreview() {
        if (liveItemPreviewDepth > 0) {
            liveItemPreviewDepth--;
        }
    }

    static boolean isLiveItemPreviewActive() {
        return liveItemPreviewDepth > 0;
    }

    static boolean shouldUseBakedMeshForItem(@Nullable ItemDisplayContext context, boolean forceLivePreview) {
        if (forceLivePreview || context == null) {
            return false;
        }
        return switch (context) {
            case GUI, GROUND, FIXED -> true;
            default -> false;
        };
    }

    static int resolveReplayOverlay(int packedOverlay) {
        return packedOverlay == 0 ? OverlayTexture.NO_OVERLAY : packedOverlay;
    }

    static void clearCache() {
        ENTITIES.clear();
        MESH_CACHE.clear();
        FAILED_ENTITIES.clear();
        FAILED_MESHES.clear();
        BOUNDS_COLLECTOR.reset();
        cacheLevel = null;
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack poses,
                             MultiBufferSource buffers, int packedLight, int packedOverlay) {
        ResourceLocation id = MobModelDollItem.typeId(stack);
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        if (rendering || id == null || level == null) {
            drawFallback(poses, buffers, packedLight, packedOverlay);
            return;
        }
        boolean preferBakedMesh = shouldUseBakedMeshForItem(context, isLiveItemPreviewActive());
        if (renderEntity(minecraft, level, id, ITEM_YAW, false, preferBakedMesh, null, poses,
                buffers, packedLight, packedOverlay)) {
            return;
        }
        drawFallback(poses, buffers, packedLight, packedOverlay);
    }

    /** Renders a placed miniature figurine standing on top of its pedestal (origin at pedestal center). */
    static void renderPlaced(@Nullable ResourceLocation id, DollDisplayStyle style, PoseStack poses,
                             MultiBufferSource buffers, int packedLight, int packedOverlay) {
        renderPlaced(id, style, false, poses, buffers, packedLight, packedOverlay);
    }

    /** Renders a placed miniature figurine, optionally replaying a baked static mesh for distant pedestals. */
    static void renderPlaced(@Nullable ResourceLocation id, DollDisplayStyle style, boolean preferBakedMesh,
                             PoseStack poses, MultiBufferSource buffers, int packedLight, int packedOverlay) {
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        if (rendering || id == null || level == null || !MobModelDollItem.isSupported(id)) {
            drawPlacedFallback(poses, buffers, packedLight, packedOverlay);
            return;
        }
        if (renderEntity(minecraft, level, id, 0.0F, true, preferBakedMesh, style, poses,
                buffers, packedLight, packedOverlay)) {
            return;
        }
        drawPlacedFallback(poses, buffers, packedLight, packedOverlay);
    }

    private static boolean renderEntity(Minecraft minecraft, Level level, ResourceLocation id, float yaw,
                                        boolean placed, boolean preferBakedMesh,
                                        @Nullable DollDisplayStyle style, PoseStack poses,
                                        MultiBufferSource buffers, int packedLight, int packedOverlay) {
        if (cacheLevel != level) {
            clearCache();
            cacheLevel = level;
        }
        if (FAILED_ENTITIES.containsKey(id)) return false;
        int replayOverlay = resolveReplayOverlay(packedOverlay);
        rendering = true;
        try {
            MeshKey meshKey = preferBakedMesh ? new MeshKey(id, placed) : null;
            if (meshKey != null) {
                BakedEntry baked = MESH_CACHE.get(meshKey);
                if (baked != null) {
                    PoseStack preview = buildPreviewPose(poses, baked.bounds(), baked.bbWidth(), baked.bbHeight(), placed, style);
                    if (tryReplayMesh(meshKey, baked.mesh(), preview, buffers, packedLight, replayOverlay, MESH_CACHE, FAILED_MESHES)) {
                        return true;
                    }
                }
            }

            long gameTime = level.getGameTime();
            CachedPreview cached = ENTITIES.get(id, gameTime, () -> createPreview(id, level));
            if (cached == null) return false;
            Entity entity = cached.entity;
            entity.tickCount = PREVIEW_TICK_OFFSET + Math.floorMod(gameTime, 12_000);
            applyYaw(entity, yaw);
            float partialTick = minecraft.getFrameTime();
            EntityRenderer<? super Entity> renderer = minecraft.getEntityRenderDispatcher().getRenderer(entity);

            MobModelPreview.Bounds measured = cached.bounds(placed);
            MobModelMesh freshlyBaked = null;
            MeshKey probeKey = null;
            if (measured == null) {
                probeKey = meshKey != null ? meshKey : new MeshKey(id, placed);
                BakedEntry existingBaked = preferBakedMesh ? null : MESH_CACHE.get(probeKey);
                if (existingBaked != null) {
                    measured = existingBaked.bounds();
                    cached.setBounds(placed, measured);
                } else if (cached.canAttemptProbe(placed, gameTime)) {
                    boolean captureMesh = !FAILED_MESHES.containsKey(probeKey);
                    ProbeOutcome outcome = probe(renderer, entity, yaw, captureMesh);
                    cached.recordProbe(placed, gameTime, outcome.bounds());
                    measured = outcome.bounds();
                    if (measured != null && captureMesh) {
                        freshlyBaked = cacheBakedMesh(probeKey, outcome.mesh(), measured,
                                entity.getBbWidth(), entity.getBbHeight(), MESH_CACHE, FAILED_MESHES);
                    }
                }
            } else if (shouldRebakeEvictedMesh(preferBakedMesh, meshKey, cached, placed, gameTime, FAILED_MESHES)) {
                // MESH_CACHE 因全局字节/条目上限淘汰后，允许按需重烘静态网格（每刻最多一次），避免永久退化回实时渲染。
                probeKey = meshKey;
                cached.recordRebakeAttempt(placed, gameTime);
                ProbeOutcome outcome = probe(renderer, entity, yaw, true);
                MobModelPreview.Bounds effectiveBounds = outcome.bounds() != null ? outcome.bounds() : measured;
                if (outcome.bounds() != null) {
                    measured = outcome.bounds();
                    cached.setBounds(placed, measured);
                }
                freshlyBaked = cacheBakedMesh(probeKey, outcome.mesh(), effectiveBounds,
                        entity.getBbWidth(), entity.getBbHeight(), MESH_CACHE, FAILED_MESHES);
            }

            MobModelPreview.Bounds bounds = MobModelPreview.resolveBounds(
                    measured, entity.getBbWidth(), entity.getBbHeight(),
                    measured == null ? safeCullingBox(entity) : null);
            PoseStack preview = buildPreviewPose(poses, bounds, entity.getBbWidth(), entity.getBbHeight(), placed, style);
            if (preferBakedMesh && freshlyBaked != null) {
                MeshKey replayKey = probeKey != null ? probeKey : new MeshKey(id, placed);
                if (tryReplayMesh(replayKey, freshlyBaked, preview, buffers, packedLight, replayOverlay, MESH_CACHE, FAILED_MESHES)) {
                    return true;
                }
                preview = buildPreviewPose(poses, bounds, entity.getBbWidth(), entity.getBbHeight(), placed, style);
            }
            // Render the model only. Dispatcher world shadows and debug boxes do not belong in a doll.
            renderer.render(entity, yaw, partialTick, preview, buffers, packedLight);
            return true;
        } catch (RuntimeException | LinkageError exception) {
            ENTITIES.remove(id);
            MESH_CACHE.removeEntity(id);
            if (FAILED_ENTITIES.putIfAbsent(id, Boolean.TRUE) == null) {
                LOGGER.warn("Could not render mob model doll {}. Showing its fallback icon.", id, exception);
            }
        } finally {
            rendering = false;
        }
        return false;
    }

    private static PoseStack buildPreviewPose(PoseStack source, MobModelPreview.Bounds bounds,
                                              double bbWidth, double bbHeight,
                                              boolean placed, @Nullable DollDisplayStyle style) {
        return placed
                ? MobModelPreview.placedPose(source, bounds, bbWidth, bbHeight,
                        style != null ? style : DollDisplayStyle.NORMAL)
                : MobModelPreview.itemPose(source, bounds, bbWidth, bbHeight);
    }

    static boolean tryReplayMesh(MeshKey key, MobModelMesh mesh, PoseStack preview,
                                 MultiBufferSource buffers, int packedLight, int packedOverlay,
                                 BakedMeshCache<?> meshCache, Map<MeshKey, Boolean> failedMeshes) {
        try {
            mesh.render(preview, buffers, packedLight, packedOverlay);
            return true;
        } catch (RuntimeException | LinkageError exception) {
            meshCache.remove(key);
            if (failedMeshes.putIfAbsent(key, Boolean.TRUE) == null) {
                LOGGER.warn("Could not replay baked mesh for mob model doll {} (placed={}). Falling back to live render.",
                        key.entityId(), key.placed(), exception);
            }
            return false;
        }
    }

    static boolean shouldRebakeEvictedMesh(boolean preferBakedMesh, @Nullable MeshKey meshKey,
                                           CachedPreview cached, boolean placed, long gameTime,
                                           Map<MeshKey, Boolean> failedMeshes) {
        return preferBakedMesh
                && meshKey != null
                && !failedMeshes.containsKey(meshKey)
                && cached.canRebakeMesh(placed, gameTime);
    }

    @Nullable
    static MobModelMesh cacheBakedMesh(MeshKey key, @Nullable MobModelMesh mesh, MobModelPreview.Bounds bounds,
                                       float bbWidth, float bbHeight,
                                       BakedMeshCache<BakedEntry> meshCache, Map<MeshKey, Boolean> failedMeshes) {
        if (mesh == null) {
            failedMeshes.putIfAbsent(key, Boolean.TRUE);
            return null;
        }
        BakedEntry entry = new BakedEntry(mesh, bounds, bbWidth, bbHeight);
        if (meshCache.put(key, entry)) {
            return mesh;
        }
        failedMeshes.putIfAbsent(key, Boolean.TRUE);
        return null;
    }

    private static ProbeOutcome probe(EntityRenderer<? super Entity> renderer, Entity entity,
                                      float yaw, boolean captureMesh) {
        int previousTickCount = entity.tickCount;
        // 探测与静态网格烘焙固定在确定性时间帧，避免随首次探测时刻定格在动画极值姿态。
        entity.tickCount = PREVIEW_TICK_OFFSET;
        BOUNDS_COLLECTOR.reset(captureMesh);
        try {
            renderer.render(entity, yaw, 0.0F, new PoseStack(), BOUNDS_COLLECTOR,
                    MobModelBoundsCollector.PROBE_LIGHT);
            MobModelPreview.Bounds bounds = BOUNDS_COLLECTOR.build();
            MobModelMesh mesh = bounds != null ? BOUNDS_COLLECTOR.buildMesh() : null;
            return new ProbeOutcome(bounds, mesh);
        } catch (RuntimeException | LinkageError ignored) {
            return ProbeOutcome.EMPTY;
        } finally {
            entity.tickCount = previousTickCount;
            BOUNDS_COLLECTOR.reset();
        }
    }

    @Nullable
    private static AABB safeCullingBox(Entity entity) {
        try {
            return entity.getBoundingBoxForCulling();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static void applyYaw(Entity entity, float yaw) {
        entity.setYRot(yaw);
        entity.yRotO = yaw;
        if (entity instanceof LivingEntity living) {
            living.setYBodyRot(yaw);
            living.setYHeadRot(yaw);
            living.yBodyRotO = yaw;
            living.yHeadRotO = yaw;
        }
    }

    @Nullable
    private static CachedPreview createPreview(ResourceLocation id, Level level) {
        Entity entity = create(id, level);
        return entity == null ? null : new CachedPreview(entity);
    }

    @Nullable
    private static Entity create(ResourceLocation id, Level level) {
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        if (type == null) {
            logFailure(id, null);
            return null;
        }
        try {
            Entity entity = type.create(level);
            // 即使模组错误地给特效注册了生物属性，也不把它交给实体渲染器。
            if (!(entity instanceof LivingEntity)) {
                logFailure(id, null);
                return null;
            }
            entity.setNoGravity(true);
            if (entity instanceof Mob mob) mob.setNoAi(true);
            applyYaw(entity, ITEM_YAW);
            return entity;
        } catch (RuntimeException | LinkageError exception) {
            logFailure(id, exception);
            return null;
        }
    }

    private static void logFailure(ResourceLocation id, @Nullable Throwable exception) {
        if (FAILED_ENTITIES.putIfAbsent(id, Boolean.TRUE) == null) {
            if (exception == null) LOGGER.warn("Could not create preview instance for mob model doll {}. Showing its fallback icon.", id);
            else LOGGER.warn("Could not create preview instance for mob model doll {}. Showing its fallback icon.", id, exception);
        }
    }

    private static void drawPlacedFallback(PoseStack poses, MultiBufferSource buffers,
                                           int packedLight, int packedOverlay) {
        poses.pushPose();
        poses.translate(-0.28F, 0.04F, 0.0F);
        poses.scale(0.56F, 0.56F, 0.56F);
        PoseStack.Pose pose = poses.last();
        VertexConsumer vertices = buffers.getBuffer(RenderType.entityCutoutNoCull(FALLBACK_TEXTURE));
        quadVertex(vertices, pose, packedLight, packedOverlay, 0F, 0F, 0F, 0F, 1F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 1F, 0F, 0F, 1F, 1F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 1F, 1F, 0F, 1F, 0F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 0F, 1F, 0F, 0F, 0F);
        poses.popPose();
    }

    private static void drawFallback(PoseStack poses, MultiBufferSource buffers,
                                     int packedLight, int packedOverlay) {
        PoseStack.Pose pose = poses.last();
        VertexConsumer vertices = buffers.getBuffer(RenderType.entityCutoutNoCull(FALLBACK_TEXTURE));
        quadVertex(vertices, pose, packedLight, packedOverlay, 0F, 0F, 0.5F, 0F, 1F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 1F, 0F, 0.5F, 1F, 1F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 1F, 1F, 0.5F, 1F, 0F);
        quadVertex(vertices, pose, packedLight, packedOverlay, 0F, 1F, 0.5F, 0F, 0F);
    }

    private static void quadVertex(VertexConsumer vertices, PoseStack.Pose pose,
                                   int light, int overlay, float x, float y, float z, float u, float v) {
        vertices.vertex(pose.pose(), x, y, z).color(255, 255, 255, 255).uv(u, v)
                .overlayCoords(overlay).uv2(light).normal(pose.normal(), 0F, 0F, 1F).endVertex();
    }
}
