package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.InputTransition;

import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import javax.annotation.Nullable;
import java.util.Map;

/** 单次操作的确定性余物，不持有配方、世界或实物堆。 */
public sealed interface FrozenInputTransition extends InputTransition {
    boolean accepts(MaterialRef input);

    @Nullable Remainder remainder(MaterialRef input);

    record Remainder(MaterialRef material, long count) {}

    record Wear(long damage, Map<ResourceLocation, Integer> maximumDamage,
                boolean returnsAtLimit, boolean requiresExactDamage) implements FrozenInputTransition {
        public Wear(long damage, Map<ResourceLocation, Integer> maximumDamage, boolean returnsAtLimit) {
            this(damage, maximumDamage, returnsAtLimit, false);
        }

        public Wear {
            if (damage < 1L || damage > Integer.MAX_VALUE) throw new IllegalArgumentException("无效耐久消耗");
            maximumDamage = Map.copyOf(maximumDamage);
        }

        @Override
        public boolean accepts(MaterialRef input) {
            Integer maximum = maximumDamage.get(input.itemId());
            if (maximum == null || input.runtimeNbt() || input.constrainedNbt()) return false;
            if (maximum == 0) return true;
            CompoundTag tag = CanonicalNbt.readOnlyTag(input.nbt());
            return tag == null || !tag.getBoolean("Unbreakable") && tag.getInt("Damage") < maximum
                    && (!requiresExactDamage || !hasUnbreaking(tag));
        }

        private static boolean hasUnbreaking(CompoundTag tag) {
            var enchantments = tag.getList("Enchantments", Tag.TAG_COMPOUND);
            for (int i = 0; i < enchantments.size(); i++) {
                var enchantment = enchantments.getCompound(i);
                var id = ResourceLocation.tryParse(enchantment.getString("id"));
                if (id != null && id.equals(UNBREAKING) && enchantment.getInt("lvl") > 0) return true;
            }
            return false;
        }

        private static final ResourceLocation UNBREAKING = ResourceLocation.parse("minecraft:unbreaking");

        @Override
        public Remainder remainder(MaterialRef input) {
            int maximum = maximumDamage.get(input.itemId());
            if (maximum == 0) return new Remainder(input, 1L);
            CompoundTag original = CanonicalNbt.readOnlyTag(input.nbt());
            long next = Math.max(0, original == null ? 0 : original.getInt("Damage")) + damage;
            if (next > maximum || next == maximum && !returnsAtLimit) return null;
            CompoundTag tag = original == null ? new CompoundTag() : original.copy();
            tag.putInt("Damage", (int) next);
            return new Remainder(new MaterialRef(input.itemId(), CanonicalNbt.exactSnbt(tag)), 1L);
        }
    }

    record Replace(@Nullable Remainder replacement) implements FrozenInputTransition {
        @Override
        public boolean accepts(MaterialRef input) {
            return !input.runtimeNbt() && !input.constrainedNbt();
        }

        @Override
        public Remainder remainder(MaterialRef input) {
            return replacement;
        }
    }
}
