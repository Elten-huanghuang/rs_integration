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

/** Concise declarative registration helpers for {@code *RSModule} classes. */
public final class ModBootstrapSupport {
    private ModBootstrapSupport() {}

    public static boolean isLoaded(String modId) { return ModList.get().isLoaded(modId); }

    public static String[] s(String... values) { return values; }

    public static String[][] singles(String... values) {
        String[][] out = new String[values.length][];
        for (int i = 0; i < values.length; i++) out[i] = new String[]{ values[i] };
        return out;
    }

    public static String[][] pairs(String... flat) {
        String[][] out = new String[flat.length / 2][];
        for (int i = 0; i < out.length; i++) out[i] = new String[]{ flat[i * 2], flat[i * 2 + 1] };
        return out;
    }

    public static ModType type(String id, String[] recipePrefixes, String[] keywords, String[] blockPrefixes,
                               Supplier<IBatchDelegate> factory) {
        return BatchDelegateRegistry.register(id, recipePrefixes, keywords, blockPrefixes, factory);
    }

    public static ModType type(String id, String[] recipePrefixes, String[] keywords,
                               Supplier<IBatchDelegate> factory) {
        return BatchDelegateRegistry.register(id, recipePrefixes, keywords, new String[]{ id }, factory);
    }

    public static ModType typeJei(String id, String[] recipePrefixes, String[] keywords, String[] blockPrefixes,
                                  Supplier<IBatchDelegate> factory,
                                  @Nullable String[][] jeiCategories, @Nullable String[][] jeiClasses) {
        ModType t = BatchDelegateRegistry.register(id, recipePrefixes, keywords, blockPrefixes, factory);
        ModType.configureJei(id, jeiCategories, jeiClasses);
        return t;
    }

    public static ModType typeJei(String id, String[] recipePrefixes, String[] keywords,
                                  Supplier<IBatchDelegate> factory,
                                  @Nullable String[][] jeiCategories, @Nullable String[][] jeiClasses) {
        return typeJei(id, recipePrefixes, keywords, new String[]{ id }, factory, jeiCategories, jeiClasses);
    }

    public static void bind(String modId, String typeId, ForgeConfigSpec.BooleanValue flag,
                            List<String> blockClasses, String prefix, boolean hasGui) {
        BindingEventHandler.registerTarget(new MachineBindingTarget(
                modId, ModType.byId(typeId), flag, blockClasses, prefix, hasGui));
    }

    public static void bind(String modId, String typeId, ForgeConfigSpec.BooleanValue flag,
                            String blockClass, boolean hasGui) {
        bind(modId, typeId, flag, List.of(blockClass), typeId, hasGui);
    }

    public static void bindIds(String modId, String typeId, ForgeConfigSpec.BooleanValue flag,
                               List<String> blockClasses, List<String> blockIds, String prefix, boolean hasGui) {
        BindingEventHandler.registerTarget(new MachineBindingTarget(
                modId, ModType.byId(typeId), flag, blockClasses, blockIds, prefix, hasGui));
    }

    public static void bindIds(String modId, String typeId, ForgeConfigSpec.BooleanValue flag,
                               List<String> blockIds, boolean hasGui) {
        bindIds(modId, typeId, flag, List.of(), blockIds, typeId, hasGui);
    }

    public static void registerMachine(String modId, ModType type, Supplier<IBatchDelegate> delegateFactory,
                                       ForgeConfigSpec.BooleanValue configFlag, List<String> blockClassNames,
                                       @Nullable String blockKeyPrefix, boolean supportsGui) {
        BatchDelegateRegistry.registerDelegate(type, delegateFactory);
        BindingEventHandler.registerTarget(new MachineBindingTarget(
                modId, type, configFlag, blockClassNames, blockKeyPrefix, supportsGui));
    }

    public static void registerHandler(ModRecipeHandler handler) { ModRecipeHandlers.register(handler); }
}
