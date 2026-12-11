package com.huanghuang.rsintegration.mods.vanilla.brewing;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs.Capture;
import java.lang.reflect.Method;

import com.mojang.logging.LogUtils;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.brewing.BrewingRecipeRegistry;
import net.minecraftforge.common.brewing.IBrewingRecipe;
import net.minecraftforge.common.brewing.VanillaBrewingRecipe;
import org.slf4j.Logger;
import javax.annotation.Nullable;
import java.util.HashMap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.world.item.crafting.Ingredient;

/** 从运行中的 Forge 炼药注册表生成确定性的虚拟配方。 */
public final class VanillaBrewingCatalog {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<ResourceLocation, VanillaBrewingRecipeDefinition> CLIENT_BY_ID = new LinkedHashMap<>();

    private VanillaBrewingCatalog() {}

    public static synchronized int index(Level level, Map<Item, List<RecipeCatalogEntry>> index,
                                         Set<ResourceLocation> seen) {
        return index(level, index, seen, null);
    }

    /**
     * 构建运行时索引，并按需将同一批炼药配方投影到不可变规划图。
     * 炼药配方不由 RecipeManager 管理；缺少投影时，预览和执行会看到不同的药水来源。
     */
    public static synchronized int index(
            Level level, Map<Item, List<RecipeCatalogEntry>> index,
            Set<ResourceLocation> seen,
            Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected) {
        IncrementalIndex build = incrementalIndex(level, index, seen, projected);
        while (!build.advance(() -> false)) { }
        return build.indexedCount();
    }

    public static synchronized IncrementalIndex incrementalIndex(
            Level level, Map<Item, List<RecipeCatalogEntry>> index,
            Set<ResourceLocation> seen,
            @Nullable Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected) {
        List<ItemStack> items = itemCandidates();
        return new IncrementalIndex(index, seen, inputCandidates(items), items,
                BrewingRecipeRegistry.getRecipes(), projected, CLIENT_BY_ID);
    }

    public static synchronized void invalidate() {
        CLIENT_BY_ID.clear();
    }

    /** 在主线程上分片探测注册表，每次从上次的位置继续。 */
    public static final class IncrementalIndex {
        private final Map<Item, List<RecipeCatalogEntry>> index;
        private final Set<ResourceLocation> seen;
        @Nullable
        private final Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected;
        private final List<ItemStack> inputs;
        private final List<ItemStack> reagents;
        private final List<ItemStack> potionInputs;
        private final List<ItemStack> potionReagents;
        private final List<IBrewingRecipe> forgeRecipes;
        private final Map<ResourceLocation, VanillaBrewingRecipeDefinition> definitions;
        private final Set<IBrewingRecipe> rejectedForgeRecipes =
                Collections.newSetFromMap(new IdentityHashMap<>());
        private int phase;
        private int inputIndex;
        private int reagentIndex;
        private int forgeIndex;
        private int filterIndex;
        private int definitionIndex;
        private int indexedCount;
        private IBrewingRecipe currentForgeRecipe;
        private final List<ItemStack> acceptedInputs = new ArrayList<>();
        private final List<ItemStack> acceptedReagents = new ArrayList<>();
        private List<VanillaBrewingRecipeDefinition> existingDefinitions = List.of();

        IncrementalIndex(Map<Item, List<RecipeCatalogEntry>> index, Set<ResourceLocation> seen,
                         List<ItemStack> inputs, List<ItemStack> reagents, List<IBrewingRecipe> forgeRecipes,
                         @Nullable Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected) {
            this(index, seen, inputs, reagents, forgeRecipes, projected, CLIENT_BY_ID);
        }

        IncrementalIndex(Map<Item, List<RecipeCatalogEntry>> index,
                         Set<ResourceLocation> seen,
                         List<ItemStack> inputs, List<ItemStack> reagents,
                         List<IBrewingRecipe> forgeRecipes,
                         @Nullable Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected,
                         Map<ResourceLocation, VanillaBrewingRecipeDefinition> definitions) {
            this.definitions = definitions;
            this.index = index;
            this.seen = seen;
            this.projected = projected;
            this.inputs = inputs;
            this.reagents = reagents;
            this.potionInputs = inputs.stream().filter(stack -> stack.getItem() instanceof PotionItem).toList();
            this.potionReagents = reagents.stream().filter(PotionBrewing::isIngredient).toList();
            this.forgeRecipes = List.copyOf(forgeRecipes);
        }

