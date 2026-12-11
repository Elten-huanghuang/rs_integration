package com.huanghuang.rsintegration.mods.wizardsreborn;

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
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.recipe.ReflectiveRecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.DrivenMachineDelegate;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery.Input;
import com.huanghuang.rsintegration.mixin.wizardsreborn.accessor.ArcaneIteratorBlockEntityAccessor;
import com.huanghuang.rsintegration.mixin.wizardsreborn.accessor.ArcaneWorkbenchBlockEntityAccessor;
import com.huanghuang.rsintegration.mixin.wizardsreborn.accessor.CrystalBlockEntityAccessor;
import com.huanghuang.rsintegration.mixin.wizardsreborn.accessor.WissenCrystallizerBlockEntityAccessor;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.WRReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.huanghuang.rsintegration.mods.wizardsreborn.WRContainerHelper.*;

/** Wizard's Reborn batch delegate: Wissen Crystallizer, Arcane Workbench, Arcane Iterator, Crystal Ritual. */
public final class WRBatchDelegate extends DrivenMachineDelegate {

    enum MachineType { WISSEN_CRYSTALLIZER, ARCANE_ITERATOR, ARCANE_WORKBENCH, CRYSTAL_RITUAL, UNKNOWN }

    private static final int MAX_WAIT_TICKS = 7200;
    private static final int STALL_THRESHOLD = 100;

    @Nullable private TaskOutputReception.Writer production;
    private boolean nativeCrystalOutput;

