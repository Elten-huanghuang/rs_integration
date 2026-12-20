package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath.BranchSnapshot;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences.Snapshot;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * One screen's editable inputs. Never retains a plan, inventory quote, widget or execution request.
 * Recipe and ingredient changes follow the preview's commit/rollback boundary, including on replay.
 */
final class PlanEditHistory {
    private static final int LIMIT = 40;
    private static final long TYPING_WINDOW_MS = 650;

    interface Edit {}
    record Quantity(int count) implements Edit {}
    record SourceToggle(Source source) implements Edit {}
    record Destination(OutputDestination output) implements Edit {}
    enum Toggle implements Edit { PREPARATION, EMBERS }

    record Network(@Nullable StorageReference reference) implements Edit {
        boolean availableIn(List<StorageNetworkDescriptor> networks) {
            return reference == null || networks.stream().anyMatch(n -> reference.equals(n.reference()));
        }
    }

    // Candidate indexes are local to one response. Resolve the old position in the current list.
    record Machine(MachineSelectionMode mode, @Nullable String dimension, int x, int y, int z) implements Edit {
        static Machine of(MachineSelectionMode mode, @Nullable MachineCandidateView at) {
            return at == null ? new Machine(mode, null, 0, 0, 0)
                    : new Machine(mode, at.dimension(), at.x(), at.y(), at.z());
        }

        int indexIn(List<MachineCandidateView> candidates) {
            if (dimension == null) return -1;
            for (int i = 0; i < candidates.size(); i++) {
                var m = candidates.get(i);
                if (dimension.equals(m.dimension()) && x == m.x() && y == m.y() && z == m.z()) return i;
            }
            return -1;
        }
    }

    /** Patch only the preferences touched by this edit. Other screens can share the same preferences file. */
    record Branch(ResourceLocation root, IngredientKey key, BranchSnapshot selection,
                  Map<String, RecipeChoice> put, Set<String> forget, Set<String> exclude, Set<String> allow)
            implements Edit {
        static Branch between(ResourceLocation root, IngredientKey key, BranchSnapshot selection,
                              Snapshot from, Snapshot to) {
            Map<String, RecipeChoice> changed = new LinkedHashMap<>(to.recipeChoices());
            changed.entrySet().removeAll(from.recipeChoices().entrySet());
            return new Branch(root, key, selection, Map.copyOf(changed),
                    difference(from.recipeChoices().keySet(), to.recipeChoices().keySet()),
                    difference(to.excludedRecipes(), from.excludedRecipes()),
                    difference(from.excludedRecipes(), to.excludedRecipes()));
        }

        private static Set<String> difference(Set<String> a, Set<String> b) {
            Set<String> result = new LinkedHashSet<>(a);
            result.removeAll(b);
            return Set.copyOf(result);
        }

        Snapshot preferences(Snapshot current) {
            var recipes = new LinkedHashMap<>(current.recipeChoices());
            forget.forEach(recipes::remove);
            recipes.putAll(put);
            var excluded = new LinkedHashSet<>(current.excludedRecipes());
            excluded.removeAll(allow);
            excluded.addAll(exclude);
            return new Snapshot(current.outputDestination(), recipes, current.ingredientChoices(),
                    excluded, current.materialSources());
        }
    }

    /** A saved soft preference need not have been an explicit lock in this session. */
    record Material(ResourceLocation root, String key, @Nullable IngredientKey preference,
                    @Nullable IngredientKey lock) implements Edit {
        private static IngredientKey item(@Nullable ItemStack stack) {
            return stack == null || stack.isEmpty() ? null : IngredientKey.of(stack);
        }

        ItemStack preferred() {
            return preference == null ? ItemStack.EMPTY : preference.stack(1);
        }

        PendingMaterialChoice apply(Map<String, ItemStack> locks) {
            // PendingMaterialChoice still owns persistence and remembers the actual old lock for rollback.
            var pending = new PendingMaterialChoice(locks, key, preferred());
            if (lock == null) locks.remove(key);
            else locks.put(key, lock.stack(1));
            return pending;
        }
    }

    private record Change(Edit before, Edit after, long typedAt) {
        Change(Edit before, Edit after) { this(before, after, -1); }
    }

    private enum Pending { NEW, UNDO, REDO }
    private final Deque<Change> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final Deque<Change> duringPreview = new ArrayDeque<>();
    private final LongSupplier millis;
    private boolean applying;
    @Nullable private Change staged;
    private Pending pending = Pending.NEW;

