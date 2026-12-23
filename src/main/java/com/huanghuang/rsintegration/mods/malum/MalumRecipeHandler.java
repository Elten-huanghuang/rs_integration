package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MalumRecipeHandler extends AbstractRecipeHandler {

    private static final String IWC_CLASS = "team.lodestar.lodestone.systems.recipe.IngredientWithCount";

    static {
        registerRecipePrefixes(MalumRecipeHandler.class, "com.sammy.malum.");
    }

    @Override
    public ModType modType() { return ModType.byId("malum"); }

    @Override
    public int claimPriority() { return CLAIM_PRIORITY_MOD_FAMILY; }

    @Override
    public boolean preferHandlerIngredients() { return true; }

    @Override
    public Map<Integer, MachineSlotBinding> machineSlotBindings(Recipe<?> recipe) {
        // 祭坛中心只有一叠输入，同次投料不能拼用不同物品；下一批可以换料。
        return recipe.getClass().getSimpleName().equals("SpiritInfusionRecipe")
                ? Map.of(0, MachineSlotBinding.SHARED_BUFFER) : Map.of();
    }

    @Override
    public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) {
        // 注魔祭坛和灵魂坩埚都是由机器直接执行的终端步骤。
        // 先冻结祭坛输入，再从输入继续展开，避免把整张配方图当作普通索引配方反向遍历。
        return isInfusionRecipe(recipe) || isFocusingRecipe(recipe) || hasRuntimeDependentPrimaryNbt(recipe);
    }

    @Override
    public List<ScaledIngredientSpec> getScaledTerminalIngredients(Recipe<?> recipe, List<ScaledIngredientSpec> inputs) {
        if (!isFocusingRecipe(recipe)) return inputs;
        // 坩埚加速器可以加倍磨损。预算按上限预留，最终耐久由机器决定并返还实物。
        return inputs.stream().map(input -> input.role() == DemandRole.DURABILITY
                ? new ScaledIngredientSpec(input.ingredient(), input.count(),
                        InputConsumption.durability(2L * input.consumption().unitsPerOperation()))
                : input).toList();
    }

    private static boolean isFocusingRecipe(Recipe<?> recipe) {
        return recipe.getClass().getSimpleName().equals("SpiritFocusingRecipe");
    }

    private static boolean isInfusionRecipe(Recipe<?> recipe) {
        return recipe.getClass().getSimpleName().equals("SpiritInfusionRecipe");
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        return Boolean.TRUE.equals(Reflect.read(Reflect.getterHandle(recipe.getClass(), "useNbtFromInput"), recipe));
    }

    @Nullable
    @Override
    public Integer getPrimaryOutputNbtSourceInput(Recipe<?> recipe) {
        // 注魔祭坛复制中央输入的 NBT；继承开关不会改变产出数量。
        return hasRuntimeDependentPrimaryNbt(recipe) ? 0 : null;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        // Concrete recipes such as SpiritInfusionRecipe keep the authoritative batch stack in an output field.
        ItemStack fieldOutput = findNamedOutputField(recipe);
        if (!fieldOutput.isEmpty()) return fieldOutput;

        Class<?> cls = recipe.getClass();
        for (String name : new String[]{"getResultItem", "m_8043_", "getResult", "getOutput"}) {
            if (Reflect.callWithArgs(Reflect.methodHandle(cls, name, RegistryAccess.class), recipe, access)
                    instanceof ItemStack s && !s.isEmpty()) return s;
            if (Reflect.call(Reflect.methodHandle(cls, name), recipe)
                    instanceof ItemStack s && !s.isEmpty()) return s;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack findNamedOutputField(Recipe<?> recipe) {
        for (Class<?> scan = recipe.getClass(); scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            for (Field f : scan.getDeclaredFields()) {
                if (!ItemStack.class.isAssignableFrom(f.getType())) continue;
                String fn = f.getName().toLowerCase(Locale.ROOT);
                if ((fn.contains("output") || fn.contains("result") || fn.contains("assembled"))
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
        Class<?> iwcClass = Reflect.forName(IWC_CLASS).orElse(null);
        if (iwcClass == null) return null;
        MethodHandle ingGetter = Reflect.getterHandle(iwcClass, "ingredient");
        MethodHandle countGetter = Reflect.getterHandle(iwcClass, "count");
        if (ingGetter == null || countGetter == null) return null;

        Class<?> cls = recipe.getClass();
        List<IngredientSpec> result = new ArrayList<>();
        Recipe<?> focusing = isFocusingRecipe(recipe) ? recipe : null;

        addIwc(Reflect.read(Reflect.getterHandle(cls, "input"), recipe),
                iwcClass, ingGetter, countGetter, result, true, focusing);
        for (String fn : new String[]{"primaryInput", "secondaryInput"}) {
            addIwc(Reflect.read(Reflect.getterHandle(cls, fn), recipe),
                    iwcClass, ingGetter, countGetter, result, false, null);
        }
        if (Reflect.read(Reflect.getterHandle(cls, "extraItems"), recipe) instanceof List<?> list) {
            for (Object iwc : list) addIwc(iwc, iwcClass, ingGetter, countGetter, result, false, null);
        }
        if (Reflect.read(Reflect.getterHandle(cls, "spirits"), recipe) instanceof List<?> list) {
            for (Object swc : list) {
                if (swc != null && Reflect.call(Reflect.methodHandle(swc.getClass(), "getItem"), swc) instanceof Item it) {
                    int count = Reflect.readInt(Reflect.getterHandle(swc.getClass(), "count"), swc, 1);
                    if (count > 0) result.add(new IngredientSpec(Ingredient.of(it), count));
                }
            }
        }
        return result.isEmpty() ? null : result;
    }

    private static void addIwc(@Nullable Object value, Class<?> iwcClass, MethodHandle ingGetter,
                               MethodHandle countGetter, List<IngredientSpec> out,
                               boolean allowPlain, @Nullable Recipe<?> focusingRecipe) {
        if (value == null) return;
        Ingredient ing = null;
        int count = 0;
        if (iwcClass.isInstance(value)) {
            if (Reflect.read(ingGetter, value) instanceof Ingredient found) ing = found;
            count = Reflect.readInt(countGetter, value, 0);
        } else if (allowPlain && value instanceof Ingredient plain && !plain.isEmpty()) {
            ing = plain;
            count = 1;
        }
        if (ing != null && count > 0) {
            out.add(new IngredientSpec(ing, count, focusingRecipe != null
                    ? focusingInputConsumption(focusingRecipe, ing) : InputConsumption.consumed()));
        }
    }

    public static DemandRole focusingInputRole(Object recipe, Ingredient input) {
        return focusingInputConsumption(recipe, input).demandRole();
    }

    public static InputConsumption focusingInputConsumption(Object recipe, Ingredient input) {
        int durabilityCost = recipe == null ? 0
                : Reflect.readInt(Reflect.getterHandle(recipe.getClass(), "durabilityCost"), recipe, 0);
        if (durabilityCost <= 0 || input == null) return InputConsumption.catalyst();
        for (ItemStack candidate : input.getItems()) {
            if (candidate != null && !candidate.isEmpty() && candidate.isDamageableItem()) {
                return InputConsumption.durability(durabilityCost);
            }
        }
        return InputConsumption.catalyst();
    }
}
