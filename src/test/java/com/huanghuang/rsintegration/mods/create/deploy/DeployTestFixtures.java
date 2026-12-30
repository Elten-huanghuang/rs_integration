package com.huanghuang.rsintegration.mods.create.deploy;

import com.simibubi.create.content.equipment.clipboard.ClipboardBlockItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.toolbox.ToolboxBlock;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.logistics.filter.AttributeFilterItem;
import com.simibubi.create.content.logistics.filter.ListFilterItem;
import com.simibubi.create.content.logistics.filter.PackageFilterItem;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import com.simibubi.create.content.trains.schedule.ScheduleItem;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Pure-JUnit test fixtures for Create 6.0.8 classes that either carry {@code @Mod.EventBusSubscriber}
 * (which crashes Mockito's annotation scan when {@code FMLLoader} is absent) or extend vanilla
 * {@link Item}/{@link Block} (whose {@link ItemStack} constructor requires a Forge registry delegate
 * in {@link ForgeRegistries#ITEMS}).
 *
 * <p>Synthetic Create test items are registered once into {@code ForgeRegistries.ITEMS} by
 * temporarily unfreezing and re-freezing the test JVM's {@link ForgeRegistry} so {@code new ItemStack(item)},
 * {@code StrictNBTIngredient.of(stack)}, and {@code Block.byItem(item)} work natively without
 * ever throwing {@code IllegalArgumentException: No delegate exists for value air}.</p>
 */
final class DeployTestFixtures {
    private static final Unsafe UNSAFE = obtainUnsafe();
    private static final Object REGISTRY_LOCK = new Object();

    private static SandPaperItem sharedSandPaper;
    private static final Map<DyeColor, BlockItem> sharedToolboxes = new EnumMap<>(DyeColor.class);
    private static ClipboardBlockItem sharedClipboard;
    private static ListFilterItem sharedListFilter;
    private static AttributeFilterItem sharedAttributeFilter;
    private static PackageFilterItem sharedPackageFilter;
    private static ScheduleItem sharedSchedule;

    private DeployTestFixtures() {}

    private static Unsafe obtainUnsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to access sun.misc.Unsafe for headless test fixtures", e);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T allocate(Class<T> type) {
        try {
            return (T) UNSAFE.allocateInstance(type);
        } catch (InstantiationException e) {
            throw new IllegalStateException("Failed to allocate headless fixture " + type.getName(), e);
        }
    }

    static void setField(Object target, String name, Object value) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to set field " + name + " on " + target.getClass().getName(), e);
            }
        }
        throw new IllegalStateException("Field not found: " + name + " on " + target.getClass().getName());
    }

    static Object getField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to read field " + name + " on " + target.getClass().getName(), e);
            }
        }
        throw new IllegalStateException("Field not found: " + name + " on " + target.getClass().getName());
    }

    // -------------------------------------------------------------------------
    // @Mod.EventBusSubscriber-safe fixtures (never pass these classes to Mockito.mock)
    // -------------------------------------------------------------------------

    static DeployerFakePlayer createFakePlayer(Inventory inventory, Supplier<ItemStack> mainHandSupplier) {
        StubDeployerFakePlayer fake = allocate(StubDeployerFakePlayer.class);
        fake.stubInventory = inventory;
        fake.stubMainHand = mainHandSupplier;
        setField(fake, "inventory", inventory);
        return fake;
    }

    static final class StubDeployerFakePlayer extends DeployerFakePlayer {
        private Inventory stubInventory;
        private Supplier<ItemStack> stubMainHand;

        private StubDeployerFakePlayer() {
            super(null, null);
        }

        @Override
        public Inventory getInventory() {
            return stubInventory;
        }

        @Override
        public ItemStack getMainHandItem() {
            return stubMainHand != null ? stubMainHand.get() : ItemStack.EMPTY;
        }
    }

    /**
     * Allocates a real {@link ManualApplicationRecipe} (preserving exact class name for
     * {@code ModType.classifyRecipe}) without running Forge {@code AllRecipeTypes} lookup
     * or Mockito's annotation scan.
     */
    static ManualApplicationRecipe createManualRecipe(
            String id,
            Ingredient base,
            Ingredient held,
            boolean keepHeld,
            List<ProcessingOutput> results) {
        ManualApplicationRecipe recipe = allocate(ManualApplicationRecipe.class);
        setField(recipe, "id", ResourceLocation.parse(id));
        setField(recipe, "ingredients", NonNullList.of(Ingredient.EMPTY, base, held));
        NonNullList<ProcessingOutput> outList = NonNullList.create();
        outList.addAll(results);
        setField(recipe, "results", outList);
        setField(recipe, "fluidIngredients", NonNullList.create());
        setField(recipe, "fluidResults", NonNullList.create());
        setField(recipe, "processingDuration", 0);
        setField(recipe, "requiredHeat", HeatCondition.NONE);
        setField(recipe, "keepHeldItem", keepHeld);
        return recipe;
    }

    /**
     * Test factory for {@link ProcessingRecipeBuilder} that constructs a real
     * {@link DeployerApplicationRecipe} from {@link ProcessingRecipeBuilder.ProcessingRecipeParams}
     * without touching uninitialized {@code AllRecipeTypes.DEPLOYING.getSerializer()}.
     */
    static DeployerApplicationRecipe createDeployerRecipeFromParams(
            ProcessingRecipeBuilder.ProcessingRecipeParams params) {
        DeployerApplicationRecipe recipe = allocate(DeployerApplicationRecipe.class);
        setField(recipe, "id", getField(params, "id"));
        setField(recipe, "ingredients", getField(params, "ingredients"));
        setField(recipe, "results", getField(params, "results"));
        setField(recipe, "fluidIngredients", getField(params, "fluidIngredients"));
        setField(recipe, "fluidResults", getField(params, "fluidResults"));
        setField(recipe, "processingDuration", getField(params, "processingDuration"));
        setField(recipe, "requiredHeat", getField(params, "requiredHeat"));
        setField(recipe, "keepHeldItem", params.keepHeldItem);
        return recipe;
    }

    static final class CountingProcessingOutput extends ProcessingOutput {
        private final AtomicInteger rolls = new AtomicInteger(0);
        private final ItemStack fixedResult;

        CountingProcessingOutput(ItemStack displayStack, float chance, ItemStack fixedResult) {
            super(displayStack, chance);
            this.fixedResult = fixedResult.copy();
        }

        @Override
        public ItemStack rollOutput() {
            rolls.incrementAndGet();
            return fixedResult.copy();
        }

        int rollCount() {
            return rolls.get();
        }
    }

    // -------------------------------------------------------------------------
    // Forge-registry-backed Create 6.0.8 Item / Block fixtures
    // -------------------------------------------------------------------------

    private static <T extends Item> T registerTestItem(
            T item, String createPath, int maxStackSize, int maxDamage, String descriptionId) {
        ResourceLocation key = new ResourceLocation("create", createPath);
        Holder.Reference<Item> holder = Holder.Reference.createStandAlone(
                BuiltInRegistries.ITEM.holderOwner(),
                ResourceKey.create(Registries.ITEM, key));
        holder.bindValue(item);
        holder.bindTags(List.of());
        setField(item, "builtInRegistryHolder", holder);
        setField(item, "rarity", Rarity.COMMON);
        setField(item, "maxStackSize", maxStackSize);
        setField(item, "maxDamage", maxDamage);
        setField(item, "isFireResistant", false);
        setField(item, "descriptionId", descriptionId);
        setField(item, "requiredFeatures", FeatureFlags.VANILLA_SET);
        setField(item, "canRepair", maxDamage > 0);

        synchronized (REGISTRY_LOCK) {
            if (ForgeRegistries.ITEMS instanceof ForgeRegistry<Item> forgeItems
                    && !forgeItems.containsKey(key)) {
                forgeItems.unfreeze();
                try {
                    forgeItems.register(key, item);
                } finally {
                    forgeItems.freeze();
                }
            }
        }
        return item;
    }

    private static void registerTestBlock(Block block, String createPath) {
        ResourceLocation key = new ResourceLocation("create", createPath);
        Holder.Reference<Block> holder = Holder.Reference.createStandAlone(
                BuiltInRegistries.BLOCK.holderOwner(),
                ResourceKey.create(Registries.BLOCK, key));
        holder.bindValue(block);
        holder.bindTags(List.of());
        setField(block, "builtInRegistryHolder", holder);
        synchronized (REGISTRY_LOCK) {
            if (ForgeRegistries.BLOCKS instanceof ForgeRegistry<Block> forgeBlocks
                    && !forgeBlocks.containsKey(key)) {
                forgeBlocks.unfreeze();
                try {
                    forgeBlocks.register(key, block);
                } finally {
                    forgeBlocks.freeze();
                }
            }
        }
    }

    static SandPaperItem createSandPaperItem(int durability) {
        synchronized (REGISTRY_LOCK) {
            if (sharedSandPaper == null) {
                SandPaperItem item = allocate(SandPaperItem.class);
                sharedSandPaper = registerTestItem(item, "sand_paper", 1, durability, "item.create.sand_paper");
            }
            setField(sharedSandPaper, "maxDamage", durability);
            return sharedSandPaper;
        }
    }

    static BlockItem createToolboxBlockItem(DyeColor color) {
        synchronized (REGISTRY_LOCK) {
            BlockItem existing = sharedToolboxes.get(color);
            if (existing != null) return existing;

            String path = color.getName() + "_toolbox";
            ToolboxBlock block = allocate(ToolboxBlock.class);
            setField(block, "color", color);
            setField(block, "descriptionId", "block.create." + path);
            registerTestBlock(block, path);

            StubToolboxBlockItem item = allocate(StubToolboxBlockItem.class);
            item.stubBlock = block;
            setField(item, "block", block);
            registerTestItem(item, path, 1, 0, "block.create." + path);
            Item.BY_BLOCK.put(block, item);
            sharedToolboxes.put(color, item);
            return item;
        }
    }

    static final class StubToolboxBlockItem extends BlockItem {
        private ToolboxBlock stubBlock;

        private StubToolboxBlockItem() {
            super(null, null);
        }

        @Override
        public Block getBlock() {
            return stubBlock;
        }
    }

    static ClipboardBlockItem createClipboardItem() {
        synchronized (REGISTRY_LOCK) {
            if (sharedClipboard == null) {
                ClipboardBlockItem item = allocate(ClipboardBlockItem.class);
                setField(item, "block", Blocks.OAK_PLANKS);
                sharedClipboard = registerTestItem(item, "clipboard", 1, 0, "block.create.clipboard");
            }
            return sharedClipboard;
        }
    }

    static ListFilterItem createListFilterItem() {
        synchronized (REGISTRY_LOCK) {
            if (sharedListFilter == null) {
                ListFilterItem item = allocate(ListFilterItem.class);
                sharedListFilter = registerTestItem(item, "filter", 64, 0, "item.create.filter");
            }
            return sharedListFilter;
        }
    }

    static AttributeFilterItem createAttributeFilterItem() {
        synchronized (REGISTRY_LOCK) {
            if (sharedAttributeFilter == null) {
                AttributeFilterItem item = allocate(AttributeFilterItem.class);
                sharedAttributeFilter = registerTestItem(item, "attribute_filter", 64, 0, "item.create.attribute_filter");
            }
            return sharedAttributeFilter;
        }
    }

    static PackageFilterItem createPackageFilterItem() {
        synchronized (REGISTRY_LOCK) {
            if (sharedPackageFilter == null) {
                PackageFilterItem item = allocate(PackageFilterItem.class);
                sharedPackageFilter = registerTestItem(item, "package_filter", 64, 0, "item.create.package_filter");
            }
            return sharedPackageFilter;
        }
    }

    static ScheduleItem createScheduleItem() {
        synchronized (REGISTRY_LOCK) {
            if (sharedSchedule == null) {
                ScheduleItem item = allocate(ScheduleItem.class);
                sharedSchedule = registerTestItem(item, "schedule", 64, 0, "item.create.schedule");
            }
            return sharedSchedule;
        }
    }
}
