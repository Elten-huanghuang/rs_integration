package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;

import java.util.Set;

/**
 * Shared Create 6.0.8 identifiers for all RSI Create sub-modules:
 * {@code ModType} IDs, supported and excluded JEI category UIDs,
 * {@code RecipeType} IDs, and canonical block/fluid/item registry IDs.
 */
public final class CreateModIds {
    private CreateModIds() {}

    public static final String MOD_ID = ModIds.CREATE;

    // -------------------------------------------------------------------------
    // RSI ModType IDs (all start with "create_" -> flat subtype in AltarBindingRegistry)
    // -------------------------------------------------------------------------

    // Worker 1 (.kinetic)
    public static final String ID_MILLSTONE = "create_millstone";
    public static final String ID_CRUSHING_WHEEL = "create_crushing_wheel";
    public static final String ID_PRESS = "create_press";
    public static final String ID_SAW = "create_saw";

    // Worker 2 (.basin)
    public static final String ID_MIXER = "create_mixer";
    public static final String ID_COMPACTING = "create_compacting";

    // Worker 3 (.fluid)
    public static final String ID_SPOUT = "create_spout";
    public static final String ID_DRAIN = "create_drain";

    // Worker 4 (.deploy)
    public static final String ID_DEPLOYER = "create_deployer";
    public static final String ID_ITEM_APPLICATION = "create_item_application";
    public static final String ID_SANDPAPER = "create_sandpaper";

    // Worker 5 (.assembly)
    public static final String ID_MECHANICAL_CRAFTER = "create_mechanical_crafter";
    public static final String ID_SEQUENCED_ASSEMBLY = "create_sequenced_assembly";

    public static final Set<String> ALL_MOD_TYPE_IDS = Set.of(
            ID_MILLSTONE,
            ID_CRUSHING_WHEEL,
            ID_PRESS,
            ID_SAW,
            ID_MIXER,
            ID_COMPACTING,
            ID_SPOUT,
            ID_DRAIN,
            ID_DEPLOYER,
            ID_ITEM_APPLICATION,
            ID_SANDPAPER,
            ID_MECHANICAL_CRAFTER,
            ID_SEQUENCED_ASSEMBLY
    );

    // -------------------------------------------------------------------------
    // Supported non-fan Create JEI Category UIDs (18 total)
    // -------------------------------------------------------------------------

    public static final String JEI_MILLING = "create:milling";
    public static final String JEI_CRUSHING = "create:crushing";
    public static final String JEI_PRESSING = "create:pressing";
    public static final String JEI_MIXING = "create:mixing";
    public static final String JEI_AUTOMATIC_SHAPELESS = "create:automatic_shapeless";
    public static final String JEI_AUTOMATIC_BREWING = "create:automatic_brewing";
    public static final String JEI_PACKING = "create:packing";
    public static final String JEI_AUTOMATIC_PACKING = "create:automatic_packing";
    public static final String JEI_SAWING = "create:sawing";
    public static final String JEI_BLOCK_CUTTING = "create:block_cutting";
    public static final String JEI_SANDPAPER_POLISHING = "create:sandpaper_polishing";
    public static final String JEI_ITEM_APPLICATION = "create:item_application";
    public static final String JEI_DEPLOYING = "create:deploying";
    public static final String JEI_SPOUT_FILLING = "create:spout_filling";
    public static final String JEI_DRAINING = "create:draining";
    public static final String JEI_AUTOMATIC_SHAPED = "create:automatic_shaped";
    public static final String JEI_MECHANICAL_CRAFTING = "create:mechanical_crafting";
    public static final String JEI_SEQUENCED_ASSEMBLY = "create:sequenced_assembly";

    public static final Set<String> SUPPORTED_JEI_CATEGORY_UIDS = Set.of(
            JEI_MILLING,
            JEI_CRUSHING,
            JEI_PRESSING,
            JEI_MIXING,
            JEI_AUTOMATIC_SHAPELESS,
            JEI_AUTOMATIC_BREWING,
            JEI_PACKING,
            JEI_AUTOMATIC_PACKING,
            JEI_SAWING,
            JEI_BLOCK_CUTTING,
            JEI_SANDPAPER_POLISHING,
            JEI_ITEM_APPLICATION,
            JEI_DEPLOYING,
            JEI_SPOUT_FILLING,
            JEI_DRAINING,
            JEI_AUTOMATIC_SHAPED,
            JEI_MECHANICAL_CRAFTING,
            JEI_SEQUENCED_ASSEMBLY
    );

    // -------------------------------------------------------------------------
    // Excluded fan-processing JEI categories (4) & RecipeTypes (2)
    // -------------------------------------------------------------------------

    public static final String JEI_FAN_WASHING = "create:fan_washing";
    public static final String JEI_FAN_SMOKING = "create:fan_smoking";
    public static final String JEI_FAN_BLASTING = "create:fan_blasting";
    public static final String JEI_FAN_HAUNTING = "create:fan_haunting";

    public static final ResourceLocation JEI_FAN_WASHING_ID = id("fan_washing");
    public static final ResourceLocation JEI_FAN_SMOKING_ID = id("fan_smoking");
    public static final ResourceLocation JEI_FAN_BLASTING_ID = id("fan_blasting");
    public static final ResourceLocation JEI_FAN_HAUNTING_ID = id("fan_haunting");

    public static final Set<ResourceLocation> EXCLUDED_FAN_JEI_CATEGORIES = Set.of(
            JEI_FAN_WASHING_ID,
            JEI_FAN_SMOKING_ID,
            JEI_FAN_BLASTING_ID,
            JEI_FAN_HAUNTING_ID
    );