        public boolean advance(BooleanSupplier budgetExpired) {
            synchronized (VanillaBrewingCatalog.class) {
                return advanceLocked(budgetExpired);
            }
        }

        private boolean advanceLocked(BooleanSupplier budgetExpired) {
            int processed = 0;
            while (processed++ == 0 || !budgetExpired.getAsBoolean()) {
                if (phase == 0) {
                    if (!advancePotionMix()) {
                        phase = 1;
                        inputIndex = reagentIndex = 0;
                    }
                } else if (phase == 1) {
                    if (!advanceForgeRecipe()) {
                        phase = 2;
                        existingDefinitions = List.copyOf(definitions.values());
                    }
                } else if (phase == 2) {
                    if (!advanceExistingDefinition()) phase = 3;
                } else {
                    return true;
                }
            }
            return phase >= 3;
        }

        public int indexedCount() {
            return indexedCount;
        }

        private boolean advancePotionMix() {
            if (inputIndex >= potionInputs.size() || potionReagents.isEmpty()) return false;
            ItemStack input = potionInputs.get(inputIndex);
            ItemStack reagent = potionReagents.get(reagentIndex++);
            if (PotionBrewing.hasMix(input, reagent)) {
                int before = seen.size();
                addDefinition(input, reagent, PotionBrewing.mix(reagent, input), index, seen, definitions);
                if (seen.size() > before) indexedCount++;
            }
            if (reagentIndex >= potionReagents.size()) {
                reagentIndex = 0;
                inputIndex++;
            }
            return inputIndex < potionInputs.size();
        }

        private boolean advanceForgeRecipe() {
            if (currentForgeRecipe == null) {
                while (forgeIndex < forgeRecipes.size()) {
                    IBrewingRecipe next = forgeRecipes.get(forgeIndex++);
                    // 原生转换已在第一阶段枚举；子类仍走第三方探测。
                    if (next.getClass() == VanillaBrewingRecipe.class || rejectedForgeRecipes.contains(next)) continue;
                    currentForgeRecipe = next;
                    indexDeclaredMappings(currentForgeRecipe, index, seen, definitions);
                    acceptedInputs.clear();
                    acceptedReagents.clear();
                    filterIndex = -inputs.size();
                    inputIndex = reagentIndex = 0;
                    break;
                }
                if (currentForgeRecipe == null) return false;
            }
            if (filterIndex < 0) {
                ItemStack candidate = inputs.get(inputs.size() + filterIndex++);
                try {
                    if (currentForgeRecipe.isInput(candidate)) acceptedInputs.add(candidate);
                } catch (RuntimeException | LinkageError error) {
                    rejectForgeRecipe(error, "isInput");
                    return forgeIndex < forgeRecipes.size();
                }
                return true;
            }
            if (acceptedInputs.isEmpty()) {
                currentForgeRecipe = null;
                return forgeIndex < forgeRecipes.size();
            }
            if (filterIndex < reagents.size()) {
                ItemStack candidate = reagents.get(filterIndex++);
                try {
                    if (currentForgeRecipe.isIngredient(candidate)) acceptedReagents.add(candidate);
                } catch (RuntimeException | LinkageError error) {
                    rejectForgeRecipe(error, "isIngredient");
                    return forgeIndex < forgeRecipes.size();
                }
                return true;
            }
            if (acceptedReagents.isEmpty()) {
                currentForgeRecipe = null;
                return forgeIndex < forgeRecipes.size();
            }
            ItemStack input = acceptedInputs.get(inputIndex);
            ItemStack reagent = acceptedReagents.get(reagentIndex++);
            ItemStack output;
            try {
                output = currentForgeRecipe.getOutput(input.copy(), reagent.copy());
            } catch (RuntimeException | LinkageError error) {
                rejectForgeRecipe(error, "getOutput");
                return forgeIndex < forgeRecipes.size();
            }
            int before = seen.size();
            addDefinition(input, reagent, output, index, seen, definitions);
            if (seen.size() > before) indexedCount++;
            if (reagentIndex >= acceptedReagents.size()) {
                reagentIndex = 0;
                inputIndex++;
            }
            if (inputIndex >= acceptedInputs.size()) currentForgeRecipe = null;
            return currentForgeRecipe != null || forgeIndex < forgeRecipes.size();
        }

