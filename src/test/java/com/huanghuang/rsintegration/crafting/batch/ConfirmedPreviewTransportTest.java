package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftConfirmationTarget;
import com.huanghuang.rsintegration.crafting.service.CraftPlanCacheKeys;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacketCodec;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator.ExecutionState;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.common.capabilities.CapabilityProvider;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用生产编解码器完整往返预览与确认，覆盖普通 NBT 和服务端能力数据。 */
class ConfirmedPreviewTransportTest extends BootstrapTest {
    private static Item defaultChargeCharm;

    @BeforeAll
    static void initialize() {
        GenericCraftPacketTest.loadServerConfig();
        defaultChargeCharm = registerDefaultChargeCharm();
    }

    static Stream<Arguments> targetVariants() throws Exception {
        ItemStack emptyTag = new ItemStack(Items.BOOK);
        emptyTag.setTag(new CompoundTag());
        ItemStack rich = new ItemStack(Items.DIAMOND_SWORD);
        rich.setTag(TagParser.parseTag("{Damage:0,Unbreakable:1b,RepairCost:8,"
                + "itemModifier:\"celestial_forge:vicious\",display:{Name:'{\"text\":\"测试剑\"}'}}"));
        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
        book.setTag(TagParser.parseTag("{StoredEnchantments:[{id:\"minecraft:sharpness\",lvl:3s}]}"));
        ItemStack potion = new ItemStack(Items.POTION);
        potion.setTag(TagParser.parseTag("{Potion:\"minecraft:strong_healing\"}"));
        return Stream.of(Arguments.of(new ItemStack(Items.BOOK), false), Arguments.of(emptyTag, true),
                Arguments.of(rich, false), Arguments.of(book, true), Arguments.of(potion, false));
    }

