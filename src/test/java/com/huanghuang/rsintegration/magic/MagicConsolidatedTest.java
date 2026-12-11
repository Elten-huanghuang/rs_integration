package com.huanghuang.rsintegration.magic;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceDiskStore;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackendHealth;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackends;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.magic.route.Channel;
import com.huanghuang.rsintegration.magic.route.MagicResourceRouter;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import mythicbotany.infuser.InfuserRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class MagicConsolidatedTest {
    @Nested
    class BotaniaManaItemBridgeTest extends BootstrapTest {

        private static final String MANA_ITEM_IMPL = "vazkii.botania.common.item.ManaTabletItem$ManaItemImpl";
        private static final int TABLET_CAPACITY = 500_000;

        @Test
        void tabletImplementationExposesTheManaItemContract() throws Exception {
            Class<?> contract = Class.forName("vazkii.botania.api.mana.ManaItem");
            Class<?> implementation = Class.forName(MANA_ITEM_IMPL);
            assertTrue(contract.isAssignableFrom(implementation),
                    "石板的能力实体应当实现 ManaItem");

            ItemStack tablet = new ItemStack(Items.STONE);
            Object capability = implementation.getConstructor(ItemStack.class).newInstance(tablet);

            // 这些名字必须和 MagicGridItemTransfer 里查的一致，否则真机上会读不到。
            Method getMana = contract.getMethod("getMana");
            Method getMaxMana = contract.getMethod("getMaxMana");
            Method addMana = contract.getMethod("addMana", int.class);

            assertEquals(0, (Integer) getMana.invoke(capability));
            assertEquals(TABLET_CAPACITY, (Integer) getMaxMana.invoke(capability));

            addMana.invoke(capability, 1_234);
            assertEquals(1_234, (Integer) getMana.invoke(capability));
            // 石板把魔力存在物品 NBT 上，所以同一个物品堆再读一次结果一致。
            assertEquals(1_234, (Integer) getMana.invoke(capability));
        }

        @Test
        void negativeDeltaDrainsTheTabletAndNeverIncreasesIt() throws Exception {
            Class<?> contract = Class.forName("vazkii.botania.api.mana.ManaItem");
            ItemStack tablet = new ItemStack(Items.STONE);
            Object capability = Class.forName(MANA_ITEM_IMPL)
                    .getConstructor(ItemStack.class).newInstance(tablet);
            Method getMana = contract.getMethod("getMana");
            Method addMana = contract.getMethod("addMana", int.class);

            addMana.invoke(capability, 5_000);
            // MagicGridItemTransfer 充入时传的就是负数，这里确认它走的是扣减分支。
            addMana.invoke(capability, -2_000);
            assertEquals(3_000, (Integer) getMana.invoke(capability));

            // 扣超额也不能变成负的余额。
            addMana.invoke(capability, -10_000);
            assertTrue((Integer) getMana.invoke(capability) >= 0, "扣减超额后余额不应为负");
        }

        @Test
        void tabletCapacityScalesWithStackCount() throws Exception {
            Class<?> contract = Class.forName("vazkii.botania.api.mana.ManaItem");
            ItemStack tablets = new ItemStack(Items.STONE, 2);
            Object capability = Class.forName(MANA_ITEM_IMPL)
                    .getConstructor(ItemStack.class).newInstance(tablets);
            Method getMaxMana = contract.getMethod("getMaxMana");
            assertNotNull(getMaxMana);
            assertEquals(TABLET_CAPACITY * 2, (Integer) getMaxMana.invoke(capability),
                    "容量按堆叠数量放大，所以统一盘按单堆记账时要注意这一点");
        }
    }

    @Nested
    class MagicMachineResourceRecoveryTest extends BootstrapTest {
        @Test
        void extractsManaThroughNativeReceiverApi() {
            ResourceLocation dimensionId = new ResourceLocation("minecraft", "overworld");
            MinecraftServer server = mock(MinecraftServer.class);
            ServerLevel level = mock(ServerLevel.class);
            RegistryAccess registries = mock(RegistryAccess.class);
            when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId))).thenReturn(level);
            when(level.getServer()).thenReturn(server);
            when(level.registryAccess()).thenReturn(registries);
            when(level.isLoaded(BlockPos.ZERO)).thenReturn(true);

            FakeManaMachine machine = new FakeManaMachine(100);
            machine.setLevel(level);
            when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(machine);

            MagicMachineResourceRecovery.Result result = MagicMachineResourceRecovery.recover(
                    server, MagicResourceKind.MANA, dimensionId, BlockPos.ZERO, 40);

            assertSame(MagicMachineResourceRecovery.Status.EXTRACTED, result.status());
            assertEquals(40, result.amount());
            assertEquals(60, machine.getCurrentMana());
        }

        @Test
        void extractsSourceThroughNativeSourceTileApi() {
            ResourceLocation dimensionId = new ResourceLocation("minecraft", "overworld");
            MinecraftServer server = mock(MinecraftServer.class);
            ServerLevel level = mock(ServerLevel.class);
            when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId))).thenReturn(level);
            when(level.isLoaded(BlockPos.ZERO)).thenReturn(true);

            FakeSourceMachine machine = new FakeSourceMachine(80);
            machine.setLevel(level);
            when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(machine);

            MagicMachineResourceRecovery.Result result = MagicMachineResourceRecovery.recover(
                    server, MagicResourceKind.SOURCE, dimensionId, BlockPos.ZERO, 30);

            assertSame(MagicMachineResourceRecovery.Status.EXTRACTED, result.status());
            assertEquals(30, result.amount());
            assertEquals(50, machine.getSource());
        }

        private static final class FakeManaMachine extends BlockEntity {
            private int mana;

            private FakeManaMachine(int mana) {
                super(mock(BlockEntityType.class), BlockPos.ZERO, Blocks.AIR.defaultBlockState());
                this.mana = mana;
            }

            public int getCurrentMana() {
                return mana;
            }

            public void receiveMana(int amount) {
                mana = Math.max(0, mana + amount);
            }
        }

        private static final class FakeSourceMachine extends BlockEntity {
            private int source;

            private FakeSourceMachine(int source) {
                super(mock(BlockEntityType.class), BlockPos.ZERO, Blocks.AIR.defaultBlockState());
                this.source = source;
            }

            public int getSource() {
                return source;
            }

            public int removeSource(int amount) {
                int removed = Math.min(source, Math.max(0, amount));
                source -= removed;
                return source;
            }
        }
    }

    @Nested
    class MagicResourceCostPlanningTest extends BootstrapTest {
        @Test
        void costMergeAddsWithinRangeAndKeepsEnumOrder() {
            List<MagicResourceCost> merged = MagicResourceCost.merge(List.of(
                    new MagicResourceCost(MagicResourceKind.SOURCE, 40),
                    new MagicResourceCost(MagicResourceKind.MANA, 10),
                    new MagicResourceCost(MagicResourceKind.SOURCE, 2)));

            assertEquals(List.of(
                    new MagicResourceCost(MagicResourceKind.MANA, 10),
                    new MagicResourceCost(MagicResourceKind.SOURCE, 42)), merged);
        }

        @Test
        void costMergeSupportsTotalsAboveInt() {
            List<MagicResourceCost> merged = MagicResourceCost.merge(List.of(
                    new MagicResourceCost(MagicResourceKind.MANA, 1_500_000_000),
                    new MagicResourceCost(MagicResourceKind.MANA, 800_000_000)));
            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 2_300_000_000L)),
                    merged);
        }

        @Test
        void purePlannerAggregatesCostsAboveIntRange() {
            ResourceLocation recipeId = new ResourceLocation("test", "large_mana_recipe");
            ResourceLocation itemId = new ResourceLocation("minecraft", "stone");
            ImmutableRecipeGraph.MaterialRef output =
                    new ImmutableRecipeGraph.MaterialRef(itemId, "");
            ImmutableRecipeGraph.RecipeNode node = new ImmutableRecipeGraph.RecipeNode(
                    recipeId, output, 1, List.of(), "test", recipeId,
                    List.of(new MagicResourceCost(MagicResourceKind.MANA, 1_000_000_000)));
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(output, List.of(node)));

            PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                    graph, Map.of(),
                    List.of(new ImmutableRecipeGraph.IngredientRef(List.of(output), 3)), 8);
            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 3_000_000_000L)),
                    result.magicCosts());
        }

        @Test
        void manaIsTrackedAndSourceRemainsOutsideRsiRecursiveCosts() {
            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 321)),
                    MagicResourceCostCatalog.costsFor(new InfuserRecipe(321)));
            assertTrue(MagicResourceKind.MANA.supportsRsiRecursiveCrafting());
            assertFalse(MagicResourceKind.SOURCE.supportsRsiRecursiveCrafting());
            assertTrue(MagicResourceKind.SOUL.supportsRsiRecursiveCrafting());
        }
    }

    @Nested
    class MagicResourceDiskStoreTest extends BootstrapTest {
        @Test
        void readsLegacyIntRecordWithoutLosingOrder() throws Exception {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                for (MagicResourceKind kind : MagicResourceKind.values()) {
                    output.writeInt(100 + kind.ordinal());
                }
            }

            long[] amounts = MagicResourceDiskStore.read(
                    new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));

            assertArrayEquals(new long[]{100, 101, 102}, amounts);
        }

        @Test
        void writesAndReadsLongRecord() throws Exception {
            long[] original = {Integer.MAX_VALUE + 1L, 17L, Long.MAX_VALUE};
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                MagicResourceDiskStore.write(output, original);
            }

            long[] copy = MagicResourceDiskStore.read(
                    new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));

            assertArrayEquals(original, copy);
        }

        @Test
        void readsLegacyStandaloneSoulRecord() throws Exception {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(321);
            }

            int amount = MagicResourceDiskStore.readLegacySouls(
                    new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));

            assertEquals(321, amount);
        }
    }

    @Nested
    class MagicResourceTaskLedgerTest extends BootstrapTest {
        @Test
        void pendingInjectionSurvivesSaveAndReload() {
            MagicResourceTaskLedger ledger = new MagicResourceTaskLedger();
            UUID taskId = UUID.randomUUID();
            ledger.recordTask(taskId, List.of(
                    new MagicResourceCost(MagicResourceKind.SOURCE, 120)));
            ledger.recordInjection(taskId, MagicResourceKind.SOURCE,
                    new ResourceLocation("minecraft", "overworld"), new BlockPos(4, 65, 9), 80);

            CompoundTag saved = ledger.save(new CompoundTag());
            assertEquals(1, saved.getList("tasks", Tag.TAG_COMPOUND).size());
            assertEquals(1, saved.getList("injections", Tag.TAG_COMPOUND).size());

            MagicResourceTaskLedger loaded = new MagicResourceTaskLedger(saved);
            CompoundTag reloaded = loaded.save(new CompoundTag());
            assertEquals(1, reloaded.getList("tasks", Tag.TAG_COMPOUND).size());
            CompoundTag injection = reloaded.getList("injections", Tag.TAG_COMPOUND)
                    .getCompound(0);
            assertEquals(taskId, injection.getUUID("task"));
            assertEquals("SOURCE", injection.getString("kind"));
            assertEquals(80, injection.getLong("amount"));
            assertEquals("ACTIVE", injection.getString("state"));
        }

        @Test
        void closingTaskClearsItsReservationSummary() {
            MagicResourceTaskLedger ledger = new MagicResourceTaskLedger();
            UUID taskId = UUID.randomUUID();
            ledger.recordTask(taskId, List.of(new MagicResourceCost(MagicResourceKind.MANA, 50)));
            ledger.taskClosed(taskId);

            CompoundTag saved = ledger.save(new CompoundTag());
            assertFalse(saved.getList("tasks", Tag.TAG_COMPOUND).stream().findAny().isPresent());
        }

        @Test
        void readsLegacyIntAmountRecords() {
            CompoundTag saved = new CompoundTag();
            CompoundTag task = new CompoundTag();
            task.putUUID("id", UUID.randomUUID());
            CompoundTag resources = new CompoundTag();
            resources.putInt(MagicResourceKind.MANA.id(), Integer.MAX_VALUE);
            task.put("resources", resources);
            ListTag tasks = new ListTag();
            tasks.add(task);
            saved.put("tasks", tasks);

            MagicResourceTaskLedger loaded = new MagicResourceTaskLedger(saved);
            CompoundTag copy = loaded.save(new CompoundTag());
            CompoundTag amount = copy.getList("tasks", Tag.TAG_COMPOUND)
                    .getCompound(0).getCompound("resources");
            assertEquals(Integer.MAX_VALUE, amount.getLong(MagicResourceKind.MANA.id()));
        }

        @Test
        void injectionAmountsAboveIntRoundTripWithoutNarrowing() {
            MagicResourceTaskLedger ledger = new MagicResourceTaskLedger();
            UUID taskId = UUID.randomUUID();
            long amount = Integer.MAX_VALUE + 321L;
            ledger.recordInjection(taskId, MagicResourceKind.SOUL,
                    new ResourceLocation("minecraft", "overworld"), BlockPos.ZERO, amount);

            CompoundTag saved = ledger.save(new CompoundTag());
            CompoundTag injection = saved.getList("injections", Tag.TAG_COMPOUND).getCompound(0);

            assertEquals(amount, injection.getLong("amount"));
        }
    }

    @Nested
    class MagicStorageBackendsTest extends BootstrapTest {
        @Test
        void builtInsDeclareTheExpectedKindCoverage() {
            MagicResourceRouter router = new MagicResourceRouter();
            MagicStorageBackends.registerBuiltIns(router);

            assertEquals(1, router.candidates(MagicResourceKind.MANA).size());
            assertEquals(1, router.candidates(MagicResourceKind.SOURCE).size());
            assertEquals(2, router.candidates(MagicResourceKind.SOUL).size());
        }

        @Test
        void diskBackendServesEveryKindOverTheMountedDisksChannel() {
            MagicResourceRouter router = new MagicResourceRouter();
            MagicStorageBackends.registerBuiltIns(router);

            for (MagicResourceKind kind : MagicResourceKind.values()) {
                assertEquals(Channel.DISK_MOUNTED,
                        router.candidates(kind).get(0).channel(kind));
            }
            assertEquals(Channel.BACKEND_LOCAL,
                    router.candidates(MagicResourceKind.SOUL).get(1).channel(MagicResourceKind.SOUL));
        }

        @Test
        void networkBackendRefusesKindsItDoesNotDeclare() {
            MagicResourceRouter router = new MagicResourceRouter();
            MagicStorageBackends.registerBuiltIns(router);

            var bd = router.candidates(MagicResourceKind.SOUL).stream()
                    .filter(d -> d.id().toString().equals("beyonddimensions:network"))
                    .findFirst()
                    .orElseThrow();
            assertEquals(Channel.NONE, bd.channel(MagicResourceKind.MANA));
            assertEquals(Channel.NONE, bd.channel(MagicResourceKind.SOURCE));
            assertTrue(MagicStorageBackendHealth.hasUsableChannel(router, MagicResourceKind.SOUL));
        }

        @Test
        void registeringTwiceKeepsTheTableStable() {
            MagicResourceRouter router = new MagicResourceRouter();
            MagicStorageBackends.registerBuiltIns(router);
            MagicStorageBackends.registerBuiltIns(router);

            assertEquals(2, router.descriptors().size());
        }
    }

}
