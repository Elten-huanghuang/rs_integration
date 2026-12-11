package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler.MachineBindingTarget;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Supplier;

/** Concise mod registration helper collapsing repeated RSModule delegate/handler/binding setup. */
public final class ModBootstrapSupport {
    private ModBootstrapSupport() {}

    public static boolean isLoaded(String modId) {
        return ModList.get().isLoaded(modId);
    }

    public static void registerMachine(String modId, ModType type, Supplier<IBatchDelegate> delegateFactory,
                                       ForgeConfigSpec.BooleanValue configFlag, List<String> blockClassNames,
                                       @Nullable String blockKeyPrefix, boolean supportsGui) {
        BatchDelegateRegistry.registerDelegate(type, delegateFactory);
        BindingEventHandler.registerTarget(new MachineBindingTarget(
                modId, type, configFlag, blockClassNames, blockKeyPrefix, supportsGui));
    }

    public static void registerHandler(ModRecipeHandler handler) {
        ModRecipeHandlers.register(handler);
    }
}
