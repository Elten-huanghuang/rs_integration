package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 通过反射读取可选的 KubeJS 配方语义。 */
public final class KubeJsCraftingSemantics {

    private static final String KJS_INTERFACE =
            "dev.latvian.mods.kubejs.recipe.special.KubeJSCraftingRecipe";
    private static final Map<Class<?>, Method> ACTION_METHODS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> STAGE_METHODS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> RESULT_METHODS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Boolean> KJS_TYPES = new ConcurrentHashMap<>();
    private static final Map<CraftingRecipe, List<IngredientSpec>> SPEC_CACHE = new ConcurrentHashMap<>();
    private static final Method ABSENT;
    private static final ClassValue<ActionAccessor> ACTION_ACCESSORS = new ClassValue<>() {
        @Override
        protected ActionAccessor computeValue(Class<?> type) {
            return ActionAccessor.resolve(type);
        }
    };
    private static final ClassValue<Method> PLAYER_STAGES_METHODS = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                return type.getMethod("kjs$getStages");
            } catch (ReflectiveOperationException ignored) {
                return ABSENT;
            }
        }
    };
    private static final ClassValue<Method> STAGES_HAS_METHODS = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                return type.getMethod("has", String.class);
            } catch (ReflectiveOperationException ignored) {
                return ABSENT;
            }
        }
    };

    static {
        try {
            ABSENT = KubeJsCraftingSemantics.class.getDeclaredMethod("absentMarker");
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private KubeJsCraftingSemantics() {}

    @SuppressWarnings("unused")
    private static void absentMarker() {}

    public static boolean isKubeJsRecipe(CraftingRecipe recipe) {
        if (recipe == null) return false;
        Class<?> type = recipe.getClass();
        return KJS_TYPES.computeIfAbsent(type, KubeJsCraftingSemantics::isKubeJsType);
    }

    public static boolean isFixedGrid(CraftingRecipe recipe) {
        return switch (recipe.getClass().getName()) {
            case "dev.latvian.mods.kubejs.recipe.special.ShapedKubeJSRecipe",
                 "dev.latvian.mods.kubejs.recipe.special.ShapelessKubeJSRecipe" -> hasNoPlanningHooks(recipe);
            default -> false;
        };
    }

    public static boolean hasNoPlanningHooks(CraftingRecipe recipe) {
        Class<?> type = recipe.getClass();
        Method actions = ACTION_METHODS.computeIfAbsent(type, KubeJsCraftingSemantics::findActionMethod);
        Method stage = STAGE_METHODS.computeIfAbsent(type, KubeJsCraftingSemantics::findStageMethod);
        Method result = resultHook(type);
        // 反射失配时不能把未知脚本行为当成普通工作台配方。
        if (actions == ABSENT || stage == ABSENT || result == ABSENT) return false;
        try {
            Object stageValue = stage.invoke(recipe);
            return actions.invoke(recipe) instanceof List<?> list && list.isEmpty()
                    && stageValue instanceof String text && text.isEmpty()
                    && result.invoke(recipe) == null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static Method resultHook(Class<?> type) {
        return RESULT_METHODS.computeIfAbsent(type, key -> {
            try {
                return key.getMethod("kjs$getModifyResult");
            } catch (ReflectiveOperationException ignored) {
                return ABSENT;
            }
        });
    }

    public static boolean hasUnfrozenResult(CraftingRecipe recipe) {
        return isKubeJsRecipe(recipe) && hasResultHook(recipe);
    }

    public static boolean hasResultHook(CraftingRecipe recipe) {
        Method hook = resultHook(recipe.getClass());
        if (hook == ABSENT) return true;
        try {
            return hook.invoke(recipe) != null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    private static boolean isKubeJsType(Class<?> type) {
        try {
            Class<?> kjs = Class.forName(KJS_INTERFACE, false, type.getClassLoader());
            return kjs.isAssignableFrom(type);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    public static List<IngredientSpec> extractSpecs(CraftingRecipe recipe) {
        if (!isKubeJsRecipe(recipe)) return null;
        return SPEC_CACHE.computeIfAbsent(recipe, key -> List.copyOf(
                applyIngredientActions(key, ingredientActions(key))));
    }

    public static void clearRecipeCache() {
        SPEC_CACHE.clear();
    }

    public static List<IngredientSpec> applyIngredientActions(CraftingRecipe recipe, List<?> actions) {
        List<Ingredient> ingredients = recipe.getIngredients();
        List<IngredientSpec> result = new ArrayList<>(ingredients.size());
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ingredient = ingredients.get(i);
            if (ingredient == null || ingredient.isEmpty()) {
                result.add(IngredientSpec.EMPTY);
                continue;
            }
            int gridIndex = CraftingGridLayout.craftingGridSlot(recipe, i);
            List<CandidateRole> candidates = new ArrayList<>();
            for (ItemStack candidate : ingredient.getItems()) {
                if (candidate == null || candidate.isEmpty()) continue;
                candidates.add(classifyCandidate(recipe, ingredients, actions, gridIndex,
                        candidate.copyWithCount(1)));
            }
            if (candidates.isEmpty()) {
                result.add(new IngredientSpec(ingredient, 1,
                        CraftingIngredientRoles.craftingDemandRole(ingredient)));
                continue;
            }

            // 过滤器只匹配标签中的部分变体时，优先保留仍能复用的候选。
            InputConsumption selectedConsumption = preferredConsumption(candidates);
            DemandRole selectedRole = selectedConsumption.demandRole();
            List<ItemStack> selected = new ArrayList<>();
            for (CandidateRole candidate : candidates) {
                if (candidate.consumption().demandRole() == selectedRole) {
                    selected.add(candidate.stack());
                }
            }
            Ingredient selectedIngredient = selected.isEmpty()
                    ? ingredient : Ingredient.of(selected.stream());
            result.add(new IngredientSpec(selectedIngredient, 1, selectedConsumption));
        }
        return result;
    }

    private static InputConsumption preferredConsumption(List<CandidateRole> candidates) {
        DemandRole selectedRole = preferredRole(candidates);
        return candidates.stream()
                .map(CandidateRole::consumption)
                .filter(consumption -> consumption.demandRole() == selectedRole)
                .max(Comparator.comparingLong(InputConsumption::unitsPerOperation))
                .orElse(InputConsumption.consumed());
    }

    private static DemandRole preferredRole(List<CandidateRole> candidates) {
        boolean catalyst = candidates.stream()
                .anyMatch(c -> c.consumption().demandRole() == DemandRole.CATALYST);
        if (catalyst) return DemandRole.CATALYST;
        boolean durability = candidates.stream()
                .anyMatch(c -> c.consumption().demandRole() == DemandRole.DURABILITY);
        if (durability) return DemandRole.DURABILITY;
        boolean transformed = candidates.stream()
                .anyMatch(c -> c.consumption().demandRole() == DemandRole.TRANSFORMED);
        if (transformed) return DemandRole.TRANSFORMED;
        boolean returning = candidates.stream()
                .anyMatch(c -> c.consumption().demandRole() == DemandRole.CONTAINER_RETURNING);
        return returning ? DemandRole.CONTAINER_RETURNING : DemandRole.CONSUMED;
    }

    private static CandidateRole classifyCandidate(CraftingRecipe recipe, List<Ingredient> ingredients,
                                                   List<?> actions, int gridIndex, ItemStack candidate) {
        for (Object action : actions) {
            if (!matchesAction(action, gridIndex, candidate)) continue;
            String type = actionType(action);
            return switch (type) {
                case "keep" -> new CandidateRole(candidate, InputConsumption.catalyst());
                case "replace" -> new CandidateRole(candidate, InputConsumption.containerReturned());
                case "consume" -> new CandidateRole(candidate, InputConsumption.consumed());
                // KubeJS 的 damage 动作保留工具，仅消耗耐久，不能按执行次数复制工具。
                case "damage" -> new CandidateRole(candidate,
                        InputConsumption.durability(actionDamageAmount(action)));
                case "custom" -> classifyCustom(recipe, ingredients, gridIndex, candidate);
                default -> classifyNative(candidate);
            };
        }
        return classifyNative(candidate);
    }

    private static CandidateRole classifyNative(ItemStack candidate) {
        ItemStack remainder;
        try {
            remainder = candidate.getCraftingRemainingItem();
        } catch (RuntimeException ignored) {
            remainder = ItemStack.EMPTY;
        }
        if (remainder.isEmpty()) return new CandidateRole(candidate, InputConsumption.consumed());
        if (ItemStack.isSameItemSameTags(candidate, remainder)) {
            return new CandidateRole(candidate, InputConsumption.catalyst());
        }
        return new CandidateRole(candidate, InputConsumption.containerReturned());
    }

    private static CandidateRole classifyCustom(CraftingRecipe recipe, List<Ingredient> ingredients,
                                                int gridIndex, ItemStack candidate) {
        try {
            AbstractContainerMenu menu = new AbstractContainerMenu(null, -1) {
                @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }
                @Override public boolean stillValid(Player player) { return false; }
            };
            TransientCraftingContainer container = new TransientCraftingContainer(menu, 3, 3);
            for (int i = 0; i < ingredients.size() && i < 9; i++) {
                ItemStack[] options = ingredients.get(i).getItems();
                if (options.length > 0 && !options[0].isEmpty()) {
                    container.setItem(CraftingGridLayout.craftingGridSlot(recipe, i), options[0].copyWithCount(1));
                }
            }
            container.setItem(gridIndex, candidate.copyWithCount(1));
            NonNullList<ItemStack> remainders = recipe.getRemainingItems(container);
            ItemStack remainder = gridIndex < remainders.size()
                    ? remainders.get(gridIndex) : ItemStack.EMPTY;
            if (remainder == null || remainder.isEmpty()) {
                return new CandidateRole(candidate, InputConsumption.consumed());
            }
            if (ItemStack.isSameItemSameTags(candidate, remainder)) {
                return new CandidateRole(candidate, InputConsumption.catalyst());
            }
            return new CandidateRole(candidate, InputConsumption.containerReturned());
        } catch (Throwable error) {
            RsiCore.LOGGER.debug("[RSI-KubeJS] custom ingredient action could not be classified", error);
            return new CandidateRole(candidate, InputConsumption.transformed());
        }
    }

    public static boolean hasFixedWear(CraftingRecipe recipe, int specIndex, IngredientSpec spec) {
        if (!isKubeJsRecipe(recipe)) return false;
        var actions = ingredientActions(recipe);
        int slot = CraftingGridLayout.craftingGridSlot(recipe, specIndex);
        for (ItemStack candidate : spec.ingredient().getItems()) {
            if (candidate.isEmpty()) continue;
            // 两个受控状态必须与同一条固定消耗规则一致；无法判定的动作留给兼容路径。
            ItemStack fresh = candidate.copyWithCount(1);
            fresh.setDamageValue(0);
            ItemStack worn = fresh.copy();
            worn.setDamageValue(Math.max(0, worn.getMaxDamage() - 1));
            for (ItemStack input : List.of(fresh, worn)) {
                Object action = actions.stream().filter(value -> matchesAction(value, slot, input))
                        .findFirst().orElse(null);
                if (action == null || !"damage".equals(actionType(action))
                        || actionDamageAmount(action) != spec.consumption().unitsPerOperation()) return false;
            }
        }
        return true;
    }

    @Nullable
    public static ItemStack fixedReplacement(CraftingRecipe recipe, int specIndex) {
        if (!isKubeJsRecipe(recipe)) return null;
        List<IngredientSpec> specs = extractSpecs(recipe);
        if (specs == null || specIndex >= specs.size()) return null;
        int slot = CraftingGridLayout.craftingGridSlot(recipe, specIndex);
        List<?> actions = ingredientActions(recipe);
        ItemStack common = null;
        for (ItemStack candidate : specs.get(specIndex).ingredient().getItems()) {
            if (candidate.isEmpty()) continue;
            Object action = actions.stream().filter(value -> matchesAction(value, slot, candidate))
                    .findFirst().orElse(null);
            if (action == null || !"replace".equals(actionType(action))) return null;
            ItemStack replacement = CraftingGridLayout.computeRemaindersBySpec(
                    recipe, inputAt(specIndex, candidate), specs).get(specIndex);
            if (common != null && !ItemStack.matches(common, replacement)) return null;
            common = replacement;
        }
        return common;
    }

    private static ItemStack[] inputAt(int specIndex, ItemStack stack) {
        ItemStack[] inputs = new ItemStack[specIndex + 1];
        inputs[specIndex] = stack.copyWithCount(1);
        return inputs;
    }

    private static int actionDamageAmount(Object action) {
        ActionAccessor accessor = ACTION_ACCESSORS.get(action.getClass());
        for (Method method : accessor.damageMethods()) {
            if (method == null) continue;
            try {
                Object value = method.invoke(action);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        for (Field field : accessor.damageFields()) {
            if (field == null) continue;
            try {
                Object value = field.get(action);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return 1;
    }

    private static List<?> ingredientActions(CraftingRecipe recipe) {
        Method method = ACTION_METHODS.computeIfAbsent(recipe.getClass(), KubeJsCraftingSemantics::findActionMethod);
        if (method == ABSENT) return List.of();
        try {
            Object value = method.invoke(recipe);
            return value instanceof List<?> list ? list : List.of();
        } catch (ReflectiveOperationException e) {
            return List.of();
        }
    }

    private static Method findActionMethod(Class<?> type) {
        try {
            Method method = type.getMethod("kjs$getIngredientActions");
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException ignored) {
            return ABSENT;
        }
    }

    private static String actionType(Object action) {
        ActionAccessor accessor = ACTION_ACCESSORS.get(action.getClass());
        if (accessor.getTypeMethod() != null) {
            try {
                Object value = accessor.getTypeMethod().invoke(action);
                return value == null ? "" : value.toString().toLowerCase(Locale.ROOT);
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return accessor.fallbackType();
    }

    private static boolean matchesAction(Object action, int gridIndex, ItemStack candidate) {
        ActionAccessor accessor = ACTION_ACCESSORS.get(action.getClass());
        if (accessor.checkFilterMethod() != null) {
            try {
                return Boolean.TRUE.equals(accessor.checkFilterMethod().invoke(action, gridIndex, candidate));
            } catch (ReflectiveOperationException ignored) {
            }
        }
        // 部分 1.20 版本没有 checkFilter 方法，改读公开过滤字段。
        if (accessor.filterIndexField() == null || accessor.filterIngredientField() == null) {
            return false;
        }
        try {
            int expectedIndex = accessor.filterIndexField().getInt(action);
            if (expectedIndex >= 0 && expectedIndex != gridIndex) return false;

            Object filter = accessor.filterIngredientField().get(action);
            return !(filter instanceof Ingredient ingredient) || ingredient.test(candidate);
        } catch (ReflectiveOperationException unavailable) {
            // 读不到过滤器时，不能把动作套用到所有输入槽。
            return false;
        }
    }

    public static boolean hasRequiredStage(CraftingRecipe recipe, @Nullable ServerPlayer player) {
        if (!isKubeJsRecipe(recipe)) return true;
        Method method = STAGE_METHODS.computeIfAbsent(recipe.getClass(), KubeJsCraftingSemantics::findStageMethod);
        if (method == ABSENT) return true;
        try {
            Object stage = method.invoke(recipe);
            if (stage == null || stage.toString().isBlank()) return true;
            if (player == null) return false;
            Method stagesMethod = PLAYER_STAGES_METHODS.get(player.getClass());
            if (stagesMethod == ABSENT) return true;
            Object stages = stagesMethod.invoke(player);
            if (stages == null) return false;
            Method has = STAGES_HAS_METHODS.get(stages.getClass());
            if (has == ABSENT) return true;
            return Boolean.TRUE.equals(has.invoke(stages, stage.toString()));
        } catch (ReflectiveOperationException ignored) {
            // 旧版本没有阶段桥接，沿用无阶段限制的行为。
            return true;
        }
    }

    private static Method findStageMethod(Class<?> type) {
        try {
            Method method = type.getMethod("kjs$getStage");
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException ignored) {
            return ABSENT;
        }
    }

    private record CandidateRole(ItemStack stack, InputConsumption consumption) {}

    private record ActionAccessor(
            @Nullable Method getTypeMethod,
            String fallbackType,
            @Nullable Method checkFilterMethod,
            @Nullable Field filterIndexField,
            @Nullable Field filterIngredientField,
            Method[] damageMethods,
            Field[] damageFields
    ) {
        static ActionAccessor resolve(Class<?> type) {
            Method getType = findPublicMethod(type, "getType");
            String simpleName = type.getSimpleName().toLowerCase(Locale.ROOT);
            String fallback = simpleName.endsWith("action")
                    ? simpleName.substring(0, simpleName.length() - "action".length())
                    : "";
            Method checkFilter = findPublicMethod(type, "checkFilter", int.class, ItemStack.class);
            Field filterIndex = findPublicField(type, "filterIndex");
            Field filterIngredient = findPublicField(type, "filterIngredient");
            // 缓存访问器，不缓存命中顺序：同类动作的首个成员可能返回无效值。
            return new ActionAccessor(getType, fallback, checkFilter, filterIndex, filterIngredient,
                    new Method[]{findPublicMethod(type, "getAmount"), findPublicMethod(type, "getDamage")},
                    new Field[]{findDeclaredField(type, "amount"), findDeclaredField(type, "damage")});
        }

        @Nullable
        private static Method findPublicMethod(Class<?> type, String name, Class<?>... params) {
            try {
                return type.getMethod(name, params);
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }

        @Nullable
        private static Field findPublicField(Class<?> type, String name) {
            try {
                return type.getField(name);
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }

        @Nullable
        private static Field findDeclaredField(Class<?> type, String name) {
            try {
                Field field = type.getDeclaredField(name);
                return field.trySetAccessible() ? field : null;
            } catch (ReflectiveOperationException | SecurityException ignored) {
                return null;
            }
        }
    }
}
