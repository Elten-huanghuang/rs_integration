package com.huanghuang.rsintegration.network.binding;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.machine.FurnaceMachineAccess;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineTypeCompatibility;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Registry that maps world positions to altar bindings (mod machine type
 * and RS network info). Bindings survive server restarts through the
 * server-authoritative index; terminal items only carry a binding-book UUID.
 *
 * <p><b>Limitation (Ship-of-Theseus):</b> If a bound machine is destroyed
 * and replaced with the same block type at the same coordinates, the
 * binding remains valid. This is mitigated by fresh BE validation on craft,
 * capability checks on access, and lazy cleanup on missing machines.</p>
 */
public final class AltarBindingRegistry {

    @FunctionalInterface
    public interface BindingCompatibilityCheck {
        boolean isCompatible(Recipe<?> recipe, ModType type, @Nullable String blockKey);
    }

    @FunctionalInterface
    public interface ExternalProcessIdResolver {
        @Nullable ResourceLocation resolve(Recipe<?> recipe, RegistryAccess access);
    }

    @FunctionalInterface
    public interface StorageAvailabilityCheck {
        boolean isAvailable(StorageReference reference, ServerPlayer player);
    }

    @FunctionalInterface
    public interface RootPosResolver {
        BlockPos resolve(Level level, BlockPos pos, Block block, String blockClassName);
    }

    @FunctionalInterface
    public interface RsBindingCheck {
        boolean isAvailable(ServerPlayer player, AltarBinding binding);
    }

    public interface RecipeMachineStateRule {
        boolean requiresLiveState(Recipe<?> recipe);
        boolean accepts(BlockEntity be, Recipe<?> recipe);
    }

    public record BoundMachine(ResourceLocation dim, BlockPos pos, ModType type,
                               @Nullable String blockKey) {}

    private record TickCache(long tick, long bindingRevision, int inventoryChanges,
                             Set<String> modTypeIds, Map<String, Set<String>> blockKeysByType) {}

    private static final OwnerScopedBindingIndex<GlobalPos, ResourceLocation, AltarBinding> BINDINGS =
            new OwnerScopedBindingIndex<>();
    private static final Map<ResourceLocation, IBindingHook> HOOKS = new ConcurrentHashMap<>();
    private static final List<Function<Recipe<?>, ModType>> RECIPE_TYPE_OVERRIDES = new CopyOnWriteArrayList<>();
    private static final List<RecipeMachineStateRule> RECIPE_MACHINE_STATE_RULES = new CopyOnWriteArrayList<>();
    private static final Map<String, BiPredicate<ItemStack, ResourceLocation>> DISPLAY_RECIPE_FILTERS =
            new ConcurrentHashMap<>();
    private static final Map<String, Predicate<BindingStorage.BindingEntry>> DYNAMIC_TYPE_MATCHERS =
            new ConcurrentHashMap<>();

    private static volatile BindingCompatibilityCheck compatibilityCheck = (recipe, type, blockKey) -> true;
    private static volatile ExternalProcessIdResolver externalProcessIdResolver = (recipe, access) -> null;
    private static volatile StorageAvailabilityCheck storageAvailabilityCheck = (reference, player) -> false;
    private static volatile RootPosResolver rootPosResolver = (level, pos, block, name) -> pos;
    private static volatile RsBindingCheck rsBindingCheck = (player, binding) -> false;
    private static volatile BiPredicate<String, ResourceLocation> externalProcessSupportCheck = (regKey, processId) -> false;

    // 背包、绑定和显式失效通知立即触发重扫，其余机器与存储状态最多缓存 20 tick。
    private static final long SCAN_CACHE_TTL_TICKS = 20L;
    private static final AtomicLong BINDING_REVISION = new AtomicLong();
    private static final Map<UUID, TickCache> SCAN_CACHE = new ConcurrentHashMap<>();

    /** 更多熔炉三族（熔炉/高炉/烟熏炉）绑定键的公共前缀。 */
    private static final String IRON_FURNACE_KEY_PREFIX = "ironfurnaces_";
    private static final String[] AETHER_SUB_IDS = {"aether_freezer", "aether_incubator", "aether_altar"};
    private static final Map<String, String> COMPATIBLE_TYPE_ALIASES = Map.of(
            "ironfurnaces_furnace", "vanilla_furnace",
            "ironfurnaces_blast_furnace", "vanilla_blast_furnace",
            "ironfurnaces_smoker", "vanilla_smoker",
            ModIds.ID_CANDLELIGHT_COOKING_POT, ModIds.ID_FC_COOKING_POT,
            ModIds.ID_BAKERY_COOKING_POT, ModIds.ID_FC_COOKING_POT,
            "create_crushing_wheel", "create_millstone");
    private static final Set<String> YHK_COOKING_POT_IDS = Set.of(
            "youkaishomecoming_cooking_small",
            "youkaishomecoming_cooking_short",
            "youkaishomecoming_cooking_large");
    private static final Set<String> LETS_DO_COOKING_POT_IDS = Set.of(
            ModIds.ID_FC_COOKING_POT, ModIds.ID_CANDLELIGHT_COOKING_POT, ModIds.ID_BAKERY_COOKING_POT);
    private static final Set<String> SHARED_COOKING_POT_LEAVES = Set.of(
            ModIds.ID_FD_COOKING_POT, ModIds.ID_MD_COPPER_POT, ModIds.ID_DD_MONSTER_POT);

