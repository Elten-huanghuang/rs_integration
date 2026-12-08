package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.support.RuntimeStackIdentity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.function.Predicate;

/** Shared matching semantics for graph planning and runtime material ownership. */
public final class MaterialMatcher {
    private static final ResourceLocation SHARED_SLASHBLADE =
            new ResourceLocation("slashblade", "slashblade");
    private static final String SLASHBLADE_ITEM_CLASS =
            "mods.flammpfeil.slashblade.item.ItemSlashBlade";

    private MaterialMatcher() {}

    public static boolean matchesIngredient(Ingredient ingredient, ItemStack stack) {
        return IngredientMatcher.test(Objects.requireNonNull(ingredient, "ingredient"),
                Objects.requireNonNull(stack, "stack"));
    }

    public static boolean matchesExact(MaterialKey material, ItemStack stack) {
        Objects.requireNonNull(material, "material");
        if (stack == null || stack.isEmpty() || stack.getItem() != material.item()) return false;
        if (FluidTokenItem.isToken(stack)
                && FluidTokenItem.sameIdentity(material.toStack(1), stack)) return true;
        // 声明已规范化，运行时只需生成一次稳定身份，避免构造 MaterialKey 再解析同一份 SNBT。
        if (!isSlashBladeItem(material.item())) {
            String actual = CanonicalNbt.exactSnbt(stack.getTag());
            return Objects.equals(material.tag(), actual)
                    || Objects.equals(material.tag(), CanonicalNbt.normalizeSnbt(actual));
        }

        CompoundTag expectedTag = parseTag(material.tag());
        if (material.tag() != null && expectedTag == null) return false;
        return matchesSlashBladeOutput(BuiltInRegistries.ITEM.getKey(material.item()),
                expectedTag, stack.getTag());
    }

    /**
     * Match a physical machine result against its recipe declaration. A tagless
     * declaration means the recipe promises an item type, while integrations may
     * still attach runtime state such as drink purity. Tagged declarations remain
     * exact so distinct recipe variants cannot satisfy each other.
     */
    public static boolean matchesOutputDeclaration(MaterialKey declared, ItemStack stack) {
        Objects.requireNonNull(declared, "declared");
        if (stack == null || stack.isEmpty() || stack.getItem() != declared.item()) return false;
        if (declared.tag() == null || matchesExact(declared, stack)) return true;
        if (IngredientMatcher.matchesProducedOutput(declared.toStack(1), stack)) return true;
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (!new ResourceLocation("irons_spellbooks", "scroll").equals(itemId)) return false;
        try {
            return IronSpellBooksRecipeCatalog
                    .sameSpellScroll(declared.toStack(1), stack);
        } catch (LinkageError ignored) {
            return false;
        }
    }

    /** 固定声明只解析一次；特殊产物和非常规 SNBT 继续走原匹配规则。 */
    public static Predicate<ItemStack> outputMatcher(MaterialKey declared) {
        Objects.requireNonNull(declared, "declared");
        CompoundTag expected = parseTag(declared.tag());
        return stack -> stack != null && !stack.isEmpty() && stack.getItem() == declared.item()
                && (declared.tag() == null
                || expected != null && expected.equals(stack.getTag())
                || matchesOutputDeclaration(declared, stack));
    }

    /**
     * SlashBlade assembly adds mutable capability data after the recipe result is
     * declared. Standalone blade items are identified by item id; the shared blade
     * item additionally retains its stable named-blade translation key.
     */
    static boolean matchesSlashBladeOutput(ResourceLocation itemId,
                                           @Nullable CompoundTag expectedTag,
                                           @Nullable CompoundTag actualTag) {
        Objects.requireNonNull(itemId, "itemId");
        if (!SHARED_SLASHBLADE.equals(itemId)) return true;

        String expectedIdentity = bladeIdentity(expectedTag);
        return expectedIdentity == null
                || expectedIdentity.equals(bladeIdentity(actualTag));
    }

    private static boolean isSlashBladeItem(Item item) {
        for (Class<?> type = item.getClass(); type != null; type = type.getSuperclass()) {
            if (SLASHBLADE_ITEM_CLASS.equals(type.getName())) return true;
        }
        return false;
    }

    /**
     * 机器运行时可能给产物补上额外 NBT（例如污染大地之心的 {isTainted:1b}）。
     * 输出声明仍然是下游请求使用的稳定身份，因此发布前把运行时堆对齐到声明
     * 的 NBT；只在物品类型一致且声明带 NBT 时对齐，避免放宽普通匹配。
     */
    public static ItemStack alignToDeclaration(MaterialKey declared, ItemStack stack) {
        Objects.requireNonNull(declared, "declared");
        if (stack == null || stack.isEmpty() || matchesOutputDeclaration(declared, stack)) {
            return stack;
        }
        if (stack.getItem() != declared.item() || declared.tag() == null) return stack;
        CompoundTag tag = parseTag(declared.tag());
        if (tag == null) return stack;
        ItemStack aligned = stack.copyWithCount(stack.getCount());
        aligned.setTag(tag.copy());
        return aligned;
    }

    @Nullable
    private static CompoundTag parseTag(@Nullable String serialized) {
        if (serialized == null || serialized.isBlank()) return null;
        try {
            return TagParser.parseTag(serialized);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    private static String bladeIdentity(@Nullable CompoundTag tag) {
        if (tag == null || !tag.contains("bladeState", Tag.TAG_COMPOUND)) return null;
        String identity = tag.getCompound("bladeState").getString("translationKey");
        return identity.isBlank() ? null : identity;
    }

    public static boolean sameRuntimeFragment(ItemStack first, ItemStack second) {
        return IngredientMatcher.matchesRuntimeIdentity(first, second);
    }

    /**
     * Symmetric identity used only when two physical stacks are merged. A
     * template may match a richer runtime stack, but two richer stacks with
     * different metadata must remain separate so their state is not lost.
     */
    public static boolean equivalentRuntimeFragment(ItemStack first, ItemStack second) {
        return RuntimeStackIdentity.equivalentFragments(first, second);
    }

    /** Capture accepts exact NBT when specified and otherwise conservatively accepts the same item. */
    public static boolean matchesCaptureExpectation(MaterialKey expected, ItemStack stack) {
        return expected != null && matchesOutputDeclaration(expected, stack);
    }
}
