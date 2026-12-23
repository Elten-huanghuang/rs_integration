package com.huanghuang.rsintegration.feature.doll.client;

import com.google.gson.Gson;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** R11: coordinates in model pixels, paths ordered from leaf to root, keys in 30 Hz units. */
final class GooseRig {
    enum Action { PET, FEED, JUMP }

    static final float INV_TEX = 1F / 64F;
    private static final String[] FACE_NAMES = {"north", "south", "west", "east", "up", "down"};
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    record Part(float[][] v, float[][] uv, boolean head) {}
    private record RawPart(float[][] v, Map<String, float[]> f) {}
    private record Track(float[][] r, float[][] p) {}
    private record RawModel(String[] names, Map<String, float[]> piv, String[][] paths,
                            Map<String, Track>[] clips, RawPart[] parts) {}
    private record ClipBone(int boneIndex, float[][] r, float[][] p) {}

    private static final class Scratch {
        final Matrix4f[] boneMats;
        final boolean[] activeBones;
        final Matrix4f[] partMats;
        final Matrix4f[] result;
        final Vector3f r = new Vector3f();
        final Vector3f p = new Vector3f();

        Scratch(int boneCount, int partCount) {
            boneMats = new Matrix4f[boneCount];
            for (int i = 0; i < boneCount; i++) boneMats[i] = new Matrix4f();
            activeBones = new boolean[boneCount];
            partMats = new Matrix4f[partCount];
            for (int i = 0; i < partCount; i++) partMats[i] = new Matrix4f();
            result = new Matrix4f[partCount];
        }
    }

    private static final GooseRig[] RIGS = load();
    private final Part[] parts;
    private final float[][] pivots;
    private final int[][] partPaths;
    private final ClipBone[][] clips;
    private final float[] lengths = new float[3];
    private final ThreadLocal<Scratch> scratch;

    static GooseRig of(DollDisplayStyle style) {
        return RIGS[switch (style) {
            case NORMAL -> 0;
            case UPSIDE_DOWN -> 1;
            case MINI -> 2;
            case BIG -> 3;
        }];
    }

    private static GooseRig[] load() {
        try (var reader = new InputStreamReader(Objects.requireNonNull(GooseRig.class.getResourceAsStream(
                "/assets/rs_integration/doll/goose.json")), StandardCharsets.UTF_8)) {
            RawModel[] data = new Gson().fromJson(reader, RawModel[].class);
            GooseRig[] rigs = new GooseRig[data.length];
            for (int i = 0; i < rigs.length; ++i) rigs[i] = new GooseRig(data[i]);
            return rigs;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read goose animation", e);
        }
    }

    private GooseRig(RawModel raw) {
        // 预展平 6 面 UV 并按纹理尺寸归一化，避免渲染热路径按字符串查 HashMap
        this.parts = new Part[raw.parts.length];
        for (int i = 0; i < raw.parts.length; i++) {
            RawPart rp = raw.parts[i];
            float[][] uv = new float[FACE_NAMES.length][];
            if (rp.f != null) {
                for (int f = 0; f < FACE_NAMES.length; f++) {
                    float[] rawUv = rp.f.get(FACE_NAMES[f]);
                    if (rawUv != null && rawUv.length >= 4) {
                        uv[f] = new float[]{
                                rawUv[0] * INV_TEX, rawUv[1] * INV_TEX,
                                rawUv[2] * INV_TEX, rawUv[3] * INV_TEX
                        };
                    }
                }
            }
            boolean isHead = i < raw.names.length && "Head".equals(raw.names[i]);
            this.parts[i] = new Part(rp.v, uv, isHead);
        }

        // 将骨骼名预映射为连续下标，消除动画帧内的 HashMap 构建与查找
        Map<String, Integer> boneIndexMap = new HashMap<>();
        List<float[]> pivotList = new ArrayList<>();
        if (raw.piv != null) {
            for (var entry : raw.piv.entrySet()) {
                boneIndexMap.put(entry.getKey(), pivotList.size());
                pivotList.add(entry.getValue());
            }
        }
        this.pivots = pivotList.toArray(float[][]::new);

        // 预反转部件骨骼路径为 root -> leaf 顺序并过滤无枢轴骨骼
        this.partPaths = new int[raw.paths.length][];
        for (int i = 0; i < raw.paths.length; i++) {
            String[] path = raw.paths[i];
            int count = 0;
            for (String name : path) {
                if (boneIndexMap.containsKey(name)) count++;
            }
            int[] indices = new int[count];
            int k = 0;
            for (int j = path.length - 1; j >= 0; j--) {
                Integer idx = boneIndexMap.get(path[j]);
                if (idx != null) indices[k++] = idx;
            }
            this.partPaths[i] = indices;
        }

        this.clips = new ClipBone[lengths.length][];
        for (int i = 0; i < lengths.length; i++) {
            List<ClipBone> list = new ArrayList<>();
            for (var entry : raw.clips[i].entrySet()) {
                Integer idx = boneIndexMap.get(entry.getKey());
                Track track = entry.getValue();
                if (idx == null || track == null) continue;
                list.add(new ClipBone(idx, track.r, track.p));
                lengths[i] = Math.max(lengths[i], Math.max(end(track.r), end(track.p)));
            }
            this.clips[i] = list.toArray(ClipBone[]::new);
        }

        int boneCount = this.pivots.length;
        int partCount = this.parts.length;
        this.scratch = ThreadLocal.withInitial(() -> new Scratch(boneCount, partCount));
    }