    /** Concrete single-machine / leaf ModTypes whose recipe ID folders are content groups, not machine subtypes. */
    private static final Set<String> FLAT_SUBTYPE_IDS = Set.of(
            ModIds.ID_PMMO_SALVAGE, "smithing",
            ModIds.TOUHOU_LITTLE_MAID, ModIds.ID_CTHULHU_FLESH_ALTAR,
            ModIds.ID_BIOMANCY_DIGESTER, ModIds.ID_BIOMANCY_BIO_LAB,
            ModIds.ID_BIOMANCY_DECOMPOSER, ModIds.ID_BIOMANCY_BIO_FORGE,
            ModIds.ID_EMBERS_MELTER, ModIds.ID_EMBERS_MIXER,
            ModIds.ID_EMBERS_STAMPER, ModIds.ID_EMBERS_MINI_BOILER,
            ModIds.ID_ARS_APPARATUS, ModIds.ID_ARS_IMBUEMENT, ModIds.ID_ARS_SCRIBES_TABLE,
            ModIds.ID_AVARITIA_CRAFTING, ModIds.ID_UNTIL_ETERNITY_END_CRAFTING,
            "mythicbotany_mana_infuser", "crockpot_birdcage",
            ModIds.ID_FA_CLIBANO, ModIds.FARMINGFORBLOCKHEADS, "goety_cursed_infuser",
            "malum_spirit_crucible", "malum_runic_workbench",
            ModIds.ID_SUMMONING_RITUALS, ModIds.ID_AETHERWORKS_METAL_FORMER,
            ModIds.CROCKPOT, ModIds.TACZ, ModIds.GOETY, "goety_brazier", "confluence",
            ModIds.ID_FR_KETTLE, "iss_csw_spell_forge",
            "irons_spellbooks_scroll_forge", "irons_spellbooks_arcane_anvil",
            ModIds.ID_FD_SKILLET, ModIds.ID_FD_COOKING_POT, ModIds.ID_MD_COPPER_POT,
            ModIds.ID_DD_MONSTER_POT, ModIds.ID_FD_CUTTING_BOARD, ModIds.AETHER);

    static {
        MachineBindingService.registerStorageDelegate();
    }

    private AltarBindingRegistry() {}

    // ── Extension / hook registration ─────────────────────────────

    public static void registerHook(ResourceLocation type, IBindingHook hook) { HOOKS.put(type, hook); }

    public static void registerRecipeTypeOverride(Function<Recipe<?>, ModType> resolver) {
        if (resolver != null && !RECIPE_TYPE_OVERRIDES.contains(resolver)) RECIPE_TYPE_OVERRIDES.add(resolver);
    }

    public static void registerCompatibilityCheck(BindingCompatibilityCheck check) {
        if (check != null) compatibilityCheck = check;
    }

    public static void registerExternalProcessIdResolver(ExternalProcessIdResolver resolver) {
        if (resolver != null) externalProcessIdResolver = resolver;
    }

    public static void registerRootPosResolver(RootPosResolver resolver) {
        if (resolver != null) rootPosResolver = resolver;
    }

    public static void registerRsBindingCheck(RsBindingCheck check) {
        if (check != null) rsBindingCheck = check;
    }

    public static void registerStorageAvailabilityCheck(StorageAvailabilityCheck check) {
        if (check != null) storageAvailabilityCheck = check;
    }

    public static void registerRecipeMachineStateRule(RecipeMachineStateRule rule) {
        if (rule != null && !RECIPE_MACHINE_STATE_RULES.contains(rule)) RECIPE_MACHINE_STATE_RULES.add(rule);
    }

    public static void registerDisplayRecipeFilter(String typeId, BiPredicate<ItemStack, ResourceLocation> filter) {
        if (typeId != null && filter != null) DISPLAY_RECIPE_FILTERS.put(typeId, filter);
    }

    public static void registerDynamicTypeMatcher(String typeId, Predicate<BindingStorage.BindingEntry> matcher) {
        if (typeId != null && matcher != null) DYNAMIC_TYPE_MATCHERS.put(typeId, matcher);
    }

    public static void registerExternalProcessSupportCheck(BiPredicate<String, ResourceLocation> check) {
        if (check != null) externalProcessSupportCheck = check;
    }

    // ── Inventory iteration helpers ──────────────────────────────

    /** Apply action to every stack-group: main, offhand, armor, and Curios. */
    static void forEachInventoryGroup(ServerPlayer player, Consumer<List<ItemStack>> action) {
        var inv = player.getInventory();
        action.accept(inv.items);
        action.accept(inv.offhand);
        action.accept(inv.armor);
        List<ItemStack> curios = CuriosAccess.stacks(player);
        if (!curios.isEmpty()) action.accept(curios);
    }

    /** 逐个遍历玩家携带的非空物品（主背包/副手/盔甲/Curios），零列表包装分配。 */
    static void forEachCarriedStack(ServerPlayer player, Consumer<ItemStack> action) {
        var inv = player.getInventory();
        for (ItemStack s : inv.items) if (!s.isEmpty()) action.accept(s);
        for (ItemStack s : inv.offhand) if (!s.isEmpty()) action.accept(s);
        for (ItemStack s : inv.armor) if (!s.isEmpty()) action.accept(s);
        CuriosAccess.forEachNonEmptyStack(player, action);
    }

