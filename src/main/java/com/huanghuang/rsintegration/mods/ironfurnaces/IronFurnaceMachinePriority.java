package com.huanghuang.rsintegration.mods.ironfurnaces;

import com.huanghuang.rsintegration.crafting.loadbalancer.MachinePriorityRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;

import java.util.Comparator;
import java.util.Locale;

/** 稳定地按更多熔炉实际等级排序，保证优先使用更快的机器。 */
public final class IronFurnaceMachinePriority {
    private static final MachinePriorityRegistry.Policy POLICY = new MachinePriorityRegistry.Policy() {
        @Override public boolean hasPriority(String blockKey) { return IronFurnaceMachinePriority.hasPriority(blockKey); }
        @Override public int compare(BoundMachine left, BoundMachine right) { return IronFurnaceMachinePriority.compare(left, right); }
    };

    static {
        register();
    }

    private IronFurnaceMachinePriority() {}

    public static void register() {
        MachinePriorityRegistry.register(POLICY);
    }

    public static Comparator<BoundMachine> comparator() {
        return IronFurnaceMachinePriority::compare;
    }

    public static int compare(BoundMachine left, BoundMachine right) {
        int leftPriority = priority(left.blockKey());
        int rightPriority = priority(right.blockKey());
        // Return equality for unrelated machine types so Java's stable sort
        // preserves the existing binding order outside Iron Furnaces.
        if (leftPriority == 0 || rightPriority == 0) return 0;
        return Integer.compare(rightPriority, leftPriority);
    }

    public static boolean hasPriority(String blockKey) {
        return blockKey != null && blockKey.length() >= 13
                && (blockKey.charAt(0) == 'i' || blockKey.charAt(0) == 'I')
                && blockKey.regionMatches(true, 0, "ironfurnaces_", 0, 13);
    }

    static int priority(String blockKey) {
        if (!hasPriority(blockKey)) return 0;
        String key = blockKey.toLowerCase(Locale.ROOT);
        if (key.contains("rainbow")) return 10_000;
        if (key.contains("allthemodium")) return 9_000;
        if (key.contains("vibranium")) return 9_500;
        if (key.contains("unobtainium")) return 9_600;
        if (key.contains("million")) return 9_700;
        if (key.contains("obsidian")) return 7_500;
        if (key.contains("silver")) return 3_500;
        if (key.contains("netherite")) return 8_000;
        if (key.contains("diamond")) return 7_000;
        if (key.contains("emerald")) return 6_000;
        if (key.contains("gold")) return 5_000;
        if (key.contains("iron")) return 4_000;
        if (key.contains("copper")) return 3_000;
        if (key.contains("crystal")) return 2_000;
        if (key.contains("stone")) return 1_000;
        return 100;
    }
}
