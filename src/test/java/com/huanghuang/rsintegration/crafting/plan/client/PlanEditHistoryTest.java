package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.plan.client.PlanEditHistory.*;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences.Snapshot;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PlanEditHistoryTest extends BootstrapTest {
    private final AtomicLong now = new AtomicLong();
    private final PlanEditHistory edits = new PlanEditHistory(now::get);
    private static final ResourceLocation FIRST = new ResourceLocation("example", "first");
    private static final ResourceLocation SECOND = new ResourceLocation("example", "second");

    private Edit replay(boolean redo) {
        var result = new AtomicReference<Edit>();
        edits.replay(redo, result::set);
        return result.get();
    }

    @Test
    void typedDigitsCoalesceButButtonsAndNewInputAfterAPauseRemainDistinct() {
        edits.quantity(1, 6, true);
        now.set(400);
        edits.quantity(6, 64, true);
        now.set(1100);
        edits.quantity(64, 3, true);
        edits.quantity(3, 4, false);
        edits.quantity(4, 5, false);
        edits.replay(false, action -> {
            assertEquals(new Quantity(4), action);
            edits.quantity(5, 4, false); // the screen's normal setter
        });
        assertEquals(new Quantity(3), replay(false));
        assertEquals(new Quantity(64), replay(false));
        assertEquals(new Quantity(1), replay(false));
        assertFalse(edits.canUndo());
        assertEquals(new Quantity(64), replay(true));
        assertTrue(edits.canRedo());
        edits.quantity(64, 64, false);
        assertTrue(edits.canRedo());
        edits.prepare();
        assertFalse(edits.canRedo());
        assertSame(Toggle.PREPARATION, replay(false));
        assertSame(Toggle.PREPARATION, replay(true));
    }

    @Test
    void boundedHistoryAndIndependentToggles() {
        for (int i = 1; i <= 50; i++) edits.quantity(i, i + 1, false);
        for (int i = 50; i >= 11; i--) assertEquals(new Quantity(i), replay(false));
        assertNull(replay(false));
        edits.source(Source.BACKPACKS);
        edits.output(OutputDestination.RS_NETWORK, OutputDestination.PLAYER_INVENTORY);
        edits.embers();
        assertSame(Toggle.EMBERS, replay(false));
        assertEquals(new Destination(OutputDestination.RS_NETWORK), replay(false));
        assertEquals(new SourceToggle(Source.BACKPACKS), replay(false));
        assertEquals(new SourceToggle(Source.BACKPACKS), replay(true));
        assertEquals(new Destination(OutputDestination.PLAYER_INVENTORY), replay(true));
    }

    @Test
    void acceptedBranchPatchesOnlyItsOwnPreferencesAndFailedReplayKeepsItsCursor() {
        var key = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
        var before = new SelectedPath.BranchSnapshot(null, false);
        var after = new SelectedPath.BranchSnapshot(new SelectedPath.Selection(1, SECOND), true);
        String iron = "minecraft:iron_ingot";
        var stored = new Snapshot(null, Map.of(iron, RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of("example:second"));
        var draft = new Snapshot(null, Map.of(iron, new RecipeChoice.Normal(SECOND)), Map.of(), Set.of("example:first"));
        edits.stageBranch(FIRST, SECOND, key, before, after, stored, draft);
        assertFalse(edits.canUndo());
        edits.accepted();

        // A second screen has updated a different recipe, a source, the destination and a material.
        String other = "minecraft:diamond";
        var current = new Snapshot(OutputDestination.PLAYER_INVENTORY,
                Map.of(iron, new RecipeChoice.Normal(SECOND), other, RecipeChoice.NoRecipe.INSTANCE),
                Map.of("slot", new ItemStack(Items.GLASS)), Set.of("example:first", "example:other"),
                MaterialSourceSelection.ALL.toggle(Source.INVENTORY));
        var undo = assertInstanceOf(Branch.class, replay(false));
        assertEquals(FIRST, undo.root());
        assertEquals(before, undo.selection());
        var previous = undo.preferences(current);
        assertEquals(RecipeChoice.NoRecipe.INSTANCE, previous.recipeChoices().get(iron));
        assertEquals(RecipeChoice.NoRecipe.INSTANCE, previous.recipeChoices().get(other));
        assertEquals(Set.of("example:second", "example:other"), previous.excludedRecipes());
        assertEquals(current.materialSources(), previous.materialSources());
        assertEquals(current.outputDestination(), previous.outputDestination());
        assertTrue(previous.ingredientChoices().get("slot").is(Items.GLASS));
        assertFalse(edits.canUndo());
        assertFalse(edits.canRedo());
        edits.failed();
        assertFalse(edits.canRedo());
        assertEquals(undo, replay(false));
        edits.accepted();
        var redo = assertInstanceOf(Branch.class, replay(true));
        assertEquals(SECOND, redo.root());
        assertEquals(after, redo.selection());
        assertEquals(current.recipeChoices(), redo.preferences(previous).recipeChoices());
        assertEquals(current.excludedRecipes(), redo.preferences(previous).excludedRecipes());
        edits.accepted();
        assertTrue(edits.canUndo());
        assertFalse(edits.canRedo());
    }

    @Test
    void materialUndoRestoresAPreferenceWithoutInventingAHardLockAndCanRollBack() {
        String key = "slot";
        ItemStack soft = new ItemStack(Items.GLASS);
        soft.getOrCreateTag().putInt("variant", 3);
        var hard = new ItemStack(Items.TINTED_GLASS);
        var locks = new HashMap<String, ItemStack>();
        edits.stageMaterial(FIRST, key, locks, Map.of(key, soft), hard);
        locks.put(key, hard);
        edits.accepted();
        soft.getOrCreateTag().putInt("variant", 9);
        var undo = assertInstanceOf(Material.class, replay(false));
        var pending = undo.apply(locks);
        assertTrue(locks.isEmpty());
        var target = pending.preview(Snapshot.empty()).ingredientChoices().get(key);
        assertTrue(target.is(Items.GLASS));
        assertEquals(3, target.getTag().getInt("variant"));
        pending.rollback(locks);
        edits.failed();
        assertTrue(locks.get(key).is(Items.TINTED_GLASS));
        assertInstanceOf(Material.class, replay(false)).apply(locks);
        edits.accepted();
        assertTrue(locks.isEmpty());
        assertInstanceOf(Material.class, replay(true)).apply(locks);
        edits.accepted();
        assertTrue(locks.get(key).is(Items.TINTED_GLASS));
    }

    @Test
    void settingsEditedDuringRecalculationFollowTheRouteAndSurviveARejectedChange() {
        edits.stageMaterial(FIRST, "a", Map.of(), Map.of(), new ItemStack(Items.GLASS));
        edits.quantity(1, 10, false);
        edits.failed();
        assertEquals(new Quantity(1), replay(false));
        assertFalse(edits.canUndo());
        edits.stageMaterial(FIRST, "b", Map.of(), Map.of(), new ItemStack(Items.GLASS));
        edits.quantity(1, 64, false);
        assertNull(replay(true));
        edits.accepted();
        assertEquals(new Quantity(1), replay(false));
        assertInstanceOf(Material.class, replay(false));
        edits.source(Source.STORAGE_NETWORK);
        edits.accepted();
        assertFalse(edits.canRedo());
        assertEquals(new SourceToggle(Source.STORAGE_NETWORK), replay(false));
        assertFalse(edits.canUndo());
    }

    @Test
    void machineAndNetworkDoNotReuseAStaleIndex() {
        var first = machine("minecraft:overworld", 4);
        var other = machine("minecraft:the_nether", 4);
        var moved = machine("minecraft:overworld", 5);
        edits.machine(MachineSelectionMode.AUTO, null, MachineSelectionMode.EXCLUSIVE, first);
        var auto = assertInstanceOf(Machine.class, replay(false));
        assertEquals(MachineSelectionMode.AUTO, auto.mode());
        assertEquals(-1, auto.indexIn(List.of(first)));
        var exclusive = assertInstanceOf(Machine.class, replay(true));
        assertEquals(2, exclusive.indexIn(List.of(moved, other, first)));
        assertEquals(-1, exclusive.indexIn(List.of(other, moved)));

        var a = new StorageReference(new StorageBackendId("rs"), "same");
        var b = new StorageReference(new StorageBackendId("bd"), "same");
        edits.storage(a, b);
        var previous = assertInstanceOf(Network.class, replay(false));
        assertFalse(previous.availableIn(List.of(new StorageNetworkDescriptor(b, "BD", false))));
        assertTrue(previous.availableIn(List.of(new StorageNetworkDescriptor(a, "RS", true))));
        assertEquals(b, assertInstanceOf(Network.class, replay(true)).reference());
    }

    private static MachineCandidateView machine(String dim, int x) {
        return new MachineCandidateView(dim, x, 60, -5, ItemStack.EMPTY, MachineCandidateView.State.READY, null);
    }
}
