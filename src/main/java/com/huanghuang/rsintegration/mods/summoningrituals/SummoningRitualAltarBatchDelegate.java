package com.huanghuang.rsintegration.mods.summoningrituals;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.PreparationMessageScope;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.*;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/** Terminal delegate that prepares Summoning Rituals altar inventory via {@link ForgeCapabilities#ITEM_HANDLER}. */
public final class SummoningRitualAltarBatchDelegate extends AbstractBatchDelegate {
    private static final String ALTAR_BE_CLASS = "com.almostreliable.summoningrituals.altar.AltarBlockEntity";

    record PreparedMaterial(IngredientSpec spec, ItemStack stack) {}

    private ServerPlayer player;
    private ResourceKey<Level> altarDimension;
    private BlockPos altarPos;
    @Nullable private BlockEntity preparationAltar;
    private Recipe<?> recipe;
    private Ingredient catalyst = Ingredient.EMPTY;
    private List<IngredientSpec> recipeInputs = List.of();
    private List<IngredientSpec> missingMaterials = List.of();
    private List<ItemStack> preparedSnapshot = List.of();
    private int preparedExecutions = 1;
    private final List<SummoningRitualInventoryOps.Inserted> inserted = new ArrayList<>();
    private boolean prepared;
    private String validationFailure = "altar validation failed";

    @Override public PreparationResult prepare(ServerPlayer p, ResourceLocation recipeId, @Nullable ResourceLocation dim, BlockPos pos) {
        return validateAndInit(p, recipeId, dim, pos) ? PreparationResult.ready() : PreparationResult.retry(validationFailure);
    }

