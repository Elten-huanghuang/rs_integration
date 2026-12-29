package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeHintHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.equipment.clipboard.ClipboardBlockItem;
import com.simibubi.create.content.equipment.toolbox.ToolboxBlock;
import com.simibubi.create.content.equipment.toolbox.ToolboxDyeingRecipe;
import com.simibubi.create.content.logistics.filter.AttributeFilterItem;
import com.simibubi.create.content.logistics.filter.FilterItem;
import com.simibubi.create.content.logistics.filter.ListFilterItem;
import com.simibubi.create.content.logistics.filter.PackageFilterItem;
import com.simibubi.create.content.trains.schedule.ScheduleItem;
import com.simibubi.create.foundation.recipe.ItemCopyingRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for Create 6.0.8 special {@code CustomRecipe} crafting recipes
 * ({@link ToolboxDyeingRecipe} and {@link ItemCopyingRecipe}) plus {@link CreateDeployRegistration}.
 */
class CreateSpecialCraftingRecipesTest extends BootstrapTest {

    @BeforeAll
    static void initAll() {
        CreateDeployRegistration.registerModTypes();
        CreateDeployRegistration.registerBindings();
        CreateDeployRegistration.registerHandlers();
        CreateDeployRegistration.registerStateRules();
        CreateDeployRegistration.registerPrerequisiteChecks();
        CreateDeployRegistration.registerHints();
    }

