package com.huanghuang.rsintegration.magic;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;

import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * 把已支持机器的配方费用统一投影成不可变魔法资源费用。
 *
 * <p>Botania Mana 与 Goety 灵魂可以由共振方块绑定的 RS 网络承担；Ars Source
 * 继续使用原生 Source 网络，避免在缺少对应原生入口时吞掉能量。</p>
 */
public final class MagicResourceCostCatalog {
    private static volatile ToIntFunction<Recipe<?>> ritualSoulCostProvider = recipe -> 0;

    private MagicResourceCostCatalog() {}

    public static void registerRitualSoulCostProvider(ToIntFunction<Recipe<?>> provider) {
        if (provider != null) ritualSoulCostProvider = provider;
    }

    public static List<MagicResourceCost> costsFor(@Nullable Recipe<?> recipe) {
        if (recipe == null) return List.of();
        List<MagicResourceCost> costs = new ArrayList<>(1);
        add(costs, MagicResourceKind.MANA, botaniaManaCost(recipe));
        add(costs, MagicResourceKind.SOUL, goetyRitualSoulCost(recipe));
        return MagicResourceCost.merge(costs);
    }

    public static int botaniaManaCost(Recipe<?> recipe) {
        int cost = botaniaInt(recipe, "vazkii.botania.api.recipe.ManaInfusionRecipe", "getManaToConsume");
        if (cost >= 0) return cost;
        cost = botaniaInt(recipe, "vazkii.botania.api.recipe.RunicAltarRecipe", "getManaUsage");
        if (cost >= 0) return cost;
        cost = botaniaInt(recipe, "vazkii.botania.api.recipe.TerrestrialAgglomerationRecipe", "getMana");
        if (cost >= 0) return cost;
        cost = botaniaInt(recipe, "vazkii.botania.api.recipe.BotanicalBreweryRecipe", "getManaUsage");
        if (cost >= 0) return cost;
        cost = botaniaInt(recipe, "mythicbotany.infuser.InfuserRecipe", "getManaUsage");
        return Math.max(0, cost);
    }

    public static int goetyRitualSoulCost(Recipe<?> recipe) {
        return Math.max(0, ritualSoulCostProvider.applyAsInt(recipe));
    }

    private static int botaniaInt(Object recipe, String typeName, String methodName) {
        if (!implementsNamedType(recipe, typeName)) return -1;
        try {
            Object value = recipe.getClass().getMethod(methodName).invoke(recipe);
            return value instanceof Number number ? Math.max(0, number.intValue()) : 0;
        } catch (ReflectiveOperationException exception) {
            return 0;
        }
    }

    private static boolean implementsNamedType(Object value, String typeName) {
        if (value == null) return false;
        for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals(typeName)) return true;
            for (Class<?> contract : type.getInterfaces()) {
                if (namedInterface(contract, typeName)) return true;
            }
        }
        return false;
    }

    private static boolean namedInterface(Class<?> type, String typeName) {
        if (type.getName().equals(typeName)) return true;
        for (Class<?> parent : type.getInterfaces()) {
            if (namedInterface(parent, typeName)) return true;
        }
        return false;
    }

    private static void add(List<MagicResourceCost> costs,
                            MagicResourceKind kind, int amount) {
        if (amount > 0) costs.add(new MagicResourceCost(kind, amount));
    }
}