    @Override public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                             @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        this.player = player;
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) return fail("祭坛维度不可用", "rsi.generic.error.dim_not_found");
        this.altarDimension = level.dimension();
        this.machineDim = level.dimension().location();
        this.altarPos = pos.immutable();
        if (!level.isLoaded(pos)) return fail("祭坛区块未加载", "rsi.error.chunk_unloaded");
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !isAltar(be)) return fail("目标不是 Summoning Rituals 祭坛", "rsi.summoning_rituals.error.altar_not_found");
        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || !SummoningRitualRecipeHandler.RECIPE_CLASS.equals(found.getClass().getName())) {
            return fail("召唤配方不存在或类型错误", "rsi.generic.error.recipe_not_found");
        }
        this.recipe = found;
        this.catalyst = SummoningRitualRecipeHandler.catalyst(found);
        this.recipeInputs = List.copyOf(SummoningRitualRecipeHandler.inputs(found));
        IItemHandler handler = itemHandler(be);
        if (!SummoningRitualInventoryOps.valid(handler)) return fail("祭坛没有可用的 ITEM_HANDLER", "rsi.summoning_rituals.error.no_item_handler");

        this.preparedSnapshot = snapshot(handler);
        this.missingMaterials = calculateMissing(handler, catalyst, recipeInputs);
        this.preparedExecutions = 1;
        this.inserted.clear();
        this.prepared = false;
        this.preparationAltar = null;
        RsiCore.LOGGER.debug("[RSI-SummoningRituals] Prepared recipe={} altar={} slots={} missing={}", recipeId, pos, handler.getSlots(), missingMaterials.size());
        RsiCore.LOGGER.info("[RSI-SummoningRituals] Recipe roles recipe={} catalyst={} inputs={} handler={} slots={} catalystSlot={}",
                recipeId, catalyst, recipeInputs, handler.getClass().getName(), handler.getSlots(), SummoningRitualInventoryOps.catalystSlot(handler));
        return true;
    }

    private boolean fail(String detail, String messageKey) {
        validationFailure = detail;
        if (player != null) CraftChatNotifier.sendError(player, Component.translatable(messageKey));
        return false;
    }

    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(missingMaterials.isEmpty() ? List.of() : missingMaterials); }
    @Override public boolean usesAtomicMaterialBatch() { return true; }
    @Override public boolean publishesDeclaredGraphOutputs() { return false; }
    @Nonnull @Override public BlockPos getMachinePos() { return altarPos; }

    @Override public int prepareFlatBatch(int remainingOperations) {
        if (remainingOperations <= 0) return 0;
        ServerLevel level = player == null ? null : resolveMachineLevel(player);
        BlockEntity be = level == null || altarPos == null || !level.isLoaded(altarPos) ? null : level.getBlockEntity(altarPos);
        IItemHandler handler = itemHandler(be);
        if (!SummoningRitualInventoryOps.valid(handler)) return 0;
        preparedExecutions = remainingOperations;
        missingMaterials = calculateMissing(handler, catalyst, recipeInputs, preparedExecutions);
        return preparedExecutions;
    }

    @Nullable @Override public List<IngredientSpec> getFlatBatchRequiredMaterials(int executions) {
        return executions == preparedExecutions ? missingMaterials : null;
    }

    @Override public void prepareGraphBatch(int executions) {
        if (prepareFlatBatch(executions) != executions) throw new IllegalStateException("召唤祭坛无法准备整批材料");
    }

    @Nullable @Override public List<IngredientSpec> getGraphBatchRequiredMaterials(int executions) { return getFlatBatchRequiredMaterials(executions); }
    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player, @Nonnull ExtractionLedger sharedLedger) { return startPreparedOperation(player, List.of(), sharedLedger); }
    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player) { return startPreparedOperation(player, List.of(), materialAccess().newLedger()); }

    @Override public boolean startPreparedOperation(@Nonnull ServerPlayer player, @Nonnull List<ItemStack> materials, @Nonnull ExtractionLedger sharedLedger) {
        this.player = player;
        useSharedLedger(sharedLedger);
        ServerLevel level = resolveMachineLevel(player);
        if (level == null || altarPos == null || !level.isLoaded(altarPos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded")); return false;
        }
        BlockEntity be = level.getBlockEntity(altarPos);
        IItemHandler handler = be == null ? null : itemHandler(be);
        if (!SummoningRitualInventoryOps.valid(handler)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.summoning_rituals.error.no_item_handler")); return false;
        }
        if (!sameSnapshot(handler, preparedSnapshot)) {
            CraftChatNotifier.sendWarn(player, Component.translatable("rsi.summoning_rituals.error.inventory_changed")); return false;
        }
        List<IngredientSpec> currentMissing = calculateMissing(handler, catalyst, recipeInputs, preparedExecutions);
        List<PreparedMaterial> ordered = orderPreparedMaterials(materials, currentMissing, catalyst);
        if (ordered == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.summoning_rituals.error.material_reservation")); return false;
        }
        missingMaterials = currentMissing;
        if ((!ordered.isEmpty() || hasConflictingItems(handler)) && !hasStorageAccess()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.network_unavailable")); return false;
        }
        this.preparationAltar = be;
        try { return prepareInventory(handler, ordered); }
        finally { syncAltar(be); }
    }

    private boolean prepareInventory(IItemHandler handler, List<PreparedMaterial> ordered) {
        if (!recycleConflicts(handler)) return false;
        for (PreparedMaterial mat : ordered) {
            ItemStack stack = mat.stack().copy();
            IngredientSpec spec = mat.spec();
            RsiCore.LOGGER.info("[RSI-SummoningRituals] Placing prepared material recipe={} role={} item={} count={} catalystMatch={} slot={}",
                    recipe.getId(), spec.role(), stack.getItem(), stack.getCount(), matchesCatalyst(stack),
                    spec.role() == DemandRole.CATALYST ? SummoningRitualInventoryOps.catalystSlot(handler) : "material");
            ItemStack rem = spec.role() == DemandRole.CATALYST
                    ? SummoningRitualInventoryOps.insertCatalyst(handler, stack, inserted)
                    : SummoningRitualInventoryOps.insertMaterial(handler, stack, inserted);
            if (!rem.isEmpty()) {
                RsiCore.LOGGER.warn("[RSI-SummoningRituals] Altar insertion incomplete recipe={} slotRole={} remainder={}x{}",
                        recipe.getId(), spec.role(), rem.getItem(), rem.getCount());
                rollbackPreparedItems(handler);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.summoning_rituals.error.insert_failed"));
                return false;
            }
        }
        this.prepared = true;
        markCraftStarted();
        return true;
    }

    private boolean recycleConflicts(IItemHandler handler) {
        int catSlot = SummoningRitualInventoryOps.catalystSlot(handler);
        for (int slot = 0; slot < catSlot; slot++) {
            ItemStack ex = SummoningRitualInventoryOps.stackInSlot(handler, slot);
            if (!ex.isEmpty() && !matchesAnyInput(ex) && !recycleSlot(handler, slot, false)) return false;
        }
        ItemStack exCat = handler.getStackInSlot(catSlot);
        return exCat.isEmpty() || matchesCatalyst(exCat) || recycleSlot(handler, catSlot, true);
    }

    private boolean hasConflictingItems(IItemHandler handler) {
        int catSlot = SummoningRitualInventoryOps.catalystSlot(handler);
        for (int slot = 0; slot < catSlot; slot++) {
            ItemStack ex = SummoningRitualInventoryOps.stackInSlot(handler, slot);
            if (!ex.isEmpty() && !matchesAnyInput(ex)) return true;
        }
        if (catSlot < 0) return false;
        ItemStack exCat = handler.getStackInSlot(catSlot);
        return !exCat.isEmpty() && !matchesCatalyst(exCat);
    }

    private boolean matchesCatalyst(ItemStack stack) { return !catalyst.isEmpty() && IngredientMatcher.test(catalyst, stack); }

    private boolean recycleSlot(IItemHandler handler, int slot, boolean catalystSlot) {
        for (ItemStack stack : SummoningRitualInventoryOps.extractSlot(handler, slot, true)) {
            if (!insertIntoStorage(player, stack, true).isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.summoning_rituals.error.recycle_full"));
                return false;
            }
        }
        List<ItemStack> extracted = SummoningRitualInventoryOps.extractSlot(handler, slot, false);
        for (int i = 0; i < extracted.size(); i++) {
            ItemStack rem = insertIntoStorage(player, extracted.get(i), false);
            if (rem.isEmpty()) continue;
            List<SummoningRitualInventoryOps.Inserted> restored = new ArrayList<>();
            for (int r = i; r < extracted.size(); r++) {
                ItemStack toRestore = r == i ? rem : extracted.get(r);
                ItemStack rr = catalystSlot ? SummoningRitualInventoryOps.insertCatalyst(handler, toRestore, restored)
                        : SummoningRitualInventoryOps.insertMaterial(handler, toRestore, restored);
                if (!rr.isEmpty()) RsiCore.LOGGER.error("[RSI-SummoningRituals] Failed restoring recycle remainder at {} slot={} stack={}x{}",
                        altarPos, slot, rr.getItem(), rr.getCount());
            }
            CraftChatNotifier.sendError(player, Component.translatable("rsi.summoning_rituals.error.recycle_full"));
            return false;
        }
        return true;
    }

    private boolean matchesAnyInput(ItemStack stack) {
        for (IngredientSpec spec : recipeInputs) if (IngredientMatcher.test(spec.ingredient(), stack)) return true;
        return false;
    }

    @Override protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        if (!prepared) return failObservation("altar preparation was not committed");
        if (be != preparationAltar) return failObservation("altar block entity replaced");
        CraftChatNotifier.sendSuccess(player, Component.translatable("rsi.summoning_rituals.prepared"));
        return doneObservation();
    }

    @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) { return prepared && be == preparationAltar; }
    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }

    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (be == preparationAltar) {
            IItemHandler h = itemHandler(be);
            if (h != null) { rollbackPreparedItems(h); syncAltar(be); }
        }
        resetLocalState();
    }

    @Override public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        inserted.clear();
        resetLocalState();
    }

    private void rollbackPreparedItems(IItemHandler handler) {
        recordFailureRecoveredInputs(SummoningRitualInventoryOps.rollbackInsertions(handler, inserted));
        prepared = false; preparedExecutions = 1;
    }

    private void resetLocalState() {
        prepared = false; preparationAltar = null; recipe = null; catalyst = Ingredient.EMPTY;
        recipeInputs = List.of(); missingMaterials = List.of(); preparedSnapshot = List.of();
        resetState();
    }

    private static IItemHandler itemHandler(BlockEntity be) {
        return be == null || be.isRemoved() ? null : be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
    }

    private static void syncAltar(BlockEntity be) {
        be.setChanged();
        Level lvl = be.getLevel();
        if (lvl != null && !lvl.isClientSide) lvl.sendBlockUpdated(be.getBlockPos(), be.getBlockState(), be.getBlockState(), 3);
    }

    private static boolean isAltar(BlockEntity be) {
        for (Class<?> t = be.getClass(); t != null; t = t.getSuperclass()) if (ALTAR_BE_CLASS.equals(t.getName())) return true;
        return false;
    }

    private static List<ItemStack> snapshot(IItemHandler h) {
        List<ItemStack> out = new ArrayList<>(h.getSlots());
        for (int s = 0; s < h.getSlots(); s++) out.add(h.getStackInSlot(s).copy());
        return List.copyOf(out);
    }

    private static boolean sameSnapshot(IItemHandler h, List<ItemStack> expected) {
        if (h.getSlots() != expected.size()) return false;
        for (int s = 0; s < h.getSlots(); s++) if (!ItemStack.matches(h.getStackInSlot(s), expected.get(s))) return false;
        return true;
    }

    static List<IngredientSpec> calculateMissing(IItemHandler handler, Ingredient catalyst, List<IngredientSpec> inputs) {
        return calculateMissing(handler, catalyst, inputs, 1);
    }

    static List<IngredientSpec> calculateMissing(IItemHandler handler, Ingredient catalyst, List<IngredientSpec> inputs, int executions) {
        List<IngredientSpec> missing = new ArrayList<>();
        int catSlot = SummoningRitualInventoryOps.catalystSlot(handler);
        if (!catalyst.isEmpty() && (catSlot < 0 || !IngredientMatcher.test(catalyst, handler.getStackInSlot(catSlot)))) {
            missing.add(new IngredientSpec(catalyst, 1, DemandRole.CATALYST));
        }
        int mult = Math.max(1, executions);
        long[] rem = new long[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) rem[i] = Math.min(Integer.MAX_VALUE, (long) inputs.get(i).count() * mult);
        deductExisting(handler, catSlot, inputs.size(), i -> inputs.get(i).ingredient(), i -> false, rem);
        for (int i = 0; i < inputs.size(); i++) if (rem[i] > 0) missing.add(new IngredientSpec(inputs.get(i).ingredient(), (int) rem[i]));
        return List.copyOf(missing);
    }

    public static List<IngredientSpec> planningMaterials(ServerPlayer player, Recipe<?> recipe,
                                                         @Nullable ResourceLocation dim, @Nullable BlockPos pos, List<IngredientSpec> requested) {
        IItemHandler h = validPlanningHandler(player, recipe, dim, pos);
        return h == null ? copyOrEmpty(requested) : calculateMissing(h, copyOrEmpty(requested), SummoningRitualRecipeHandler.catalyst(recipe));
    }

    public static List<ScaledIngredientSpec> planningScaledMaterials(ServerPlayer player, Recipe<?> recipe,
                                                                     @Nullable ResourceLocation dim, @Nullable BlockPos pos, List<ScaledIngredientSpec> requested) {
        IItemHandler h = validPlanningHandler(player, recipe, dim, pos);
        return h == null ? copyOrEmpty(requested) : calculateMissingScaled(h, copyOrEmpty(requested), SummoningRitualRecipeHandler.catalyst(recipe));
    }

    private static <T> List<T> copyOrEmpty(@Nullable List<T> list) { return list == null ? List.of() : List.copyOf(list); }

    @Nullable private static IItemHandler validPlanningHandler(ServerPlayer player, Recipe<?> recipe, @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        if (player == null || recipe == null || !SummoningRitualRecipeHandler.RECIPE_CLASS.equals(recipe.getClass().getName())) return null;
        if (pos == null) {
            MachineCandidateView ready = null;
            for (var c : getPlanMachineCandidates(player, recipe)) if (c.state() == MachineCandidateView.State.READY) { ready = c; break; }
            if (ready == null) return null;
            dim = ResourceLocation.parse(ready.dimension());
            pos = new BlockPos(ready.x(), ready.y(), ready.z());
        }
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        IItemHandler h = level == null || !level.isLoaded(pos) ? null : itemHandler(level.getBlockEntity(pos));
        return SummoningRitualInventoryOps.valid(h) ? h : null;
    }

    private static void deductExisting(IItemHandler handler, int catSlot, int count,
                                       IntFunction<Ingredient> ingAt,
                                       IntPredicate skipAt, long[] remaining) {
        for (int slot = 0; slot < catSlot; slot++) {
            ItemStack ex = SummoningRitualInventoryOps.stackInSlot(handler, slot);
            if (ex.isEmpty()) continue;
            long avail = ex.getCount();
            for (int i = 0; i < count && avail > 0; i++) {
                if (remaining[i] <= 0L || skipAt.test(i) || !IngredientMatcher.test(ingAt.apply(i), ex)) continue;
                long used = Math.min(avail, remaining[i]);
                remaining[i] -= used;
                avail -= used;
            }
        }
    }

    static List<IngredientSpec> calculateMissing(IItemHandler handler, List<IngredientSpec> requested, Ingredient catalyst) {
        if (!SummoningRitualInventoryOps.valid(handler) || requested == null || requested.isEmpty()) return copyOrEmpty(requested);
        int catSlot = SummoningRitualInventoryOps.catalystSlot(handler);
        boolean catPresent = catalyst == null || catalyst.isEmpty() || (catSlot >= 0 && IngredientMatcher.test(catalyst, handler.getStackInSlot(catSlot)));
        long[] rem = new long[requested.size()];
        for (int i = 0; i < requested.size(); i++) {
            IngredientSpec sp = requested.get(i);
            if (sp != null && !sp.isEmpty() && !(sp.role() == DemandRole.CATALYST && catPresent)) rem[i] = sp.count();
        }
        deductExisting(handler, catSlot, requested.size(), i -> requested.get(i).ingredient(),
                i -> requested.get(i) == null || requested.get(i).role() == DemandRole.CATALYST, rem);
        List<IngredientSpec> out = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            IngredientSpec sp = requested.get(i);
            if (sp != null && !sp.isEmpty() && rem[i] > 0L) out.add(new IngredientSpec(sp.ingredient(), (int) rem[i], sp.consumption()));
        }
        return List.copyOf(out);
    }

    static List<ScaledIngredientSpec> calculateMissingScaled(IItemHandler handler, List<ScaledIngredientSpec> requested, Ingredient catalyst) {
        if (!SummoningRitualInventoryOps.valid(handler) || requested == null || requested.isEmpty()) return copyOrEmpty(requested);
        int catSlot = SummoningRitualInventoryOps.catalystSlot(handler);
        boolean catPresent = catalyst == null || catalyst.isEmpty() || (catSlot >= 0 && IngredientMatcher.test(catalyst, handler.getStackInSlot(catSlot)));
        long[] rem = new long[requested.size()];
        for (int i = 0; i < requested.size(); i++) {
            ScaledIngredientSpec sp = requested.get(i);
            if (sp != null && !sp.isEmpty() && !(sp.role() == DemandRole.CATALYST && catPresent)) rem[i] = sp.count();
        }
        deductExisting(handler, catSlot, requested.size(), i -> requested.get(i).ingredient(),
                i -> requested.get(i) == null || requested.get(i).role() == DemandRole.CATALYST, rem);
        List<ScaledIngredientSpec> out = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            ScaledIngredientSpec sp = requested.get(i);
            if (sp != null && !sp.isEmpty() && rem[i] > 0L) out.add(new ScaledIngredientSpec(sp.ingredient(), rem[i], sp.consumption()));
        }
        return List.copyOf(out);
    }

    @Nullable static List<PreparedMaterial> orderPreparedMaterials(List<ItemStack> materials, List<IngredientSpec> specs, Ingredient catalyst) {
        if (materials == null || specs == null || materials.size() != specs.size()) return null;
        boolean[] used = new boolean[materials.size()];
        List<PreparedMaterial> ordered = new ArrayList<>(specs.size());
        if (catalyst != null && !catalyst.isEmpty()) {
            for (IngredientSpec sp : specs) {
                if (sp.role() != DemandRole.CATALYST) continue;
                int m = findMaterial(materials, used, sp, catalyst);
                if (m < 0) return null;
                used[m] = true;
                ordered.add(new PreparedMaterial(sp, materials.get(m).copy()));
                break;
            }
        }
        for (IngredientSpec sp : specs) {
            if (sp.role() == DemandRole.CATALYST) continue;
            int m = findMaterial(materials, used, sp, null);
            if (m < 0) return null;
            used[m] = true;
            ordered.add(new PreparedMaterial(sp, materials.get(m).copy()));
        }
        return ordered.size() == materials.size() ? List.copyOf(ordered) : null;
    }

    @Nullable static List<ItemStack> orderMaterials(List<ItemStack> materials, List<IngredientSpec> specs) {
        Ingredient cat = Ingredient.EMPTY;
        for (IngredientSpec sp : specs) if (sp.role() == DemandRole.CATALYST) { cat = sp.ingredient(); break; }
        List<PreparedMaterial> prep = orderPreparedMaterials(materials, specs, cat);
        if (prep == null) return null;
        List<ItemStack> out = new ArrayList<>(prep.size());
        for (PreparedMaterial p : prep) out.add(p.stack().copy());
        return out;
    }

    private static int findMaterial(List<ItemStack> materials, boolean[] used, IngredientSpec spec, @Nullable Ingredient reqCat) {
        for (int i = 0; i < materials.size(); i++) {
            ItemStack s = materials.get(i);
            if (used[i] || s == null || s.isEmpty() || s.getCount() != spec.count() || !IngredientMatcher.test(spec.ingredient(), s)) continue;
            if (reqCat != null && !IngredientMatcher.test(reqCat, s)) continue;
            return i;
        }
        return -1;
    }

    public static List<MachineCandidateView> getPlanMachineCandidates(ServerPlayer player, Recipe<?> recipe) {
        if (player == null || recipe == null || !SummoningRitualRecipeHandler.RECIPE_CLASS.equals(recipe.getClass().getName())) return List.of();
        ModType type = ModType.byId(ModIds.ID_SUMMONING_RITUALS);
        if (type == null) return List.of();
        List<MachineCandidateView> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var m : AltarBindingRegistry.getBoundMachinesForRecipe(player, type, recipe.getId())) {
            if (!seen.add(m.dim() + "@" + m.pos().asLong())) continue;
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, m.dim(), player);
            if (level == null || !level.isLoaded(m.pos())) continue;
            ItemStack icon = new ItemStack(level.getBlockState(m.pos()).getBlock());
            MachineCandidateView.State state;
            Component status;
            var del = new SummoningRitualAltarBatchDelegate();
            try {
                boolean ready = PreparationMessageScope.prepare(del, player, recipe.getId(), m.dim(), m.pos()).state() == PreparationState.READY;
                state = ready ? MachineCandidateView.State.READY : MachineCandidateView.State.TEMPORARY;
                status = Component.translatable(ready ? "rsi.machine_candidate.ready" : "rsi.machine_candidate.temporary");
            } catch (RuntimeException e) {
                state = MachineCandidateView.State.TEMPORARY;
                status = Component.translatable("rsi.machine_candidate.check_failed");
            } finally { del.releasePreparationResources(); }
            result.add(new MachineCandidateView(m.dim().toString(), m.pos().getX(), m.pos().getY(), m.pos().getZ(), icon, state, status));
        }
        return orderPlanMachineCandidates(result, player.level().dimension().location(), player.getX(), player.getY(), player.getZ());
    }

    static List<MachineCandidateView> orderPlanMachineCandidates(List<MachineCandidateView> candidates, ResourceLocation playerDim,
                                                                 double px, double py, double pz) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        String pDim = playerDim.toString();
        List<MachineCandidateView> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingInt((MachineCandidateView c) -> c.state() == MachineCandidateView.State.READY ? 0 : 1)
                .thenComparingInt(c -> c.dimension().equals(pDim) ? 0 : 1)
                .thenComparingDouble(c -> {
                    if (!c.dimension().equals(pDim)) return Double.MAX_VALUE;
                    double dx = c.x() + 0.5D - px, dy = c.y() + 0.5D - py, dz = c.z() + 0.5D - pz;
                    return dx * dx + dy * dy + dz * dz;
                }));
        return List.copyOf(sorted);
    }
}
