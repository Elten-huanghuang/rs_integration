package com.huanghuang.rsintegration.feature.resonance.magic;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import java.util.List;

/** 标识可绑定 RS 网络的共振方块，不约束方块继承层级。 */
public interface ResonantMagicBlockMarker {

    /**
     * 共振魔法方块仅在加载 RS 时注册，不依赖静态掉落表 JSON（无 RS 时会触发未知物品解析报错）。
     * 由方块直接掉落自身，并保留与 {@code minecraft:survives_explosion} 一致的爆炸存活判定。
     */
    static List<ItemStack> selfDrop(BlockState state, LootParams.Builder builder) {
        Float explosionRadius = builder.getOptionalParameter(LootContextParams.EXPLOSION_RADIUS);
        if (explosionRadius != null && explosionRadius > 0.0F
                && builder.getLevel().getRandom().nextFloat() > 1.0F / explosionRadius) {
            return List.of();
        }
        Item item = state.getBlock().asItem();
        return item == Items.AIR ? List.of() : List.of(new ItemStack(item));
    }
}
