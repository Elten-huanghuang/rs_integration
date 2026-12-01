package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.List;

public record EmbersPlanInfo(
    @Nullable int[] code,
    // Components, not Strings: these are built server-side and rendered on the
    // client, which is the only side that can resolve item translation keys.
    @Nullable Component[] aspectNames,
    @Nullable Component[] inputNames,
    boolean canInfer,
    boolean codeFromCache
) {
    /** Placeholder for a pedestal slot whose ingredient could not be resolved. */
    private static final Component UNKNOWN_NAME = Component.literal("?");

    /** 仅构建界面展示；执行材料由配方适配器独立规划。 */
    @SuppressWarnings("unchecked")
    public static EmbersPlanInfo build(@Nullable ServerPlayer player, Recipe<?> recipe,
                                       @Nullable CraftStorageEndpoint endpoint,
                                       ResourceLocation recipeId,
                                       @Nullable String recipeModTypeId,
                                       boolean tabletBound) {
        if (!ModIds.ID_EMBERS_ALCHEMY.equals(recipeModTypeId)) {
            return new EmbersPlanInfo(null, null, null, false, false);
        }
        EmbersPlanInfo hidden = new EmbersPlanInfo(null, null, null, tabletBound, false);
        if (endpoint == null || player == null) return hidden;

        List<Ingredient> aspects = (List<Ingredient>) Reflect.getField(recipe, "aspects")
                .filter(List.class::isInstance).orElse(List.of());
        List<Ingredient> inputs = (List<Ingredient>) Reflect.getField(recipe, "inputs")
                .filter(List.class::isInstance).orElse(List.of());
        if (aspects.isEmpty() || inputs.isEmpty()) return hidden;

        long seed = player.serverLevel().getSeed();
        var savedData = KnownCodeSavedData.get(player.serverLevel());
        savedData.setWorldSeed(seed);
        int[] code = savedData.getCode(recipeId.toString());
        boolean codeFromCache = code != null && code.length == inputs.size()
                && Arrays.stream(code).allMatch(index -> index >= 0 && index < aspects.size());
        if (!codeFromCache) {
            if (!RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.get()) return hidden;
            List<Ingredient> calculated = EreAlchemyCalcDelegate.computeCode(recipe, seed);
            if (calculated.size() != inputs.size()) return hidden;
            code = calculated.stream().mapToInt(aspects::indexOf).toArray();
            if (Arrays.stream(code).anyMatch(index -> index < 0)) return hidden;
        }

        Component[] aspectNames = new Component[code.length];
        Component[] inputNames = new Component[code.length];
        for (int i = 0; i < code.length; i++) {
            aspectNames[i] = displayName(aspects.get(code[i]));
            inputNames[i] = displayName(inputs.get(i));
        }
        return new EmbersPlanInfo(code, aspectNames, inputNames, tabletBound, codeFromCache);
    }

    private static Component displayName(Ingredient ing) {
        ItemStack[] items = ing.getItems();
        return items.length == 0 || items[0].isEmpty() ? UNKNOWN_NAME : items[0].getHoverName();
    }
}
