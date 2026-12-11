package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.PreparationMessageScope;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery.Input;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulCraftingTask;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulTotemCrafting;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.GoetyReflection;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;

/** Batch delegate for Goety Dark Altar and Necro Brazier rituals. */
public final class GoetyBatchDelegate extends AbstractBatchDelegate {

    private static final int RITUAL_IDLE_STABILITY_TICKS = 20;
    private static final int CANDLESTICK_SEARCH_RANGE = 8;

    private ServerPlayer player;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Object altar;
    private Object ritualRecipe;
    private List<PlacedPedestal> filledPedestals;
    private final List<ItemStack> unplacedRitualInputs = new ArrayList<>();
    private ItemStack ritualActivationTemplate = ItemStack.EMPTY;
    private boolean altarStartAttempted;
    private boolean activationPlacedInAltar;
    private int soulCost;
    @Nullable private GoetySoulCraftingTask soulTask;
    private boolean ritualEverSeenActive;
    private boolean ritualStartRequested;
    private boolean prerequisiteBlocked;
    private boolean prerequisiteFailurePermanent;
    private PreparationResult soulPreparationFailure;
    private long ritualIdleSinceGameTime = -1L;
    private long ritualStoppedSinceGameTime = -1L;
    private ItemStack activationExtractedFromPlayer;
    private ItemStack pendingManualActivation = ItemStack.EMPTY;
    private ItemStack pendingRitualResult = ItemStack.EMPTY;
    private ItemStack substituteActivationTemplate = ItemStack.EMPTY;
    private boolean ritualPreparedForManualStart;

    record PlacedPedestal(Object pedestal, ItemStack template) {}

    private boolean isBrazier;
    private OperationInputRecovery brazierInputRecovery = new OperationInputRecovery();
    private Object brazier;
    private Object brazierRecipeObj;
    private int brazierSoulCost;
    private boolean brazierCraftStarted;