    PlanEditHistory() { this(() -> System.nanoTime() / 1_000_000L); }
    PlanEditHistory(LongSupplier millis) { this.millis = millis; }

    boolean canUndo() { return !applying && staged == null && !undo.isEmpty(); }
    boolean canRedo() { return !applying && staged == null && !redo.isEmpty(); }

    void quantity(int before, int after, boolean typed) {
        remember(new Change(new Quantity(before), new Quantity(after), typed ? millis.getAsLong() : -1));
    }

    void output(OutputDestination before, OutputDestination after) {
        remember(new Change(new Destination(before), new Destination(after)));
    }

    void storage(@Nullable StorageReference before, @Nullable StorageReference after) {
        remember(new Change(new Network(before), new Network(after)));
    }

    void machine(MachineSelectionMode before, @Nullable MachineCandidateView oldMachine,
                 MachineSelectionMode after, @Nullable MachineCandidateView newMachine) {
        remember(new Change(Machine.of(before, oldMachine), Machine.of(after, newMachine)));
    }

    void source(Source source) { toggle(new SourceToggle(source)); }
    void prepare() { toggle(Toggle.PREPARATION); }
    void embers() { toggle(Toggle.EMBERS); }

    private void toggle(Edit operation) {
        recordChange(new Change(operation, operation));
    }

    void stageBranch(@Nullable ResourceLocation oldRoot, ResourceLocation newRoot, IngredientKey key,
                     BranchSnapshot before, BranchSnapshot after, Snapshot stored, Snapshot draft) {
        if (applying || staged != null || oldRoot == null) return;
        var previous = Branch.between(oldRoot, key, before, draft, stored);
        var next = Branch.between(newRoot, key, after, stored, draft);
        if (!previous.equals(next)) staged = new Change(previous, next);
    }

    void stageMaterial(ResourceLocation root, String key, Map<String, ItemStack> locks,
                       Map<String, ItemStack> preferred, ItemStack requested) {
        if (applying || staged != null) return;
        var previous = new Material(root, key, Material.item(preferred.get(key)), Material.item(locks.get(key)));
        var item = Material.item(requested);
        var next = new Material(root, key, item, item);
        if (!previous.equals(next)) staged = new Change(previous, next);
    }

    private void remember(Change change) {
        if (!change.before.equals(change.after)) recordChange(change);
    }

    private void recordChange(Change change) {
        if (applying) return;
        if (staged == null) redo.clear();
        append(staged == null ? undo : duringPreview, change);
    }

    private static void append(Deque<Change> stack, Change change) {
        var last = stack.peekLast();
        if (change.typedAt != -1 && last != null && last.typedAt != -1
                && change.typedAt - last.typedAt < TYPING_WINDOW_MS
                && change.typedAt >= last.typedAt && last.after.equals(change.before)) {
            stack.removeLast();
            if (last.before.equals(change.after)) return;
            change = new Change(last.before, change.after, change.typedAt);
        }
        if (stack.size() >= LIMIT) stack.removeFirst();
        stack.addLast(change);
    }

    void replay(boolean forward, Consumer<Edit> apply) {
        if (forward ? !canRedo() : !canUndo()) return;
        Change change = (forward ? redo : undo).getLast();
        Edit target = forward ? change.after : change.before;
        boolean preview = target instanceof Branch || target instanceof Material;
        if (preview) {
            pending = forward ? Pending.REDO : Pending.UNDO;
            staged = change;
        }
        applying = true;
        try {
            apply.accept(target);
            if (!preview) transfer(forward);
        } catch (RuntimeException failure) {
            if (preview) failed();
            throw failure;
        } finally {
            applying = false;
        }
    }

    private void transfer(boolean forward) {
        var from = forward ? redo : undo;
        var to = forward ? undo : redo;
        var change = from.removeLast();
        // A replay interrupts a run of typed edits.
        to.addLast(new Change(change.before, change.after));
    }

    void accepted() { finish(true); }
    void failed() { finish(false); }

    private void finish(boolean accepted) {
        if (staged == null) return;
        if (accepted) {
            if (pending == Pending.NEW) {
                redo.clear();
                append(undo, staged);
            } else transfer(pending == Pending.REDO);
        }
        // A quantity/source click can supersede the in-flight request while keeping the same route.
        // Such edits belong after it, and remain undoable even if the route itself was rejected.
        staged = null;
        pending = Pending.NEW;
        if (!duringPreview.isEmpty()) {
            redo.clear();
            while (!duringPreview.isEmpty()) append(undo, duringPreview.removeFirst());
        }
    }
}