    private static float end(float[][] keys) {
        return keys == null ? 0 : keys[keys.length - 1][0];
    }

    Part[] parts() { return parts; }
    float duration(Action action) { return lengths[action.ordinal()] / 1.5F; }

    private static void sample(float[][] keys, float at, Vector3f out) {
        if (keys == null) {
            out.zero();
            return;
        }
        int lo = 0, hi = keys.length - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (at > keys[mid][0]) lo = mid;
            else hi = mid;
        }
        float[] a = keys[lo], b = keys[hi];
        float t = lo == hi ? 0 : Math.max(0, Math.min(1, (at - a[0]) / (b[0] - a[0])));
        out.set(a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t, a[3] + (b[3] - a[3]) * t);
    }

    /** 返回复用的部件变换数组（元素为 null 表示该部件本帧无骨骼位移），调用方不可跨帧持有。 */
    Matrix4f[] pose(Action action, float elapsed) {
        if (elapsed < 0 || elapsed >= duration(action)) return null;
        Scratch s = scratch.get();
        Arrays.fill(s.activeBones, false);
        float at = elapsed * 1.5F;
        Vector3f r = s.r, p = s.p;
        for (ClipBone clipBone : clips[action.ordinal()]) {
            int idx = clipBone.boneIndex;
            float[] pivot = pivots[idx];
            sample(clipBone.r, at, r);
            sample(clipBone.p, at, p);
            // Interpolate authored Euler angles before rotation to preserve full turns.
            r.mul(DEG_TO_RAD);
            s.boneMats[idx].translation(pivot[0] + p.x, pivot[1] + p.y, pivot[2] + p.z)
                    .rotateZYX(r.z, r.y, r.x).translate(-pivot[0], -pivot[1], -pivot[2]);
            s.activeBones[idx] = true;
        }
        for (int i = 0; i < partPaths.length; ++i) {
            int[] path = partPaths[i];
            Matrix4f transform = null;
            for (int boneIdx : path) {
                if (s.activeBones[boneIdx]) {
                    if (transform == null) {
                        transform = s.partMats[i].set(s.boneMats[boneIdx]);
                    } else {
                        transform.mul(s.boneMats[boneIdx]);
                    }
                }
            }
            s.result[i] = transform;
        }
        return s.result;
    }

    boolean eyesOpen(Action action, float t) {
        if (this == of(DollDisplayStyle.MINI)) {
            return switch (action) {
                case PET -> t > .19F && t < .84F;
                case FEED -> t > .19F && t < .76F;
                case JUMP -> t > .49F && t < .74F;
            };
        }
        return switch (action) {
            case PET -> this == of(DollDisplayStyle.UPSIDE_DOWN) || t <= .21F || t >= .59F;
            case FEED -> t <= .46F || t >= .69F;
            case JUMP -> t <= .62F || t >= .71F;
        };
    }
}