        private void rejectForgeRecipe(Throwable error, String operation) {
            IBrewingRecipe rejected = currentForgeRecipe;
            if (rejected != null && rejectedForgeRecipes.add(rejected)) {
                LOGGER.warn(
                        "[RecipeIndex] skipping broken Forge brewing recipe {} during {}",
                        rejected.getClass().getName(), operation, error);
            }
            currentForgeRecipe = null;
            acceptedInputs.clear();
            acceptedReagents.clear();
        }

        private boolean advanceExistingDefinition() {
            if (definitionIndex >= existingDefinitions.size()) return false;
            VanillaBrewingRecipeDefinition definition =
                    existingDefinitions.get(definitionIndex++);
            if (projected != null) projectDefinition(projected, definition);
            if (seen.add(definition.getId())) {
                index.computeIfAbsent(definition.outputUnit().getItem(), ignored -> new ArrayList<>())
                        .add(new RecipeCatalogEntry(definition,
                                ModType.byId("vanilla_brewing_stand"),
                                new ResourceLocation("minecraft", "brewing"), true));
                indexedCount++;
            }
            return definitionIndex < existingDefinitions.size();
        }
    }

    /**
     * 部分扩展药水配方通过材料堆叠的 NBT 区分变体，扫描默认物品堆叠无法发现它们。
     * 对提供确切转换映射的实现，直接读取该映射。
     */
    private static void indexDeclaredMappings(IBrewingRecipe brewing,
                                              Map<Item, List<RecipeCatalogEntry>> index,
                                              Set<ResourceLocation> seen,
                                              Map<ResourceLocation, VanillaBrewingRecipeDefinition> definitions) {
        try {
            Method method = brewing.getClass().getMethod("getProcessingMappings");
            Object value = method.invoke(brewing);
            if (!(value instanceof Map<?, ?> mappings)) return;
            for (Map.Entry<?, ?> mapping : mappings.entrySet()) {
                if (!(mapping.getKey() instanceof Ingredient inputIngredient)
                        || !(mapping.getValue() instanceof Ingredient reagentIngredient)) continue;
                for (ItemStack input : inputIngredient.getItems()) {
                    for (ItemStack reagent : reagentIngredient.getItems()) {
                        if (!brewing.isInput(input) || !brewing.isIngredient(reagent)) continue;
                        addDefinition(input, reagent,
                                brewing.getOutput(input.copy(), reagent.copy()), index, seen, definitions);
                    }
                }
            }
        } catch (NoSuchMethodException ignored) {
            // 没有可读映射时，由通用候选扫描兜底。
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.debug(
                    "[RecipeIndex] unable to inspect brewing mappings for {}",
                    brewing.getClass().getName(), e);
        }
    }