    public static final ResourceLocation RECIPE_TYPE_SPLASHING = id("splashing");
    public static final ResourceLocation RECIPE_TYPE_HAUNTING = id("haunting");

    public static final Set<ResourceLocation> EXCLUDED_FAN_RECIPE_TYPES = Set.of(
            RECIPE_TYPE_SPLASHING,
            RECIPE_TYPE_HAUNTING
    );

    // -------------------------------------------------------------------------
    // Display-only categories & RecipeTypes
    // -------------------------------------------------------------------------

    public static final String JEI_CONVERSION = "create:conversion";
    public static final String JEI_MYSTERY_CONVERSION = "create:mystery_conversion";

    public static final ResourceLocation JEI_CONVERSION_ID = id("conversion");
    public static final ResourceLocation JEI_MYSTERY_CONVERSION_ID = id("mystery_conversion");
    public static final ResourceLocation RECIPE_TYPE_CONVERSION = id("conversion");

    public static final Set<ResourceLocation> DISPLAY_ONLY_JEI_CATEGORIES = Set.of(
            JEI_CONVERSION_ID,
            JEI_MYSTERY_CONVERSION_ID
    );

    public static final Set<ResourceLocation> EXCLUDED_JEI_CATEGORIES = Set.of(
            JEI_FAN_WASHING_ID,
            JEI_FAN_SMOKING_ID,
            JEI_FAN_BLASTING_ID,
            JEI_FAN_HAUNTING_ID,
            JEI_CONVERSION_ID,
            JEI_MYSTERY_CONVERSION_ID
    );

    // -------------------------------------------------------------------------
    // Coverable Create RecipeType IDs (15 + base basin)
    // -------------------------------------------------------------------------

    public static final ResourceLocation RECIPE_TYPE_MILLING = id("milling");
    public static final ResourceLocation RECIPE_TYPE_CRUSHING = id("crushing");
    public static final ResourceLocation RECIPE_TYPE_PRESSING = id("pressing");
    public static final ResourceLocation RECIPE_TYPE_CUTTING = id("cutting");
    public static final ResourceLocation RECIPE_TYPE_BASIN = id("basin");
    public static final ResourceLocation RECIPE_TYPE_MIXING = id("mixing");
    public static final ResourceLocation RECIPE_TYPE_COMPACTING = id("compacting");
    public static final ResourceLocation RECIPE_TYPE_SANDPAPER_POLISHING = id("sandpaper_polishing");
    public static final ResourceLocation RECIPE_TYPE_DEPLOYING = id("deploying");
    public static final ResourceLocation RECIPE_TYPE_ITEM_APPLICATION = id("item_application");
    public static final ResourceLocation RECIPE_TYPE_FILLING = id("filling");
    public static final ResourceLocation RECIPE_TYPE_EMPTYING = id("emptying");
    public static final ResourceLocation RECIPE_TYPE_MECHANICAL_CRAFTING = id("mechanical_crafting");
    public static final ResourceLocation RECIPE_TYPE_SEQUENCED_ASSEMBLY = id("sequenced_assembly");
    public static final ResourceLocation RECIPE_TYPE_TOOLBOX_DYEING = id("toolbox_dyeing");
    public static final ResourceLocation RECIPE_TYPE_ITEM_COPYING = id("item_copying");

    // -------------------------------------------------------------------------
    // Create Block, Fluid & Item Registry IDs
    // -------------------------------------------------------------------------

    public static final ResourceLocation BLOCK_MILLSTONE = id("millstone");
    public static final ResourceLocation BLOCK_CRUSHING_WHEEL = id("crushing_wheel");
    public static final ResourceLocation BLOCK_CRUSHING_WHEEL_CONTROLLER = id("crushing_wheel_controller");
    public static final ResourceLocation BLOCK_MECHANICAL_PRESS = id("mechanical_press");
    public static final ResourceLocation BLOCK_MECHANICAL_SAW = id("mechanical_saw");
    public static final ResourceLocation BLOCK_MECHANICAL_MIXER = id("mechanical_mixer");
    public static final ResourceLocation BLOCK_BASIN = id("basin");
    public static final ResourceLocation BLOCK_BLAZE_BURNER = id("blaze_burner");
    public static final ResourceLocation BLOCK_DEPOT = id("depot");
    public static final ResourceLocation BLOCK_BELT = id("belt");
    public static final ResourceLocation BLOCK_SPOUT = id("spout");
    public static final ResourceLocation BLOCK_ITEM_DRAIN = id("item_drain");
    public static final ResourceLocation BLOCK_DEPLOYER = id("deployer");
    public static final ResourceLocation BLOCK_MECHANICAL_CRAFTER = id("mechanical_crafter");
    public static final ResourceLocation BLOCK_ENCASED_FAN = id("encased_fan");

    public static final ResourceLocation FLUID_POTION = id("potion");
    public static final ResourceLocation FLUID_TEA = id("tea");
    public static final ResourceLocation FLUID_HONEY = id("honey");
    public static final ResourceLocation FLUID_CHOCOLATE = id("chocolate");

    public static final ResourceLocation ITEM_SAND_PAPER = id("sand_paper");
    public static final ResourceLocation ITEM_RED_SAND_PAPER = id("red_sand_paper");

    public static ResourceLocation id(String path) {
        return new ResourceLocation(MOD_ID, path);
    }
}