    private ServerPlayer player;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Object be;
    private MachineType machineType = MachineType.UNKNOWN;
    private Recipe<?> recipe;
    private List<Integer> filledSlotIndices;
    private List<Object> filledPedestals;
    private List<?> pedestalRefs;
    private Map<Integer, ItemStack> placedInputs;
    private Map<Object, ItemStack> placedPedestalItems;
    private int waitTicks;
    private boolean craftStarted;
    private boolean iteratorCraftProcessing;
    private int lastCraftProgress = -1;
    private int stallTicks;
    private int insufficientWissenCurrent = -1;
    private int insufficientWissenRequired = -1;
    private int insufficientXpCurrent = -1;
    private int insufficientXpRequired = -1;
    private int insufficientPedestalsAvailable = -1;
    private int insufficientPedestalsRequired = -1;

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (validateAndInit(player, recipeId, dim, pos)) return PreparationResult.ready();
        if (insufficientPedestalsRequired > 0 && insufficientPedestalsAvailable < insufficientPedestalsRequired) {
            int have = Math.max(0, insufficientPedestalsAvailable);
            return PreparationResult.fatal("Insufficient Arcane Iterator pedestals (have " + have + ", need " + insufficientPedestalsRequired + ")",
                    Component.translatable("rsi.wr.error.pedestals_insufficient", insufficientPedestalsRequired, have));
        }
        if (insufficientWissenRequired > 0 && insufficientWissenCurrent < insufficientWissenRequired) {
            return waitingForWissen(insufficientWissenCurrent, insufficientWissenRequired);
        }
        if (insufficientXpRequired > 0 && insufficientXpCurrent < insufficientXpRequired) {
            return waitingForExperience(insufficientXpCurrent, insufficientXpRequired);
        }
        return PreparationResult.retry("WR machine is temporarily unavailable");
    }

    static PreparationResult waitingForWissen(int current, int required) {
        String cur = String.format("%,d", Math.max(0, current));
        String req = String.format("%,d", Math.max(0, required));
        return PreparationResult.waiting("Insufficient Wissen energy (have " + cur + ", need " + req + ")",
                Component.translatable("rsi.wr.info.waiting_wissen", cur, req));
    }

    static PreparationResult waitingForExperience(int current, int required) {
        return PreparationResult.waiting("Insufficient XP levels (have " + Math.max(0, current) + ", need " + Math.max(0, required) + ")",
                Component.translatable("rsi.wr.info.waiting_xp", Math.max(0, current), Math.max(0, required)));
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.machineType = MachineType.UNKNOWN; this.be = null; this.recipe = null; this.pedestalRefs = null;
        this.waitTicks = 0; this.craftStarted = false; this.iteratorCraftProcessing = false;
        this.lastCraftProgress = -1; this.stallTicks = 0; this.nativeCrystalOutput = false;
        this.filledSlotIndices = null; this.filledPedestals = null;
        this.placedInputs = null; this.placedPedestalItems = null;
        this.insufficientWissenCurrent = -1; this.insufficientWissenRequired = -1;
        this.insufficientXpCurrent = -1; this.insufficientXpRequired = -1;
        this.insufficientPedestalsAvailable = -1; this.insufficientPedestalsRequired = -1;

        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) { CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found")); return false; }
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        if (!level.isLoaded(pos)) { CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded")); return false; }

        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null) return false;
        this.be = blockEntity;

        if (isInst(WRReflection.wissenCrystallizerBEClass, be)) machineType = MachineType.WISSEN_CRYSTALLIZER;
        else if (isInst(WRReflection.arcaneIteratorBEClass, be)) machineType = MachineType.ARCANE_ITERATOR;
        else if (isInst(WRReflection.arcaneWorkbenchBEClass, be)) machineType = MachineType.ARCANE_WORKBENCH;
        else if (isInst(WRReflection.crystalRitualBEClass, be)) machineType = MachineType.CRYSTAL_RITUAL;
        else return false;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        MachineType expected = expectedMachineType(recipeId, found.getClass());
        if (expected != MachineType.UNKNOWN && expected != machineType) return false;

        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        if (!validateIdle(player, level)) return false;

        if (machineType == MachineType.ARCANE_ITERATOR) {
            List<Ingredient> ings = ReflectiveRecipeIngredients.extractIngredients(recipe);
            if (ings != null && !ings.isEmpty()) {
                int avail = pedestalRefs != null ? pedestalRefs.size() : 0;
                if (!hasIteratorPedestalCapacity(ings.size(), avail)) {
                    this.insufficientPedestalsRequired = ings.size();
                    this.insufficientPedestalsAvailable = avail;
                    return false;
                }
            }
        }
        return checkWissen();
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer online) {
        if (online != null) this.player = online;
        return craftStarted || (this.player != null && checkWissen());
    }

    static MachineType expectedMachineType(ResourceLocation recipeId) {
        String path = recipeId.getPath();
        int slash = path.indexOf('/');
        if (slash <= 0) return MachineType.UNKNOWN;
        String sub = path.substring(0, slash).toLowerCase(Locale.ROOT);
        if (sub.contains("crystallizer") || sub.contains("focus")) return MachineType.WISSEN_CRYSTALLIZER;
        if (sub.contains("workbench")) return MachineType.ARCANE_WORKBENCH;
        if (sub.contains("iterator")) return MachineType.ARCANE_ITERATOR;
        if (sub.contains("crystal")) return MachineType.CRYSTAL_RITUAL;
        return MachineType.UNKNOWN;
    }

    static MachineType expectedMachineType(ResourceLocation recipeId, @Nullable Class<?> recipeClass) {
        for (Class<?> c = recipeClass; c != null && c != Object.class; c = c.getSuperclass()) {
            MachineType m = expectedMachineTypeFromClassName(c.getSimpleName());
            if (m != MachineType.UNKNOWN) return m;
        }
        return expectedMachineType(recipeId);
    }

    static MachineType expectedMachineTypeFromClassName(@Nullable String className) {
        if (className == null) return MachineType.UNKNOWN;
        String n = className.toLowerCase(Locale.ROOT);
        if (n.endsWith("wissencrystallizerrecipe")) return MachineType.WISSEN_CRYSTALLIZER;
        if (n.endsWith("arcaneworkbenchrecipe")) return MachineType.ARCANE_WORKBENCH;
        if (n.endsWith("arcaneiteratorrecipe") || n.endsWith("crystalritualrecipe")) return MachineType.ARCANE_ITERATOR;
        if (n.endsWith("crystalinfusionrecipe")) return MachineType.CRYSTAL_RITUAL;
        return MachineType.UNKNOWN;
    }

    static boolean hasIteratorPedestalCapacity(int requiredIngredients, int availablePedestals) {
        return requiredIngredients > 0 && availablePedestals >= requiredIngredients;
    }

    private boolean validateIdle(ServerPlayer player, ServerLevel level) {
        if (machineType != MachineType.ARCANE_ITERATOR && isMachineCrafting()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.machine_busy"));
            return false;
        }
        return switch (machineType) {
            case WISSEN_CRYSTALLIZER -> {
                int size = getContainerSize(be);
                if (size < 0) yield false;
                for (int i = 0; i < size; i++) {
                    if (!getContainerItem(be, i).isEmpty()) {
                        CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.machine_busy"));
                        yield false;
                    }
                }
                yield true;
            }
            case ARCANE_ITERATOR -> {
                if (isIteratorCraftRunning()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.machine_busy"));
                    yield false;
                }
                pedestalRefs = getIteratorPedestals();
                if (pedestalRefs == null) yield false;
                for (Object ped : pedestalRefs) {
                    ItemStack stack = getContainerItem(ped, 0);
                    if (!stack.isEmpty()) {
                        setContainerItem(ped, 0, ItemStack.EMPTY);
                        syncBlockEntity(ped);
                        returnItem(stack.copy());
                    }
                }
                yield true;
            }
            case ARCANE_WORKBENCH -> {
                ItemStackHandler handler = getWorkbenchItemHandler(be);
                if (handler == null) yield false;
                for (int i = 0; i < handler.getSlots() - 1; i++) {
                    if (!handler.getStackInSlot(i).isEmpty()) {
                        CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.workbench_not_empty", i));
                        yield false;
                    }
                }
                yield true;
            }
            case CRYSTAL_RITUAL -> validateCrystalSetup(player, level);
            default -> false;
        };
    }

    private boolean isMachineCrafting() {
        if (be == null) return false;
        if (be instanceof ArcaneWorkbenchBlockEntityAccessor a) return a.rsi$isCraftStarted() || a.rsi$getWissenInCraft() > 0;
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) return a.rsi$isCraftStarted() || a.rsi$getWissenInCraft() > 0;
        if (be instanceof WissenCrystallizerBlockEntityAccessor a) return a.rsi$isCraftStarted() || a.rsi$getWissenInCraft() > 0;
        for (String name : new String[]{"startCraft", "isCrafting", "crafting", "active", "workStarted"}) {
            if (Boolean.TRUE.equals(Reflect.read(Reflect.getterHandle(be.getClass(), name), be))) return true;
        }
        for (String name : new String[]{"wissenInCraft", "craftTick", "progress", "craftTime", "craftTimer"}) {
            if (Reflect.readInt(Reflect.getterHandle(be.getClass(), name), be, 0) > 0) return true;
        }
        return false;
    }

    private boolean validateCrystalSetup(ServerPlayer player, ServerLevel level) {
        if (isCrystalRitualRunning()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.ritual_already_running"));
            return false;
        }
        int cd = be instanceof CrystalBlockEntityAccessor a ? a.rsi$getCooldown()
                : Reflect.readInt(Reflect.getterHandle(be.getClass(), "cooldown"), be, 0);
        if (cd > 0) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.crystal_cooldown"));
            return false;
        }
        Object crystalItem = Reflect.call(Reflect.methodHandle(be.getClass(), "getCrystalItem"), be);
        if (!(crystalItem instanceof ItemStack cs) || cs.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.crystal_ritual_no_crystal"));
            return false;
        }
        BlockEntity below = level.getBlockEntity(myPos.below());
        if (!isInst(WRReflection.runicPedestalBEClass, below)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.runic_pedestal_missing"));
            return false;
        }
        Object hasPlate = Reflect.call(Reflect.methodHandle(below.getClass(), "hasRunicPlate"), below);
        if (Boolean.FALSE.equals(hasPlate)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.no_runic_plate"));
            return false;
        }
        Object ritual = Reflect.call(Reflect.methodHandle(below.getClass(), "getCrystalRitual"), below);
        if (ritual == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.ritual_id_mismatch"));
            return false;
        }
        nativeCrystalOutput = be instanceof WRCrystalOutputHook && ritual instanceof WRCrystalOutputHook.NativeInfusion;
        Object id = Reflect.call(Reflect.methodHandle(ritual.getClass(), "getId"), ritual);
        if (id != null && !"wizards_reborn:crystal_infusion".equals(id)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.ritual_id_mismatch"));
            return false;
        }
        // Best-effort recover stale crystal pedestals
        List<?> pedestals = findCrystalPedestals(level, ritual);
        if (pedestals != null) {
            for (Object p : pedestals) {
                ItemStack s = getContainerItem(p, 0);
                if (!s.isEmpty()) { setContainerItem(p, 0, ItemStack.EMPTY); syncBlockEntity(p); returnItem(s.copy()); }
            }
        }
        return true;
    }

    @Nullable private List<?> findCrystalPedestals(ServerLevel level, Object ritual) {
        Object area = Reflect.callWithArgs(Reflect.methodHandle(ritual.getClass(), "getArea", be.getClass()), ritual, be);
        if (area == null || WRReflection.crystalRitualClass == null || WRReflection.ritualAreaClass == null) return null;
        Object res = Reflect.callWithArgs(Reflect.methodHandle(WRReflection.crystalRitualClass, "getPedestalsWithArea",
                Level.class, BlockPos.class, WRReflection.ritualAreaClass), null, level, myPos, area);
        return res instanceof List<?> list ? list : null;
    }

    // ── Execution: private-ledger and shared-ledger unified ─────

    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }
    @Override public boolean requiresPrivateLedgerGraphDispatch() { return machineType == MachineType.ARCANE_ITERATOR; }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null || machineType == MachineType.ARCANE_ITERATOR) return null;
        List<Ingredient> ings = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (ings == null || ings.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(ings.size());
        for (Ingredient ing : ings) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        return specs.isEmpty() ? null : specs;
    }

    private boolean verifyLiveMachine(ServerPlayer player) {
        if (myPos != null && resolveMachineLevel(player).isLoaded(myPos)) {
            BlockEntity cur = resolveMachineLevel(player).getBlockEntity(myPos);
            if (cur == null || cur.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.usingSharedLedger = false;
        this.filledSlotIndices = new ArrayList<>();
        this.filledPedestals = new ArrayList<>();
        this.waitTicks = 0;

        if (!verifyLiveMachine(player)) return false;
        List<Ingredient> ingredients = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (ingredients == null || ingredients.isEmpty()) return false;

        boolean ok = switch (machineType) {
            case WISSEN_CRYSTALLIZER -> startSingleCrystallizer(player, ingredients);
            case ARCANE_ITERATOR -> startSingleIterator(player, ingredients);
            case ARCANE_WORKBENCH -> startSingleWorkbench(player, ingredients);
            case CRYSTAL_RITUAL -> startSingleCrystal(player, ingredients);
            default -> false;
        };
        if (!ok) ledger = null;
        return ok;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        this.filledSlotIndices = new ArrayList<>();
        this.filledPedestals = new ArrayList<>();
        this.waitTicks = 0;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        if (!verifyLiveMachine(player)) return false;

        boolean ok = switch (machineType) {
            case WISSEN_CRYSTALLIZER -> startWissenWithMaterials(player, materials);
            case ARCANE_ITERATOR -> startIteratorWithMaterials(player, materials);
            case ARCANE_WORKBENCH -> startWorkbenchWithMaterials(player, materials);
            case CRYSTAL_RITUAL -> startCrystalRitualWithMaterials(player, materials);
            default -> false;
        };
        if (!ok && !craftStarted && sharedLedger != null && sharedLedger.isCommitted()) {
            sharedLedger.refundCommittedToEndpoint(storageEndpoint(), player);
        }
        return ok;
    }

    private boolean startSingleCrystallizer(ServerPlayer player, List<Ingredient> ings) {
        int totalSlots = getContainerSize(be);
        if (totalSlots <= 0 || ings.size() > totalSlots) return false;
        List<ItemStack> templates = new ArrayList<>(ings.size());
        for (int i = 0; i < ings.size(); i++) {
            Ingredient ing = ings.get(i);
            if (ing.getItems().length == 0) { templates.add(ItemStack.EMPTY); continue; }
            ItemStack existing = getContainerItem(be, i);
            if (!existing.isEmpty()) { if (ing.test(existing)) { templates.add(ItemStack.EMPTY); continue; } return false; }
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) return false;
            templates.add(taken);
            filledSlotIndices.add(i);
        }
        if (!checkWissen() || !ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        this.placedInputs = new HashMap<>();
        for (int i = 0; i < templates.size(); i++) {
            ItemStack s = templates.get(i);
            if (!s.isEmpty()) { setContainerItem(be, i, s); placedInputs.put(i, s.copy()); }
        }
        return activateWandOrRollback(() -> clearFilledSlots(!usingSharedLedger));
    }

    private boolean startWissenWithMaterials(ServerPlayer player, List<ItemStack> materials) {
        if (!checkWissen()) return false;
        int totalSlots = getContainerSize(be);
        if (totalSlots <= 0) { CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found")); return false; }
        if (materials.size() > totalSlots) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.slots_insufficient", materials.size(), totalSlots));
            return false;
        }
        this.placedInputs = new HashMap<>();
        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (stack.isEmpty()) continue;
            ItemStack existing = getContainerItem(be, i);
            if (!existing.isEmpty()) {
                if (ItemStack.isSameItemSameTags(stack, existing)) continue;
                CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.slot_occupied", i, existing.getDisplayName().getString()));
                return false;
            }
            setContainerItem(be, i, stack);
            filledSlotIndices.add(i);
            placedInputs.put(i, stack.copy());
        }
        return activateWandOrRollback(() -> clearFilledSlots(!usingSharedLedger));
    }

    private boolean startSingleIterator(ServerPlayer player, List<Ingredient> ings) {
        List<?> pedestals = getIteratorPedestals();
        if (pedestals == null || ings.isEmpty()) return false;
        this.pedestalRefs = pedestals;
        if (!hasIteratorPedestalCapacity(ings.size(), pedestals.size())) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.pedestals_insufficient", ings.size(), pedestals.size()));
            return false;
        }
        Ingredient center = iteratorCenterIngredient(ings.get(0));
        if (center.isEmpty() && WRRecipeHandler.firstIteratorLevel(recipe) > 0) return false;
        List<ItemStack> templates = new ArrayList<>(ings.size());
        for (int i = 0; i < ings.size(); i++) {
            Ingredient ing = i == 0 ? center : ings.get(i);
            if (ing.getItems().length == 0) { templates.add(ItemStack.EMPTY); continue; }
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) return false;
            templates.add(taken);
        }
        if (!checkWissen() || !ledger.commitToEndpoint(storageEndpoint(), player)) return false;

        OperationInputRecovery recovery = new OperationInputRecovery();
        this.placedPedestalItems = new HashMap<>();
        this.filledPedestals = new ArrayList<>();
        if (!placeIteratorInputs(pedestals, templates, recovery) || !startIteratorRun()) {
            ledger.retainCommittedRefunds(recovery.recover(resolveMachineLevel(player)));
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
            filledPedestals.clear();
            return false;
        }
        ledger.reset();
        craftStarted = true;
        return true;
    }

    private boolean startIteratorWithMaterials(ServerPlayer player, List<ItemStack> materials) {
        if (WRRecipeHandler.firstIteratorLevel(recipe) > 0) {
            Ingredient center = iteratorCenterIngredient(Ingredient.EMPTY);
            if (center.isEmpty() || materials.isEmpty() || !center.test(materials.get(0))) return false;
        }
        if (!checkWissen()) return false;
        List<?> pedestals = getIteratorPedestals();
        if (pedestals == null || pedestals.size() < materials.size()) return false;
        this.pedestalRefs = pedestals;
        this.placedPedestalItems = new HashMap<>();
        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (stack.isEmpty()) continue;
            Object ped = pedestals.get(i);
            ItemStack existing = getContainerItem(ped, 0);
            if (!existing.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, existing.copy());
            setContainerItem(ped, 0, stack);
            filledPedestals.add(ped);
            placedPedestalItems.put(ped, stack.copy());
            syncBlockEntity(ped);
        }
        if (!startIteratorRun()) { clearFilledPedestals(!usingSharedLedger); return false; }
        craftStarted = true;
        return true;
    }

    private boolean startSingleWorkbench(ServerPlayer player, List<Ingredient> ings) {
        ItemStackHandler handler = getWorkbenchItemHandler(be);
        if (handler == null || ings.size() > handler.getSlots()) return false;
        List<ItemStack> templates = new ArrayList<>(ings.size());
        for (int i = 0; i < ings.size(); i++) {
            Ingredient ing = ings.get(i);
            if (ing.getItems().length == 0) { templates.add(ItemStack.EMPTY); continue; }
            ItemStack existing = handler.getStackInSlot(i);
            if (!existing.isEmpty()) { if (ing.test(existing)) { templates.add(ItemStack.EMPTY); continue; } return false; }
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) return false;
            templates.add(taken);
            filledSlotIndices.add(i);
        }
        if (!checkWissen() || !ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        for (int i = 0; i < templates.size(); i++) {
            if (!templates.get(i).isEmpty()) handler.setStackInSlot(i, templates.get(i));
        }
        return activateWandOrRollback(() -> clearFilledSlotsForHandler(handler, !usingSharedLedger));
    }

    private boolean startWorkbenchWithMaterials(ServerPlayer player, List<ItemStack> materials) {
        if (!checkWissen()) return false;
        ItemStackHandler handler = getWorkbenchItemHandler(be);
        List<Ingredient> ings = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (handler == null || ings == null) return false;
        int matIdx = 0;
        for (int slot = 0; slot < ings.size() && matIdx < materials.size(); slot++) {
            if (ings.get(slot).isEmpty()) continue;
            ItemStack stack = materials.get(matIdx++);
            if (stack.isEmpty()) continue;
            ItemStack existing = handler.getStackInSlot(slot);
            if (!existing.isEmpty()) { if (ItemStack.isSameItemSameTags(stack, existing)) continue; return false; }
            handler.setStackInSlot(slot, stack);
            filledSlotIndices.add(slot);
        }
        return activateWandOrRollback(() -> clearFilledSlotsForHandler(handler, !usingSharedLedger));
    }

    private boolean startSingleCrystal(ServerPlayer player, List<Ingredient> ings) {
        List<?> pedestals = resolveCrystalPedestals(player);
        if (pedestals == null || pedestals.size() < ings.size()) return false;
        int pedOffset = pedestals.size() - ings.size();
        List<ItemStack> templates = new ArrayList<>(ings.size());
        for (int i = 0; i < ings.size(); i++) {
            Ingredient ing = ings.get(i);
            if (ing.getItems().length == 0) { templates.add(ItemStack.EMPTY); continue; }
            ItemStack existing = getContainerItem(pedestals.get(i + pedOffset), 0);
            if (!existing.isEmpty() && ing.test(existing)) { templates.add(ItemStack.EMPTY); continue; }
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) return false;
            templates.add(taken);
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        return placeCrystalPedestalsAndStart(player, pedestals, pedOffset, templates);
    }

    private boolean startCrystalRitualWithMaterials(ServerPlayer player, List<ItemStack> materials) {
        List<?> pedestals = resolveCrystalPedestals(player);
        List<Ingredient> ings = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (pedestals == null || ings == null || pedestals.size() < ings.size()) return false;
        int pedOffset = pedestals.size() - ings.size();
        List<ItemStack> expanded = new ArrayList<>(ings.size());
        int matIdx = 0;
        for (Ingredient ing : ings) {
            expanded.add(ing.isEmpty() || matIdx >= materials.size() ? ItemStack.EMPTY : materials.get(matIdx++));
        }
        return placeCrystalPedestalsAndStart(player, pedestals, pedOffset, expanded);
    }

    @Nullable private List<?> resolveCrystalPedestals(ServerPlayer player) {
        Object ritual = Reflect.read(Reflect.getterHandle(recipe.getClass(), "ritual"), recipe);
        if (ritual == null) ritual = Reflect.call(Reflect.methodHandle(be.getClass(), "getCrystalRitual"), be);
        return ritual == null ? null : findCrystalPedestals(resolveMachineLevel(player), ritual);
    }

    private boolean placeCrystalPedestalsAndStart(ServerPlayer player, List<?> pedestals, int pedOffset, List<ItemStack> stacks) {
        this.pedestalRefs = pedestals;
        this.placedPedestalItems = new HashMap<>();
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack s = stacks.get(i);
            if (s.isEmpty()) continue;
            Object ped = pedestals.get(i + pedOffset);
            ItemStack existing = getContainerItem(ped, 0);
            if (!existing.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, existing.copy());
            setContainerItem(ped, 0, s);
            filledPedestals.add(ped);
            placedPedestalItems.put(ped, s.copy());
            syncBlockEntity(ped);
        }
        craftStarted = true;
        armCrystalOutput();
        if (!invokeWissenWandFunction(be)) {
            clearCrystalOutput();
            clearFilledPedestals(!usingSharedLedger);
            return false;
        }
        syncBlockEntity(be);
        return true;
    }

    private boolean activateWandOrRollback(Runnable onFailure) {
        craftStarted = true;
        try {
            if (!invokeWissenWandFunction(be)) throw new IllegalStateException("wissenWandFunction unavailable");
            syncBlockEntity(be);
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-Batch-WR] wissenWandFunction failed, rolling back", e);
            onFailure.run();
            return false;
        }
    }

    private Ingredient iteratorCenterIngredient(Ingredient original) {
        return WRRecipeHandler.firstIteratorLevel(recipe) <= 0 ? original
                : WRIteratorTarget.center(recipe, WRRecipeHandler.exactTargetLevel(recipe, getTargetOutput()));
    }

    private boolean placeIteratorInputs(List<?> pedestals, List<ItemStack> stacks, OperationInputRecovery recovery) {
        List<Input> inputs = new ArrayList<>(stacks.size());
        for (ItemStack s : stacks) inputs.add(recovery.hold(s));
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            if (!(pedestals.get(i) instanceof BlockEntity ped) || !placeIteratorInput(ped, player, stack, inputs.get(i))) {
                return false;
            }
            filledPedestals.add(ped);
            placedPedestalItems.put(ped, stack.copy());
            syncBlockEntity(ped);
        }
        return true;
    }

    static boolean placeIteratorInput(BlockEntity pedestal, ServerPlayer player, ItemStack stack, Input input) {
        SimpleContainer inv = getLiveSimpleContainer(pedestal);
        if (inv == null || inv.getContainerSize() == 0) return false;
        ItemStack existing = inv.removeItem(0, inv.getItem(0).getCount());
        if (!existing.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, existing);
        input.place(pedestal, inv, 0);
        inv.setItem(0, stack.copy());
        pedestal.setChanged();
        ItemStack current = inv.getItem(0);
        return current.getCount() == stack.getCount() && MaterialMatcher.equivalentRuntimeFragment(current, stack);
    }

    private boolean startIteratorRun() {
        iteratorCraftProcessing = false;
        if (!invokeWissenWandFunction(be)) return false;
        try { syncBlockEntity(be); } catch (RuntimeException ignored) { }
        return true;
    }

    // ── Progress observation & collection ───────────────────────

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (!craftStarted) return false;
        if (++waitTicks > MAX_WAIT_TICKS) return true;
        return switch (machineType) {
            case WISSEN_CRYSTALLIZER -> {
                if (placedInputs != null) {
                    for (var e : placedInputs.entrySet()) {
                        ItemStack cur = getContainerItem(be, e.getKey());
                        if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, e.getValue())) yield false;
                    }
                    yield true;
                }
                for (int idx : filledSlotIndices) if (!getContainerItem(be, idx).isEmpty()) yield false;
                yield true;
            }
            case ARCANE_WORKBENCH -> {
                ItemStackHandler out = getWorkbenchOutputHandler(be);
                yield (out != null && !out.getStackInSlot(0).isEmpty()) || (!isMachineCrafting() && waitTicks > 40);
            }
            case ARCANE_ITERATOR -> {
                for (Object ped : filledPedestals) syncBlockEntity(ped);
                if (isIteratorCraftRunning()) {
                    iteratorCraftProcessing = true;
                    int progress = readIteratorProgress();
                    if (progress == lastCraftProgress) {
                        if (++stallTicks > STALL_THRESHOLD) yield true;
                    } else { lastCraftProgress = progress; stallTicks = 0; }
                    yield false;
                }
                yield iteratorCraftProcessing;
            }
            case CRYSTAL_RITUAL -> {
                for (Object ped : filledPedestals) syncBlockEntity(ped);
                if (placedPedestalItems != null) {
                    for (var e : placedPedestalItems.entrySet()) {
                        ItemStack cur = getContainerItem(e.getKey(), 0);
                        if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, e.getValue())) yield false;
                    }
                } else {
                    for (Object ped : filledPedestals) if (!getContainerItem(ped, 0).isEmpty()) yield false;
                }
                yield !isCrystalRitualRunning();
            }
            default -> false;
        };
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }
    @Override public void bindProduction(TaskOutputReception.Writer writer) { production = writer; }

    @Override public OutputContract outputContract() {
        if (!nativeCrystalOutput) return OutputContract.none();
        ItemStack expected = getExpectedOutput();
        return expected == null ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port("wizards_reborn:crystal_infusion:output", null,
                        expected, expected.getCount(), OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    void armCrystalOutput() {
        if (!nativeCrystalOutput || production == null || !(be instanceof WRCrystalOutputHook hook)) return;
        ItemStack expected = getExpectedOutput();
        if (expected == null) return;
        var decl = MaterialKey.of(expected);
        TaskOutputReception.Writer receiver = production;
        hook.rsi$setCrystalOutputReceiver(actual -> MaterialMatcher.matchesOutputDeclaration(decl, actual) && receiver.tryHold(actual));
    }

    private void clearCrystalOutput() {
        if (nativeCrystalOutput && be instanceof WRCrystalOutputHook hook) hook.rsi$setCrystalOutputReceiver(null);
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) { clearCrystalOutput(); }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) { clearCrystalOutput(); }

    @SuppressWarnings("unchecked")
    private ItemStack takeResult(ServerPlayer player) {
        ItemStack fromMachine = ItemStack.EMPTY;
        switch (machineType) {
            case WISSEN_CRYSTALLIZER -> {
                int size = getContainerSize(be);
                for (int i = 0; i < size; i++) {
                    ItemStack stack = getContainerItem(be, i);
                    if (stack.isEmpty()) continue;
                    ItemStack orig = placedInputs == null ? null : placedInputs.get(i);
                    if (orig != null && ItemStack.isSameItemSameTags(stack, orig)) continue;
                    setContainerItem(be, i, ItemStack.EMPTY);
                    if (fromMachine.isEmpty()) fromMachine = stack;
                    else if (ItemStack.isSameItemSameTags(stack, fromMachine)) fromMachine.grow(stack.getCount());
                    else returnItem(stack);
                }
            }
            case ARCANE_ITERATOR -> {
                ItemStack expectedOut = ModRecipeHandlers.tryGetUncachedResultItem(recipe, player.serverLevel().registryAccess());
                Object mainPed = getIteratorMainPedestal();
                if (mainPed != null) {
                    ItemStack mainStack = getContainerItem(mainPed, 0);
                    if (!mainStack.isEmpty()) {
                        setContainerItem(mainPed, 0, ItemStack.EMPTY);
                        syncBlockEntity(mainPed);
                        fromMachine = mainStack;
                    }
                }
                if (fromMachine.isEmpty() && pedestalRefs != null) {
                    for (Object ped : pedestalRefs) {
                        ItemStack stack = getContainerItem(ped, 0);
                        if (stack.isEmpty()) continue;
                        if (placedPedestalItems != null) {
                            ItemStack orig = placedPedestalItems.get(ped);
                            if (orig != null && ItemStack.isSameItemSameTags(stack, orig)) continue;
                        } else if (filledPedestals != null && filledPedestals.contains(ped)) continue;
                        if (!expectedOut.isEmpty() && !ItemStack.isSameItem(stack, expectedOut)) continue;
                        setContainerItem(ped, 0, ItemStack.EMPTY);
                        syncBlockEntity(ped);
                        if (fromMachine.isEmpty()) fromMachine = stack; else returnItem(stack);
                    }
                }
                if (fromMachine.isEmpty()) fromMachine = collectItemsResult(false);
                if (fromMachine.isEmpty()) {
                    ItemStack res = getContainerItem(be, 0);
                    if (!res.isEmpty()) { setContainerItem(be, 0, ItemStack.EMPTY); fromMachine = res; }
                }
            }
            case ARCANE_WORKBENCH -> {
                ItemStackHandler out = getWorkbenchOutputHandler(be);
                if (out != null && !out.getStackInSlot(0).isEmpty()) {
                    fromMachine = out.getStackInSlot(0);
                    out.setStackInSlot(0, ItemStack.EMPTY);
                }
            }
            case CRYSTAL_RITUAL -> {
                if (nativeCrystalOutput) break;
                fromMachine = collectItemsResult(true);
                if (!fromMachine.isEmpty()) break;
                ServerLevel slevel = resolveMachineLevel(player);
                AABB box = new AABB(myPos.offset(-2, -1, -2), myPos.offset(2, 3, 2));
                for (ItemEntity entity : slevel.getEntitiesOfClass(ItemEntity.class, box)) {
                    ItemStack stack = entity.getItem();
                    if (stack.isEmpty()) continue;
                    if (fromMachine.isEmpty()) { fromMachine = stack.copy(); entity.discard(); }
                    else if (ItemStack.isSameItemSameTags(stack, fromMachine)) {
                        int canTake = Math.min(stack.getCount(), fromMachine.getMaxStackSize() - fromMachine.getCount());
                        if (canTake > 0) {
                            fromMachine.grow(canTake);
                            stack.shrink(canTake);
                            if (stack.isEmpty()) entity.discard();
                        }
                    }
                }
            }
            default -> {}
        }
        return fromMachine;
    }

    @SuppressWarnings("unchecked")
    private ItemStack collectItemsResult(boolean zeroOriginal) {
        if (be == null) return ItemStack.EMPTY;
        Object raw = Reflect.call(Reflect.methodHandle(be.getClass(), "getItemsResult"), be);
        if (!(raw instanceof List<?> list)) return ItemStack.EMPTY;
        ItemStack first = ItemStack.EMPTY;
        for (ItemStack s : (List<ItemStack>) list) {
            if (s == null || s.isEmpty()) continue;
            ItemStack taken = zeroOriginal ? s.copy() : s;
            if (zeroOriginal) s.setCount(0);
            if (first.isEmpty()) first = taken; else returnItem(taken);
        }
        return first;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        clearCrystalOutput();
        this.player = player;
        boolean refund = !usingSharedLedger;
        clearFilledSlots(refund);
        clearFilledPedestals(refund);
        resetState();
        craftStarted = false;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        clearCrystalOutput();
        this.player = player;
        clearFilledSlots(true);
        clearFilledPedestals(true);
        resetState();
        craftStarted = false;
    }

    @Override public BlockPos getMachinePos() { return myPos; }
    @Override public boolean canCollectResultWithoutWorldCapture() { return machineType == MachineType.CRYSTAL_RITUAL; }

    @Override public ItemStack getExpectedOutput() {
        if (machineType != MachineType.CRYSTAL_RITUAL || recipe == null || player == null) return null;
        ServerLevel level = resolveMachineLevel(player);
        if (level == null) return null;
        ItemStack exp = ModRecipeHandlers.tryGetUncachedResultItem(recipe, level.registryAccess());
        return exp.isEmpty() ? null : exp;
    }

    @Override public AABB getOutputCaptureRegion() {
        return (machineType != MachineType.CRYSTAL_RITUAL || nativeCrystalOutput || myPos == null) ? null
                : new AABB(myPos.offset(-2, -1, -2), myPos.offset(2, 3, 2));
    }

    private void clearFilledSlots(boolean refund) {
        if (filledSlotIndices != null) {
            ItemStackHandler wb = machineType == MachineType.ARCANE_WORKBENCH ? getWorkbenchItemHandler(be) : null;
            for (int idx : filledSlotIndices) {
                ItemStack stack = machineType == MachineType.WISSEN_CRYSTALLIZER ? getContainerItem(be, idx)
                        : wb != null ? wb.getStackInSlot(idx) : ItemStack.EMPTY;
                if (refund && !stack.isEmpty()) returnItem(stack);
                if (machineType == MachineType.WISSEN_CRYSTALLIZER) setContainerItem(be, idx, ItemStack.EMPTY);
                else if (wb != null) wb.setStackInSlot(idx, ItemStack.EMPTY);
            }
        }
        if (machineType == MachineType.ARCANE_WORKBENCH) {
            ItemStackHandler out = getWorkbenchOutputHandler(be);
            if (out != null && !out.getStackInSlot(0).isEmpty()) {
                if (refund) returnItem(out.getStackInSlot(0));
                out.setStackInSlot(0, ItemStack.EMPTY);
            }
        } else if (machineType == MachineType.WISSEN_CRYSTALLIZER) {
            int size = getContainerSize(be);
            for (int i = 0; i < size; i++) {
                if (filledSlotIndices != null && filledSlotIndices.contains(i)) continue;
                ItemStack s = getContainerItem(be, i);
                if (!s.isEmpty()) { if (refund) returnItem(s); setContainerItem(be, i, ItemStack.EMPTY); }
            }
        }
    }

    private void clearFilledSlotsForHandler(ItemStackHandler handler, boolean refund) {
        if (filledSlotIndices == null) return;
        for (int idx : filledSlotIndices) {
            ItemStack s = handler.getStackInSlot(idx);
            if (refund && !s.isEmpty()) returnItem(s);
            handler.setStackInSlot(idx, ItemStack.EMPTY);
        }
    }

    private void clearFilledPedestals(boolean refund) {
        if (filledPedestals == null) return;
        for (Object ped : filledPedestals) {
            ItemStack s = getContainerItem(ped, 0);
            if (refund && !s.isEmpty()) returnItem(s);
            setContainerItem(ped, 0, ItemStack.EMPTY);
            syncBlockEntity(ped);
        }
    }

    private void returnItem(ItemStack stack) {
        if (stack.isEmpty()) return;
        if (storageEndpoint() != null) {
            ItemStack leftover = insertIntoStorage(player, stack, false);
            if (!leftover.isEmpty()) {
                if (player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
                else {
                    ServerLevel level = resolveMachineLevel((ServerLevel) null);
                    if (level != null && myPos != null) {
                        Containers.dropItemStack(level, myPos.getX() + 0.5, myPos.getY() + 1, myPos.getZ() + 0.5, leftover);
                    }
                }
            }
        } else if (player != null && !player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
    }

    // ── Accessors & Wissen checks ───────────────────────────────

    private boolean isIteratorCraftRunning() {
        if (be == null) return false;
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) return a.rsi$isCraftStarted() && a.rsi$getWissenInCraft() > 0;
        return Boolean.TRUE.equals(Reflect.read(Reflect.getterHandle(be.getClass(), "startCraft"), be))
                && Reflect.readInt(Reflect.getterHandle(be.getClass(), "wissenInCraft"), be, 0) > 0;
    }

    private int readIteratorProgress() {
        if (be == null) return -1;
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) {
            return a.rsi$getWissenIsCraft() + a.rsi$getExperienceIsCraft() + a.rsi$getHealthIsCraft();
        }
        return Reflect.readInt(Reflect.getterHandle(be.getClass(), "wissenIsCraft"), be, 0)
                + Reflect.readInt(Reflect.getterHandle(be.getClass(), "experienceIsCraft"), be, 0)
                + Reflect.readInt(Reflect.getterHandle(be.getClass(), "healthIsCraft"), be, 0);
    }

    private boolean isCrystalRitualRunning() {
        if (be == null) return false;
        if (be instanceof CrystalBlockEntityAccessor a) return a.rsi$isRitualStarted();
        return Boolean.TRUE.equals(Reflect.read(Reflect.getterHandle(be.getClass(), "startRitual"), be));
    }

    @Nullable private List<?> getIteratorPedestals() {
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) return a.rsi$getPedestals();
        Object r = Reflect.call(Reflect.methodHandle(be.getClass(), "getPedestals"), be);
        return r instanceof List<?> list ? list : null;
    }

    @Nullable private Object getIteratorMainPedestal() {
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) return a.rsi$getMainPedestal();
        return Reflect.call(Reflect.methodHandle(be.getClass(), "getMainPedestal"), be);
    }

    @Nullable private static ItemStackHandler getWorkbenchItemHandler(Object be) {
        if (be instanceof ArcaneWorkbenchBlockEntityAccessor a) return a.rsi$getItemHandler();
        Object v = Reflect.read(Reflect.getterHandle(be.getClass(), "itemHandler"), be);
        return v instanceof ItemStackHandler h ? h : null;
    }

    @Nullable private static ItemStackHandler getWorkbenchOutputHandler(Object be) {
        if (be instanceof ArcaneWorkbenchBlockEntityAccessor a) return a.rsi$getItemOutputHandler();
        Object v = Reflect.read(Reflect.getterHandle(be.getClass(), "itemOutputHandler"), be);
        return v instanceof ItemStackHandler h ? h : null;
    }

    private boolean checkWissen() {
        insufficientWissenCurrent = -1; insufficientWissenRequired = -1;
        insufficientXpCurrent = -1; insufficientXpRequired = -1;
        if (machineType == MachineType.CRYSTAL_RITUAL) return true;
        int cost = readRecipeInt(recipe, "getWissen");
        if (cost <= 0) return true;
        int current = readCurrentWissen(be);
        if (current < cost && WRWissenSupport.transferFromPlayerItems(player, be, current, cost - current) > 0) {
            current = readCurrentWissen(be);
        }
        if (current < cost) {
            insufficientWissenCurrent = current; insufficientWissenRequired = cost;
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.wr.error.insufficient_wissen", String.format("%,d", current), String.format("%,d", cost)));
            return false;
        }
        if (machineType == MachineType.ARCANE_ITERATOR) {
            int xp = readRecipeInt(recipe, "getExperience");
            if (xp > 0 && player.experienceLevel < xp) {
                insufficientXpCurrent = player.experienceLevel; insufficientXpRequired = xp;
                CraftChatNotifier.sendError(player, Component.translatable("rsi.wr.error.insufficient_xp", player.experienceLevel, xp));
                return false;
            }
        }
        return true;
    }

    private static int readRecipeInt(@Nullable Recipe<?> recipe, String method) {
        if (recipe == null) return 0;
        Object v = Reflect.call(Reflect.methodHandle(recipe.getClass(), method), recipe);
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static int readCurrentWissen(@Nullable Object be) {
        if (be == null) return -1;
        if (be instanceof ArcaneWorkbenchBlockEntityAccessor a) return a.rsi$getWissen();
        if (be instanceof ArcaneIteratorBlockEntityAccessor a) return a.rsi$getWissen();
        if (be instanceof WissenCrystallizerBlockEntityAccessor a) return a.rsi$getWissen();
        Object v = Reflect.call(Reflect.methodHandle(be.getClass(), "getWissen"), be);
        if (v instanceof Number n) return n.intValue();
        return Reflect.readInt(Reflect.getterHandle(be.getClass(), "wissen"), be, -1);
    }

    private static boolean isInst(@Nullable Class<?> cls, @Nullable Object obj) {
        return cls != null && obj != null && cls.isInstance(obj);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (recipe == null || expectedMachineType(recipe.getId(), recipe.getClass()) == MachineType.CRYSTAL_RITUAL) return warnings;
        int wissenCost = readRecipeInt(recipe, "getWissen");
        if (wissenCost <= 0) return warnings;
        boolean checked = false;
        if (dim != null && pos != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
            BlockEntity be = (level != null && level.isLoaded(pos)) ? level.getBlockEntity(pos) : null;
            int current = readCurrentWissen(be);
            if (current >= 0) {
                checked = true;
                if (current < wissenCost) {
                    warnings.add(Component.translatable("rsi.wr.warn.insufficient_wissen_plan",
                            String.format("%,d", current), String.format("%,d", wissenCost)));
                }
            }
        }
        if (!checked) warnings.add(Component.translatable("rsi.wr.warn.wissen_cost", String.format("%,d", wissenCost)));
        return warnings;
    }
}
