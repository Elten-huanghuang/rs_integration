package com.huanghuang.rsintegration.network.binding;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.machine.FurnaceMachineAccess;
import com.huanghuang.rsintegration.machine.MachineInteractionCheckEvent;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class BindingEventHandler {

    @FunctionalInterface
    public interface RootPosHook {
        @Nullable BlockPos resolve(Level level, BlockPos pos, Block block, String className);
    }

    private record RegisteredMachineBlock(Block block, String blockKey) {}
    record NearbyTarget(BlockPos rootPos, MachineBindingTarget target) {}
    enum NearbyBindResult { BOUND, ALREADY_BOUND }

    private static final String CLIBANO_MAIN_PART_CLASS =
            "com.stal111.forbidden_arcanus.common.block.ClibanoMainPartBlock";
    private static final String CLIBANO_MAIN_BE_CLASS =
            "com.stal111.forbidden_arcanus.common.block.entity.clibano.ClibanoMainBlockEntity";
    private static final Set<String> TWO_TALL_BLOCKS = Set.of(
            "com.rekindled.embers.block.MelterBlock",
            "com.rekindled.embers.block.MixerCentrifugeBlock",
            "com.sihenzhang.crockpot.block.BirdcageBlock");
    private static final Set<String> CLIBANO_SHELL_BLOCKS = Set.of(
            "com.stal111.forbidden_arcanus.common.block.ClibanoCenterBlock",
            "com.stal111.forbidden_arcanus.common.block.ClibanoCornerBlock",
            "com.stal111.forbidden_arcanus.common.block.ClibanoHorizontalSideBlock",
            "com.stal111.forbidden_arcanus.common.block.ClibanoVerticalSideBlock");
    private static final Set<String> L2_MODULAR_BLOCK_CLASSES = Set.of(
            "dev.xkmc.l2modularblock.DelegateBlock",
            "dev.xkmc.l2modularblock.DelegateBlockImpl",
            "dev.xkmc.l2modularblock.DelegateEntityBlockImpl");

    private static final List<MachineBindingTarget> TARGETS = new ArrayList<>();
    private static final Map<String, List<RegisteredMachineBlock>> REGISTERED_MACHINE_BLOCKS = new ConcurrentHashMap<>();
    private static final Object BINDING_LOCK = new Object();
    private static final ThreadLocal<Boolean> EXPLICIT_BIND_REQUEST = ThreadLocal.withInitial(() -> false);

    private static final List<Predicate<Block>> EXCLUDED_BLOCKS = new CopyOnWriteArrayList<>();
    private static final List<BiPredicate<PlayerInteractEvent.RightClickBlock, ServerPlayer>> SPECIAL_INTERACT_HANDLERS =
            new CopyOnWriteArrayList<>();
    private static final Map<String, BiFunction<Level, BlockPos, Component>> BINDING_VALIDATORS =
            new ConcurrentHashMap<>();
    private static final Map<String, Predicate<Block>> DYNAMIC_BLOCK_MATCHERS = new ConcurrentHashMap<>();
    private static final List<RootPosHook> ROOT_POS_HOOKS = new CopyOnWriteArrayList<>();

    public static final Map<String, MachineBindingTarget> CLASS_TARGET_MAP = new LinkedHashMap<>();
    private static final Map<String, Boolean> PREFIX_GUI_MAP = new LinkedHashMap<>();
    private static final Map<String, ItemStack> ICON_CACHE = new ConcurrentHashMap<>();

    // Multi-block part -> assembled machine item for icon and name resolution.
    public static final Map<String, String> MULTI_PART_ROOT_MAP = Map.ofEntries(
            Map.entry("tacz:workbench_a", "tacz:gun_smith_table"),
            Map.entry("tacz:workbench_b", "tacz:gun_smith_table"),
            Map.entry("tacz:workbench_c", "tacz:gun_smith_table"),
            Map.entry("block.tacz.workbench_a", "tacz:gun_smith_table"),
            Map.entry("block.tacz.workbench_b", "tacz:gun_smith_table"),
            Map.entry("block.tacz.workbench_c", "tacz:gun_smith_table"),
            Map.entry("forbidden_arcanus:clibano_main_part", "forbidden_arcanus:clibano_core"),
            Map.entry("block.forbidden_arcanus.clibano_main_part", "forbidden_arcanus:clibano_core"));

    static {
        registerRootPosResolver();
    }

    private BindingEventHandler() {}

    // ── Registration & hooks ────────────────────────────────────

    public static void registerExcludedBlock(Predicate<Block> predicate) {
        if (predicate != null && !EXCLUDED_BLOCKS.contains(predicate)) EXCLUDED_BLOCKS.add(predicate);
    }

    public static boolean isExcludedBlock(Block block) {
        for (var p : EXCLUDED_BLOCKS) if (p.test(block)) return true;
        return false;
    }

    public static void registerSpecialInteractHandler(
            BiPredicate<PlayerInteractEvent.RightClickBlock, ServerPlayer> handler) {
        if (handler != null && !SPECIAL_INTERACT_HANDLERS.contains(handler)) SPECIAL_INTERACT_HANDLERS.add(handler);
    }

    public static void registerBindingValidator(String modTypeId, BiFunction<Level, BlockPos, Component> validator) {
        if (modTypeId != null && validator != null) BINDING_VALIDATORS.put(modTypeId, validator);
    }

    public static void registerDynamicBlockMatcher(String modTypeId, Predicate<Block> matcher) {
        if (modTypeId != null && matcher != null) DYNAMIC_BLOCK_MATCHERS.put(modTypeId, matcher);
    }

    public static void registerCustomRootPosResolver(RootPosHook hook) {
        if (hook != null && !ROOT_POS_HOOKS.contains(hook)) ROOT_POS_HOOKS.add(hook);
    }

    public static void runUnderBindingLock(ServerPlayer player, Runnable action) {
        synchronized (BINDING_LOCK) {
            action.run();
            sendBindingRefresh(player);
        }
    }

    public static void registerRootPosResolver() {
        AltarBindingRegistry.registerRootPosResolver(BindingEventHandler::resolveRootPos);
    }

    /** 该执行类型是否存在可绑定的机器方块。 */
    public static boolean hasBindableTarget(@Nullable ModType modType) {
        if (modType == null) return false;
        String typeId = modType.id();
        for (MachineBindingTarget target : TARGETS) {
            if (target.modType == null || !typeId.equals(target.modType.id())) continue;
            if (target.configFlag != null) {
                boolean enabled;
                try {
                    enabled = target.configFlag.get();
                } catch (RuntimeException ignored) {
                    enabled = true;
                }
                if (!enabled) continue;
            }
            if (!isTargetModLoaded(target.modId)) continue;
            return true;
        }
        return false;
    }

    /** 网格合成配方是否只能落到“没有可绑定方块”的模组级兜底类型。 */
    public static boolean isBindlessGridRecipe(Recipe<?> recipe, @Nullable ModType modType) {
        if (!(recipe instanceof CraftingRecipe) || modType == null) return false;
        if (modType == ModType.GENERIC || modType == ModType.CUSTOM_GUI || modType.isVirtual()) return false;
        return !hasBindableTarget(modType);
    }

    public static void registerTarget(MachineBindingTarget target) {
        TARGETS.add(target);
        REGISTERED_MACHINE_BLOCKS.clear();
        for (String className : target.blockClassNames) {
            CLASS_TARGET_MAP.merge(className, target,
                    (existing, candidate) -> candidate.priority > existing.priority ? candidate : existing);
        }
        String prefix = target.blockKeyPrefix != null ? target.blockKeyPrefix : "";
        PREFIX_GUI_MAP.merge(prefix, target.supportsGui, (old, cur) -> old || cur);
    }

    /** 未确定位置时，只有注册目标和配方能确定唯一方块名称才返回。 */
    @Nullable
    public static Component findRegisteredMachineName(ModType type, @Nullable Recipe<?> recipe) {
        var candidates = REGISTERED_MACHINE_BLOCKS.computeIfAbsent(type.id(), BindingEventHandler::collectRegisteredMachineBlocks);
        String descriptionId = null;
        Component name = null;
        for (var candidate : candidates) {
            if (recipe != null && !AltarBindingRegistry.isRecipeBindingCompatible(recipe, type, candidate.blockKey())) {
                continue;
            }
            Block block = candidate.block();
            if (descriptionId != null && !descriptionId.equals(block.getDescriptionId())) return null;
            if (descriptionId == null) {
                descriptionId = block.getDescriptionId();
                name = block.getName();
            }
        }
        return name;
    }

    private static List<RegisteredMachineBlock> collectRegisteredMachineBlocks(String typeId) {
        var targets = TARGETS.stream()
                .filter(target -> target.modType != null && typeId.equals(target.modType.id())).toList();
        if (targets.isEmpty()) return List.of();
        var candidates = new ArrayList<RegisteredMachineBlock>();
        for (Block block : BuiltInRegistries.BLOCK) {
            String className = block.getClass().getName();
            for (var target : targets) {
                if (target.matchesRegisteredBlock(block, className)) {
                    candidates.add(new RegisteredMachineBlock(block, target.blockKey(block)));
                }
            }
        }
        return List.copyOf(candidates);
    }

    // ── Binding interaction & nearby binding ────────────────────

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event instanceof MachineInteractionCheckEvent) return;
        if (!RSIntegrationConfig.ENABLE_BINDING.get()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!player.isShiftKeyDown() && !EXPLICIT_BIND_REQUEST.get()) return;

        ItemStack held = player.getItemInHand(event.getHand());
        MachineBindingService.prepareHeldBook(player, held);
        Level level = event.getLevel();
        BlockPos clickedPos = event.getPos();
        Block block = level.getBlockState(clickedPos).getBlock();
        if (isExcludedBlock(block)) return;
        String className = block.getClass().getName();

        for (var special : SPECIAL_INTERACT_HANDLERS) {
            if (special.test(event, player)) return;
        }

        MachineBindingTarget matched = resolveTargetOrCustomGui(level, clickedPos, block, true);
        if (matched == null) return;

        Optional<IBindingHook> hook = AltarBindingRegistry.findHook(held);
        if (hook.isEmpty()) return;
        // In BD-only installations, crouch-right-click belongs to BD's native terminal action.
        if (!ModList.get().isLoaded(ModIds.REFINED_STORAGE) && !EXPLICIT_BIND_REQUEST.get()) return;

        Optional<AltarBinding> selectedBinding = hook.get().createBinding(held);
        if (selectedBinding.isEmpty()) return;
        ResourceLocation bindingType = selectedBinding.orElseThrow().type();
        // BD portable terminals use crouch-right-click for native network binding; require explicit chord.
        if (AltarBinding.BD_NETWORK.equals(bindingType) && !EXPLICIT_BIND_REQUEST.get()) return;

        BlockPos pos = clickedPos;
        BlockPos bindingPos = resolveRootPos(level, pos, block, className);
        Component problem = validateBindingTarget(level, matched, pos, bindingPos, className);
        if (problem != null) {
            player.displayClientMessage(problem, true);
            event.setCanceled(true);
            return;
        }

        if (!bindingPos.equals(pos)) {
            block = level.getBlockState(bindingPos).getBlock();
            MachineBindingTarget rootTarget = findTarget(block);
            if (rootTarget != null) matched = rootTarget;
            pos = bindingPos;
        }

        ResourceLocation dim = level.dimension().location();
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        String blockKey = resolveBlockKey(matched, block, be);
        ResourceLocation regId = ForgeRegistries.BLOCKS.getKey(block);
        String blockRegKey = regId != null ? regId.toString() : null;
        ItemStack displayStack = createDisplayStack(level, pos, state, be);
        Component blockName = resolveBlockName(blockKey, blockRegKey, displayStack);

        synchronized (BINDING_LOCK) {
            if (!clickedPos.equals(bindingPos) && BindingStorage.hasBinding(player.server, held, dim, clickedPos)) {
                removeBindingEntry(player, level, held, dim, clickedPos, bindingType);
            }
            Component message;
            if (BindingStorage.hasBinding(player.server, held, dim, bindingPos)) {
                removeBindingEntry(player, level, held, dim, bindingPos, bindingType);
                message = Component.translatable("gui.rs_integration.altar.unbound", blockName);
            } else {
                AltarBindingRegistry.bind(player.getUUID(), level.dimension(), bindingPos, selectedBinding.get());
                BindingStorage.addBinding(player.server, held, dim, bindingPos, blockKey, blockRegKey,
                        displayStack, player.getUUID());
                Component dimensionName = Component.translatable(
                        "dimension." + dim.getNamespace() + "." + dim.getPath()).withStyle(ChatFormatting.YELLOW);
                message = Component.translatable("gui.rs_integration.altar.bound",
                        blockName.copy().withStyle(ChatFormatting.GOLD), dimensionName,
                        Component.literal(bindingPos.toShortString()).withStyle(ChatFormatting.AQUA));
            }
            AltarBindingRegistry.invalidateScanCache();
            if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
                RSIntegrationNetwork.invalidateNetworkResolution(player.getUUID());
            }
            player.displayClientMessage(message, false);
            sendBindingRefresh(player);
        }
        event.setCancellationResult(InteractionResult.CONSUME);
        event.setCanceled(true);
    }

    private static void removeBindingEntry(ServerPlayer player, Level level, ItemStack held,
                                           ResourceLocation dim, BlockPos targetPos, ResourceLocation bindingType) {
        BindingStorage.removeBinding(player.server, held, dim, targetPos);
        AltarBindingRegistry.unbind(player.getUUID(), level.dimension(), targetPos, bindingType);
        MachineFavoritesSavedData.get(player.server).removeAt(player.getUUID(), dim, targetPos);
    }

    /** Reuses the normal binding path for client-configurable mouse chords. */
    public static void handleExplicitBind(ServerPlayer player, BlockPos pos, InteractionHand hand) {
        if (player == null || pos == null || hand == null) return;
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        PlayerInteractEvent.RightClickBlock event = new PlayerInteractEvent.RightClickBlock(player, hand, pos, hit);
        EXPLICIT_BIND_REQUEST.set(true);
        try {
            onRightClickBlock(event);
        } finally {
            EXPLICIT_BIND_REQUEST.remove();
        }
    }

    public static boolean isPotentialBindingTarget(Block block) {
        if (isExcludedBlock(block)) return false;
        if (isEnabledRegisteredTarget(block)) return true;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        return id != null && RSIntegrationConfig.CUSTOM_GUI_MACHINE_MODS.get().contains(id.getNamespace());
    }

    static boolean isEnabledRegisteredTarget(Block block) {
        return findEnabledTarget(block) != null;
    }

    @Nullable
    static NearbyTarget prepareNearbyTarget(ServerLevel level, BlockPos clickedPos) {
        Block block = level.getBlockState(clickedPos).getBlock();
        if (isExcludedBlock(block)) return null;
        String className = block.getClass().getName();
        MachineBindingTarget target = resolveTargetOrCustomGui(level, clickedPos, block, false);
        if (target == null) return null;

        BlockPos rootPos = resolveRootPos(level, clickedPos, block, className);
        if (validateBindingTarget(level, target, clickedPos, rootPos, className) != null) return null;

        if (!rootPos.equals(clickedPos)) {
            MachineBindingTarget rootTarget = findEnabledTarget(level.getBlockState(rootPos).getBlock());
            if (rootTarget != null) target = rootTarget;
        }
        return new NearbyTarget(rootPos.immutable(), target);
    }

    static NearbyBindResult bindNearbyTarget(ServerPlayer player, ServerLevel level, ItemStack connector,
                                             AltarBinding networkBinding, NearbyTarget nearbyTarget,
                                             Set<BlockPos> knownPlayerBindings) {
        BlockPos pos = nearbyTarget.rootPos();
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        MachineBindingTarget currentTarget = resolveContextualTarget(level, pos, block, findEnabledTarget(block));
        MachineBindingTarget target = currentTarget != null ? currentTarget : nearbyTarget.target();

        BlockEntity be = level.getBlockEntity(pos);
        String blockKey = resolveBlockKey(target, block, be);
        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(block);
        String blockRegKey = blockId != null ? blockId.toString() : null;
        ItemStack displayStack = createDisplayStack(level, pos, state, be);
        ResourceLocation dim = level.dimension().location();

        synchronized (BINDING_LOCK) {
            if (knownPlayerBindings.contains(pos)
                    || BindingStorage.hasBinding(player.server, connector, dim, pos)
                    || AltarBindingRegistry.isBound(level.dimension(), pos, player)) {
                return NearbyBindResult.ALREADY_BOUND;
            }
            if (!BindingStorage.addBinding(player.server, connector, dim, pos, blockKey, blockRegKey,
                    displayStack, player.getUUID())) {
                return NearbyBindResult.ALREADY_BOUND;
            }
            AltarBindingRegistry.bind(player.getUUID(), level.dimension(), pos,
                    new AltarBinding(networkBinding.type(), networkBinding.displayName(),
                            networkBinding.data().copy()));
            knownPlayerBindings.add(pos);
            return NearbyBindResult.BOUND;
        }
    }

    private static final String CREATE_BASIN_BE_CLASS =
            "com.simibubi.create.content.processing.basin.BasinBlockEntity";

    private static boolean isCreatePressModType(@Nullable String typeId) {
        return "create_press".equals(typeId) || "create_compacting".equals(typeId);
    }

    private static boolean hasCreateBasinTwoBlocksBelow(@Nullable Level level, @Nullable BlockPos pos) {
        if (level == null || pos == null) return false;
        BlockPos below2 = pos.below(2);
        if (!level.isLoaded(below2)) return false;
        BlockEntity belowBe = level.getBlockEntity(below2);
        return belowBe != null && !belowBe.isRemoved()
                && CREATE_BASIN_BE_CLASS.equals(belowBe.getClass().getName());
    }

    @Nullable
    private static MachineBindingTarget resolveContextualTarget(
            @Nullable Level level, @Nullable BlockPos pos, Block block, @Nullable MachineBindingTarget base) {
        if (base == null || !isCreatePressModType(base.modType.id())) return base;
        String preferredId = hasCreateBasinTwoBlocksBelow(level, pos) ? "create_compacting" : "create_press";
        if (preferredId.equals(base.modType.id())) return base;
        String className = block.getClass().getName();
        for (MachineBindingTarget target : TARGETS) {
            if (preferredId.equals(target.modType.id())
                    && target.configFlag.get()
                    && isTargetModLoaded(target.modId)
                    && target.matches(block, className)) {
                return target;
            }
        }
        return base;
    }

    @Nullable
    private static MachineBindingTarget resolveTargetOrCustomGui(Level level, BlockPos pos, Block block,
                                                                 boolean logNoMatch) {
        MachineBindingTarget target = resolveContextualTarget(level, pos, block, findEnabledTarget(block));
        if (target != null) return target;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        if (logNoMatch) {
            RsiCore.LOGGER.debug("[RSI-Bind] No match: class={} regName={}", block.getClass().getName(), id);
        }
        if (id == null || !RSIntegrationConfig.CUSTOM_GUI_MACHINE_MODS.get().contains(id.getNamespace())) return null;
        if (!(level.getBlockEntity(pos) instanceof MenuProvider)) return null;
        return new MachineBindingTarget(id.getNamespace(), ModType.byId("custom_gui"),
                RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS, List.of(), null, true);
    }

    @Nullable
    private static Component validateBindingTarget(Level level, MachineBindingTarget target,
                                                   BlockPos clickedPos, BlockPos rootPos, String className) {
        var validator = BINDING_VALIDATORS.get(target.modType.id());
        if (validator != null) {
            Component problem = validator.apply(level, rootPos);
            if (problem != null) return problem;
        }
        if ("forbidden_arcanus_clibano".equals(target.modType.id())
                && rootPos.equals(clickedPos)
                && !CLIBANO_MAIN_PART_CLASS.equals(className)) {
            return Component.translatable("rsi.clibano.error.structure_missing");
        }
        return null;
    }

    private static String resolveBlockKey(MachineBindingTarget target, Block block, @Nullable BlockEntity be) {
        if (target.modePrefix != null && be != null) {
            return target.modePrefix.apply(be) + "||" + block.getDescriptionId();
        }
        if ("ironfurnaces_furnace".equals(target.modType.id()) && FurnaceMachineAccess.isIronFurnace(be)) {
            return ironFurnacePrefix(be) + "||" + block.getDescriptionId();
        }
        if (isCreatePressModType(target.modType.id()) && be != null && be.getLevel() != null) {
            String prefix = hasCreateBasinTwoBlocksBelow(be.getLevel(), be.getBlockPos())
                    ? "create_compacting" : "create_press";
            return prefix + "||" + block.getDescriptionId();
        }
        return target.blockKey(block);
    }

    @Nullable
    private static MachineBindingTarget findEnabledTarget(Block block) {
        if (isExcludedBlock(block)) return null;
        String className = block.getClass().getName();
        MachineBindingTarget best = null;
        for (MachineBindingTarget target : TARGETS) {
            if (!target.configFlag.get() || !isTargetModLoaded(target.modId) || !target.matches(block, className)) {
                continue;
            }
            if (best == null || target.priority > best.priority) best = target;
        }
        return best;
    }

    private static boolean isTargetModLoaded(String modId) {
        return "minecraft".equals(modId) || ModList.get().isLoaded(modId)
                || (ModIds.CONFLUENCE.equals(modId) && ModList.get().isLoaded(ModIds.TERRA_CURIO));
    }

    private static ItemStack createDisplayStack(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be) {
        ItemStack displayStack = state.getBlock().getCloneItemStack(level, pos, state);
        if (be == null || displayStack.isEmpty() || !be.getClass().getName().contains("GunSmithTable")) {
            return displayStack;
        }
        // TACZ gun workbenches need BlockEntityTag for BEWLR rendering & hover name without bloated inventory/energy.
        CompoundTag beData = be.saveWithoutMetadata();
        if (beData.isEmpty()) return displayStack;
        beData.remove("Items");
        beData.remove("Inventory");
        beData.remove("inventory");
        beData.remove("Energy");
        displayStack.getOrCreateTag().put("BlockEntityTag", beData);
        if (beData.contains("BlockId", Tag.TAG_STRING)) {
            displayStack.getOrCreateTag().putString("BlockId", beData.getString("BlockId"));
        }
        return displayStack;
    }

    private static String ironFurnacePrefix(BlockEntity be) {
        Object recipeType = Reflect.getField(be, "recipeType").orElse(null);
        ResourceLocation id = recipeType instanceof RecipeType<?> type
                ? ForgeRegistries.RECIPE_TYPES.getKey(type) : null;
        if (id != null && "blasting".equals(id.getPath())) return "ironfurnaces_blast_furnace";
        if (id != null && "smoking".equals(id.getPath())) return "ironfurnaces_smoker";
        return "ironfurnaces_furnace";
    }

    // ── Target descriptor ───────────────────────────────────────

    public static final class MachineBindingTarget {
        final String modId;
        final ModType modType;
        final ForgeConfigSpec.BooleanValue configFlag;
        private final List<String> blockClassNames;
        @Nullable private final List<String> blockRegistryKeys;
        @Nullable private final String blockKeyPrefix;
        public final boolean supportsGui;
        private final int priority;
        @Nullable private Function<BlockEntity, String> modePrefix;

        public MachineBindingTarget withModePrefix(Function<BlockEntity, String> resolver) {
            this.modePrefix = resolver;
            return this;
        }

        public MachineBindingTarget(String modId, ModType modType, ForgeConfigSpec.BooleanValue configFlag,
                                    List<String> blockClassNames, @Nullable String blockKeyPrefix) {
            this(modId, modType, configFlag, blockClassNames, null, blockKeyPrefix, true, 0);
        }

        public MachineBindingTarget(String modId, ModType modType, ForgeConfigSpec.BooleanValue configFlag,
                                    List<String> blockClassNames, @Nullable String blockKeyPrefix,
                                    boolean supportsGui) {
            this(modId, modType, configFlag, blockClassNames, null, blockKeyPrefix, supportsGui, 0);
        }

        public MachineBindingTarget(String modId, ModType modType, ForgeConfigSpec.BooleanValue configFlag,
                                    List<String> blockClassNames, @Nullable List<String> blockRegistryKeys,
                                    @Nullable String blockKeyPrefix, boolean supportsGui) {
            this(modId, modType, configFlag, blockClassNames, blockRegistryKeys, blockKeyPrefix, supportsGui, 0);
        }

        public MachineBindingTarget(String modId, ModType modType, ForgeConfigSpec.BooleanValue configFlag,
                                    List<String> blockClassNames, @Nullable List<String> blockRegistryKeys,
                                    @Nullable String blockKeyPrefix, boolean supportsGui, int priority) {
            this.modId = modId;
            this.modType = modType;
            this.configFlag = configFlag;
            this.blockClassNames = blockClassNames;
            this.blockRegistryKeys = blockRegistryKeys;
            this.blockKeyPrefix = blockKeyPrefix;
            this.supportsGui = supportsGui;
            this.priority = priority;
        }

        public ModType modType() { return modType; }

        boolean matches(Block block, String className) {
            var dynamic = DYNAMIC_BLOCK_MATCHERS.get(modType.id());
            return (dynamic != null && dynamic.test(block)) || matchesRegisteredBlock(block, className);
        }

        private boolean matchesRegisteredBlock(Block block, String className) {
            if (!blockClassNames.isEmpty()) {
                if (blockClassNames.contains(className)) return true;
                for (Class<?> c = block.getClass().getSuperclass(); c != null; c = c.getSuperclass()) {
                    if (blockClassNames.contains(c.getName())) return true;
                }
            }
            if (blockRegistryKeys != null) {
                ResourceLocation regKey = ForgeRegistries.BLOCKS.getKey(block);
                if (regKey != null) {
                    String regStr = regKey.toString();
                    for (String key : blockRegistryKeys) {
                        if (regStr.equals(key) || (key.endsWith(":*")
                                && regStr.startsWith(key.substring(0, key.length() - 1)))) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        String blockKey(Block block) {
            return blockKeyPrefix != null ? blockKeyPrefix + "||" + block.getDescriptionId() : block.getDescriptionId();
        }
    }

    // ── Display name, GUI capability, & icon resolution ─────────

    private static String stripBlockKeyPrefix(String blockKey) {
        int sep = blockKey.indexOf("||");
        return (sep >= 0 && sep < blockKey.length() - 2) ? blockKey.substring(sep + 2) : blockKey;
    }

    @Nullable
    private static String descIdToRegKey(String descId) {
        if (!descId.startsWith("block.")) return null;
        String rest = descId.substring(6);
        int dot = rest.indexOf('.');
        return dot > 0 ? rest.substring(0, dot) + ":" + rest.substring(dot + 1) : null;
    }

    @Nullable
    private static Component translateMappedRoot(@Nullable String key) {
        String rootKey = key == null ? null : MULTI_PART_ROOT_MAP.get(key);
        ResourceLocation rl = rootKey == null ? null : ResourceLocation.tryParse(rootKey);
        Block rootBlock = rl == null ? null : ForgeRegistries.BLOCKS.getValue(rl);
        return rootBlock != null ? Component.translatable(rootBlock.getDescriptionId()) : null;
    }

    public static Component resolveBlockName(String blockKey) {
        return resolveBlockName(blockKey, descIdToRegKey(stripBlockKeyPrefix(blockKey)), null);
    }

    public static Component resolveBlockName(String blockKey, @Nullable String blockRegKey) {
        return resolveBlockName(blockKey, blockRegKey, null);
    }

    public static Component resolveBlockName(String blockKey, @Nullable String blockRegKey,
                                             @Nullable ItemStack displayStack) {
        if (blockKey != null && blockKey.startsWith("pmmo_salvage||")) {
            return Component.translatable(SharedText.machineTypeKey(ModIds.ID_PMMO_SALVAGE));
        }
        String descId = stripBlockKeyPrefix(blockKey);

        if (displayStack != null && !displayStack.isEmpty()) {
            if (displayStack.hasTag()) {
                var tag = displayStack.getTag();
                String realBlockId = extractBlockId(tag);
                if (realBlockId != null && !realBlockId.isEmpty()) {
                    String resolveId = MULTI_PART_ROOT_MAP.getOrDefault(realBlockId, realBlockId);
                    ResourceLocation rl = ResourceLocation.tryParse(resolveId);
                    Block realBlock = rl == null ? null : ForgeRegistries.BLOCKS.getValue(rl);
                    if (realBlock != null && realBlock != Blocks.AIR) {
                        return Component.translatable(realBlock.getDescriptionId());
                    }
                    if (!tag.contains("BlockId", Tag.TAG_STRING)) {
                        ItemStack copy = displayStack.copy();
                        copy.getOrCreateTag().putString("BlockId", realBlockId);
                        Component hoverName = copy.getHoverName();
                        if (hoverName != null && !hoverName.getString().isEmpty()) return hoverName;
                    }
                }
            }
            Component hoverName = displayStack.getHoverName();
            if (hoverName != null && !hoverName.getString().isEmpty()) return hoverName;
        }

        Component mapped = translateMappedRoot(blockRegKey);
        if (mapped != null) return mapped;
        mapped = translateMappedRoot(descId);
        return mapped != null ? mapped : Component.translatable(descId);
    }

    public static boolean supportsGuiByBlockKey(String blockKey) {
        if (blockKey == null || blockKey.isEmpty()) return false;
        int sep = blockKey.indexOf("||");
        String prefix = sep >= 0 ? blockKey.substring(0, sep) : "";
        return PREFIX_GUI_MAP.getOrDefault(prefix, prefix.isEmpty());
    }

    public static boolean supportsGuiByInfo(BindingInfo info) {
        if (!supportsGuiByBlockKey(info.blockKey())) return false;
        String regKey = info.blockRegKey();
        ResourceLocation rl = regKey == null ? null : ResourceLocation.tryParse(regKey);
        Block block = rl == null ? null : ForgeRegistries.BLOCKS.getValue(rl);
        if (block != null) {
            MachineBindingTarget target = findTarget(block);
            if (target != null && !target.supportsGui) return false;
        }
        return true;
    }

    public static boolean supportsGuiAt(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.hasChunkAt(pos)) return false;
        MachineBindingTarget target = findTarget(level.getBlockState(pos).getBlock());
        return target != null && target.supportsGui;
    }

    /** Client-side read-only target lookup shared by the binding HUD. */
    @Nullable
    public static BlockPos bindingTargetPos(Level level, BlockPos clickedPos) {
        if (level == null || clickedPos == null) return null;
        Block block = level.getBlockState(clickedPos).getBlock();
        if (resolveTargetOrCustomGui(level, clickedPos, block, false) == null) return null;
        return resolveRootPos(level, clickedPos, block, block.getClass().getName());
    }

    @Nullable
    private static MachineBindingTarget findTarget(Block block) {
        String className = block.getClass().getName();
        MachineBindingTarget best = CLASS_TARGET_MAP.get(className);
        for (MachineBindingTarget target : TARGETS) {
            if (target.matches(block, className) && (best == null || target.priority > best.priority)) {
                best = target;
            }
        }
        return best;
    }

    @Nullable
    private static String extractBlockId(CompoundTag tag) {
        if (tag.contains("BlockId", Tag.TAG_STRING)) return tag.getString("BlockId");
        if (tag.contains("BlockEntityTag")) {
            var beTag = tag.getCompound("BlockEntityTag");
            if (beTag.contains("BlockId", Tag.TAG_STRING)) return beTag.getString("BlockId");
        }
        return null;
    }

    @Nullable
    private static ResourceLocation resolveIconRedirect(@Nullable String realBlockId, @Nullable String blockRegKey,
                                                        @Nullable ResourceLocation itemRl) {
        if (realBlockId != null) {
            ResourceLocation rl = ResourceLocation.tryParse(MULTI_PART_ROOT_MAP.getOrDefault(realBlockId, realBlockId));
            if (rl != null) return rl;
        }
        if (blockRegKey != null) {
            String mapped = MULTI_PART_ROOT_MAP.get(blockRegKey);
            if (mapped != null) {
                ResourceLocation rl = ResourceLocation.tryParse(mapped);
                if (rl != null) return rl;
            }
        }
        if (itemRl != null) {
            String mapped = MULTI_PART_ROOT_MAP.get(itemRl.toString());
            if (mapped != null) return ResourceLocation.tryParse(mapped);
        }
        return null;
    }

    public static ItemStack resolveBlockIcon(@Nullable String blockRegKey, String blockKey,
                                             @Nullable ItemStack displayStack) {
        if (displayStack != null && !displayStack.isEmpty()) {
            ResourceLocation itemRl = ForgeRegistries.ITEMS.getKey(displayStack.getItem());
            if (itemRl != null && "air".equals(itemRl.getPath())) {
                displayStack = null;
            } else if (displayStack.hasTag()) {
                ResourceLocation iconItemId = resolveIconRedirect(
                        extractBlockId(displayStack.getTag()), blockRegKey, itemRl);
                if (iconItemId != null) {
                    Item iconItem = ForgeRegistries.ITEMS.getValue(iconItemId);
                    if (iconItem != null && iconItem != Items.AIR) {
                        ItemStack result = new ItemStack(iconItem);
                        result.setTag(displayStack.getTag().copy());
                        return result;
                    }
                }
                return displayStack.copy();
            } else if (itemRl != null) {
                return displayStack.copy();
            }
        }

        String cacheKey = (blockRegKey != null ? blockRegKey : "") + "\0" + (blockKey != null ? blockKey : "");
        ItemStack cached = ICON_CACHE.get(cacheKey);
        if (cached != null) return cached.copy();

        ItemStack result = computeBlockIcon(blockRegKey, blockKey);
        ICON_CACHE.put(cacheKey, result.copy());
        return result;
    }

    private static ItemStack computeBlockIcon(@Nullable String blockRegKey, @Nullable String blockKey) {
        if (blockRegKey != null) {
            String targetKey = MULTI_PART_ROOT_MAP.getOrDefault(blockRegKey, blockRegKey);
            ItemStack item = getValidItemStack(ResourceLocation.tryParse(targetKey));
            if (item != null) return item;
        }
        if (blockKey == null || blockKey.isEmpty()) return new ItemStack(Items.CRAFTING_TABLE);

        int sep = blockKey.indexOf("||");
        String descId = sep >= 0 ? blockKey.substring(sep + 2) : blockKey;
        String rootKeyFromDesc = MULTI_PART_ROOT_MAP.get(descId);
        if (rootKeyFromDesc != null) {
            ItemStack item = getValidItemStack(ResourceLocation.tryParse(rootKeyFromDesc));
            if (item != null) return item;
        }

        if (descId.startsWith("block.")) {
            String rest = descId.substring(6);
            int dot = rest.indexOf('.');
            if (dot > 0) {
                String namespace = rest.substring(0, dot);
                ItemStack direct = getValidItemStack(ResourceLocation.tryParse(namespace + ":" + rest.substring(dot + 1)));
                if (direct != null) return direct;
                for (var block : ForgeRegistries.BLOCKS) {
                    var key = ForgeRegistries.BLOCKS.getKey(block);
                    if (key != null && namespace.equals(key.getNamespace())
                            && descId.equals(block.getDescriptionId()) && block.asItem() != Items.AIR) {
                        return new ItemStack(block.asItem());
                    }
                }
            }
        }
        return new ItemStack(Items.CRAFTING_TABLE);
    }

    @Nullable
    private static ItemStack getValidItemStack(@Nullable ResourceLocation rl) {
        if (rl == null) return null;
        var item = ForgeRegistries.ITEMS.getValue(rl);
        if (item != null && item != Items.AIR) return new ItemStack(item);
        var block = ForgeRegistries.BLOCKS.getValue(rl);
        if (block != null && block != Blocks.AIR && block.asItem() != Items.AIR) {
            return new ItemStack(block.asItem());
        }
        return null;
    }

    static void sendBindingRefresh(ServerPlayer player) {
        MachineBindingSyncBridge.send(player);
    }

    // ── Player lifecycle events ─────────────────────────────────

    @SubscribeEvent
    public static void prepareBindingsOnLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) MachineBindingService.prepareHeldBooks(player);
    }

    @SubscribeEvent
    public static void prepareCarriedBindings(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.START && event.player instanceof ServerPlayer player) {
            MachineBindingService.prepareHeldBooksIfNeeded(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            BindingSyncRequestRateLimiter.onPlayerLogout(player.getUUID());
            MachineBindingService.clearPlayerState(player.getUUID());
        }
    }

    // ── Multiblock root resolution ──────────────────────────────

    static BlockPos resolveRootPos(Level level, BlockPos pos, Block block, String className) {
        if (TWO_TALL_BLOCKS.contains(className)) {
            BlockState state = level.getBlockState(pos);
            for (var property : state.getProperties()) {
                if ("half".equals(property.getName()) && "upper".equals(String.valueOf(state.getValue(property)))) {
                    return pos.below();
                }
            }
        }
        for (RootPosHook hook : ROOT_POS_HOOKS) {
            BlockPos resolved = hook.resolve(level, pos, block, className);
            if (resolved != null) return resolved;
        }
        if (CLIBANO_SHELL_BLOCKS.contains(className)) {
            try {
                // ClibanoPart.findMainPos is a default interface method; keep getMethod for interface dispatch.
                Method findMainPos = block.getClass().getMethod("findMainPos", Level.class, BlockPos.class);
                if (findMainPos.invoke(block, level, pos) instanceof Optional<?> optional
                        && optional.orElse(null) instanceof BlockPos mainPos) {
                    BlockEntity main = level.getBlockEntity(mainPos);
                    if (main != null && !main.isRemoved() && CLIBANO_MAIN_BE_CLASS.equals(main.getClass().getName())) {
                        return mainPos;
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI-Bind] Clibano main-pos resolution failed at {}", pos, e);
            }
            BlockPos nearbyMain = findNearbyClibanoMainPart(level, pos);
            return nearbyMain != null ? nearbyMain : pos;
        }
        if (className.contains("GunSmithTableBlock")) {
            Object root = Reflect.invokeExact(block, "getRootPos",
                    new Class<?>[]{BlockPos.class, BlockState.class}, pos, level.getBlockState(pos)).orElse(null);
            return root instanceof BlockPos rootPos && !rootPos.equals(pos) ? rootPos : pos;
        }

        ResourceLocation blockKey = ForgeRegistries.BLOCKS.getKey(block);
        if (blockKey != null) {
            switch (blockKey.toString()) {
                case "irons_spellbooks:inscription_table" -> {
                    return resolveInscriptionTableRootPos(level, pos, blockKey);
                }
                case "ars_nouveau:scribes_table" -> {
                    BlockEntity clickedTile = level.getBlockEntity(pos);
                    if (clickedTile != null
                            && Reflect.invoke(clickedTile, "getLogicTile").orElse(null) instanceof BlockEntity logicTile
                            && !logicTile.isRemoved()) {
                        return logicTile.getBlockPos();
                    }
                }
                case "malum:spirit_crucible_component" -> {
                    BlockPos corePos = pos.below();
                    ResourceLocation coreKey = ForgeRegistries.BLOCKS.getKey(level.getBlockState(corePos).getBlock());
                    if (coreKey != null && "malum:spirit_crucible".equals(coreKey.toString())) return corePos;
                }
                default -> { }
            }
        }

        if ("com.github.tartaricacid.touhoulittlemaid.block.BlockAltar".equals(className)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                BlockPos centre = resolveTlmAltarCentreFallback(be);
                if (centre != null) return centre;
            }
        }

        if (blockKey != null && isL2ModularBlock(block)) {
            String ns = blockKey.getNamespace();
            if ((ModIds.YOUKAISHOMECOMING.equals(ns) || ModIds.YOUKAISFEASTS.equals(ns))
                    && ("steamer_rack".equals(blockKey.getPath()) || "steamer_lid".equals(blockKey.getPath()))) {
                BlockPos.MutableBlockPos cursor = pos.mutable();
                for (int i = 0; i < 16; i++) {
                    cursor.move(Direction.DOWN);
                    ResourceLocation belowKey = ForgeRegistries.BLOCKS.getKey(level.getBlockState(cursor).getBlock());
                    if (belowKey != null && ns.equals(belowKey.getNamespace()) && "steamer_pot".equals(belowKey.getPath())) {
                        return cursor.immutable();
                    }
                }
            }
        }
        return pos;
    }

    static BlockPos resolveInscriptionTableRootPos(Level level, BlockPos pos, ResourceLocation blockKey) {
        BlockState state = level.getBlockState(pos);
        if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                || !state.hasProperty(BlockStateProperties.CHEST_TYPE)
                || state.getValue(BlockStateProperties.CHEST_TYPE) != ChestType.LEFT) {
            return pos;
        }
        Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        // 铁魔法 InscriptionTableBlock.setPlacedBy 把 RIGHT 放在基准格、LEFT 放在 facing.getClockWise()，
        // 从 LEFT 找回 RIGHT 主格的方向应为 facing.getCounterClockWise()（与 getNeighbourDirection 一致）。
        BlockPos rightPos = pos.relative(facing.getCounterClockWise());
        BlockState rightState = level.getBlockState(rightPos);
        if (blockKey.equals(ForgeRegistries.BLOCKS.getKey(rightState.getBlock()))
                && rightState.hasProperty(BlockStateProperties.CHEST_TYPE)
                && rightState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.RIGHT
                && rightState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && rightState.getValue(BlockStateProperties.HORIZONTAL_FACING) == facing) {
            return rightPos;
        }
        return pos;
    }

    @Nullable
    static BlockPos findNearbyClibanoMainPart(Level level, BlockPos origin) {
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (BlockPos candidate : BlockPos.betweenClosed(origin.offset(-2, -2, -2), origin.offset(2, 2, 2))) {
            BlockEntity be = level.getBlockEntity(candidate);
            if (be == null || be.isRemoved() || !CLIBANO_MAIN_BE_CLASS.equals(be.getClass().getName())) continue;
            double distance = candidate.distSqr(origin);
            if (distance < nearestDistance) {
                nearest = candidate.immutable();
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private static boolean isL2ModularBlock(Block block) {
        for (Class<?> c = block.getClass(); c != null; c = c.getSuperclass()) {
            if (L2_MODULAR_BLOCK_CLASSES.contains(c.getName())) return true;
        }
        return false;
    }

    @Nullable
    private static BlockPos resolveTlmAltarCentreFallback(BlockEntity be) {
        Object raw = Reflect.invoke(be, "getBlockPosList")
                .flatMap(data -> Reflect.<Object>invoke(data, "getData"))
                .orElse(null);
        if (raw instanceof List<?> positions) {
            for (Object value : positions) {
                if (value instanceof BlockPos candidatePos) return candidatePos.immutable();
            }
        }
        return null;
    }
}
