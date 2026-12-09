package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.advancement.RecursiveCraftAdvancement;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.advancements.Advancement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementEarnEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.ObjectHolderRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DollBlockTest extends BootstrapTest {

    private static DollBlock dollBlock;
    private static DollBlockItem dollItem;

    @BeforeAll
    static void createDollInstances() throws ReflectiveOperationException {
        ForgeRegistry<Block> blocks = (ForgeRegistry<Block>) ForgeRegistries.BLOCKS;
        ForgeRegistry<Item> items = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean blocksLocked = blocks.isLocked();
        boolean itemsLocked = items.isLocked();
        blocks.unfreeze();
        items.unfreeze();
        try {
            unfreezeBuiltIn(BuiltInRegistries.BLOCK);
            unfreezeBuiltIn(BuiltInRegistries.ITEM);
            ResourceLocation id = ModItems.HUANG_LOVE_DOLL.getId();
            if (blocks.containsKey(id)) {
                dollBlock = (DollBlock) blocks.getValue(id);
            } else {
                dollBlock = new DollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion());
                blocks.register(id, dollBlock);
            }
            if (items.containsKey(id)) {
                dollItem = (DollBlockItem) items.getValue(id);
            } else {
                dollItem = new DollBlockItem(dollBlock, new Item.Properties());
                items.register(id, dollItem);
            }
        } finally {
            BuiltInRegistries.ITEM.freeze();
            BuiltInRegistries.BLOCK.freeze();
            if (itemsLocked) items.freeze();
            if (blocksLocked) blocks.freeze();
        }
    }

    @Test
    void dollBlockSupportsHorizontalRotationMirrorShapesAndRenderMode() {
        BlockState north = dollBlock.defaultBlockState();

        assertEquals(Direction.NORTH, north.getValue(DollBlock.FACING));
        assertFalse(north.getValue(DollBlock.LAUGHING));
        assertEquals(DollDisplayStyle.NORMAL, north.getValue(DollBlock.STYLE));
        assertEquals(RenderShape.MODEL, dollBlock.getRenderShape(north));
        assertEquals(RenderShape.ENTITYBLOCK_ANIMATED,
                dollBlock.getRenderShape(north.setValue(DollBlock.LAUGHING, true)));
        assertEquals(RenderShape.ENTITYBLOCK_ANIMATED,
                dollBlock.getRenderShape(north.setValue(DollBlock.STYLE, DollDisplayStyle.UPSIDE_DOWN)));
        assertEquals(RenderShape.ENTITYBLOCK_ANIMATED,
                dollBlock.getRenderShape(north.setValue(DollBlock.STYLE, DollDisplayStyle.MINI)));
        assertEquals(RenderShape.ENTITYBLOCK_ANIMATED,
                dollBlock.getRenderShape(north.setValue(DollBlock.STYLE, DollDisplayStyle.BIG)));

        assertEquals(Direction.EAST, dollBlock.rotate(north, Rotation.CLOCKWISE_90).getValue(DollBlock.FACING));
        assertEquals(Direction.SOUTH, dollBlock.rotate(north, Rotation.CLOCKWISE_180).getValue(DollBlock.FACING));
        assertEquals(Direction.WEST, dollBlock.rotate(north, Rotation.COUNTERCLOCKWISE_90).getValue(DollBlock.FACING));
        assertEquals(Direction.SOUTH, dollBlock.mirror(north, Mirror.LEFT_RIGHT).getValue(DollBlock.FACING));

        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockState state = north.setValue(DollBlock.FACING, direction);
            assertFalse(dollBlock.getShape(state, EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty()).isEmpty());
        }
    }

    @Test
    void anvilCustomNamesMapToExpectedDisplayStylesAndPersistOnBlockEntity() {
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("Dinnerbone"));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("  grumm "));
        assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName("迷你"));
        assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName("Mini"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("Big"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("giant"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("巨无霸"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("大"));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName("晃晃"));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName(null));

        assertEquals(2.0F, DollDisplayStyle.BIG.scale());
        assertEquals(0.55F, DollDisplayStyle.MINI.scale());
        assertTrue(DollDisplayStyle.UPSIDE_DOWN.isUpsideDown());

        ItemStack namedBig = new ItemStack(dollItem);
        namedBig.setHoverName(Component.literal("Big"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromStack(namedBig));

        BlockEntityType<?> mockType = Mockito.mock(BlockEntityType.class);
        BlockState bigState = dollBlock.defaultBlockState().setValue(DollBlock.STYLE, DollDisplayStyle.BIG);
        DollBlockEntity doll = new DollBlockEntity(mockType, BlockPos.ZERO, bigState);
        doll.setCustomName(Component.literal("Big"));

        CompoundTag saved = new CompoundTag();
        doll.saveAdditional(saved);
        DollBlockEntity restored = new DollBlockEntity(mockType, BlockPos.ZERO, bigState);
        restored.load(saved);
        assertEquals("Big", restored.getCustomName().getString());

        AABB bounds = doll.getRenderBoundingBox();
        assertTrue(bounds.getXsize() >= 2.0 && bounds.getYsize() >= 2.0 && bounds.getZsize() >= 2.0,
                "2x2x2 巨型玩偶的渲染包围盒应扩大避免视锥裁剪");
    }

    @Test
    void dollBlockItemUsesCuriosInsteadOfOccupyingVanillaHelmetSlot() {
        assertFalse(dollItem instanceof Equipable, "头部佩戴改为 Curios 可选饰品，不占用原版头盔槽");
    }

    @Test
    void skipLifeAwardsOneDollOnlyOnce() {
        ObjectHolderRegistry.applyObjectHolders(ForgeRegistries.Keys.ITEMS.location()::equals);
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        player.connection = Mockito.mock(ServerGamePacketListenerImpl.class);
        Inventory inventory = new Inventory(player);
        Mockito.when(player.getInventory()).thenReturn(inventory);
        Mockito.when(player.getPersistentData()).thenReturn(new CompoundTag());
        Advancement other = Advancement.Builder.advancement()
                .build(ResourceLocation.fromNamespaceAndPath("rs_integration", "other"));
        Advancement skipLife = Advancement.Builder.advancement()
                .build(ResourceLocation.fromNamespaceAndPath("rs_integration", "skip_life"));

        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(player, other));
        assertTrue(inventory.isEmpty());

        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(player, skipLife));
        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(player, skipLife));
        assertEquals(1, inventory.countItem(dollItem));
    }

    @Test
    void laughAnimationProducesInhaleBendHoldBellyAndSmoothReturn() {
        assertEquals(DollLaughAnimation.Pose.IDLE,
                DollLaughAnimation.sample(-1.0F, DollBlockEntity.LAUGH_DURATION_TICKS));
        assertEquals(DollLaughAnimation.Pose.IDLE,
                DollLaughAnimation.sample(DollBlockEntity.LAUGH_DURATION_TICKS, DollBlockEntity.LAUGH_DURATION_TICKS));

        DollLaughAnimation.Pose inhale = DollLaughAnimation.sample(3.5F, DollBlockEntity.LAUGH_DURATION_TICKS);
        assertTrue(inhale.torsoBendForwardDeg() < 0.0F, "起势阶段应微微后仰吸气");

        DollLaughAnimation.Pose peak = DollLaughAnimation.sample(18.0F, DollBlockEntity.LAUGH_DURATION_TICKS);
        assertTrue(peak.torsoBendForwardDeg() > 15.0F, "大笑中段应明显前倾弯腰");
        assertTrue(peak.armInwardDeg() > 20.0F, "大笑中段双臂应向内收拢捧腹");

        DollLaughAnimation.Pose ending = DollLaughAnimation.sample(79.5F, DollBlockEntity.LAUGH_DURATION_TICKS);
        assertTrue(Math.abs(ending.torsoBendForwardDeg()) < 2.0F, "结束前应平滑回到静息坐姿");
        assertTrue(Math.abs(ending.armInwardDeg()) < 2.0F, "结束前双臂应平滑复原");
    }

    @Test
    void contagiousLaughSchedulingHonorsDepthLimitDeduplicationAndAudioBounds() {
        BlockEntityType<?> mockType = Mockito.mock(BlockEntityType.class);
        BlockState idle = dollBlock.defaultBlockState();
        DollBlockEntity doll = new DollBlockEntity(mockType, BlockPos.ZERO, idle);

        assertFalse(doll.scheduleContagiousLaugh(idle, 6, 0));
        assertFalse(doll.scheduleContagiousLaugh(idle, 6, DollBlockEntity.MAX_CONTAGION_DEPTH + 1));
        assertFalse(doll.scheduleContagiousLaugh(idle.setValue(DollBlock.LAUGHING, true), 6, 1));

        assertTrue(doll.scheduleContagiousLaugh(idle, 8, 1));
        assertEquals(8, doll.getPendingLaughDelayTicks());
        assertFalse(doll.scheduleContagiousLaugh(idle, 4, 1));

        RandomSource random = RandomSource.create(42L);
        for (int i = 0; i < 32; i++) {
            float pitch = DollBlockEntity.computeContagionPitch(random);
            assertTrue(pitch >= 0.90F && pitch <= 1.12F, "被传染音高应在合唱微偏区间内");
            int nearDelay = DollBlockEntity.computeContagionDelayTicks(1.0, random);
            int farDelay = DollBlockEntity.computeContagionDelayTicks(4.5, random);
            assertTrue(nearDelay >= 6 && nearDelay <= 10);
            assertTrue(farDelay >= 13 && farDelay <= 17);
        }

        assertEquals(1.0F, DollBlockEntity.computeLaughVolume(0));
        assertTrue(DollBlockEntity.computeLaughVolume(1) < 1.0F);
        assertTrue(DollBlockEntity.computeLaughVolume(DollBlockEntity.MAX_CONTAGION_DEPTH) >= 0.65F);
    }

    @Test
    void huangLoveDollAssetsSoundsCuriosAndLocalizationExistWithoutRecipe() throws IOException {
        JsonObject blockstate = readJson("assets/rs_integration/blockstates/huang_love_doll.json");
        JsonArray multipart = blockstate.getAsJsonArray("multipart");
        assertNotNull(multipart);
        assertEquals(4, multipart.size());

        JsonObject blockModel = readJson("assets/rs_integration/models/block/huang_love_doll.json");
        assertEquals("minecraft:cutout", blockModel.get("render_type").getAsString());
        assertEquals("rs_integration:block/huang_love_doll",
                blockModel.getAsJsonObject("textures").get("skin").getAsString());

        JsonObject itemModel = readJson("assets/rs_integration/models/item/huang_love_doll.json");
        assertEquals("rs_integration:block/huang_love_doll", itemModel.get("parent").getAsString());

        JsonObject lootTable = readJson("data/rs_integration/loot_tables/blocks/huang_love_doll.json");
        assertEquals("minecraft:block", lootTable.get("type").getAsString());
        JsonObject entry = lootTable.getAsJsonArray("pools").get(0).getAsJsonObject()
                .getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals("minecraft:copy_name",
                entry.getAsJsonArray("functions").get(0).getAsJsonObject().get("function").getAsString());

        JsonObject curiosTag = readJson("data/curios/tags/items/head.json");
        assertFalse(curiosTag.get("replace").getAsBoolean());
        assertEquals("rs_integration:huang_love_doll", curiosTag.getAsJsonArray("values").get(0).getAsString());

        JsonObject curiosSlot = readJson("data/rs_integration/curios/entities/doll.json");
        assertEquals("player", curiosSlot.getAsJsonArray("entities").get(0).getAsString());
        assertEquals("head", curiosSlot.getAsJsonArray("slots").get(0).getAsString());

        JsonObject sounds = readJson("assets/rs_integration/sounds.json");
        JsonObject laughSound = sounds.getAsJsonObject("doll.huang_love_laugh");
        assertNotNull(laughSound);
        assertEquals("subtitle.rs_integration.huang_love_doll.laugh",
                laughSound.get("subtitle").getAsString());

        try (InputStream texture = resource("assets/rs_integration/textures/block/huang_love_doll.png")) {
            assertNotNull(texture, "应存在晃晃玩偶皮肤贴图");
        }
        try (InputStream audio = resource("assets/rs_integration/sounds/doll/huang_love_laugh.ogg")) {
            assertNotNull(audio, "应存在晃晃玩偶笑声音频");
            assertTrue(audio.readAllBytes().length > 1000, "笑声音频内容不应为空");
        }

        JsonObject zhCn = readJson("assets/rs_integration/lang/zh_cn.json");
        assertEquals("晃晃玩偶", zhCn.get("block.rs_integration.huang_love_doll").getAsString());
        assertEquals("晃晃玩偶", zhCn.get("item.rs_integration.huang_love_doll").getAsString());
        assertEquals("进奶家门，做奶家人。", zhCn.get(DollBlockItem.TOOLTIP_KEY).getAsString());
        assertEquals("按住 Shift 阅读故事", zhCn.get(DollBlockItem.LORE_PREFIX + "expand").getAsString());
        assertEquals("全网呼叫奶家人", zhCn.get(DollBlockItem.LORE_PREFIX + "title").getAsString());
        assertEquals("晃晃玩偶：捧腹大笑", zhCn.get("subtitle.rs_integration.huang_love_doll.laugh").getAsString());

        JsonObject enUs = readJson("assets/rs_integration/lang/en_us.json");
        assertEquals("Huang_Love Doll", enUs.get("block.rs_integration.huang_love_doll").getAsString());
        assertEquals("Huang_Love Doll", enUs.get("item.rs_integration.huang_love_doll").getAsString());
        assertNotNull(enUs.get(DollBlockItem.TOOLTIP_KEY));
        assertNotNull(enUs.get(DollBlockItem.LORE_PREFIX + "expand"));
        assertNotNull(enUs.get(DollBlockItem.LORE_PREFIX + "title"));
        assertEquals("Huang_Love Doll laughs heartily",
                enUs.get("subtitle.rs_integration.huang_love_doll.laugh").getAsString());

        for (int line = 1; line <= DollBlockItem.LORE_LINE_COUNT; line++) {
            String key = DollBlockItem.LORE_PREFIX + line;
            assertNotNull(zhCn.get(key), "缺少中文故事键: " + key);
            assertNotNull(enUs.get(key), "缺少英文故事键: " + key);
        }

        assertNull(resource("data/rs_integration/recipes/huang_love_doll.json"), "当前阶段不注册公开合成表");
    }

    @Test
    void commonDollClassesRemainDedicatedServerAndNoCuriosSafe() throws IOException {
        for (Class<?> type : List.of(
                DollBlock.class, DollBlockItem.class, DollBlockEntity.class,
                DollRegistry.class, DollLaughAnimation.class, DollDisplayStyle.class)) {
            String constants = readBytecodeConstants(type);
            assertFalse(constants.contains("net/minecraft/client/"),
                    type.getSimpleName() + " 不应直接依赖客户端类");
            assertFalse(constants.contains("top/theillusivec4/curios/"),
                    type.getSimpleName() + " 不应直接依赖可选模组 Curios");
        }
        String clientSetupConstants = readBytecodeConstants(DollClientSetup.class);
        assertFalse(clientSetupConstants.contains("top/theillusivec4/curios/"),
                "DollClientSetup 应仅在检测 Curios 已加载后通过反射注册饰品渲染器");
    }

    private static String readBytecodeConstants(Class<?> type) throws IOException {
        String path = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream input = type.getResourceAsStream(path)) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static void unfreezeBuiltIn(Object registry) throws ReflectiveOperationException {
        Method unfreeze = registry.getClass().getMethod("unfreeze");
        unfreeze.setAccessible(true);
        unfreeze.invoke(registry);
    }

    private static InputStream resource(String path) {
        return DollBlockTest.class.getClassLoader().getResourceAsStream(path);
    }

    private static JsonObject readJson(String path) throws IOException {
        try (InputStream stream = resource(path)) {
            assertNotNull(stream, "缺少资源文件: " + path);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
