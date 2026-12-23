package com.huanghuang.rsintegration.feature.doll.client;

import com.google.gson.Gson;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** R11: coordinates in model pixels, paths ordered from leaf to root, keys in 30 Hz units. */
final class GooseRig {
    enum Action { PET, FEED, JUMP }

    record Part(float[][] v, Map<String, float[]> f) {}
    private record Track(float[][] r, float[][] p) {}
    private record Model(String[] names, Map<String, float[]> piv, String[][] paths,
                         Map<String, Track>[] clips, Part[] parts) {}
    private static final GooseRig[] RIGS = load();
    private final Model model;
    private final float[] lengths = new float[3];
    private final boolean[] headParts;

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
                "/assets/rs_integration/animations/goose.json")), StandardCharsets.UTF_8)) {
            Model[] data = new Gson().fromJson(reader, Model[].class);
            GooseRig[] rigs = new GooseRig[data.length];
            for (int i = 0; i < rigs.length; ++i) rigs[i] = new GooseRig(data[i]);
            return rigs;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read goose animation", e);
        }
    }

    private GooseRig(Model model) {
        this.model = model;
        this.headParts = new boolean[model.names.length];
        for (int i = 0; i < model.names.length; i++) {
            this.headParts[i] = "Head".equals(model.names[i]);
        }
        for (int i = 0; i < lengths.length; i++) {
            for (Track track : model.clips[i].values()) {
                lengths[i] = Math.max(lengths[i], Math.max(end(track.r), end(track.p))) ;
            }
        }
    }

    private static float end(float[][] keys) {
        return keys == null ? 0 : keys[keys.length - 1][0];
    }

    Part[] parts() { return model.parts; }
    String name(int i) { return model.names[i]; }
    boolean isHead(int i) { return headParts[i]; }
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

    Matrix4f[] pose(Action action, float elapsed) {
        if (elapsed < 0 || elapsed >= duration(action)) return null;
        Map<String, Matrix4f> bones = new HashMap<>();
        Vector3f r = new Vector3f(), p = new Vector3f();
        for (var entry : model.clips[action.ordinal()].entrySet()) {
            float[] pivot = model.piv.get(entry.getKey());
            sample(entry.getValue().r, elapsed * 1.5F, r);
            sample(entry.getValue().p, elapsed * 1.5F, p);
            // Interpolate authored Euler angles before rotation to preserve full turns.
            r.mul((float) (Math.PI / 180));
            bones.put(entry.getKey(), new Matrix4f().translation(pivot[0] + p.x, pivot[1] + p.y, pivot[2] + p.z)
                    .rotateZYX(r.z, r.y, r.x).translate(-pivot[0], -pivot[1], -pivot[2]));
        }
        Matrix4f[] result = new Matrix4f[model.paths.length];
        for (int i = 0; i < result.length; ++i) {
            String[] path = model.paths[i];
            Matrix4f transform = result[i] = new Matrix4f();
            for (int j = path.length - 1; j >= 0; j--) {
                Matrix4f local = bones.get(path[j]);
                if (local != null) transform.mul(local);
            }
        }
        return result;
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
