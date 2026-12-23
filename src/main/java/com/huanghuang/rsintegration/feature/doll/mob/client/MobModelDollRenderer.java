package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.mob.MobModelDollItem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Renders a temporary, client-only entity instance for both item icons and placed figurine pedestals.
 * Instances are never added to the level or ticked, and the small LRU cache is discarded on level change
 * or resource reload.
 */
public final class MobModelDollRenderer extends BlockEntityWithoutLevelRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger("RSIntegration/MobModelDoll");
    private static final int CACHE_LIMIT = 256;
    private static final float ITEM_YAW = 25.0F;
    private static final ResourceLocation FALLBACK_TEXTURE = ResourceLocation.fromNamespaceAndPath(
            "rs_integration", "textures/item/mob_model_doll.png");

    private static Level cacheLevel;
    private static boolean rendering;
    private static final Map<ResourceLocation, Entity> ENTITIES = new LinkedHashMap<>(32, .75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ResourceLocation, Entity> eldest) {
            return size() > CACHE_LIMIT;
        }
    };
    private static final Map<ResourceLocation, Boolean> FAILED_ENTITIES = new LinkedHashMap<>(16, .75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ResourceLocation, Boolean> eldest) {
            return size() > 512;
        }
    };

    public MobModelDollRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(),
                Minecraft.getInstance().getEntityModels());
    }

    static void clearCache() {
        ENTITIES.clear();
        FAILED_ENTITIES.clear();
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
        if (renderEntity(minecraft, level, id, ITEM_YAW,
                entity -> MobModelPreview.pose(poses, entity.getBbWidth(), entity.getBbHeight()),
                buffers, packedLight)) {
            return;
        }
        drawFallback(poses, buffers, packedLight, packedOverlay);
    }

    /** Renders a placed miniature figurine standing on top of its pedestal (origin at pedestal center). */
    static void renderPlaced(@Nullable ResourceLocation id, DollDisplayStyle style, PoseStack poses,
                             MultiBufferSource buffers, int packedLight, int packedOverlay) {
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        if (rendering || id == null || level == null || !MobModelDollItem.isSupported(id)) {
            drawPlacedFallback(poses, buffers, packedLight, packedOverlay);
            return;
        }
        if (renderEntity(minecraft, level, id, 0.0F, entity -> {
            PoseStack preview = new PoseStack();
            preview.last().pose().set(poses.last().pose());
            preview.last().normal().set(poses.last().normal());
            float scale = MobModelPreview.scaleForBounds(entity.getBbWidth(), entity.getBbHeight()) * style.scale();
            float visibleHeight = Float.isFinite(entity.getBbHeight()) ? Math.max(0.0F, entity.getBbHeight()) * scale : 0.0F;
            if (style == DollDisplayStyle.UPSIDE_DOWN) {
                preview.translate(0.0F, visibleHeight, 0.0F);
                preview.mulPose(Axis.ZP.rotationDegrees(180.0F));
            }
            preview.scale(scale, scale, scale);
            return preview;
        }, buffers, packedLight)) {
            return;
        }
        drawPlacedFallback(poses, buffers, packedLight, packedOverlay);
    }

    private static boolean renderEntity(Minecraft minecraft, Level level, ResourceLocation id, float yaw,
                                        java.util.function.Function<Entity, PoseStack> poseBuilder,
                                        MultiBufferSource buffers, int packedLight) {
        if (cacheLevel != level) {
            clearCache();
            cacheLevel = level;
        }
        if (FAILED_ENTITIES.containsKey(id)) return false;
        rendering = true;
        try {
            Entity entity = ENTITIES.get(id);
            if (entity == null) {
                entity = create(id, level);
                if (entity == null) return false;
                ENTITIES.put(id, entity);
            }
            entity.tickCount = (int) (level.getGameTime() % 12_000L);
            applyYaw(entity, yaw);
            PoseStack preview = poseBuilder.apply(entity);
            // Render the model only. Dispatcher world shadows and debug boxes do not belong in a doll.
            minecraft.getEntityRenderDispatcher().getRenderer(entity).render(entity, yaw,
                    minecraft.getFrameTime(), preview, buffers, packedLight);
            return true;
        } catch (RuntimeException | LinkageError exception) {
            ENTITIES.remove(id);
            if (FAILED_ENTITIES.putIfAbsent(id, Boolean.TRUE) == null) {
                LOGGER.warn("Could not render mob model doll {}. Showing its fallback icon.", id, exception);
            }
        } finally {
            rendering = false;
        }
        return false;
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
    private static Entity create(ResourceLocation id, Level level) {
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        if (type == null) {
            logFailure(id, null);
            return null;
        }
        try {
            Entity entity = type.create(level);
            if (entity == null) {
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
