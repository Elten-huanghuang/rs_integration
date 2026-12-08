package com.huanghuang.rsintegration.mods.arsnouveau;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningThreadContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

public final class ArsDynamicApparatusRecipe {
    private ArsDynamicApparatusRecipe() {}

    public static boolean isSupported(Recipe<?> recipe) {
        return recipe != null && ArsRecipeClassifier.isDynamicApparatus(
                ArsTileAccess.recipeTypeId(recipe));
    }

    static void registerTargets() {
        DynamicTargetRecipeProvider.register(ArsDynamicApparatusRecipe::isSupported,
                (recipe, output, level, base) -> ArsDynamicApparatusRecipe.freezeTarget(recipe, output, level),
                (recipe, registries, shown, carried) -> {
                    ItemStack canonical = canonicalEnchantmentOutput(recipe);
                    if (!canonical.isEmpty()) return List.of(new DynamicTargetRecipeProvider.Variant(canonical));
                    return shown.stream().map(output -> validatedOutput(recipe, output)).filter(stack -> !stack.isEmpty())
                            .map(DynamicTargetRecipeProvider.Variant::new).toList();
                });
    }

    @Nullable
    @SuppressWarnings("unchecked")
    static DynamicTargetRecipeProvider.Target freezeTarget(
            Recipe<?> recipe, @Nullable ItemStack requested, @Nullable ServerLevel level) {
        ItemStack output = validatedOutput(recipe, requested);
        if (output.isEmpty()) return null;
        List<IngredientSpec> inputs = buildMaterials(recipe, output);
        if (inputs.isEmpty()) return null;
        if (level == null) return new DynamicTargetRecipeProvider.Target(output, inputs, List.of());

        PlanningThreadContext.requireMainThread("新生魔艺升级配方冻结");
        if (!level.getServer().isSameThread()) {
            throw new PlanningThreadContext.MainThreadPlanningRequiredException("新生魔艺升级配方冻结");
        }
        return new DynamicTargetRecipeProvider.Target(output, inputs,
                freezePredecessors(recipe, inputs.get(0).ingredient().getItems()[0],
                        level.getRecipeManager().getAllRecipesFor((RecipeType<Recipe<Container>>) recipe.getType())));
    }

    static List<RecipeNode> freezePredecessors(
            Recipe<?> root, ItemStack requested, List<? extends Recipe<?>> recipes) {
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        boolean armor = ArsRecipeClassifier.TYPE_ARMOR_UPGRADE.equals(ArsTileAccess.recipeTypeId(root));
        String levelField = armor ? "tier" : "enchantLevel";
        int targetLevel = Reflect.<Integer>getField(root, levelField).orElse(0);
        if (targetLevel > 64) throw new DynamicTargetRecipeProvider.FreezeLimit();
        if (targetLevel <= 1) return List.of();

        Enchantment enchantment = armor ? null : Reflect.<Enchantment>getField(root, "enchantment").orElse(null);
        Map<Integer, List<Recipe<?>>> candidates = new LinkedHashMap<>();
        for (Recipe<?> candidate : recipes) {
            budget.checkpoint();
            if (!armor && Reflect.getField(candidate, "enchantment").orElse(null) != enchantment) continue;
            int candidateLevel = Reflect.<Integer>getField(candidate, levelField).orElse(0);
            if (candidateLevel > 0 && candidateLevel < targetLevel) {
                candidates.computeIfAbsent(candidateLevel, ignored -> new ArrayList<>()).add(candidate);
            }
        }
        var type = new ResourceLocation(ArsTileAccess.recipeTypeId(root));
        List<RecipeNode> nodes = new ArrayList<>();
        ItemStack wanted = requested;
        for (int tier = targetLevel - 1; tier > 0; tier--) {
            ItemStack next = ItemStack.EMPTY;
            for (Recipe<?> candidate : candidates.getOrDefault(tier, List.of())) {
                budget.checkpoint();
                List<IngredientSpec> specs = buildMaterials(candidate, wanted);
                if (specs.isEmpty()) continue;
                RecipeNode node = ImmutableRecipeGraphProjector.projectRecipe(
                        candidate, wanted, specs, ModIds.ID_ARS_APPARATUS, type);
                if (node == null) continue;
                nodes.add(node.withBoundExecutionOutput());
                // 同级配方可有不同基座材料，但中心物品由同一个目标逆推。
                next = specs.get(0).ingredient().getItems()[0];
            }
            if (next.isEmpty()) break;
            wanted = next;
        }
        budget.checkpoint();
        return List.copyOf(nodes);
    }

