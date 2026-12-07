package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.FurnaceOutputHook;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import java.util.List;
import java.util.UUID;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VanillaFurnaceGameTest {
    @GameTest(template = "infinite_water")
    public static void rejectsLateFurnaceInputConflictBeforeTakingReservedMaterials(GameTestHelper test) {
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.FURNACE);
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(pos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSISlot"));
        var delegate = new CookingMachineBatchDelegate();
        var recipeId = ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot_from_smelting_raw_iron");
        test.assertTrue(delegate.validateAndInit(player, recipeId, test.getLevel().dimension().location(),
                test.absolutePos(pos)), "空炉应允许准入");
        var existing = new ItemStack(Items.RAW_GOLD, 2);
        var planned = new ItemStack(Items.RAW_IRON, 4);
        planned.getOrCreateTag().putString("rsi_test_variant", "A");
        var ledger = ExtractionLedger.external();
        player.getInventory().setItem(0, planned.copy());
        test.assertTrue(!ledger.reserveBoundSlotInput(planned, 4, null, player).isEmpty(), "必须能预留锁定的材料");
        test.assertTrue(ledger.commitToEndpoint(null, player), "必须能提交锁定材料");
        test.assertTrue(player.getInventory().getItem(0).isEmpty(), "预留提交时应把材料转入账本");
        furnace.setItem(0, existing.copy());
        var operation = OperationStartContext.chainReserved(player, ledger, delegate.materialPlan(),
                List.of(new OperationStartContext.ReservedMaterial("slot:0", planned)), InputBufferPlan.none());
        test.assertTrue(!delegate.start(operation),
                "准入后槽位变化必须拒绝发料");
        test.assertTrue(delegate.rejectedStartLeavesInputsUntouched(), "执行组应能按原来源退回预留输入");
        test.assertTrue(ItemStack.matches(existing, furnace.getItem(0)), "不得覆盖或混入炉内材料");
        test.assertTrue(furnace.getItem(2).isEmpty(), "未发料不能产生副作用");
        ledger.refundCommittedMaterials(List.of(planned), null, player);
        ledger.refundCommittedMaterials(List.of(planned), null, player);
        test.assertTrue(ItemStack.matches(planned, player.getInventory().getItem(0)), "精确材料应退还一次且保留 NBT");
        test.succeed();
    }

    @GameTest(template = "infinite_water")
    public static void boundInventoryInputCannotBeSubstitutedAfterReservation(GameTestHelper test) {
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIBound"));
        var planned = new ItemStack(Items.RAW_IRON, 4);
        planned.getOrCreateTag().putString("rsi_test_variant", "A");
        var replacement = planned.copy();
        replacement.getOrCreateTag().putString("rsi_test_variant", "B");
        player.getInventory().setItem(0, planned.copy());
        var ledger = ExtractionLedger.external();
        test.assertTrue(!ledger.reserveBoundSlotInput(planned, 4, null, player).isEmpty(), "必须能预留变体 A");
        player.getInventory().setItem(0, replacement.copy());
        test.assertTrue(!ledger.commitToEndpoint(null, player), "变体 B 不能兑现变体 A");
        test.assertTrue(ItemStack.matches(replacement, player.getInventory().getItem(0)), "变体 B 不得被扣取");
        test.succeed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 260)
    public static void receivesNativeFurnaceOutputInTheCookingTick(GameTestHelper test) {
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.FURNACE);
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(pos);
        var hook = (FurnaceOutputHook) furnace;
        hook.rsi$setAfterCooking(() -> {
            var result = furnace.getItem(2);
            if (result.isEmpty()) return;
            test.assertTrue(result.is(Items.IRON_INGOT) && result.getCount() == 1, "应正好冶炼出一个铁锭");
            test.assertTrue(furnace.getItem(0).isEmpty(), "回调应发生在材料扣取之后");
            furnace.setItem(2, ItemStack.EMPTY);
            hook.rsi$setAfterCooking(null);
            test.succeed();
        });
        furnace.setItem(0, new ItemStack(Items.RAW_IRON));
        furnace.setItem(1, new ItemStack(Items.COAL));
    }
}
