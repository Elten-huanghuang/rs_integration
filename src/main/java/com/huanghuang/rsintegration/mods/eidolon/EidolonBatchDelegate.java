package com.huanghuang.rsintegration.mods.eidolon;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import com.huanghuang.rsintegration.crafting.service.NativeItemOutput;
import com.huanghuang.rsintegration.reflection.probes.EidolonReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import elucent.eidolon.api.ritual.Ritual;
import elucent.eidolon.common.tile.BrazierTileEntity;
import elucent.eidolon.recipe.RitualRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Batch delegate for Eidolon Worktable, Crucible, and Brazier Rituals. */
public final class EidolonBatchDelegate extends InstantBatchDelegate {

    private ServerPlayer player;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private BlockEntity crucible;
    private Recipe<?> recipe;
    private boolean isWorktable;
    private boolean isRitual;
    private Object brazier;
    private ItemStack pendingResult;
    private boolean craftCompleted;
    private final List<ItemStack> pendingRemainders = new ArrayList<>();
    private final List<RitualInputSlot> installedRitualInputs = new ArrayList<>();
    private final List<ItemStack> uninstalledRitualInputs = new ArrayList<>();
    private ItemStack installedReagent = ItemStack.EMPTY;
    private ResourceLocation ritualOutputId;
    private boolean ritualStarted;
    private TaskOutputReception.Writer production;
    private NativeItemOutput.Receiver ritualReceiver;

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) return PreparationResult.fatal("machine dimension unavailable");
        Recipe<?> candidate = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (candidate == null) return PreparationResult.fatal("recipe not found: " + recipeId);
        if (isInstance(EidolonReflection.crucibleRecipeClass, candidate)) {
            if (!level.isLoaded(pos)) return PreparationResult.retry("crucible chunk is not loaded");
            BlockEntity be = level.getBlockEntity(pos);
            if (!isInstance(EidolonReflection.crucibleTileEntityClass, be)) {
                return PreparationResult.fatal("bound machine is not an Eidolon crucible");
            }
            if (!EidolonWaterSupply.isHeated(be)) return PreparationResult.retry("crucible requires heat");
        }
        return validateAndInit(player, recipeId, dim, pos)
                ? PreparationResult.ready()
                : PreparationResult.retry("Eidolon machine is temporarily unavailable");
    }

    @Override
    public boolean acceptsMachineWithoutBlockEntity(ServerLevel level, BlockPos pos) {
        return isInstance(EidolonReflection.worktableBlockClass, level.getBlockState(pos).getBlock());
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myDim = level.dimension();
        this.machineDim = myDim.location();
        this.machineServer = player.server;
        this.myPos = pos;
        this.player = player;
        if (!level.hasChunkAt(pos)) return false;

        BlockEntity be = level.getBlockEntity(pos);
        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.pendingResult = ItemStack.EMPTY;
        this.craftCompleted = false;
        this.pendingRemainders.clear();

        boolean isWtRecipe = isInstance(EidolonReflection.worktableRecipeClass, found);
        boolean isWtBlock = isInstance(EidolonReflection.worktableBlockClass, level.getBlockState(pos).getBlock());
        this.isWorktable = isWtRecipe || isWtBlock;
        if (isWorktable) {
            if (!isWtRecipe) return false;
            this.isRitual = false; this.brazier = null; this.crucible = null;
            return true;
        }

        if (isInstance(EidolonReflection.ritualRecipeClass, found) && isInstance(EidolonReflection.brazierTileEntityClass, be)) {
            Ritual ritual = ((RitualRecipe) found).getRitual();
            ItemStack declared = found.getResultItem(level.registryAccess());
            if (!declared.isEmpty() && (!(ritual instanceof EidolonRitualOutput)
                    || !(be instanceof NativeItemOutput) || ritual.getRegistryName() == null)) return false;
            if (readField(be, "ritual") != null || readBool(be, "burning")) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.eidolon.error.ritual_busy"));
                return false;
            }
            this.isRitual = true; this.brazier = be; this.isWorktable = false; this.crucible = null;
            this.pendingResult = declared.copy();
            this.ritualOutputId = declared.isEmpty() ? null : ritual.getRegistryName();
            return true;
        }

        if (EidolonReflection.crucibleTileEntityClass == null || EidolonReflection.crucibleRecipeClass == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Eidolon"));
            return false;
        }
        if (!EidolonReflection.crucibleRecipeClass.isInstance(found)) return false;
        if (!isInstance(EidolonReflection.crucibleTileEntityClass, be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.eidolon.error.crucible_not_found"));
            return false;
        }
        this.isRitual = false; this.brazier = null; this.crucible = be;
        if (!EidolonWaterSupply.isHeated(be)) return false;
        Object steps = readField(be, "steps");
        if (!(steps instanceof List<?> list) || !list.isEmpty()) {
            CraftChatNotifier.sendWarn(player, Component.translatable("rsi.eidolon.warn.steps_not_empty"));
            return false;
        }
        return true;
    }

    @Override protected boolean supportsInstantBatch() { return isWorktable; }
    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.usingSharedLedger = false;
        if (isRitual) return tryStartRitualCraft();
        if (isWorktable) return tryStartWorktableCraft();

        if (!prepareCrucibleForStart(player)) return false;
        List<StepInput> stepInputs = collectSteps(recipe);
        if (stepInputs.isEmpty()) return false;
        List<ItemStack> reserved = new ArrayList<>();
        for (StepInput si : stepInputs) {
            for (Ingredient ing : si.ingredients) {
                if (ing.isEmpty()) continue;
                ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
                if (s.isEmpty()) return false;
                reserved.add(s);
            }
        }
        if (!verifyCrucibleStepsMatch(stepInputs, reserved) || !checkCrucibleWater()) return false;
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (!finishCrucibleDrain()) { refundAll(); ledger = null; return false; }
        return true;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.player = player;
        useSharedLedger(sharedLedger);
        if (isRitual) return tryStartRitualWithMaterials(player, materials);
        if (isWorktable) {
            pendingRemainders.clear();
            int executions = preparedExecutions();
            for (ItemStack mat : materials) {
                if (mat.hasCraftingRemainingItem()) {
                    ItemStack rem = mat.getCraftingRemainingItem();
                    if (!rem.isEmpty()) pendingRemainders.add(scaledCopy(rem, executions));
                }
            }
            try {
                this.pendingResult = scaledCopy(recipe.getResultItem(player.serverLevel().registryAccess()), executions);
            } catch (Exception e) {
                return false;
            }
            this.craftCompleted = true;
            return true;
        }
        if (!prepareCrucibleForStart(player) || !checkCrucibleWater()) return false;
        List<StepInput> stepInputs = collectSteps(recipe);
        if (stepInputs.isEmpty() || !verifyCrucibleStepsMatch(stepInputs, materials)) return false;
        return finishCrucibleDrain();
    }

    private boolean prepareCrucibleForStart(ServerPlayer player) {
        ServerLevel level = resolveMachineLevel(player);
        if (myPos != null && level.isLoaded(myPos)) {
            BlockEntity cur = level.getBlockEntity(myPos);
            if (cur == null || cur.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                return false;
            }
        }
        if (!EidolonWaterSupply.isHeated(crucible)) return false;
        if (!readBool(crucible, "hasWater")
                && !EidolonWaterSupply.ensureWater(materialAccess(), crucible, readWaterAmountStatic(recipe), storageEndpoint(), player)) {
            return false;
        }
        Object steps = readField(crucible, "steps");
        if (steps instanceof List<?> list && !list.isEmpty()) writeField(crucible, "steps", new ArrayList<>());
        return true;
    }

    private boolean verifyCrucibleStepsMatch(List<StepInput> stepInputs, List<ItemStack> materials) {
        try {
            Constructor<?> ctor = EidolonReflection.crucibleStepInnerClass.getConstructor(int.class, List.class);
            List<Object> crucibleSteps = new ArrayList<>(stepInputs.size());
            int idx = 0;
            for (StepInput si : stepInputs) {
                List<ItemStack> stepItems = new ArrayList<>();
                for (int j = 0; j < si.ingredients.size() && idx < materials.size(); j++) {
                    if (si.ingredients.get(j).isEmpty()) continue;
                    ItemStack mat = materials.get(idx++);
                    if (!mat.isEmpty()) stepItems.add(mat);
                }
                crucibleSteps.add(ctor.newInstance(si.stirs, stepItems));
            }
            Object matched = Reflect.callWithArgs(Reflect.methodHandle(recipe.getClass(), "matches", List.class), recipe, crucibleSteps);
            return Boolean.TRUE.equals(matched);
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-Eidolon] Step creation failed", e);
            return false;
        }
    }

    private boolean finishCrucibleDrain() {
        Object res = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getResult"), recipe);
        if (!(res instanceof ItemStack stack)) return false;
        this.pendingResult = stack.copy();
        Object tank = readField(crucible, "tank");
        if (tank == null) return false;
        MethodHandle drain = Reflect.methodHandle(tank.getClass(), "drain", int.class, IFluidHandler.FluidAction.class);
        if (drain == null) return false;
        Reflect.callWithArgs(drain, tank, readWaterAmountStatic(recipe), IFluidHandler.FluidAction.EXECUTE);
        writeField(crucible, "hasWater", false);
        writeField(crucible, "steps", new ArrayList<>());
        crucible.setChanged();
        this.craftCompleted = true;
        return true;
    }

    // ── Worktable crafting ──────────────────────────────────────

    private boolean tryStartWorktableCraft() {
        List<Ingredient> core = worktableIngredients("getCore");
        if (core == null || core.isEmpty()) return false;
        List<Ingredient> all = new ArrayList<>(core);
        List<Ingredient> extra = worktableIngredients("getOuter");
        if (extra != null) for (Ingredient ing : extra) if (!ing.isEmpty()) all.add(ing);

        List<ItemStack> extracted = new ArrayList<>(all.size());
        for (Ingredient ing : all) {
            if (ing.isEmpty()) continue;
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) return false;
            extracted.add(taken);
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        try {
            this.pendingResult = recipe.getResultItem(player.serverLevel().registryAccess()).copy();
        } catch (Exception e) {
            refundAll(); ledger = null; return false;
        }
        for (ItemStack stack : extracted) {
            if (stack.hasCraftingRemainingItem()) {
                ItemStack rem = stack.getCraftingRemainingItem();
                if (!rem.isEmpty()) {
                    ItemStack leftover = insertIntoStorage(player, rem, false);
                    if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
                }
            }
        }
        this.craftCompleted = true;
        return true;
    }

    // ── Ritual (Brazier) crafting ───────────────────────────────

    private boolean tryStartRitualCraft() {
        ServerLevel level = resolveMachineLevel(player);
        if (!canStartRitual(level) || !hasRequiredRitualHealth(level, player)) return false;
        List<IngredientSpec> required = getRitualRequiredMaterials();
        if (required == null || required.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>(required.size());
        for (IngredientSpec spec : required) {
            ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
            if (s.isEmpty()) return false;
            materials.add(s);
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        try {
            if (tryStartRitualWithMaterials(player, materials)) return true;
        } catch (RuntimeException e) {
            recoverRitualInputs(level, player);
            throw e;
        }
        recoverRitualInputs(level, player);
        return false;
    }

    private boolean canStartRitual(ServerLevel level) {
        if (level == null || myPos == null || !level.isLoaded(myPos)
                || level.getBlockEntity(myPos) != brazier || !(brazier instanceof BrazierTileEntity tile)
                || tile.isRemoved() || !tile.getStack().isEmpty()) return false;
        if (ritualOutputId != null && (production == null || !(brazier instanceof NativeItemOutput hook)
                || hook.rsi$getOutputReceiver() != null)) return false;
        return readField(brazier, "ritual") == null && !readBool(brazier, "burning");
    }

    private boolean tryStartRitualWithMaterials(ServerPlayer player, List<ItemStack> materials) {
        for (ItemStack m : materials) uninstalledRitualInputs.add(m.copy());
        ServerLevel level = resolveMachineLevel(player);
        if (materials.isEmpty() || !canStartRitual(level) || !hasRequiredRitualHealth(level, player)) return false;
        if (!prepareRitualStructure(level, materials)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.eidolon.error.ritual_structure_mismatch"));
            return false;
        }
        return placeReagentAndStartRitual(level, materials.get(0), player);
    }

    private boolean prepareRitualStructure(ServerLevel level, List<ItemStack> materials) {
        List<IngredientSpec> required = getRitualRequiredMaterials();
        if (required == null || materials.size() != required.size()) return false;
        for (int i = 0; i < materials.size(); i++) {
            if (materials.get(i).getCount() != 1 || !IngredientMatcher.test(required.get(i).ingredient(), materials.get(i))) {
                return false;
            }
        }
        int[] index = {1};
        try {
            if (!placeRitualInputs(level, ritualIngredientList("pedestalItems"), materials, index, false)
                    || !placeRitualInputs(level, ritualIngredientList("focusItems"), materials, index, true)) {
                return false;
            }
            return matchesSelectedRitual(level, materials.get(0).copyWithCount(1));
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-Eidolon] Failed to populate ritual structure", e);
            return false;
        }
    }

    private boolean matchesSelectedRitual(ServerLevel level, ItemStack reagent) {
        BrazierTileEntity tile = (BrazierTileEntity) brazier;
        try {
            tile.setStack(reagent);
            return BrazierTileEntity.getRitualRecipes(level).stream()
                    .filter(c -> c.matches(tile, level)).findFirst()
                    .map(c -> c.getId().equals(recipe.getId())).orElse(false);
        } finally {
            if (tile.getStack() == reagent) tile.setStack(ItemStack.EMPTY);
        }
    }

    private boolean placeRitualInputs(ServerLevel level, @Nullable List<Ingredient> ingredients,
                                      List<ItemStack> materials, int[] index, boolean focus) throws Exception {
        if (ingredients == null || ingredients.isEmpty()) return true;
        List<?> providers = findRitualProviders(level, focus);
        Set<Object> used = new HashSet<>();
        for (Ingredient ing : ingredients) {
            if (ing == null || ing.isEmpty()) continue;
            if (index[0] >= materials.size()) return false;
            Object provider = findEmptyProvider(providers, used);
            if (provider == null) return false;
            int matIdx = index[0]++;
            ItemStack stack = materials.get(matIdx).copyWithCount(1);
            if (!IngredientMatcher.test(ing, stack)) return false;
            installedRitualInputs.add(new RitualInputSlot(provider, focus, stack));
            uninstalledRitualInputs.set(matIdx, ItemStack.EMPTY);
            writeRitualProvider(provider, focus, stack);
            used.add(provider);
        }
        return true;
    }

    private List<?> findRitualProviders(ServerLevel level, boolean focus) throws Exception {
        Class<?> providerCls = Class.forName(focus
                ? "elucent.eidolon.api.ritual.IRitualItemFocus" : "elucent.eidolon.api.ritual.IRitualItemProvider");
        AABB bounds = Ritual.getDefaultBounds(myPos);
        List<?> providers = Ritual.getTilesWithinAABB(providerCls, level, bounds);
        if (focus) return providers;
        Class<?> focusCls = Class.forName("elucent.eidolon.api.ritual.IRitualItemFocus");
        List<Object> nonFocus = new ArrayList<>();
        for (Object c : providers) if (!focusCls.isInstance(c)) nonFocus.add(c);
        return nonFocus;
    }

    @Nullable private static Object findEmptyProvider(List<?> providers, Set<Object> used) {
        for (Object p : providers) {
            if (used.contains(p)) continue;
            Object s = Reflect.call(Reflect.methodHandle(p.getClass(), "provide"), p);
            if (!(s instanceof ItemStack stack) || stack.isEmpty()) return p;
        }
        return null;
    }

    private static void writeRitualProvider(Object provider, boolean focus, ItemStack stack) {
        if (focus) {
            Reflect.callWithArgs(Reflect.methodHandle(provider.getClass(), "replace", ItemStack.class), provider, stack);
        } else {
            MethodHandle setStack = Reflect.methodHandle(provider.getClass(), "setStack", ItemStack.class);
            if (setStack != null) Reflect.callWithArgs(setStack, provider, stack);
            else {
                writeField(provider, "stack", stack);
                Reflect.call(Reflect.methodHandle(provider.getClass(), "sync"), provider);
            }
        }
        if (provider instanceof BlockEntity be) be.setChanged();
    }

    private boolean hasRequiredRitualHealth(ServerLevel level, ServerPlayer player) {
        Object h = readField(recipe, "healthRequirement");
        float required = h instanceof Number n ? n.floatValue() : 0f;
        if (required <= 0f) return true;
        AABB bounds = Ritual.getDefaultBounds(myPos);
        float available = 0f;
        for (Mob mob : level.getEntitiesOfClass(Mob.class, bounds, m -> !m.isInvulnerable())) available += mob.getHealth();
        for (Player p : level.getEntitiesOfClass(Player.class, bounds)) available += p.getHealth();
        if (available >= required) return true;
        CraftChatNotifier.sendError(player, Component.translatable("rsi.eidolon.error.insufficient_ritual_health", required, available));
        return false;
    }

    private boolean placeReagentAndStartRitual(ServerLevel level, ItemStack reagent, ServerPlayer player) {
        BrazierTileEntity tile = (BrazierTileEntity) brazier;
        try {
            installedReagent = reagent.copyWithCount(1);
            uninstalledRitualInputs.set(0, ItemStack.EMPTY);
            tile.setStack(installedReagent);
            tile.setChanged();
            if (ritualOutputId != null) {
                ritualReceiver = this::receiveRitualOutput;
                ((NativeItemOutput) brazier).rsi$setOutputReceiver(ritualReceiver);
            }
            ritualStarted = true;
            tile.startBurning(player, level, myPos);
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-Eidolon] Failed to start brazier ritual", e);
            return false;
        }
    }

    boolean receiveRitualOutput(Object active, ItemStack stack, boolean primary) {
        if (craftCompleted || !primary || !ritualOutputId.equals(active)
                || !ItemStack.isSameItem(stack, pendingResult) || !production.tryHold(stack)) return false;
        craftCompleted = true;
        return true;
    }

    private void recoverRitualInputs(@Nullable ServerLevel level, @Nullable ServerPlayer player) {
        releasePreparationResources();
        List<ItemStack> recovered = new ArrayList<>(uninstalledRitualInputs);
        uninstalledRitualInputs.clear();
        if (brazier instanceof BrazierTileEntity tile && isPresent(level, tile)) {
            boolean ownsReagent = !installedReagent.isEmpty() && tile.getStack() == installedReagent;
            Object active = readField(tile, "ritual");
            if (ritualStarted && (ownsReagent || (active instanceof Ritual r && ritualOutputId != null
                    && ritualOutputId.equals(r.getRegistryName())))) {
                Reflect.call(Reflect.methodHandle(tile.getClass(), "extinguish"), tile);
                tile.setChanged();
            }
            if (ownsReagent) { tile.setStack(ItemStack.EMPTY); recovered.add(installedReagent); }
        }
        for (RitualInputSlot slot : installedRitualInputs) {
            if (slot.provider instanceof BlockEntity tile && isPresent(level, tile)
                    && readField(slot.provider, "stack") == slot.stack) {
                writeRitualProvider(slot.provider, slot.focus, ItemStack.EMPTY);
                recovered.add(slot.stack);
            }
        }
        installedRitualInputs.clear();
        installedReagent = ItemStack.EMPTY;
        ritualStarted = false;
        settleFailureRecoveredInputs(recovered, player);
    }

    private static boolean isPresent(@Nullable ServerLevel level, BlockEntity tile) {
        return level != null && !tile.isRemoved() && level.hasChunkAt(tile.getBlockPos())
                && level.getBlockEntity(tile.getBlockPos()) == tile;
    }

    @Nullable private List<IngredientSpec> getRitualRequiredMaterials() {
        Object r = readField(recipe, "reagent");
        if (!(r instanceof Ingredient reagent) || reagent.isEmpty()) return null;
        List<IngredientSpec> res = new ArrayList<>();
        res.add(new IngredientSpec(reagent, 1));
        addSpecs(res, ritualIngredientList("pedestalItems"));
        addSpecs(res, ritualIngredientList("focusItems"));
        return res;
    }

    private static void addSpecs(List<IngredientSpec> out, @Nullable List<Ingredient> list) {
        if (list == null) return;
        for (Ingredient ing : list) if (ing != null && !ing.isEmpty()) out.add(new IngredientSpec(ing, 1));
    }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        if (isRitual) return getRitualRequiredMaterials();
        if (isWorktable) {
            List<Ingredient> core = worktableIngredients("getCore");
            if (core == null || core.isEmpty()) return null;
            List<IngredientSpec> specs = new ArrayList<>();
            addSpecs(specs, core);
            addSpecs(specs, worktableIngredients("getOuter"));
            return specs.isEmpty() ? null : specs;
        }
        List<StepInput> steps = collectSteps(recipe);
        if (steps.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (StepInput si : steps) addSpecs(specs, si.ingredients);
        return specs.isEmpty() ? null : specs;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!isRitual) return craftCompleted;
        if (be != brazier || !ritualStarted) return false;
        return ritualOutputId != null ? craftCompleted : readBool(be, "ritualDone");
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (!isRitual) return super.observeMachineCraft(level, be);
        if (be != brazier) return failObservation("brazier was replaced");
        if (isMachineCraftFinished(level, be)) return doneObservation();
        return readBool(be, "burning") ? workingObservation()
                : failObservation("brazier stopped without completing the ritual");
    }

    @Override public OperationOutputSource outputSource() {
        return p -> OperationOutputSource.Handoff.physical(takeResults(), outputContract());
    }

    private List<ItemStack> takeResults() {
        if (isRitual) return List.of();
        List<ItemStack> results = new ArrayList<>(pendingRemainders.size() + 1);
        if (pendingResult != null && !pendingResult.isEmpty()) results.add(pendingResult.copy());
        for (ItemStack rem : pendingRemainders) results.add(rem.copy());
        pendingResult = ItemStack.EMPTY;
        pendingRemainders.clear();
        craftCompleted = false;
        return List.copyOf(results);
    }

    @Override public void bindProduction(TaskOutputReception.Writer writer) { production = writer; }

    @Override public void releasePreparationResources() {
        if (brazier instanceof NativeItemOutput hook && ritualReceiver != null) hook.rsi$clearOutputReceiver(ritualReceiver);
        ritualReceiver = null;
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        if (isRitual) recoverRitualInputs(resolveMachineLevel(player), player);
    }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        if (isRitual) recoverRitualInputs(null, player);
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (isRitual) recoverRitualInputs(resolveMachineLevel(player), player);
        else refundAll();
        if (!isRitual && !isWorktable && crucible != null) {
            writeField(crucible, "steps", new ArrayList<>());
            crucible.setChanged();
        }
        clearLocalState();
    }

    @Override protected void clearVirtualState(ServerPlayer player) {
        if (isWorktable) { pendingResult = ItemStack.EMPTY; pendingRemainders.clear(); craftCompleted = false; }
    }

    @Override public void cleanup(@NotNull ServerPlayer player) {
        releasePreparationResources();
        ritualStarted = false; installedReagent = ItemStack.EMPTY;
        installedRitualInputs.clear(); uninstalledRitualInputs.clear();
        clearLocalState();
    }

    private void clearLocalState() {
        pendingResult = ItemStack.EMPTY; pendingRemainders.clear(); craftCompleted = false;
        resetInstantBatch(); resetState();
    }

    @Override public BlockPos getMachinePos() { return isWorktable ? null : myPos; }
    @Override public AABB getOutputCaptureRegion() { return null; }

    @Override public ExpectedProduction getExpectedProduction() {
        return isRitual && ritualOutputId != null && !pendingResult.isEmpty()
                ? new ExpectedProduction(pendingResult, pendingResult.getCount()) : null;
    }

    @Override public OutputContract outputContract() {
        ExpectedProduction exp = getExpectedProduction();
        return exp == null ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port("eidolon:brazier", null,
                        new ItemStack(exp.item().getItem()), exp.count(), OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    // ── Helpers & Plan warnings ─────────────────────────────────

    @SuppressWarnings("unchecked")
    private static List<StepInput> collectSteps(Recipe<?> recipe) {
        List<StepInput> out = new ArrayList<>();
        Object steps = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getSteps"), recipe);
        if (steps instanceof List<?> list) {
            for (Object step : list) {
                int stirs = readInt(step, "stirs", 0);
                Object matches = readField(step, "matches");
                if (matches instanceof List<?> ml) out.add(new StepInput(stirs, new ArrayList<>((List<Ingredient>) ml)));
            }
        }
        return out;
    }

    private boolean checkCrucibleWater() {
        if (crucible == null) return true;
        int req = readWaterAmountStatic(recipe);
        if (req <= 0 || EidolonWaterSupply.ensureWater(materialAccess(), crucible, req, storageEndpoint(), player)) return true;
        CraftChatNotifier.sendError(player, Component.translatable("rsi.eidolon.error.insufficient_water", readCurrentWaterAmount(), req));
        return false;
    }

    private int readCurrentWaterAmount() {
        Object tank = crucible == null ? null : readField(crucible, "tank");
        if (tank == null) return Integer.MAX_VALUE;
        Object amt = Reflect.call(Reflect.methodHandle(tank.getClass(), "getFluidAmount"), tank);
        if (amt instanceof Integer n) return n;
        Object fs = Reflect.callWithArgs(Reflect.methodHandle(tank.getClass(), "getFluidInTank", int.class), tank, 0);
        if (fs != null) {
            Object a = Reflect.call(Reflect.methodHandle(fs.getClass(), "getAmount"), fs);
            if (a instanceof Integer n) return n;
        }
        return readInt(tank, "amount", Integer.MAX_VALUE);
    }

    private void refundAll() {
        ExtractionLedger active = usingSharedLedger && sharedLedger != null ? sharedLedger : ledger;
        if (active != null && active.isCommitted()) active.refundCommittedToEndpoint(storageEndpoint(), player);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        boolean crucibleRec = isInstance(EidolonReflection.crucibleRecipeClass, recipe);
        boolean ritualRec = isInstance(EidolonReflection.ritualRecipeClass, recipe);
        if (!crucibleRec && !ritualRec) return warnings;

        BlockEntity be = null;
        if (dim != null && pos != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
            if (level != null && level.isLoaded(pos)) be = level.getBlockEntity(pos);
        }
        if (crucibleRec) {
            int water = readWaterAmountStatic(recipe);
            if (water > 0) warnings.add(Component.translatable("rsi.eidolon.warn.water_required", water));
            warnings.add(Component.translatable("rsi.eidolon.warn.boiling_required"));
            if (isInstance(EidolonReflection.crucibleTileEntityClass, be)) {
                if (!readBool(be, "hasWater")) warnings.add(Component.translatable("rsi.eidolon.warn.needs_water_fill"));
                if (!EidolonWaterSupply.isHeated(be)) warnings.add(Component.translatable("rsi.eidolon.warn.needs_heat"));
            }
        }
        if (ritualRec) {
            Object pi = readField(recipe, "pedestalItems");
            if (pi instanceof List<?> list && !list.isEmpty()) {
                warnings.add(Component.translatable("rsi.eidolon.warn.pedestal_items", list.size()));
            }
            warnings.add(Component.translatable("rsi.eidolon.warn.needs_focus"));
            if (isInstance(EidolonReflection.brazierTileEntityClass, be) && readBool(be, "burning")) {
                warnings.add(Component.translatable("rsi.eidolon.error.ritual_busy"));
            }
        }
        return warnings;
    }

    static int readWaterAmountStatic(Recipe<?> recipe) {
        Object v = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getWaterAmount"), recipe);
        if (v == null) v = readField(recipe, "waterAmount");
        if (v == null) v = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getWater"), recipe);
        return v instanceof Integer n ? n : 1000;
    }

    @Nullable private List<Ingredient> worktableIngredients(String getter) {
        Object v = Reflect.call(Reflect.methodHandle(recipe.getClass(), getter), recipe);
        return v instanceof Ingredient[] arr ? Arrays.asList(arr) : null;
    }

    @SuppressWarnings("unchecked")
    @Nullable private List<Ingredient> ritualIngredientList(String field) {
        Object v = readField(recipe, field);
        return v instanceof List<?> list ? (List<Ingredient>) list : null;
    }

    private static boolean isInstance(@Nullable Class<?> cls, @Nullable Object obj) {
        return cls != null && obj != null && cls.isInstance(obj);
    }

    @Nullable private static Object readField(@Nullable Object target, String field) {
        return target == null ? null : Reflect.read(Reflect.getterHandle(target.getClass(), field), target);
    }

    private static boolean readBool(@Nullable Object target, String field) {
        return Boolean.TRUE.equals(readField(target, field));
    }

    private static int readInt(@Nullable Object target, String field, int fallback) {
        Object v = readField(target, field);
        return v instanceof Number n ? n.intValue() : fallback;
    }

    private static void writeField(@Nullable Object target, String field, Object value) {
        if (target == null) return;
        Reflect.write(Reflect.setterHandle(target.getClass(), field), target, value);
    }

    private record RitualInputSlot(Object provider, boolean focus, ItemStack stack) {}
    private record StepInput(int stirs, List<Ingredient> ingredients) {}
}