    public static ItemStack deriveInput(Recipe<?> recipe, @Nullable ItemStack requestedOutput) {
        if (recipe == null) {
            return ItemStack.EMPTY;
        }
        String typeId = ArsTileAccess.recipeTypeId(recipe);
        if (ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(typeId)) {
            int level = Reflect.<Integer>getField(recipe, "enchantLevel").orElse(0);
            Enchantment enchantment = Reflect.<Enchantment>getField(recipe, "enchantment").orElse(null);
            if (level < 1 || enchantment == null) return ItemStack.EMPTY;
            return buildEnchantmentInput(enchantment, level);
        }
        if (ArsRecipeClassifier.TYPE_ARMOR_UPGRADE.equals(typeId)) {
            if (requestedOutput == null || requestedOutput.isEmpty()) return ItemStack.EMPTY;
            int tier = Reflect.<Integer>getField(recipe, "tier").orElse(-1);
            if (tier < 1) return ItemStack.EMPTY;
            ItemStack input = requestedOutput.copyWithCount(1);
            if (!setArmorTier(input, tier - 1)) return ItemStack.EMPTY;
            if (tier == 1) {
                stripDefaultTierZeroPerkData(input);
                if (input.getTag() != null && input.getTag().isEmpty()) input.setTag(null);
            }
            return input;
        }
        return ItemStack.EMPTY;
    }

    /** 使用原模组计算产物，拒绝伪造 NBT。 */
    public static ItemStack validatedOutput(Recipe<?> recipe, @Nullable ItemStack requestedOutput) {
        if (recipe != null && ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(
                ArsTileAccess.recipeTypeId(recipe))) {
            ItemStack canonical = canonicalEnchantmentOutput(recipe);
            if (canonical.isEmpty()) return ItemStack.EMPTY;
            if (requestedOutput != null && !requestedOutput.isEmpty()
                    && !ItemStack.isSameItemSameTags(canonical, requestedOutput)) {
                return ItemStack.EMPTY;
            }
            return canonical;
        }
        ItemStack input = deriveInput(recipe, requestedOutput);
        if (input.isEmpty()) return ItemStack.EMPTY;
        ItemStack machineInput = prepareMachineInput(recipe, input, requestedOutput);
        if (machineInput.isEmpty()) return ItemStack.EMPTY;
        ItemStack computed = computeOutput(recipe, machineInput);
        if (computed.isEmpty() || requestedOutput == null
                || !ItemStack.isSameItemSameTags(computed, requestedOutput)) {
            return ItemStack.EMPTY;
        }
        return computed.copyWithCount(1);
    }

    public static ItemStack canonicalEnchantmentOutput(Recipe<?> recipe) {
        if (recipe == null || !ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(
                ArsTileAccess.recipeTypeId(recipe))) {
            return ItemStack.EMPTY;
        }
        int level = Reflect.<Integer>getField(recipe, "enchantLevel").orElse(0);
        Enchantment enchantment = Reflect.<Enchantment>getField(recipe, "enchantment").orElse(null);
        if (level < 1 || enchantment == null) return ItemStack.EMPTY;
        return buildEnchantmentOutput(buildEnchantmentInput(enchantment, level), enchantment, level);
    }

