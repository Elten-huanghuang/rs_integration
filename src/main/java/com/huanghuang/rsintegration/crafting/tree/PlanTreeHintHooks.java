package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.registry.ModType;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** 合成树节点机器提示扩展点。 */
public final class PlanTreeHintHooks {
    private static final List<Function<ModType, List<String>>> PROVIDERS = new CopyOnWriteArrayList<>();

    private PlanTreeHintHooks() {}

    public static void register(Function<ModType, List<String>> provider) {
        Objects.requireNonNull(provider, "provider");
        if (!PROVIDERS.contains(provider)) PROVIDERS.add(provider);
    }

    public static List<String> tooltipKeys(@Nullable ModType type) {
        if (type == null || PROVIDERS.isEmpty()) return List.of();
        List<String> keys = null;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            List<String> provided = PROVIDERS.get(i).apply(type);
            if (provided != null && !provided.isEmpty()) {
                if (keys == null) keys = new ArrayList<>(provided.size());
                keys.addAll(provided);
            }
        }
        return keys == null ? List.of() : keys;
    }
}
