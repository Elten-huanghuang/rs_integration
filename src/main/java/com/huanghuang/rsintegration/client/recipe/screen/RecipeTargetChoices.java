package com.huanghuang.rsintegration.client.recipe.screen;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** The list owns the original variants. Filters never reconstruct a stack from its display name. */
final class RecipeTargetChoices {
    record Choice(String label, ItemStack icon) {}

    record Entry(Variant variant, Component name, String detail, String extra, String search,
                 int base, int material, ItemStack ingredient) {
        boolean matches(String query, int baseFilter, int materialFilter) {
            return (baseFilter == 0 || baseFilter == base)
                    && (materialFilter == 0 || materialFilter == material)
                    && (query.isBlank() || ControlCenterChrome.matchesPinyinQuery(query, search));
        }
    }

    private record Trim(String label, String pattern, ItemStack ingredient, ItemStack template) {
        @Nullable
        static Trim read(Minecraft client, ItemStack output) {
            if (output.getTagElement("Trim") == null) return null;
            if (client.level != null) {
                var trim = ArmorTrim.getTrim(client.level.registryAccess(), output).orElse(null);
                if (trim == null) return null;
                var material = trim.material().value();
                var pattern = trim.pattern().value();
                return new Trim(material.description().getString(), pattern.description().getString(),
                        material.ingredient().value().getDefaultInstance(), pattern.templateItem().value().getDefaultInstance());
            }
            // With no active level the data-pack registry isn't available. Keep the NBT identity intact.
            var tag = output.getTagElement("Trim");
            var material = ResourceLocation.tryParse(tag.getString("material"));
            var pattern = ResourceLocation.tryParse(tag.getString("pattern"));
            if (material == null || pattern == null || material.getPath().isBlank() || pattern.getPath().isBlank()) return null;
            ResourceLocation icon = material.getNamespace().equals("minecraft")
                    ? switch (material.getPath()) {
                        case "gold", "copper", "iron", "netherite" -> material.withSuffix("_ingot");
                        case "lapis" -> material.withSuffix("_lazuli");
                        case "amethyst" -> material.withSuffix("_shard");
                        default -> material;
                    } : material;
            return new Trim(Component.translatable(material.toLanguageKey("trim_material")).getString(),
                    Component.translatable(pattern.toLanguageKey("trim_pattern")).getString(),
                    BuiltInRegistries.ITEM.get(icon).getDefaultInstance(),
                    BuiltInRegistries.ITEM.get(pattern.withSuffix("_armor_trim_smithing_template")).getDefaultInstance());
        }
    }

    private final List<Choice> bases = new ArrayList<>();
    private final List<Choice> materials = new ArrayList<>();
    private final List<Entry> entries = new ArrayList<>();
    private String pattern = "";
    private ItemStack template = ItemStack.EMPTY;

    RecipeTargetChoices(Minecraft client, List<Variant> options) {
        var baseKeys = new LinkedHashMap<StackKey, Integer>();
        var materialKeys = new LinkedHashMap<StackKey, Integer>();
        bases.add(new Choice(Component.translatable("rsi.recipe.target.bases").getString(), ItemStack.EMPTY));
        materials.add(new Choice(Component.translatable("rsi.recipe.target.materials").getString(), ItemStack.EMPTY));
        for (Variant variant : options) {
            ItemStack output = variant.output(), base = variant.base();
            Trim trim = Trim.read(client, output);
            String detail = "", extra = "";
            ItemStack ingredient = ItemStack.EMPTY;
            if (trim != null) {
                detail = Component.translatable("rsi.recipe.target.trim_detail", trim.label, trim.pattern).getString();
                ingredient = trim.ingredient;
                if (entries.isEmpty()) {
                    template = trim.template;
                    pattern = trim.pattern;
                }
            } else {
                var tooltip = Screen.getTooltipFromItem(client, output);
                if (tooltip.size() > 1) detail = tooltip.get(1).getString();
            }
            if (trim == null || !pattern.equals(trim.pattern)) {
                template = ItemStack.EMPTY;
                pattern = "";
            }
            int b = 0, m = 0;
            if (!base.isEmpty()) {
                b = baseKeys.computeIfAbsent(StackKey.of(base, true), key -> {
                    bases.add(new Choice(base.getHoverName().getString(), base));
                    return bases.size() - 1;
                });
            }
            if (trim != null && !ingredient.isEmpty()) {
                m = materialKeys.computeIfAbsent(StackKey.of(ingredient, false), key -> {
                    materials.add(new Choice(trim.label, trim.ingredient));
                    return materials.size() - 1;
                });
            }
            if (output.isEnchanted()) extra = Component.translatable("rsi.recipe.target.enchanted").getString();
            Component name = output.getHoverName();
            String search = String.join(" ", name.getString(), detail, extra, enchantmentNames(output),
                    output.getItem().getDescription().getString(), BuiltInRegistries.ITEM.getKey(output.getItem()).toString(),
                    b == 0 ? "" : bases.get(b).label, b == 0 ? "" : base.getItem().getDescription().getString(),
                    b == 0 ? "" : BuiltInRegistries.ITEM.getKey(base.getItem()).toString(),
                    trim == null || trim.template.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(trim.template.getItem()).toString(),
                    m == 0 ? "" : BuiltInRegistries.ITEM.getKey(ingredient.getItem()).toString());
            entries.add(new Entry(variant, name, detail, extra, search, b, m, ingredient));
        }
    }

    private static String enchantmentNames(ItemStack stack) {
        if (!stack.isEnchanted()) return "";
        List<Component> names = new ArrayList<>();
        ItemStack.appendEnchantmentNames(names, stack.getEnchantmentTags());
        StringBuilder result = new StringBuilder();
        for (Component name : names) result.append(name.getString()).append(' ');
        return result.toString();
    }

    List<Entry> entries() { return entries; }
    List<Choice> bases() { return bases; }
    List<Choice> materials() { return materials; }
    String pattern() { return pattern; }
    ItemStack template() { return template; }
}