    public static List<IngredientSpec> buildMaterials(Recipe<?> recipe,
                                                       @Nullable ItemStack requestedOutput) {
        ItemStack input = deriveInput(recipe, requestedOutput);
        if (input.isEmpty() || validatedOutput(recipe, requestedOutput).isEmpty()) return List.of();

        List<IngredientSpec> specs = new ArrayList<>();
        specs.add(new IngredientSpec(StrictNBTIngredient.of(input), 1, DemandRole.CONSUMED));
        List<Ingredient> pedestalItems = Reflect.<List<Ingredient>>getField(recipe, "pedestalItems")
                .orElse(List.of());
        for (Ingredient ingredient : pedestalItems) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1, DemandRole.CONSUMED));
            }
        }
        return List.copyOf(specs);
    }

    /** 一级升级临时恢复 JEI 的空 perk 标签；扣料和失败退款仍用原材料身份。 */
    public static ItemStack prepareMachineInput(Recipe<?> recipe, ItemStack materialInput,
                                                @Nullable ItemStack requestedOutput) {
        if (recipe == null || materialInput == null || materialInput.isEmpty()) {
            return ItemStack.EMPTY;
        }
        if (!ArsRecipeClassifier.TYPE_ARMOR_UPGRADE.equals(ArsTileAccess.recipeTypeId(recipe))) {
            return materialInput.copyWithCount(1);
        }
        int tier = Reflect.<Integer>getField(recipe, "tier").orElse(-1);
        if (tier != 1 || requestedOutput == null || requestedOutput.isEmpty()) {
            return materialInput.copyWithCount(1);
        }
        ItemStack machineInput = requestedOutput.copyWithCount(1);
        return setArmorTier(machineInput, 0) ? machineInput : ItemStack.EMPTY;
    }

    /**
     * 撤销投放前由 RSI 补入的临时 NBT，保留原材料身份。
     * 仅还原仍与投放模板完全一致的实物；产物或外部替换物保持原样，
     * 交由通用回收追踪拒绝认领。数量始终来自实际读取或提取的堆叠。
     */
    static ItemStack restorePreparedInput(ItemStack materialInput, ItemStack preparedInput,
                                          ItemStack actual) {
        return ItemStack.isSameItemSameTags(preparedInput, actual)
                ? materialInput.copyWithCount(actual.getCount()) : actual;
    }

    private static ItemStack invokeGetResult(Recipe<?> recipe, ItemStack input) {
        try {
            for (Class<?> type = recipe.getClass(); type != null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!method.getName().equals("getResult") || method.getParameterCount() != 3
                            || !ItemStack.class.isAssignableFrom(method.getReturnType())) continue;
                    method.setAccessible(true);
                    Object result = method.invoke(recipe, List.of(), input.copy(), null);
                    return result instanceof ItemStack stack ? stack : ItemStack.EMPTY;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-ArsApparatus] Failed to compute dynamic recipe output for {}",
                    recipe.getId(), exception);
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack computeOutput(Recipe<?> recipe, ItemStack input) {
        if (ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(ArsTileAccess.recipeTypeId(recipe))) {
            int level = Reflect.<Integer>getField(recipe, "enchantLevel").orElse(0);
            Enchantment enchantment = Reflect.<Enchantment>getField(recipe, "enchantment").orElse(null);
            if (level < 1 || enchantment == null) return ItemStack.EMPTY;
            return buildEnchantmentOutput(input, enchantment, level);
        }
        return invokeGetResult(recipe, input);
    }

    static ItemStack buildEnchantmentInput(Enchantment enchantment, int level) {
        if (enchantment == null || level < 1) return ItemStack.EMPTY;
        if (level == 1) return new ItemStack(Items.BOOK);
        return EnchantedBookItem.createForEnchantment(
                new EnchantmentInstance(enchantment, level - 1));
    }

    static ItemStack buildEnchantmentOutput(ItemStack input, Enchantment enchantment, int level) {
        if (input == null || input.isEmpty() || enchantment == null || level < 1) {
            return ItemStack.EMPTY;
        }
        ItemStack output = input.is(Items.BOOK)
                ? new ItemStack(Items.ENCHANTED_BOOK) : input.copyWithCount(1);
        Map<Enchantment, Integer> enchantments = EnchantmentHelper.getEnchantments(output);
        enchantments.put(enchantment, level);
        EnchantmentHelper.setEnchantments(enchantments, output);
        return output;
    }

    static void stripDefaultTierZeroPerkData(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasTag()) return;
        CompoundTag root = stack.getTag();
        if (root == null || !root.contains("an_stack_perks", Tag.TAG_COMPOUND)) return;
        CompoundTag perks = root.getCompound("an_stack_perks");
        if (perks.getInt("tier") != 0
                || !perks.getString("color").isEmpty()
                || !perks.getList("perks", Tag.TAG_COMPOUND).isEmpty()) {
            return;
        }
        for (String key : perks.getAllKeys()) {
            if (!key.equals("tier") && !key.equals("color") && !key.equals("perks")) return;
        }
        root.remove("an_stack_perks");
    }

    private static boolean setArmorTier(ItemStack stack, int tier) {
        try {
            Class<?> perkUtil = Class.forName("com.hollingsworth.arsnouveau.api.util.PerkUtil");
            Method getHolder = null;
            for (Method method : perkUtil.getMethods()) {
                if (method.getName().equals("getPerkHolder") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == ItemStack.class) {
                    getHolder = method;
                    break;
                }
            }
            if (getHolder == null) return false;
            Object holder = getHolder.invoke(null, stack);
            if (holder == null) return false;
            Method setTier = null;
            for (Method method : holder.getClass().getMethods()) {
                if (method.getName().equals("setTier") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == int.class) {
                    setTier = method;
                    break;
                }
            }
            if (setTier == null) return false;
            setTier.invoke(holder, tier);
            return true;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            RSIntegrationMod.LOGGER.warn("[RSI-ArsApparatus] Failed to derive armor upgrade input", exception);
            return false;
        }
    }
}
