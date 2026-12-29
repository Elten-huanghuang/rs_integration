package com.huanghuang.rsintegration.mixin.plugin;

import com.huanghuang.rsintegration.mixin.tacz.TaczMixinTargets;
import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Conditionally applies mixins targeting optional mods via bytecode/resource probing
 * (never {@code Class.forName()}, which causes re-entrant mixin transformation crashes).
 */
public final class RSIntegrationMixinPlugin implements IMixinConfigPlugin {
    private static final String MODERN_API_MARKER =
            "com.wintercogs.beyonddimensions.api.menu.interaction.SlotInteractions";
    private static final String MODERN_TERMINAL_SCREEN =
            "com.wintercogs.beyonddimensions.client.ui.storage.StorageScreen";
    private static final String RS_NETWORK = "com.refinedmods.refinedstorage.api.network.INetwork";

    private record Rule(Predicate<String> match, BiPredicate<String, String> allow) {}

    private static final List<Rule> RULES = List.of(
            contains(".alexsmobs.", (t, m) ->
                    hasMethod("com.github.alexthe666.alexsmobs.inventory.MenuTransmutationTable", "transmute", "(Lnet/minecraft/world/entity/player/Player;I)V")
                    && hasField("com.github.alexthe666.alexsmobs.inventory.MenuTransmutationTable", "table", "Lcom/github/alexthe666/alexsmobs/tileentity/TileEntityTransmutationTable;")
                    && hasMethod("com.github.alexthe666.alexsmobs.inventory.MenuTransmutationTable", "<init>", "(ILnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/inventory/ContainerLevelAccess;Lnet/minecraft/world/entity/player/Player;Lcom/github/alexthe666/alexsmobs/tileentity/TileEntityTransmutationTable;)V")
                    && hasField("com.github.alexthe666.alexsmobs.tileentity.TileEntityTransmutationTable", "rerollPlayerUUID", "Ljava/util/UUID;")
                    && hasMethod("com.github.alexthe666.alexsmobs.tileentity.TileEntityTransmutationTable", "randomizeResults", "(Lnet/minecraft/world/entity/player/Player;)V")
                    && hasMethod("com.github.alexthe666.alexsmobs.tileentity.TileEntityTransmutationTable", "getPossibility", "(I)Lnet/minecraft/world/item/ItemStack;")
                    && hasField("com.github.alexthe666.alexsmobs.config.AMConfig", "transmutingExperienceCost", "I")
                    && isClassPresent(t)),
            contains(".taxfreelevels.", (t, m) -> !isClassPresent("io.github.fourmisain.taxfreelevels.TaxFreeLevels") && isClassPresent(t)),
            ends(".beyonddimensions.BDFluidContainerMixin", (t, m) -> !isModernBeyondDimensions()
                    && hasMethod(t, "customClickHandler", "(ILcom/wintercogs/beyonddimensions/api/storage/key/KeyAmount;IZ)V")
                    && isClassPresent("com.wintercogs.beyonddimensions.common.menu.widget.slot.DisorderedStackTypedSlot")),
            ends(".beyonddimensions.BdFurnaceOutputMixin", (t, m) -> hasMethod(t, "workEnd", "()V")
                    && hasField(t, "quickChecks", "Ljava/util/List;")
                    && hasField(t, "recipeType", "Lnet/minecraft/world/item/crafting/RecipeType;")),
            ends(".farmersspell.AlchemistPotMixin", (t, m) -> hasMethods(t, "moveMealToOutput:()V", "useStoredContainersOnMeal:()V")
                    && hasField(t, "inventory", "Lnet/minecraftforge/items/ItemStackHandler;")
                    && hasField(t, "scrollHandler", "Lnet/minecraftforge/items/ItemStackHandler;")),
            ends(".beyonddimensions.BDFluidContainerModifiersMixin", (t, m) -> isModernBeyondDimensions()
                    && hasMethod(t, "customClickHandler", "(ILcom/wintercogs/beyonddimensions/api/storage/key/KeyAmount;II)V")
                    && isClassPresent("com.wintercogs.beyonddimensions.common.menu.widget.slot.DisorderedStackTypedSlot")),
            ends(".tacz.GunHudOverlayAmmoMixin", (t, m) -> isClassPresent(t) && isClassPresent("com.tacz.guns.api.item.IAmmo")
                    && hasField(t, TaczMixinTargets.GUN_HUD_CACHE_INVENTORY_AMMO_FIELD, TaczMixinTargets.GUN_HUD_CACHE_INVENTORY_AMMO_DESCRIPTOR)
                    && hasField(t, TaczMixinTargets.GUN_HUD_CHECK_AMMO_TIMESTAMP_FIELD, TaczMixinTargets.GUN_HUD_CHECK_AMMO_TIMESTAMP_DESCRIPTOR)
                    && hasMethod(t, TaczMixinTargets.GUN_HUD_HANDLE_CACHE_COUNT, TaczMixinTargets.GUN_HUD_HANDLE_CACHE_COUNT_DESCRIPTOR)
                    && hasResonanceBackend()),
            contains(".tacz.", (t, m) -> isClassPresent(t) && isClassPresent("com.tacz.guns.api.item.IAmmo") && hasResonanceBackend()),
            contains(".aetherworks.", (t, m) -> isClassPresent(t)),
            ends(".obscuretooltips.ObscureTooltipLegacyStyleMixin",
                    (t, m) -> hasMethod(t, "getStyleFor", "(Lnet/minecraft/world/item/ItemStack;)Ljava/util/Optional;")),
            contains(".obscuretooltips.", (t, m) -> hasMethod(t, "isIgnored", "(Lnet/minecraft/world/item/Item;)Z")),
            contains(".modernui.LovinBitmap", (t, m) -> lovinBitmapFontPresent()),
            ends(".modernui.LovinTextLayoutMixin", (t, m) -> lovinBitmapFontPresent()
                    && hasField(t, "mGlyphs", "[I") && hasField(t, "mGlyphFlags", "[I")
                    && hasMethods(t, "getFont:(I)Licyllis/modernui/graphics/text/Font;",
                    "getGlyphs:(I)[Licyllis/modernui/mc/text/GLBakedGlyph;",
                    "getGlyphsUniformScale:(F)[Licyllis/modernui/mc/text/GLBakedGlyph;")
                    && hasMethods("icyllis.modernui.mc.text.GlyphManager",
                    "getInstance:()Licyllis/modernui/mc/text/GlyphManager;",
                    "lookupGlyph:(Licyllis/modernui/graphics/text/Font;II)Licyllis/modernui/mc/text/GLBakedGlyph;")),
            contains(".modernui.", (t, m) -> hasMethods(t, "onRenderTooltipH:(Lnet/minecraftforge/client/event/RenderTooltipEvent$Pre;)V",
                    "onRenderTooltipL:(Lnet/minecraftforge/client/event/RenderTooltipEvent$Pre;)V")),
            ends(".arsnouveau.AbstractSourceMachineLongTransferMixin", (t, m) -> isClassPresent(t)
                    && isClassPresent("com.hollingsworth.arsnouveau.api.source.ISourceTile")
                    && hasMethods(t, "getTransferRate:(Lcom/hollingsworth/arsnouveau/api/source/ISourceTile;Lcom/hollingsworth/arsnouveau/api/source/ISourceTile;)I",
                            "getTransferRate:(Lcom/hollingsworth/arsnouveau/api/source/ISourceTile;Lcom/hollingsworth/arsnouveau/api/source/ISourceTile;I)I")),
            ends(".untileternity.ImFullInventoryHelperMixin", (t, m) -> isClassPresent(t) && hasMethod(t, "hasImFullItem") && hasResonanceBackend()),
            ends(".untileternity.VibrantAmethystBlessingEventsMixin", (t, m) -> isClassPresent(t) && hasMethod(t, "onPlayerTick") && hasResonanceBackend()),
            ends(".goeticlegacy.GoldenCardQueryMixin", (t, m) -> hasResonanceBackend()
                    && hasMethod(t, "activeMask", "(Lnet/minecraft/world/entity/player/Player;)I")),
            ends(".goeticlegacy.GoldenBookPassivesMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t,
                            "carrier:(Lnet/minecraft/world/item/ItemStack;)Z",
                            "activeCarriers:(Lnet/minecraft/world/entity/player/Player;)Ljava/util/List;",
                            "collect:(Lnet/minecraft/world/entity/player/Player;Ljava/util/function/Predicate;)Ljava/util/Set;",
                            "findFirst:(Lnet/minecraft/world/entity/player/Player;Ljava/util/function/Predicate;)Lnet/minecraft/world/item/ItemStack;")),
            ends(".goeticlegacy.GoldenBookLuckMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t,
                            "bonus:(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/item/ItemStack;)I",
                            "highest:(Lnet/minecraft/server/level/ServerPlayer;)D",
                            "scaledBonus:(I)D")),
            ends(".tarotcards.TarotItemMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t, "hasTarot:(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/Item;)Z",
                            "isActivated:(Lnet/minecraft/world/item/ItemStack;)Z")
                    && isClassPresent("shiroroku.tarotcards.Item.TarotDeck.TarotDeckItem")
                    && hasFields("shiroroku.tarotcards.Configuration", "require_card_in_curio", "tarot_deck_applies_effects")),
            contains(".cthulhucreatures.", (t, m) -> isClassPresent(t) && (hasMethod(t, "m_6875_") || hasMethod(t, "stillValid"))),
            containsAny((t, m) -> isClassPresent(RS_NETWORK) && isClassPresent(t), ".simplebackups.", ".ftbbackups2."),
            ends(".sophisticatedbackpacks.StorageScreenFluidFilterMixin", (t, m) -> hasMethod(t, "renderStack")),
            ends(".sophisticatedbackpacks.StorageGhostIngredientHandlerMixin", (t, m) -> isClassPresent("mezz.jei.api.ingredients.ITypedIngredient") && hasMethod(t, "getTargetsTyped")),
            contains("constructionwand.", (t, m) -> allPresent(t, "thetadev.constructionwand.basics.WandUtil", "thetadev.constructionwand.wand.supplier.SupplierInventory")),
            contains(".craftflow.", (t, m) -> allPresent(t, "com.ybm.craftflow.CraftFlow")),
            ends(".ironsspellbooks.SpellConfigManagerMixin", (t, m) -> hasMethod(t, "buildConfigManager", "(Ljava/util/Map;Z)Z")
                    && hasMethod("io.redspace.ironsspellbooks.api.spells.AbstractSpell", "resetRarityWeights", "()V")),
            containsAny((t, m) -> isClassPresent(t) && hasResonanceBackend(), "malum.TouchOfDarknessHandlerMixin", "malum.VoidConduitBlockEntityMixin"),
            ends(".malum.SpiritAltarParticleEffectsMixin", (t, m) -> isClassPresent(t) && hasMethod(t, "passiveSpiritAltarParticles")),
            ends(".malum.AltarCraftingHelperMixin", (t, m) -> hasMethods(t,
                    "capturePedestals:(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Ljava/util/List;",
                    "capturePedestals:(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;III)Ljava/util/List;")),
            ends(".malum.AbstractSpiritListMalumRecipeMixin", (t, m) -> hasMethod(t, "doSpiritsMatch")
                    && isClassPresent("com.sammy.malum.common.recipe.SpiritInfusionRecipe")),
            ends(".malum.SpiritCrucibleOutputMixin", (t, m) -> hasField(t, "recipe", "Lcom/sammy/malum/common/recipe/SpiritFocusingRecipe;")
                    && countEntitySpawns(t, "craft", "()V", "net/minecraft/world/level/Level", "addFreshEntity", "m_7967_", 2)),
            ends(".eidolon.BrazierOutputMixin", (t, m) -> hasMethod(t, "startBurning")),
            ends(".eidolon.CraftingRitualOutputMixin", (t, m) -> countEntitySpawns(t, "start",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Lelucent/eidolon/api/ritual/Ritual$RitualResult;",
                    "net/minecraft/world/level/Level", "addFreshEntity", "m_7967_", 1)),
            ends(".botania.BreweryOutputMixin", (t, m) -> countEntitySpawns(t, "commonTick",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lvazkii/botania/common/block/block_entity/BreweryBlockEntity;)V",
                    "net/minecraft/world/level/Level", "addFreshEntity", "m_7967_", 1)),
            ends(".emi.RecipeDisplayMixin", (t, m) -> isClassPresent("dev.emi.emi.screen.RecipeDisplay") && hasMethod(t, "getWidgets")),
            ends(".emi.EmiScreenSpaceOverlayMixin", (t, m) -> isClassPresent("dev.emi.emi.screen.EmiScreenManager$ScreenSpace") && hasMethod(t, "render")),
            ends(".emi.RecipeDefaultButtonWidgetMixin", (t, m) -> isClassPresent("dev.emi.emi.widget.RecipeDefaultButtonWidget") && hasMethod(t, "mouseClicked")),
            ends(".emi.RecipeButtonWidgetMixin", (t, m) -> isClassPresent("dev.emi.emi.widget.RecipeButtonWidget")),
            contains("farmandcharm.NativeRecipeBookWidgetMixin", (t, m) -> allPresent(t, "net.satisfy.farm_and_charm.client.recipebook.CookingPotRecipeBook")),
            contains("farmandcharm.NativeRecipeBookScreenMixin", (t, m) -> isClassPresent(t) && hasMethod(t, "m_88315_")),
            containsAny((t, m) -> isClassPresent(t) && hasMethod(t, "m_7856_"), "farmandcharm.CookingPotGuiMixin", "farmandcharm.RoasterGuiMixin"),
            new Rule(RSIntegrationMixinPlugin::isYzzzOwnedRefinedStorageMixin, (t, m) -> {
                String simple = m.substring(m.lastIndexOf('.') + 1);
                boolean jeiReady = !m.endsWith(".refinedstorage.IngredientTrackerMixin")
                        || isClassPresent("mezz.jei.api.gui.ingredient.IRecipeSlotView");
                return jeiReady && isClassPresent(RS_NETWORK) && isClassPresent(t)
                        && !isClassPresent("me.realseek.yzzzfix.mixin.refinedstorage." + simple);
            }),
            endsAny((t, m) -> allPresent(RS_NETWORK, t, "mezz.jei.api.gui.ingredient.IRecipeSlotView"),
                    ".refinedstorage.UnifiedGridIngredientTrackerMixin",
                    ".refinedstorage.GridRecipeTransferSmithingMixin"),
            ends(".refinedstorage.PatternNetworkIdentityMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasMethods(t, "readFromNbt:(Lnet/minecraft/nbt/CompoundTag;)Lcom/refinedmods/refinedstorage/api/network/INetwork;",
                            "writeToNbt:(Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/nbt/CompoundTag;")),
            ends(".refinedstorage.NativePatternWriteNetworkMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && exactlyOneCall(t, "insertItem",
                            "(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;",
                            "com/refinedmods/refinedstorage/api/storage/IStorage", "getAccessType",
                            "()Lcom/refinedmods/refinedstorage/api/storage/AccessType;")
                    && exactlyOneCall(t, "insertFluid",
                            "(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;",
                            "com/refinedmods/refinedstorage/api/storage/IStorage", "getAccessType",
                            "()Lcom/refinedmods/refinedstorage/api/storage/AccessType;")),
            ends(".refinedstorage.OwnedPatternTaskMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "network", "Lcom/refinedmods/refinedstorage/api/network/INetwork;")
                    && hasMethods(t, "<init>:(Lcom/refinedmods/refinedstorage/api/network/INetwork;Lnet/minecraft/nbt/CompoundTag;)V",
                            "writeToNbt:(Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/nbt/CompoundTag;",
                            "update", "onCancelled", "onTrackedInsert")
                    && exactlyOneCall(t, "update", "()Z",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertItem",
                            "(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;")
                    && exactlyOneCall(t, "update", "()Z",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertFluid",
                            "(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;")
                    && exactlyOneCall(t, "onTrackedInsert", "(Lnet/minecraftforge/fluids/FluidStack;I)I",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertFluid",
                            "(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;")
                    && exactlyOneCall(t, "onTrackedInsert", "(Lnet/minecraft/world/item/ItemStack;I)I",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertItem",
                            "(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;")
                    && exactlyOneCall(t, "onCancelled", "()V",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertItem",
                            "(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;")
                    && exactlyOneCall(t, "onCancelled", "()V",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertFluid",
                            "(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;")),
            ends(".refinedstorage.CraftingNodeRootWritebackMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && exactlyOneCall(t, "update",
                            "(Lcom/refinedmods/refinedstorage/api/network/INetwork;ILcom/refinedmods/refinedstorage/apiimpl/autocrafting/task/v6/node/NodeList;Lcom/refinedmods/refinedstorage/api/storage/disk/IStorageDisk;Lcom/refinedmods/refinedstorage/api/storage/disk/IStorageDisk;Lcom/refinedmods/refinedstorage/apiimpl/autocrafting/task/v6/node/NodeListener;)V",
                            "com/refinedmods/refinedstorage/api/network/INetwork", "insertItem",
                            "(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;")),
            ends(".refinedstorage.PatternCraftingManagerMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "network", "Lcom/refinedmods/refinedstorage/api/network/INetwork;")
                    && exactlyOneCall(t, "updateTasks", "()Z",
                            "com/refinedmods/refinedstorage/api/autocrafting/task/ICraftingTask", "update", "()Z")
                    && exactlyOneCall(t, "processTasksToCancel", "()V",
                            "java/util/Map", "containsKey", "(Ljava/lang/Object;)Z")
                    && exactlyOneCall(t, "processTasksToCancel", "()V",
                            "java/util/Map", "remove", "(Ljava/lang/Object;)Ljava/lang/Object;")),
            endsAny((t, m) -> isClassPresent(RS_NETWORK)
                            && hasField(t, "parent", "Lcom/refinedmods/refinedstorage/api/storage/disk/IStorageDisk;"),
                    ".refinedstorage.accessor.PatternItemWrapperAccessor",
                    ".refinedstorage.accessor.PatternFluidWrapperAccessor"),
            ends(".refinedstorage.accessor.PatternTaskAccessor", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "network", "Lcom/refinedmods/refinedstorage/api/network/INetwork;")
                    && hasField(t, "nodes", "Lcom/refinedmods/refinedstorage/apiimpl/autocrafting/task/v6/node/NodeList;")
                    && hasField(t, "toExtractInitial", "Lcom/refinedmods/refinedstorage/api/util/IStackList;")
                    && hasField(t, "toExtractInitialFluids", "Lcom/refinedmods/refinedstorage/api/util/IStackList;")
                    && hasField(t, "internalStorage", "Lcom/refinedmods/refinedstorage/api/storage/disk/IStorageDisk;")
                    && hasField(t, "internalFluidStorage", "Lcom/refinedmods/refinedstorage/api/storage/disk/IStorageDisk;")),
            ends(".refinedstorage.accessor.PatternNodeRequirementsAccessor", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "itemRequirements", "Ljava/util/Map;")
                    && hasField(t, "fluidRequirements", "Ljava/util/Map;")
                    && hasField(t, "itemsNeededPerCraft", "Ljava/util/Map;")
                    && hasField(t, "fluidsNeededPerCraft", "Ljava/util/Map;")),
            ends(".refinedstorage.accessor.PatternRecipeAccessor", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "recipe", "Lnet/minecraft/world/item/crafting/CraftingRecipe;")),
            ends(".refinedstorage.CraftingTaskMixin", (t, m) -> allPresent(
                    "com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager",
                    "dev.ftb.mods.ftbquests.quest.ServerQuestFile", "dev.ftb.mods.ftbquests.quest.TeamData")
                    && hasField(t, "network", "Lcom/refinedmods/refinedstorage/api/network/INetwork;")
                    && hasMethod(t, "update", "()Z")),
            containsAny((t, m) -> allPresent(
                    "com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager",
                    "dev.ftb.mods.ftbquests.quest.ServerQuestFile", "dev.ftb.mods.ftbquests.quest.TeamData")
                    && isClassPresent(t),
                    "refinedstorage.CraftingManagerMixin", "refinedstorage.ItemGridHandlerMixin"),
            ends(".refinedstorage.GridTransferMessageAccessor", (t, m) -> isClassPresent(RS_NETWORK)
                    && hasField(t, "recipe")),
            ends(".refinedstorage.GridViewImplLegacySortMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && isClassPresent(t) && isVerifiedLegacyGridSort()),
            ends(".refinedstorage.GridViewImplForceSortMixin", (t, m) -> isClassPresent(RS_NETWORK)
                    && isClassPresent(t) && !isVerifiedLegacyGridSort()),
            contains(".refinedstorage.", (t, m) -> isClassPresent(RS_NETWORK) && isClassPresent(t)),
            contains("goetydelight.BlockFinderCompatMixin", (t, m) -> allPresent("com.Polarice3.Goety.utils.BlockFinder", "net.v_black_cat.goetydelight.effect.ModEffects")),
            contains("goety.DarkAltarSoulSourceMixin", (t, m) -> isClassPresent(t) && hasMethod(t, "checkCage")),
            contains("goety.CursedCageSoulSourceMixin", (t, m) -> isClassPresent(t) && hasMethods(t, "getSouls", "decreaseSouls")),
            contains("goety.SoulCandlestickSoulSourceMixin", (t, m) -> isClassPresent(t) && hasMethods(t, "checkCage", "getSouls", "drainSouls")),
            contains("goety.SEHelperSoulGainMixin", (t, m) -> isClassPresent("com.Polarice3.Goety.utils.SEHelper") && hasMethod(t, "increaseSouls")),
            contains("goety.SEHelperSoulLossMixin", (t, m) -> isClassPresent("com.Polarice3.Goety.utils.SEHelper") && hasMethod(t, "decreaseSESouls")),
            contains("goety.SEImpSoulGainMixin", (t, m) -> isClassPresent("com.Polarice3.Goety.common.capabilities.soulenergy.SEImp") && hasField(t, "soulEnergy") && hasMethod(t, "increaseSE")),
            containsAny((t, m) -> isClassPresent(t) && hasMethod(t, "findCandlesticks"), "goety.NecroBrazierVirtualCandleMixin", "goety.BrewCauldronVirtualCandleMixin"),
            contains("distantworlds.LithumCoreUpdateTickProcedureMixin", (t, m) -> isClassPresent("net.mcreator.distantworlds.procedures.LithumCoreUpdateTickProcedure")),
            ends(".distantworlds.DistantWorldsItemHelperMixin", (t, m) -> isClassPresent("net.mcreator.distantworlds.block.LithumCoreBlock") && isClassPresent(t)),
            contains("apotheosis.EnchLibraryScreenMixin", (t, m) -> isClassPresent("dev.shadowsoffire.apotheosis.ench.library.EnchLibraryScreen") && hasField(t, "filter")),
            contains("apotheosis.ReforgingMenuRestockMixin", (t, m) -> isClassPresent("dev.shadowsoffire.apotheosis.adventure.affix.reforging.ReforgingMenu") && hasMethod(t, "m_6199_")),
            contains("placebo.PlaceboContainerMenuMixin", (t, m) -> isClassPresent("dev.shadowsoffire.placebo.menu.PlaceboContainerMenu") && hasField(t, "level")),
            contains("placebo.PlaceboBlockEntityMenuMixin", (t, m) -> isClassPresent("dev.shadowsoffire.placebo.menu.BlockEntityMenu") && hasMethod(t, "<init>")),
            contains("crockpot.CrockPotMenuMixin", (t, m) -> hasField(t, "blockEntity")),
            contains("ironfurnaces.BlockIronFurnaceTileBaseMixin", (t, m) -> isClassPresent("ironfurnaces.tileentity.furnaces.BlockIronFurnaceTileBase")),
            contains("betterfurnaces.SmeltingBlockEntityMixin", (t, m) ->
                    hasMethods(t, "getUpdatedType:()I", "getInputs:()[I", "getOutputs:()[I", "getFuelIndexes:()[I",
                            "smeltItem:(Lnet/minecraft/world/item/crafting/AbstractCookingRecipe;II)V",
                            "handleAutoIO:()V", "grabRecipe", "getResult", "getUpgradeIndexes", "getCookTime", "getAutoInput")
                            && hasField(t, "recipeType") && hasField(t, "cookTime") && hasField(t, "furnaceBurnTime")),
            contains("itemcollectors.CollectorBlockEntityMixin", (t, m) -> isClassPresent("com.supermartijn642.itemcollectors.CollectorBlockEntity") && hasMethods(t, "update", "getAffectedArea")),
            containsAny((t, m) -> allPresent(t, RS_NETWORK, "com.refinedmods.refinedstorage.api.util.Action"), "sophisticatedbackpacks.InventoryInteractionHelperMixin", "reliquary.PyromancerStaffMixin"),
            contains("forbidden.ClibanoMainBlockEntityAccessor", (t, m) -> isClassPresent("com.stal111.forbidden_arcanus.common.block.entity.clibano.ClibanoMainBlockEntity") && hasMethod(t, "getBurnDuration")),
            contains("wizardsreborn.accessor.ArcaneWorkbenchBlockEntityAccessor", (t, m) -> isClassPresent("mod.maxbogomol.wizards_reborn.common.block.arcane_workbench.ArcaneWorkbenchBlockEntity")
                    && hasFields(t, "itemHandler", "itemOutputHandler", "startCraft", "wissenInCraft", "wissen") && hasMethod(t, "wissenWandFunction")),
            contains("wizardsreborn.accessor.ArcaneIteratorBlockEntityAccessor", (t, m) -> hasFields(t, "startCraft", "wissenInCraft", "wissenIsCraft", "experienceIsCraft", "healthIsCraft", "wissen")
                    && hasMethods(t, "wissenWandFunction", "getPedestals", "getMainPedestal")),
            contains("wizardsreborn.accessor.WissenCrystallizerBlockEntityAccessor", (t, m) -> hasFields(t, "startCraft", "wissenInCraft", "wissen") && hasMethod(t, "wissenWandFunction")),
            contains("wizardsreborn.accessor.CrystalBlockEntityAccessor", (t, m) -> hasFields(t, "startRitual", "cooldown") && hasMethod(t, "wissenWandFunction")),
            ends(".wizardsreborn.CrystalBlockOutputMixin", (t, m) -> hasMethod(t, "getCrystalRitual")),
            ends(".wizardsreborn.CrystalInfusionOutputMixin", (t, m) -> callsEntitySpawn(t, "end",
                    "(Lmod/maxbogomol/wizards_reborn/common/block/crystal/CrystalBlockEntity;)V", "net/minecraft/world/level/Level", "addFreshEntity", "m_7967_")),
            ends(".touhoulittlemaid.AltarRecipeOutputMixin", (t, m) -> callsEntitySpawn(t, "spawnOutputEntity",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lcom/github/tartaricacid/touhoulittlemaid/inventory/AltarRecipeInventory;)V",
                    "net/minecraft/server/level/ServerLevel", "tryAddFreshEntityWithPassengers", "m_8860_")),
            ends(".touhoulittlemaid.PersonalityBattleDeviceMixin", (t, m) -> hasResonanceBackend()
                    && hasBattleDeviceStorage(t)),
            ends(".touhoulittlemaid.PersonalityMemoriesMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t,
                    "visit:(Lnet/minecraft/server/level/ServerPlayer;Lcn/blockforge/touhou_little_maid_personality/ripple/Memories$Work;)V",
                    "visitBow:(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;Lcn/blockforge/touhou_little_maid_personality/ripple/Memories$Work;)V")),
            ends(".touhoulittlemaid.PersonalityRecordsMixin", (t, m) -> hasResonanceBackend()
                    && hasRecordLoops(t)),
            ends(".touhoulittlemaid.PersonalityVowMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t, "stackCarriesBoundVowFor:(Lnet/minecraft/world/item/ItemStack;Ljava/util/UUID;)Z",
                    "playerCarriesStoredVowMaid:(Lnet/minecraft/server/level/ServerPlayer;)Z",
                    "hasAnyTraceOfVowMaid:(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;)Z")),
            ends(".touhoulittlemaid.PersonalityVowExistenceMixin", (t, m) -> hasResonanceBackend()
                    && hasMethods(t, "stackContains:(Lnet/minecraft/world/item/ItemStack;Ljava/lang/String;)Z",
                    "foundInOnlinePlayer:(Lnet/minecraft/server/MinecraftServer;Ljava/lang/String;)Z")),
            contains("InventoryHelperExternalItemMixin", (t, m) -> hasMethod(t, "runPickupOnPickupResponseUpgrades")),
            contains("PlayerInventoryProviderMixin", (t, m) -> hasMethod(t, "runOnBackpacks")),
            contains("ftbquests.SubmitTaskMessageMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.net.SubmitTaskMessage") && hasMethod(t, "handle")),
            contains("ftbquests.InventoryTaskAutoSubmissionMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.util.FTBQuestsInventoryListener") && hasMethod(t, "lambda$detect$0")),
            contains("ftbquests.TeamDataAutoCompletionMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.quest.TeamData") && hasMethods(t, "checkAutoCompletion", "setCompleted")),
            contains("ftbquests.ClaimAllRewardsMessageMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.net.ClaimAllRewardsMessage") && hasMethod(t, "lambda$handle$1")),
            contains("ftbquests.ItemRewardMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.quest.reward.ItemReward") && hasMethod(t, "claim")),
            contains("ftbquests.accessor.ItemTaskSequenceAccessor", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.quest.task.Task") && hasMethod(t, "checkTaskSequence")),
            contains("ftbquests.FTBQuestsNetClientMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.client.FTBQuestsNetClient") && hasMethods(t, "syncTeamData", "updateTaskProgress")),
            ends(".ftbquests.TaskButtonEmiMixin", (t, m) -> allPresent(t, "dev.emi.emi.api.EmiApi")
                    && hasMethod(t, "onClicked", "(Ldev/ftb/mods/ftblibrary/ui/input/MouseButton;)V")),
            contains("ftbquests.OtherButtonsPanelBottomMixin", (t, m) -> allPresent("dev.ftb.mods.ftbquests.client.gui.quests.OtherButtonsPanelBottom", "dev.ftb.mods.ftblibrary.icon.Icons") && hasMethod(t, "addWidgets")),
            contains("ftbquests.OtherButtonsPanelTopMixin", (t, m) -> allPresent("dev.ftb.mods.ftbquests.client.gui.quests.OtherButtonsPanelTop", "dev.ftb.mods.ftblibrary.icon.Icons") && hasMethod(t, "addWidgets")),
            contains("ftbquests.ClearRepeatCooldownMessageMixin", (t, m) -> isClassPresent("dev.ftb.mods.ftbquests.net.ClearRepeatCooldownMessage") && hasMethod(t, "lambda$handle$0")),
            contains("namelesstrinkets", (t, m) -> isClassPresent("com.cozary.nameless_trinkets.items.trinkets.SuperMagnet") && hasMethod(t, "curioTick")),
            contains("YuushaNineSwordBooks", (t, m) -> allPresent(t, "mods.flammpfeil.slashblade.item.ItemSlashBlade")),
            contains("slashblade.RecipeManagerMixin", (t, m) -> isClassPresent("mods.flammpfeil.slashblade.recipe.SlashBladeSmithingRecipe$Serializer")),
            contains("AddonEventHandler", (t, m) -> allPresent(t, "com.aizistral.enigmaticlegacy.handlers.SuperpositionHandler")),
            ends(".enigmaticlegacy.SuperpositionHandlerMixin", (t, m) -> hasResonanceBackend() && hasMethod(t, "hasItem")),
            ends(".enigmaticaddons.AvariceRingMixin", (t, m) -> hasResonanceBackend() && hasMethod(t, "getDamageBoost")),
            contains("enigmaticaddons.ArtificialFlowerMixin", (t, m) -> isClassPresent("auviotre.enigmatic.addon.handlers.SuperAddonHandler")
                    && hasMethod(t, "onEffectApply") && hasMethod("auviotre.enigmatic.addon.handlers.SuperAddonHandler", "getAllItem")),
            ends(".enigmaticaddons.RevivalLeafMixin", (t, m) -> isClassPresent("auviotre.enigmatic.addon.contents.items.RevivalLeaf")
                    && hasMethods(t, "curioTick", "handleFlight")),
            ends(".wizardterracurios.BuffItemMixin", (t, m) -> hasResonanceBackend() && isClassPresent(t)),
            contains("moonstone.NineSwordBooks", (t, m) -> allPresent(t, "top.theillusivec4.curios.api.SlotContext")),
            contains("terraequipment.AutoPotionTickerMixin", (t, m) -> allPresent("com.inolia_zaicek.terra_equipment.util.AutoPotionTicker",
                    "com.inolia_zaicek.terra_equipment.item.EffectPotionItem", "com.inolia_zaicek.terra_equipment.config.TEConfig") && hasMethod(t, "onPlayerTick")),
            contains("sophisticatedbackpacks.StorageContainerMenuBaseMixin", (t, m) -> hasMethod(t, "getOpenContainer")),
            containsAny((t, m) -> hasMethod(t, "getFilterLogic"),
                    "sophisticatedbackpacks.RestockUpgradeWrapperMixin", "sophisticatedbackpacks.RefillUpgradeWrapperMixin",
                    "sophisticatedbackpacks.FeedingUpgradeWrapperMixin", "sophisticatedbackpacks.CompactingUpgradeWrapperMixin",
                    "sophisticatedbackpacks.PickupUpgradeWrapperMixin"),
            contains("sophisticatedbackpacks.MagnetUpgradeWrapperMixin", (t, m) -> hasMethods(t, "getFilterLogic", "shouldPickupItems")),
            contains("jei.accessor.BookmarkOverlayAccessor", (t, m) -> hasField(t, "bookmarkList")),
            ends("jei.BookmarkOverlayConfigButtonMixin", (t, m) -> hasLegacyJeiInputApi()
                    && (isClassPresent("mezz.jei.gui.overlay.IngredientGridWithNavigation")
                        || isClassPresent("mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation"))
                    && hasField(t, "bookmarkButton", "Lmezz/jei/gui/elements/GuiIconToggleButton;")
                    && hasField("mezz.jei.gui.elements.GuiIconToggleButton", "button", "Lmezz/jei/gui/elements/GuiIconButton;")
                    && hasField(t, "screenPropertiesCache", "Lmezz/jei/gui/overlay/ScreenPropertiesCache;")
                    && hasMethods(t, "hasRoom:()Z", "getDisplayArea", "updateBounds", "createInputHandler")),
            ends("jei.BookmarkListChangeMixin", (t, m) -> isClassPresent("mezz.jei.gui.bookmarks.BookmarkList")
                    && hasMethods(t, "add:(Lmezz/jei/gui/bookmarks/IBookmark;)Z", "remove:(Lmezz/jei/gui/bookmarks/IBookmark;)Z")),
            contains("easyvillagers.EasyVillagersTradeLockMixin", (t, m) -> isClassPresent("de.maxhenkel.easyvillagers.events.GuiEvents") && hasMethod(t, "onCycleTrades")),
            contains("retraining.RetrainingTradeLockMixin", (t, m) -> isClassPresent("com.mrbysco.retraining.CommonRetraining") && hasMethod(t, "resetTrades")),
            contains("tradecycling.TradeCyclingTradeLockMixin", (t, m) -> isClassPresent("de.maxhenkel.tradecycling.TradeCyclingMod") && hasMethod(t, "onCycleTrades")),
            contains("traderefresh.TradeRefreshTradeLockMixin", (t, m) -> isClassPresent("dev.xkmc.traderefresh.network.RefreshToServer") && hasMethod(t, "handle")),
            contains("jei.GuiIconToggleButtonAccessor", (t, m) -> hasField(t, "button")),
            contains("jei.RecipeGuiLayoutsMixin", (t, m) -> hasField(t, "recipeLayoutsWithButtons")),
            ends(".jei.AlchemistCauldronRecipeCategoryMixin", (t, m) -> isClassPresent("mezz.jei.api.gui.builder.IRecipeSlotBuilder")
                    && hasMethod(t, "setRecipe")),
            ends(".jei.RecipeBookmarkMixin", (t, m) -> isClassPresent("mezz.jei.api.recipe.category.IRecipeCategory")
                    && hasMethod(t, "create")),
            contains("jei.accessor.RecipesGuiMixin", (t, m) -> hasMethod(t, "updateLayout")),
            contains("jei.FluidContainerRecipeGuiLogicMixin", (t, m) -> hasField(t, "recipeManager", "Lmezz/jei/api/recipe/IRecipeManager;")
                    && hasField(t, "recipeTransferManager", "Lmezz/jei/api/recipe/transfer/IRecipeTransferManager;")
                    && hasField(t, "state", "Lmezz/jei/gui/recipes/lookups/ILookupState;")
                    && hasMethods(t, "setState:(Lmezz/jei/gui/recipes/lookups/ILookupState;Z)Z", "showCategories:(Ljava/util/List;)Z", "tick")),
            ends("jei.IngredientFilterMixin", (t, m) -> hasMethods(t, "invalidateCache:()V",
                    "notifyListenersOfChange:()V", "getElements:()Ljava/util/List;")),
            contains("jei.GuiTextFieldFilterAccessor", (t, m) -> isClassPresent("mezz.jei.gui.input.GuiTextFieldFilter") && hasField(t, "area")),
            contains("jei.IngredientListOverlayTetraSortMixin", (t, m) -> hasLegacyJeiInputApi()
                    && hasField(t, "searchField", "Lmezz/jei/gui/input/GuiTextFieldFilter;")
                    && hasField("mezz.jei.gui.input.GuiTextFieldFilter", "area", "Lmezz/jei/common/util/ImmutableRect2i;")
                    && hasMethods(t, "updateBounds", "drawScreen", "createInputHandler")),
            ends("jei.RecipeBookmarkButtonControllerMixin", (t, m) -> allPresent("mezz.jei.gui.recipes.RecipeBookmarkButtonController",
                    "mezz.jei.api.gui.inputs.IJeiUserInput", "mezz.jei.api.gui.builder.ITooltipBuilder")),
            endsAny((t, m) -> hasLegacyJeiInputApi() && allPresent("mezz.jei.gui.recipes.RecipeBookmarkButton", "mezz.jei.gui.elements.GuiIconToggleButton"),
                    "jei.accessor.RecipeBookmarkButtonAccess", "jei.RecipeBookmarkButtonMixin", "jei.GuiIconToggleButtonInputHandlerMixin"),
            contains("tetra.WorkbenchScreenJeiPreviewMixin", (t, m) -> isClassPresent("se.mickelus.tetra.blocks.workbench.gui.WorkbenchScreen") && hasMethod(t, "m_88315_")),
            ends("jei.ElementSearchSolCarrotMixin", (t, m) -> isClassPresent("mezz.jei.gui.search.IElementSearch")
                    && implementsInterface(t, "mezz/jei/gui/search/IElementSearch")
                    && hasMethod(t, "getSearchResults", "(Lmezz/jei/gui/search/ElementPrefixParser$TokenInfo;)Ljava/util/Set;")),
            containsAny((t, m) -> isClassPresent(t) && hasMethod(t, "render"),
                    "jei.IngredientListRendererNetworkOverlayMixin", "jei.IngredientListRendererLegacyNetworkOverlayMixin"),
            contains("beyonddimensions.NetMagnetItemMixin", (t, m) -> isClassPresent("com.wintercogs.beyonddimensions.common.item.NetMagnetItem")
                    && (hasMethod(t, "workContent") || hasMethod(t, "pickUp"))),
            contains("beyonddimensions.DimensionsNetGuiAutoEatMixin", (t, m) -> !isModernBeyondDimensions()
                    && isClassPresent("com.wintercogs.beyonddimensions.client.gui.DimensionsNetGUI")
                    && !hasField(t, "leftButtonSidebar") && (hasMethod(t, "init") || hasMethod(t, "m_7856_"))),
            contains("beyonddimensions.DimensionsNetGuiSidebarMixin", (t, m) -> !isModernBeyondDimensions()
                    && isClassPresent("com.wintercogs.beyonddimensions.client.gui.DimensionsNetGUI")
                    && hasField(t, "leftButtonSidebar") && (hasMethod(t, "init") || hasMethod(t, "m_7856_"))),
            contains("beyonddimensions.BDBaseGuiOverlayMixin", (t, m) -> !isModernBeyondDimensions()
                    && isClassPresent("com.wintercogs.beyonddimensions.client.gui.BDBaseGUI")
                    && (hasMethod(t, "renderTooltip") || hasMethod(t, "m_280072_"))),
            contains("beyonddimensions.BDStorageScreenOverlayMixin", (t, m) -> isModernBeyondDimensions() && isClassPresent(MODERN_TERMINAL_SCREEN)),
            contains("beyonddimensions.BDStorageScreenAutoEatMixin", (t, m) -> isModernBeyondDimensions() && isClassPresent(MODERN_TERMINAL_SCREEN)
                    && (hasMethod(t, "init") || hasMethod(t, "m_7856_"))),
            contains("beyonddimensions.BdPageSelectionMixin", (t, m) -> isModernBeyondDimensions()
                    && isClassPresent("com.wintercogs.beyonddimensions.client.ui.base.BdPageSelection")
                    && hasMethod(t, "open", "(Ljava/lang/String;)V")),
            contains("majruszsdifficulty.MajruszItemHelperMixin", (t, m) -> isClassPresent("com.majruszlibrary.item.ItemHelper")),
            ends(".majruszsdifficulty.MajruszTreasureBagItemEntityMixin", (t, m) -> isClassPresent("com.majruszlibrary.item.ItemHelper") && isClassPresent(t))
    );

    private static Rule contains(String fragment, BiPredicate<String, String> allow) {
        return new Rule(m -> m.contains(fragment), allow);
    }

    private static Rule ends(String suffix, BiPredicate<String, String> allow) {
        return new Rule(m -> m.endsWith(suffix), allow);
    }

    private static Rule containsAny(BiPredicate<String, String> allow, String... fragments) {
        return new Rule(m -> { for (String f : fragments) if (m.contains(f)) return true; return false; }, allow);
    }

    private static Rule endsAny(BiPredicate<String, String> allow, String... suffixes) {
        return new Rule(m -> { for (String s : suffixes) if (m.endsWith(s)) return true; return false; }, allow);
    }

    private static boolean isModernBeyondDimensions() { return isClassPresent(MODERN_API_MARKER); }

    private static boolean lovinBitmapFontPresent() {
        String font = "icyllis.modernui.mc.text.BitmapFont";
        return hasField(font, "mName", "Lnet/minecraft/resources/ResourceLocation;")
                && hasField(font, "mGlyphs", "Lit/unimi/dsi/fastutil/ints/Int2ObjectOpenHashMap;")
                && hasField(font + "$Glyph", "advance", "F");
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        for (Rule rule : RULES) {
            if (rule.match.test(mixinClassName)) {
                return rule.allow.test(targetClassName, mixinClassName);
            }
        }
        return true;
    }

    private static boolean isVerifiedLegacyGridSort() {
        // 早期 Mixin 选择使用 Forge 已发现的真实 Mod 元数据，不能加载 RS 客户端类。
        var loading = FMLLoader.getLoadingModList();
        if (loading == null) return false;
        var file = loading.getModFileById("refinedstorage");
        return file != null && file.getMods().stream().anyMatch(mod ->
                "refinedstorage".equals(mod.getModId()) && "1.12.3".equals(mod.getVersion().toString()));
    }

    static boolean hasMatchingRule(String mixinClassName) {
        for (Rule rule : RULES) {
            if (rule.match.test(mixinClassName)) {
                return true;
            }
        }
        return false;
    }

    static boolean isYzzzOwnedRefinedStorageMixin(String mixinClassName) {
        return mixinClassName.endsWith(".refinedstorage.CraftingGridBehaviorMixin")
                || mixinClassName.endsWith(".refinedstorage.IngredientTrackerMixin");
    }

    static boolean hasLegacyJeiInputApi() { return hasLegacyJeiInputApi(RSIntegrationMixinPlugin.class.getClassLoader()); }

    static boolean hasLegacyJeiInputApi(ClassLoader loader) {
        return isClassPresent(loader, "mezz.jei.gui.input.IUserInputHandler")
                && isClassPresent(loader, "mezz.jei.gui.input.UserInput")
                && isClassPresent(loader, "mezz.jei.gui.input.handlers.CombinedInputHandler");
    }

    static boolean hasResonanceBackend() {
        return isClassPresent("com.refinedmods.refinedstorage.item.StorageDiskItem")
                || isClassPresent("com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet");
    }

    private static boolean allPresent(String... classNames) {
        for (String c : classNames) if (!isClassPresent(c)) return false;
        return true;
    }

    private static boolean isClassPresent(String className) {
        return isClassPresent(RSIntegrationMixinPlugin.class.getClassLoader(), className);
    }

    private static boolean isClassPresent(ClassLoader loader, String className) {
        return loader != null && loader.getResource(className.replace('.', '/') + ".class") != null;
    }

    private static boolean hasField(String className, String fieldName) {
        return readClass(className, node -> node.fields.stream().anyMatch(f -> fieldName.equals(f.name)));
    }

    private static boolean hasFields(String className, String... fieldNames) {
        return readClass(className, node -> {
            for (String fn : fieldNames) {
                if (node.fields.stream().noneMatch(f -> fn.equals(f.name))) return false;
            }
            return true;
        });
    }

    private static boolean hasField(String className, String fieldName, String desc) {
        return readClass(className, node -> node.fields.stream()
                .anyMatch(f -> fieldName.equals(f.name) && desc.equals(f.desc)));
    }

    private static boolean hasMethod(String className, String methodName) {
        return readClass(className, node -> node.methods.stream().anyMatch(m -> methodName.equals(m.name)));
    }

    private static boolean hasMethod(String className, String methodName, String desc) {
        return readClass(className, node -> node.methods.stream()
                .anyMatch(m -> methodName.equals(m.name) && desc.equals(m.desc)));
    }

    private static boolean hasMethods(String className, String... specs) {
        return readClass(className, node -> {
            for (String spec : specs) {
                int colon = spec.indexOf(':');
                String name = colon < 0 ? spec : spec.substring(0, colon);
                String desc = colon < 0 ? null : spec.substring(colon + 1);
                if (node.methods.stream().noneMatch(m -> name.equals(m.name) && (desc == null || desc.equals(m.desc)))) {
                    return false;
                }
            }
            return true;
        });
    }

    private static boolean implementsInterface(String className, String interfaceName) {
        return readClass(className, node -> node.interfaces.stream().anyMatch(interfaceName::equals));
    }

    // 查询和收纳必须同处一次调用，避免升级后只改了查询、却让女仆被写进临时快照。
    private static boolean hasBattleDeviceStorage(String target) {
        boolean lastStand = target.endsWith(".BattleDeviceLastStand");
        String handler = lastStand ? "onMaidDeath" : "containVowMaid";
        String lookup = lastStand ? "findDevice" : "findUsableBattleDevice";
        return readClass(target, 0, node -> node.methods.stream().anyMatch(method -> {
            if (!method.name.equals(handler)) return false;
            boolean found = false;
            for (var instruction : method.instructions) {
                if (!(instruction instanceof MethodInsnNode call)) continue;
                if (call.owner.equals(node.name) && call.name.equals(lookup)
                        && call.desc.equals("(Lnet/minecraft/server/level/ServerPlayer;)Lnet/minecraft/world/item/ItemStack;")) found = true;
                if (found && call.owner.equals("cn/blockforge/touhou_little_maid_personality/item/MonsterBattleDeviceItem")
                        && call.name.equals("tryStoreMaid")
                        && call.desc.equals("(Lnet/minecraft/world/item/ItemStack;Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;)Z")) return true;
            }
            return false;
        }));
    }

    private static boolean hasRecordLoops(String target) {
        return readClass(target, 0, node -> node.methods.stream().filter(method ->
                method.name.equals("entries") && method.desc.equals("(Lnet/minecraft/world/entity/player/Player;)Ljava/util/List;")
                        || method.name.equals("recordTypes") && method.desc.equals("(Lnet/minecraft/world/entity/player/Player;)Ljava/util/Set;"))
                .filter(method -> {
                    int bounds = 0, reads = 0;
                    for (var instruction : method.instructions) {
                        if (!(instruction instanceof MethodInsnNode call)) continue;
                        if (call.owner.equals("java/lang/Math") && call.name.equals("min") && call.desc.equals("(II)I")) bounds++;
                        if (call.owner.equals("net/minecraft/core/NonNullList") && call.name.equals("get")
                                && call.desc.equals("(I)Ljava/lang/Object;")) reads++;
                    }
                    return bounds == 1 && reads == 1;
                }).count() == 2);
    }

    private static boolean callsEntitySpawn(String className, String method, String desc,
                                            String owner, String name, String srgName) {
        return countEntitySpawns(className, method, desc, owner, name, srgName, -1);
    }

    private static boolean countEntitySpawns(String className, String method, String desc,
                                             String owner, String name, String srgName, int expected) {
        return readClass(className, 0, node -> node.methods.stream()
                .filter(c -> c.name.equals(method) && c.desc.equals(desc))
                .anyMatch(c -> {
                    int count = 0;
                    for (var insn : c.instructions) {
                        if (insn instanceof MethodInsnNode call && call.owner.equals(owner)
                                && (call.name.equals(name) || call.name.equals(srgName))
                                && call.desc.equals("(Lnet/minecraft/world/entity/Entity;)Z")) count++;
                    }
                    return expected < 0 ? count > 0 : count == expected;
                }));
    }

    private static boolean exactlyOneCall(String className, String method, String desc,
                                          String owner, String name, String callDesc) {
        return readClass(className, 0, node -> node.methods.stream()
                .filter(candidate -> candidate.name.equals(method) && candidate.desc.equals(desc))
                .anyMatch(candidate -> {
                    int count = 0;
                    for (var insn : candidate.instructions) {
                        if (insn instanceof MethodInsnNode call && call.owner.equals(owner)
                                && call.name.equals(name) && call.desc.equals(callDesc)) count++;
                    }
                    return count == 1;
                }));
    }

    private interface ClassPredicate { boolean test(ClassNode node); }

    private static boolean readClass(String className, ClassPredicate predicate) {
        return readClass(className, ClassReader.SKIP_CODE, predicate);
    }

    private static boolean readClass(String className, int flags, ClassPredicate predicate) {
        try (InputStream input = RSIntegrationMixinPlugin.class.getClassLoader()
                .getResourceAsStream(className.replace('.', '/') + ".class")) {
            if (input == null) return false;
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, flags | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return predicate.test(node);
        } catch (Exception ignored) {
            return false;
        }
    }
}
