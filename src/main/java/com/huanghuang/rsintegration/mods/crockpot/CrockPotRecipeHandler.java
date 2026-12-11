package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class CrockPotRecipeHandler extends AbstractRecipeHandler {

    private static final String RECIPE_CLASS = "com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe";
    public static final int CAT_COUNT = 10;
    // 方块实体需要四个输入槽全部有物品才开煮；配方的 potLevel 只限制机器等级。
    public static final int INPUT_SLOT_COUNT = 4;
    private static final int MAX_TERMS = 64;

    static {
        registerRecipePrefixes(CrockPotRecipeHandler.class, RECIPE_CLASS);
    }

    @Override
    public ModType modType() { return ModType.byId("crockpot"); }

    @Override
    public boolean isCompatibleBinding(Recipe<?> recipe, @Nullable String blockKey) {
        int requiredLevel = getMinimumPotTier(recipe);
        if (requiredLevel <= 0) return true;
        int machineLevel = machinePotLevelFromBindingKey(blockKey);
        return machineLevel < 0 || machineLevel >= requiredLevel;
    }

    /** CrockPot registers the normal pot at level 0 and the portable pot at level 1. */
    static int machinePotLevelFromBindingKey(@Nullable String blockKey) {
        if (blockKey == null) return -1;
        String lower = blockKey.toLowerCase(Locale.ROOT);
        if (lower.contains("portable_crock_pot")) return 1;
        return lower.contains("crock_pot") ? 0 : -1;
    }

    static int getMinimumPotTier(Recipe<?> recipe) {
        return call(recipe, "getPotLevel") instanceof Number n ? Math.max(0, n.intValue()) : 0;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return declaredOutput(recipe, access);
    }

    static ItemStack declaredOutput(Recipe<?> recipe, RegistryAccess access) {
        Object value = call(recipe, "getResult");
        if (value instanceof ItemStack stack && !stack.isEmpty()) return stack.copy();
        ResourceLocation id = value instanceof ResourceLocation rl ? rl
                : value instanceof String text ? ResourceLocation.tryParse(text) : null;
        if (id != null) {
            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR) return new ItemStack(item);
        }
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        // 品类配方的展示只列固定材料；点选后按本次库存冻结全部槽位。
        return getSpecificIngredients(recipe, !hasCategoryConstraints(recipe));
    }

    @Override
    public boolean supportsBackgroundPlanning(Recipe<?> recipe) {
        if (hasCategoryConstraints(recipe) || !hasDeterministicPrimaryOutput(recipe)) return false;
        var inputs = getIngredients(recipe);
        return inputs != null && inputs.stream().mapToLong(IngredientSpec::count).sum() == INPUT_SLOT_COUNT;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) {
        return hasCategoryConstraints(recipe);
    }

    @Nullable
    @Override
    public List<IngredientRef> freezeTerminalInputs(Recipe<?> recipe, List<ScaledIngredientSpec> lockedItems,
                                                  int operations) {
        if (!hasCategoryConstraints(recipe)) return null;
        int fixed = expandRequirements(recipe).stream()
                .mapToInt(term -> (int) term.fixed().stream().filter(spec -> !spec.isEmpty()).count())
                .max().orElse(-1);
        if (fixed < 0) return null;
        var inputs = new ArrayList<IngredientRef>();
        for (var spec : lockedItems) {
            if (spec.isEmpty()) continue;
            var port = ImmutableRecipeGraphProjector.projectIngredient(spec);
            if (port == null) return null;
            inputs.add(port);
        }
        for (int i = fixed; i < inputs.size(); i++) {
            var port = inputs.get(i);
            inputs.set(i, port.withPolicy(false, port.slotBinding()));
        }
        return List.copyOf(inputs);
    }

    @Nullable
    public static List<IngredientSpec> getSpecificIngredients(Recipe<?> recipe, boolean padWithFiller) {
        return getSpecificIngredients(recipe, padWithFiller, INPUT_SLOT_COUNT);
    }

    @Nullable
    public static List<IngredientSpec> getSpecificIngredients(Recipe<?> recipe, boolean padWithFiller,
                                                              int targetSlots) {
        List<?> requirements = requirements(recipe);
        if (requirements == null) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        int slotCount = 0;
        for (Object req : requirements) slotCount += collectIngredients(req, specs);
        if (padWithFiller) {
            int remaining = targetSlots - slotCount;
            if (remaining > 0) {
                Ingredient filler = resolveFillerIngredient();
                if (filler != null) specs.add(new IngredientSpec(filler, remaining));
            }
        }
        return specs.isEmpty() ? null : specs;
    }

    private static int collectIngredients(@Nullable Object requirement, @Nullable List<IngredientSpec> specs) {
        if (requirement == null) return 0;
        String className = requirement.getClass().getName();
        if (className.endsWith("RequirementMustContainIngredient")) {
            int qty = call(requirement, "getQuantity") instanceof Number n ? n.intValue() : 0;
            if (specs != null && call(requirement, "getIngredient") instanceof Ingredient ing && !ing.isEmpty()) {
                specs.add(new IngredientSpec(ing, qty));
            }
            return qty;
        }
        if (className.endsWith("RequirementCombinationAnd")) {
            return collectIngredients(call(requirement, "getFirst"), specs)
                    + collectIngredients(call(requirement, "getSecond"), specs);
        }
        if (className.endsWith("RequirementCombinationOr")) {
            return Math.max(collectIngredients(call(requirement, "getFirst"), specs),
                    collectIngredients(call(requirement, "getSecond"), specs));
        }
        return 0;
    }

    public static int getPotLevel(Recipe<?> recipe) {
        return call(recipe, "getPotLevel") instanceof Number n && n.intValue() > 0 ? n.intValue() : 4;
    }

    @Nullable
    public static Ingredient resolveFillerIngredient() {
        ResourceLocation rl = ResourceLocation.tryParse(RSIntegrationConfig.CROCKPOT_FILLER_ITEM.get());
        if (rl == null) return null;
        Item item = ForgeRegistries.ITEMS.getValue(rl);
        return item == null || item == Items.AIR ? null : Ingredient.of(new ItemStack(item));
    }

    public static int countSlotRequirements(Recipe<?> recipe) {
        List<?> requirements = requirements(recipe);
        if (requirements == null) return 0;
        int count = 0;
        for (Object req : requirements) count += collectIngredients(req, null);
        return count;
    }

    private static boolean isCrockPotRecipe(Recipe<?> recipe) {
        return Reflect.forName(RECIPE_CLASS).map(c -> c.isInstance(recipe)).orElse(false);
    }

    public static boolean hasCategoryConstraints(Recipe<?> recipe) {
        if (!isCrockPotRecipe(recipe)) return false;
        List<?> requirements = requirements(recipe);
        if (requirements == null) return false;
        List<String> reqNames = new ArrayList<>();
        for (Object req : requirements) {
            reqNames.add(req.getClass().getSimpleName());
            if (hasCategoryConstraint(req)) return true;
        }
        RsiCore.LOGGER.debug("[RSI-CrockPot] hasCategoryConstraints: recipe={} requirements={} result=false",
                recipe.getId(), reqNames);
        return false;
    }

    private static boolean hasCategoryConstraint(@Nullable Object req) {
        if (req == null) return false;
        String name = req.getClass().getName();
        if (name.contains("RequirementCategory")) return true;
        return (name.endsWith("RequirementCombinationAnd") || name.endsWith("RequirementCombinationOr"))
                && (hasCategoryConstraint(call(req, "getFirst")) || hasCategoryConstraint(call(req, "getSecond")));
    }

    /**
     * Parse category constraints from a CrockPotCookingRecipe: [0]=mins, [1]=maxs.
     */
    public static float[][] parseCategoryConstraints(Recipe<?> recipe) {
        float[] mins = new float[CAT_COUNT];
        float[] maxs = new float[CAT_COUNT];
        Arrays.fill(maxs, Float.MAX_VALUE);
        List<?> requirements = requirements(recipe);
        if (requirements != null) {
            for (Object req : requirements) collectCategoryConstraints(req, mins, maxs);
        }
        return new float[][]{mins, maxs};
    }

    private static void collectCategoryConstraints(@Nullable Object req, float[] mins, float[] maxs) {
        if (req == null) return;
        String name = req.getClass().getSimpleName();
        if (applyCategoryBound(name, req, mins, maxs)) return;
        if (name.equals("RequirementCombinationAnd") || name.equals("RequirementCombinationOr")) {
            collectCategoryConstraints(call(req, "getFirst"), mins, maxs);
            collectCategoryConstraints(call(req, "getSecond"), mins, maxs);
        }
    }

    private static boolean applyCategoryBound(String name, Object req, float[] mins, float[] maxs) {
        boolean isMin = name.equals("RequirementCategoryMin") || name.equals("RequirementCategoryMinExclusive");
        boolean isMax = !isMin && (name.equals("RequirementCategoryMax") || name.equals("RequirementCategoryMaxExclusive"));
        if (!isMin && !isMax) return false;
        if (!(call(req, "getCategory") instanceof Enum<?> category)) return false;
        if (!(call(req, isMin ? "getMin" : "getMax") instanceof Number number)) return false;
        int cat = category.ordinal();
        float bound = number.floatValue() + (name.endsWith("Exclusive") ? (isMin ? 0.01f : -0.01f) : 0f);
        if (isMin) mins[cat] = Math.max(mins[cat], bound);
        else maxs[cat] = Math.min(maxs[cat], bound);
        return true;
    }

    /** One DNF alternative: fixed ingredients plus per-category min/max bounds. */
    public record Term(List<IngredientSpec> fixed, float[] mins, float[] maxs) {}

    /** Expand a recipe's requirement tree into DNF alternative terms. */
    public static List<Term> expandRequirements(Recipe<?> recipe) {
        List<?> requirements = requirements(recipe);
        if (requirements == null) return List.of(emptyTerm());
        List<Term> acc = new ArrayList<>();
        acc.add(emptyTerm());
        for (Object req : requirements) {
            acc = crossAnd(acc, expandReq(req));
            if (acc.size() >= MAX_TERMS) break;
        }
        return acc;
    }

    private static List<Term> expandReq(@Nullable Object req) {
        if (req == null) return List.of(emptyTerm());
        String name = req.getClass().getSimpleName();
        if (name.equals("RequirementMustContainIngredient")) {
            Term t = emptyTerm();
            if (call(req, "getIngredient") instanceof Ingredient ing && !ing.isEmpty()
                    && call(req, "getQuantity") instanceof Number qty && qty.intValue() > 0) {
                t.fixed().add(new IngredientSpec(ing, qty.intValue()));
            }
            return List.of(t);
        }
        if (name.equals("RequirementCombinationAnd")) {
            return crossAnd(expandReq(call(req, "getFirst")), expandReq(call(req, "getSecond")));
        }
        if (name.equals("RequirementCombinationOr")) {
            List<Term> out = new ArrayList<>(expandReq(call(req, "getFirst")));
            out.addAll(expandReq(call(req, "getSecond")));
            return out;
        }
        Term t = emptyTerm();
        applyCategoryBound(name, req, t.mins(), t.maxs());
        return List.of(t);
    }

    private static List<Term> crossAnd(List<Term> a, List<Term> b) {
        List<Term> out = new ArrayList<>(Math.min(MAX_TERMS, a.size() * b.size()));
        for (Term ta : a) {
            for (Term tb : b) {
                out.add(mergeTerm(ta, tb));
                if (out.size() >= MAX_TERMS) return out;
            }
        }
        return out;
    }

    private static Term mergeTerm(Term a, Term b) {
        List<IngredientSpec> fixed = new ArrayList<>(a.fixed());
        fixed.addAll(b.fixed());
        float[] mins = new float[CAT_COUNT];
        float[] maxs = new float[CAT_COUNT];
        for (int c = 0; c < CAT_COUNT; c++) {
            mins[c] = Math.max(a.mins()[c], b.mins()[c]);
            maxs[c] = Math.min(a.maxs()[c], b.maxs()[c]);
        }
        return new Term(fixed, mins, maxs);
    }

    private static Term emptyTerm() {
        float[] maxs = new float[CAT_COUNT];
        Arrays.fill(maxs, Float.MAX_VALUE);
        return new Term(new ArrayList<>(), new float[CAT_COUNT], maxs);
    }

    @Nullable
    private static List<?> requirements(Recipe<?> recipe) {
        return call(recipe, "getRequirements") instanceof List<?> list ? list : null;
    }

    @Nullable
    private static Object call(@Nullable Object target, String method) {
        return target == null ? null : Reflect.call(Reflect.methodHandle(target.getClass(), method), target);
    }
}
