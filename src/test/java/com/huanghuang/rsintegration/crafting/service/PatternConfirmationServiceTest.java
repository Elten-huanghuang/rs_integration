package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatternConfirmationServiceTest extends BootstrapTest {
    private static final MaterialSourceSelection NETWORK = new MaterialSourceSelection(false, true, false);
    private static final String DIGEST = "a".repeat(64);

    @Test
    void ordinaryServerRequiresExplicitOptInAutoCraftingAndLiveServerThread() {
        var player = mock(ServerPlayer.class);
        // 普通服务器而不是 GameTestServer：使用与生产完全相同的门，不能依赖测试专用绕过。
        var server = mock(MinecraftServer.class);
        when(player.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        var previousPattern = RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW;
        var previousAuto = RSIntegrationConfig.ENABLE_AUTO_CRAFTING;
        var pattern = mock(ForgeConfigSpec.BooleanValue.class);
        var auto = mock(ForgeConfigSpec.BooleanValue.class);
        try {
            RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = pattern;
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING = auto;
            when(pattern.get()).thenReturn(false);
            when(auto.get()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player), "默认/明确关闭时不准入");
            when(pattern.get()).thenReturn(true);
            when(auto.get()).thenReturn(false);
            assertFalse(PatternExecutionGate.enabled(player), "自动合成关闭时保持只读");
            when(auto.get()).thenReturn(true);
            assertTrue(PatternExecutionGate.enabled(player));
            when(player.hasDisconnected()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player));
            when(player.hasDisconnected()).thenReturn(false);
            when(player.isRemoved()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player));
            when(player.isRemoved()).thenReturn(false);
            when(server.isSameThread()).thenReturn(false);
            assertFalse(PatternExecutionGate.enabled(player));
            when(server.isSameThread()).thenReturn(true);
            when(auto.get()).thenThrow(new IllegalStateException("unavailable configuration"));
            assertFalse(PatternExecutionGate.enabled(player));
        } finally {
            RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = previousPattern;
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING = previousAuto;
        }
    }

    @Test
    void confirmingRawTargetOwnerNetworkQuantityAndSourcesMustMatchTheCertifiedReceipt() {
        var player = mock(ServerPlayer.class);
        var stamp = stamp();
        when(player.getUUID()).thenReturn(stamp.player());
        var recipe = ResourceLocation.parse("test:target");
        var prefs = new PlanningPreferences(Map.of(), Map.of(), Set.of(), NETWORK);
        var snapshot = new PlanningSnapshot(stamp.player(), 1, CraftPlanningRevision.current(), recipe,
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", Set.of(),
                false, prefs).withBindingAnchor(Level.OVERWORLD, null).withPatternStamp(stamp);
        var output = new ItemStack(Items.IRON_INGOT);
        var target = PatternTarget.of(output);
        var initial = new PatternInitialUse(stamp, NETWORK, Map.of(), PatternInitialUse.Detail.NONE);
        var proof = new PatternExecutionProof(stamp, target, 1, target, 1, initial, Map.of(), Map.of());
        var plan = new PlanResponse(true, "", output, List.of(), Map.of(), List.of(), recipe.toString(),
                List.of(), 1, PlanOutcome.READY, List.of());
        var entry = new PlanCache.Entry(plan, snapshot, null, null, false, 1, proof);

        assertTrue(matches(entry, player, recipe, 1, output, stamp.reference(), prefs));
        var emptyTag = output.copy();
        emptyTag.setTag(new CompoundTag());
        assertFalse(matches(entry, player, recipe, 1, emptyTag, stamp.reference(), prefs));
        assertFalse(matches(entry, player, recipe, 2, output, stamp.reference(), prefs));
        assertFalse(matches(entry, player, recipe, 1, output,
                new StorageReference(stamp.reference().backendId(), "another-network"), prefs));
        assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), PlanningPreferences.empty()));
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), prefs));
    }

    @Test
    void nativeRecalculationMustPreserveFingerprintExactOutsideMaterialAndSuccess() {
        var stamp = stamp();
        var target = PatternTarget.of(new ItemStack(Items.SANDSTONE));
        var sand = FrozenKey.item(new ItemStack(Items.SAND));
        var leaf = new PatternLeaf(stamp, target, 1, Map.of(sand, 4L), DIGEST);
        assertTrue(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), DIGEST, true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 3L), DIGEST, true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), "b".repeat(64), true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), "", true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.MISSING,
                Map.of(), "", false)));
        var altered = new ItemStack(Items.SAND);
        altered.setTag(new CompoundTag());
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(FrozenKey.item(altered), 4L), DIGEST, true)));
    }

    @Test
    void combinedBillCannotConfirmShortageOrOrdinaryAliasOrOtherMaterialSource() {
        var stamp = stamp();
        var item = new ItemStack(Items.IRON_INGOT);
        var exact = FrozenKey.item(item);
        var emptyTag = item.copy();
        emptyTag.setTag(new CompoundTag());
        var alias = FrozenKey.item(emptyTag);
        var lines = Map.of(exact, new PatternInitialUse.InitialLine(StackKey.of(item, true), 2, alias));
        var initial = new PatternInitialUse(stamp, NETWORK, lines, PatternInitialUse.Detail.NONE);
        var verified = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(exact, 6L),
                Map.of(exact, 2L), Map.of(), PatternInitialUse.Detail.NONE);
        assertTrue(PatternConfirmationService.sameNetworkOnly(initial, verified));
        var conflict = new PatternBatchStock.Check(PatternBatchStock.Status.CONFLICT, Map.of(exact, 6L),
                Map.of(exact, 2L), Map.of(exact, 1L), PatternInitialUse.Detail.SHORTAGE);
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, conflict));
        var changedRaw = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(alias, 6L),
                Map.of(alias, 2L), Map.of(), PatternInitialUse.Detail.NONE);
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, changedRaw));
        assertFalse(PatternConfirmationService.sameNetworkOnly(new PatternInitialUse(stamp, MaterialSourceSelection.ALL,
                lines, PatternInitialUse.Detail.NONE), verified));
    }

    @Test
    void allDelegatedGroupsMustMatchUniqueExactTargetsQuantitiesAndTheSummedSharedStock() {
        var stamp = stamp();
        var sand = FrozenKey.item(new ItemStack(Items.SAND));
        var first = new PatternLeaf(stamp, PatternTarget.of(new ItemStack(Items.SANDSTONE)), 1,
                Map.of(sand, 4L), DIGEST);
        var second = new PatternLeaf(stamp, PatternTarget.of(new ItemStack(Items.GLASS)), 2,
                Map.of(sand, 2L), DIGEST);
        var leaves = List.of(first, second);
        var firstEntry = new PatternPreviewBatch.Entry(first.target(), first.amount(),
                preview(NativePatternPreview.Status.OK, first.external(), DIGEST, true));
        var secondEntry = new PatternPreviewBatch.Entry(second.target(), second.amount(),
                preview(NativePatternPreview.Status.OK, second.external(), DIGEST, true));
        var entries = List.of(firstEntry, secondEntry);
        var all = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED,
                Map.of(sand, 7L), Map.of(sand, 1L), Map.of(), PatternInitialUse.Detail.NONE);
        assertTrue(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, all, false)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, all, true)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(List.of(firstEntry), all, false)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves,
                new PatternPreviewBatch(List.of(firstEntry, firstEntry), all, false)));
        var individualOnly = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED,
                Map.of(sand, 5L), Map.of(sand, 1L), Map.of(), PatternInitialUse.Detail.NONE);
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, individualOnly, false)));
        var changed = new PatternPreviewBatch.Entry(second.target(), 3L, secondEntry.preview());
        assertFalse(PatternConfirmationService.matchesBatch(leaves,
                new PatternPreviewBatch(List.of(firstEntry, changed), all, false)));
    }

    private static boolean matches(PlanCache.Entry entry, ServerPlayer player, ResourceLocation recipe, int repeat,
                                   ItemStack output, StorageReference storage, PlanningPreferences preferences) {
        return PatternConfirmationService.matchesConfirmation(entry, player, recipe, Map.of(), Level.OVERWORLD.location(),
                null, repeat, false, null, output, OutputDestination.RS_NETWORK, MachineSelectionMode.AUTO,
                storage, Map.of(), preferences);
    }

    private static PatternStamp stamp() {
        return new PatternStamp(new StorageReference(new StorageBackendId("refinedstorage"), "test"),
                UUID.randomUUID(), PatternStamp.Mode.AUTHORIZED, 1, 1);
    }

    private static NativePatternPreview preview(NativePatternPreview.Status status, Map<FrozenKey, Long> external,
                                                 String digest, boolean verified) {
        return new NativePatternPreview(status, List.of(), 0, external, verified, 1L, digest);
    }
}