    // ── Preparation & Validation ────────────────────────────────

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (validateAndInit(player, recipeId, dim, pos)) return PreparationResult.ready();
        if (soulPreparationFailure != null) return soulPreparationFailure;
        if (prerequisiteBlocked) {
            String detail = "Goety ritual prerequisites not met for " + recipeId;
            return prerequisiteFailureState(prerequisiteFailurePermanent) == PreparationState.FATAL
                    ? PreparationResult.fatal(detail) : PreparationResult.retry(detail);
        }
        if (altar != null && Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            return PreparationResult.retry("Goety altar is still processing");
        }
        if (altar != null && ritualRecipe != null) {
            return PreparationResult.retry("Goety altar is not ready for another ritual");
        }
        return PreparationResult.fatal("Goety machine validation failed for " + recipeId);
    }

    static PreparationState prerequisiteFailureState(boolean permanentContractFailure) {
        return permanentContractFailure ? PreparationState.FATAL : PreparationState.RETRY;
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = resolveAltarLevel(player, dim);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        this.prerequisiteBlocked = false;
        this.prerequisiteFailurePermanent = false;
        this.soulPreparationFailure = null;
        closeSoulTask();
        this.machineDim = level.dimension().location();

        if (!level.isLoaded(pos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.altar_not_found"));
            return false;
        }
        if (GoetyReflection.necroBrazierBEClass != null && GoetyReflection.necroBrazierBEClass.isInstance(be)) {
            boolean ok = validateAndInitBrazier(be, recipeId, level);
            if (!ok) { isBrazier = false; brazier = null; brazierRecipeObj = null; }
            return ok;
        }
        if (GoetyReflection.darkAltarBEClass == null || !GoetyReflection.darkAltarBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.altar_not_found"));
            return false;
        }
        this.altar = be;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (GoetyReflection.ritualRecipeClass == null || !GoetyReflection.ritualRecipeClass.isInstance(found)) {
            if (found == null) CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.ritualRecipe = found;
        this.ritualEverSeenActive = false;
        this.ritualStartRequested = false;
        this.ritualStoppedSinceGameTime = -1L;
        this.ritualIdleSinceGameTime = -1L;

        this.soulCost = GoetySoulTotemCrafting.ritualSoulCost(ritualRecipe);
        if (!validateSoulsAvailable(soulCost, false)) return false;

        Object ritualObj = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritualObj == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.prerequisite_check_failed"));
            prerequisiteBlocked = true;
            prerequisiteFailurePermanent = true;
            return false;
        }
        if (GoetyReflection.teleportRitualClass != null && GoetyReflection.teleportRitualClass.isInstance(ritualObj)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.unsupported_ritual_type", "teleport"));
            return false;
        }
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        try {
            @SuppressWarnings("unchecked")
            List<Object> allPedestals = (List<Object>) ritualObj.getClass()
                    .getMethod(GoetyReflection.M_GET_PEDESTALS, Level.class, BlockPos.class)
                    .invoke(ritualObj, level, myPos);
            if (allPedestals != null) {
                for (Object ped : allPedestals) {
                    if (!readPedestalItem(ped).isEmpty()) {
                        CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
                        return false;
                    }
                }
            }
        } catch (Exception e) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.prerequisite_check_failed"));
            prerequisiteBlocked = true;
            return false;
        }

        if (!checkRitualPrerequisites(ritualRecipe, ritualObj)) {
            prerequisiteBlocked = true;
            return false;
        }
        return true;
    }

    private boolean validateAndInitBrazier(Object be, ResourceLocation recipeId, ServerLevel level) {
        this.isBrazier = true;
        this.brazier = be;
        this.altar = null;
        this.ritualRecipe = null;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (GoetyReflection.brazierRecipeClass == null || !GoetyReflection.brazierRecipeClass.isInstance(found)) {
            if (found == null) CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.brazierRecipeObj = found;
        this.brazierSoulCost = Reflect.<Integer>invoke(brazierRecipeObj, GoetyReflection.M_GET_SOUL_COST).orElse(0);

        if (isBrazierBusy(true)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }
        ResourceKey<Biome> deepDark = ResourceKey.create(Registries.BIOME, new ResourceLocation("minecraft", "deep_dark"));
        if (!level.getBiome(myPos).is(deepDark)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.brazier_wrong_biome"));
            return false;
        }
        int combined = combinedSoulAvailability(
                GoetySoulCraftingTask.nativeAvailableBrazier(player, (BlockEntity) be),
                GoetySoulCraftingTask.availableInStorage(player, null, storageEndpoint()),
                taskReservedSouls());
        PreparationResult soulRes = soulPreparationResult(brazierSoulCost, combined);
        if (soulRes.state() != PreparationState.READY) {
            soulPreparationFailure = soulRes;
            CraftChatNotifier.sendError(player, soulRes.userMessage());
            return false;
        }
        return true;
    }

    private boolean isBrazierBusy(boolean defaultEmpty) {
        int ct = Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1);
        Object rec = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        boolean empty = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(defaultEmpty);
        return ct > 0 || rec != null || !empty;
    }

    // ── Materials & Start (unified single + shared paths) ───────

    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }

    List<IngredientSpec> recipeSlots() {
        if (isBrazier) {
            if (brazierRecipeObj == null) return null;
            List<IngredientSpec> specs = rawRitualIngredients((Recipe<?>) brazierRecipeObj);
            return specs.isEmpty() ? null : specs;
        }
        if (ritualRecipe == null) return null;
        Recipe<?> r = (Recipe<?>) ritualRecipe;
        if (GoetyDynamicRitualRecipe.isSupported(r)) {
            List<IngredientSpec> dyn = GoetyDynamicRitualRecipe.buildMaterials(r, targetOutput);
            return dyn.isEmpty() ? null : dyn;
        }
        List<IngredientSpec> specs = rawRitualIngredients(r);
        Ingredient act = Reflect.<Ingredient>invoke(ritualRecipe, GoetyReflection.M_GET_ACTIVATION_ITEM).orElse(Ingredient.EMPTY);
        if (act != null && !act.isEmpty()) specs.add(new IngredientSpec(act, 1));
        return specs.isEmpty() ? null : specs;
    }

    private boolean resetStartState(ServerPlayer player, boolean shared, List<ItemStack> committedInputs) {
        this.player = player;
        this.activationExtractedFromPlayer = null;
        this.pendingManualActivation = ItemStack.EMPTY;
        this.pendingRitualResult = ItemStack.EMPTY;
        this.substituteActivationTemplate = ItemStack.EMPTY;
        this.ritualPreparedForManualStart = false;
        this.unplacedRitualInputs.clear();
        // 共享材料已经扣取；即使机器在启动前消失，也要能按未装料的实物退款。
        for (ItemStack stack : committedInputs) {
            if (!stack.isEmpty()) this.unplacedRitualInputs.add(stack.copy());
        }
        this.brazierInputRecovery = new OperationInputRecovery();
        this.ritualActivationTemplate = ItemStack.EMPTY;
        this.altarStartAttempted = false;
        this.activationPlacedInAltar = false;

        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        ServerLevel machineLevel = resolveMachineLevel(player);
        if (myPos != null && machineLevel != null && machineLevel.isLoaded(myPos)) {
            BlockEntity cur = machineLevel.getBlockEntity(myPos);
            if (cur == null || cur.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (!shared && ledger != null && ledger.isCommitted()) {
                    ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                }
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.ledger = materialAccess().newLedger();
        if (!resetStartState(player, false, List.of())) return false;
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.usingSharedLedger = false;
        return isBrazier ? startSingleBrazier() : startSingleDarkAltar();
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        if (!resetStartState(player, true, materials)) return false;
        if (isBrazier) return placeAndActivateBrazier(materials, true);

        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }
        this.filledPedestals = new ArrayList<>();
        if (!validateSoulsAvailable(soulCost, true)) return false;

        Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritual == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            return false;
        }
        if (!checkRitualPrerequisites(ritualRecipe, ritual)) return false;

        List<ItemStack> remaining = new ArrayList<>(materials);
        ItemStack activation = ItemStack.EMPTY;
        Ingredient actIng = effectiveActivationIngredient();
        if (actIng != null && !actIng.isEmpty()) {
            activation = removeActivationFromMaterials(remaining, actIng);
            if (activation.isEmpty()) {
                activation = extractActivationFromPlayer(actIng);
                if (activation.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.missing_activation",
                            CraftingText.describeIngredient(actIng)));
                    return false;
                }
                this.activationExtractedFromPlayer = activation.copy();
                unplacedRitualInputs.add(activation.copy());
            }
        }
        rememberActivation(activation);
        return placePedestalsAndStartAltar(ritual, activation, remaining, true);
    }

    private boolean startSingleDarkAltar() {
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) return false;
        this.filledPedestals = new ArrayList<>();
        if (!validateSoulsAvailable(soulCost, true)) return false;

        Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritual == null || !checkRitualPrerequisites(ritualRecipe, ritual)) return false;

        boolean dynamicEnchant = ritualRecipe instanceof Recipe<?> r && GoetyDynamicRitualRecipe.isSupported(r);
        List<IngredientSpec> specList = dynamicEnchant ? rawRitualIngredients((Recipe<?>) ritualRecipe) : collectIngredients(ritualRecipe);
        Ingredient actIng = effectiveActivationIngredient();
        if (!dynamicEnchant && actIng != null && !actIng.isEmpty() && actIng.getItems().length > 0) {
            Item actBase = actIng.getItems()[0].getItem();
            for (int i = 0; i < specList.size(); i++) {
                IngredientSpec sp = specList.get(i);
                ItemStack[] items = sp.ingredient().getItems();
                if (items.length > 0 && items[0].getItem() == actBase) {
                    if (sp.count() > 1) specList.set(i, new IngredientSpec(sp.ingredient(), sp.count() - 1, sp.consumption()));
                    else specList.remove(i);
                    break;
                }
            }
        }

        ItemStack activation = extractActivation(actIng);
        if (activation == null) { ledger.rollback(player); return false; }

        boolean manual = requiresManualStart(ritualRecipe, ritual);
        List<Object> availablePedestals = null;
        List<ItemStack> templates = new ArrayList<>(specList.size());
        if (!specList.isEmpty()) {
            availablePedestals = findAvailablePedestals(resolveMachineLevel(player), ritual);
            if (availablePedestals.size() < specList.size()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.wr.error.pedestals_insufficient", specList.size(), availablePedestals.size()));
                refundActivationToPlayer();
                ledger.rollback(player);
                return false;
            }
            for (IngredientSpec spec : specList) {
                if (spec.isEmpty()) { templates.add(ItemStack.EMPTY); continue; }
                ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (s.isEmpty()) {
                    if (manual) CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                    refundActivationToPlayer();
                    ledger.rollback(player);
                    return false;
                }
                templates.add(s);
            }
        }

        if (!manual && !beginSoulTask()) { refundActivationToPlayer(); ledger.rollback(player); return false; }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) {
            refundActivationToPlayer();
            closeSoulTask();
            return false;
        }
        rememberCommittedRitualInputs(activation, templates);
        return placePedestalsAndStartAltar(ritual, activation, templates, false);
    }

    private boolean placePedestalsAndStartAltar(Object ritual, ItemStack activation,
                                                List<ItemStack> pedestalStacks, boolean shared) {
        boolean manual = requiresManualStart(ritualRecipe, ritual);
        List<Object> available = null;
        if (!pedestalStacks.isEmpty()) {
            available = findAvailablePedestals(resolveMachineLevel(player), ritual);
            if (available.size() < pedestalStacks.size()) {
                if (shared) CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                else CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.wr.error.pedestals_insufficient", pedestalStacks.size(), available.size()));
                failAltarStart(shared);
                return false;
            }
        }
        try {
            if (available != null) {
                for (int i = 0; i < pedestalStacks.size(); i++) {
                    ItemStack s = pedestalStacks.get(i);
                    if (s.isEmpty()) continue;
                    Object ped = available.get(i);
                    if (!writePedestalItem(ped, s)) throw new IllegalStateException("Goety pedestal rejected material");
                    rememberPlacedPedestal(ped, s);
                }
            }
            if (manual) {
                this.pendingManualActivation = activation.copy();
                this.ritualPreparedForManualStart = true;
                return true;
            }
            if (!checkRitualIsValid(ritual, activation)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_invalid"));
                failAltarStart(shared);
                return false;
            }
            if (shared && !beginSoulTask()) { failAltarStart(true); return false; }
            if (!startAltarRitual(altar, player, activation, ritualRecipe)) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        shared ? "rsi.goety.error.one_click_failed" : "rsi.goety.error.ritual_start_failed"));
                failAltarStart(shared);
                return false;
            }
            ritualStartRequested = true;
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-Goety] Placement/start failed", e);
            if (shared) CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            failAltarStart(shared);
            return false;
        }
    }

    private void failAltarStart(boolean shared) {
        refundActivationToPlayer();
        if (shared) recoverFromPedestals();
        else refundRitualInputs((BlockEntity) altar, player);
        closeSoulTask();
    }

    private boolean startSingleBrazier() {
        ServerLevel level = resolveMachineLevel(player);
        if (!level.isLoaded(myPos)) return false;
        if (isBrazierBusy(false)) { CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy")); return false; }
        List<ItemStack> reserved = new ArrayList<>();
        for (Ingredient ing : ((Recipe<?>) brazierRecipeObj).getIngredients()) {
            if (ing.isEmpty()) continue;
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) { ledger.rollback(player); return false; }
            reserved.add(taken.copy());
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        return placeAndActivateBrazier(reserved, false);
    }

    private boolean placeAndActivateBrazier(List<ItemStack> materials, boolean shared) {
        ServerLevel level = resolveMachineLevel(player);
        if (!level.isLoaded(myPos)) return false;
        if (isBrazierBusy(false)) { CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy")); return false; }
        Object container = Reflect.invoke(brazier, GoetyReflection.M_GET_CONTAINER).orElse(null);
        int size = container != null ? Reflect.<Integer>invoke(container, GoetyReflection.M_GET_CONTAINER_SIZE, "m_6643_").orElse(3) : 3;
        NonNullList<ItemStack> toPlace = NonNullList.withSize(size, ItemStack.EMPTY);
        int slot = 0;
        for (ItemStack m : materials) if (!m.isEmpty() && slot < size) toPlace.set(slot++, m.copy());

        rememberBrazierPlacement(toPlace);
        Reflect.invoke(brazier, GoetyReflection.M_SET_ITEMS, toPlace);
        Reflect.setField(brazier, GoetyReflection.F_RECIPE_ID, ((Recipe<?>) brazierRecipeObj).getId());
        Reflect.setField(brazier, GoetyReflection.F_RECIPE, brazierRecipeObj);
        if (brazier instanceof BlockEntity be) {
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null && !lvl.isClientSide()) lvl.sendBlockUpdated(myPos, be.getBlockState(), be.getBlockState(), 3);
        }
        if (Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null) == null) {
            refundBrazierInputs((BlockEntity) brazier, player);
            if (shared) CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            return false;
        }
        if (!beginBrazierSoulTask()) { refundBrazierInputs((BlockEntity) brazier, player); return false; }
        if (!Reflect.<Boolean>invoke(brazier, GoetyReflection.M_ACTIVATE, level).orElse(false)) {
            refundBrazierInputs((BlockEntity) brazier, player);
            if (shared) CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            closeSoulTask();
            return false;
        }
        this.brazierCraftStarted = true;
        return true;
    }

    /** Tested by GoetyBatchDelegateTest via reflection — keep exact name & signature. */
    private ItemStack extractActivation(Ingredient activationIng) {
        if (activationIng == null || activationIng.isEmpty()) return ItemStack.EMPTY;
        ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, activationIng, 1, ledger);
        if (stack.isEmpty()) {
            stack = extractActivationFromPlayer(activationIng);
            if (stack.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.missing_activation",
                        CraftingText.describeIngredient(activationIng)));
                return null;
            }
            this.activationExtractedFromPlayer = stack.copy();
            unplacedRitualInputs.add(stack.copy());
        }
        rememberActivation(stack);
        return stack;
    }

    private void rememberCommittedRitualInputs(ItemStack activation, List<ItemStack> materials) {
        if (activationExtractedFromPlayer == null && !activation.isEmpty()) unplacedRitualInputs.add(activation.copy());
        for (ItemStack s : materials) if (!s.isEmpty()) unplacedRitualInputs.add(s.copy());
    }

    // ── Observation, Ticking, Collection ────────────────────────

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (isBrazier) {
            return brazierCraftStarted
                    && Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null) == null
                    && Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1) == 0
                    && Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(true);
        }
        if (ritualPreparedForManualStart && pendingManualActivation.isEmpty()) return true;
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            ritualEverSeenActive = true;
            ritualStartRequested = true;
            ritualIdleSinceGameTime = -1L;
            ritualStoppedSinceGameTime = -1L;
            return false;
        }
        if ((ritualEverSeenActive || ritualStartRequested) && ritualStoppedSinceGameTime < 0L) {
            ritualStoppedSinceGameTime = level.getGameTime();
        }
        if (!hasExpectedRitualOutput(level, be)) { ritualIdleSinceGameTime = -1L; return false; }
        if (!ritualEverSeenActive) return true;
        long now = level.getGameTime();
        if (ritualIdleSinceGameTime < 0L) { ritualIdleSinceGameTime = now; return false; }
        return now - ritualIdleSinceGameTime >= RITUAL_IDLE_STABILITY_TICKS;
    }

    @Override
    public void advance(ServerLevel current) {
        ServerLevel level = resolveMachineLevel(current);
        BlockPos pos = getMachinePos();
        if (level == null || pos == null || !level.hasChunkAt(pos)) return;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return;
        if (ritualPreparedForManualStart) {
            if (!pendingManualActivation.isEmpty()) {
                ItemStack activation = pendingManualActivation.copy();
                pendingManualActivation = ItemStack.EMPTY;
                forgetUnplacedInput(activation);
                activationExtractedFromPlayer = null;
                ItemHandlerHelper.giveItemToPlayer(player, activation);
                CraftChatNotifier.sendSuccess(player, Component.translatable(
                        "rsi.goety.manual_ritual_prepared", CraftingText.describeIngredient(effectiveActivationIngredient())));
            }
            return;
        }
        if (soulTask != null) soulTask.tick(level, be);
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (ritualPreparedForManualStart || isMachineCraftFinished(level, be)) return doneObservation();
        long stability = isDeferredSubstituteRitual() ? Math.max(RITUAL_IDLE_STABILITY_TICKS, 100L) : RITUAL_IDLE_STABILITY_TICKS;
        if (ritualStartRequested && ritualStoppedSinceGameTime >= 0L
                && level.getGameTime() - ritualStoppedSinceGameTime >= stability) {
            return failObservation("Goety ritual stopped without producing its expected output; ritual prerequisites may have changed");
        }
        return workingObservation();
    }

    private boolean isDeferredSubstituteRitual() {
        return ritualRecipe instanceof Recipe<?> r && GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(r);
    }

    private boolean hasExpectedRitualOutput(ServerLevel level, BlockEntity be) {
        ItemStack expected = expectedRitualOutput(level);
        if (expected.isEmpty()) return false;
        if (!pendingRitualResult.isEmpty()) return true;
        BlockPos pos = be.getBlockPos();
        return pos != null && level.isLoaded(pos)
                && !level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(3),
                        e -> matchesExpectedRitualResult(e.getItem(), expected)).isEmpty();
    }

    private void transferRitualSlot(ServerLevel current) {
        if (isBrazier || altar == null || ritualPreparedForManualStart || !pendingRitualResult.isEmpty()) return;
        ServerLevel level = resolveMachineLevel(current);
        BlockPos pos = getMachinePos();
        if (level == null || pos == null || !level.hasChunkAt(pos) || level.getBlockEntity(pos) != altar
                || Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) return;
        ItemStack expected = expectedRitualOutput(level);
        if (expected.isEmpty()) return;
        IItemHandler handler = resolveItemHandler(altar);
        if (handler == null) return;
        ItemStack claimed = isDeferredSubstituteRitual()
                ? claimGoeticLegacySubstituteOutput(handler, 0, substituteActivationTemplate)
                : claimMatchingOutput(handler, 0, expected, this::matchesExpectedRitualResult);
        if (!claimed.isEmpty()) pendingRitualResult = claimed;
    }

    static ItemStack claimMatchingOutput(IItemHandler handler, int slot, ItemStack expected) {
        return claimMatchingOutput(handler, slot, expected, IBatchDelegate::matchesProducedItem);
    }

    static ItemStack claimMatchingOutput(IItemHandler handler, int slot, ItemStack expected,
                                         BiPredicate<ItemStack, ItemStack> matches) {
        if (handler == null || expected.isEmpty() || expected.getCount() <= 0 || slot < 0 || slot >= handler.getSlots()) {
            return ItemStack.EMPTY;
        }
        ItemStack avail = handler.getStackInSlot(slot);
        if (!matches.test(avail, expected) || avail.getCount() < expected.getCount()) return ItemStack.EMPTY;
        ItemStack sim = handler.extractItem(slot, expected.getCount(), true);
        if (!matches.test(sim, expected) || sim.getCount() < expected.getCount()) return ItemStack.EMPTY;
        ItemStack claimed = handler.extractItem(slot, expected.getCount(), false);
        return matches.test(claimed, expected) && claimed.getCount() == expected.getCount() ? claimed : ItemStack.EMPTY;
    }

    static ItemStack claimGoeticLegacySubstituteOutput(IItemHandler handler, int slot, ItemStack activationTemplate) {
        if (handler == null || activationTemplate.isEmpty() || slot < 0 || slot >= handler.getSlots()) return ItemStack.EMPTY;
        if (!matchesGoeticLegacySubstituteResult(handler.getStackInSlot(slot), activationTemplate)) return ItemStack.EMPTY;
        if (!matchesGoeticLegacySubstituteResult(handler.extractItem(slot, 1, true), activationTemplate)) return ItemStack.EMPTY;
        ItemStack claimed = handler.extractItem(slot, 1, false);
        return matchesGoeticLegacySubstituteResult(claimed, activationTemplate) ? claimed : ItemStack.EMPTY;
    }

    static boolean matchesGoeticLegacySubstituteResult(ItemStack actual, ItemStack activationTemplate) {
        return actual != null && activationTemplate != null && !actual.isEmpty() && !activationTemplate.isEmpty()
                && ItemStack.isSameItem(actual, activationTemplate)
                && actual.getTag() != null && !actual.getTag().getString("GoeticLegacySub").isEmpty();
    }

    private boolean matchesExpectedRitualResult(ItemStack actual, ItemStack expected) {
        if (isDeferredSubstituteRitual()) return matchesGoeticLegacySubstituteResult(actual, substituteActivationTemplate);
        if (targetOutput != null && ritualRecipe instanceof Recipe<?> r && GoetyDynamicRitualRecipe.isSupported(r)) {
            return ItemStack.isSameItemSameTags(actual, expected);
        }
        return IBatchDelegate.matchesProducedItem(actual, expected);
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferRitualSlot,
                OperationOutputSource.single(this::takeResult, outputContract()));
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (isBrazier) {
            ItemStack expected = ModRecipeHandlers.tryGetUncachedResultItem(
                    (Recipe<?>) brazierRecipeObj, player.serverLevel().registryAccess());
            return takeWorldDrop(player, expected, IBatchDelegate::matchesProducedItem);
        }
        if (isCurrentManualRecipe()) return ItemStack.EMPTY;
        if (!pendingRitualResult.isEmpty()) {
            ItemStack c = pendingRitualResult;
            pendingRitualResult = ItemStack.EMPTY;
            return c;
        }
        ItemStack expected = expectedRitualOutput(player.serverLevel());
        if (expected.isEmpty()) return ItemStack.EMPTY;
        IItemHandler handler = resolveItemHandler(altar);
        if (handler != null) {
            ItemStack inAltar = handler.getStackInSlot(0);
            if (!inAltar.isEmpty() && matchesExpectedRitualResult(inAltar, expected)) {
                ItemStack collected = inAltar.copyWithCount(Math.min(inAltar.getCount(), expected.getCount()));
                handler.extractItem(0, collected.getCount(), false);
                return collected;
            }
        }
        return takeWorldDrop(player, expected, this::matchesExpectedRitualResult);
    }

    private ItemStack takeWorldDrop(ServerPlayer player, ItemStack expected, BiPredicate<ItemStack, ItemStack> matcher) {
        if (expected.isEmpty()) return ItemStack.EMPTY;
        ServerLevel level = resolveMachineLevel(player);
        if (myPos == null || level == null || !level.isLoaded(myPos)) return ItemStack.EMPTY;
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, new AABB(myPos).inflate(3),
                ent -> matcher.test(ent.getItem(), expected))) {
            ItemStack collected = e.getItem().copyWithCount(Math.min(e.getItem().getCount(), expected.getCount()));
            e.getItem().shrink(collected.getCount());
            e.setItem(e.getItem().copy());
            if (e.getItem().isEmpty()) e.discard();
            return collected;
        }
        return ItemStack.EMPTY;
    }

    // ── Cleanup & Recovery ──────────────────────────────────────

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (isBrazier) refundBrazierInputs(be, player);
        else {
            refundRitualInputs(be, player);
            resetAltarTimers();
            recoverPendingRitualResult(player);
        }
        finishTerminalReset();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        if (isBrazier) refundBrazierInputs(null, player);
        else refundRitualInputs(null, player);
        recoverPendingRitualResult(player);
        finishTerminalReset();
    }

    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) { clearMissingMachineState(player); }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (isBrazier) brazierCraftStarted = false;
        else {
            resetAltarTimers();
            if (ritualPreparedForManualStart) filledPedestals = null;
            else clearFilledPedestals();
        }
        finishTerminalReset();
    }

    private void resetAltarTimers() {
        ritualEverSeenActive = false; ritualStartRequested = false;
        ritualStoppedSinceGameTime = -1L; ritualIdleSinceGameTime = -1L;
    }

    private void finishTerminalReset() {
        pendingManualActivation = ItemStack.EMPTY;
        pendingRitualResult = ItemStack.EMPTY;
        substituteActivationTemplate = ItemStack.EMPTY;
        ritualPreparedForManualStart = false;
        closeSoulTask();
        unplacedRitualInputs.clear();
        ritualActivationTemplate = ItemStack.EMPTY;
        altarStartAttempted = false;
        activationPlacedInAltar = false;
        filledPedestals = null;
        brazierInputRecovery.release();
        resetState();
        activationExtractedFromPlayer = null;
    }

    void rememberBrazierPlacement(List<ItemStack> inputs) {
        for (int slot = 0; slot < inputs.size(); slot++) {
            ItemStack stack = inputs.get(slot);
            if (stack.isEmpty()) continue;
            Input input = brazierInputRecovery.hold(stack);
            int idx = slot;
            input.place((BlockEntity) brazier,
                    () -> invokeBrazierItem(brazier, idx).orElse(ItemStack.EMPTY),
                    amount -> invokeBrazierRemoveItem(brazier, idx, amount).orElse(ItemStack.EMPTY));
            forgetUnplacedInput(stack);
        }
    }

    private void refundBrazierInputs(@Nullable BlockEntity current, @Nullable ServerPlayer owner) {
        List<ItemStack> recovered = new ArrayList<>();
        for (ItemStack p : unplacedRitualInputs) if (!p.isEmpty()) recovered.add(p.copy());
        unplacedRitualInputs.clear();
        recovered.addAll(brazierInputRecovery.recover(resolveMachineLevel(owner)));
        if (current == brazier) {
            if (Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null) == brazierRecipeObj) {
                Reflect.setField(brazier, GoetyReflection.F_RECIPE, null);
                Reflect.setField(brazier, GoetyReflection.F_RECIPE_ID, null);
                Reflect.setField(brazier, GoetyReflection.F_CURRENT_TIME, 0);
                Reflect.invoke(brazier, "markUpdated");
            }
            current.setChanged();
        }
        settleFailureRecoveredInputs(recovered, owner);
        brazierCraftStarted = false;
    }

    private static Optional<ItemStack> invokeBrazierItem(Object brazier, int slot) {
        Optional<ItemStack> r = Reflect.invokeExact(brazier, "getItem", new Class<?>[]{int.class}, slot);
        return r.isPresent() ? r : Reflect.invokeExact(brazier, "m_8020_", new Class<?>[]{int.class}, slot);
    }

    private static Optional<ItemStack> invokeBrazierRemoveItem(Object brazier, int slot, int amount) {
        Optional<ItemStack> r = Reflect.invokeExact(brazier, "removeItem", new Class<?>[]{int.class, int.class}, slot, amount);
        return r.isPresent() ? r : Reflect.invokeExact(brazier, "m_7407_", new Class<?>[]{int.class, int.class}, slot, amount);
    }

    @Override public BlockPos getMachinePos() { return myPos; }
    @Override public AABB getOutputCaptureRegion() { return myPos == null ? null : new AABB(myPos).inflate(3); }
    @Override public boolean canCollectResultWithoutWorldCapture() { return !isBrazier; }

    @Override
    public ItemStack getExpectedOutput() {
        if (!isBrazier && isCurrentManualRecipe()) return null;
        Recipe<?> outRecipe = (isBrazier ? brazierRecipeObj : ritualRecipe) instanceof Recipe<?> r ? r : null;
        if (outRecipe == null || player == null) return null;
        ServerLevel level = resolveMachineLevel(player);
        if (level == null) return null;
        ItemStack exp = !isBrazier ? expectedRitualOutput(level)
                : ModRecipeHandlers.tryGetUncachedResultItem(outRecipe, level.registryAccess());
        return exp.isEmpty() ? null : exp;
    }

    private Ingredient effectiveActivationIngredient() {
        if (ritualRecipe instanceof Recipe<?> r && GoetyDynamicRitualRecipe.isSupported(r)) {
            return GoetyDynamicRitualRecipe.activationIngredient(r, targetOutput);
        }
        return Reflect.<Ingredient>invoke(ritualRecipe, GoetyReflection.M_GET_ACTIVATION_ITEM).orElse(Ingredient.EMPTY);
    }

    private ItemStack expectedRitualOutput(ServerLevel level) {
        if (!(ritualRecipe instanceof Recipe<?> r)) return ItemStack.EMPTY;
        if (GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(r)) {
            return substituteActivationTemplate.isEmpty() ? ItemStack.EMPTY : substituteActivationTemplate.copyWithCount(1);
        }
        if (GoetyDynamicRitualRecipe.isSupported(r)) return GoetyDynamicRitualRecipe.validatedOutput(r, targetOutput);
        return ModRecipeHandlers.tryGetUncachedResultItem(r, level.registryAccess());
    }

    private void rememberActivation(ItemStack activation) {
        ritualActivationTemplate = activation == null || activation.isEmpty() ? ItemStack.EMPTY : activation.copyWithCount(1);
        if (ritualRecipe instanceof Recipe<?> r && GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(r)
                && activation != null && !activation.isEmpty()) {
            substituteActivationTemplate = activation.copyWithCount(1);
        }
    }

    private static boolean requiresManualStart(Object recipe, Object ritual) {
        return GoetyRitualPolicy.classify(recipe, ritual) != GoetyRitualPolicy.Execution.AUTOMATIC;
    }

    private boolean isCurrentManualRecipe() {
        return ritualRecipe != null
                && requiresManualStart(ritualRecipe, Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null));
    }

    // ── Soul resources ──────────────────────────────────────────

    private boolean validateSoulsAvailable(int cost, boolean notifyPlayer) {
        if (cost <= 0) return true;
        int combined = combinedSoulAvailability(
                GoetySoulCraftingTask.nativeAvailableDarkAltar(player, altar),
                GoetySoulCraftingTask.availableInStorage(player, null, storageEndpoint()),
                taskReservedSouls());
        PreparationResult res = soulPreparationResult(cost, combined);
        if (res.state() != PreparationState.READY) {
            soulPreparationFailure = res;
            if (notifyPlayer) CraftChatNotifier.sendError(player, res.userMessage());
            return false;
        }
        return true;
    }

    private long taskReservedSouls() {
        return magicResourceTaskReservation() == null ? 0L : magicResourceTaskReservation().pool(MagicResourceKind.SOUL).remaining();
    }

    static int combinedSoulAvailability(int nativeAvailable, long unreservedStorage, long taskReserved) {
        long total = SaturatingLongMath.add(Math.max(0, nativeAvailable),
                SaturatingLongMath.add(Math.max(0, unreservedStorage), Math.max(0, taskReserved)));
        return SaturatingLongMath.clampToInt(total);
    }

    private boolean beginSoulTask() {
        closeSoulTask();
        if (isBrazier || soulCost <= 0 || ritualRecipe == null) return true;
        soulTask = GoetySoulCraftingTask.reserveDarkAltar(player, null, storageEndpoint(), ritualRecipe, magicResourceTaskReservation());
        if (soulTask == null) return true;
        if (!soulTask.prepareBeforeStart(altar)) {
            CraftChatNotifier.sendError(player, soulTask.startupAvailable() < soulTask.total()
                    ? Component.translatable("rsi.goety.error.soul_reservation_incomplete", soulTask.total(), soulTask.startupAvailable())
                    : Component.translatable("rsi.goety.error.soul_source_rejected"));
            closeSoulTask();
            return false;
        }
        return true;
    }

    private boolean beginBrazierSoulTask() {
        closeSoulTask();
        if (!isBrazier || brazierSoulCost <= 0 || brazierRecipeObj == null) return true;
        soulTask = GoetySoulCraftingTask.reserveBrazier(player, null, storageEndpoint(), brazierRecipeObj, magicResourceTaskReservation());
        if (soulTask == null) return true;
        if (!soulTask.prepareBeforeStart(brazier)) {
            CraftChatNotifier.sendError(player, soulTask.startupAvailable() < brazierSoulCost
                    ? Component.translatable("rsi.goety.error.insufficient_souls", brazierSoulCost, soulTask.startupAvailable())
                    : Component.translatable("rsi.goety.error.soul_source_rejected"));
            closeSoulTask();
            return false;
        }
        return true;
    }

    private void closeSoulTask() { if (soulTask != null) { soulTask.close(); soulTask = null; } }

    static PreparationResult soulPreparationResult(int required, int available) {
        int req = Math.max(0, required), avail = Math.max(0, available);
        if (req == 0 || avail >= req) return PreparationResult.ready();
        return PreparationResult.retry("Goety altar has insufficient souls (required=" + req + ", available=" + avail + ")",
                Component.translatable("rsi.goety.error.insufficient_souls", req, avail));
    }

    // ── Pedestal & ItemHandler Helpers ──────────────────────────

    private static List<IngredientSpec> collectIngredients(Object recipe) {
        Recipe<?> r = (Recipe<?>) recipe;
        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(r);
        return specs != null ? specs : rawRitualIngredients(r);
    }

    private static List<IngredientSpec> rawRitualIngredients(Recipe<?> recipe) {
        List<IngredientSpec> out = new ArrayList<>();
        for (Ingredient ing : recipe.getIngredients()) if (!ing.isEmpty()) out.add(new IngredientSpec(ing, 1));
        return out;
    }

    @Nullable private static IItemHandler resolveItemHandler(@Nullable Object holder) {
        if (holder == null) return null;
        Object val = Reflect.getField(holder, "itemStackHandler").orElse(null);
        return val instanceof LazyOptional<?> lazy && lazy.resolve().orElse(null) instanceof IItemHandler h ? h : null;
    }

    private static ItemStack readPedestalItem(Object pedestal) {
        IItemHandler h = resolveItemHandler(pedestal);
        return h != null && h.getSlots() > 0 ? h.getStackInSlot(0) : ItemStack.EMPTY;
    }

    private static boolean writePedestalItem(Object pedestal, ItemStack stack) {
        IItemHandler h = resolveItemHandler(pedestal);
        if (h == null) return false;
        boolean written = insertPedestalStack(h, stack);
        if (pedestal instanceof BlockEntity be) {
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null && !lvl.isClientSide()) lvl.sendBlockUpdated(be.getBlockPos(), be.getBlockState(), be.getBlockState(), 3);
        }
        return written;
    }

    static boolean insertPedestalStack(IItemHandler handler, ItemStack stack) {
        if (handler == null || handler.getSlots() <= 0) return false;
        if (stack == null || stack.isEmpty()) {
            handler.extractItem(0, Integer.MAX_VALUE, false);
            return handler.getStackInSlot(0).isEmpty();
        }
        if (!handler.getStackInSlot(0).isEmpty()) return false;
        ItemStack rem = handler.insertItem(0, stack.copy(), false);
        ItemStack placed = handler.getStackInSlot(0);
        boolean ok = rem.isEmpty() && ItemStack.isSameItemSameTags(placed, stack) && placed.getCount() == stack.getCount();
        if (!ok && !placed.isEmpty()) handler.extractItem(0, placed.getCount(), false);
        return ok;
    }

    @SuppressWarnings("unchecked")
    private List<Object> findAvailablePedestals(ServerLevel level, Object ritual) {
        List<Object> result = new ArrayList<>();
        Object raw = Reflect.callWithArgs(Reflect.methodHandle(ritual.getClass(), GoetyReflection.M_GET_PEDESTALS,
                Level.class, BlockPos.class), ritual, level, myPos);
        if (raw instanceof List<?> list) {
            for (Object ped : list) if (readPedestalItem(ped).isEmpty()) result.add(ped);
            if (!result.isEmpty()) return result;
        }
        for (BlockPos cp : BlockPos.betweenClosed(myPos.offset(-16, -16, -16), myPos.offset(16, 16, 16))) {
            if (!level.isLoaded(cp)) continue;
            BlockEntity be = level.getBlockEntity(cp);
            if (GoetyReflection.pedestalBEClass != null && GoetyReflection.pedestalBEClass.isInstance(be)
                    && readPedestalItem(be).isEmpty()) result.add(be);
        }
        return result;
    }

    private void clearFilledPedestals() {
        if (filledPedestals == null) return;
        for (PlacedPedestal p : filledPedestals) {
            if (!isCurrentRitualHolder(p.pedestal())) continue;
            ItemStack s = extractOwnedRitualInput(p.pedestal(), p.template());
            if (s.isEmpty()) continue;
            ItemStack rem = storageEndpoint() != null ? insertIntoStorage(player, s, false) : s;
            if (!rem.isEmpty() && player != null) ItemHandlerHelper.giveItemToPlayer(player, rem);
        }
    }

    private void recoverFromPedestals() {
        if (filledPedestals == null) return;
        for (PlacedPedestal p : filledPedestals) {
            if (!isCurrentRitualHolder(p.pedestal())) continue;
            ItemStack rem = extractOwnedRitualInput(p.pedestal(), p.template());
            if (!rem.isEmpty()) unplacedRitualInputs.add(rem);
        }
        filledPedestals = null;
    }

    private void rememberPlacedPedestal(Object pedestal, ItemStack stack) {
        filledPedestals.add(new PlacedPedestal(pedestal, stack.copy()));
        forgetUnplacedInput(stack);
    }

    private void forgetUnplacedInput(ItemStack placed) {
        int remaining = placed.getCount();
        for (ItemStack pending : unplacedRitualInputs) {
            if (remaining <= 0) break;
            if (!ItemStack.isSameItemSameTags(pending, placed)) continue;
            int moved = Math.min(remaining, pending.getCount());
            pending.shrink(moved);
            remaining -= moved;
        }
        unplacedRitualInputs.removeIf(ItemStack::isEmpty);
    }

    private void refundRitualInputs(@Nullable BlockEntity currentAltar, @Nullable ServerPlayer owner) {
        List<ItemStack> recovered = new ArrayList<>();
        if (!activationPlacedInAltar) refundActivationToPlayer(owner);
        for (ItemStack s : unplacedRitualInputs) if (!s.isEmpty()) recovered.add(s.copy());
        unplacedRitualInputs.clear();
        if (filledPedestals != null) {
            for (PlacedPedestal p : filledPedestals) {
                if (!isCurrentRitualHolder(p.pedestal())) continue;
                ItemStack rem = extractOwnedRitualInput(p.pedestal(), p.template());
                if (!rem.isEmpty()) recovered.add(rem);
            }
            filledPedestals = null;
        }
        if (altarStartAttempted && altar != null && currentAltar == altar) {
            Object curRec = Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null);
            Object curId = Reflect.getField(altar, "currentRitualRecipeId").orElse(null);
            boolean owned = curRec == ritualRecipe || (ritualRecipe instanceof Recipe<?> r && r.getId().equals(curId));
            if (owned) {
                ItemStack rem = activationPlacedInAltar ? extractOwnedRitualInput(altar, ritualActivationTemplate) : ItemStack.EMPTY;
                if (!rem.isEmpty()) {
                    if (activationExtractedFromPlayer != null) { givePlayerActivation(rem, owner); activationExtractedFromPlayer = null; }
                    else recovered.add(rem);
                }
                if (curRec == ritualRecipe || curId != null) {
                    Reflect.callWithArgs(Reflect.methodHandle(altar.getClass(), "stopRitual", boolean.class), altar, false);
                }
                Reflect.setField(altar, "currentRitualRecipeId", null);
                Reflect.setField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE, null);
                Reflect.setField(altar, "castingPlayer", null);
                Reflect.setField(altar, "castingPlayerId", null);
                Reflect.setField(altar, "currentTime", 0);
                Reflect.setField(altar, "structureTime", 0);
                Reflect.setField(altar, "remainingAdditionalIngredients", List.of());
                List<?> consumed = Reflect.<List<?>>getField(altar, "consumedIngredients").orElse(null);
                if (consumed != null) consumed.clear();
                if (altar instanceof BlockEntity be) be.setChanged();
            }
        }
        settleFailureRecoveredInputs(recovered, owner);
    }

    private static ItemStack extractOwnedRitualInput(Object holder, ItemStack template) {
        if (template.isEmpty()) return ItemStack.EMPTY;
        IItemHandler handler = resolveItemHandler(holder);
        if (handler == null || handler.getSlots() <= 0) return ItemStack.EMPTY;
        ItemStack avail = handler.getStackInSlot(0);
        if (!ItemStack.isSameItemSameTags(avail, template)) return ItemStack.EMPTY;
        ItemStack removed = handler.extractItem(0, Math.min(avail.getCount(), template.getCount()), false);
        if (holder instanceof BlockEntity be && !removed.isEmpty()) {
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null) lvl.sendBlockUpdated(be.getBlockPos(), be.getBlockState(), be.getBlockState(), 3);
        }
        return removed;
    }

    private static boolean isCurrentRitualHolder(Object holder) {
        return holder instanceof BlockEntity be && !be.isRemoved() && be.getLevel() != null
                && be.getLevel().hasChunkAt(be.getBlockPos()) && be.getLevel().getBlockEntity(be.getBlockPos()) == be;
    }

    private void refundActivationToPlayer() { refundActivationToPlayer(player); }

    private void refundActivationToPlayer(@Nullable ServerPlayer owner) {
        if (!activationPlacedInAltar && activationExtractedFromPlayer != null && !activationExtractedFromPlayer.isEmpty() && player != null) {
            forgetUnplacedInput(activationExtractedFromPlayer);
            givePlayerActivation(activationExtractedFromPlayer.copy(), owner);
            activationExtractedFromPlayer = null;
        }
    }

    private void givePlayerActivation(ItemStack stack, @Nullable ServerPlayer owner) {
        if (player == null || stack.isEmpty()) return;
        if (owner == null || player.hasDisconnected() || player.isRemoved()) CraftItemRecovery.get(player.server).retain(player.getUUID(), stack);
        else ItemHandlerHelper.giveItemToPlayer(player, stack);
    }

    private void recoverPendingRitualResult(@Nullable ServerPlayer player) {
        if (pendingRitualResult.isEmpty()) return;
        ItemStack res = pendingRitualResult;
        pendingRitualResult = ItemStack.EMPTY;
        ItemStack rem = storageEndpoint() != null ? insertIntoStorage(player, res.copy(), false) : res;
        if (!rem.isEmpty() && player != null) { ItemHandlerHelper.giveItemToPlayer(player, rem); return; }
        if (!rem.isEmpty()) {
            ServerLevel lvl = resolveMachineLevel((ServerLevel) null);
            if (lvl != null && myPos != null) {
                lvl.addFreshEntity(new ItemEntity(lvl, myPos.getX() + 0.5, myPos.getY() + 1.0, myPos.getZ() + 0.5, rem.copy()));
            }
        }
    }

    // ── Prerequisites ───────────────────────────────────────────

    private boolean checkRitualPrerequisites(Object recipe, Object ritual) {
        return checkResearchRequirement(recipe) && checkStructureRequirements(recipe)
                && checkEnchantmentRequirements(recipe, ritual);
    }

    private boolean checkResearchRequirement(Object recipe) {
        String researchId;
        try {
            Object v = recipe.getClass().getMethod("getResearch").invoke(recipe);
            researchId = v instanceof String s ? s : null;
        } catch (Exception e) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
        if (researchId == null || researchId.isEmpty()) return true;
        Component name = resolveResearchName(researchId);
        Boolean has = checkPlayerResearch(player, researchId);
        if (has == null) { CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.research_check_failed", name)); return false; }
        if (!has) { CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.research_required", name)); return false; }
        return true;
    }

    @Nullable private static Boolean checkPlayerResearch(ServerPlayer player, String researchId) {
        if (GoetyReflection.researchListClass == null || GoetyReflection.seHelperClass == null) return null;
        try {
            Object research = GoetyReflection.researchListClass.getMethod("getResearch", String.class).invoke(null, researchId);
            if (research == null) return null;
            Method m = findCompatibleStaticMethod(GoetyReflection.seHelperClass, "hasResearch", player, research);
            return m == null ? null : Boolean.TRUE.equals(m.invoke(null, player, research));
        } catch (Exception e) {
            return null;
        }
    }

    static Method findCompatibleStaticMethod(Class<?> owner, String name, Object... arguments) {
        if (owner == null || name == null) return null;
        methods:
        for (Method m : owner.getMethods()) {
            if (!m.getName().equals(name) || !Modifier.isStatic(m.getModifiers())
                    || m.getParameterCount() != arguments.length
                    || (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class)) continue;
            Class<?>[] params = m.getParameterTypes();
            for (int i = 0; i < params.length; i++) if (arguments[i] != null && !params[i].isInstance(arguments[i])) continue methods;
            return m;
        }
        return null;
    }

    static Component displayComponent(Object value) {
        if (value instanceof Component c) return c;
        if (value instanceof String s && !s.isEmpty()) return Component.literal(s);
        return Component.literal("?");
    }

    private boolean checkStructureRequirements(Object recipe) {
        try {
            Object v = recipe.getClass().getMethod("getCraftType").invoke(recipe);
            String craftType = v instanceof String s ? s : null;
            if (craftType == null || craftType.isEmpty()) return true;
            ServerLevel level = resolveAltarLevel(player, myDim.location());
            boolean valid = level != null && level.isLoaded(myPos) && level.getBlockEntity(myPos) == altar
                    && checkNativeStructure(GoetyReflection.ritualRequirementsClass, GoetyReflection.ritualBlockEntityClass,
                            craftType, player, (BlockEntity) altar, level);
            if (!valid) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.structure_mismatch", resolveCraftTypeName(craftType)));
                return false;
            }
            return true;
        } catch (Exception e) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
    }

    static @Nullable ServerLevel resolveAltarLevel(ServerPlayer player, @Nullable ResourceLocation dimension) {
        return dimension == null ? player.serverLevel() : player.server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
    }

    static boolean checkNativeStructure(Class<?> requirements, Class<?> ritualBlock,
                                        String craftType, Player player, BlockEntity altar, Level level) {
        return PreparationMessageScope.callSilently(() -> {
            try {
                try {
                    Method m = requirements.getMethod("getProperStructure", String.class, Player.class, ritualBlock, BlockPos.class, Level.class);
                    return Boolean.TRUE.equals(m.invoke(null, craftType, player, altar, altar.getBlockPos(), level));
                } catch (NoSuchMethodException legacy) {
                    Method m = requirements.getMethod("getProperStructure", String.class, ritualBlock, BlockPos.class, Level.class);
                    return Boolean.TRUE.equals(m.invoke(null, craftType, altar, altar.getBlockPos(), level));
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Goety ritual structure check failed", e);
            }
        });
    }

    private boolean checkRitualIsValid(Object ritual, ItemStack activationItem) {
        List<Ingredient> filtered = new ArrayList<>();
        for (Ingredient ing : ((Recipe<?>) ritualRecipe).getIngredients()) if (!ing.isEmpty()) filtered.add(ing);
        MethodHandle mh = Reflect.methodHandle(ritual.getClass(), "isValid",
                Level.class, BlockPos.class, GoetyReflection.darkAltarBEClass, Player.class, ItemStack.class, List.class);
        return Boolean.TRUE.equals(Reflect.callWithArgs(mh, ritual, resolveMachineLevel(player), myPos, altar, player, activationItem, filtered));
    }

    private boolean checkEnchantmentRequirements(Object recipe, Object ritual) {
        if (GoetyReflection.enchantItemRitualClass == null || !GoetyReflection.enchantItemRitualClass.isInstance(ritual)) return true;
        int xpCost = Reflect.<Integer>invoke(recipe, "getXPLevelCost").orElse(0);
        if (recipe instanceof Recipe<?> dyn && GoetyDynamicRitualRecipe.isSupported(dyn)) {
            int targetLevel = GoetyDynamicRitualRecipe.inferTargetLevel(dyn, targetOutput);
            ItemStack centre = GoetyDynamicRitualRecipe.buildInput(dyn, targetLevel, targetOutput);
            if (targetLevel == 0 || centre.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.prerequisite_check_failed"));
                return false;
            }
            xpCost = Reflect.<Integer>invoke(ritual, "getLevelCost", centre).orElse(Math.multiplyExact(xpCost, targetLevel));
        }
        if (xpCost > 0 && player.experienceLevel < xpCost) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.insufficient_xp", xpCost, player.experienceLevel));
            return false;
        }
        if (Reflect.invoke(recipe, GoetyReflection.M_GET_ENCHANTMENT).orElse(null) == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.no_enchantment"));
            return false;
        }
        return true;
    }

    private ItemStack removeActivationFromMaterials(List<ItemStack> materials, Ingredient actIng) {
        for (int i = 0; i < materials.size(); i++) if (actIng.test(materials.get(i))) return materials.remove(i);
        ItemStack[] opts = actIng.getItems();
        if (opts.length > 0) {
            Item base = opts[0].getItem();
            for (int i = 0; i < materials.size(); i++) if (materials.get(i).getItem() == base) return materials.remove(i);
        }
        return ItemStack.EMPTY;
    }

    private ItemStack extractActivationFromPlayer(Ingredient ing) {
        var inv = player.getInventory();
        ItemStack res = splitMatching(inv.items, s -> ing.test(s));
        if (res.isEmpty() && ing.getItems().length > 0) {
            Item base = ing.getItems()[0].getItem();
            res = splitMatching(inv.items, s -> s.getItem() == base);
        }
        if (res.isEmpty() && ing.test(player.getOffhandItem())) {
            res = player.getOffhandItem().split(1);
            if (player.getOffhandItem().isEmpty()) inv.offhand.set(0, ItemStack.EMPTY);
        }
        if (!res.isEmpty()) { inv.setChanged(); player.inventoryMenu.broadcastChanges(); }
        return res;
    }

    private static ItemStack splitMatching(List<ItemStack> slots, java.util.function.Predicate<ItemStack> test) {
        for (int i = 0; i < slots.size(); i++) {
            ItemStack s = slots.get(i);
            if (test.test(s)) {
                ItemStack taken = s.split(1);
                if (s.isEmpty()) slots.set(i, ItemStack.EMPTY);
                return taken;
            }
        }
        return ItemStack.EMPTY;
    }

    private boolean startAltarRitual(Object altar, ServerPlayer player, ItemStack activation, Object recipe) {
        int before = activation.getCount();
        try {
            MethodHandle mh = Reflect.methodHandle(GoetyReflection.darkAltarBEClass, "startRitual",
                    Player.class, ItemStack.class, GoetyReflection.ritualRecipeClass);
            if (mh == null) return false;
            altarStartAttempted = true;
            mh.invokeWithArguments(altar, player, activation, recipe);
            return Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null;
        } catch (Throwable t) {
            RsiCore.LOGGER.error("[RSI-Batch-Goety] startRitual failed", t);
            return false;
        } finally {
            int moved = before - activation.getCount();
            if (moved > 0) {
                activationPlacedInAltar = true;
                forgetUnplacedInput(ritualActivationTemplate.copyWithCount(moved));
            }
        }
    }

    // ── Plan Preview & Machine Candidates ───────────────────────

    public record PlanPrerequisiteCheck(List<Component> warnings, boolean blocked) {
        public PlanPrerequisiteCheck { warnings = List.copyOf(warnings); }
    }

    enum PlanStructureProbe { VERIFIED, UNLOADED, STRUCTURE_MISMATCH, INVALID_BINDING, CHECK_UNAVAILABLE }
    enum PlanStructureOutcome { VERIFIED, DEFERRED_UNLOADED, STRUCTURE_MISMATCH, INVALID_BINDING, CHECK_UNAVAILABLE, NO_BINDING }

    static PlanStructureOutcome summarizePlanStructureProbes(List<PlanStructureProbe> probes) {
        if (probes == null || probes.isEmpty()) return PlanStructureOutcome.NO_BINDING;
        if (probes.contains(PlanStructureProbe.VERIFIED)) return PlanStructureOutcome.VERIFIED;
        if (probes.contains(PlanStructureProbe.UNLOADED)) return PlanStructureOutcome.DEFERRED_UNLOADED;
        if (probes.contains(PlanStructureProbe.CHECK_UNAVAILABLE)) return PlanStructureOutcome.CHECK_UNAVAILABLE;
        if (probes.contains(PlanStructureProbe.STRUCTURE_MISMATCH)) return PlanStructureOutcome.STRUCTURE_MISMATCH;
        return PlanStructureOutcome.INVALID_BINDING;
    }

    public static List<MachineCandidateView> getPlanMachineCandidates(ServerPlayer player, Recipe<?> recipe,
                                                                      @Nullable CraftStorageEndpoint endpoint) {
        if (player == null || recipe == null || GoetyReflection.ritualRecipeClass == null
                || !GoetyReflection.ritualRecipeClass.isInstance(recipe)) return List.of();
        ModType recipeType = ModType.classifyRecipe(recipe);
        if (recipeType == null) return List.of();

        List<MachineCandidateView> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AltarBindingRegistry.BoundMachine m : AltarBindingRegistry.getBoundMachinesForRecipe(player, recipeType, recipe.getId())) {
            if (!GoetyBindingRules.matches(m.blockKey(), null, GoetyBindingRules.ALTAR_FILTER)) continue;
            if (!seen.add(m.dim() + "@" + m.pos().asLong())) continue;

            ServerLevel level = resolveAltarLevel(player, m.dim());
            if (level == null || !level.isLoaded(m.pos())) {
                result.add(new MachineCandidateView(m.dim().toString(), m.pos().getX(), m.pos().getY(), m.pos().getZ(),
                        ItemStack.EMPTY, MachineCandidateView.State.TEMPORARY, Component.translatable("rsi.machine_candidate.temporary")));
                continue;
            }
            ItemStack icon = new ItemStack(level.getBlockState(m.pos()).getBlock());
            MachineCandidateView.State state;
            Component status;
            GoetyBatchDelegate delegate = new GoetyBatchDelegate();
            try {
                delegate.setStorageEndpoint(endpoint);
                var prep = PreparationMessageScope.prepare(delegate, player, recipe.getId(), m.dim(), m.pos());
                if (prep.state() == PreparationState.READY) {
                    state = MachineCandidateView.State.READY;
                    status = Component.translatable("rsi.machine_candidate.ready");
                } else if (prep.state() == PreparationState.RETRY) {
                    state = MachineCandidateView.State.TEMPORARY;
                    status = prep.userMessage() != null ? prep.userMessage() : Component.translatable("rsi.machine_candidate.temporary");
                } else {
                    state = MachineCandidateView.State.INCOMPATIBLE;
                    status = Component.translatable("rsi.machine_candidate.incompatible");
                }
            } catch (RuntimeException e) {
                state = MachineCandidateView.State.TEMPORARY;
                status = Component.translatable("rsi.machine_candidate.check_failed");
            } finally {
                delegate.releasePreparationResources();
            }
            result.add(new MachineCandidateView(m.dim().toString(), m.pos().getX(), m.pos().getY(), m.pos().getZ(), icon, state, status));
        }
        String playerDim = player.level().dimension().location().toString();
        result.sort(Comparator
                .comparingInt((MachineCandidateView c) -> c.state() == MachineCandidateView.State.READY ? 0 : 1)
                .thenComparingInt(c -> c.dimension().equals(playerDim) ? 0 : 1));
        return List.copyOf(result);
    }

    public static @Nullable MachineCandidateView firstReadyPlanMachine(ServerPlayer player, Recipe<?> recipe,
                                                                       @Nullable CraftStorageEndpoint endpoint) {
        return firstReadyMachine(getPlanMachineCandidates(player, recipe, endpoint));
    }

    static @Nullable MachineCandidateView firstReadyMachine(List<MachineCandidateView> candidates) {
        if (candidates == null) return null;
        for (MachineCandidateView c : candidates) if (c.state() == MachineCandidateView.State.READY) return c;
        return null;
    }

    static boolean hasReadyMachine(List<MachineCandidateView> candidates) { return firstReadyMachine(candidates) != null; }

    public static boolean hasTemporaryMachine(List<MachineCandidateView> candidates) {
        if (candidates == null) return false;
        for (MachineCandidateView c : candidates) if (c.state() == MachineCandidateView.State.TEMPORARY) return true;
        return false;
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return checkPlanPrerequisites(player, recipe, dim, pos).warnings();
    }

    public static PlanPrerequisiteCheck checkPlanPrerequisites(ServerPlayer player, Recipe<?> recipe,
                                                               @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        if (GoetyReflection.ritualRecipeClass == null || !GoetyReflection.ritualRecipeClass.isInstance(recipe)) {
            return new PlanPrerequisiteCheck(warnings, false);
        }

        try {
            Object v = recipe.getClass().getMethod("getResearch").invoke(recipe);
            String resId = v instanceof String s ? s : null;
            if (resId != null && !resId.isEmpty()) {
                Boolean has = checkPlayerResearch(player, resId);
                if (has == null) { warnings.add(Component.translatable("rsi.goety.warn.research_check_failed", resolveResearchName(resId))); blocked = true; }
                else if (!has) { warnings.add(Component.translatable("rsi.goety.warn.research_missing", resolveResearchName(resId))); blocked = true; }
            }
        } catch (Exception e) {
            warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        Object ritual = null;
        try {
            ritual = recipe.getClass().getMethod(GoetyReflection.M_GET_RITUAL).invoke(recipe);
            if (ritual == null) { warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed")); blocked = true; }
        } catch (Exception e) {
            warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        if (ritual != null && GoetyRitualPolicy.classify(recipe, ritual) == GoetyRitualPolicy.Execution.MANUAL_CONFIRMATION) {
            warnings.add(Component.translatable("rsi.goety.warn.manual_confirmation"));
        }

        try {
            if (Boolean.TRUE.equals(recipe.getClass().getMethod("requiresSacrifice").invoke(recipe))) {
                warnings.add(Component.translatable("rsi.goety.warn.manual_sacrifice",
                        displayComponent(Reflect.invoke(recipe, "getEntityToSacrificeDisplayName").orElse(null))));
            }
        } catch (Exception e) {
            warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        try {
            Object ct = recipe.getClass().getMethod("getCraftType").invoke(recipe);
            String craftType = ct instanceof String s ? s : null;
            if (craftType != null && !craftType.isEmpty()) {
                switch (assessBoundAltarStructures(player, recipe, craftType, dim, pos)) {
                    case VERIFIED -> {}
                    case DEFERRED_UNLOADED -> warnings.add(Component.translatable("rsi.goety.warn.altar_unloaded", resolveCraftTypeName(craftType)));
                    case STRUCTURE_MISMATCH -> { warnings.add(Component.translatable("rsi.goety.warn.structure_mismatch", resolveCraftTypeName(craftType))); blocked = true; }
                    case INVALID_BINDING -> { warnings.add(Component.translatable("rsi.goety.warn.bound_altar_invalid")); blocked = true; }
                    case CHECK_UNAVAILABLE -> { warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed")); blocked = true; }
                    case NO_BINDING -> { warnings.add(Component.translatable("rsi.goety.warn.no_bound_altar", resolveCraftTypeName(craftType))); blocked = true; }
                }
            }
        } catch (Exception e) {
            warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        if (ritual != null && GoetyReflection.enchantItemRitualClass != null && GoetyReflection.enchantItemRitualClass.isInstance(ritual)) {
            try {
                Object xpVal = recipe.getClass().getMethod("getXPLevelCost").invoke(recipe);
                int xp = xpVal instanceof Number n ? n.intValue() : 0;
                if (xp > player.experienceLevel) { warnings.add(Component.translatable("rsi.goety.error.insufficient_xp", xp, player.experienceLevel)); blocked = true; }
                if (recipe.getClass().getMethod(GoetyReflection.M_GET_ENCHANTMENT).invoke(recipe) == null) {
                    warnings.add(Component.translatable("rsi.goety.error.no_enchantment"));
                    blocked = true;
                }
            } catch (Exception e) {
                warnings.add(Component.translatable("rsi.goety.warn.prerequisite_check_failed"));
                blocked = true;
            }
        }
        return new PlanPrerequisiteCheck(warnings, blocked);
    }

    private static PlanStructureOutcome assessBoundAltarStructures(ServerPlayer player, Recipe<?> recipe, String craftType,
                                                                   @Nullable ResourceLocation preferredDim, @Nullable BlockPos preferredPos) {
        ModType recipeType = ModType.classifyRecipe(recipe);
        if (recipeType == null) return PlanStructureOutcome.NO_BINDING;
        List<AltarBindingRegistry.BoundMachine> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AltarBindingRegistry.BoundMachine m : AltarBindingRegistry.getBoundMachinesForRecipe(player, recipeType, recipe.getId())) {
            if (GoetyBindingRules.matches(m.blockKey(), null, GoetyBindingRules.ALTAR_FILTER)
                    && seen.add(m.dim() + "@" + m.pos().asLong())) candidates.add(m);
        }
        if (preferredDim != null && preferredPos != null) {
            candidates.sort(Comparator.comparingInt(m -> m.dim().equals(preferredDim) && m.pos().equals(preferredPos) ? 0 : 1));
        }
        List<PlanStructureProbe> probes = new ArrayList<>(candidates.size());
        for (AltarBindingRegistry.BoundMachine c : candidates) probes.add(probeBoundAltarStructure(player, craftType, c));
        return summarizePlanStructureProbes(probes);
    }

    private static PlanStructureProbe probeBoundAltarStructure(ServerPlayer player, String craftType, AltarBindingRegistry.BoundMachine c) {
        if (GoetyReflection.ritualRequirementsClass == null || GoetyReflection.ritualBlockEntityClass == null
                || GoetyReflection.darkAltarBEClass == null) return PlanStructureProbe.CHECK_UNAVAILABLE;
        ServerLevel level = resolveAltarLevel(player, c.dim());
        if (level == null) return PlanStructureProbe.INVALID_BINDING;
        if (!level.isLoaded(c.pos())) return PlanStructureProbe.UNLOADED;
        BlockEntity be = level.getBlockEntity(c.pos());
        if (be == null || !GoetyReflection.darkAltarBEClass.isInstance(be)) return PlanStructureProbe.INVALID_BINDING;
        try {
            return checkNativeStructure(GoetyReflection.ritualRequirementsClass, GoetyReflection.ritualBlockEntityClass,
                    craftType, player, be, level) ? PlanStructureProbe.VERIFIED : PlanStructureProbe.STRUCTURE_MISMATCH;
        } catch (RuntimeException e) {
            return PlanStructureProbe.CHECK_UNAVAILABLE;
        }
    }

    private static Component resolveCraftTypeName(String craftType) {
        return Component.translatableWithFallback("jei.goety.craftType." + craftType, craftType);
    }

    private static Component resolveResearchName(String researchId) {
        try {
            ResourceLocation rl = ResourceLocation.tryParse(researchId);
            String scrollPath = (rl != null ? rl.getPath() : researchId) + "_scroll";
            if (rl != null && !"minecraft".equals(rl.getNamespace())) {
                Item item = BuiltInRegistries.ITEM.get(new ResourceLocation(rl.getNamespace(), scrollPath));
                if (item != null && item != Items.AIR) return item.getDefaultInstance().getDisplayName();
            }
            Item goetyItem = BuiltInRegistries.ITEM.get(new ResourceLocation(ModIds.GOETY, scrollPath));
            if (goetyItem != null && goetyItem != Items.AIR) return goetyItem.getDefaultInstance().getDisplayName();
            for (var e : BuiltInRegistries.ITEM.entrySet()) {
                if (e.getKey().location().getPath().equals(scrollPath)) return e.getValue().getDefaultInstance().getDisplayName();
            }
        } catch (Exception ignored) { }
        return Component.literal(researchId);
    }
}
