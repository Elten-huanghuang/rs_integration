package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/** One concrete NBT-sensitive operation exposed by an Iron's Spell Books workstation. */
public final class IronSpellBooksRecipe implements Recipe<Container> {
    static {
        ModType.registerRecipeClassifier("irons_spellbooks", recipe -> {
            if (!(recipe instanceof IronSpellBooksRecipe isb)) return null;
            Machine m = isb.machine();
            return ModType.byId(switch (String.valueOf(m)) {
                case "SCROLL_FORGE" -> "irons_spellbooks_scroll_forge";
                case "ALCHEMIST_CAULDRON" -> "irons_spellbooks_alchemist_cauldron";
                default -> "irons_spellbooks_arcane_anvil";
            });
        });
    }

    public static final RecipeType<IronSpellBooksRecipe> TYPE =
            RecipeType.simple(new ResourceLocation("rs_integration", "irons_spellbooks"));

    public enum Machine { SCROLL_FORGE, ARCANE_ANVIL, ALCHEMIST_CAULDRON }

    private final ResourceLocation id;
    private final Machine machine;
    private final List<ItemStack> inputs;
    private final List<Ingredient> inputIngredients;
    private final ItemStack output;
    private final String spellId;
    private final int spellLevel;
    private List<ItemStack> secondaryOutputs = List.of();
    private boolean brewing;
    private boolean potionBrewing;

    IronSpellBooksRecipe(ResourceLocation id, Machine machine, List<ItemStack> inputs,
                         ItemStack output, String spellId) {
        this(id, machine, inputs,
                inputs.stream().map(stack -> (Ingredient) StrictNBTIngredient.of(stack.copy())).toList(),
                output, spellId, 0);
    }

    IronSpellBooksRecipe(ResourceLocation id, Machine machine, List<ItemStack> inputs,
                         List<Ingredient> inputIngredients, ItemStack output, String spellId,
                         int spellLevel) {
        if (inputs.size() != inputIngredients.size()) {
            throw new IllegalArgumentException("Display inputs and ingredients must have equal sizes");
        }
        this.id = id;
        this.machine = machine;
        this.inputs = inputs.stream().map(ItemStack::copy).toList();
        this.inputIngredients = List.copyOf(inputIngredients);
        this.output = output.copy();
        this.spellId = spellId;
        this.spellLevel = spellLevel;
    }

    public Machine machine() { return machine; }
    public List<ItemStack> inputs() { return inputs.stream().map(ItemStack::copy).toList(); }
    public List<Ingredient> inputIngredients() { return inputIngredients; }
    public String spellId() { return spellId; }
    public int spellLevel() { return spellLevel; }

    public List<ItemStack> previewInputs() {
        List<ItemStack> result = new ArrayList<>(inputs());
        if (isScrollRecycling()) {
            result.add(FluidTokenItem.token(new FluidStack(Fluids.WATER, InkFluidSupport.BOTTLE_AMOUNT)));
        }
        return result;
    }

    public boolean isScrollRecycling() {
        return machine == Machine.ALCHEMIST_CAULDRON && !brewing && FluidTokenItem.isToken(output);
    }

    public boolean isInkBottling() {
        return isBottling() && InkFluidSupport.isInk(FluidTokenItem.fluid(inputs.get(0)));
    }

    public boolean isBottling() {
        return machine == Machine.ALCHEMIST_CAULDRON && inputs.size() == 2
                && FluidTokenItem.isToken(inputs.get(0)) && inputs.get(1).is(Items.GLASS_BOTTLE)
                && !FluidTokenItem.isToken(output);
    }

    public boolean isBrewing() { return brewing; }
    public boolean isPotionBrewing() { return potionBrewing; }
    public List<ItemStack> secondaryOutputs() { return secondaryOutputs.stream().map(ItemStack::copy).toList(); }

    static IronSpellBooksRecipe potionBrewRecipe(ResourceLocation id, ItemStack fluid, Ingredient reagent,
                                                 ItemStack output) {
        // 原生锅一次用一份酿造材料转换整锅药水，容量为四瓶；装瓶仍按每瓶 250 mB 计。
        int amount = InkFluidSupport.BOTTLE_AMOUNT * 4;
        IronSpellBooksRecipe recipe = brewRecipe(id, fluid.copyWithCount(amount), reagent,
                List.of(output.copyWithCount(amount)));
        recipe.potionBrewing = true;
        return recipe;
    }

    static IronSpellBooksRecipe brewRecipe(ResourceLocation id, ItemStack fluid, Ingredient reagent,
                                           List<ItemStack> outputs) {
        ItemStack[] items = reagent.getItems();
        if (items.length == 0 || outputs.isEmpty()) throw new IllegalArgumentException("酿造配方缺少材料或产物");
        IronSpellBooksRecipe recipe = new IronSpellBooksRecipe(id, Machine.ALCHEMIST_CAULDRON,
                List.of(fluid, items[0].copyWithCount(1)),
                List.of(StrictNBTIngredient.of(fluid), reagent), outputs.get(0), "", 0);
        recipe.brewing = true;
        recipe.secondaryOutputs = outputs.subList(1, outputs.size()).stream().map(ItemStack::copy).toList();
        return recipe;
    }

    static IronSpellBooksRecipe bottleRecipe(ResourceLocation id, ItemStack fluid, ItemStack ink) {
        return new IronSpellBooksRecipe(id, Machine.ALCHEMIST_CAULDRON,
                List.of(fluid, new ItemStack(Items.GLASS_BOTTLE)),
                List.of(StrictNBTIngredient.of(fluid), Ingredient.of(Items.GLASS_BOTTLE)), ink, "", 0);
    }

    @Override public boolean matches(Container container, Level level) { return false; }
    @Override public ItemStack assemble(Container container, RegistryAccess access) { return output.copy(); }
    @Override public boolean canCraftInDimensions(int width, int height) { return true; }
    @Override public ItemStack getResultItem(RegistryAccess access) { return output.copy(); }
    @Override public ResourceLocation getId() { return id; }
    @Override public RecipeSerializer<?> getSerializer() { return null; }
    @Override public RecipeType<?> getType() { return TYPE; }

    @Override
    public NonNullList<Ingredient> getIngredients() {
        NonNullList<Ingredient> result = NonNullList.create();
        result.addAll(inputIngredients);
        return result;
    }
}
