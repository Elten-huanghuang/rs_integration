package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacketCodec;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.mods.vanilla.VanillaMachineBatchDelegate;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SmithingTargetGameTest {
    @GameTest(template = "infinite_water")
    public static void selectedArmorAndTrimSurvivePreviewRequest(GameTestHelper test) {
        var id = ResourceLocation.parse("rs_integration:trim_variant_test");
        var recipe = new SmithingTrimRecipe(id, Ingredient.of(Items.COAST_ARMOR_TRIM_SMITHING_TEMPLATE),
                Ingredient.of(Items.IRON_CHESTPLATE, Items.DIAMOND_CHESTPLATE),
                Ingredient.of(Items.GOLD_INGOT, Items.AMETHYST_SHARD));
        var provider = DynamicTargetRecipeProvider.find(recipe);
        test.assertTrue(provider != null, "纹饰配方没有注册目标选择");
        var level = test.getLevel();
        var namedDiamond = new ItemStack(Items.DIAMOND_CHESTPLATE);
        namedDiamond.setDamageValue(17);
        namedDiamond.getOrCreateTag().putInt("RepairCost", 4);
        var options = DynamicTargetRecipeProvider.displayVariants(recipe, level.registryAccess(), List.of(),
                List.of(namedDiamond, namedDiamond.copy(), new ItemStack(Items.APPLE)));
        test.assertTrue(options.size() == 6, "两种甲和一件带标签的底材各应有两种纹饰成品");
        var selected = options.stream().filter(option -> ItemStack.isSameItemSameTags(namedDiamond, option.base()))
                .findFirst().orElseThrow();
        var packet = new GenericCraftPacket(id, true, Map.of(), null, null, 1, false,
                selected.base(), selected.output(), 1);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            packet.encode(buffer);
            var received = GenericCraftPacketCodec.read(buffer);
            var frozen = provider.freeze(recipe, received.targetOutput(), level, received.baseItem());
            test.assertTrue(frozen != null, "选中的纹饰成品必须能由服务端重新组装");
            test.assertTrue(ItemStack.isSameItemSameTags(selected.output(), frozen.output()), "服务端换了成品");
            test.assertTrue(frozen.terminalInputs().get(1).ingredient().test(namedDiamond), "没有锁定选中的底材");
            test.assertTrue(!frozen.terminalInputs().get(1).ingredient().test(new ItemStack(Items.DIAMOND_CHESTPLATE)),
                    "同物品的全新甲不得顶替选中的旧甲");
            test.assertTrue(frozen.output().getDamageValue() == 17
                    && frozen.output().getOrCreateTag().getInt("RepairCost") == 4, "成品丢失底材标签");
            test.assertTrue(provider.freeze(recipe, received.targetOutput(), level, new ItemStack(Items.IRON_CHESTPLATE)) == null,
                    "铁胸甲不能被用于提交带标签的钻石胸甲成品");
        } finally {
            buffer.release();
        }
        test.succeed();
    }

    @GameTest(template = "infinite_water")
    public static void smithingDelegateAssemblesTheSelectedTrimFromReservedSlots(GameTestHelper test) {
        var level = test.getLevel();
        var id = ResourceLocation.parse("minecraft:coast_armor_trim_smithing_template_smithing_trim");
        var recipe = (SmithingTrimRecipe) level.getRecipeManager().byKey(id).orElseThrow();
        var base = new ItemStack(Items.DIAMOND_CHESTPLATE);
        base.setDamageValue(17);
        var option = DynamicTargetRecipeProvider.displayVariants(recipe, level.registryAccess(), List.of(), List.of(base))
                .stream().filter(variant -> ItemStack.isSameItemSameTags(base, variant.base())).findFirst().orElseThrow();
        var provider = DynamicTargetRecipeProvider.find(recipe);
        var frozen = provider.freeze(recipe, option.output(), level, option.base());
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.SMITHING_TABLE);
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "RSITrim"));
        var delegate = new VanillaMachineBatchDelegate();
        test.assertTrue(delegate.validateAndInit(player, id, level.dimension().location(), test.absolutePos(pos)),
                "已有锻造台必须能受理纹饰配方");
        delegate.setTargetOutput(frozen.output());
        var template = frozen.terminalInputs().get(0).ingredient().getItems()[0];
        var addition = frozen.terminalInputs().get(2).ingredient().getItems()[0];
        test.assertTrue(!delegate.startPreparedOperation(player, List.of(template,
                new ItemStack(Items.DIAMOND_CHESTPLATE), addition), ExtractionLedger.external()),
                "错误底材不能产生计划中的结果");
        test.assertTrue(delegate.startPreparedOperation(player, List.of(template, base, addition), ExtractionLedger.external()),
                "精确材料必须能完成配方");
        var products = delegate.outputSource().collectFinal(player).stacks();
        test.assertTrue(products.size() == 1 && ItemStack.isSameItemSameTags(frozen.output(), products.get(0)),
                "执行器必须交付实际组装出的精确变体");
        test.succeed();
    }
}