    private static void forEachBindingEntry(ServerPlayer player, Consumer<BindingStorage.BindingEntry> action) {
        forEachCarriedStack(player, stack -> {
            for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                action.accept(entry);
            }
        });
    }

    private static <T> T findInInventory(ServerPlayer player, Function<List<ItemStack>, T> extractor) {
        var inv = player.getInventory();
        for (List<ItemStack> group : List.of(inv.items, inv.offhand, inv.armor)) {
            T result = extractor.apply(group);
            if (result != null) return result;
        }
        List<ItemStack> curios = CuriosAccess.stacks(player);
        return curios.isEmpty() ? null : extractor.apply(curios);
    }

    public static void invalidateScanCache() {
        BINDING_REVISION.incrementAndGet();
        SCAN_CACHE.clear();
    }

    public static Optional<IBindingHook> findHook(ItemStack held) {
        for (IBindingHook hook : HOOKS.values()) {
            if (hook.matches(held)) return Optional.of(hook);
        }
        return Optional.empty();
    }

    public static void bind(UUID ownerId, ResourceKey<Level> dim, BlockPos altarPos, AltarBinding binding) {
        BINDINGS.put(GlobalPos.of(dim, altarPos), ownerId, binding.type(), binding);
        BINDING_REVISION.incrementAndGet();
    }

    public static void unbind(UUID ownerId, ResourceKey<Level> dim, BlockPos altarPos, ResourceLocation type) {
        BINDINGS.remove(GlobalPos.of(dim, altarPos), ownerId, type);
        BINDING_REVISION.incrementAndGet();
    }

    public static void unbindAll(ResourceKey<Level> dim, BlockPos altarPos) {
        BINDINGS.removeAll(GlobalPos.of(dim, altarPos));
        BINDING_REVISION.incrementAndGet();
    }

    /**
     * Remove one machine binding from every connector carried by this player.
     * 实际绑定条目位于服务端索引，终端 NBT 只保留书 UUID。
     */
    public static int removePlayerBinding(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        if (player == null || dim == null || pos == null) return 0;
        int[] removed = {0};
        forEachCarriedStack(player, stack -> {
            if (BindingStorage.removeBinding(player.server, stack, dim, pos)) removed[0]++;
        });
        if (removed[0] == 0) return 0;

        MachineFavoritesSavedData.get(player.server).removeAt(player.getUUID(), dim, pos);
        ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, dim);
        for (ResourceLocation type : HOOKS.keySet()) unbind(player.getUUID(), dimKey, pos, type);
        invalidateScanCache();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSIntegrationNetwork.invalidateNetworkResolution(player.getUUID());
        }
        return removed[0];
    }

    public static Optional<AltarBinding> getBinding(ServerPlayer player, ResourceKey<Level> dim,
                                                    BlockPos altarPos, ResourceLocation type) {
        return Optional.ofNullable(BINDINGS.get(GlobalPos.of(dim, altarPos), player.getUUID(), type));
    }

    public static boolean isBound(ResourceKey<Level> dim, BlockPos altarPos) {
        return !BINDINGS.allValues(GlobalPos.of(dim, altarPos)).isEmpty();
    }

    /** Check binding with NBT fallback so bindings survive server restarts. */
    public static boolean isBound(ResourceKey<Level> dim, BlockPos altarPos, ServerPlayer player) {
        if (rebuildBindingFromNBT(player, dim, altarPos)) return true;
        return findBindingEntry(player, dim.location(), altarPos) != null;
    }

    static boolean rebuildBindingFromNBT(ServerPlayer player, ResourceKey<Level> dim, BlockPos altarPos) {
        ResourceLocation dimLoc = dim.location();
        boolean[] rebuilt = {false};
        forEachCarriedStack(player, stack -> {
            if (!BindingStorage.hasBinding(player.server, stack, dimLoc, altarPos)) return;
            for (IBindingHook hook : HOOKS.values()) {
                if (!hook.matches(stack)) continue;
                hook.createBinding(stack).ifPresent(binding -> {
                    bind(player.getUUID(), dim, altarPos, binding);
                    rebuilt[0] = true;
                });
            }
        });
        return rebuilt[0];
    }

    @Nullable
    public static BindingStorage.BindingEntry findBindingEntry(ServerPlayer player,
                                                               ResourceLocation dim,
                                                               BlockPos pos) {
        return findInInventory(player, stacks -> {
            for (ItemStack stack : stacks) {
                if (stack.isEmpty()) continue;
                for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                    if (entry.dim().equals(dim) && entry.pos().equals(pos)) return entry;
                }
            }
            return null;
        });
    }

    /**
     * Check whether a binding is still valid at the block-entity level without force-loading chunks.
     */
    public static boolean isBindingFresh(@Nullable ServerLevel level, ResourceKey<Level> dim,
                                         BlockPos pos, String blockKey) {
        if (level == null) return true;
        if (!level.dimension().equals(dim)) {
            var server = level.getServer();
            if (server == null) return true;
            level = server.getLevel(dim);
            if (level == null) return true;
        }
        if (!level.isLoaded(pos)) return true;
        BlockEntity be = level.getBlockEntity(pos);
        String currentId = (be != null ? be.getBlockState() : level.getBlockState(pos)).getBlock().getDescriptionId();
        if (blockKey != null && blockKey.contains("||")) {
            String expectedId = blockKey.substring(blockKey.indexOf("||") + 2);
            if (currentId.equals(expectedId)) return true;
            // YHK cooking pots toggle small_iron_pot <-> cooking_small_iron_pot while active.
            return currentId.replace(".cooking_", ".").equals(expectedId.replace(".cooking_", "."));
        }
        return currentId.equals(blockKey);
    }

    private static void lazyCleanupGhostBinding(MinecraftServer server, ResourceKey<Level> dim, BlockPos pos) {
        ServerLevel level = server.getLevel(dim);
        if (level == null || !level.isLoaded(pos) || !level.getBlockState(pos).isAir()) return;

        unbindAll(dim, pos);
        SCAN_CACHE.clear();
        ResourceLocation dimLoc = dim.location();
        MachineBindingService.removeEverywhere(server, dimLoc, pos);
        RsiCore.LOGGER.debug("[RSI-Bind] Lazy-cleaned ghost binding at dim={} pos={} (block is air)", dimLoc, pos);

        MachineFavoritesSavedData favorites = MachineFavoritesSavedData.get(server);
        favorites.removeEverywhereAt(dimLoc, pos);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            cleanupPlayerNBT(p, dimLoc, pos);
        }
    }

    private static List<AltarBinding> bindingsOrRebuild(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos) {
        GlobalPos key = GlobalPos.of(dim, pos);
        List<AltarBinding> bindings = BINDINGS.valuesFor(key, player.getUUID());
        if (bindings.isEmpty() && rebuildBindingFromNBT(player, dim, pos)) {
            bindings = BINDINGS.valuesFor(key, player.getUUID());
        }
        return bindings;
    }

    public static ItemStack tryExtractFromBindings(ServerPlayer player, ResourceKey<Level> dim,
                                                   BlockPos altarPos, Ingredient ingredient, int count) {
        for (AltarBinding binding : bindingsOrRebuild(player, dim, altarPos)) {
            IBindingHook hook = HOOKS.get(binding.type());
            if (hook != null) {
                ItemStack stack = hook.extractItem(player, binding, ingredient, count);
                if (!stack.isEmpty()) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    static List<AltarBinding> bindingsFor(ServerPlayer player, ResourceKey<Level> dim, BlockPos altarPos) {
        return BINDINGS.valuesFor(GlobalPos.of(dim, altarPos), player.getUUID());
    }

    // ── Multi-block machine query ───────────────────────────────

    public static boolean hasBindingForRecipe(ServerPlayer player, Recipe<?> recipe) {
        return hasBindingForRecipe(player, recipe, ModType.classifyRecipe(recipe));
    }

    public static boolean hasBindingForRecipe(ServerPlayer player, Recipe<?> recipe, @Nullable ModType expectedType) {
        ModType type = expectedType;
        if (type == null || type == ModType.GENERIC) {
            return !(recipe instanceof SmithingTransformRecipe) && !(recipe instanceof SmithingTrimRecipe);
        }
        for (var override : RECIPE_TYPE_OVERRIDES) {
            ModType resolved = override.apply(recipe);
            if (resolved != null) {
                type = resolved;
                break;
            }
        }

        if (type == ModType.EXTERNAL_INTEGRATION
                || DISPLAY_RECIPE_FILTERS.containsKey(type.id())
                || requiresLiveMachineState(recipe)) {
            return !getBoundMachinesForRecipe(player, type, recipe.getId()).isEmpty();
        }

        String subType = recipeMachineSubType(recipe, type);
        TickCache cache = getTickCache(player);
        if (!cache.modTypeIds().contains(type.id())) return false;
        Set<String> keys = cache.blockKeysByType().get(type.id());
        if (keys == null) return false;
        for (String bk : keys) {
            if (!isExecutableBinding(type, bk)) continue;
            if (subType != null && (bk == null || !bk.toLowerCase(Locale.ROOT).contains(subType))) continue;
            if (isRecipeBindingCompatible(recipe, type, bk)) return true;
        }
        return false;
    }

    private static boolean requiresLiveMachineState(Recipe<?> recipe) {
        for (RecipeMachineStateRule rule : RECIPE_MACHINE_STATE_RULES) {
            if (rule.requiresLiveState(recipe)) return true;
        }
        return false;
    }

    public static boolean isRecipeBindingCompatible(Recipe<?> recipe, ModType type, @Nullable String blockKey) {
        return compatibilityCheck.isCompatible(recipe, type, blockKey);
    }

    public static boolean isRecipeBindingCompatible(Recipe<?> recipe, ModType type, @Nullable String blockKey,
                                                    @Nullable Level level, BlockPos pos) {
        return isRecipeBindingCompatible(recipe, type, blockKey) && matchesRecipeMachineState(recipe, level, pos);
    }

    private static boolean matchesRecipeMachineState(Recipe<?> recipe, @Nullable Level level, BlockPos pos) {
        for (RecipeMachineStateRule rule : RECIPE_MACHINE_STATE_RULES) {
            if (rule.requiresLiveState(recipe) && level != null && level.hasChunkAt(pos)
                    && !rule.accepts(level.getBlockEntity(pos), recipe)) {
                return false;
            }
        }
        return true;
    }

    private static TickCache getTickCache(ServerPlayer player) {
        long tick = player.level().getGameTime();
        long rev = BINDING_REVISION.get();
        int invChanges = player.getInventory().getTimesChanged();
        UUID pid = player.getUUID();
        TickCache cache = SCAN_CACHE.get(pid);
        if (cache != null && cache.bindingRevision() == rev
                && cache.inventoryChanges() == invChanges
                && tick >= cache.tick()
                && tick - cache.tick() < SCAN_CACHE_TTL_TICKS) {
            return cache;
        }

        Set<String> modTypeIds = new HashSet<>();
        Map<String, Set<String>> blockKeysByType = new HashMap<>();
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        forEachBindingEntry(player, entry -> collectBoundEntry(entry, player, blocked, modTypeIds, blockKeysByType));

        cache = new TickCache(tick, rev, invChanges, modTypeIds, blockKeysByType);
        SCAN_CACHE.put(pid, cache);
        return cache;
    }

    public static boolean hasAnyBindingForType(ServerPlayer player, ModType type) {
        if (type == ModType.GENERIC) return true;
        return getTickCache(player).modTypeIds().contains(type.id());
    }

    private static void collectBoundEntry(BindingStorage.BindingEntry entry, ServerPlayer player,
                                          Set<MachineFavoriteKey> blocked,
                                          Set<String> modTypeIds,
                                          Map<String, Set<String>> blockKeysByType) {
        if (isAutomationBlocked(blocked, entry)) return;
        ModType entryType = ModType.fromBlockKey(entry.blockKey());
        if (entryType == null || !isExecutableBinding(entryType, entry.blockKey())) return;
        ResourceKey<Level> altarDim = ResourceKey.create(Registries.DIMENSION, entry.dim());
        ServerLevel entryLevel = player.server.getLevel(altarDim);
        if (!isBindingFresh(entryLevel, altarDim, entry.pos(), entry.blockKey())) {
            lazyCleanupGhostBinding(player.server, altarDim, entry.pos());
            return;
        }
        if (!isCraftModeUsable(entryLevel, entry.pos(), entry.blockKey())) return;
        if (hasUsableStorageBinding(player, altarDim, entry.pos())) {
            addCompatibleTypeIds(entryType, entry.blockKey(), modTypeIds, blockKeysByType);
            for (var matcherEntry : DYNAMIC_TYPE_MATCHERS.entrySet()) {
                if (matcherEntry.getValue().test(entry)) {
                    addTypeId(matcherEntry.getKey(), entry.blockKey(), modTypeIds, blockKeysByType);
                }
            }
        }
    }

    private static void addCompatibleTypeIds(ModType entryType, String blockKey,
                                             Set<String> modTypeIds,
                                             Map<String, Set<String>> blockKeysByType) {
        addTypeId(entryType.id(), blockKey, modTypeIds, blockKeysByType);
        String alias = COMPATIBLE_TYPE_ALIASES.get(entryType.id());
        if (alias != null) addTypeId(alias, blockKey, modTypeIds, blockKeysByType);
    }

    private static void addTypeId(String typeId, String blockKey,
                                  Set<String> modTypeIds, Map<String, Set<String>> blockKeysByType) {
        modTypeIds.add(typeId);
        blockKeysByType.computeIfAbsent(typeId, key -> new HashSet<>()).add(blockKey);
    }

    public static boolean isCompatibleMachineType(ModType requested, ModType bound) {
        return requested != null && bound != null && MachineTypeCompatibility.isCompatible(requested.id(), bound.id());
    }

    /** Resolve the delegate type for a binding accepted by a recipe type. */
    public static ModType executionTypeForBinding(ModType requested, ModType bound) {
        return isCompatibleMachineType(requested, bound) ? bound : requested;
    }

    // ── Event handlers ──────────────────────────────────────────

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        MachineBindingSavedData.get(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        BINDINGS.clear();
        SCAN_CACHE.clear();
        MachineBindingService.clearAllState();
        MachineBindingSavedData.release(event.getServer());
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSIntegrationNetwork.clearNetworkResolutionCache();
        }
    }

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!RSIntegrationConfig.ENABLE_BINDING.get()) return;
        if (!(event.getLevel() instanceof Level level)) return;
        ResourceKey<Level> dim = level.dimension();
        ResourceLocation dimLoc = dim.location();
        BlockPos pos = event.getPos();
        var state = level.getBlockState(pos);
        BlockPos rootPos = rootPosResolver.resolve(
                level, pos, state.getBlock(), state.getBlock().getClass().getName());
        List<BlockPos> positions = rootPos.equals(pos) ? List.of(pos) : List.of(pos, rootPos);
        boolean cachedBinding = positions.stream().anyMatch(p -> isBound(dim, p));

        MinecraftServer server = level.getServer();
        int indexedEntries = 0;
        int removedEntries = 0;
        if (server != null) {
            for (BlockPos target : positions) {
                indexedEntries += MachineBindingService.removeEverywhere(server, dimLoc, target);
            }
            boolean hadBinding = cachedBinding || indexedEntries > 0;
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            for (ServerPlayer p : players) {
                if (hadBinding || MachineBindingService.mayCarryLegacyBindings(p)) {
                    for (BlockPos target : positions) removedEntries += cleanupPlayerNBT(p, dimLoc, target);
                }
            }
            if (hadBinding || removedEntries > 0) {
                MachineFavoritesSavedData favorites = MachineFavoritesSavedData.get(server);
                for (BlockPos target : positions) favorites.removeEverywhereAt(dimLoc, target);
            }
        }
        if (!cachedBinding && indexedEntries == 0 && removedEntries == 0) return;

        for (BlockPos target : positions) unbindAll(dim, target);
        SCAN_CACHE.clear();
        RsiCore.LOGGER.debug(
                "[RSI-Bind] Auto-cleaned binding at dim={} brokenPos={} rootPos={} indexed={} legacyEntries={} (block broken)",
                dimLoc, pos, rootPos, indexedEntries, removedEntries);

        if (server != null) {
            boolean rsLoaded = ModList.get().isLoaded(ModIds.REFINED_STORAGE);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (rsLoaded) RSIntegrationNetwork.invalidateNetworkResolution(p.getUUID());
                MachineBindingSyncBridge.send(p);
            }
        }
    }

    private static int cleanupPlayerNBT(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        int[] removed = {0};
        forEachCarriedStack(player, stack -> {
            if (BindingStorage.removeBinding(player.server, stack, dim, pos)) {
                RsiCore.LOGGER.debug("[RSI-Bind] Removed stale NBT binding: dim={} pos={}", dim, pos);
                removed[0]++;
            }
        });
        return removed[0];
    }

    public static List<BoundMachine> getBoundMachinesForType(ServerPlayer player, ModType type) {
        return getBoundMachinesForType(player, type, null);
    }

    public static List<BoundMachine> getBoundMachinesForType(ServerPlayer player, ModType type,
                                                             @Nullable String subTypeHint) {
        return getBoundMachinesForType(player, type, subTypeHint, null, null, blockedMachines(player));
    }

    /** Enumerate machines that can execute this exact recipe. */
    public static List<BoundMachine> getBoundMachinesForRecipe(ServerPlayer player, ModType type,
                                                               ResourceLocation recipeId) {
        Recipe<?> recipe = player.serverLevel().getRecipeManager().byKey(recipeId).orElse(null);
        String subType = type == ModType.EXTERNAL_INTEGRATION ? null
                : recipe != null ? recipeMachineSubType(recipe, type) : recipeSubTypeHint(recipeId);
        return getBoundMachinesForType(player, type, subType, recipeId, recipe, blockedMachines(player));
    }

    private static List<BoundMachine> getBoundMachinesForType(ServerPlayer player, ModType type,
                                                              @Nullable String subTypeHint,
                                                              @Nullable ResourceLocation recipeId,
                                                              @Nullable Recipe<?> recipe,
                                                              Set<MachineFavoriteKey> blocked) {
        List<BoundMachine> result = new ArrayList<>();
        collectBindingsForType(type, subTypeHint, recipeId, recipe, player, blocked, result);
        if ("aether".equals(type.id()) && result.isEmpty()) {
            for (String subId : AETHER_SUB_IDS) {
                ModType subType = ModType.byId(subId);
                if (subType != ModType.GENERIC) {
                    collectBindingsForType(subType, subTypeHint, recipeId, recipe, player, blocked, result);
                }
            }
        }
        if (result.isEmpty() && recipe != null) {
            collectRootTypeFallback(player, type, recipeId, recipe, blocked, result);
        }
        orderByPriority(player, result);
        return result;
    }

    public static void orderByPriority(ServerPlayer player, List<BoundMachine> machines) {
        if (machines.size() > 1) orderByPriority(machines, machinePriorities(player));
    }

    public static Map<MachineFavoriteKey, Integer> machinePriorities(ServerPlayer player) {
        if (player == null || player.server == null || player.server.overworld() == null) return Map.of();
        return MachineFavoritesSavedData.get(player.server).priorities(player.getUUID());
    }

    /** 同类机器只交换本组位置，同优先级保持调用方既有的本维/种类/坐标顺序。 */
    static void orderByPriority(List<BoundMachine> machines, Map<MachineFavoriteKey, Integer> priorities) {
        if (machines.size() < 2 || priorities.isEmpty()) return;
        Map<String, List<Integer>> groups = new HashMap<>();
        for (int i = 0; i < machines.size(); i++) {
            String key = machines.get(i).blockKey();
            if (key != null && !key.isBlank()) groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
        }
        for (var indices : groups.values()) {
            if (indices.size() < 2) continue;
            var sorted = indices.stream().map(machines::get).sorted(Comparator
                    .comparingInt((BoundMachine machine) -> priorities.getOrDefault(
                            new MachineFavoriteKey(machine.dim(), machine.pos(), machine.blockKey()), 0))
                    .reversed()).toList();
            for (int i = 0; i < indices.size(); i++) machines.set(indices.get(i), sorted.get(i));
        }
    }

    private static void collectRootTypeFallback(ServerPlayer player, ModType type,
                                                @Nullable ResourceLocation recipeId, Recipe<?> recipe,
                                                Set<MachineFavoriteKey> blocked, List<BoundMachine> out) {
        if (type == null || type == ModType.GENERIC || type == ModType.EXTERNAL_INTEGRATION) return;
        Set<String> tried = new HashSet<>();
        tried.add(type.id());
        String classHint = ModType.filterForRecipeClass(recipe.getClass().getName());
        if (classHint != null && tried.add(classHint)) {
            ModType mapped = ModType.byId(classHint);
            if (mapped != ModType.GENERIC) {
                collectBindingsForType(mapped, recipeMachineSubType(recipe, mapped), recipeId, recipe, player, blocked, out);
            }
        }
        if (!out.isEmpty()) return;
        String prefix = type.id() + "_";
        for (ModType candidate : ModType.values()) {
            if (candidate == ModType.GENERIC || !tried.add(candidate.id()) || !candidate.id().startsWith(prefix)) continue;
            collectBindingsForType(candidate, recipeMachineSubType(recipe, candidate), recipeId, recipe, player, blocked, out);
            if (!out.isEmpty()) return;
        }
    }

    private static boolean isCompatibleOrPmmo(ModType type, ModType entryType, BindingStorage.BindingEntry entry) {
        return isCompatibleMachineType(type, entryType) || matchesDynamicType(type, entry);
    }

    private static void collectBindingsForType(ModType type, @Nullable String subTypeHint,
                                               @Nullable ResourceLocation recipeId, @Nullable Recipe<?> recipe,
                                               ServerPlayer player, Set<MachineFavoriteKey> blocked,
                                               List<BoundMachine> out) {
        String normalized = bindingSubTypeFilter(subTypeHint, type, recipe != null);
        ResourceLocation externalProcessId = type == ModType.EXTERNAL_INTEGRATION && recipe != null
                ? externalProcessIdResolver.resolve(recipe, player.serverLevel().registryAccess())
                : null;
        var displayFilter = recipeId != null ? DISPLAY_RECIPE_FILTERS.get(type.id()) : null;

        forEachBindingEntry(player, entry -> {
            if (isAutomationBlocked(blocked, entry)) return;
            ModType entryType = ModType.fromBlockKey(entry.blockKey());
            if (!isExternalRecipeBinding(type, recipe, entry, externalProcessId)
                    && !isCompatibleOrPmmo(type, entryType, entry)) {
                return;
            }
            if (!isExecutableBinding(type, entry.blockKey())) return;
            if (displayFilter != null && !displayFilter.test(entry.displayStack(), recipeId)) return;
            if (recipe != null && !isRecipeBindingCompatible(recipe, type, entry.blockKey())) return;
            if (normalized != null && entry.blockKey() != null
                    && !entry.blockKey().toLowerCase(Locale.ROOT).contains(normalized)) {
                return;
            }
            ResourceKey<Level> altarDim = ResourceKey.create(Registries.DIMENSION, entry.dim());
            ServerLevel entryLevel = player.server.getLevel(altarDim);
            if (!isBindingFresh(entryLevel, altarDim, entry.pos(), entry.blockKey())) {
                lazyCleanupGhostBinding(player.server, altarDim, entry.pos());
                return;
            }
            if (!isCraftModeUsable(entryLevel, entry.pos(), entry.blockKey())) return;
            if (recipe != null && !matchesRecipeMachineState(recipe, entryLevel, entry.pos())) return;
            if (!hasUsableStorageBinding(player, altarDim, entry.pos())) return;
            out.add(new BoundMachine(entry.dim(), entry.pos(), executionTypeForBinding(type, entryType), entry.blockKey()));
        });
    }

    /** 诊断：说明某个配方 + 机器类型为什么找不到可用绑定机器。 */
    public static String diagnoseMachines(ServerPlayer player, ModType type,
                                          @Nullable ResourceLocation recipeId, @Nullable Recipe<?> recipe) {
        if (player == null || type == null || player.server == null) return "unavailable";
        // 0 总数 1 黑名单 2 类型不兼容 3 不可自动化 4 配方不兼容 5 失效 6 无存储端点 7 子类型 8 模式不可用
        int[] counts = new int[9];
        List<String> matched = new ArrayList<>();
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        String normalized = recipe != null ? recipeMachineSubType(recipe, type) : null;
        String familyPrefix = type.id() + "||";

        forEachBindingEntry(player, entry -> {
            ModType entryType = ModType.fromBlockKey(entry.blockKey());
            if (!type.equals(entryType)
                    && !matchesDynamicType(type, entry)
                    && (entry.blockKey() == null || !entry.blockKey().startsWith(familyPrefix))) return;
            counts[0]++;
            if (isAutomationBlocked(blocked, entry)) { counts[1]++; return; }
            if (!isCompatibleOrPmmo(type, entryType, entry)) { counts[2]++; return; }
            if (!isExecutableBinding(type, entry.blockKey())) { counts[3]++; return; }
            if (recipe != null && !isRecipeBindingCompatible(recipe, type, entry.blockKey())) { counts[4]++; return; }
            if (normalized != null && entry.blockKey() != null
                    && !entry.blockKey().toLowerCase(Locale.ROOT).contains(normalized)) { counts[7]++; return; }
            ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, entry.dim());
            ServerLevel level = player.server.getLevel(dim);
            if (!isBindingFresh(level, dim, entry.pos(), entry.blockKey())) { counts[5]++; return; }
            if (!isCraftModeUsable(level, entry.pos(), entry.blockKey())
                    || (recipe != null && !matchesRecipeMachineState(recipe, level, entry.pos()))) { counts[8]++; return; }
            if (!hasUsableStorageBinding(player, dim, entry.pos())) { counts[6]++; return; }
            if (matched.size() < 4) matched.add(entry.dim() + "@" + entry.pos());
        });
        return "matched=" + matched + " total=" + counts[0] + " blocked=" + counts[1]
                + " incompatible=" + counts[2] + " notExecutable=" + counts[3]
                + " recipeIncompatible=" + counts[4] + " stale=" + counts[5]
                + " noStorage=" + counts[6] + " subtype=" + counts[7]
                + " generatorMode=" + counts[8];
    }

    static boolean isExternalRecipeBinding(ModType type, @Nullable Recipe<?> recipe,
                                           BindingStorage.BindingEntry entry, @Nullable ResourceLocation processId) {
        return type == ModType.EXTERNAL_INTEGRATION && recipe != null && entry != null
                && externalProcessSupportCheck.test(entry.blockRegKey(), processId);
    }

    static boolean isAutomationBlocked(Set<MachineFavoriteKey> blocked, BindingStorage.BindingEntry entry) {
        return blocked != null && entry != null
                && blocked.contains(new MachineFavoriteKey(entry.dim(), entry.pos(), entry.blockKey()));
    }

    private static Set<MachineFavoriteKey> blockedMachines(ServerPlayer player) {
        if (player == null || player.server == null || player.server.overworld() == null) return Set.of();
        return Set.copyOf(MachineFavoritesSavedData.get(player.server).getBlocked(player.getUUID()));
    }

    static String bindingSubTypeFilter(String hint, ModType type, boolean recipeSubtypeAlreadyResolved) {
        return recipeSubtypeAlreadyResolved ? hint : normalizeSubType(hint, type);
    }

    private static boolean hasUsableStorageBinding(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos) {
        for (AltarBinding binding : bindingsOrRebuild(player, dim, pos)) {
            if (AltarBinding.RS_NETWORK.equals(binding.type())) {
                if (ModList.get().isLoaded(ModIds.REFINED_STORAGE) && rsBindingCheck.isAvailable(player, binding)) {
                    return true;
                }
            } else if (AltarBinding.BD_NETWORK.equals(binding.type())) {
                CompoundTag data = binding.data();
                if (!data.contains("networkId", Tag.TAG_INT)) continue;
                int networkId = data.getInt("networkId");
                if (networkId < 0) continue;
                try {
                    StorageReference reference = new StorageReference(
                            new StorageBackendId("beyonddimensions"), Integer.toString(networkId));
                    if (storageAvailabilityCheck.isAvailable(reference, player)) return true;
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
        }
        return false;
    }

    private static boolean matchesDynamicType(@Nullable ModType type, BindingStorage.BindingEntry entry) {
        if (type == null || entry == null) return false;
        var matcher = DYNAMIC_TYPE_MATCHERS.get(type.id());
        return matcher != null && matcher.test(entry);
    }

    static boolean isExecutableBinding(ModType type, String blockKey) {
        if (type == null || blockKey == null) return false;
        if (!"goety".equals(type.id())) return true;
        String key = blockKey.toLowerCase(Locale.ROOT);
        return !key.startsWith("goety_component")
                && !key.contains("cursed_cage")
                && !key.contains("soul_candlestick");
    }

    /** 机器当前工作模式是否仍能执行该族配方（如更多熔炉发电机增幅模式排除）。 */
    static boolean isCraftModeUsable(@Nullable ServerLevel level, BlockPos pos, @Nullable String blockKey) {
        if (level == null || pos == null || blockKey == null
                || !blockKey.startsWith(IRON_FURNACE_KEY_PREFIX)
                || !level.isLoaded(pos)) {
            return true;
        }
        return !FurnaceMachineAccess.isGeneratorMode(level.getBlockEntity(pos));
    }

    @Nullable
    public static String recipeSubTypeHint(@Nullable ResourceLocation recipeId) {
        if (recipeId == null || "crafttweaker".equals(recipeId.getNamespace())) return null;
        String path = recipeId.getPath();
        int slash = path.indexOf('/');
        if (slash <= 0) return null;
        String hint = path.substring(0, slash).toLowerCase(Locale.ROOT);
        return "kjs".equals(hint) ? null : hint;
    }

    @Nullable
    static String recipeMachineSubType(Recipe<?> recipe, ModType type) {
        if (recipe == null) return null;
        if (type != null) {
            String typeId = type.id();
            if (isSharedCookingPotLeaf(type) || LETS_DO_COOKING_POT_IDS.contains(typeId)) return null;
            if (YHK_COOKING_POT_IDS.contains(typeId)) {
                ModType classified = ModType.classifyRecipe(recipe);
                return (classified == null || classified == ModType.GENERIC || classified.id().equals(typeId))
                        ? null : classified.id();
            }
        }
        String classHint = ModType.filterForRecipeClass(recipe.getClass().getName());
        if (classHint != null && (type == null || !classHint.equals(type.id()))) return classHint;
        return normalizeSubType(recipeSubTypeHint(recipe.getId()), type);
    }

    static boolean isSharedCookingPotLeaf(@Nullable ModType type) {
        return type != null && SHARED_COOKING_POT_LEAVES.contains(type.id());
    }

    /** Map recipe-ID sub-type names to canonical machine-prefix names. */
    static String normalizeSubType(String hint, ModType type) {
        if (hint == null || "kjs".equals(hint)) return null;
        if (type == null) return hint;
        String id = type.id();
        if (id.startsWith("vanilla_") || id.startsWith("botania_")
                || id.startsWith(ModIds.AETHER + "_") || id.startsWith("create_")
                || FLAT_SUBTYPE_IDS.contains(id)) {
            return null;
        }
        return switch (id) {
            case ModIds.WIZARDS_REBORN -> switch (hint) {
                case "crystal_infusion" -> "crystal_ritual";
                case "crystal_ritual" -> "arcane_iterator";
                case "focus" -> null;
                default -> hint;
            };
            case ModIds.MALUM -> "spirit_infusion".equals(hint) ? "spirit_altar" : hint;
            case ModIds.ID_AETHERWORKS_ANVIL -> "aetherium_anvil".equals(hint) ? "forge_anvil" : hint;
            case ModIds.EIDOLON -> switch (hint) {
                case "ritual", "rituals" -> "brazier";
                case "crucible" -> "crucible";
                default -> null;
            };
            default -> hint;
        };
    }
}
