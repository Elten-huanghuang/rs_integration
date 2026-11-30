package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.mods.vanilla.FurnaceOutputHook;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VanillaFurnaceGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 260)
    public static void receivesNativeFurnaceOutputInTheCookingTick(GameTestHelper test) {
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.FURNACE);
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(pos);
        var hook = (FurnaceOutputHook) furnace;
        hook.rsi$setAfterCooking(() -> {
            var result = furnace.getItem(2);
            if (result.isEmpty()) return;
            test.assertTrue(result.is(Items.IRON_INGOT) && result.getCount() == 1, "Expected one smelted iron ingot");
            test.assertTrue(furnace.getItem(0).isEmpty(), "The callback must run after consumption");
            furnace.setItem(2, ItemStack.EMPTY);
            hook.rsi$setAfterCooking(null);
            test.succeed();
        });
        furnace.setItem(0, new ItemStack(Items.RAW_IRON));
        furnace.setItem(1, new ItemStack(Items.COAL));
    }
}