    @Test
    void toolboxDyeingHandlerBeatsGenericResolvesTargetWithDeepCopiedNbtAndRejectsInvalidGrids() {
        ToolboxDyeingRecipe nativeRecipe = new ToolboxDyeingRecipe(
                new ResourceLocation("create", "crafting/curiosities/toolbox_dyeing"),
                CraftingBookCategory.MISC);

        // Specialized handler claims ToolboxDyeingRecipe ahead of GenericRecipeHandler!
        var claim = ModRecipeHandlers.claimFor(nativeRecipe);
        assertNotNull(claim.winner());
        assertInstanceOf(CreateToolboxDyeingRecipeHandler.class, claim.winner());
        assertEquals(ModType.GENERIC, claim.winner().modType());
        assertFalse(claim.winner().indexPrimaryOutput(nativeRecipe));
        assertTrue(claim.winner().hasRuntimeDependentPrimaryNbt(nativeRecipe));
        assertEquals(0, claim.winner().getPrimaryOutputNbtSourceInput(nativeRecipe));

        // Construct test ToolboxBlocks (BROWN, RED, BLUE, YELLOW) backed by BlockItems for headless testing
        Map<DyeColor, BlockItem> testToolboxes = new EnumMap<>(DyeColor.class);
        for (DyeColor color : List.of(DyeColor.BROWN, DyeColor.RED, DyeColor.BLUE, DyeColor.YELLOW)) {
            testToolboxes.put(color, DeployTestFixtures.createToolboxBlockItem(color));
        }

        // Dynamic target freezing & target ingredients for a RED toolbox carrying deep inventory NBT
        ItemStack targetRed = new ItemStack(testToolboxes.get(DyeColor.RED));
        CompoundTag invTag = new CompoundTag();
        invTag.putString("ToolboxOwner", "engineer");
        invTag.putInt("SlotCount", 8);
        targetRed.getOrCreateTag().put("Inventory", invTag);

        List<IngredientSpec> specs = claim.winner().getTargetIngredients(nativeRecipe, targetRed);
        assertEquals(2, specs.size());
        assertEquals(DemandRole.CONSUMED, specs.get(0).role());
        assertEquals(DemandRole.CONSUMED, specs.get(1).role());
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.RED_DYE)));
        assertFalse(specs.get(1).ingredient().test(new ItemStack(Items.BLUE_DYE)));

        DynamicTargetRecipeProvider.Target frozen = CreateSpecialCraftingSupport.freezeToolboxDyeing(
                nativeRecipe, targetRed, null, null);
        assertNotNull(frozen);
        assertTrue(ItemStack.isSameItemSameTags(targetRed, frozen.output()));
        assertEquals(2, frozen.terminalInputs().size());

        // Headless ToolboxDyeingRecipe harness mirroring Create 6.0.8's exact bytecode (NBT deep copy + color swap + remainders)
        ToolboxDyeingRecipe testDyeingRecipe = new HeadlessToolboxDyeingRecipe(testToolboxes);
        ServerLevel level = mock(ServerLevel.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);

        // 1) Valid dyeing: BROWN toolbox (with nested Inventory NBT) + RED_DYE -> RED toolbox with DEEP COPY of NBT
        ItemStack sourceBrown = new ItemStack(testToolboxes.get(DyeColor.BROWN));
        sourceBrown.getOrCreateTag().put("Inventory", invTag.copy());
        sourceBrown.getOrCreateTag().putString("CustomName", "\"Workshop\"");

        var dyedResult = CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{sourceBrown, new ItemStack(Items.RED_DYE)},
                level);
        assertTrue(dyedResult.matched());
        assertEquals(testToolboxes.get(DyeColor.RED), dyedResult.output().getItem());
        assertTrue(dyedResult.output().hasTag());
        assertEquals("engineer", dyedResult.output().getTag().getCompound("Inventory").getString("ToolboxOwner"));
        assertEquals("\"Workshop\"", dyedResult.output().getTag().getString("CustomName"));

        // Verify DEEP COPY (mutating source NBT does NOT mutate output NBT!)
        assertNotSame(sourceBrown.getTag(), dyedResult.output().getTag());
        sourceBrown.getTag().getCompound("Inventory").putString("ToolboxOwner", "mutated");
        assertEquals("engineer", dyedResult.output().getTag().getCompound("Inventory").getString("ToolboxOwner"));

        // 2) Dyeing to another color (RED -> BLUE)
        var blueResult = CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{dyedResult.output(), new ItemStack(Items.BLUE_DYE)},
                level);
        assertTrue(blueResult.matched());
        assertEquals(testToolboxes.get(DyeColor.BLUE), blueResult.output().getItem());
        assertEquals("engineer", blueResult.output().getTag().getCompound("Inventory").getString("ToolboxOwner"));

        // 3) Invalid grids MUST be rejected: 2 toolboxes, 2 dyes, non-dye, missing toolbox
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{sourceBrown, new ItemStack(testToolboxes.get(DyeColor.BLUE))},
                level).matched());
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{sourceBrown, new ItemStack(Items.RED_DYE), new ItemStack(Items.BLUE_DYE)},
                level).matched());
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{sourceBrown, new ItemStack(Items.IRON_INGOT)},
                level).matched());
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                testDyeingRecipe,
                new ItemStack[]{new ItemStack(Items.RED_DYE)},
                level).matched());
    }

    @Test
    void itemCopyingCoversAllFiveCreate608ItemsStripsEnchantmentsProducesNPlusOneAndHasEmptyRemainders() {
        ItemCopyingRecipe copyingRecipe = new ItemCopyingRecipe(
                new ResourceLocation("create", "crafting/curiosities/item_copying"),
                CraftingBookCategory.MISC);

        // Specialized handler claims ItemCopyingRecipe ahead of GenericRecipeHandler!
        var claim = ModRecipeHandlers.claimFor(copyingRecipe);
        assertNotNull(claim.winner());
        assertInstanceOf(CreateItemCopyingRecipeHandler.class, claim.winner());
        assertEquals(ModType.GENERIC, claim.winner().modType());
        assertFalse(claim.winner().indexPrimaryOutput(copyingRecipe));
        assertTrue(claim.winner().hasRuntimeDependentPrimaryNbt(copyingRecipe));
        assertEquals(0, claim.winner().getPrimaryOutputNbtSourceInput(copyingRecipe));
        assertEquals(5, CreateSpecialCraftingSupport.KNOWN_COPYABLE_ITEM_IDS.size());

        // Instantiate ALL 5 real Create 6.0.8 SupportsItemCopying item classes!
        ClipboardBlockItem clipboard = DeployTestFixtures.createClipboardItem();
        ListFilterItem listFilter = DeployTestFixtures.createListFilterItem();
        AttributeFilterItem attributeFilter = DeployTestFixtures.createAttributeFilterItem();
        PackageFilterItem packageFilter = DeployTestFixtures.createPackageFilterItem(); // Create 6.0 new!
        ScheduleItem schedule = DeployTestFixtures.createScheduleItem();

        List<Item> allFive = List.of(clipboard, listFilter, attributeFilter, packageFilter, schedule);
        for (Item item : allFive) {
            assertInstanceOf(ItemCopyingRecipe.SupportsItemCopying.class, item,
                    item.getClass().getName() + " must implement SupportsItemCopying");
        }

        ServerLevel level = mock(ServerLevel.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);

        // Verify EVERY SINGLE ONE of the 5 items across blank counts N = 1, 2, 4, 8!
        for (Item copyableItem : allFive) {
            ItemStack source = new ItemStack(copyableItem);
            source.getOrCreateTag().putString("CustomData", "payload_" + copyableItem.getClass().getSimpleName());
            source.getOrCreateTag().putString("Address", "Warehouse-A"); // especially for PackageFilterItem!
            // Add an Enchantments tag that Create's SupportsItemCopying.createCopy MUST strip!
            ListTag enchantments = new ListTag();
            CompoundTag unbreaking = new CompoundTag();
            unbreaking.putString("id", "minecraft:unbreaking");
            unbreaking.putShort("lvl", (short) 3);
            enchantments.add(unbreaking);
            source.getOrCreateTag().put("Enchantments", enchantments);

            for (int blanks : new int[]{1, 2, 4, 8}) {
                ItemStack[] grid = new ItemStack[1 + blanks];
                grid[0] = source.copy();
                for (int i = 0; i < blanks; i++) {
                    grid[1 + i] = new ItemStack(copyableItem);
                }

                var result = CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(copyingRecipe, grid, level);
                assertTrue(result.matched(), copyableItem.getClass().getSimpleName() + " blanks=" + blanks);
                // Output count MUST be N + 1!
                assertEquals(blanks + 1, result.output().getCount());
                assertEquals(copyableItem, result.output().getItem());
                // "Enchantments" MUST be stripped!
                assertFalse(result.output().getTag().contains("Enchantments"),
                        "Enchantments must be stripped for " + copyableItem.getClass().getSimpleName());
                // All other NBT data MUST be preserved!
                assertEquals("payload_" + copyableItem.getClass().getSimpleName(),
                        result.output().getTag().getString("CustomData"));
                assertEquals("Warehouse-A", result.output().getTag().getString("Address"));
                // getRemainingItems MUST be completely empty (source consumed with blanks)!
                assertTrue(result.remainders().isEmpty(),
                        "ItemCopyingRecipe remainders must be ALL EMPTY (source consumed into N+1)");

                // Target ingredients + DynamicTargetRecipeProvider freeze match N+1 and strip Enchantments!
                ItemStack requested = source.copyWithCount(blanks + 1);
                List<IngredientSpec> targetSpecs = claim.winner().getTargetIngredients(copyingRecipe, requested);
                assertEquals(1 + blanks, targetSpecs.size());
                assertTrue(targetSpecs.stream().allMatch(spec -> spec.role() == DemandRole.CONSUMED));
                assertTrue(targetSpecs.get(0).ingredient().test(source));
                assertFalse(targetSpecs.get(0).ingredient().test(new ItemStack(copyableItem)));
                assertTrue(targetSpecs.get(1).ingredient().test(new ItemStack(copyableItem)));
                assertFalse(targetSpecs.get(1).ingredient().test(source));

                DynamicTargetRecipeProvider.Target frozen =
                        CreateSpecialCraftingSupport.freezeItemCopying(copyingRecipe, requested, level, null);
                assertNotNull(frozen);
                assertEquals(blanks + 1, frozen.output().getCount());
                assertFalse(frozen.output().getTag().contains("Enchantments"));
                assertEquals("Warehouse-A", frozen.output().getTag().getString("Address"));
                assertEquals(1 + blanks, frozen.terminalInputs().size());
            }
        }

        // Invalid grids MUST be rejected!
        ItemStack taggedFilter = new ItemStack(listFilter);
        taggedFilter.getOrCreateTag().putBoolean("RespectNBT", true);
        ItemStack taggedPackageFilter = new ItemStack(packageFilter);
        taggedPackageFilter.getOrCreateTag().putString("Address", "Dock-1");

        // 2 tagged sources -> rejected
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyingRecipe, new ItemStack[]{taggedFilter.copy(), taggedFilter.copy()}, level).matched());
        // Mismatched copyable item types (filter + blank package_filter) -> rejected
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyingRecipe, new ItemStack[]{taggedFilter.copy(), new ItemStack(packageFilter)}, level).matched());
        // Blank source only -> rejected
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyingRecipe, new ItemStack[]{new ItemStack(packageFilter), new ItemStack(packageFilter)}, level).matched());
        // Non-copyable item -> rejected
        ItemStack taggedStick = new ItemStack(Items.STICK);
        taggedStick.getOrCreateTag().putInt("x", 1);
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyingRecipe, new ItemStack[]{taggedStick, new ItemStack(Items.STICK)}, level).matched());
        // Single source without blank -> rejected
        assertFalse(CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyingRecipe, new ItemStack[]{taggedPackageFilter}, level).matched());
    }

    @Test
    void registrationIsIdempotentAndWiresAllModTypesJeiFiltersAndHintsCleanly() {
        // Second registration pass must be completely idempotent (no duplicate-registration exceptions)
        CreateDeployRegistration.registerModTypes();
        CreateDeployRegistration.registerBindings();
        CreateDeployRegistration.registerHandlers();
        CreateDeployRegistration.registerStateRules();
        CreateDeployRegistration.registerPrerequisiteChecks();
        CreateDeployRegistration.registerHints();

        ModType deployer = ModType.findById(CreateModIds.ID_DEPLOYER);
        ModType itemApp = ModType.findById(CreateModIds.ID_ITEM_APPLICATION);
        ModType sandpaper = ModType.findById(CreateModIds.ID_SANDPAPER);

        assertNotNull(deployer);
        assertNotNull(itemApp);
        assertNotNull(sandpaper);

        assertFalse(deployer.isVirtual());
        assertTrue(itemApp.isVirtual());
        assertTrue(sandpaper.isVirtual());

        assertEquals(CreateModIds.ID_DEPLOYER, ModType.filterForJeiUid(CreateModIds.JEI_DEPLOYING));
        assertEquals(CreateModIds.ID_ITEM_APPLICATION, ModType.filterForJeiUid(CreateModIds.JEI_ITEM_APPLICATION));
        assertEquals(CreateModIds.ID_SANDPAPER, ModType.filterForJeiUid(CreateModIds.JEI_SANDPAPER_POLISHING));

        // ManualApplicationRecipe intentionally has NO class-level JEI fallback so LogStrippingFakeRecipes stay hidden
        assertNull(ModType.findByRecipeClass("com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe"));

        // Hints wired to CreateMachineHints & PlanTreeHintHooks
        assertFalse(CreateMachineHints.tooltipKeys(deployer).isEmpty());
        assertFalse(CreateMachineHints.tooltipKeys(itemApp).isEmpty());
        assertFalse(CreateMachineHints.tooltipKeys(sandpaper).isEmpty());
        assertFalse(PlanTreeHintHooks.tooltipKeys(deployer).isEmpty());
        assertFalse(PlanTreeHintHooks.tooltipKeys(sandpaper).isEmpty());
    }

    /**
     * Headless test subclass of {@link ToolboxDyeingRecipe} that mirrors Create 6.0.8's exact
     * bytecode when Forge item tags and Registrate {@code AllBlocks.TOOLBOXES} are not bootstrapped.
     */
    private static final class HeadlessToolboxDyeingRecipe extends ToolboxDyeingRecipe {
        private final Map<DyeColor, BlockItem> toolboxes;

        HeadlessToolboxDyeingRecipe(Map<DyeColor, BlockItem> toolboxes) {
            super(new ResourceLocation("create", "crafting/curiosities/toolbox_dyeing"), CraftingBookCategory.MISC);
            this.toolboxes = toolboxes;
        }

        @Override
        public boolean matches(CraftingContainer inv, Level world) {
            int toolboxesFound = 0;
            int dyesFound = 0;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) continue;
                if (Block.byItem(stack.getItem()) instanceof ToolboxBlock) {
                    toolboxesFound++;
                } else if (stack.getItem() instanceof DyeItem) {
                    dyesFound++;
                } else {
                    return false;
                }
                if (toolboxesFound > 1 || dyesFound > 1) return false;
            }
            return toolboxesFound == 1 && dyesFound == 1;
        }

        @Override
        public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
            ItemStack toolbox = ItemStack.EMPTY;
            DyeColor color = DyeColor.BROWN;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) continue;
                if (Block.byItem(stack.getItem()) instanceof ToolboxBlock) {
                    toolbox = stack;
                } else if (stack.getItem() instanceof DyeItem dyeItem) {
                    color = dyeItem.getDyeColor();
                }
            }
            BlockItem targetItem = toolboxes.get(color);
            if (targetItem == null) return ItemStack.EMPTY;
            ItemStack result = new ItemStack(targetItem);
            if (toolbox.hasTag()) {
                result.setTag(toolbox.getTag().copy());
            }
            return result;
        }
    }
}
