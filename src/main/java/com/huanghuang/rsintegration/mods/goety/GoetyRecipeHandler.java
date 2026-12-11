package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class GoetyRecipeHandler extends AbstractRecipeHandler {
    public static final String BRAZIER_TYPE_ID = "goety_brazier";
    private static final String RITUAL_CLASS = "com.Polarice3.Goety.common.crafting.RitualRecipe";
    private static final String BRAZIER_CLASS = "com.Polarice3.Goety.common.crafting.BrazierRecipe";

    private final String modTypeId;
    private final String supportedRecipeClass;

    private GoetyRecipeHandler(String modTypeId, String supportedRecipeClass) {
        this.modTypeId = modTypeId;
        this.supportedRecipeClass = supportedRecipeClass;
    }

    public static GoetyRecipeHandler ritual() {
        return new GoetyRecipeHandler("goety", RITUAL_CLASS);
    }

    public static GoetyRecipeHandler brazier() {
        return new GoetyRecipeHandler(BRAZIER_TYPE_ID, BRAZIER_CLASS);
    }

    public static boolean requiresManualConfirmation(Recipe<?> recipe) {
        if (!isRitualRecipe(recipe)) return false;
        Object ritual = ritualOf(recipe);
        return ritual == null || GoetyRitualPolicy.classify(recipe, ritual)
                == GoetyRitualPolicy.Execution.MANUAL_CONFIRMATION;
    }

    @Override
    public boolean isManualConfirmationRecipe(Recipe<?> recipe) {
        return requiresManualConfirmation(recipe);
    }

    @Override
    public ModType modType() { return ModType.byId(modTypeId); }

    @Override
    public boolean cacheByRecipeClass() {
        // RitualRecipe automation eligibility depends on the individual recipe instance.
        return !RITUAL_CLASS.equals(supportedRecipeClass);
    }

    @Override
    public boolean preferHandlerIngredients() {
        // Goety ritual inputs include the activation item in addition to the ordinary ingredient list.
        return true;
    }

    public static boolean isRitualRecipe(Recipe<?> recipe) {
        return recipe != null && RITUAL_CLASS.equals(recipe.getClass().getName());
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        String cn = recipe.getClass().getName();
        if (!cn.equals(supportedRecipeClass)) return false;
        if (!cn.equals(RITUAL_CLASS)) return true;
        Object ritual = ritualOf(recipe);
        return ritual != null
                && GoetyRitualPolicy.classify(recipe, ritual) != GoetyRitualPolicy.Execution.UNSUPPORTED;
    }

    private boolean isManualRitual(Recipe<?> recipe) {
        return RITUAL_CLASS.equals(supportedRecipeClass) && requiresManualConfirmation(recipe);
    }

    @Override
    public boolean hasDeterministicPrimaryOutput(Recipe<?> recipe) {
        return !isManualRitual(recipe) && !isRuntimeTransformedSubstituteRecipe(recipe);
    }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        if (isManualRitual(recipe)) return TerminalMode.SIDE_EFFECT;
        // 替代仪式由实际激活卷轴决定结果；执行委托回收实物，不声明占位产物。
        return isRuntimeTransformedSubstituteRecipe(recipe) ? TerminalMode.ATTEMPTS : null;
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        // 原生仪式分别转移法杖能力、可用附魔并换算耐久，不复制某个输入槽的整份标签。
        return RITUAL_CLASS.equals(supportedRecipeClass) && isCraftItemRitual(ritualOf(recipe));
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return hasRuntimeDependentPrimaryNbt(recipe) || isRuntimeTransformedSubstituteRecipe(recipe);
    }

    static boolean isCraftItemRitual(Object ritual) {
        return ritual != null && ritual.getClass().getName().endsWith("CraftItemRitual");
    }

    public static boolean isRuntimeTransformedSubstituteRecipe(Recipe<?> recipe) {
        return recipe != null && isRuntimeTransformedSubstituteRecipeId(recipe.getId());
    }

    static boolean isRuntimeTransformedSubstituteRecipeId(ResourceLocation id) {
        return id != null && "goeticlegacy".equals(id.getNamespace())
                && id.getPath().startsWith("substitute_ritual_");
    }

    @Override
    public boolean indexPrimaryOutput(Recipe<?> recipe) {
        // 手动仪式和以空白聚晶占位的替代仪式只按 ID 点选。
        return hasDeterministicPrimaryOutput(recipe);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (isRuntimeTransformedSubstituteRecipe(recipe)) return ItemStack.EMPTY;
        ItemStack book = GoetyDynamicRitualRecipe.buildOutput(recipe, 1);
        if (!book.isEmpty()) return book;

        ItemStack result = recipe.getResultItem(access);
        if (!result.isEmpty()) return result;

        Object ritual = Reflect.forName(RITUAL_CLASS).map(c -> c.isInstance(recipe)).orElse(false)
                ? ritualOf(recipe) : null;
        if (ritual != null) {
            for (String name : new String[]{"getOutput", "getResult"}) {
                if (Reflect.call(Reflect.methodHandle(ritual.getClass(), name), ritual) instanceof ItemStack s
                        && !s.isEmpty()) {
                    return s;
                }
            }
        }

        for (Class<?> scan = recipe.getClass(); scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            for (var f : scan.getDeclaredFields()) {
                if (ItemStack.class.isAssignableFrom(f.getType())
                        && Reflect.read(Reflect.getterHandle(scan, f.getName()), recipe) instanceof ItemStack s
                        && !s.isEmpty()) {
                    return s.copy();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> result = new ArrayList<>();
        for (Ingredient ing : recipe.getIngredients()) {
            if (!ing.isEmpty()) result.add(new IngredientSpec(ing, 1));
        }
        if (RITUAL_CLASS.equals(supportedRecipeClass)
                && Reflect.call(Reflect.methodHandle(recipe.getClass(), "getActivationItem"), recipe)
                        instanceof Ingredient aing && !aing.isEmpty()) {
            result.add(new IngredientSpec(aing, 1));
        }
        return result.isEmpty() ? null : result;
    }

    @Nullable
    private static Object ritualOf(Recipe<?> recipe) {
        return Reflect.call(Reflect.methodHandle(recipe.getClass(), "getRitual"), recipe);
    }
}
