package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.crafting.external.ExternalMachineBindingIndex;
import com.huanghuang.rsintegration.machine.client.ClientBindingLookup;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingRecipe;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsRecipeClassifier;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsTileAccess;
import com.huanghuang.rsintegration.mods.avaritia.CraftingTableBatchDelegate;
import com.huanghuang.rsintegration.mods.botania.ManaPoolBindingFilters;
import com.huanghuang.rsintegration.mods.goety.GoetyBindingRules;
import com.huanghuang.rsintegration.mods.goety.GoetyRitualPolicy;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRSModule;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.pmmo.PmmoRSModule;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageAccess;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.BindingStorage;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.viewer.RecipeMachineCategoryPolicy;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ModIds;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/** 按配方类别和客户端绑定筛选可用机器，并判断远程界面支持。 */
final class JeiRecipeMachineBinding {
    private JeiRecipeMachineBinding() {}

    private static final ResourceLocation SMELTING_UID =
            new ResourceLocation("minecraft", "smelting");
    private static final ResourceLocation BLASTING_UID =
            new ResourceLocation("minecraft", "blasting");
    private static final ResourceLocation SMOKING_UID =
            new ResourceLocation("minecraft", "smoking");
    private static final ResourceLocation CAMPFIRE_UID =
            new ResourceLocation("minecraft", "campfire");
    private static final ResourceLocation STONECUTTING_UID =
            new ResourceLocation("minecraft", "stonecutting");
    private static final ResourceLocation SMITHING_UID =
            new ResourceLocation("minecraft", "smithing");
    private static final ResourceLocation CRABBERSDELIGHT_CRAB_TRAP_UID =
            new ResourceLocation("crabbersdelight", "crab_trap_loot");
    private static final ResourceLocation ANVIL_UID =
            new ResourceLocation("minecraft", "anvil");

    static String getBindingFilter(Object recipe, IRecipeLayoutDrawable<?> recipeLayout) {
        if (recipe instanceof Recipe<?> nativeRecipe
                && Minecraft.getInstance().player != null
                && Minecraft.getInstance().player.level() != null) {
            ResourceLocation process =
                    ExternalIntegrationRuntime.recipeProcessId(
                            nativeRecipe,
                            Minecraft.getInstance().player.level()
                                    .registryAccess()
                    );
            if (process != null) {
                return process.toString();
            }
        }
        if (recipe instanceof IronSpellBooksRecipe ironRecipe
                && ironRecipe.machine() == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON) {
            return IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE;
        }
        if (JeiRecipeIdentity.isBirdcageEggDisplay(recipe)) {
            return "crockpot_birdcage";
        }
        if (recipe instanceof ApotheosisGemCuttingRecipe) {
            return "apotheosis_gem_cutting";
        }
        // RSI owns this synthetic category. Recognise it directly so its
        // recursive button cannot be lost to ModType/JEI registration timing.
        if (recipe instanceof PmmoSalvageRecipe
                && ModList.get().isLoaded(ModIds.PMMO)
                && RSIntegrationConfig.ENABLE_PMMO.get()) {
            return PmmoRSModule.TYPE_ID;
        }
        if (isGoetyRitual(recipe)) return GoetyBindingRules.ALTAR_FILTER;

        // YHK cooking pot recipes: 3 ModTypes share 1 JEI UID, so we use
        // result.getCraftingRemainingItem() to pick the right pot type.
        String yhkCooking = classifyYhkCooking(recipe);
        if (yhkCooking != null) return yhkCooking;

        try {
            ResourceLocation uid = recipeLayout.getRecipeCategory().getRecipeType().getUid();

            // Botania ManaInfusion recipes carry their catalyst in the recipe itself.
            // Use that catalyst to keep pool, alchemy catalyst, and conjuration catalyst distinct.
            if ("botania:mana_pool".equals(uid.toString())) {
                String catalyst = ManaPoolBindingFilters.filterForRecipe(recipe);
                if (catalyst != null) return catalyst;
            }

            // 1. ModType UID → filter lookup (replaces per-mod if/else chain)
            String filter = ModType.filterForJeiUid(uid.toString());
            // Miner's Delight and similar add-ons reuse CookingPotRecipe in a
            // different JEI machine category. A class-only fallback would make
            // their machines borrow the Farmer's Delight cooking-pot binding.
            if (!RecipeMachineCategoryPolicy.allowClassFallback(
                    uid, recipe.getClass().getName(), filter)) {
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-JEI-Mixin] Skipping class fallback for machine-owned category {} ({})",
                        uid, recipe.getClass().getName());
                return null;
            }
            if (filter != null) return filter;