    @ParameterizedTest
    @MethodSource("targetVariants")
    void unchangedTargetSurvivesPreviewAndConfirmationPackets(ItemStack target, boolean clicked) {
        try (Fixture fixture = new Fixture(target, clicked)) {
            var confirmation = fixture.roundTrip();
            assertEquals(target.getTag(), confirmation.targetOutput().getTag());
            fixture.assertAccepted(confirmation);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyTagCreatedByInflictorGemTooltipDoesNotInvalidateConfirmation(boolean clicked) {
        // 单测未注册模组物品；用普通物品复现宝石提示调用 getOrCreateTag 的行为。
        ItemStack target = new ItemStack(Items.DIAMOND);
        ResourceLocation recipe = new ResourceLocation("embers", "alchemy/inflictor_gem");
        try (Fixture fixture = new Fixture(target, clicked, recipe)) {
            var confirmation = fixture.roundTrip(displayed -> {
                assertNull(displayed.getTag());
                displayed.getOrCreateTag();
            });
            assertEquals(new CompoundTag(), confirmation.targetOutput().getTag());
            fixture.assertAccepted(confirmation);
            assertNull(target.getTag(), "客户端补出的空标签不能替换服务端目标");
        }
    }

    @Test
    void addingAnAttunementToAnUntaggedTargetStillRejectsConfirmation() {
        ItemStack target = new ItemStack(Items.DIAMOND);
        try (Fixture fixture = new Fixture(target, true)) {
            var confirmation = fixture.roundTrip(displayed ->
                    displayed.getOrCreateTag().putString("type", "inFire"));
            assertTrue(fixture.confirm(confirmation).rejected());
            assertNotNull(fixture.cache.peekForRequest(fixture.key, 10));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void inspectingAnUntaggedCharmCanInitializeItsDefaultChargeWithoutInvalidatingConfirmation(boolean clicked) {
        ItemStack target = new ItemStack(defaultChargeCharm);
        assertNull(target.getTag());
        ResourceLocation recipe = ResourceLocation.parse("ars_additions:apparatus/undying_charm");
        try (Fixture fixture = new Fixture(target, clicked, recipe)) {
            var uninspected = fixture.roundTrip();
            assertNull(uninspected.targetOutput().getTag());

            var changed = fixture.roundTrip(displayed ->
                    displayed.getOrCreateTag().putInt("charges", 2));
            assertTrue(fixture.confirm(changed).rejected());
            assertNotNull(fixture.cache.peekForRequest(fixture.key, 10));

            var inspected = fixture.roundTrip(displayed -> {
                assertNull(displayed.getTag());
                // 和 Curios 的提示事件一样，查询能力会触发 Forge 的延迟初始化。
                displayed.getCapability(ForgeCapabilities.ITEM_HANDLER);
                assertEquals(1, displayed.getTag().getInt("charges"));
            });
            assertEquals(1, inspected.targetOutput().getTag().getInt("charges"));
            fixture.assertAccepted(inspected);
            assertSame(target, CraftConfirmationTarget.executionTarget(fixture.plan));
            assertNull(target.getTag(), "确认不能改写服务端缓存的目标");
        }
    }

    private static Item registerDefaultChargeCharm() {
        var forgeItems = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        var items = (MappedRegistry<Item>) BuiltInRegistries.ITEM;
        boolean locked = forgeItems.isLocked();
        forgeItems.unfreeze();
        items.unfreeze();
        try {
            Item item = new Item(new Item.Properties().stacksTo(1)) {
                @Override
                public ICapabilityProvider initCapabilities(ItemStack stack, CompoundTag nbt) {
                    // 还原不死护符在首次初始化能力时补默认充能的行为。
                    CompoundTag tag = stack.getOrCreateTag();
                    if (!tag.contains("charges")) tag.putInt("charges", 1);
                    return null;
                }
            };
            forgeItems.register(ResourceLocation.parse("ars_additions:undying_charm"), item);
            return item;
        } finally {
            items.freeze();
            if (locked) forgeItems.freeze();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void serverOnlyCapabilitiesDoNotInvalidateTheDisplayedTarget(boolean clicked) throws Exception {
        ItemStack target = new ItemStack(Items.DIAMOND_SWORD);
        attachServerCapability(target);
        try (Fixture fixture = new Fixture(target, clicked)) {
            var confirmation = fixture.roundTrip();
            assertEquals(target.getTag(), confirmation.targetOutput().getTag());
            assertFalse(ItemStack.isSameItemSameTags(target, confirmation.targetOutput()),
                    "普通物品包不传服务端能力，完整物品比较会把正确确认误判为不一致");
            fixture.assertAccepted(confirmation);
        }
    }

    @Test
    void shareTagProjectionDoesNotInvalidateTheDisplayedTarget() {
        ItemStack target = spy(new ItemStack(Items.DIAMOND_SWORD));
        CompoundTag shared = target.getTag().copy();
        shared.putString("client_display", "shared projection");
        doReturn(shared).when(target).getShareTag();
        try (Fixture fixture = new Fixture(target, true)) {
            var confirmation = fixture.roundTrip();
            assertEquals(shared, confirmation.targetOutput().getTag());
            fixture.assertAccepted(confirmation);
        }
    }

    @Test
    void privateServerNbtStaysInTheExecutionTargetWhenItIsHiddenFromTheClient() {
        ItemStack target = spy(new ItemStack(Items.ENCHANTED_BOOK));
        target.getOrCreateTag().putInt("level", 3);
        target.getOrCreateTag().putString("server_private", "original value");
        CompoundTag shared = target.getTag().copy();
        shared.remove("server_private");
        doReturn(shared).when(target).getShareTag();
        try (Fixture fixture = new Fixture(target, true)) {
            var confirmation = fixture.roundTrip();
            assertFalse(confirmation.targetOutput().getTag().contains("server_private"));
            fixture.assertAccepted(confirmation);
            assertEquals("original value", CraftConfirmationTarget.executionTarget(fixture.plan)
                    .getTag().getString("server_private"));
        }
    }

    @Test
    void changingRealTargetNbtStillRejectsConfirmationWithoutConsumingPreview() {
        ItemStack target = new ItemStack(Items.ENCHANTED_BOOK);
        target.getOrCreateTag().putInt("level", 3);
        try (Fixture fixture = new Fixture(target, true)) {
            var confirmation = fixture.roundTrip();
            confirmation.targetOutput().getOrCreateTag().putInt("level", 4);
            assertTrue(fixture.confirm(confirmation).rejected());
            assertNotNull(fixture.cache.peekForRequest(fixture.key, 10));
        }
    }

    @Test
    void clientDisplayAndTreeRenderingDefaultNbtMutationDoesNotInvalidateConfirmation() {
        ItemStack target = new ItemStack(Items.DIAMOND_SWORD);
        target.setTag(null);
        ResourceLocation recipe = ResourceLocation.parse("constructionwand:diamond_wand");
        try (Fixture fixture = new Fixture(target, false, recipe)) {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new PlanResponsePacket(fixture.plan, 10).encode(buffer);
                var received = PlanResponsePacket.decode(buffer);
                PlanResponse displayed = received.plan();
                CompoundTag initialTag = displayed.targetResult().getTag() == null
                        ? null : displayed.targetResult().getTag().copy();
                // 模拟模组在客户端取名、树节点图标渲染或悬停提示时原地写入默认 NBT（如 {Damage:0, wand_options:{}}）。
                ItemStack nameCopy = displayed.displayTargetResult();
                nameCopy.getOrCreateTag().putInt("Damage", 0);
                nameCopy.getOrCreateTag().put("wand_options", new CompoundTag());
                PlanTreeModel tree = PlanTreeModel.from(displayed);
                tree.root.displayStack.getOrCreateTag().putInt("Damage", 0);
                tree.root.displayStack.getOrCreateTag().put("wand_options", new CompoundTag());

                assertEquals(initialTag, displayed.targetResult().getTag(), "展示副本写入默认 NBT 不得污染确认目标");
                var packet = new GenericCraftPacket(recipe, false, Map.of(), null, null, 1,
                        false, null, displayed.targetResult().copy(), 20, OutputDestination.RS_NETWORK)
                        .withConfirmedPreview(received.requestId());
                buffer.clear();
                packet.encode(buffer);
                var confirmation = GenericCraftPacketCodec.read(buffer);
                assertEquals(initialTag, confirmation.targetOutput().getTag());
                fixture.assertAccepted(confirmation);
            } finally {
                buffer.release();
            }
        }
    }

    static void attachServerCapability(ItemStack stack) throws Exception {
        ICapabilitySerializable<CompoundTag> provider = new ICapabilitySerializable<>() {
            @Override
            public <T> LazyOptional<T> getCapability(Capability<T> capability, Direction side) {
                return LazyOptional.empty();
            }

            @Override
            public CompoundTag serializeNBT() {
                CompoundTag tag = new CompoundTag();
                tag.putString("server_identity", "not included in the item packet");
                return tag;
            }

            @Override
            public void deserializeNBT(CompoundTag tag) {}
        };
        // 纯单测没有 Forge 附加能力事件，手动挂真实 dispatcher 来还原网络边界。
        var capabilities = CapabilityProvider.class.getDeclaredField("capabilities");
        capabilities.setAccessible(true);
        capabilities.set(stack, new CapabilityDispatcher(
                Map.of(new ResourceLocation("test", "server_only"), provider), List.of()));
        var initialized = CapabilityProvider.class.getDeclaredField("initialized");
        initialized.setAccessible(true);
        initialized.setBoolean(stack, true);
    }

    static final class Fixture implements AutoCloseable {
        final ServerPlayer player = mock(ServerPlayer.class);
        final PlanCache cache = CraftPlanningRuntime.planCache();
        final ResourceLocation recipe;
        final PlanCache.Key key;
        final PlanResponse plan;
        final PlanningSnapshot snapshot;

        Fixture(ItemStack target, boolean clicked) {
            this(target, clicked, new ResourceLocation("test", "target"));
        }

        Fixture(ItemStack target, boolean clicked, ResourceLocation recipe) {
            this(target, clicked, recipe, new ImmutableRecipeGraph(Map.of()), Map.of(), null, null);
        }

        Fixture(ItemStack target, boolean clicked, ResourceLocation recipe,
                ImmutableRecipeGraph graph, Map<StackKey, Long> available,
                PureRecipePlanner.Result purePlan, CraftPlanGraph resolvedGraph) {
            this.recipe = recipe;
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            ServerLevel level = mock(ServerLevel.class);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(player.serverLevel()).thenReturn(level);
            when(player.blockPosition()).thenReturn(BlockPos.ZERO);
            key = CraftPlanCacheKeys.key(player.getUUID(), recipe, Map.of(), 1,
                    clicked ? target : null, null);
            snapshot = new PlanningSnapshot(player.getUUID(), 1, key.recipeRevision(), recipe,
                    available, Map.of(), graph, "", "", false);
            plan = new PlanResponse(true, "target", target, List.of(), Map.of(), List.of(),
                    recipe.toString(), null, null, 0, 0, 0, List.of(), 1,
                    null, null, null, 0, false, false, false, null, Set.of(), Map.of(),
                    clicked ? target : null, null);
            cache.put(key, plan, snapshot, purePlan, resolvedGraph, System.nanoTime());
            cache.retainForRequest(player.getUUID(), 10, snapshot);
        }

        GenericCraftPacketCodec.WireData roundTrip() {
            return roundTrip(target -> {});
        }

        GenericCraftPacketCodec.WireData roundTrip(Consumer<ItemStack> clientInspection) {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new PlanResponsePacket(plan, 10).encode(buffer);
                var received = PlanResponsePacket.decode(buffer);
                var displayed = received.plan();
                ItemStack target = displayed.clickedOutput() == null
                        ? displayed.targetResult() : displayed.clickedOutput();
                clientInspection.accept(target);
                var packet = new GenericCraftPacket(recipe, false, Map.of(), null, null, 1,
                        false, null, target.copy(), 20, OutputDestination.RS_NETWORK)
                        .withConfirmedPreview(received.requestId());
                buffer.clear();
                packet.encode(buffer);
                return GenericCraftPacketCodec.read(buffer);
            } finally {
                buffer.release();
            }
        }

        CraftPlanningApplicationService.ExecutionPlanLookup confirm(GenericCraftPacketCodec.WireData confirmation) {
            return CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipe,
                    confirmation.forcedRecipes(), confirmation.repeatCount(), confirmation.targetOutput(),
                    null, null, null, null, confirmation.materialLocks(),
                    confirmation.confirmedPreviewRequestId());
        }

        void assertAccepted(GenericCraftPacketCodec.WireData confirmation) {
            try (var validator = mockStatic(PlanningStateValidator.class)) {
                validator.when(() -> PlanningStateValidator.executionState(player,
                        snapshot, plan.graph(), Level.OVERWORLD, BlockPos.ZERO, null)).thenReturn(ExecutionState.CURRENT);
                var result = confirm(confirmation);
                assertFalse(result.rejected(), "未经修改的预览往返网络包后必须能确认");
                assertSame(plan, result.entry().plan());
                validator.verify(() -> PlanningStateValidator.executionState(player,
                        snapshot, plan.graph(), Level.OVERWORLD, BlockPos.ZERO, null));
            }
        }

        @Override
        public void close() {
            cache.removePlayer(player.getUUID());
        }
    }
}