    private static void addDefinition(ItemStack input, ItemStack reagent, ItemStack output,
                                      Map<Item, List<RecipeCatalogEntry>> index,
                                      Set<ResourceLocation> seen,
                                      Map<ResourceLocation, VanillaBrewingRecipeDefinition> definitions) {
        if (output == null || output.isEmpty() || ItemStack.isSameItemSameTags(input, output)) return;
        ResourceLocation id = recipeId(input, reagent, output);
        if (!seen.add(id)) return;
        VanillaBrewingRecipeDefinition definition =
                new VanillaBrewingRecipeDefinition(id, input, reagent, output);
        definitions.put(id, definition);
        index.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>())
                .add(new RecipeCatalogEntry(definition,
                        ModType.byId("vanilla_brewing_stand"),
                        new ResourceLocation("minecraft", "brewing"), true));
    }

    private static void projectDefinition(
            Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected,
            VanillaBrewingRecipeDefinition definition) {
        ResourceLocation recipeType = new ResourceLocation("minecraft", "brewing");
        List<IngredientSpec> specs = List.of(
                new IngredientSpec(definition.getIngredients().get(0), 3),
                new IngredientSpec(definition.getIngredients().get(1), 1),
                new IngredientSpec(definition.getIngredients().get(2), 1));
        ImmutableRecipeGraph.RecipeNode node = ImmutableRecipeGraphProjector.projectRecipe(
                definition.getId(), definition.output(), specs,
                "vanilla_brewing_stand", recipeType);
        if (node != null) {
            projected.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
        }
    }

    public static synchronized VanillaBrewingRecipeDefinition byId(ResourceLocation id) {
        return CLIENT_BY_ID.get(id);
    }

    public static synchronized ResourceLocation findId(ItemStack input, ItemStack reagent, ItemStack output) {
        for (VanillaBrewingRecipeDefinition recipe : CLIENT_BY_ID.values()) {
            if (ItemStack.isSameItemSameTags(recipe.input(), input)
                    && ItemStack.isSameItemSameTags(recipe.reagent(), reagent)
                    && ItemStack.isSameItemSameTags(recipe.outputUnit(), output)) return recipe.getId();
        }
        return null;
    }

    public static synchronized void ensureBuilt(Level level) {
        if (CLIENT_BY_ID.isEmpty()) index(level, new HashMap<>(), new HashSet<>());
    }

    private static List<ItemStack> inputCandidates(List<ItemStack> items) {
        List<ItemStack> candidates = new ArrayList<>(items);
        for (Potion potion : BuiltInRegistries.POTION) {
            candidates.add(PotionUtils.setPotion(new ItemStack(Items.POTION), potion));
            candidates.add(PotionUtils.setPotion(new ItemStack(Items.SPLASH_POTION), potion));
            candidates.add(PotionUtils.setPotion(new ItemStack(Items.LINGERING_POTION), potion));
        }
        return deduplicate(candidates);
    }

    private static List<ItemStack> itemCandidates() {
        List<ItemStack> candidates = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            ItemStack stack = item.getDefaultInstance();
            if (!stack.isEmpty()) candidates.add(stack);
        }
        return candidates;
    }

    private static List<ItemStack> deduplicate(List<ItemStack> stacks) {
        List<ItemStack> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ItemStack stack : stacks) {
            CompoundTag saved = new CompoundTag();
            stack.copyWithCount(1).save(saved);
            if (seen.add(saved.toString())) result.add(stack);
        }
        return result;
    }

    private static ResourceLocation recipeId(ItemStack input, ItemStack reagent, ItemStack output) {
        CompoundTag identity = new CompoundTag();
        identity.put("input", input.copyWithCount(1).save(new CompoundTag()));
        identity.put("reagent", reagent.copyWithCount(1).save(new CompoundTag()));
        identity.put("output", output.copyWithCount(1).save(new CompoundTag()));
        String hash = Integer.toUnsignedString(identity.toString().hashCode(), 16);
        return new ResourceLocation("rs_integration", "vanilla_brewing/" + hash);
    }

    public static void registerCatalog(VirtualRecipeCatalogs registry) {
        com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks.registerProvider(
                new com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks.Provider() {
                    @Override
                    public boolean handles(ResourceLocation recipeId) {
                        return recipeId != null
                                && "rs_integration".equals(recipeId.getNamespace())
                                && recipeId.getPath().startsWith("vanilla_brewing/");
                    }

                    @Override
                    @Nullable
                    public net.minecraft.world.item.crafting.Recipe<?> resolveRecipe(
                            Level level, ResourceLocation recipeId) {
                        return byId(recipeId);
                    }
                });
        registry.register("vanilla brewing", 60, VanillaBrewingCatalog::openCatalog,
                VanillaBrewingCatalog::invalidate, null);
    }

    private static synchronized VirtualRecipeCatalogs.Work openCatalog(Capture capture) {
        List<ItemStack> items = itemCandidates();
        var build = new IncrementalIndex(capture.entries(), capture.seen(), inputCandidates(items), items,
                BrewingRecipeRegistry.getRecipes(), capture.projected(), new LinkedHashMap<>(CLIENT_BY_ID));
        return build::advance;
    }
}
