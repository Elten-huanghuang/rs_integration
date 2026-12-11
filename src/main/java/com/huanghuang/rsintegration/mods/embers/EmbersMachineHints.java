package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.tree.PlanTreeHintHooks;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;

import javax.annotation.Nullable;
import java.util.List;

/** JEI、EMI 和递归树共享的余烬机器使用条件提示。 */
public final class EmbersMachineHints {
    static {
        register();
    }

    public static void register() {
        PlanTreeHintHooks.register(EmbersMachineHints::tooltipKeys);
    }

    private EmbersMachineHints() {}

    public static List<String> tooltipKeys(@Nullable ModType type) {
        if (type == null) return List.of();
        return switch (type.id()) {
            case ModIds.ID_EMBERS_MELTER -> List.of(
                    "rsi.embers_machine.hint.ember_melter",
                    "rsi.embers_machine.hint.fluid_storage",
                    "rsi.embers_machine.hint.output_pipe");
            case ModIds.ID_EMBERS_MIXER -> List.of(
                    "rsi.embers_machine.hint.ember_mixer",
                    "rsi.embers_machine.hint.fluid_storage",
                    "rsi.embers_machine.hint.output_pipe");
            case ModIds.ID_EMBERS_STAMPER -> List.of(
                    "rsi.embers_machine.hint.stamp",
                    "rsi.embers_machine.hint.direct_capture",
                    "rsi.embers_machine.hint.ember_stamper",
                    "rsi.embers_machine.hint.stamper_fluid");
            case ModIds.ID_EMBERS_MINI_BOILER -> List.of(
                    "rsi.embers_machine.hint.boiler_heat",
                    "rsi.embers_machine.hint.fluid_storage",
                    "rsi.embers_machine.hint.output_pipe");
            default -> List.of();
        };
    }
}