            // Ars Nouveau has kept the native recipe type stable while its
            // JEI category UID changed from glyph to glyph_recipe.  Prefer
            // the native type as a final fallback so wrapped/third-party JEI
            // categories still resolve to the bound Scribes' Table.
            if (recipe instanceof Recipe<?> arsRecipe
                    && ArsRecipeClassifier
                    .isGlyph(ArsTileAccess
                            .recipeTypeId(arsRecipe))) {
                return ModIds.ID_ARS_SCRIBES_TABLE;
            }

            // 2. Vanilla / unregistered UIDs not covered by ModType registry
            if (SMITHING_UID.equals(uid)) {
                String cn = recipe.getClass().getName();
                if (cn.startsWith("com.stal111.forbidden_arcanus.")) return "hephaestus_forge";
                if (cn.startsWith("committee.nova.mods.avaritia.")) return ModIds.ID_AVARITIA_SMITHING;
                return "block.minecraft.smithing_table";
            }
            if (SMELTING_UID.equals(uid)) return "block.minecraft.furnace";
            if (BLASTING_UID.equals(uid)) return "block.minecraft.blast_furnace";
            if (SMOKING_UID.equals(uid)) return "block.minecraft.smoker";
            if (CAMPFIRE_UID.equals(uid)) return "block.minecraft.campfire";
            if (STONECUTTING_UID.equals(uid)) return "block.minecraft.stonecutter";
            if (ANVIL_UID.equals(uid)) return "block.minecraft.anvil";
            if (CRABBERSDELIGHT_CRAB_TRAP_UID.equals(uid)) return "crabbersdelight";
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] Reflection probe failed", e); }

        // 3. Class name fallback (recipes without standard JEI UIDs, or edge cases)
        String recipeClassName = recipe.getClass().getName();

        if (recipeClassName.equals("com.Polarice3.Goety.common.crafting.BrazierRecipe"))
            return GoetyBindingRules.BRAZIER_FILTER;

        // Avaritia — multiple sub-types with different filters; not resolved by single-ModType lookup
        if (recipeClassName.startsWith("committee.nova.mods.avaritia.common.crafting.recipe.")) {
            if (recipeClassName.endsWith("CompressorRecipe")) return null;
            if (recipeClassName.endsWith("ExtremeSmithingRecipe")) return ModIds.ID_AVARITIA_SMITHING;
            return ModIds.ID_AVARITIA_CRAFTING;
        }

        // ModType class-name → filter lookup
        String classFilter = ModType.filterForRecipeClass(recipeClassName);
        if (classFilter != null) return classFilter;

        if (recipeClassName.startsWith("alabaster.crabbersdelight."))
            return "crabbersdelight";

        // Returning null is the normal case for any recipe RS Integration doesn't bind
        // (vanilla crafting/anvil, unsupported mods) — keep at debug to avoid log spam.
        RSIntegrationMod.LOGGER.trace("[RSI-JEI-Mixin] getBindingFilter returned NULL: uid={} class={}",
                    JeiRecipeLayoutAccess.safeCategoryUid(recipeLayout), recipe.getClass().getName());
        return null;
    }

    static BindingStorage.BindingEntry findBinding(
            String filter,
            @Nullable Object recipe,
            @Nullable ModType recipeType,
            @Nullable ResourceLocation externalProcessId
    ) {
        var player = Minecraft.getInstance().player;
        if (player == null) return null;

        boolean debugFaTlm = filter.equals("hephaestus_forge") || filter.equals("touhou_little_maid");
        boolean debugVanilla = filter != null && filter.startsWith("block.minecraft.");
        boolean debugYhk = filter != null && filter.startsWith("youkaishomecoming");
        boolean debugFarmersDelight =
                "farmersdelight_cooking_pot".equals(filter);
        boolean debugExternal =
                recipeType == ModType.EXTERNAL_INTEGRATION;
        boolean debug = debugFaTlm || debugVanilla || debugYhk
                || debugFarmersDelight || debugExternal;
        List<String> allBlockKeys = debug ? new ArrayList<>() : null;

        var inv = player.getInventory();
        for (ItemStack stack : inv.items) {
            for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(stack)) {
                if (debug) allBlockKeys.add(entry.blockKey());
                if (bindingMatchesFilter(
                        entry, filter, recipeType, externalProcessId)
                        && bindingMatchesRecipe(entry, filter, recipe)
                        && bindingMatchesMachine(entry, recipe, recipeType)) return entry;
            }
        }
        for (ItemStack stack : inv.offhand) {
            for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(stack)) {
                if (debug) allBlockKeys.add(entry.blockKey());
                if (bindingMatchesFilter(
                        entry, filter, recipeType, externalProcessId)
                        && bindingMatchesRecipe(entry, filter, recipe)
                        && bindingMatchesMachine(entry, recipe, recipeType)) return entry;
            }
        }

        for (ItemStack stack : CuriosAccess.stacks(player)) {
            for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(stack)) {
                if (debug) allBlockKeys.add(entry.blockKey());
                if (bindingMatchesFilter(
                        entry, filter, recipeType, externalProcessId)
                        && bindingMatchesRecipe(entry, filter, recipe)
                        && bindingMatchesMachine(entry, recipe, recipeType)) return entry;
            }
        }

        if (debug) {
            RSIntegrationMod.debug(
                    "[RSI-JEI] findBinding(filter={}) found no match. "
                            + "All blockKeys in inventory: {}",
                    filter,
                    allBlockKeys.isEmpty()
                            ? "<none>" : String.join(", ", allBlockKeys));
        }

        return null;
    }

    private static boolean bindingMatchesMachine(
            BindingStorage.BindingEntry entry, @Nullable Object recipe,
            @Nullable ModType recipeType) {
        if (MachinePreferenceClient.isBlocked(entry)) return false;
        if (recipeType == null || recipeType == ModType.GENERIC
                || !(recipe instanceof Recipe<?> nativeRecipe)) return true;
        var level = Minecraft.getInstance().level;
        return AltarBindingRegistry.isRecipeBindingCompatible(nativeRecipe, recipeType, entry.blockKey(),
                level != null && level.dimension().location().equals(entry.dim()) ? level : null, entry.pos());
    }

    private static boolean bindingMatchesRecipe(BindingStorage.BindingEntry entry,
                                                     String filter, @Nullable Object recipe) {
        if (!ModIds.ID_AVARITIA_CRAFTING.equals(filter) || !(recipe instanceof Recipe<?> avaritiaRecipe)) {
            return true;
        }
        int requiredTier = CraftingTableBatchDelegate
                .recipeTier(avaritiaRecipe);
        if (requiredTier <= 0) return true;

        String blockId = entry.blockRegKey();
        if (blockId == null || blockId.isBlank()) blockId = entry.blockKey();
        int machineTier = CraftingTableBatchDelegate
                .machineTier(ResourceLocation.tryParse(blockId));
        if (machineTier <= 0 && blockId != null) {
            String lower = blockId.toLowerCase(Locale.ROOT);
            machineTier = lower.contains("sculk_crafting_table") ? 1
                    : lower.contains("nether_crafting_table") ? 2
                    : lower.contains("end_crafting_table") ? 3
                    : lower.contains("extreme_crafting_table") ? 4 : 0;
        }
        return machineTier <= 0 || machineTier == requiredTier;
    }

    private static boolean bindingMatchesFilter(
            BindingStorage.BindingEntry entry,
            String filter,
            @Nullable ModType recipeType,
            @Nullable ResourceLocation externalProcessId
    ) {
        String blockKey = entry.blockKey();
        if (blockKey == null || filter == null) return false;
        int sep = blockKey.indexOf("||");
        String prefix = sep >= 0 ? blockKey.substring(0, sep) : "";
        if (recipeType == ModType.EXTERNAL_INTEGRATION) {
            boolean supported = externalProcessId == null
                    ? ExternalMachineBindingIndex.supportsBlock(
                    entry.blockRegKey())
                    : ExternalMachineBindingIndex.supportsProcess(
                    entry.blockRegKey(), externalProcessId);
            RSIntegrationMod.debug(
                    "[RSI-JEI] external binding candidate: filter={} process={} blockReg={} blockKey={} supported={}",
                    filter,
                    externalProcessId,
                    entry.blockRegKey(),
                    blockKey,
                    supported
            );
            if (!supported) {
                return false;
            }
            RSIntegrationMod.debug(
                    "[RSI-JEI] external binding accepted: filter={} process={} blockKey={}",
                    filter, externalProcessId, blockKey);
            return true;
        }
        if (GoetyBindingRules.isGoetyMachineFilter(filter)) {
            return GoetyBindingRules.matches(
                    blockKey, entry.blockRegKey(), filter);
        }
        if (ManaPoolBindingFilters.matches(blockKey, filter)) return true;
        if (blockKey.contains(filter)) return true;
        if ("pmmo_salvage".equals(filter)) {
            ResourceLocation configured = PmmoSalvageAccess.salvageBlockId();
            return configured != null && configured.toString().equals(entry.blockRegKey());
        }
        if (sep < 0) return false;
        if ("vanilla_furnace".equals(filter)) {
            return "ironfurnaces_furnace".equals(prefix);
        }
        if ("vanilla_blast_furnace".equals(filter)) {
            return "ironfurnaces_blast_furnace".equals(prefix);
        }
        if ("vanilla_smoker".equals(filter)) {
            return "ironfurnaces_smoker".equals(prefix);
        }
        return false;
    }

    static boolean isGoetyRitual(Object recipe) {
        return ModList.get().isLoaded(ModIds.GOETY)
                && recipe.getClass().getName().equals("com.Polarice3.Goety.common.crafting.RitualRecipe");
    }

    static GoetyRitualPolicy.Execution goetyExecution(Object recipe) {
        try {
            Object ritual = recipe.getClass().getMethod("getRitual").invoke(recipe);
            return GoetyRitualPolicy.classify(recipe, ritual);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            // A recipe whose ritual cannot be inspected is unsafe to expose.
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-JEI-Mixin] Goety ritual policy lookup failed: id={} class={}",
                    JeiRecipeIdentity.getRecipeIdSafe(recipe), recipe.getClass().getName());
            return GoetyRitualPolicy.Execution.UNSUPPORTED;
        }
    }

    /** Content-based JEI filter for YHK cooking pot recipes.
     *  All three pot sizes share the {@code pot_cooking} JEI UID, so we read
     *  {@code getResult().getCraftingRemainingItem()} to tell which pot the
     *  recipe needs.  Returns the ModType filter string, or null if this
     *  isn't a YHK cooking pot recipe. */
    private static String classifyYhkCooking(Object recipe) {
        String cn = recipe.getClass().getName();
        if (!cn.startsWith("dev.xkmc.youkaishomecoming.content.pot.cooking."))
            return null;
        try {
            Method getResult = recipe.getClass().getMethod("getResult");
            ItemStack result =
                    (ItemStack) getResult.invoke(recipe);
            if (!result.isEmpty() && result.hasCraftingRemainingItem()) {
                ItemStack container = result.getCraftingRemainingItem();
                ResourceLocation key =
                        BuiltInRegistries.ITEM.getKey(
                                container.getItem());
                String k = key.toString();
                if ("youkaishomecoming:short_iron_pot".equals(k))
                    return "youkaishomecoming_cooking_short";
                if ("youkaishomecoming:stockpot".equals(k))
                    return "youkaishomecoming_cooking_large";
                if ("youkaishomecoming:small_iron_pot".equals(k))
                    return "youkaishomecoming_cooking_small";
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] YHK pot type probe failed", e); }
        return "youkaishomecoming_cooking_small";
    }

    static ModType computeModType(Object recipe) {
        String className = recipe.getClass().getName();
        if (JeiRecipeIdentity.isBirdcageEggDisplay(recipe)) {
            return ModType.byId("crockpot_birdcage");
        }
        if (recipe instanceof PmmoSalvageRecipe) {
            return ModType.byId(PmmoRSModule.TYPE_ID);
        }
        if (className.startsWith("net.blay09.mods.farmingforblockheads.")) {
            return ModType.byId("farmingforblockheads");
        }
        if (recipe instanceof Recipe<?> r) {
            var claimed = ModRecipeHandlers.claimFor(r).winner();
            if (claimed != null) {
                ModType claimedType = claimed.modType(r);
                if (claimedType != ModType.GENERIC) return claimedType;
            }
            ModType mt = ModType.classifyRecipe(r);
            if (mt != null) return mt;
        }
        ModType jeiType = ModType.findByRecipeClass(className);
        if (jeiType != null) return jeiType;
        return ModType.GENERIC;
    }

    static boolean supportsGuiWithRegCheck(String blockKey, @Nullable String blockRegKey) {
        if (!BindingEventHandler.supportsGuiByBlockKey(blockKey)) return false;
        if (blockRegKey != null) {
            var rl = ResourceLocation.tryParse(blockRegKey);
            if (rl != null) {
                var block = ForgeRegistries.BLOCKS.getValue(rl);
                if (block != null) {
                    var target = BindingEventHandler.CLASS_TARGET_MAP
                            .get(block.getClass().getName());
                    if (target != null && !target.supportsGui) return false;
                }
            }
        }
        return true;
    }
}
