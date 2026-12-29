package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.storage.rs.PatternTestCleanup;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePagePacket;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;

import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.blockentity.SecurityManagerBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import com.refinedmods.refinedstorage.item.SecurityCardItem;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 真实服务端预览／确认、实际原生子任务和普通工作台后继；仅专用隔离 GameTest 世界。 */
@GameTestHolder("rs_integration_pattern_stage3")
@PrefixGameTestTemplate(false)
public final class NativePatternDelegationGameTest {
    private static final long PREVIEW_ID = 1;
    private static final long CONFIRM_ID = 2;
    private static final ResourceLocation RESPONSE_CHANNEL = ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "main");
    private static final PlanningPreferences NETWORK_ONLY = new PlanningPreferences(Map.of(),
            Map.of(), Set.of(), new MaterialSourceSelection(false, true, false));
    private static final PlanningPreferences ALL_SELECTED = new PlanningPreferences(Map.of(),
            Map.of(), Set.of(), MaterialSourceSelection.ALL);

    private enum RecipeCase { SANDSTONE_ROOT, PLANKS_ROOT, STAIRS_ROOT, STAIRS, LEVER }
    private record Supply(int networkNative, int carriedNative, int networkOrdinary, int carriedOrdinary) {}

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void rootPreviewConfirmsOneFreshNativeOrderDespiteExistingStock(GameTestHelper test) {
        run(test, RecipeCase.SANDSTONE_ROOT, NETWORK_ONLY, new Supply(4, 0, 0, 0));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void ownedNativeLeafSuppliesRealOrdinaryWorkbenchWithoutDuplicateDelivery(GameTestHelper test) {
        run(test, RecipeCase.LEVER, NETWORK_ONLY, new Supply(1, 0, 8, 0));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void nativePlanksCanExecuteWithAllSourcesSelectedButPersonalLogsUntouched(GameTestHelper test) {
        run(test, RecipeCase.PLANKS_ROOT, ALL_SELECTED, new Supply(1, 3, 0, 0));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void ordinaryParentWithActualNetworkSupplyCanConfirmDespitePersonalSupply(GameTestHelper test) {
        run(test, RecipeCase.LEVER, ALL_SELECTED, new Supply(1, 3, 8, 8));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void personalStockCannotSupplyMissingNativeNetworkInputs(GameTestHelper test) {
        reject(test, RecipeCase.PLANKS_ROOT, new Supply(0, 3, 0, 0), false);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void actualPersonalOrdinaryInputNeedsExplicitSeparateCustodyProof(GameTestHelper test) {
        reject(test, RecipeCase.LEVER, new Supply(1, 3, 0, 8), true);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void unrelatedHistoricalSettingsDoNotBlockNativePlanksForOakStairs(GameTestHelper test) {
        run(test, RecipeCase.STAIRS, unrelatedHistory(test), new Supply(3, 0, 0, 0));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void explicitRootNoRecipeChoiceCannotSilentlyDelegateNativeRoot(GameTestHelper test) {
        var preferences = new PlanningPreferences(Map.of("minecraft:oak_planks", RecipeChoice.NoRecipe.INSTANCE),
                Map.of(), Set.of(), MaterialSourceSelection.ALL);
        assertNoRecipeBlocksNative(test, RecipeCase.PLANKS_ROOT, preferences, new Supply(1, 3, 0, 0));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void explicitOrdinaryRootNoRecipeCannotBeBypassedByCertifiableNativeChild(GameTestHelper test) {
        var preferences = new PlanningPreferences(Map.of("minecraft:lever", RecipeChoice.NoRecipe.INSTANCE),
                Map.of(), Set.of(), MaterialSourceSelection.ALL);
        // 与普通父图可执行正例完全相同的真实原网供料和原生木棍子树，只改变根禁止制作的偏好。
        assertNoRecipeBlocksNative(test, RecipeCase.LEVER, preferences, new Supply(1, 3, 8, 8));
    }

    private static void assertNoRecipeBlocksNative(GameTestHelper test, RecipeCase recipe,
                                                PlanningPreferences preferences, Supply supply) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, recipe, preferences, supply);
        test.startSequence().thenIdle(80).thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(fixture::awaitNoRecipeResponse)
                .thenExecute(fixture::assertNoRecipeResponse)
                .thenExecute(fixture::confirmTwice)
                .thenExecuteFor(80, fixture::observeActualOwnership)
                .thenExecute(() -> {
                    fixture.assertNoRecipeCannotConfirm();
                    fixture.assertNeverDispatched();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void actualRelatedIngredientChoiceCannotBeIgnoredInsideDelegatedSubtree(GameTestHelper test) {
        var id = ResourceLocation.fromNamespaceAndPath("minecraft", "stick");
        var recipe = test.getLevel().getRecipeManager().byKey(id).orElseThrow();
        var ingredient = recipe.getIngredients().stream().filter(candidate -> !candidate.isEmpty()).findFirst().orElseThrow();
        test.assertTrue(ingredient.test(new ItemStack(Items.BIRCH_PLANKS)), "锁必须对应真实木棍配方的合法材料");
        var preferences = new PlanningPreferences(Map.of(),
                Map.of(MaterialLocks.key(id, ingredient), new ItemStack(Items.BIRCH_PLANKS)),
                Set.of(), MaterialSourceSelection.ALL);
        assertRelatedPreferenceBlocksNative(test, RecipeCase.LEVER, preferences, new Supply(1, 3, 8, 8));
    }

    private static void assertRelatedPreferenceBlocksNative(GameTestHelper test, RecipeCase recipe,
                                                            PlanningPreferences preferences, Supply supply) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, recipe, preferences, supply);
        test.startSequence().thenIdle(80).thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(() -> test.assertTrue(CraftPlanningRuntime.publishedPlan(fixture.player.getUUID(),
                        PREVIEW_ID) != null, "等待真实计划"))
                .thenExecuteFor(60, fixture::observeActualOwnership)
                .thenExecute(() -> {
                    var published = CraftPlanningRuntime.publishedPlan(fixture.player.getUUID(), PREVIEW_ID);
                    test.assertTrue(CraftPlanningRuntime.planCache().peekCertifiedPattern(fixture.player.getUUID(),
                                    PREVIEW_ID, System.nanoTime()) == null
                                    && published.plan().diagnostics().stream().noneMatch(row -> row.arguments().size() >= 2
                                    && row.arguments().get(1).equals("native_group_certified")),
                            "明确且相关的根/材料选择不能被原生证书隐式覆盖");
                    // 明确选择后的普通规划保持既有语义；本例不发普通确认，验证不能获得原生委托证书。
                    fixture.assertNeverDispatched();
                }).thenSucceed();
    }

    private static PlanningPreferences unrelatedHistory(GameTestHelper test) {
        var choices = new LinkedHashMap<String, RecipeChoice>();
        var locks = new LinkedHashMap<String, ItemStack>();
        var unrelated = Set.of(Items.OAK_PLANKS, Items.OAK_LOG, Items.OAK_WOOD, Items.STRIPPED_OAK_LOG,
                Items.STRIPPED_OAK_WOOD, Items.OAK_STAIRS);
        ResourceLocation excluded = null;
        var recipes = test.getLevel().getRecipeManager().getRecipes().stream()
                .filter(recipe -> recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class)
                .filter(recipe -> recipe.getId().getNamespace().equals("minecraft"))
                .sorted(Comparator.comparing(Recipe::getId)).toList();
        for (var recipe : recipes) {
            ItemStack output = recipe.getResultItem(test.getLevel().registryAccess());
            if (output.isEmpty() || unrelated.contains(output.getItem())
                    || recipe.getIngredients().stream().flatMap(i -> Arrays.stream(i.getItems()))
                    .anyMatch(stack -> unrelated.contains(stack.getItem()))) continue;
            var key = PlanningPreferences.preferenceKey(output);
            if (key == null || choices.containsKey(key.toString())) continue;
            if (choices.size() < 26) {
                choices.put(key.toString(), new RecipeChoice.Normal(recipe.getId()));
                if (locks.size() < 3) recipe.getIngredients().stream().filter(i -> !i.isEmpty() && i.getItems().length > 0)
                        .findFirst().ifPresent(i -> locks.put(MaterialLocks.key(recipe.getId(), i), i.getItems()[0].copyWithCount(1)));
            } else {
                excluded = recipe.getId();
                break;
            }
        }
        test.assertTrue(choices.size() == 26 && locks.size() == 3 && excluded != null,
                "历史偏好必须源自真实且与橡木阶梯/木板无关的配方");
        return new PlanningPreferences(choices, locks, Set.of(excluded), NETWORK_ONLY.materialSources());
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void sixPlanksOnlyInRealUnifiedDiskProduceFourStairs(GameTestHelper test) {
        unifiedRun(test, 6L, 3);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void unifiedDiskAboveNativeIntegerLimitUsesExactRealQuantityAndCorrectProjection(GameTestHelper test) {
        unifiedRun(test, (long) Integer.MAX_VALUE + 100L, 0);
    }

    private static void unifiedRun(GameTestHelper test, long plain, int legacyEmpty) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, RecipeCase.STAIRS_ROOT, ALL_SELECTED, new Supply(0, 2, 0, 0), true);
        fixture.nativeSeed = plain;
        fixture.legacyEmpty = legacyEmpty;
        executeCertified(test, fixture);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void oldEmptyTagInUnifiedDiskCannotPayMissingPlainPlank(GameTestHelper test) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, RecipeCase.STAIRS_ROOT, ALL_SELECTED, new Supply(0, 2, 0, 0), true);
        fixture.nativeSeed = 5;
        fixture.legacyEmpty = 3;
        test.startSequence().thenIdle(80).thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(() -> {
                    var entry = CraftPlanningRuntime.publishedPlan(fixture.player.getUUID(), PREVIEW_ID);
                    test.assertTrue(entry != null && !entry.plan().canConfirmExecution(), "精确无标签木板实际缺一时必须只读");
                    boolean shortage = entry.plan().diagnostics().stream().map(row -> row.arguments())
                            .anyMatch(args -> args.size() == 7 && args.get(1).equals("native_conflict")
                                    && args.get(4).equals("minecraft:oak_planks") && args.get(6).equals("1"));
                    test.assertTrue(shortage, "旧空标签的3块不能补造无标签木板：" + entry.plan().diagnostics());
                    fixture.assertNeverDispatched();
                })
                .thenExecute(fixture::confirmTwice)
                .thenExecuteFor(80, fixture::observeActualOwnership)
                .thenExecute(fixture::assertNeverDispatched)
                .thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void replacingUnifiedDiskCannotBorrowFromItsOldPhysicalLease(GameTestHelper test) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, RecipeCase.STAIRS_ROOT, ALL_SELECTED, new Supply(6, 2, 0, 0), true);
        final UnifiedDiskCore[] old = {null};
        test.startSequence().thenIdle(80).thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(fixture::assertPreview)
                .thenExecute(() -> {
                    old[0] = fixture.unifiedCore();
                    ItemStack removed = fixture.drive.getNode().getDisks().extractItem(0, 1, false);
                    test.assertTrue(removed.getItem() instanceof UnifiedDiskItem, "必须实际拔下归墟盘");
                    var ordinary = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
                    ItemStack newDisk = new ItemStack(ordinary);
                    ordinary.inventoryTick(newDisk, test.getLevel(), fixture.player, 0, false);
                    test.assertTrue(fixture.drive.getNode().getDisks().insertItem(0, newDisk, false).isEmpty(),
                            "真实替换标准盘未装入");
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.count(Items.OAK_PLANKS) == 0
                                && fixture.drive.getNode().getItemDisks()[0] instanceof PatternItemWrapperAccessor accessor
                                && !(accessor.rsi$getPatternParent() instanceof UnifiedBoundDisk<?>),
                        "须观察当前新盘及已更新库存"))
                .thenExecute(fixture::confirmTwice)
                .thenExecuteFor(80, fixture::observeActualOwnership)
                .thenExecute(() -> {
                    test.assertTrue(fixture.count(Items.OAK_PLANKS) == 0 && fixture.count(Items.OAK_STAIRS) == 0
                                    && old[0].items.amount(FrozenKey.item(new ItemStack(Items.OAK_PLANKS))) == 6
                                    && fixture.nativeIds.isEmpty() && fixture.parentIds.isEmpty(),
                            "旧租约失效后不得用旧盘材料或个人材料派单");
                    fixture.assertPersonalStock();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void allSelectedDoesNotSurviveActualNativePermissionRevocation(GameTestHelper test) {
        revokeNativePermission(test, false);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void verifiedUnifiedDiskCannotBypassActualNativePermissionRevocation(GameTestHelper test) {
        revokeNativePermission(test, true);
    }

    private static void revokeNativePermission(GameTestHelper test, boolean unified) {
        PatternTestCleanup.enable(test);
        var fixture = unified ? new Fixture(test, RecipeCase.STAIRS_ROOT, ALL_SELECTED, new Supply(6, 2, 0, 0), true)
                : new Fixture(test, RecipeCase.PLANKS_ROOT, ALL_SELECTED, new Supply(1, 3, 0, 0));
        var securityPos = new BlockPos(2, 1, 2);
        test.setBlock(securityPos, RSBlocks.SECURITY_MANAGER.get(DyeColor.WHITE).get());
        var security = (SecurityManagerBlockEntity) test.getBlockEntity(securityPos);
        test.startSequence().thenIdle(80).thenWaitUntil(() -> {
                    fixture.assertReady();
                    test.assertTrue(security.getNode().getNetwork() == fixture.network()
                            && security.getNode().isActive(), "真实安全管理器须在线");
                })
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(fixture::assertPreview)
                .thenExecute(() -> {
                    ItemStack card = new ItemStack(RSItems.SECURITY_CARD.get());
                    for (Permission permission : Permission.values()) {
                        SecurityCardItem.setPermission(card, permission, permission != Permission.AUTOCRAFTING);
                    }
                    test.assertTrue(security.getNode().getCardsItems().insertItem(0, card, false).isEmpty(),
                            "真实安全卡未装入");
                    fixture.network().getSecurityManager().invalidate();
                    test.assertTrue(!fixture.network().getSecurityManager().hasPermission(Permission.AUTOCRAFTING, fixture.player)
                                    && fixture.network().getSecurityManager().hasPermission(Permission.EXTRACT, fixture.player),
                            "须真实撤销原生派单权限，而非物料自然耗尽");
                    fixture.confirmTwice();
                })
                .thenExecuteFor(80, fixture::observeActualOwnership)
                .thenExecute(fixture::assertNeverDispatched)
                .thenSucceed();
    }

    private static void reject(GameTestHelper test, RecipeCase recipe, Supply supply, boolean ordinary) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, recipe, ALL_SELECTED, supply);
        test.startSequence().thenIdle(80).thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(() -> fixture.assertReadOnly(ordinary))
                .thenExecute(fixture::confirmTwice)
                .thenExecuteFor(80, fixture::observeActualOwnership)
                .thenExecute(fixture::assertNeverDispatched)
                .thenSucceed();
    }

    private static void run(GameTestHelper test, RecipeCase recipe, PlanningPreferences preferences, Supply supply) {
        PatternTestCleanup.enable(test);
        var fixture = new Fixture(test, recipe, preferences, supply);
        executeCertified(test, fixture);
    }

    private static void executeCertified(GameTestHelper test, Fixture fixture) {
        test.startSequence()
                .thenIdle(80)
                .thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(fixture::assertPreview)
                .thenExecute(fixture::confirmTwice)
                .thenWaitUntil(fixture::assertDelivered)
                .thenExecute(fixture::replayConfirm)
                .thenIdle(20)
                .thenExecute(() -> {
                    fixture.assertDelivered();
                    fixture.assertActualOwnershipObserved();

                })
                .thenSucceed();
    }

    private static final class Fixture {
        private final GameTestHelper test;
        private final boolean root;
        private final RecipeCase recipe;
        private final PlanningPreferences preferences;
        private final Supply supply;
        private final boolean unified;
        private long nativeSeed;
        private int legacyEmpty;
        private final int initialOutput;
        private final ControllerBlockEntity controller;
        private final DiskDriveBlockEntity drive;
        private final CrafterBlockEntity crafter;
        private final FurnaceBlockEntity unusedBinding;
        private final FakePlayer player;
        private final EmbeddedChannel channel;
        private final ItemStack terminal;
        private final BlockPos bindingPos;
        private final ResourceLocation dim;
        private final ResourceLocation recipeId;
        private final Item output;
        private final Item nativeTarget;
        private final Item nativeExternal;
        private final int nativeExternalUnits;
        private final int outputUnits;
        private final int repeats;
        private final int nativeAmount;
        private final int finalAmount;
        private final Set<UUID> nativeIds = new HashSet<>();
        private final Set<UUID> parentIds = new HashSet<>();
        private StorageReference storage;
        private PlanResponse noRecipeResponse;

        Fixture(GameTestHelper test, RecipeCase recipe, PlanningPreferences preferences, Supply supply) {
            this(test, recipe, preferences, supply, false);
        }

        Fixture(GameTestHelper test, RecipeCase recipe, PlanningPreferences preferences, Supply supply, boolean unified) {
            this.test = test;
            this.recipe = recipe;
            this.preferences = preferences;
            this.supply = supply;
            this.unified = unified;
            this.nativeSeed = supply.networkNative();
            this.root = recipe == RecipeCase.SANDSTONE_ROOT || recipe == RecipeCase.PLANKS_ROOT
                    || recipe == RecipeCase.STAIRS_ROOT;
            this.recipeId = ResourceLocation.fromNamespaceAndPath("minecraft", switch (recipe) {
                case SANDSTONE_ROOT -> "sandstone";
                case PLANKS_ROOT -> "oak_planks";
                case STAIRS_ROOT, STAIRS -> "oak_stairs";
                case LEVER -> "lever";
            });
            this.output = switch (recipe) {
                case SANDSTONE_ROOT -> Items.SANDSTONE;
                case PLANKS_ROOT -> Items.OAK_PLANKS;
                case STAIRS_ROOT, STAIRS -> Items.OAK_STAIRS;
                case LEVER -> Items.LEVER;
            };
            this.nativeTarget = root ? output : recipe == RecipeCase.STAIRS ? Items.OAK_PLANKS : Items.STICK;
            this.nativeExternal = recipe == RecipeCase.SANDSTONE_ROOT ? Items.SAND
                    : recipe == RecipeCase.STAIRS_ROOT ? Items.OAK_PLANKS : Items.OAK_LOG;
            this.nativeAmount = switch (recipe) {
                case SANDSTONE_ROOT -> 1;
                case PLANKS_ROOT, STAIRS_ROOT -> 4;
                case STAIRS -> 12;
                case LEVER -> 8;
            };
            this.nativeExternalUnits = switch (recipe) {
                case SANDSTONE_ROOT -> 4;
                case STAIRS -> 3;
                case STAIRS_ROOT -> 6;
                case PLANKS_ROOT, LEVER -> 1;
            };
            this.outputUnits = recipe == RecipeCase.PLANKS_ROOT || recipe == RecipeCase.STAIRS || recipe == RecipeCase.STAIRS_ROOT ? 4 : 1;
            this.repeats = root ? 1 : recipe == RecipeCase.STAIRS ? 2 : 8;
            this.initialOutput = recipe == RecipeCase.SANDSTONE_ROOT ? 1 : 0;
            this.finalAmount = initialOutput + outputUnits * repeats;
            BlockPos controllerPos = new BlockPos(1, 1, 1);
            BlockPos drivePos = new BlockPos(2, 1, 1);
            BlockPos crafterPos = new BlockPos(3, 1, 1);
            BlockPos anchor = new BlockPos(1, 1, 2);
            test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
            test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
            test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
            // 复用既有绑定入口，普通工作台合成不应动用这台未装燃料的炉。
            test.setBlock(anchor, Blocks.FURNACE);
            this.controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
            this.drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
            this.crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
            this.unusedBinding = (FurnaceBlockEntity) test.getBlockEntity(anchor);
            this.player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(),
                    root ? "RSIRootPattern" : "RSIChildPattern"));
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            this.channel = new EmbeddedChannel(connection);
            PatternTestCleanup.trackPlayer(test, player, channel);
            connection.setProtocol(ConnectionProtocol.PLAY);
            player.server.getPlayerList().placeNewPlayer(connection, player);
            bindingPos = test.absolutePos(anchor);
            player.moveTo(bindingPos.getX(), bindingPos.getY(), bindingPos.getZ(), 0, 0);
            dim = test.getLevel().dimension().location();
            BlockPos controllerLocation = test.absolutePos(controllerPos);
            terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
            var tag = terminal.getOrCreateTag();
            tag.putString("Dimension", dim.toString());
            tag.putInt("NodeX", controllerLocation.getX());
            tag.putInt("NodeY", controllerLocation.getY());
            tag.putInt("NodeZ", controllerLocation.getZ());
            player.getInventory().setItem(0, terminal);
            PatternTestCleanup.after(test, () -> BindingStorage.removeBinding(player.server, terminal, dim, bindingPos));
            test.assertTrue(BindingStorage.addBinding(player.server, terminal, dim, bindingPos,
                    "vanilla_furnace||block.minecraft.furnace", "minecraft:furnace",
                    new ItemStack(Blocks.FURNACE), player.getUUID()), "应登记既有真实绑定");

            ItemStack diskStack;
            if (unified) {
                var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
                diskStack = new ItemStack(disk);
                test.assertTrue(disk.initialize(diskStack, test.getLevel(), player.getUUID()), "真实归墟盘未初始化");
            } else {
                var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
                diskStack = new ItemStack(disk);
                disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
            }
            test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(),
                    "应装入实际原生物品盘");
            ItemStack pattern = new ItemStack(RSItems.PATTERN.get());
            PatternItem.setToCurrentVersion(pattern);
            PatternItem.setExact(pattern, true);
            if (recipe == RecipeCase.SANDSTONE_ROOT) {
                for (int slot : new int[]{0, 1, 3, 4}) {
                    PatternItem.setInputSlot(pattern, slot, new ItemStack(Items.SAND));
                }
            } else if (recipe == RecipeCase.STAIRS_ROOT) {
                for (int slot : new int[]{0, 3, 4, 6, 7, 8}) {
                    PatternItem.setInputSlot(pattern, slot, new ItemStack(Items.OAK_PLANKS));
                }
            } else if (recipe == RecipeCase.PLANKS_ROOT || recipe == RecipeCase.STAIRS) {
                PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
            } else {
                // 原木→木板→木棍，两个内部原生节点；8 木棍恰好消费 4 板，无额外中间物。
                PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
                ItemStack sticks = new ItemStack(RSItems.PATTERN.get());
                PatternItem.setToCurrentVersion(sticks);
                PatternItem.setExact(sticks, true);
                PatternItem.setInputSlot(sticks, 0, new ItemStack(Items.OAK_PLANKS));
                PatternItem.setInputSlot(sticks, 3, new ItemStack(Items.OAK_PLANKS));
                test.assertTrue(crafter.getNode().getPatternInventory().insertItem(1, sticks, false).isEmpty(),
                        "应装入真实原生第二层木棍样板");
            }
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, pattern, false).isEmpty(),
                    "应装入真正的原生标准合成样板");
        }

        private INetwork network() { return controller.getNetwork(); }

        void assertReady() {
            var network = network();
            test.assertTrue(RecipeIndex.isReady(test.getLevel()) && network.canRun()
                    && drive.getNode().getNetwork() == network && crafter.getNode().getNetwork() == network
                    && network.getCraftingManager().getPattern(new ItemStack(nativeTarget)) != null
                    && (root || network.getCraftingManager().getPattern(new ItemStack(Items.OAK_PLANKS)) != null),
                    "普通配方目录、原生网络和精确样板须先真实就绪");
            if (unified) unifiedCore();
        }

        UnifiedDiskCore unifiedCore() {
            var wrapper = drive.getNode().getItemDisks()[0];
            test.assertTrue(wrapper instanceof PatternItemWrapperAccessor
                            && ((PatternItemWrapperAccessor) wrapper).rsi$getPatternParent() instanceof UnifiedBoundDisk,
                    "真实归墟物品视图尚未挂载");
            var bound = (UnifiedBoundDisk<?>) ((PatternItemWrapperAccessor) wrapper).rsi$getPatternParent();
            test.assertTrue(bound.verifiedPatternMount(network(), wrapper, FrozenKey.Kind.ITEM),
                    "实际原网及唯一归墟租约均须有效");
            var core = UnifiedDiskManager.existing(player.server).core(bound.patternDiskId());
            test.assertTrue(core != null, "实际归墟核心尚未就绪");
            return core;
        }

        ItemStack emptyTagNative() {
            ItemStack stack = new ItemStack(nativeExternal);
            stack.setTag(new CompoundTag());
            return stack;
        }

        int projectedNative(long plain) {
            return (int) Math.min(Integer.MAX_VALUE, plain + legacyEmpty);
        }

        void assertActualUnifiedBalance(long plain) {
            if (!unified) return;
            var core = unifiedCore();
            test.assertTrue(core.items.amount(FrozenKey.item(new ItemStack(nativeExternal))) == plain
                            && core.items.amount(FrozenKey.item(emptyTagNative())) == legacyEmpty,
                    "归墟核心精确长数量/原始空标签身份必须守恒");
        }

        void seedAndPreview() {
            var network = network();
            if (nativeSeed > Integer.MAX_VALUE || legacyEmpty > 0) {
                var core = unifiedCore();
                test.assertTrue(core.insertItem(new ItemStack(nativeExternal), nativeSeed, true) == nativeSeed,
                        "真实归墟长数量预置失败");
                if (legacyEmpty > 0) test.assertTrue(core.insert(FrozenKey.item(emptyTagNative()), legacyEmpty, true) == legacyEmpty,
                        "预置旧存档实际空标签资源失败");
                network.getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
            } else if (nativeSeed > 0) {
                test.assertTrue(network.insertItem(new ItemStack(nativeExternal, (int) nativeSeed),
                        (int) nativeSeed, Action.PERFORM).isEmpty(), "应预置原生子树真实初料");
            }
            assertActualUnifiedBalance(nativeSeed);
            if (supply.networkOrdinary() > 0) {
                test.assertTrue(network.insertItem(new ItemStack(Items.COBBLESTONE, supply.networkOrdinary()),
                        supply.networkOrdinary(), Action.PERFORM).isEmpty(), "应预置同原网普通后继真实材料");
            }
            if (supply.carriedNative() > 0) {
                player.getInventory().setItem(1, new ItemStack(nativeExternal, supply.carriedNative()));
                ItemStack variant = new ItemStack(nativeExternal);
                variant.getOrCreateTag().putString("rsi_test_identity", "personal");
                player.getInventory().setItem(3, variant);
            }
            if (supply.carriedOrdinary() > 0) {
                player.getInventory().setItem(2, new ItemStack(Items.COBBLESTONE, supply.carriedOrdinary()));
            }
            test.assertTrue(network.insertItem(new ItemStack(Items.GRANITE, 3), 3, Action.PERFORM).isEmpty(),
                    "应预置无关库存");
            if (initialOutput > 0) {
                test.assertTrue(network.insertItem(new ItemStack(output, initialOutput), initialOutput,
                        Action.PERFORM).isEmpty(), "根新制作负证应预置一件已有成品");
            }
            storage = CraftStorageEndpoints.fromResolvedNetwork(network).session().reference();
            test.onEachTick(this::observeActualOwnership);
            CraftRequestCoordinator.accept(player, request(true), false);
        }

        private CraftRequestCoordinator.Request request(boolean preview) {
            return new CraftRequestCoordinator.Request(recipeId, preview, Map.of(), null, null, repeats,
                    false, null, new ItemStack(output, outputUnits),
                    preview ? PREVIEW_ID : CONFIRM_ID,
                    preview ? 0 : PREVIEW_ID, OutputDestination.RS_NETWORK, storage, false,
                    MachineSelectionMode.AUTO, Map.of(), preferences);
        }

        void assertPreview() {
            var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
            PlanResponse plan = published == null ? null : published.plan();
            test.assertTrue(plan != null && plan.canConfirmExecution() && plan.graph() != null,
                    "真实预览未取得可确认证据：" + (plan == null ? "未发布" : plan.outcome() + " " + plan.diagnostics()));
            var certified = CraftPlanningRuntime.planCache()
                    .peekCertifiedPattern(player.getUUID(), PREVIEW_ID, System.nanoTime());
            test.assertTrue(certified != null && certified.resolvedGraph() != null,
                    "必须存在真实服务端一次性确认租约和冻结执行图，客户端展示不能充当证书");
            var saved = certified.snapshot().preferences();
            test.assertTrue(saved.materialSources().equals(preferences.materialSources())
                            && saved.recipeChoices().equals(preferences.recipeChoices())
                            && saved.excludedRecipes().equals(preferences.excludedRecipes())
                            && MaterialLocks.cacheTokens(saved.ingredientChoices())
                            .equals(MaterialLocks.cacheTokens(preferences.ingredientChoices())),
                    "证书必须保留玩家原始勾选及历史偏好，不偷偷删除历史设置");
            test.assertTrue(certified.patternProof().sameNetworkRsi().equals(recipe == RecipeCase.LEVER
                            ? Map.of(FrozenKey.item(new ItemStack(Items.COBBLESTONE)), 8L) : Map.of()),
                    "普通父图只有真正可提取的同网份额可以签发");
            var execution = certified.resolvedGraph();
            var leaves = execution.nodes().stream().map(node -> node.patternLeaf())
                    .filter(Objects::nonNull).toList();
            test.assertTrue(leaves.size() == 1, "真实规划必须只有一个原生委托叶");
            PatternLeaf leaf = leaves.get(0);
            test.assertTrue(leaf.certified() && leaf.target().item() == nativeTarget
                    && leaf.amount() == nativeAmount
                    && leaf.external().equals(Map.of(FrozenKey.item(new ItemStack(nativeExternal)),
                    (long) nativeExternalUnits)),
                    "原生委托叶须含真实同网精确外料和新制作净额");
            test.assertTrue(root ? execution.nodes().size() == 1
                            : execution.nodes().size() >= 2 && execution.nodes().stream()
                            .filter(node -> node.patternLeaf() == null)
                            .allMatch(node -> recipeId.equals(node.recipeId())),
                    "不能展开已委托木板/木棍子树；混合计划只能包含正常工作台后继");
            assertNeverDispatched();
        }

        void awaitNoRecipeResponse() {
            // 真实 Forge 出站包直接来自本 FakePlayer 的独立连接，不依赖非执行响应是否留存于缓存。
            for (Object outbound; (outbound = channel.readOutbound()) != null;) {
                try {
                    if (!(outbound instanceof ClientboundCustomPayloadPacket custom)
                            || !RESPONSE_CHANNEL.equals(custom.getIdentifier())) continue;
                    // 原版 getData() 返回副本；Forge SimpleChannel 用单字节 discriminator。
                    var data = custom.getData();
                    try {
                        if (!data.isReadable() || data.readUnsignedByte() != NetworkPacketIds.PLAN_RESPONSE_PAGE) continue;
                        var page = PlanResponsePagePacket.decode(data);
                        if (page.requestId() != PREVIEW_ID) continue;
                        test.assertTrue(page.sessionId() > 0 && page.pageIndex() == 0 && page.pageCount() == 1,
                                "根禁止制作的最小拒绝响应必须完整到达");
                        var packet = PlanResponsePacket.decodePayload(page.payload());
                        test.assertTrue(packet.requestId() == PREVIEW_ID && noRecipeResponse == null,
                                "收到的终态必须与本次预览请求一一对应");
                        noRecipeResponse = packet.plan();
                    } finally {
                        data.release();
                    }
                } finally {
                    ReferenceCountUtil.release(outbound);
                }
            }
            test.assertTrue(noRecipeResponse != null, "等待该玩家本次预览的真实根禁止制作响应包");
        }

        void assertNoRecipeResponse() {
            var received = noRecipeResponse;
            test.assertTrue(received.recipeId().equals(recipeId.toString())
                            && received.targetResult().is(output) && received.targetResult().getCount() == outputUnits
                            && received.repeatCount() == repeats
                            && received.outcome() == PlanOutcome.NO_RECIPE && !received.success()
                            && !received.canConfirmExecution() && received.graph() == null
                            && received.diagnostics().stream().anyMatch(row -> row.code() == IntegrationDiagnosticCode.MISSING_MATERIALS)
                            && received.modWarnings().stream().anyMatch(warning -> warning.getContents() instanceof TranslatableContents text
                                    && "rsi.plan.failure.no_recipe".equals(text.getKey()))
                            && received.diagnostics().stream().noneMatch(row -> row.arguments().size() >= 2
                                    && "native_group_certified".equals(row.arguments().get(1))),
                    "必须保留明确根禁止制作的真实响应，不得发布原生委托或使用一般失败掩盖：" + received);
            assertNoRecipeCannotConfirm();
            assertNeverDispatched();
        }

        void assertNoRecipeCannotConfirm() {
            var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
            test.assertTrue(CraftPlanningRuntime.planCache().peekCertifiedPattern(player.getUUID(),
                            PREVIEW_ID, System.nanoTime()) == null
                            && (published == null || !published.plan().canConfirmExecution()),
                    "明确禁止制作的根不得取得原生或普通执行资格");
        }

        void assertReadOnly(boolean ordinary) {
            var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
            PlanResponse plan = published == null ? null : published.plan();
            test.assertTrue(plan != null && !plan.canConfirmExecution(), "实际缺少同网物料必须保持只读");
            boolean reason = plan.diagnostics().stream().map(diagnostic -> diagnostic.arguments()).anyMatch(args ->
                    ordinary ? args.size() == 5 && args.get(1).equals("native_carried_input")
                            && args.get(2).equals("minecraft:cobblestone") && args.get(4).equals("8")
                            : args.size() == 9 && args.get(1).equals("native_group")
                            && args.get(3).equals("minecraft:oak_planks") && args.get(6).equals("MISSING"));
            test.assertTrue(reason, "应报告实际原网短缺/普通物料随身份额，而不是笼统拒绝勾选：" + plan.diagnostics());
            test.assertTrue(plan.diagnostics().stream().noneMatch(diagnostic -> diagnostic.arguments().size() >= 2
                            && diagnostic.arguments().get(1).equals("network_only_required")),
                    "网络已选时不得要求取消其他勾选");
            test.assertTrue(CraftPlanningRuntime.planCache().peekCertifiedPattern(player.getUUID(), PREVIEW_ID,
                            System.nanoTime()) == null, "不能向实际未核实材料签发确认租约");
            assertNeverDispatched();
        }

        void assertNeverDispatched() {
            observeActualOwnership();
            assertActualUnifiedBalance(nativeSeed);
            test.assertTrue(count(nativeExternal) == projectedNative(nativeSeed) && count(Items.GRANITE) == 3
                            && count(Items.COBBLESTONE) == supply.networkOrdinary()
                            && count(output) == initialOutput
                            && (nativeExternal == Items.OAK_PLANKS || count(Items.OAK_PLANKS) == 0)
                            && count(Items.STICK) == 0
                            && nativeIds.isEmpty() && parentIds.isEmpty()
                            && network().getCraftingManager().getTasks().isEmpty()
                            && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID()),
                    "只读预览/无权确认期间禁止扣料、制造或注册任何任务");
            assertPersonalStock();
        }

        private void assertPersonalStock() {
            int expected = supply.carriedNative() + (supply.carriedNative() > 0 ? 1 : 0);
            test.assertTrue(player.getInventory().countItem(nativeExternal) == expected
                            && player.getInventory().countItem(Items.COBBLESTONE) == supply.carriedOrdinary(),
                    "未证为实际原网的随身材料不能被扣除或接受公库退款");
            if (supply.carriedNative() > 0) {
                var variant = player.getInventory().getItem(3);
                test.assertTrue(variant.is(nativeExternal) && variant.getCount() == 1
                                && variant.getTag() != null
                                && "personal".equals(variant.getTag().getString("rsi_test_identity")),
                        "个人同物品不同原始标签身份不得被归并、替换或转入公库");
            }
        }

        void confirmTwice() {
            var request = request(false);
            CraftRequestCoordinator.accept(player, request, false);
            CraftRequestCoordinator.accept(player, request, false);
            observeActualOwnership();
        }

        void replayConfirm() {
            // 原已成功消费的同一确认请求必须不能重新派单或走普通后备。
            CraftRequestCoordinator.accept(player, request(false), false);
        }

        void observeActualOwnership() {
            for (var t : network().getCraftingManager().getTasks()) nativeIds.add(t.getId());
            for (var parent : AsyncCraftManager.getInstance().activeCraftsFor(player.getUUID())) {
                parentIds.add(parent.getCraftId());
            }
        }

        void assertDelivered() {
            observeActualOwnership();
            long remainingNative = nativeSeed - nativeExternalUnits;
            assertActualUnifiedBalance(remainingNative);
            test.assertTrue(count(nativeExternal) == projectedNative(remainingNative) && count(output) == finalAmount
                    && count(Items.SANDSTONE) == (output == Items.SANDSTONE ? finalAmount : 0)
                    && count(Items.OAK_PLANKS) == (nativeExternal == Items.OAK_PLANKS ? projectedNative(remainingNative)
                            : output == Items.OAK_PLANKS ? finalAmount : 0)
                    && count(Items.STICK) == 0
                    && count(Items.COBBLESTONE) == 0
                    && count(Items.GRANITE) == 3
                    && network().getCraftingManager().getTasks().isEmpty()
                    && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID()),
                    "实际订单尚未守恒结算：原料=" + count(nativeExternal)
                            + " 木板=" + count(Items.OAK_PLANKS) + " 木棍=" + count(Items.STICK)
                            + " 圆石=" + count(Items.COBBLESTONE) + " 砂岩=" + count(Items.SANDSTONE)
                            + " 目标=" + count(output) + " 原生UUID=" + nativeIds.size()
                            + " 父单=" + parentIds.size());
            test.assertTrue(player.getInventory().countItem(output) == 0
                    && player.getInventory().countItem(nativeTarget) == 0
                    && (nativeExternal == Items.OAK_PLANKS || player.getInventory().countItem(Items.OAK_PLANKS) == 0)
                    && unusedBinding.getItem(0).isEmpty()
                    && unusedBinding.getItem(2).isEmpty(),
                    "禁止将原网实物退给玩家或把工作台后继改为其它机器");
            assertPersonalStock();
        }

        void assertActualOwnershipObserved() {
            test.assertTrue(parentIds.size() == 1, "真实确认必须仅创建一个父单");
            UUID parent = parentIds.iterator().next();
            var receipts = OwnedPatternTasks.receipts(player.server, player.getUUID(), parent);
            test.assertTrue(receipts.size() == 1, "父单必须恰好有一个本方真实原生UUID的托管回执：" + receipts);
            var receipt = receipts.get(0);
            test.assertTrue(receipt.registered() && receipt.nativeCompleted() && !receipt.unknown()
                    && !receipt.cancelled() && receipt.confirmed() == nativeAmount
                    && receipt.published() == nativeAmount,
                    "只有真实完成、根写回归属、全部实收且一次移交才允许结算：" + receipt);
            nativeIds.add(receipt.taskId());
            test.assertTrue(nativeIds.size() == 1,
                    "观测任务与实际根输出托管必须同一UUID，禁止重复派单、普通后备或冒领奖货");
        }

        private int count(Item item) {
            return network().getItemStorageCache().getList().getCount(new ItemStack(item));
        }


    }
}
