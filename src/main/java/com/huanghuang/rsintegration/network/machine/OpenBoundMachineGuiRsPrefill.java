package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.ISmithingRecipeAccessor;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.mods.vanilla.BrickFurnaceCompat;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineFamily;
import com.huanghuang.rsintegration.mods.vanilla.VanillaFurnaceFuelPolicy;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 仅在安装 RS 时加载的远程机器自动预填料助手，避免纯 BD 环境链接 RS 类。 */
public final class OpenBoundMachineGuiRsPrefill {
    private static final Field LIT_TIME = resolveLitTimeField();

    private OpenBoundMachineGuiRsPrefill() {}

    private static Field resolveLitTimeField() {
        for (String name : new String[]{"litTime", "f_58315_"}) {
            try {
                Field f = AbstractFurnaceBlockEntity.class.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        RsiCore.LOGGER.warn("[RSI-Prefill] litTime field not found — fuel prefill may over-supply");
        return null;
    }

    static void prefillMachine(ServerPlayer player, ResourceKey<Level> dimKey,
                               BlockPos pos, ResourceLocation recipeId) {
        var levelOpt = player.server.getLevel(dimKey);
        if (levelOpt == null) return;
        if (!levelOpt.hasChunkAt(pos)) {
            CraftChatNotifier.sendError(player, "rsi.error.chunk_unloaded");
            return;
        }

        Recipe<?> recipe = levelOpt.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null) {
            RsiCore.LOGGER.debug("[RSI-OpenGui] Recipe not found: {}", recipeId);
            return;
        }

        BlockEntity be = levelOpt.getBlockEntity(pos);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace)) return;

        INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        if (network == null) return;

        var ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return;

        Ingredient input = ingredients.get(0);
        if (!input.isEmpty()) {
            ItemStack existing = furnace.getItem(0);
            if (!existing.isEmpty()) {
                boolean matches = false;
                for (ItemStack match : input.getItems()) {
                    if (ItemStack.isSameItemSameTags(existing, match)) {
                        matches = true;
                        break;
                    }
                }
                if (!matches) {
                    CraftChatNotifier.sendError(player, "rsi.vanilla.error.furnace_occupied");
                    return;
                }
            } else {
                ItemStack extracted = extractIngredientFromRS(network, input, player);
                if (extracted.isEmpty()) {
                    CraftChatNotifier.sendError(player,
                            "rsi.generic.error.missing_materials",
                            input.getItems().length > 0
                                    ? input.getItems()[0].getHoverName()
                                    : Component.literal("?"));
                    return;
                }
                furnace.setItem(0, extracted.copy());
            }
        }

