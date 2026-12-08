package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.plan.client.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.client.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmithingRecipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 两个配方浏览器共用的合成目标选择入口。 */
public final class RecipeTargetPicker {
    private RecipeTargetPicker() {}

    /** 浏览器可以给锻造配方包装一份展示对象；优先取配方管理器里的真正配方。 */
    @Nullable
    public static Recipe<?> selectableRecipe(Recipe<?> shown, ResourceLocation id, RecipeManager recipes) {
        if (shown instanceof SmithingRecipe) {
            Recipe<?> canonical = recipes.byKey(id).orElse(null);
            if (canonical == null) {
                canonical = recipes.byKey(ResourceLocation.fromNamespaceAndPath(
                        id.getNamespace(), "smithing/" + id.getPath())).orElse(null);
            }
            if (canonical != null && DynamicTargetRecipeProvider.hasVariantSelection(canonical)) return canonical;
        }
        return DynamicTargetRecipeProvider.hasVariantSelection(shown) ? shown : null;
    }

    public static Runnable preview(Recipe<?> recipe, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            Supplier<List<ItemStack>> outputs) {
        return preview(recipe, recipeId, dimension, position, outputs, () -> ItemStack.EMPTY);
    }

    public static Runnable preview(Recipe<?> recipe, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            Supplier<List<ItemStack>> outputs, Supplier<ItemStack> selectedOutput) {
        return () -> {
            Minecraft client = Minecraft.getInstance();
            if (client.level == null || client.player == null) return;
            List<Variant> options;
            try {
                options = DynamicTargetRecipeProvider.displayVariants(recipe, client.level.registryAccess(),
                        outputs.get(), PlayerUtils.allCarriedStacks(client.player));
            } catch (RuntimeException failure) {
                RSIntegrationMod.LOGGER.debug("无法读取配方 {} 的成品选项", recipeId, failure);
                options = List.of();
            }
            Consumer<Variant> submit = option -> request(recipeId, dimension, position, option);
            if (options.size() == 1) {
                submit.accept(options.get(0));
                return;
            }
            ItemStack selected = selectedOutput.get();
            if (!selected.isEmpty()) {
                // 只有配方浏览器明确选中的成品才能跳过列表。轮播槽只是一个例子。
                var matching = options.stream()
                        .filter(option -> ItemStack.isSameItemSameTags(option.output(), selected))
                        .limit(2).toList();
                if (matching.size() == 1) {
                    submit.accept(matching.get(0));
                    return;
                }
            }
            client.setScreen(new RecipeTargetScreen(client.screen, options, submit));
        };
    }

    private static void request(ResourceLocation recipeId, @Nullable ResourceLocation dimension,
                                @Nullable BlockPos position, Variant option) {
        ItemStack base = option.base().isEmpty() ? null : option.base();
        ItemStack output = option.output();
        if (PlanBackgroundClient.openExisting(recipeId, base, output)) return;
        long requestId = PlanningRequestIds.next();
        var packet = ClientPlanningPreferences.apply(new GenericCraftPacket(recipeId, true, Map.of(),
                dimension, position, 1, false, base, output, requestId));
        PlanBackgroundClient.startPreview(requestId, packet.recipeId(), base, output);
        BatchCraftNetworkHandler.CHANNEL.sendToServer(packet);
    }

}
