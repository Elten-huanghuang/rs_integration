package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GooseProgressTest extends BootstrapTest {
    @Test
    void reactionMessagesPreserveTheirWireFormat() {
        BlockPos pos = new BlockPos(-12, 64, 27);
        ResourceLocation chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");
        for (int action : new int[]{GooseReaction.FIRST_FEED, GooseReaction.REPEAT_FEED, GooseReaction.PET}) {
            GooseReaction message = new GooseReaction(pos, action, action == GooseReaction.PET ? null : chicken);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                GooseReaction.encode(message, buffer);
                assertEquals(pos, buffer.readBlockPos());
                assertEquals(action, buffer.readUnsignedByte());
                if (action != GooseReaction.PET) assertEquals(chicken, buffer.readResourceLocation());
                assertFalse(buffer.isReadable());
                buffer.readerIndex(0);
                assertEquals(message, GooseReaction.decode(buffer));
                assertFalse(buffer.isReadable());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void emptyEntityRegistryNeverReportsAwakeningOrCompletion() {
        GooseState state = new GooseState(true, true, 0, 0, 0, GooseState.AUTO,
                0.5, 0.1, 0.1, 0.5);
        assertFalse(state.awake());
        assertFalse(state.complete());
        assertEquals(GooseState.HIDDEN, state.shown());
    }

    @Test
    void feedingAttemptsAndCollectedModelsRemainSeparateAndPersistent() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        ResourceLocation chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");

        progress.recordSelfFeedAttempt();
        progress.record(chicken);
        assertEquals(1L, progress.selfFeedAttempts());
        assertEquals(1L, progress.feedCount());
        assertTrue(progress.add(chicken));
        assertFalse(progress.add(chicken));

        GooseProgress restored = new GooseProgress(saved);
        assertEquals(1L, restored.selfFeedAttempts());
        assertEquals(1L, restored.feedCount());
        assertEquals(1, restored.ids().size());
    }

    @Test
    void unlockedTitleBitsArePermanentAndMerged() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        assertEquals(0b0011, progress.unlockTitles(0b0011));
        assertEquals(0b1011, progress.unlockTitles(0b1000));
        assertEquals(0b1011, new GooseProgress(saved).unlockedTitles());
    }

    @Test
    void repeatedFeedCountersSaturateInsteadOfOverflowing() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        CompoundTag data = saved.getCompound("rs_integration:goose_collection");
        CompoundTag byType = new CompoundTag();
        ResourceLocation chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");
        byType.putLong(chicken.toString(), Long.MAX_VALUE);
        data.put("ByType", byType);
        data.putLong("FeedCount", Long.MAX_VALUE);

        assertEquals(Long.MAX_VALUE, progress.record(chicken));
        assertEquals(Long.MAX_VALUE, progress.repeated(chicken));
        assertEquals(Long.MAX_VALUE, progress.feedCount());
    }

    @Test
    void wornWithoutFeedingStreakResetsOnFeedAndRemainsRecoverable() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        ResourceLocation chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");

        progress.wornTick(500L);
        assertEquals(500L, progress.wornTicks());
        assertEquals(500L, progress.wornSinceFeedTicks());

        progress.record(chicken);
        assertEquals(500L, progress.wornTicks());
        assertEquals(0L, progress.wornSinceFeedTicks());

        progress.wornTick(24L * 72000L);
        assertEquals(24L * 72000L, progress.wornSinceFeedTicks());
    }

    @Test
    void rapidFeedRejectsNegativeTimeDeltaAndAcceptsWindow() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        for (int i = 0; i < 10; i++) progress.recordRapid(1000L + i * 10L);
        assertTrue(progress.rapid(1100L));
        assertFalse(progress.rapid(1201L));
        assertFalse(progress.rapid(999L));
    }

    @Test
    void bookSnapshotListsEveryAvailableModelAndItsFeedCount() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        ResourceLocation chicken = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");
        ResourceLocation cow = ResourceLocation.fromNamespaceAndPath("minecraft", "cow");
        progress.record(chicken);
        progress.add(chicken);
        progress.record(chicken);
        progress.add(chicken);

        GooseBook book = GooseBook.snapshot(Set.of(chicken, cow), progress);
        assertEquals(2, book.counts().size());
        assertEquals(2L, book.counts().get(chicken));
        assertEquals(0L, book.counts().get(cow));
    }

    @Test
    void allGooseDollShapesStayWithinSingleBlockBounds() {
        for (DollDisplayStyle style : DollDisplayStyle.values()) {
            for (Direction facing : Direction.Plane.HORIZONTAL) {
                VoxelShape shape = GooseDollShapes.get(style, facing);
                assertFalse(shape.isEmpty(), style + "/" + facing);
                assertEquals(1, shape.toAabbs().size(), "Expected single clean box for " + style + "/" + facing);
                AABB bounds = shape.bounds();
                assertTrue(bounds.minX >= 0.0 && bounds.maxX <= 1.0, style + " X: " + bounds);
                assertTrue(bounds.minY >= 0.0 && bounds.maxY <= 1.0, style + " Y: " + bounds);
                assertTrue(bounds.minZ >= 0.0 && bounds.maxZ <= 1.0, style + " Z: " + bounds);
            }
        }
    }

    @Test
    void curiosHeadTagIncludesGooseDoll() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                getClass().getClassLoader().getResourceAsStream("data/curios/tags/items/head.json")),
                StandardCharsets.UTF_8)) {
            var values = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("values");
            boolean found = false;
            for (var el : values) {
                if ("rs_integration:goose_doll".equals(el.getAsString())) found = true;
            }
            assertTrue(found, "rs_integration:goose_doll must be tagged in curios:head");
        }
    }

    @Test
    void shownMasksOutOfRangeBitsAndReturnsHiddenWhenNoneUnlocked() {
        GooseState dirty = new GooseState(true, true, 0, 10, 1 << 25, GooseState.AUTO, 0.5, 0.1, 0.05, 0.5);
        assertEquals(GooseState.HIDDEN, dirty.shown());
        GooseState valid = new GooseState(true, true, 1, 10, (1 << 25) | (1 << 3), GooseState.AUTO, 0.5, 0.1, 0.05, 0.5);
        assertEquals(3, valid.shown());
    }

    @Test
    void themeRewardIsClaimedOnceAndTracksPendingDelivery() {
        CompoundTag saved = new CompoundTag();
        GooseProgress progress = new GooseProgress(saved);
        assertFalse(progress.themeRewarded());
        assertFalse(progress.themePending());

        assertTrue(progress.claimThemeReward());
        assertTrue(progress.themeRewarded());
        assertTrue(progress.themePending());
        assertFalse(progress.claimThemeReward());

        GooseProgress restored = new GooseProgress(saved);
        assertTrue(restored.themeRewarded());
        assertTrue(restored.themePending());

        restored.markThemeDelivered();
        assertFalse(new GooseProgress(saved).themePending());
        assertTrue(new GooseProgress(saved).themeRewarded());
    }

    @Test
    void dropChanceScalesWithDiminishingLuckCurveAndRespectsBounds() {
        assertEquals(0.10, GooseService.effectiveDropChance(0.10, 0.50, 20.0, 0.0), 1e-6);
        assertEquals(0.10, GooseService.effectiveDropChance(0.10, 0.50, 20.0, -5.0), 1e-6);
        assertEquals(0.10, GooseService.effectiveDropChance(0.10, 0.50, 20.0, Double.NaN), 1e-6);
        assertEquals(0.18, GooseService.effectiveDropChance(0.10, 0.50, 20.0, 5.0), 1e-6);
        assertEquals(0.30, GooseService.effectiveDropChance(0.10, 0.50, 20.0, 20.0), 1e-6);
        assertTrue(GooseService.effectiveDropChance(0.10, 0.50, 20.0, 1000.0) < 0.50);
        // Server override base > cap must never clamp down below configured base
        assertEquals(0.75, GooseService.effectiveDropChance(0.75, 0.50, 20.0, 20.0), 1e-6);
    }

    @Test
    void gooseChineseRenameKeywordsWorkStandaloneAndCombinedWithoutFalsePositives() {
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("倒立"));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("倒立大鹅"));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("大鹅倒立"));
        assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName("迷你大鹅"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("巨大"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("巨大大鹅"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("巨无霸大鹅"));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName("大鹅玩偶"));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName("大鹅"));
    }

    @Test
    void mobModelDollStacksToSixtyFour() {
        var blocks = (ForgeRegistry<Block>) ForgeRegistries.BLOCKS;
        var items = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean bLock = blocks.isLocked(), iLock = items.isLocked();
        blocks.unfreeze();
        items.unfreeze();
        try {
            RsiTestKit.call(BuiltInRegistries.BLOCK, "unfreeze");
            RsiTestKit.call(BuiltInRegistries.ITEM, "unfreeze");
            ResourceLocation id = ModItems.MOB_MODEL_DOLL.getId();
            Block block = blocks.containsKey(id) ? blocks.getValue(id)
                    : new MobModelDollBlock(BlockBehaviour.Properties.copy(Blocks.DARK_OAK_PLANKS), () -> null);
            if (!blocks.containsKey(id)) blocks.register(id, block);
            MobModelDollItem item = items.containsKey(id) ? (MobModelDollItem) items.getValue(id)
                    : new MobModelDollItem(block);
            if (!items.containsKey(id)) items.register(id, item);

            ItemStack z1 = new ItemStack(item);
            z1.getOrCreateTag().putString(MobModelDollItem.ENTITY_ID_TAG, "minecraft:zombie");
            ItemStack z2 = new ItemStack(item);
            z2.getOrCreateTag().putString(MobModelDollItem.ENTITY_ID_TAG, "minecraft:zombie");
            ItemStack s1 = new ItemStack(item);
            s1.getOrCreateTag().putString(MobModelDollItem.ENTITY_ID_TAG, "minecraft:slime");

            assertEquals(64, item.getMaxStackSize(z1));
            assertTrue(ItemStack.isSameItemSameTags(z1, z2));
            assertFalse(ItemStack.isSameItemSameTags(z1, s1));
        } finally {
            if (bLock) blocks.freeze();
            if (iLock) items.freeze();
        }
    }

    @Test
    void gooseCopyRecipeAcceptsAnyEightWoolAroundCenterDoll() throws Exception {
        Item dummyDoll = Items.NETHER_STAR;
        GooseCopyRecipe recipe = new GooseCopyRecipe(
                ResourceLocation.fromNamespaceAndPath("rs_integration", "goose_doll"), dummyDoll, false);
        assertFalse(recipe.isSpecial(), "Copy recipe should be visible in JEI/EMI");

        // 外圈 8 格统一暴露 minecraft:wool 标签，中心格匹配大鹅玩偶
        var ingredients = recipe.getIngredients();
        assertEquals(9, ingredients.size());
        for (int i = 0; i < 9; i++) {
            if (i == 4) {
                assertTrue(ingredients.get(i).test(new ItemStack(dummyDoll)));
            } else {
                assertEquals("{\"tag\":\"minecraft:wool\"}", ingredients.get(i).toJson().toString());
            }
        }

        // 同色 8 个羊毛可直接复制
        Item[] sameColor = {
                Items.WHITE_WOOL, Items.WHITE_WOOL, Items.WHITE_WOOL, Items.WHITE_WOOL,
                Items.WHITE_WOOL, Items.WHITE_WOOL, Items.WHITE_WOOL, Items.WHITE_WOOL
        };
        CraftingContainer sameColorGrid = makeGrid(dummyDoll, sameColor);
        assertTrue(recipe.matches(sameColorGrid, null));
        ItemStack sameOut = recipe.assemble(sameColorGrid, RegistryAccess.EMPTY);
        assertEquals(dummyDoll, sameOut.getItem());
        assertEquals(2, sameOut.getCount());

        // 混色 8 个羊毛同样可复制
        Item[] mixed = {
                Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
                Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.CYAN_WOOL
        };
        CraftingContainer mixedGrid = makeGrid(dummyDoll, mixed);
        assertTrue(recipe.matches(mixedGrid, null));
        ItemStack out = recipe.assemble(mixedGrid, RegistryAccess.EMPTY);
        assertEquals(dummyDoll, out.getItem());
        assertEquals(2, out.getCount());

        // Non-wool item must be rejected
        Item[] nonWool = {
                Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
                Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.STONE
        };
        assertFalse(recipe.matches(makeGrid(dummyDoll, nonWool), null));

        // Wrong center item must be rejected
        assertFalse(recipe.matches(makeGrid(Items.DIAMOND, sameColor), null));

        // Verify recipe and theme advancement JSON resources exist
        ClassLoader cl = getClass().getClassLoader();
        assertNotNull(cl.getResourceAsStream("data/rs_integration/recipes/goose_doll.json"));
        assertNotNull(cl.getResourceAsStream("data/rs_integration/advancements/doll/goose/theme_saved.json"));
    }

    @Test
    void curiosDependentGooseAdvancementsDeclareCuriosCondition() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        for (String name : new String[]{"worn_24", "worn_100", "self_feed", "kills_10000"}) {
            String path = "data/rs_integration/advancements/doll/goose/" + name + ".json";
            try (var stream = cl.getResourceAsStream(path)) {
                assertNotNull(stream, "缺少进度文件 " + path);
                JsonObject root = JsonParser.parseReader(
                        new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
                JsonArray conditions = root.getAsJsonArray("conditions");
                assertNotNull(conditions, path + " 缺少 curios 加载条件");
                boolean hasCurios = false;
                for (JsonElement element : conditions) {
                    JsonObject cond = element.getAsJsonObject();
                    if ("forge:mod_loaded".equals(cond.get("type").getAsString())
                            && "curios".equals(cond.get("modid").getAsString())) {
                        hasCurios = true;
                        break;
                    }
                }
                assertTrue(hasCurios, path + " 应声明 forge:mod_loaded(curios) 条件以匹配父进度 doll/family");
            }
        }
    }

    private static CraftingContainer makeGrid(Item center, Item[] outerEight) {
        TransientCraftingContainer grid = new TransientCraftingContainer(new AbstractContainerMenu(null, -1) {
            @Override public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player p, int i) { return ItemStack.EMPTY; }
            @Override public boolean stillValid(net.minecraft.world.entity.player.Player p) { return true; }
        }, 3, 3);
        int k = 0;
        for (int i = 0; i < 9; i++) {
            grid.setItem(i, new ItemStack(i == 4 ? center : outerEight[k++]));
        }
        return grid;
    }
}
