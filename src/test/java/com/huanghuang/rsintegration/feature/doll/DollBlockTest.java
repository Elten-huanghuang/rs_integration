package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.advancement.RecursiveCraftAdvancement;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.VanillaIngredientSerializer;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementEarnEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.RegistryObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
        // 只更新玩偶引用，避免全局刷新触碰其他测试加载的未初始化注册表。
        Method updateReference = RegistryObject.class.getDeclaredMethod("updateReference", IForgeRegistry.class);
        updateReference.setAccessible(true);
        updateReference.invoke(ModItems.HUANG_LOVE_DOLL, items);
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
        assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName("晃晃玩偶+MiNi"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName("晃晃玩偶【巨无霸】"));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("Grumm 晃晃玩偶"));
        assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName("晃晃玩偶 Big + mini"));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName("minimap bigger mini2 大冒险"));

        assertEquals(2.0F, DollDisplayStyle.BIG.scale());
        assertEquals(0.55F, DollDisplayStyle.MINI.scale());
        assertTrue(DollDisplayStyle.UPSIDE_DOWN.isUpsideDown());

        ItemStack namedBig = new ItemStack(dollItem);
        namedBig.setHoverName(Component.literal("晃晃玩偶 + Big"));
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
    void dollCanOnlyBeEquippedOnceAcrossFunctionalAndCosmeticSlots() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        ICuriosItemHandler inventory = Mockito.mock(ICuriosItemHandler.class);
        ItemStack doll = new ItemStack(dollItem);
        ItemStack renamedDoll = doll.copy();
        renamedDoll.setHoverName(Component.literal("Mini"));
        DollCurioItem curio = new DollCurioItem();
        Map<String, ICurioStacksHandler> functionalSlots = Map.of(
                "head", curiosSlots(List.of(doll, ItemStack.EMPTY), List.of(ItemStack.EMPTY, ItemStack.EMPTY)),
                "curio", curiosSlots(List.of(ItemStack.EMPTY), List.of(ItemStack.EMPTY)));
        Map<String, ICurioStacksHandler> cosmeticSlots = Map.of(
                "head", curiosSlots(List.of(ItemStack.EMPTY, ItemStack.EMPTY),
                        List.of(renamedDoll, ItemStack.EMPTY)));

        try (MockedStatic<CuriosApi> api = Mockito.mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
            Mockito.when(inventory.getCurios()).thenReturn(functionalSlots);

            assertTrue(curio.canEquip(new SlotContext("head", player, 0, false, true), renamedDoll),
                    "当前功能槽应允许重新校验或替换同类玩偶");
            assertFalse(curio.canEquip(new SlotContext("head", player, 1, false, true), renamedDoll),
                    "不能向新增头饰栏再戴一只玩偶");
            assertFalse(curio.canEquip(new SlotContext("curio", player, 0, false, true), renamedDoll),
                    "不同栏位的相同索引也必须检查唯一性");
            assertFalse(curio.canEquip(new SlotContext("head", player, 0, true, true), renamedDoll),
                    "同一索引的功能栏与外观栏不能同时佩戴");

            Mockito.when(inventory.getCurios()).thenReturn(cosmeticSlots);

            assertTrue(curio.canEquip(new SlotContext("head", player, 0, true, true), doll),
                    "当前外观槽应允许重新校验或替换同类玩偶");
            assertFalse(curio.canEquip(new SlotContext("head", player, 1, true, true), doll),
                    "外观栏之间也不能重复佩戴");
            assertFalse(curio.canEquip(new SlotContext("head", player, 0, false, true), doll),
                    "外观栏的改名玩偶也应阻止功能栏重复佩戴");
            assertFalse(curio.canEquip(new SlotContext("curio", player, 0, true, true), doll),
                    "外观栏的唯一性应覆盖不同栏位");
        }
    }

    @Test
    void unequippedDollsDoNotBlockEquippingOneDoll() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        Inventory carried = new Inventory(player);
        carried.add(new ItemStack(dollItem, 8));
        Mockito.when(player.getInventory()).thenReturn(carried);
        ICuriosItemHandler inventory = Mockito.mock(ICuriosItemHandler.class);
        Map<String, ICurioStacksHandler> slots = Map.of(
                "head", curiosSlots(List.of(new ItemStack(Items.DIAMOND_HELMET), ItemStack.EMPTY),
                        List.of(ItemStack.EMPTY, ItemStack.EMPTY)));
        Mockito.when(inventory.getCurios()).thenReturn(slots);
        DollCurioItem curio = new DollCurioItem();

        try (MockedStatic<CuriosApi> api = Mockito.mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
            assertTrue(curio.canEquip(new SlotContext("head", player, 1, false, true), new ItemStack(dollItem)));
            assertTrue(curio.canEquip(new SlotContext("head", player, 0, true, true), new ItemStack(dollItem)));

            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.empty());
            assertTrue(curio.canEquip(new SlotContext("head", player, 0, false, true), new ItemStack(dollItem)));
        }
    }

    @Test
    void flightRequiresTheVanillaAdvancementAndAFunctionalHeadSlot() {
        PlayerAdvancements progress = Mockito.mock(PlayerAdvancements.class);
        Advancement elytra = Mockito.mock(Advancement.class);
        AdvancementProgress elytraProgress = Mockito.mock(AdvancementProgress.class);
        Mockito.when(progress.getOrStartProgress(elytra)).thenReturn(elytraProgress);
        assertFalse(DollFlight.completed(progress, null));
        assertFalse(DollFlight.completed(progress, elytra));
        Mockito.when(elytraProgress.isDone()).thenReturn(true);
        assertTrue(DollFlight.completed(progress, elytra));

        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        ICuriosItemHandler inventory = Mockito.mock(ICuriosItemHandler.class);
        ItemStack doll = new ItemStack(dollItem);
        ICurioStacksHandler cosmetic = curiosSlots(List.of(ItemStack.EMPTY), List.of(doll));
        ICurioStacksHandler equipped = curiosSlots(List.of(doll), List.of(ItemStack.EMPTY));
        try (MockedStatic<CuriosApi> api = Mockito.mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
            Mockito.when(inventory.getCurios()).thenReturn(Map.of("head", cosmetic, "curio", equipped));
            assertFalse(DollCurioItem.isWearingDoll(player));
            Mockito.when(inventory.getCurios()).thenReturn(Map.of("head", equipped));
            assertTrue(DollCurioItem.isWearingDoll(player));
        }
    }

    @Test
    void removingTheDollRevokesOnlyItsOwnFlightGrant() {
        ServerPlayer player = Mockito.mock(ServerPlayer.class);
        Abilities abilities = new Abilities();
        Mockito.when(player.getAbilities()).thenReturn(abilities);

        assertTrue(DollFlight.updateGrant(player, true));
        assertTrue(abilities.mayfly);
        assertFalse(DollFlight.updateGrant(player, true), "权限未变化时不应重复发包");
        abilities.flying = true;
        assertTrue(DollFlight.updateGrant(player, false));
        assertFalse(abilities.mayfly);
        assertFalse(abilities.flying);

        abilities.mayfly = true;
        abilities.flying = true;
        assertFalse(DollFlight.updateGrant(player, true));
        assertFalse(DollFlight.updateGrant(player, false));
        assertTrue(abilities.mayfly, "摘下玩偶不会收回玩家已有的飞行权限");
        assertTrue(abilities.flying);

        abilities.mayfly = false;
        assertTrue(DollFlight.updateGrant(player, true));
        Mockito.when(player.isCreative()).thenReturn(true);
        assertFalse(DollFlight.updateGrant(player, false));
        assertTrue(abilities.mayfly, "切换到创造模式后由原版管理飞行");
    }

    @Test
    void respawnDoesNotTransferOwnershipOfAFlightGrant() {
        ServerPlayer oldPlayer = Mockito.mock(ServerPlayer.class);
        Mockito.when(oldPlayer.getAbilities()).thenReturn(new Abilities());
        assertTrue(DollFlight.updateGrant(oldPlayer, true));

        ServerPlayer newPlayer = Mockito.mock(ServerPlayer.class);
        DollFlight.onClone(new PlayerEvent.Clone(newPlayer, oldPlayer, true));
        assertFalse(DollFlight.updateGrant(oldPlayer, false), "旧玩家已不再持有玩偶授权");

        Abilities newAbilities = new Abilities();
        newAbilities.mayfly = true;
        Mockito.when(newPlayer.getAbilities()).thenReturn(newAbilities);
        assertFalse(DollFlight.updateGrant(newPlayer, false));
        assertTrue(newAbilities.mayfly);
    }

    @Test
    void dollFlightStateRoundTripsForTheTrackedEntity() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var update = new DollFlightSync.Update(731, DollFlightSync.State.FLYING);
            DollFlightSync.encode(update, buffer);
            assertEquals(update, DollFlightSync.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void skipLifeAwardsOneDollOnlyOnce() {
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
    void huangLoveDollAssetsSoundsCuriosLocalizationAndCopyingRecipeExist() throws IOException {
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
        String abilityPrefix = "item.rs_integration.huang_love_doll.ability.";
        var abilityKeys = zhCn.keySet().stream().filter(key -> key.startsWith(abilityPrefix)).sorted().toList();
        assertFalse(abilityKeys.isEmpty());
        assertEquals(abilityKeys, enUs.keySet().stream().filter(key -> key.startsWith(abilityPrefix)).sorted().toList());
        try (InputStream wing = resource("assets/rs_integration/textures/block/huang_love_doll_wing.png")) {
            assertNotNull(wing, "缺少小鞘翅贴图");
        }

        JsonObject recipeJson = readJson("data/rs_integration/recipes/huang_love_doll.json");
        assertEquals("minecraft:crafting_shapeless", recipeJson.get("type").getAsString());
        if (CraftingHelper.getID(VanillaIngredientSerializer.INSTANCE) == null) {
            CraftingHelper.register(ResourceLocation.fromNamespaceAndPath("minecraft", "item"),
                    VanillaIngredientSerializer.INSTANCE);
        }
        ShapelessRecipe recipe = RecipeSerializer.SHAPELESS_RECIPE.fromJson(
                ResourceLocation.fromNamespaceAndPath("rs_integration", "huang_love_doll"), recipeJson);
        assertEquals(3, recipe.getIngredients().size());
        assertTrue(recipe.getIngredients().get(0).test(new ItemStack(dollItem)),
                "复制配方必须先持有一只晃晃玩偶");
        assertEquals("minecraft:wool",
                recipe.getIngredients().get(1).toJson().getAsJsonObject().get("tag").getAsString(),
                "任意颜色羊毛均可用于复制");
        assertTrue(recipe.getIngredients().get(2).test(new ItemStack(Items.STRING)));
        assertTrue(recipe.canCraftInDimensions(2, 2), "背包合成格应能完成复制");
        ItemStack result = recipe.getResultItem(RegistryAccess.EMPTY);
        assertTrue(result.is(dollItem));
        assertEquals(2, result.getCount(), "消耗一只玩偶后产出两只，每次净增一只");
    }

    @Test
    void commonDollClassesRemainDedicatedServerAndNoCuriosSafe() throws IOException {
        for (Class<?> type : List.of(
                DollBlock.class, DollBlockItem.class, DollBlockEntity.class,
                DollRegistry.class, DollLaughAnimation.class, DollDisplayStyle.class,
                DollFlight.class, DollFlightSync.class, DollWardenVision.class,
                DollVisionUnlock.class, DollVisionSync.class)) {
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

    @Nested
    class WardenVision {

        @Test
        void viewConeAcceptsOnlyTargetsInFront() {
            Vec3 eye = new Vec3(0.0D, 64.0D, 0.0D);
            Vec3 look = new Vec3(0.0D, 0.0D, 1.0D);
            assertTrue(DollWardenVision.isInViewCone(
                    eye, look, new Vec3(0.0D, 64.0D, 10.0D), DollWardenVision.VIEW_DOT));
            assertFalse(DollWardenVision.isInViewCone(
                    eye, look, new Vec3(0.0D, 64.0D, -10.0D), DollWardenVision.VIEW_DOT),
                    "背后的坚守者不该触发夜视");
            assertTrue(DollWardenVision.isInViewCone(eye, look, eye, DollWardenVision.VIEW_DOT),
                    "贴脸时直接视为可见，避免除零");
        }

        @Test
        void awakeningRequiresWardenInRangeAndUnobstructed() {
            Player player = Mockito.mock(Player.class);
            Level level = Mockito.mock(Level.class);
            Warden warden = Mockito.mock(Warden.class);
            Mockito.when(player.level()).thenReturn(level);
            Mockito.when(player.getBoundingBox()).thenReturn(new AABB(0, 64, 0, 1, 66, 1));
            Mockito.when(player.getEyePosition()).thenReturn(new Vec3(0, 65, 0));
            Mockito.when(player.getLookAngle()).thenReturn(new Vec3(0, 0, 1));
            Mockito.when(level.getEntitiesOfClass(Mockito.eq(Warden.class), Mockito.any(), Mockito.any()))
                    .thenReturn(List.of(warden));

            Mockito.when(warden.position()).thenReturn(new Vec3(22, 65, 32));
            Mockito.when(player.hasLineOfSight(warden)).thenReturn(true);
            assertFalse(DollWardenVision.seesWarden(player), "搜索盒内但超过 32 格距离");

            Mockito.when(warden.position()).thenReturn(new Vec3(0, 65, 32));
            assertTrue(DollWardenVision.seesWarden(player), "距离刚好 32 格");

            Mockito.when(player.hasLineOfSight(warden)).thenReturn(false);
            assertFalse(DollWardenVision.seesWarden(player), "视线被方块阻挡");
        }

        @Test
        void awakeningFlagPersistsInPlayerData() {
            CompoundTag data = new CompoundTag();
            assertFalse(DollVisionUnlock.isUnlocked(data), "默认未觉醒");
            DollVisionUnlock.markUnlocked(data);
            assertTrue(DollVisionUnlock.isUnlocked(data));
            assertTrue(data.getCompound(ServerPlayer.PERSISTED_NBT_TAG)
                    .getBoolean(DollVisionUnlock.UNLOCKED_KEY), "标记应写进持久 NBT");
        }

        @Test
        void visionSyncCarriesBothAwakeningStates() {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var locked = new DollVisionSync.Update(false);
                var unlocked = new DollVisionSync.Update(true);
                DollVisionSync.encode(locked, buffer);
                DollVisionSync.encode(unlocked, buffer);
                assertEquals(locked, DollVisionSync.decode(buffer));
                assertEquals(unlocked, DollVisionSync.decode(buffer));
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }

        @Test
        void brightnessRampsAndClamps() {
            float rise = 0.0F;
            for (int tick = 0; tick < 20; tick++) rise = DollWardenVision.approach(rise, true);
            assertEquals(1.0F, rise, 1.0E-6F);
            assertEquals(1.0F, DollWardenVision.approach(1.0F, true), "全开后不应溢出");

            float fall = 1.0F;
            for (int tick = 0; tick < 30; tick++) fall = DollWardenVision.approach(fall, false);
            assertEquals(0.0F, fall, 1.0E-6F);
            assertEquals(0.0F, DollWardenVision.approach(0.0F, false), "全关后不应为负");
        }
    }

    private static ICurioStacksHandler curiosSlots(List<ItemStack> functional, List<ItemStack> cosmetic) {
        IDynamicStackHandler stacks = Mockito.mock(IDynamicStackHandler.class);
        IDynamicStackHandler cosmeticStacks = Mockito.mock(IDynamicStackHandler.class);
        Mockito.when(stacks.getSlots()).thenReturn(functional.size());
        Mockito.when(cosmeticStacks.getSlots()).thenReturn(cosmetic.size());
        for (int index = 0; index < functional.size(); index++) {
            Mockito.when(stacks.getStackInSlot(index)).thenReturn(functional.get(index));
        }
        for (int index = 0; index < cosmetic.size(); index++) {
            Mockito.when(cosmeticStacks.getStackInSlot(index)).thenReturn(cosmetic.get(index));
        }
        ICurioStacksHandler handler = Mockito.mock(ICurioStacksHandler.class);
        Mockito.when(handler.getStacks()).thenReturn(stacks);
        Mockito.when(handler.getCosmeticStacks()).thenReturn(cosmeticStacks);
        return handler;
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
