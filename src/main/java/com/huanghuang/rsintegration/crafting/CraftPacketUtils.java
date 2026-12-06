package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Array;

import java.util.function.Function;
import java.util.HashSet;
import java.util.LinkedHashMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.registries.ForgeRegistries;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingStorage;
import com.huanghuang.rsintegration.crafting.CraftingResolver.ResolutionStep;
import com.huanghuang.rsintegration.crafting.CraftingResolver.StackKey;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.mods.goety.GoetySoulTotemCrafting;
import com.huanghuang.rsintegration.storage.StorageRestockSupport;
import com.huanghuang.rsintegration.util.CraftLogContext;
import com.huanghuang.rsintegration.util.PlayerUtils;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRecipeHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public final class CraftPacketUtils {

    private CraftPacketUtils() {}

    /** 保持物品名翻译组件未展开，交给客户端按本地语言渲染。 */
    public static Component craftCompletedMessage(@Nullable ItemStack output, int executions) {
        Component name = output == null || output.isEmpty()
                ? Component.translatable("rsi.plan.unknown_item") : output.getHoverName().copy();
        return Component.translatable("rsi.generic.craft_completed", name, Math.max(1, executions));
    }

    public static int mulCount(int count, int factor) {
        return StepExecutor.mulCount(count, factor);
    }

    private static final Map<ResourceLocation, List<Ingredient>> ingredientCache = new ConcurrentHashMap<>();
    private static final Set<ResourceLocation> emptyIngredientMarkers = ConcurrentHashMap.newKeySet();
    private static final Map<Ingredient, DemandRole> craftingDemandRoleCache = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> ingredientFieldCache = new ConcurrentHashMap<>();
    private static final Field NO_INGREDIENT_FIELD;
    private static final String INGREDIENT_WITH_COUNT_CLASS =
            "team.lodestar.lodestone.systems.recipe.IngredientWithCount";
    private static final IngredientWithCountProbe UNAVAILABLE_INGREDIENT_WITH_COUNT =
            new IngredientWithCountProbe(null, null, null);
    /** 可选 Lodestone API 探针，同时缓存成功和缺失结果。 */
    private static volatile IngredientWithCountProbe ingredientWithCountProbe;
    static {
        try { NO_INGREDIENT_FIELD = CraftPacketUtils.class.getDeclaredField("ingredientCache"); }
        catch (NoSuchFieldException e) { throw new RuntimeException(e); }
    }

    private record IngredientWithCountProbe(Class<?> type, Field ingredientField, Field countField) {}
    /** 防止 extractIngredients 递归重入。 */
    private static final ThreadLocal<Boolean> extractingIngredients = ThreadLocal.withInitial(() -> false);
    /** 缓存探测不到的 className::methodName，避免重复反射失败。 */
    private static final Set<String> methodAbsenceMarkers = ConcurrentHashMap.newKeySet();

    /** 配方重载时清理材料提取缓存。 */
    public static void clearIngredientCache() {
        ingredientCache.clear();
        emptyIngredientMarkers.clear();
        craftingDemandRoleCache.clear();
        ingredientFieldCache.clear();
        methodAbsenceMarkers.clear();
        KubeJsCraftingSemantics.clearRecipeCache();
    }

    @Nullable
    public static ServerLevel resolveLevel(@Nonnull MinecraftServer server, @Nullable ResourceLocation dim,
                                           @Nonnull ServerPlayer player) {
        if (dim != null) {
            ResourceKey<Level> key = ResourceKey.create(
                    Registries.DIMENSION, dim);
            ServerLevel level = server.getLevel(key);
            if (level != null) return level;
        }
        return (ServerLevel) player.level();
    }

    public static Component describeIngredient(Ingredient ingredient) {
        for (ItemStack stack : ingredient.getItems()) {
            if (!stack.isEmpty()) {
                if (!stack.hasTag()) {
                    return missingMaterialName(stack.getDescriptionId());
                }
                // 带 NBT 的物品可能走客户端逻辑取名，服务端只发翻译键。
                return Component.translatable(stack.getDescriptionId());
            }
        }
        return Component.translatable("rsi.plan.unknown_item");
    }

    /** 生成客户端渲染的物品名，兼容带占位符的模板翻译键（如药水护符）。 */
    public static Component missingMaterialName(@Nonnull String descriptionId) {
        if ("item.apotheosis.potion_charm".equals(descriptionId)) {
            return Component.translatable(descriptionId,
                    Component.translatable("item.minecraft.potion"));
        }
        return Component.translatable(descriptionId);
    }

    public static String missingMaterialKey(@Nonnull ResourceLocation itemId) {
        return BuiltInRegistries.ITEM.getOptional(itemId)
                .map(Item::getDescriptionId)
                .orElse(itemId.toString());
    }

    /** 合并重复缺料并限制最多展示 24 项，保留翻译键由客户端渲染。 */
    @Nonnull
    public static Component formatMissingSummary(@Nonnull List<String> missing) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String name : missing) {
            counts.merge(name, 1, Integer::sum);
        }
        int total = counts.size();
        int shown = 0;
        MutableComponent result = Component.empty();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (shown > 0) result.append(", ");
            String key = entry.getKey();
            result.append(looksLikeTranslationKey(key)
                    ? missingMaterialName(key)
                    : Component.literal(key));
            if (entry.getValue() > 1) {
                result.append(" x").append(String.valueOf(entry.getValue()));
            }
            shown++;
            if (shown >= MISSING_SUMMARY_LIMIT && shown < total) {
                result.append(" ").append(Component.translatable(
                        "rsi.plan.missing_more", total - shown));
                break;
            }
        }
        return result;
    }

    private static final int MISSING_SUMMARY_LIMIT = 24;

    /**
     * 「不可损坏的工具」在规划阶段的单件容量。运行时这类工具可以无限次使用，
     * 因此折算数量时不能按每件 1 点耐久来算。
     */
    private static final long UNLIMITED_USES = Integer.MAX_VALUE;

    private static boolean looksLikeTranslationKey(String value) {
        return value.indexOf('.') > 0 && value.indexOf(' ') < 0;
    }

    /** 使用虚拟库存传递中间产物执行合成步骤，最后原子提交账本。 */
    public static boolean executeCraftingSteps(@Nonnull ServerPlayer player,
                                               @Nonnull List<CraftingResolver.ResolutionStep> steps,
                                               @Nullable CraftStorageEndpoint endpoint) {
        ResourceLocation primaryRecipe = steps.isEmpty() ? new ResourceLocation("rsintegration", "empty_chain")
                : steps.get(0).recipeId();
        CraftLogContext ctx = CraftLogContext.create(player.getUUID(), primaryRecipe);
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setLogContext(ctx);
            if (endpoint != null) ledger.setStorageEndpoint(endpoint);
            List<ItemStack> virtualInventory = new ArrayList<>();
            FlatCraftExecutor.Host host = new FlatCraftExecutor.Host() {
                @Override
                public ItemStack reserve(ExtractionLedger target, Ingredient ingredient,
                                         int amount, ServerPlayer online) {
                    ItemStack reserved = endpoint == null ? ItemStack.EMPTY
                            : target.reserveFromEndpoint(ingredient, amount, endpoint, online);
                    return reserved.isEmpty()
                            ? target.reserveFromInventory(ingredient, amount, online)
                            : reserved;
                }

                @Override
                public void onMissing(Ingredient ingredient, ResourceLocation stepId,
                                      ExtractionLedger target, boolean allowPhysicalFallback) {
                    RSIntegrationMod.LOGGER.error(ctx.format(
                            "Step {}: missing ingredient, aborting"), stepId);
                }

                @Override
                public void logVirtualInventory(String context) {
                    RSIntegrationMod.LOGGER.debug(ctx.format(
                            "Virtual inventory " + context));
                }

                @Override
                public void logLedgerState(ExtractionLedger target) {
                    RSIntegrationMod.LOGGER.debug(ctx.format(
                            "Ledger state " + target.state()));
                }
            };
            boolean crafted = FlatCraftExecutor.execute(steps, player, virtualInventory,
                    ledger, true, new FlatCraftExecutor.Context(
                            player.serverLevel(), ctx, steps.isEmpty() ? null : steps.get(steps.size() - 1).recipeId(),
                            null, host, Map.of()));
            if (!crafted) return false;

            if (!ledger.commitToEndpoint(endpoint, player)) {
                RSIntegrationMod.LOGGER.error(ctx.format("executeCraftingSteps: commit failed for {} steps"), steps.size());
                return false;
            }

            // 剩余虚拟库存写回存储，装不下的返还给玩家。
            for (ItemStack vi : virtualInventory) {
                if (!vi.isEmpty()) {
                    if (endpoint != null) {
                        ItemStack remainder = CraftStorageEndpoint.insertInternal(endpoint, player, vi, false)
                                .remainder().orElse(ItemStack.EMPTY);
                        if (!remainder.isEmpty()) {
                            PlayerUtils.safeGiveToStorage(player, remainder, endpoint);
                        }
                    } else {
                        PlayerUtils.safeGiveToStorage(player, vi.copy(), null);
                    }
                }
            }

            return true;
        }
    }

    /** 按实际消耗的物品计算工作台残留物，确保耐久损耗正确生效。 */
    public static List<ItemStack> getRecipeRemainders(CraftingRecipe recipe, ItemStack[] consumed) {
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack remainder : getRecipeRemaindersBySpec(recipe, consumed)) {
            if (!remainder.isEmpty()) result.add(remainder);
        }
        return result;
    }

    /** 返回与配方材料槽位一一对应的残留物列表。 */
    public static List<ItemStack> getRecipeRemaindersBySpec(
            CraftingRecipe recipe, ItemStack[] consumed) {
        List<IngredientSpec> specs = extractCraftingIngredientSpecs(recipe);
        AbstractContainerMenu dummyMenu = new AbstractContainerMenu(null, -1) {
            @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
            @Override public boolean stillValid(Player p) { return false; }
        };
        var container = new TransientCraftingContainer(dummyMenu, 3, 3);
        int slots = Math.min(specs.size(), 9);
        for (int i = 0; i < slots; i++) {
            if (i < consumed.length && consumed[i] != null && !consumed[i].isEmpty()) {
                container.setItem(craftingGridSlot(recipe, i), consumed[i].copy());
            } else if (!specs.get(i).isEmpty()) {
                ItemStack[] items = specs.get(i).ingredient().getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    container.setItem(craftingGridSlot(recipe, i), items[0].copy());
                }
            }
        }
        NonNullList<ItemStack> allRemainders = recipe.getRemainingItems(container);
        List<ItemStack> result = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            int slot = craftingGridSlot(recipe, i);
            ItemStack remainder = slot >= 0 && slot < allRemainders.size()
                    ? allRemainders.get(slot) : ItemStack.EMPTY;
            result.add(remainder == null ? ItemStack.EMPTY : remainder.copy());
        }
        return List.copyOf(result);
    }

    /** 按配方模板物品计算残留物；有实际消耗物品时优先使用带 consumed 的重载。 */
    public static List<ItemStack> getRecipeRemainders(CraftingRecipe recipe) {
        List<IngredientSpec> specs = extractCraftingIngredientSpecs(recipe);
        AbstractContainerMenu dummyMenu = new AbstractContainerMenu(null, -1) {
            @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
            @Override public boolean stillValid(Player p) { return false; }
        };
        var container = new TransientCraftingContainer(dummyMenu, 3, 3);
        for (int i = 0; i < Math.min(specs.size(), 9); i++) {
            Ingredient ing = specs.get(i).ingredient();
            if (!ing.isEmpty()) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    container.setItem(craftingGridSlot(recipe, i), items[0].copy());
                }
            }
        }
        NonNullList<ItemStack> allRemainders = recipe.getRemainingItems(container);
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack r : allRemainders) {
            if (!r.isEmpty()) result.add(r.copy());
        }
        return result;
    }

    /** 用实际消耗的物品组装工作台产物，保留依赖输入 NBT 的数据。 */
    public static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                    ServerPlayer player) {
        if (!KubeJsCraftingSemantics.hasRequiredStage(recipe, player)) return ItemStack.EMPTY;
        return assembleCraftingOutput(recipe, consumed,
                player.serverLevel().registryAccess(), player.inventoryMenu);
    }

    public static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                    RegistryAccess registryAccess) {
        AbstractContainerMenu dummyMenu = new AbstractContainerMenu(null, -1) {
            @Override public ItemStack quickMoveStack(Player p, int i) { return ItemStack.EMPTY; }
            @Override public boolean stillValid(Player p) { return false; }
        };
        return assembleCraftingOutput(recipe, consumed, registryAccess, dummyMenu);
    }

    private static ItemStack assembleCraftingOutput(CraftingRecipe recipe, ItemStack[] consumed,
                                                     RegistryAccess registryAccess,
                                                     AbstractContainerMenu menu) {
        var container = new TransientCraftingContainer(menu, 3, 3);
        for (int i = 0; i < consumed.length && i < 9; i++) {
            if (consumed[i] != null && !consumed[i].isEmpty()) {
                container.setItem(craftingGridSlot(recipe, i), consumed[i].copy());
            }
        }
        return recipe.assemble(container, registryAccess);
    }

    public static boolean isCraftingRecipeAvailable(CraftingRecipe recipe,
                                                     @Nullable ServerPlayer player) {
        return KubeJsCraftingSemantics.hasRequiredStage(recipe, player);
    }

    public static boolean isFixedCraftingGrid(CraftingRecipe recipe) {
        Class<?> type = recipe.getClass();
        return type == ShapedRecipe.class || type == ShapelessRecipe.class
                || KubeJsCraftingSemantics.isFixedGrid(recipe);
    }

    static int craftingGridSlot(CraftingRecipe recipe, int ingredientIndex) {
        if (recipe instanceof ShapedRecipe shaped) {
            int width = shaped.getWidth();
            if (width > 0 && width <= 3) {
                return (ingredientIndex / width) * 3 + ingredientIndex % width;
            }
        }
        return ingredientIndex;
    }

    /** 从玩家主背包汇总提取指定数量材料；先检查总数充足再扣除。 */
    private static ItemStack extractFromPlayerInventoryAggregated(ServerPlayer player, Ingredient ingredient, int count) {
        int total = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (IngredientMatcher.test(ingredient, stack) && stack.getCount() > 0) {
                total += stack.getCount();
                if (total >= count) break;
            }
        }
        if (total < count) return ItemStack.EMPTY;

        ItemStack aggregated = ItemStack.EMPTY;
        int stillNeeded = count;
        for (ItemStack stack : player.getInventory().items) {
            if (IngredientMatcher.test(ingredient, stack) && stack.getCount() > 0) {
                int take = Math.min(stillNeeded, stack.getCount());
                if (aggregated.isEmpty()) {
                    aggregated = stack.split(take);
                } else {
                    stack.shrink(take);
                    aggregated.grow(take);
                }
                stillNeeded -= take;
                if (stillNeeded <= 0) {
                    player.getInventory().setChanged();
                    PlayerUtils.broadcastInventoryChanges(player);
                    return aggregated;
                }
            }
        }
        return ItemStack.EMPTY; // Unreachable — first pass verified sufficiency
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<Ingredient> extractIngredients(Object recipe) {
        if (extractingIngredients.get()) return null;
        extractingIngredients.set(true);
        try {
            return extractIngredientsImpl(recipe);
        } finally {
            extractingIngredients.set(false);
        }
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> extractIngredientsImpl(Object recipe) {
        Class<?> clazz = recipe.getClass();
        ResourceLocation recipeId = recipe instanceof Recipe<?> r ? r.getId() : null;

        if (recipeId != null) {
            List<Ingredient> cached = ingredientCache.get(recipeId);
            if (cached != null) return cached;
            if (emptyIngredientMarkers.contains(recipeId)) return null;
        }

        List<Ingredient> result = tryGetIngredients(recipe, "getIngredients");
        if (result != null) return cacheAndReturn(recipeId, filterWRCrystal(recipe, result));

        Class<?> scan = clazz;
        while (scan != null && scan != Object.class) {
            for (Field field : scan.getDeclaredFields()) {
                if (field.getName().equals("ingredients")
                        && List.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    try {
                        List<?> list = (List<?>) field.get(recipe);
                        if (!list.isEmpty() && list.get(0) instanceof Ingredient) {
                            return cacheAndReturn(recipeId, filterWRCrystal(recipe, (List<Ingredient>) list));
                        }
                    } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
                }
            }
            scan = scan.getSuperclass();
        }

        for (String name : new String[]{"getInputs", "getInputItems"}) {
            result = tryGetIngredients(recipe, name);
            if (result != null) return cacheAndReturn(recipeId, filterWRCrystal(recipe, result));
        }

        result = tryExtractStepBasedIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, result);

        result = tryExtractRitualBasedIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, result);

        result = scanAllFieldsForIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, filterWRCrystal(recipe, result));

        result = extractLodestoneIngredients(recipe);
        if (result != null) result = filterWRCrystal(recipe, result);
        if (result != null) return cacheAndReturn(recipeId, result);

        if (recipeId != null) emptyIngredientMarkers.add(recipeId);
        return null;
    }

    private static List<Ingredient> cacheAndReturn(ResourceLocation recipeId, List<Ingredient> result) {
        if (result == null || recipeId == null) return result;
        List<Ingredient> immutable = Collections.unmodifiableList(result);
        ingredientCache.put(recipeId, immutable);
        return immutable;
    }

    /** 过滤 WR 仪式/注魔中作为催化剂的水晶，并为奥术迭代器附魔配方补上隐式中心书。 */
    private static List<Ingredient> filterWRCrystal(Object recipe, List<Ingredient> ingredients) {
        String className = recipe.getClass().getName();
        boolean isWR = className.startsWith("mod.maxbogomol.wizards_reborn.");
        if (!isWR) return ingredients;

        // 灵知结晶器里的碎裂水晶是真实消耗材料，不能过滤。
        if (className.endsWith("WissenCrystallizerRecipe")) return ingredients;

        // 奥术迭代器的水晶作为消耗品放在基座上；附魔配方隐式需要中心槽的一本书。
        if (className.endsWith("ArcaneIteratorRecipe")) {
            if (isArcaneIteratorEnchantRecipe(recipe)) {
                List<Ingredient> withBook = new ArrayList<>(ingredients.size() + 1);
                withBook.add(Ingredient.of(new ItemStack(Items.BOOK)));
                withBook.addAll(ingredients);
                RSIntegrationMod.LOGGER.debug("[RSI] filterWRCrystal: ArcaneIteratorRecipe enchant — prepended center book, {} → {} ingredients",
                        ingredients.size(), withBook.size());
                return withBook;
            }
            RSIntegrationMod.LOGGER.debug("[RSI] filterWRCrystal: ArcaneIteratorRecipe — keeping all {} ingredients (crystal goes on pedestal)",
                    ingredients.size());
            return ingredients;
        }

        Set<Item> crystalItems = new HashSet<>();
        Object ritual = null;
        Method getCrystalType = null;
        try {
            Method getRitual = Reflect.findMethod(
                    recipe.getClass(), "getRitual", new Class<?>[0]);
            if (getRitual != null) {
                ritual = getRitual.invoke(recipe);
                if (ritual != null) {
                    getCrystalType = Reflect.findMethod(ritual.getClass(),
                            "getCrystalType", new Class<?>[]{ItemStack.class});
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI] WR ritual access failed", e);
        }

        if (getCrystalType != null && ritual != null) {
            for (Ingredient ing : ingredients) {
                for (ItemStack is : ing.getItems()) {
                    try {
                        Object ct = getCrystalType.invoke(ritual, is);
                        if (ct != null) {
                            crystalItems.add(is.getItem());
                        }
                    } catch (Exception e) {
                        RSIntegrationMod.LOGGER.warn("[RSI] Crystal type detection failed", e);
                    }
                }
            }
        }

        if (crystalItems.isEmpty()) {
            try {
                Class<?> handlerClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.api.crystal.CrystalHandler");
                Method getItems = handlerClass.getMethod("getItems");
                @SuppressWarnings("unchecked")
                ArrayList<Item> registered = (ArrayList<Item>) getItems.invoke(null);
                if (registered != null) {
                    crystalItems.addAll(registered);
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI] CrystalHandler.getItems failed", e);
            }
        }

        if (crystalItems.isEmpty()) {
            try {
                Class<?> crystalItemClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.CrystalItem");
                Class<?> fracturedClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.FracturedCrystalItem");
                Class<?> precisionClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.PrecisionCrystalItem");
                for (Ingredient ing : ingredients) {
                    for (ItemStack is : ing.getItems()) {
                        Item item = is.getItem();
                        if (crystalItemClass.isInstance(item)
                                || fracturedClass.isInstance(item)
                                || precisionClass.isInstance(item)) {
                            crystalItems.add(item);
                        }
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI] WR crystal class detection failed", e);
            }
        }

        if (crystalItems.isEmpty()) {
            RSIntegrationMod.LOGGER.debug("[RSI] filterWRCrystal: no crystal items identified for recipe class {}, returning {} unfiltered ingredients",
                    className, ingredients.size());
            return normalizeWRCrystalInfusionIngredients(recipe, ingredients);
        }

        List<Ingredient> filtered = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            boolean isCrystal = false;
            for (ItemStack is : ing.getItems()) {
                if (crystalItems.contains(is.getItem())) { isCrystal = true; break; }
            }
            if (!isCrystal) filtered.add(ing);
        }
        filtered = normalizeWRCrystalInfusionIngredients(recipe, filtered);
        RSIntegrationMod.LOGGER.debug("[RSI] filterWRCrystal: recipe={}, removed {} crystal ingredient(s), kept {} material ingredient(s)",
                className, ingredients.size() - filtered.size(), filtered.size());
        return filtered;
    }

    /** 金冠注魔接受任意耐久/NBT 的 tarnished_helmet，规范化为按物品匹配。 */
    private static List<Ingredient> normalizeWRCrystalInfusionIngredients(
            Object recipe, List<Ingredient> ingredients) {
        if (!(recipe instanceof Recipe<?> r)
                || !isNbtInsensitiveWRCrystalInfusion(r.getId(), null)) {
            return ingredients;
        }

        List<Ingredient> normalized = new ArrayList<>(ingredients.size());
        boolean changed = false;
        for (Ingredient ingredient : ingredients) {
            ItemStack[] candidates = ingredient.getItems();
            Item targetItem = null;
            boolean targetOnly = candidates.length > 0;
            for (ItemStack candidate : candidates) {
                ResourceLocation itemId = candidate.isEmpty() ? null
                        : ForgeRegistries.ITEMS
                                .getKey(candidate.getItem());
                if (candidate.isEmpty()
                        || !isNbtInsensitiveWRCrystalInfusion(r.getId(), itemId)) {
                    targetOnly = false;
                    break;
                }
                targetItem = candidate.getItem();
            }
            if (targetOnly && targetItem != null) {
                normalized.add(Ingredient.of(targetItem));
                changed = true;
                continue;
            }
            normalized.add(ingredient);
        }
        if (changed) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI] Crystal Infusion {}: normalized tarnished helmet ingredient to ignore NBT",
                    r.getId());
        }
        return changed ? normalized : ingredients;
    }

    static boolean isNbtInsensitiveWRCrystalInfusion(@Nullable ResourceLocation recipeId,
                                                      @Nullable ResourceLocation itemId) {
        return recipeId != null
                && new ResourceLocation("wizards_reborn", "crystal_infusion/irons_spellbooks_gold_crown")
                        .equals(recipeId)
                && (itemId == null
                    || new ResourceLocation("irons_spellbooks", "tarnished_helmet").equals(itemId));
    }

    /** 判断是否为需要隐式中心书的奥术迭代器附魔配方。 */
    private static boolean isArcaneIteratorEnchantRecipe(Object recipe) {
        try {
            Method hasEnch = Reflect.findMethod(
                    recipe.getClass(), "hasEnchantment", new Class<?>[0]);
            if (hasEnch != null && (boolean) hasEnch.invoke(recipe)) return true;
            Method hasArcane = Reflect.findMethod(
                    recipe.getClass(), "hasArcaneEnchantment", new Class<?>[0]);
            if (hasArcane != null && (boolean) hasArcane.invoke(recipe)) return true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI] ArcaneIterator enchant probe failed", e);
        }
        return false;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryGetIngredients(Object recipe, String methodName) {
        Class<?> clazz = recipe.getClass();
        String key = clazz.getName() + "::" + methodName;
        if (methodAbsenceMarkers.contains(key)) return null;
        try {
            Object result = clazz.getMethod(methodName).invoke(recipe);
            if (result instanceof List<?> list) {
                if (!list.isEmpty()) {
                    if (list.get(0) instanceof Ingredient) return (List<Ingredient>) list;
                    if (list.get(0) instanceof ItemStack) {
                        List<Ingredient> wrapped = new ArrayList<>();
                        for (Object obj : list) {
                            if (obj instanceof ItemStack stack) wrapped.add(CraftingResolver.ingredientOf(stack, stack.hasTag()));
                        }
                        if (!wrapped.isEmpty()) return wrapped;
                    }
                }
            }
        } catch (NoSuchMethodException e) {
            methodAbsenceMarkers.add(key);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed: {}.{}", clazz.getSimpleName(), methodName);
        }
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> scanAllFieldsForIngredients(Object recipe) {
        Class<?> clazz = recipe.getClass();
        Field cached = ingredientFieldCache.get(clazz);
        if (cached != null) {
            if (cached == NO_INGREDIENT_FIELD) return null;
            try {
                List<?> list = (List<?>) cached.get(recipe);
                if (list != null && !list.isEmpty() && list.get(0) instanceof Ingredient) {
                    return (List<Ingredient>) list;
                }
            } catch (Exception e) { /* fall through to rescan */ }
        }
        Class<?> scan = clazz;
        while (scan != null && scan != Object.class) {
            for (Field field : scan.getDeclaredFields()) {
                if (!List.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                try {
                    List<?> list = (List<?>) field.get(recipe);
                    if (list != null && !list.isEmpty() && list.get(0) instanceof Ingredient) {
                        ingredientFieldCache.put(clazz, field);
                        return (List<Ingredient>) list;
                    }
                } catch (Exception e) { /* skip — field may not be accessible on this hierarchy */ }
            }
            scan = scan.getSuperclass();
        }
        ingredientFieldCache.put(clazz, NO_INGREDIENT_FIELD);
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryExtractStepBasedIngredients(Object recipe) {
        Class<?> clazz = recipe.getClass();
        String key = clazz.getName() + "::getSteps";
        if (methodAbsenceMarkers.contains(key)) return null;
        try {
            Method stepsMethod = clazz.getMethod("getSteps");
            List<?> steps = (List<?>) stepsMethod.invoke(recipe);
            if (steps == null || steps.isEmpty()) return null;
            List<Ingredient> all = new ArrayList<>();
            for (Object step : steps) {
                try {
                    Field matchesField = step.getClass().getField("matches");
                    List<Ingredient> matches = (List<Ingredient>) matchesField.get(step);
                    if (matches != null) {
                        for (Ingredient ing : matches) {
                            if (!ing.isEmpty()) all.add(ing);
                        }
                    }
                } catch (Exception e) { /* skip — step structure may differ */ }
            }
            if (!all.isEmpty()) return all;
        } catch (NoSuchMethodException e) {
            methodAbsenceMarkers.add(key);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed: {}.getSteps", clazz.getSimpleName());
        }
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryExtractRitualBasedIngredients(Object recipe) {
        List<Ingredient> all = new ArrayList<>();

        try {
            Field mainField = findAnyField(recipe.getClass(), "mainIngredient");
            if (mainField != null && Ingredient.class.isAssignableFrom(mainField.getType())) {
                mainField.setAccessible(true);
                Ingredient main = (Ingredient) mainField.get(recipe);
                if (main != null && !main.isEmpty()) all.add(main);
            }
        } catch (Exception e) { }

        try {
            Field inputsField = findAnyField(recipe.getClass(), "inputs");
            if (inputsField != null && List.class.isAssignableFrom(inputsField.getType())) {
                inputsField.setAccessible(true);
                List<?> inputs = (List<?>) inputsField.get(recipe);
                if (inputs != null) {
                    for (Object ri : inputs) {
                        try {
                            Field ingField = findAnyField(ri.getClass(), "ingredient");
                            if (ingField != null && Ingredient.class.isAssignableFrom(ingField.getType())) {
                                ingField.setAccessible(true);
                                Ingredient ing = (Ingredient) ingField.get(ri);
                                if (ing != null && !ing.isEmpty()) all.add(ing);
                            }
                        } catch (Exception e) { }
                    }
                }
            }
        } catch (Exception e) { }

        return all.isEmpty() ? null : all;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<Ingredient> extractLodestoneIngredients(Object recipe) {
        List<IngredientSpec> specs = tryExtractIngredientSpecsWithCount(recipe);
        if (specs == null) return null;
        return specs.stream().map(IngredientSpec::ingredient).collect(Collectors.toList());
    }

    /** 提取带数量的材料列表，优先使用已注册模组处理器，未命中再做反射探测。 */
    @Nullable
    @SuppressWarnings("unchecked")
    public static List<IngredientSpec> extractIngredientSpecs(Object recipe) {
        if (recipe instanceof CraftingRecipe craftingRecipe) {
            List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(craftingRecipe);
            if (kubeJsSpecs != null) return kubeJsSpecs;
        }
        if (recipe instanceof Recipe<?> r) {
            var handler = ModRecipeHandlers.claimFor(r).winner();
            if (handler != null && handler.preferHandlerIngredients()) {
                List<IngredientSpec> result = handler.getIngredients(r);
                if (result != null) return result;
            }
        }

        List<IngredientSpec> craftTweakerSpecs = tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;

        if (recipe instanceof Recipe<?> r) {
            var handler = ModRecipeHandlers.claimFor(r).winner();
            if (handler != null) {
                List<IngredientSpec> result = handler.getIngredients(r);
                if (result != null) return result;
            }
        }

        List<IngredientSpec> result = tryExtractIngredientSpecsWithCount(recipe);
        if (result != null) return result;

        result = tryExtractRitualBasedSpecs(recipe);
        if (result != null) return result;

        List<Ingredient> ingredients = extractIngredients(recipe);
        if (ingredients == null) return null;

        return ingredients.stream()
                .map(ing -> new IngredientSpec(ing, 1))
                .collect(Collectors.toList());
    }

    /**
     * 提取允许进入递归合成图的材料。运行时工具仍由代理单独预留，避免缺失时
     * 被通用规划器当成普通材料自动制作。
     */
    @Nullable
    public static List<IngredientSpec> extractSingleOperationRecursiveIngredientSpecs(
            Object recipe) {
        List<IngredientSpec> ingredients = extractIngredientSpecs(recipe);
        if (!(recipe instanceof Recipe<?> typedRecipe)) return ingredients;
        var handler = ModRecipeHandlers.claimFor(typedRecipe).winner();
        if (handler == null || ingredients == null) return ingredients;
        return handler.getRecursiveScaledIngredients(typedRecipe, ingredients.stream()
                        .map(spec -> ScaledIngredientSpec.of(spec, spec.count()))
                        .toList()).stream()
                .map(spec -> new IngredientSpec(spec.ingredient(),
                        SaturatingLongMath.clampToInt(spec.count()), spec.consumption()))
                .toList();
    }

    /** 规划时读取已绑定机器的可复用部件，例如压印锤中已安装的正确印模。 */
    public static List<IngredientSpec> applyPlanningIngredientContext(
            Recipe<?> recipe, @Nullable ServerPlayer player, @Nullable List<IngredientSpec> ingredients) {
        return applyPlanningIngredientContext(recipe, player, ingredients, false);
    }

    @Nullable
    public static List<IngredientSpec> applyPlanningIngredientContext(
            Recipe<?> recipe, @Nullable ServerPlayer player, @Nullable List<IngredientSpec> ingredients,
            boolean inferenceRequested) {
        if (ingredients == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (inferenceRequested && handler instanceof EreAlchemyRecipeHandler alchemy) {
            return alchemy.getPlanningIngredients(recipe, player, ingredients, true);
        }
        return handler == null ? ingredients
                : handler.getPlanningIngredients(recipe, player, ingredients);
    }

    public static List<IngredientSpec> extractCraftingIngredientSpecs(CraftingRecipe recipe) {
        // 部分机器配方仅为了 JEI 展示才实现 CraftingRecipe，先交给已注册处理器保留催化剂等语义。
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler != null && handler.preferHandlerIngredients()) {
            List<IngredientSpec> handled = handler.getIngredients(recipe);
            if (handled != null) return handled;
        }
        List<IngredientSpec> craftTweakerSpecs = tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;
        List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(recipe);
        if (kubeJsSpecs != null) return kubeJsSpecs;
        return recipe.getIngredients().stream()
                .map(ingredient -> ingredient.isEmpty()
                        ? IngredientSpec.EMPTY
                        : new IngredientSpec(ingredient, 1, craftingDemandRole(ingredient)))
                .toList();
    }

    /** 仅当标签下所有候选项都原样返回自身时才视为可复用，否则按单次消耗计账。 */
    static DemandRole craftingDemandRole(Ingredient ingredient) {
        return craftingDemandRoleCache.computeIfAbsent(ingredient,
                key -> craftingDemandRole(key, ItemStack::getCraftingRemainingItem));
    }

    static DemandRole craftingDemandRole(
            Ingredient ingredient,
            Function<ItemStack, ItemStack> remainderLookup) {
        if (GoetySoulTotemCrafting.isSoulTotemIngredient(ingredient)) {
            return DemandRole.CATALYST;
        }
        ItemStack[] candidates;
        try {
            candidates = ingredient.getItems();
        } catch (RuntimeException ignored) {
            return DemandRole.CONSUMED;
        }
        if (candidates.length == 0) {
            return DemandRole.CONSUMED;
        }

        boolean sawCandidate = false;
        boolean sawRemainder = false;
        boolean allReturnUnchangedSelf = true;
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            sawCandidate = true;
            ItemStack input = candidate.copyWithCount(1);
            ItemStack remainder;
            try {
                remainder = remainderLookup.apply(input);
            } catch (RuntimeException ignored) {
                return DemandRole.CONSUMED;
            }
            if (remainder.isEmpty()) {
                allReturnUnchangedSelf = false;
                continue;
            }
            sawRemainder = true;
            if (remainder.getCount() != 1
                    || !ItemStack.isSameItemSameTags(input, remainder)) {
                allReturnUnchangedSelf = false;
            }
        }
        if (sawCandidate && allReturnUnchangedSelf) {
            return DemandRole.CATALYST;
        }
        return sawRemainder
                ? DemandRole.CONTAINER_RETURNING
                : DemandRole.CONSUMED;
    }

    public static int requiredCount(IngredientSpec spec, int executions) {
        return (int) Math.min(Integer.MAX_VALUE,
                requiredCountLong(spec, Math.max(1, executions)));
    }

    public static long requiredCount(IngredientSpec spec, long executions) {
        return requiredCountLong(spec, Math.max(1L, executions));
    }

    private static long requiredCountLong(IngredientSpec spec, long executions) {
        return spec.consumption().requiredPhysicalAmount(
                executions, spec.count(), capacityPerItemForPlanning(spec));
    }

    /** 规划阶段对未知具体变体采用保守的最小容量。 */
    static long capacityPerItemForPlanning(IngredientSpec spec) {
        InputConsumption.Kind kind = spec.consumption().kind();
        if (kind != InputConsumption.Kind.DURABILITY
                && kind != InputConsumption.Kind.FUEL) {
            return 1L;
        }

        long minimum = Long.MAX_VALUE;
        ItemStack[] candidates = spec.ingredient().getItems();
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            if (kind == InputConsumption.Kind.DURABILITY) {
                if (!candidate.isDamageableItem()) continue;
                long remaining = Math.max(0L,
                        (long) candidate.getMaxDamage() - candidate.getDamageValue());
                if (remaining > 0L) minimum = Math.min(minimum, remaining);
            } else {
                int burnTime = ForgeHooks.getBurnTime(candidate, null);
                if (burnTime > 0) minimum = Math.min(minimum, burnTime);
            }
        }
        if (minimum != Long.MAX_VALUE) {
            return minimum;
        }
        // 候选里没有任何可损坏的物品时，运行时只能把它当作「不可损坏的工具」，
        // 即可以反复使用（砧板的剪切工具就是这种情况）。此时若按「每件顶 1 点耐久」
        // 折算，批量 N 次会要求 N 件工具，和实际行为矛盾。
        return kind == InputConsumption.Kind.DURABILITY ? UNLIMITED_USES : 1L;
    }

    public static int remainderExecutions(ItemStack remainder, List<IngredientSpec> specs,
                                          int executions) {
        for (IngredientSpec spec : specs) {
            if (spec.role() == DemandRole.CATALYST
                    && IngredientMatcher.test(spec.ingredient(), remainder)) {
                return 1;
            }
        }
        return Math.max(1, executions);
    }

    @Nullable
    private static List<IngredientSpec> tryExtractCraftTweakerSpecs(Object recipe) {
        if (recipe == null || !recipe.getClass().getName()
                .startsWith("com.blamejared.crafttweaker.api.recipe.type.CT")) {
            return null;
        }
        try {
            Object ingredients = recipe.getClass().getMethod("getCtIngredients").invoke(recipe);
            List<IngredientSpec> result = new ArrayList<>();
            collectCraftTweakerSpecs(ingredients, result);
            return result.stream().anyMatch(spec -> !spec.isEmpty()) ? result : null;
        } catch (ReflectiveOperationException e) {
            RSIntegrationMod.LOGGER.debug("[RSI] CraftTweaker ingredient metadata unavailable for {}",
                    recipe.getClass().getName(), e);
            return null;
        }
    }

    private static void collectCraftTweakerSpecs(Object value, List<IngredientSpec> result)
            throws ReflectiveOperationException {
        if (value == null) {
            result.add(IngredientSpec.EMPTY);
            return;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                collectCraftTweakerSpecs(Array.get(value, i), result);
            }
            return;
        }

        Object vanilla = type.getMethod("asVanillaIngredient").invoke(value);
        if (!(vanilla instanceof Ingredient ingredient) || ingredient.isEmpty()) {
            result.add(IngredientSpec.EMPTY);
            return;
        }

        InputConsumption consumption = InputConsumption.consumed();
        try {
            Object transformer = type.getMethod("getTransformer").invoke(value);
            if (transformer != null) {
                consumption = craftTweakerTransformerConsumption(transformer);
            }
        } catch (NoSuchMethodException ignored) {
            // Plain CraftTweaker ingredients are consumed normally.
        }
        result.add(new IngredientSpec(ingredient, 1, consumption));
    }

    static InputConsumption craftTweakerTransformerConsumption(Object transformer) {
        String transformerName = transformer.getClass().getName();
        if (transformerName.endsWith(".TransformReuse")) {
            return InputConsumption.catalyst();
        }
        if (transformerName.endsWith(".TransformReplace")) {
            return InputConsumption.containerReturned();
        }
        if (transformerName.endsWith(".TransformDamage")) {
            return InputConsumption.durability(transformerDamageAmount(transformer));
        }
        return InputConsumption.transformed();
    }

    private static int transformerDamageAmount(Object transformer) {
        for (String name : new String[]{"getAmount", "getDamage"}) {
            try {
                Object value = transformer.getClass().getMethod(name).invoke(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
                // 尝试兼容字段。
            }
        }
        for (String name : new String[]{"amount", "damage"}) {
            try {
                Field field = transformer.getClass().getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
                // 使用安全的最小伤害值。
            }
        }
        return 1;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<IngredientSpec> tryExtractIngredientSpecsWithCount(Object recipe) {
        IngredientWithCountProbe probe = resolveIngredientWithCountProbe();
        if (probe == null) return null;

        try {
            Class<?> iwcClass = probe.type();
            Field ingField = probe.ingredientField();
            Field countField = probe.countField();
            List<IngredientSpec> result = new ArrayList<>();

            Field inputField = findAnyField(recipe.getClass(), "input");
            if (inputField != null && iwcClass.isAssignableFrom(inputField.getType())) {
                inputField.setAccessible(true);
                Object iwc = inputField.get(recipe);
                if (iwc != null) {
                    Ingredient ing = (Ingredient) ingField.get(iwc);
                    int count = countField.getInt(iwc);
                    if (ing != null && count > 0) result.add(new IngredientSpec(ing, count));
                }
            }

            Field extraField = findAnyField(recipe.getClass(), "extraItems");
            if (extraField != null && List.class.isAssignableFrom(extraField.getType())) {
                extraField.setAccessible(true);
                List<?> list = (List<?>) extraField.get(recipe);
                if (list != null) {
                    for (Object iwc : list) {
                        if (iwcClass.isInstance(iwc)) {
                            Ingredient ing = (Ingredient) ingField.get(iwc);
                            int count = countField.getInt(iwc);
                            if (ing != null && count > 0) result.add(new IngredientSpec(ing, count));
                        }
                    }
                }
            }

            Field spiritsField = findAnyField(recipe.getClass(), "spirits");
            if (spiritsField != null && List.class.isAssignableFrom(spiritsField.getType())) {
                spiritsField.setAccessible(true);
                List<?> spiritList = (List<?>) spiritsField.get(recipe);
                if (spiritList != null) {
                    for (Object swc : spiritList) {
                        try {
                            Optional<Object> itemOpt = Reflect.invoke(swc, "getItem");
                            if (itemOpt.isPresent() && itemOpt.get() instanceof Item it) {
                                int count = Reflect.getIntField(swc, "count").orElse(1);
                                result.add(new IngredientSpec(Ingredient.of(it), count));
                            }
                        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
                    }
                }
            }

            return result.isEmpty() ? null : result;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RSIntegrationMod.LOGGER.debug("[RSI] Lodestone IngredientWithCount parse failed for {}: {}",
                    recipe.getClass().getName(), e.toString());
            return null;
        }
    }

    /**
     * 只解析一次可选的 Lodestone 类型。没有安装 Lodestone/Malum 时类缺失是正常情况，
     * 不应为每个配方重复探测或打印堆栈。
     */
    @Nullable
    private static IngredientWithCountProbe resolveIngredientWithCountProbe() {
        IngredientWithCountProbe cached = ingredientWithCountProbe;
        if (cached == UNAVAILABLE_INGREDIENT_WITH_COUNT) return null;
        if (cached != null) return cached;

        synchronized (CraftPacketUtils.class) {
            cached = ingredientWithCountProbe;
            if (cached != null) {
                return cached == UNAVAILABLE_INGREDIENT_WITH_COUNT ? null : cached;
            }
            try {
                Class<?> type = Class.forName(INGREDIENT_WITH_COUNT_CLASS, false,
                        CraftPacketUtils.class.getClassLoader());
                Field ingredientField = type.getField("ingredient");
                Field countField = type.getField("count");
                ingredientField.setAccessible(true);
                countField.setAccessible(true);
                cached = new IngredientWithCountProbe(type, ingredientField, countField);
            } catch (ClassNotFoundException | LinkageError e) {
                // 这是未安装相关可选依赖时的正常情况，不记录逐配方告警。
                cached = UNAVAILABLE_INGREDIENT_WITH_COUNT;
            } catch (ReflectiveOperationException | RuntimeException e) {
                RSIntegrationMod.LOGGER.warn("[RSI] Lodestone IngredientWithCount API unavailable: {}",
                        e.toString());
                cached = UNAVAILABLE_INGREDIENT_WITH_COUNT;
            }
            ingredientWithCountProbe = cached;
            return cached == UNAVAILABLE_INGREDIENT_WITH_COUNT ? null : cached;
        }
    }

    public static int readIngredientCount(@Nullable Object iwcObj, int fallback) {
        if (iwcObj == null) return fallback;
        return Reflect.getIntField(iwcObj, "count").orElse(fallback);
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<IngredientSpec> tryExtractRitualBasedSpecs(Object recipe) {
        List<IngredientSpec> specs = new ArrayList<>();

        try {
            Field mainField = findAnyField(recipe.getClass(), "mainIngredient");
            if (mainField != null && Ingredient.class.isAssignableFrom(mainField.getType())) {
                mainField.setAccessible(true);
                Ingredient main = (Ingredient) mainField.get(recipe);
                if (main != null && !main.isEmpty()) specs.add(new IngredientSpec(main, 1));
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }

        try {
            Field inputsField = findAnyField(recipe.getClass(), "inputs");
            if (inputsField != null && List.class.isAssignableFrom(inputsField.getType())) {
                inputsField.setAccessible(true);
                List<?> inputs = (List<?>) inputsField.get(recipe);
                if (inputs != null) {
                    for (Object ri : inputs) {
                        try {
                            Field ingField = findAnyField(ri.getClass(), "ingredient");
                            Field amtField = findAnyField(ri.getClass(), "amount");
                            if (ingField != null && Ingredient.class.isAssignableFrom(ingField.getType())) {
                                ingField.setAccessible(true);
                                Ingredient ing = (Ingredient) ingField.get(ri);
                                if (ing != null && !ing.isEmpty()) {
                                    int amt = 1;
                                    if (amtField != null) {
                                        amtField.setAccessible(true);
                                        amt = Math.max(1, amtField.getInt(ri));
                                    }
                                    specs.add(new IngredientSpec(ing, amt));
                                }
                            }
                        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
                    }
                }
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }

        return specs.isEmpty() ? null : specs;
    }

    private static Field findAnyField(Class<?> clazz, String name) {
        return Reflect.findField(clazz, name).orElse(null);
    }

    /**
     * 同步补齐普通合成中间物。实体机器和虚拟工作流必须由外层 DAG 统一规划，
     * 这里仅允许通用合成配方内联执行。
     */
    private static boolean tryResolveGenericChainInline(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            Ingredient ingredient, int count) {
        Map<StackKey, Long> available = MaterialSources.listAllAvailable(player, endpoint);
        List<IngredientSpec> specs = List.of(new IngredientSpec(ingredient, count));
        List<String> missing = new ArrayList<>();
        List<ResourceLocation> genericSteps = CraftingResolver.resolveStepsForSpecs(
                specs, available, player.serverLevel(), missing);
        if (!missing.isEmpty()) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI] tryResolveGenericChainInline: generic resolver could not resolve: {}",
                    missing);
            return false;
        }
        if (genericSteps.isEmpty()) return false;

        CraftChatNotifier.sendInfo(player, "rsi.generic.info.auto_crafting", genericSteps.size());
        List<ResolutionStep> wrapped = new ArrayList<>(genericSteps.size());
        for (ResourceLocation id : genericSteps) {
            wrapped.add(new ResolutionStep(id, ModType.GENERIC,
                    new ResourceLocation("minecraft:crafting")));
        }
        return executeCraftingSteps(player, wrapped, endpoint);
    }

    /** 按绑定网络 → 玩家背包顺序提取材料，缺失且开启自动合成时尝试内联补齐中间品。 */
    public static ItemStack ensureMaterialAvailable(ServerPlayer player, ResourceKey<Level> altarDim,
                                                     BlockPos altarPos, Ingredient ingredient, int count) {
        return ensureMaterialAvailable(player, altarDim, altarPos, ingredient, count, null, null);
    }

    /** 带账本版本：ledger 非空时仅记账预留而不物理提取；内联补齐中间品仍即时写入存储。 */
    public static ItemStack ensureMaterialAvailable(ServerPlayer player, ResourceKey<Level> altarDim,
                                                     BlockPos altarPos, Ingredient ingredient, int count,
                                                     @Nullable ExtractionLedger ledger) {
        return ensureMaterialAvailable(player, altarDim, altarPos, ingredient, count, ledger, null);
    }

    /** 复用规划阶段选定的存储端点执行取料或账本预留，避免重新解析丢失无线终端上下文。 */
    public static ItemStack ensureMaterialAvailable(ServerPlayer player, ResourceKey<Level> altarDim,
                                                     BlockPos altarPos, Ingredient ingredient, int count,
                                                     @Nullable ExtractionLedger ledger,
                                                     @Nullable CraftStorageEndpoint preferredEndpoint) {
        if (ledger != null) {
            CraftStorageEndpoint endpoint = preferredEndpoint != null
                    ? preferredEndpoint : ledger.storageEndpoint();
            if (ledger.usesTaskAccount()) return ledger.reserve(ingredient, count, endpoint, player, altarDim, altarPos);
            List<CraftStorageEndpoint> candidates = new ArrayList<>();
            if (endpoint != null) {
                ItemStack preferred = ledger.reserve(
                        ingredient, count, endpoint, player, altarDim, altarPos);
                if (!preferred.isEmpty()) return preferred;
                candidates.add(endpoint);
            }
            for (CraftStorageEndpoint resolved :
                    resolveEndpointCandidatesForCraft(player, altarDim, altarPos)) {
                boolean duplicate = candidates.stream().anyMatch(existing ->
                        endpointEquals(existing, resolved));
                if (!duplicate) candidates.add(resolved);
            }
            ItemStack reserved = ItemStack.EMPTY;
            if (candidates.isEmpty()) {
                reserved = ledger.reserve(
                        ingredient, count, (CraftStorageEndpoint) null,
                        player, altarDim, altarPos);
            } else {
                int firstUntried = endpoint == null ? 0 : 1;
                for (int i = firstUntried; i < candidates.size(); i++) {
                    CraftStorageEndpoint candidate = candidates.get(i);
                    reserved = ledger.reserve(
                            ingredient, count, candidate, player, altarDim, altarPos);
                    if (!reserved.isEmpty()) {
                        endpoint = candidate;
                        break;
                    }
                }
            }
            if (!reserved.isEmpty()) return reserved;

            if (RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() && !ingredient.isEmpty()
                    && !candidates.isEmpty()) {
                for (CraftStorageEndpoint candidate : candidates) {
                    if (!tryResolveGenericChainInline(player, candidate, ingredient, count)) continue;
                    // 内联补齐写入了新中间品，需刷新账本缓存的网络快照后再预留。
                    ledger.invalidateNetworkSnapshot();
                    reserved = ledger.reserve(ingredient, count, candidate,
                            player, altarDim, altarPos);
                    if (!reserved.isEmpty()) {
                        endpoint = candidate;
                        return reserved;
                    }
                }
            }
            return ItemStack.EMPTY;
        }

        List<CraftStorageEndpoint> candidates = resolveEndpointCandidatesForCraft(
                player, altarDim, altarPos);
        CraftStorageEndpoint endpoint = null;
        ItemStack result = ItemStack.EMPTY;
        for (CraftStorageEndpoint candidate : candidates) {
            result = candidate.extractMatching(player, ingredient, count, false)
                    .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) {
                endpoint = candidate;
                break;
            }
        }
        if (!result.isEmpty()) return result;
        result = extractFromPlayerInventoryAggregated(player, ingredient, count);
        if (!result.isEmpty()) return result;

        if (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) return ItemStack.EMPTY;
        if (ingredient.isEmpty()) return ItemStack.EMPTY;
        boolean crafted = false;
        for (CraftStorageEndpoint candidate : candidates) {
            if (!tryResolveGenericChainInline(player, candidate, ingredient, count)) continue;
            endpoint = candidate;
            crafted = true;
            break;
        }
        if (!crafted) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.auto_craft_failed");
            return ItemStack.EMPTY;
        }

        for (CraftStorageEndpoint candidate : candidates) {
            MaterialSources.invalidateFor(player, candidate);
            result = candidate.extractMatching(player, ingredient, count, false)
                    .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) break;
        }
        if (!result.isEmpty()) return result;
        result = extractFromPlayerInventoryAggregated(player, ingredient, count);
        if (!result.isEmpty()) return result;
        return ItemStack.EMPTY;
    }

    private static boolean endpointEquals(CraftStorageEndpoint left,
                                          CraftStorageEndpoint right) {
        if (left == right) return true;
        try {
            return left.session().reference().equals(right.session().reference());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** 优先解析机器绑定的存储端点，其次取玩家当前/默认端点。 */
    public static Optional<CraftStorageEndpoint> resolveEndpointForCraft(
            ServerPlayer player, @Nullable ResourceKey<Level> altarDim,
            @Nullable BlockPos altarPos) {
        List<CraftStorageEndpoint> candidates = resolveEndpointCandidatesForCraft(
                player, altarDim, altarPos);
        return candidates.isEmpty() ? Optional.empty() : Optional.of(candidates.get(0));
    }

    /** 机器绑定优先，当前终端/默认存储作为后备。 */
    static List<CraftStorageEndpoint> resolveEndpointCandidatesForCraft(
            ServerPlayer player, @Nullable ResourceKey<Level> altarDim,
            @Nullable BlockPos altarPos) {
        List<CraftStorageEndpoint> endpoints = new ArrayList<>(2);
        CraftStorageEndpoints.resolveBinding(player, altarDim, altarPos)
                .ifPresent(endpoints::add);
        StorageRestockSupport.resolve(player).ifPresent(candidate -> {
            String candidateId = candidate.session().reference().networkId();
            String candidateBackend = candidate.session().reference().backendId().value();
            boolean duplicate = endpoints.stream().anyMatch(existing ->
                    candidateBackend.equals(existing.session().reference().backendId().value())
                            && candidateId.equals(existing.session().reference().networkId()));
            if (!duplicate) endpoints.add(candidate);
        });
        return List.copyOf(endpoints);
    }

    /** 为需要燃烧燃料的机器估算燃料消耗并加入材料需求。 */
    public static void addFuelToMaterials(Map<Item, Long> itemAvailable,
                                           Map<Item, Ingredient> itemSource,
                                           Map<Item, Long> neededCounts,
                                           long requiredBurnUnits) {
        if (requiredBurnUnits <= 0L) return;
        Item bestFuel = null;
        int bestBurnTime = 0;
        long bestCoverage = -1L;
        for (var entry : itemAvailable.entrySet()) {
            try {
                int burnTime = ForgeHooks.getBurnTime(
                        new ItemStack(entry.getKey()), null);
                long coverage = SaturatingLongMath.multiply(
                        Math.max(0L, entry.getValue()), Math.max(0, burnTime));
                if (burnTime > 0 && coverage > bestCoverage) {
                    bestCoverage = coverage;
                    bestBurnTime = burnTime;
                    bestFuel = entry.getKey();
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI] Fuel detection failed", e);
            }
        }
        if (bestFuel == null) {
            bestFuel = Items.COAL;
            bestBurnTime = Math.max(1, ForgeHooks.getBurnTime(
                    new ItemStack(bestFuel), null));
        }
        long fuelNeeded = InputConsumption.fuel(1L).requiredPhysicalAmount(
                requiredBurnUnits, 1L, Math.max(1, bestBurnTime));
        neededCounts.merge(bestFuel, fuelNeeded, SaturatingLongMath::signedAdd);
        itemSource.putIfAbsent(bestFuel, Ingredient.of(bestFuel));
    }

    /** 估算一次或多次配方操作需要消耗多少燃烧值。 */
    public static long estimatedFuelBurnUnits(@Nullable Recipe<?> recipe, int executions) {
        int perOperation = fuelBurnUnitsPerOperation(recipe);
        return SaturatingLongMath.multiply(
                Math.max(1, executions), Math.max(1, perOperation));
    }

    private static int fuelBurnUnitsPerOperation(@Nullable Recipe<?> recipe) {
        if (recipe == null) return 200;
        // 直接类型化读取避免生产环境只有 SRG 方法名时误回退到 200 刻。
        if (recipe instanceof AbstractCookingRecipe cookingRecipe) {
            int cookingTime = cookingRecipe.getCookingTime();
            if (cookingTime > 0) return cookingTime;
        }
        for (String methodName : List.of(
                "getCookTime", "getCookingTime", "getIncubationTime", "m_43753_")) {
            try {
                Method method = recipe.getClass().getMethod(methodName);
                method.trySetAccessible();
                Object value = method.invoke(recipe);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        for (String fieldName : List.of(
                "cookingTime", "cookTime", "incubationTime", "f_43732_")) {
            Optional<Field> field = Reflect.findField(recipe.getClass(), fieldName);
            if (field.isEmpty()) continue;
            try {
                field.get().setAccessible(true);
                Object value = field.get().get(recipe);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return 200;
    }
}