        int cookingTime = recipe instanceof AbstractCookingRecipe acr
                ? BrickFurnaceCompat.effectiveCookTicks(furnace, acr)
                : 200;
        int litTime = 0;
        if (LIT_TIME != null) {
            try {
                litTime = LIT_TIME.getInt(furnace);
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI-SidePanel] litTime probe failed", e);
            }
        }
        supplyFuelFromRS(network, furnace, recipe, Math.max(0, cookingTime - litTime), player);

        furnace.setChanged();
        levelOpt.sendBlockUpdated(pos,
                levelOpt.getBlockState(pos), levelOpt.getBlockState(pos), 3);
    }

    static void prefillStonecutterMenu(ServerPlayer player, ServerLevel level,
                                       ResourceLocation recipeId) {
        if (!(player.containerMenu instanceof StonecutterMenu menu)) {
            RsiCore.LOGGER.warn("[RSI-OpenGui] Expected StonecutterMenu but got {}",
                    player.containerMenu != null ? player.containerMenu.getClass().getName() : "null");
            return;
        }

        Recipe<?> recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null || recipe.getType() != RecipeType.STONECUTTING) return;

        INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        if (network == null) return;

        var ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return;

        Ingredient input = ingredients.get(0);
        if (input.isEmpty()) return;

        Slot inputSlot = menu.getSlot(0);
        ItemStack existing = inputSlot.getItem();
        int existingCount = existing.isEmpty() ? 0 : existing.getCount();
        if (!existing.isEmpty() && !input.test(existing)) return;

        int needed = inputSlot.getMaxStackSize() - existingCount;
        if (needed <= 0) return;

        ItemStack extracted = extractIngredientFromRS(network, input, needed, player, inputSlot);
        if (!extracted.isEmpty()) {
            if (existing.isEmpty()) {
                menu.getSlot(0).set(extracted.copy());
            } else {
                ItemStack combined = existing.copy();
                combined.grow(extracted.getCount());
                menu.getSlot(0).set(combined);
            }
            menu.broadcastChanges();
            player.displayClientMessage(
                    Component.translatable("rsi.vanilla.info.stonecutter_filled", extracted.getCount()), true);
        }
    }

    static void prefillSmithingTable(ServerPlayer player, ServerLevel level,
                                     ResourceLocation recipeId,
                                     @Nullable ItemStack baseItem) {
        RsiCore.LOGGER.debug("[RSI-Prefill] Smithing start: recipe={} menu={}",
                recipeId, player.containerMenu != null ? player.containerMenu.getClass().getSimpleName() : "null");

        if (!(player.containerMenu instanceof SmithingMenu menu)) {
            RsiCore.LOGGER.warn("[RSI-Prefill] Expected SmithingMenu but got {}",
                    player.containerMenu != null ? player.containerMenu.getClass().getName() : "null");
            return;
        }

        Recipe<?> recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null && "forbidden_arcanus".equals(recipeId.getNamespace())) {
            recipe = level.getRecipeManager().byKey(
                    new ResourceLocation(recipeId.getNamespace(),
                            "smithing/" + recipeId.getPath())).orElse(null);
        }
        if (recipe == null) {
            RsiCore.LOGGER.warn("[RSI-Prefill] Recipe not found: {}", recipeId);
            return;
        }
        if (recipe.getType() != RecipeType.SMITHING) return;

        INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        if (network == null) return;

        if (CraftExecutionPolicy.isFaApplyModifier(recipe)) {
            prefillFaApplyModifier(player, recipe, network, menu, baseItem);
            return;
        }

        List<Ingredient> ingredients = recipe.getIngredients();
        RsiCore.LOGGER.debug("[RSI-Prefill] Smithing ingredients count={}", ingredients.size());
        if (ingredients.isEmpty() && (recipe instanceof SmithingTransformRecipe
                || recipe instanceof SmithingTrimRecipe)) {
            ingredients = extractSmithingIngredients(recipe);
            RsiCore.LOGGER.debug("[RSI-Prefill] Smithing reflection ingredients count={}", ingredients.size());
        }
        if (ingredients.size() < 3) {
            RsiCore.LOGGER.warn("[RSI-Prefill] Smithing ingredients < 3: {}", ingredients.size());
            return;
        }

        int filled = 0;
        for (int slotIdx = 0; slotIdx < 3; slotIdx++) {
            Ingredient ing = ingredients.get(slotIdx);
            if (ing.isEmpty()) continue;

            ItemStack existing = menu.getSlot(slotIdx).getItem();
            if (!existing.isEmpty()) continue;

            ItemStack extracted = extractIngredientFromRS(network, ing, 1, player, menu.getSlot(slotIdx));
            if (!extracted.isEmpty()) {
                menu.getSlot(slotIdx).set(extracted.copy());
                filled++;
            } else {
                RsiCore.LOGGER.warn("[RSI-Prefill] Container slot {} extraction failed for ingredient", slotIdx);
            }
        }

        RsiCore.LOGGER.debug("[RSI-Prefill] Smithing done: filled={}/3", filled);
        if (filled > 0) {
            menu.broadcastChanges();
            player.displayClientMessage(
                    Component.translatable("rsi.vanilla.info.smithing_filled", filled), true);
        }
    }

    private static void prefillFaApplyModifier(ServerPlayer player, Recipe<?> recipe,
                                               INetwork network, SmithingMenu menu,
                                               @Nullable ItemStack baseItem) {
        try {
            Method getTemplate = recipe.getClass().getMethod("getTemplate");
            Method getAddition = recipe.getClass().getMethod("getAddition");
            Method getModifier = recipe.getClass().getMethod("getModifier");
            Ingredient template = (Ingredient) getTemplate.invoke(recipe);
            Ingredient addition = (Ingredient) getAddition.invoke(recipe);
            getModifier.invoke(recipe);

            int filled = 0;
            if (!template.isEmpty() && menu.getSlot(0).getItem().isEmpty()) {
                ItemStack extracted = extractIngredientFromRS(network, template, 1, player, menu.getSlot(0));
                if (!extracted.isEmpty()) {
                    menu.getSlot(0).set(extracted.copy());
                    filled++;
                }
            }
            if (menu.getSlot(1).getItem().isEmpty() && baseItem != null && !baseItem.isEmpty()
                    && menu.getSlot(1).mayPlace(baseItem)
                    && menu.getSlot(1).getMaxStackSize(baseItem) > 0) {
                ItemStack extracted = extractExact(network, player, baseItem.copyWithCount(1), 1, false);
                if (!extracted.isEmpty()) {
                    menu.getSlot(1).set(extracted.copy());
                    filled++;
                }
            }
            if (!addition.isEmpty() && menu.getSlot(2).getItem().isEmpty()) {
                ItemStack extracted = extractIngredientFromRS(network, addition, 1, player, menu.getSlot(2));
                if (!extracted.isEmpty()) {
                    menu.getSlot(2).set(extracted.copy());
                    filled++;
                }
            }

            if (filled > 0) {
                menu.broadcastChanges();
                player.displayClientMessage(
                        Component.translatable("rsi.vanilla.info.smithing_filled", filled), true);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-Prefill] FA smithing prefill failed", e);
        }
    }

    private static ItemStack extractIngredientFromRS(INetwork network, Ingredient ingredient,
                                                     ServerPlayer player) {
        var stacks = new ArrayList<>(network.getItemStorageCache().getList().getStacks());
        for (var entry : stacks) {
            ItemStack stack = entry.getStack();
            if (stack.isEmpty()) continue;
            if (IngredientMatcher.test(ingredient, stack)) {
                ItemStack extracted = extractExact(network, player, stack.copyWithCount(1), 1, false);
                if (!extracted.isEmpty()) return extracted;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack extractIngredientFromRS(INetwork network, Ingredient ingredient, int count,
                                                     ServerPlayer player, Slot target) {
        var stacks = new ArrayList<>(network.getItemStorageCache().getList().getStacks());
        ItemStack result = ItemStack.EMPTY;
        int remaining = count;
        for (var entry : stacks) {
            if (remaining <= 0) break;
            ItemStack stack = entry.getStack();
            if (stack.isEmpty()) continue;
            // 配方的可替代材料不能彼此堆叠，也不能绕过原生槽位的接纳规则。
            ItemStack existing = target.getItem();
            if (!target.mayPlace(stack)
                    || (!existing.isEmpty() && !ItemStack.isSameItemSameTags(existing, stack))
                    || (!result.isEmpty() && !ItemStack.isSameItemSameTags(result, stack))) continue;
            if (IngredientMatcher.test(ingredient, stack)) {
                int capacity = target.getMaxStackSize(stack) - existing.getCount() - result.getCount();
                int toExtract = Math.min(Math.min(remaining, stack.getCount()), capacity);
                if (toExtract <= 0) continue;
                ItemStack extracted = extractExact(network, player, stack.copyWithCount(1), toExtract, false);
                if (!extracted.isEmpty()) {
                    if (result.isEmpty()) {
                        result = extracted;
                    } else {
                        result.grow(extracted.getCount());
                    }
                    remaining -= extracted.getCount();
                }
            }
        }
        return result;
    }

    private static void supplyFuelFromRS(INetwork network, AbstractFurnaceBlockEntity furnace,
                                         Recipe<?> recipe, int remainingCook, ServerPlayer player) {
        if (remainingCook <= 0) return;
        ItemStack existing = furnace.getItem(1);
        if (!existing.isEmpty()) {
            int burn = BrickFurnaceCompat.effectiveBurnTicks(
                    furnace, existing, recipeTypeFor(furnace, recipe));
            int needed = VanillaFurnaceFuelPolicy.requiredAmount(remainingCook, burn);
            if (burn <= 0 || needed > existing.getMaxStackSize()) return;
            if (existing.getCount() >= needed) return;
            int topUp = needed - existing.getCount();
            ItemStack extra = extractExact(network, player, existing.copyWithCount(1), topUp, false);
            if (extra.getCount() < topUp) {
                if (!extra.isEmpty()) insert(network, player, extra, false);
                return;
            }
            ItemStack merged = existing.copy();
            merged.grow(extra.getCount());
            furnace.setItem(1, merged);
            return;
        }

        List<ItemStack> candidates = new ArrayList<>();
        for (var entry : network.getItemStorageCache().getList().getStacks()) {
            candidates.add(entry.getStack());
        }
        VanillaFurnaceFuelPolicy.Selection selection = VanillaFurnaceFuelPolicy.select(
                candidates, RSIntegrationConfig.VANILLA_FURNACE_FUEL_PRIORITY.get(),
                remainingCook,
                stack -> BrickFurnaceCompat.effectiveBurnTicks(
                        furnace, stack, recipeTypeFor(furnace, recipe)));
        if (selection == null) return;
        ItemStack extracted = extractExact(network, player, selection.fuel().copyWithCount(1),
                selection.amount(), false);
        if (extracted.getCount() < selection.amount()) {
            if (!extracted.isEmpty()) insert(network, player, extracted, false);
            return;
        }
        if (!extracted.isEmpty()) {
            furnace.setItem(1, extracted.copy());
            player.displayClientMessage(
                    Component.translatable("rsi.vanilla.info.fuel_supplied", extracted.getCount()), true);
        }
    }

    private static RecipeType<?> recipeTypeFor(
            AbstractFurnaceBlockEntity furnace, Recipe<?> recipe) {
        return switch (CookingMachineFamily.fromBlock(
                furnace.getBlockState().getBlock())) {
            case BLAST_FURNACE -> RecipeType.BLASTING;
            case SMOKER -> RecipeType.SMOKING;
            default -> RecipeType.SMELTING;
        };
    }

    private static List<Ingredient> extractSmithingIngredients(Recipe<?> recipe) {
        List<Ingredient> result = new ArrayList<>(3);
        if (recipe instanceof ISmithingRecipeAccessor acc) {
            result.add(acc.rsi$getTemplate());
            result.add(acc.rsi$getBase());
            result.add(acc.rsi$getAddition());
        }
        return result;
    }

    private static ItemStack extractExact(INetwork network, ServerPlayer player,
                                          ItemStack template, int amount, boolean simulate) {
        return CraftStorageEndpoints.extractExact(
                CraftStorageEndpoints.fromResolvedNetwork(network),
                player, template, amount, simulate);
    }

    private static ItemStack insert(INetwork network, ServerPlayer player,
                                    ItemStack stack, boolean simulate) {
        return CraftStorageEndpoints.fromResolvedNetwork(network)
                .insert(player, stack, simulate)
                .remainder().orElse(ItemStack.EMPTY);
    }
}
