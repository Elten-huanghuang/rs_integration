package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GooseRigTest {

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
