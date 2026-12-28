package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.GooseBook;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GooseRigTest extends BootstrapTest {

    @Test
    void modelTooltipFollowsPersonalBookBeforeOpeningScreenAndClearsBetweenWorlds() {
        var chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");
        var cow = ResourceLocation.fromNamespaceAndPath("minecraft", "cow");
        var stack = new ItemStack(Items.PAPER);
        stack.getOrCreateTag().putString(MobModelDollItem.ENTITY_ID_TAG, chicken.toString());
        var original = stack.copy();
        var lines = new ArrayList<Component>();
        var active = new GooseState(true, false, 1, 2, 1, GooseState.AUTO, 0.5, 0.1, 0.1, 0.5);
        try {
            GooseClient.accept(active);
            GooseTooltip.appendModel(lines, stack);
            assertTrue(lines.isEmpty(), "图鉴未同步时不应误报未喂食");
            GooseClient.acceptBook(new GooseBook(Map.of(chicken, 0L, cow, 2L), false));
            GooseTooltip.appendModel(lines, stack);
            assertEquals("item.rs_integration.mob_model_doll.unfed",
                    ((TranslatableContents) lines.get(0).getContents()).getKey());
            lines.clear();
            GooseClient.acceptBook(new GooseBook(Map.of(chicken, 3L), true));
            GooseTooltip.appendModel(lines, stack);
            var fed = (TranslatableContents) lines.get(0).getContents();
            assertEquals("item.rs_integration.mob_model_doll.fed", fed.getKey());
            assertEquals(3L, fed.getArgs()[0]);
            assertEquals(2L, GooseClient.book().get(cow));
            assertTrue(ItemStack.matches(original, stack));
            lines.clear();
            GooseClient.acceptBook(new GooseBook(Map.of(cow, 2L), false));
            GooseTooltip.appendModel(lines, stack);
            assertTrue(lines.isEmpty(), "数据包移除的种类不应保留旧标记");
            GooseClient.accept(GooseState.OFF);
            GooseClient.accept(active);
            assertTrue(GooseClient.book().isEmpty());
        } finally {
            GooseClient.accept(GooseState.OFF);
        }
    }

    @Test
    void gooseCollectionIsVisibleWithoutAltAndNeverDuplicated() {
        var state = new GooseState(true, true, 1, 2, 1, GooseState.AUTO, 0.5, 0.1, 0.1, 0.5);
        for (boolean alt : new boolean[]{false, true}) {
            var lines = new ArrayList<Component>();
            GooseTooltip.append(lines, state, true, false, alt, true);
            assertEquals(1, lines.stream().filter(line -> line.getContents() instanceof TranslatableContents tr
                    && tr.getKey().equals("item.rs_integration.goose_doll.ability.feast")).count());
        }
    }

    @Test
    void rigLoadsFromNonGeckoLibPathWithNormalizedFaceUvs() {
        ClassLoader cl = getClass().getClassLoader();
        // 避免放在 assets/<mod>/animations/ 下被 GeckoLib 4 误解析导致启动崩溃
        assertNull(cl.getResource("assets/rs_integration/animations/goose.json"));
        assertNotNull(cl.getResource("assets/rs_integration/doll/goose.json"));

        for (DollDisplayStyle style : DollDisplayStyle.values()) {
            GooseRig rig = GooseRig.of(style);
            GooseRig.Part[] parts = rig.parts();
            assertTrue(parts.length > 0, () -> "Empty parts for " + style);
            boolean hasHead = false;
            for (GooseRig.Part part : parts) {
                if (part.head()) hasHead = true;
                assertEquals(6, part.uv().length);
                for (float[] faceUv : part.uv()) {
                    if (faceUv == null) continue;
                    assertEquals(4, faceUv.length);
                    for (float coord : faceUv) {
                        assertTrue(coord >= 0F && coord <= 1F, () -> "Unnormalized UV " + coord);
                    }
                }
            }
            assertTrue(hasHead, () -> "Missing Head part for " + style);
        }
    }

    @Test
    void poseReusesScratchBuffersAndProducesRigidOrthonormalRotations() {
        Matrix3f rot = new Matrix3f();
        Matrix3f prod = new Matrix3f();
        for (DollDisplayStyle style : DollDisplayStyle.values()) {
            GooseRig rig = GooseRig.of(style);
            for (GooseRig.Action action : GooseRig.Action.values()) {
                float duration = rig.duration(action);
                assertTrue(duration > 0F, () -> "Non-positive duration for " + style + "/" + action);
                assertNull(rig.pose(action, -1F));
                assertNull(rig.pose(action, duration));

                Matrix4f[] frameA = rig.pose(action, duration * 0.25F);
                assertNotNull(frameA);
                assertEquals(rig.parts().length, frameA.length);
                int animatedCount = 0;
                for (Matrix4f m : frameA) {
                    if (m == null) continue;
                    animatedCount++;
                    // 验证骨骼矩阵左上 3x3 为正交旋转阵（R^T * R = I），确保法线变换无需逆转置
                    rot.set(m);
                    rot.transpose(prod).mul(rot);
                    assertEquals(1F, prod.m00, 1e-4F);
                    assertEquals(1F, prod.m11, 1e-4F);
                    assertEquals(1F, prod.m22, 1e-4F);
                    assertEquals(0F, prod.m01, 1e-4F);
                    assertEquals(0F, prod.m02, 1e-4F);
                    assertEquals(0F, prod.m12, 1e-4F);
                }
                assertTrue(animatedCount > 0, () -> "No animated parts for " + style + "/" + action);

                Matrix4f[] frameB = rig.pose(action, duration * 0.5F);
                assertSame(frameA, frameB, "Expected pose() to reuse per-thread result buffer");
            }
        }
    }
}
