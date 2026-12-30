package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.crafting.tree.PlanTreeHintHooks;
import com.huanghuang.rsintegration.registry.ModType;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic hint registry for Create machines, wired to {@link PlanTreeHintHooks}.
 *
 * <p>Allows each Create sub-module ({@code .kinetic}, {@code .basin}, {@code .fluid},
 * {@code .deploy}, {@code .assembly}) to register its own machine tooltip lang keys
 * independently without touching a shared switch statement.</p>
 */
public final class CreateMachineHints {
    private static final Map<String, List<String>> HINTS = new ConcurrentHashMap<>();

    static {
        register();
    }

    private CreateMachineHints() {}

    /** Idempotently installs the Create hint provider in {@link PlanTreeHintHooks}. */
    public static void register() {
        PlanTreeHintHooks.register(CreateMachineHints::tooltipKeys);
    }

    public static void registerHints(String modTypeId, List<String> langKeys) {
        if (modTypeId == null || modTypeId.isBlank()) {
            throw new IllegalArgumentException("modTypeId must not be blank");
        }
        register();
        if (langKeys == null || langKeys.isEmpty()) {
            HINTS.remove(modTypeId);
            return;
        }
        List<String> cleaned = new ArrayList<>(langKeys.size());
        for (String key : langKeys) {
            if (key != null && !key.isBlank()) cleaned.add(key);
        }
        if (cleaned.isEmpty()) {
            HINTS.remove(modTypeId);
        } else {
            HINTS.put(modTypeId, List.copyOf(cleaned));
        }
    }

    public static void registerHints(String modTypeId, String... langKeys) {
        registerHints(modTypeId, langKeys == null ? List.of() : List.of(langKeys));
    }

    public static List<String> tooltipKeys(@Nullable ModType type) {
        return type == null ? List.of() : tooltipKeys(type.id());
    }

    public static List<String> tooltipKeys(@Nullable String modTypeId) {
        if (modTypeId == null || modTypeId.isBlank()) return List.of();
        return HINTS.getOrDefault(modTypeId, List.of());
    }

    public static Map<String, List<String>> snapshot() {
        return Map.copyOf(HINTS);
    }

    public static void clearForTesting() {
        HINTS.clear();
    }
}
