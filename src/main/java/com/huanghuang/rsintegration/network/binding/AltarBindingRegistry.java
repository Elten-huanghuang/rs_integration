package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.network.binding.model.MachineTypeCompatibility;
import com.huanghuang.rsintegration.machine.FurnaceMachineAccess;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.util.CuriosAccess;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry that maps world positions to altar bindings (mod machine type
 * and RS network info). Bindings survive server restarts through the
 * server-authoritative index; terminal items only carry a binding-book UUID.
 *
 * <p><b>Limitation (Ship-of-Theseus):</b> If a bound machine is destroyed
 * and replaced with the same block type at the same coordinates, the
 * binding remains valid. This is mitigated by:
 * <ul>
 *   <li>{@code validateAndInit()} re-verifies BE state fresh each craft</li>
 *   <li>Remote block-entity capability checks are fresh each access</li>
 *   <li>Machine-missing detection in execution paths triggers lazy cleanup</li>
 * </ul>
 */
public final class AltarBindingRegistry {

    private static final OwnerScopedBindingIndex<GlobalPos, ResourceLocation, AltarBinding> BINDINGS =
            new OwnerScopedBindingIndex<>();
    private static final Map<ResourceLocation, IBindingHook> HOOKS = new ConcurrentHashMap<>();

    @FunctionalInterface
    public interface BindingCompatibilityCheck {
        boolean isCompatible(Recipe<?> recipe, ModType type, @Nullable String blockKey);
    }

    @FunctionalInterface
    public interface ExternalProcessIdResolver {
        @Nullable ResourceLocation resolve(Recipe<?> recipe, net.minecraft.core.RegistryAccess access);
    }

    @FunctionalInterface
    public interface StorageAvailabilityCheck {
        boolean isAvailable(StorageReference reference, ServerPlayer player);
    }

    private static final List<java.util.function.Function<Recipe<?>, ModType>> RECIPE_TYPE_OVERRIDES =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile BindingCompatibilityCheck compatibilityCheck = (recipe, type, blockKey) -> true;
    private static volatile ExternalProcessIdResolver externalProcessIdResolver = (recipe, access) -> null;
    private static volatile StorageAvailabilityCheck storageAvailabilityCheck = (reference, player) -> false;

    public static void registerRecipeTypeOverride(java.util.function.Function<Recipe<?>, ModType> resolver) {
        if (resolver != null && !RECIPE_TYPE_OVERRIDES.contains(resolver)) RECIPE_TYPE_OVERRIDES.add(resolver);
    }

    public static void registerCompatibilityCheck(BindingCompatibilityCheck check) {
        if (check != null) compatibilityCheck = check;
    }

    public static void registerExternalProcessIdResolver(ExternalProcessIdResolver resolver) {
        if (resolver != null) externalProcessIdResolver = resolver;
    }

    @FunctionalInterface
    public interface RootPosResolver {
        BlockPos resolve(Level level, BlockPos pos, net.minecraft.world.level.block.Block block, String blockClassName);
    }

    @FunctionalInterface
    public interface RsBindingCheck {
        boolean isAvailable(ServerPlayer player, AltarBinding binding);
    }

    private static volatile RootPosResolver rootPosResolver = (level, pos, block, name) -> pos;
    private static volatile RsBindingCheck rsBindingCheck = (player, binding) -> false;

    static {
        MachineBindingService.registerStorageDelegate();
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

    // Per-player cached binding summary for hasAnyBindingForType. Reuses the
    // cached scan across ticks while neither the player's inventory revision nor
    // the global binding revision changed (bounded by a 20-tick freshness window).
    private static final long SCAN_CACHE_TTL_TICKS = 20L;
    private static final java.util.concurrent.atomic.AtomicLong BINDING_REVISION =
            new java.util.concurrent.atomic.AtomicLong();
    private static final Map<UUID, TickCache> SCAN_CACHE = new ConcurrentHashMap<>();

    /** 更多熔炉三族（熔炉/高炉/烟熏炉）绑定键的公共前缀。 */
    private static final String IRON_FURNACE_KEY_PREFIX = "ironfurnaces_";

    private static class TickCache {
        final long tick;
        final long bindingRevision;
        final int inventoryChanges;
        final Set<String> modTypeIds;
        final Map<String, Set<String>> blockKeysByType;
        TickCache(long tick, long bindingRevision, int inventoryChanges,
                  Set<String> modTypeIds, Map<String, Set<String>> blockKeysByType) {
            this.tick = tick;
            this.bindingRevision = bindingRevision;
            this.inventoryChanges = inventoryChanges;
            this.modTypeIds = modTypeIds;
            this.blockKeysByType = blockKeysByType;
        }
    }

    // ── inventory iteration helpers ──────────────────────────────

    /** Apply action to every stack-group: main, offhand, armor, and one
     *  call per Curios slot.  Eliminates the 4-tier iteration pattern
     *  that was duplicated across 7 methods (~150 lines). */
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

    /** Search inventory stack-groups with early return.  Returns the first
     *  non-null value produced by extractor, or null if no group matched. */
    private static <T> T findInInventory(ServerPlayer player, Function<List<ItemStack>, T> extractor) {
        var inv = player.getInventory();
        T result = extractor.apply(inv.items);
        if (result != null) return result;
        result = extractor.apply(inv.offhand);
        if (result != null) return result;
        result = extractor.apply(inv.armor);
        if (result != null) return result;
        List<ItemStack> curios = CuriosAccess.stacks(player);
        return curios.isEmpty() ? null : extractor.apply(curios);
    }

    public static void invalidateScanCache() {
        BINDING_REVISION.incrementAndGet();
        SCAN_CACHE.clear();
    }

    private AltarBindingRegistry() {}

    public static void registerHook(ResourceLocation type, IBindingHook hook) {
        HOOKS.put(type, hook);
    }

    public static Optional<IBindingHook> findHook(ItemStack held) {
        for (IBindingHook hook : HOOKS.values()) {
            if (hook.matches(held)) return Optional.of(hook);
        }
        return Optional.empty();
    }

    @Nullable
    public static IBindingHook getHook(ResourceLocation type) {
        return HOOKS.get(type);
    }

    public static void bind(UUID ownerId, ResourceKey<Level> dim, BlockPos altarPos,
                            AltarBinding binding) {
        GlobalPos key = GlobalPos.of(dim, altarPos);
        BINDINGS.put(key, ownerId, binding.type(), binding);
        BINDING_REVISION.incrementAndGet();
    }

    public static void unbind(UUID ownerId, ResourceKey<Level> dim, BlockPos altarPos,
                              ResourceLocation type) {
        GlobalPos key = GlobalPos.of(dim, altarPos);
        BINDINGS.remove(key, ownerId, type);
        BINDING_REVISION.incrementAndGet();
    }

    public static void unbindAll(ResourceKey<Level> dim, BlockPos altarPos) {
        BINDINGS.removeAll(GlobalPos.of(dim, altarPos));
        BINDING_REVISION.incrementAndGet();
    }

    /**
     * Remove one machine binding from every connector carried by this player.
     * 实际绑定条目位于服务端索引，终端 NBT 只保留书 UUID。
     *
     * @return number of connector stacks that contained the binding
     */
    public static int removePlayerBinding(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        if (player == null || dim == null || pos == null) return 0;

        int[] removed = {0};
        forEachInventoryGroup(player, stacks -> {
            for (ItemStack stack : stacks) {
                if (!stack.isEmpty() && BindingStorage.removeBinding(player.server, stack, dim, pos)) {
                    removed[0]++;
                }
            }
        });
        if (removed[0] == 0) return 0;

        MachineFavoritesSavedData.get(player.server).removeAt(player.getUUID(), dim, pos);

        ResourceKey<Level> dimKey = ResourceKey.create(
                Registries.DIMENSION, dim);
        for (ResourceLocation type : HOOKS.keySet()) {
            unbind(player.getUUID(), dimKey, pos, type);
        }
        invalidateScanCache();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSIntegrationNetwork
                    .invalidateNetworkResolution(player.getUUID());
        }
        return removed[0];
    }

    public static Optional<AltarBinding> getBinding(ServerPlayer player, ResourceKey<Level> dim,
                                                    BlockPos altarPos, ResourceLocation type) {
        return Optional.ofNullable(BINDINGS.get(
                GlobalPos.of(dim, altarPos), player.getUUID(), type));
    }

    public static boolean isBound(ResourceKey<Level> dim, BlockPos altarPos) {
        return !BINDINGS.allValues(GlobalPos.of(dim, altarPos)).isEmpty();
    }

    /**
     * Check binding with NBT fallback. The in-memory {@link #BINDINGS} map
     * is lost on server restart; this variant scans the player's inventory
     * items' NBT and rebuilds the in-memory entry if found.
     */
    public static boolean isBound(ResourceKey<Level> dim, BlockPos altarPos, ServerPlayer player) {
        // Never trust the process-wide cache alone: it may contain a binding
        // reconstructed for a different player's NetworkItem.  Ownership is
        // established by the requester's own terminal binding-book UUID.
        if (rebuildBindingFromNBT(player, dim, altarPos)) return true;
        return findBindingEntry(player, dim.location(), altarPos) != null;
    }

    /** Scan player inventory for a NetworkItem with a binding entry matching
     *  the given dim+pos, and if found, re-create the in-memory AltarBinding. */
    static boolean rebuildBindingFromNBT(ServerPlayer player,
                                         ResourceKey<Level> dim,
                                         BlockPos altarPos) {
        ResourceLocation dimLoc = dim.location();
        boolean[] rebuilt = {false};
        forEachInventoryGroup(player, stacks -> {
            for (ItemStack stack : stacks) {
                if (stack.isEmpty() || !BindingStorage.hasBinding(player.server, stack, dimLoc, altarPos)) continue;
                for (IBindingHook hook : HOOKS.values()) {
                    if (!hook.matches(stack)) continue;
                    hook.createBinding(stack).ifPresent(binding -> {
                        bind(player.getUUID(), dim, altarPos, binding);
                        rebuilt[0] = true;
                    });
                }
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

    public static boolean isBound(ResourceKey<Level> dim, BlockPos altarPos, ResourceLocation type) {
        return BINDINGS.allValues(GlobalPos.of(dim, altarPos)).stream()
                .anyMatch(binding -> binding.type().equals(type));
    }

    /**
     * Check whether a binding is still valid at the block-entity level.
     * Requires a {@link ServerLevel} to inspect the block at the bound
     * position. When {@code level} is null the check is skipped and this
     * returns true (conservative — can't verify without access to the
     * dimension).
     *
     * <p>This verifies that the chunk is loaded, the BE still exists,
     * and the block's description ID matches the one recorded at binding
     * time.  Migrated (destroyed-and-replaced) blocks with the same type
     * are accepted — that is an inherent limitation of matching by
     * description ID without persistent BE UUIDs.</p>
     */
    public static boolean isBindingFresh(@Nullable ServerLevel level,
                                         ResourceKey<Level> dim, BlockPos pos,
                                         String blockKey) {
        if (level == null) return true;
        if (!level.dimension().equals(dim)) {
            var server = level.getServer();
            if (server == null) return true;
            level = server.getLevel(dim);
            if (level == null) return true;
        }
        // Never force-load a chunk during a freshness probe — if the chunk
        // is asleep no-one can have broken the machine, so remain optimistic.
        if (!level.isLoaded(pos)) return true;
        BlockEntity be = level.getBlockEntity(pos);
        String currentId;
        if (be != null) {
            currentId = be.getBlockState().getBlock().getDescriptionId();
        } else {
            // Some bound blocks (e.g. Confluence WorkshopBlock) have no
            // BlockEntity.  Verify via block state directly — this also
            // covers removed blocks (air → "block.minecraft.air" won't match).
            currentId = level.getBlockState(pos).getBlock().getDescriptionId();
        }
        if (blockKey != null && blockKey.contains("||")) {
            String expectedId = blockKey.substring(blockKey.indexOf("||") + 2);
            if (currentId.equals(expectedId)) return true;
            // Some blocks (e.g. YHK cooking pots) change their descriptionId
            // during operation: small_iron_pot → cooking_small_iron_pot.
            // Strip "cooking_" from both sides so the binding stays fresh.
            String normCurrent = currentId.contains(".cooking_")
                    ? currentId.replace(".cooking_", ".") : currentId;
            String normExpected = expectedId.contains(".cooking_")
                    ? expectedId.replace(".cooking_", ".") : expectedId;
            return normCurrent.equals(normExpected);
        }
        return currentId.equals(blockKey);
    }

    /**
     * When a binding is detected as stale (machine no longer exists), purge
     * the in-memory registration and remove NBT entries from all online
     * players.  Only fires when the block at the position is definitively
     * AIR — blocks replaced by other mod content are left alone (the player
     * may have temporarily swapped the machine and will restore it later).
     */
    private static void lazyCleanupGhostBinding(MinecraftServer server,
                                                 ResourceKey<Level> dim, BlockPos pos) {
        ServerLevel level = server.getLevel(dim);
        if (level == null || !level.isLoaded(pos)) return;
        if (!level.getBlockState(pos).isAir()) return;

        unbindAll(dim, pos);
        SCAN_CACHE.clear();
        MachineBindingService.removeEverywhere(server, dim.location(), pos);
        RsiCore.LOGGER.debug("[RSI-Bind] Lazy-cleaned ghost binding at dim={} pos={} (block is air)",
                dim.location(), pos);

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            cleanupPlayerNBT(p, dim.location(), pos);
            MachineFavoritesSavedData.get(server).removeAt(p.getUUID(), dim.location(), pos);
        }
    }

    public static ItemStack tryExtractFromBindings(ServerPlayer player, ResourceKey<Level> dim,
                                                    BlockPos altarPos, Ingredient ingredient, int count) {
        GlobalPos key = GlobalPos.of(dim, altarPos);
        List<AltarBinding> bindings = BINDINGS.valuesFor(key, player.getUUID());
        if (bindings.isEmpty() && rebuildBindingFromNBT(player, dim, altarPos)) {
            bindings = BINDINGS.valuesFor(key, player.getUUID());
        }
        for (AltarBinding binding : bindings) {
            IBindingHook hook = HOOKS.get(binding.type());
            if (hook != null) {
                ItemStack stack = hook.extractItem(player, binding, ingredient, count);
                if (!stack.isEmpty()) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    static List<AltarBinding> bindingsFor(ServerPlayer player,
                                          ResourceKey<Level> dim,
                                          BlockPos altarPos) {
        return BINDINGS.valuesFor(GlobalPos.of(dim, altarPos), player.getUUID());
    }

    // ── multi-block machine query ───────────────────────────────

    public record BoundMachine(ResourceLocation dim, BlockPos pos, ModType type,
                                @Nullable String blockKey) {}

    /**
     * Check whether the player has a bound machine compatible with the given
     * recipe. For mods with multiple machine sub-types (e.g. WR has crystallizer,
     * workbench, iterator, crystal ritual — all under WIZARDS_REBORN), this
     * extracts the machine hint from the recipe ID path and matches it against
     * the block key of each bound machine.
     */
    public static boolean hasBindingForRecipe(ServerPlayer player, Recipe<?> recipe) {
        return hasBindingForRecipe(player, recipe, ModType.classifyRecipe(recipe));
    }

    /**
     * Binding check for callers that already classified the recipe. The known
     * type is authoritative for synthetic and handler-classified recipes that
     * cannot be reconstructed from the recipe class alone.
     */
    public static boolean hasBindingForRecipe(ServerPlayer player,
                                              Recipe<?> recipe,
                                              @Nullable ModType expectedType) {
        ModType type = expectedType;
        if (type == null || type == ModType.GENERIC) {
            return !(recipe instanceof SmithingTransformRecipe)
                    && !(recipe instanceof SmithingTrimRecipe);
        }
        for (var override : RECIPE_TYPE_OVERRIDES) {
            ModType resolved = override.apply(recipe);
            if (resolved != null) {
                type = resolved;
                break;
            }
        }

        if (type == ModType.EXTERNAL_INTEGRATION) {
            return !getBoundMachinesForRecipe(
                    player, type, recipe.getId()).isEmpty();
        }

        if (DISPLAY_RECIPE_FILTERS.containsKey(type.id()) || requiresLiveMachineState(recipe)) {
            return !getBoundMachinesForRecipe(player, type, recipe.getId()).isEmpty();
        }

        String subType = type == ModType.EXTERNAL_INTEGRATION
                ? null : recipeMachineSubType(recipe, type);

        TickCache cache = getTickCache(player);
        if (!cache.modTypeIds.contains(type.id())) return false;
        Set<String> keys = cache.blockKeysByType.get(type.id());
        if (keys == null) return false;
        for (String bk : keys) {
            if (!isExecutableBinding(type, bk)) continue;
            if (subType != null && (bk == null
                    || !bk.toLowerCase(Locale.ROOT).contains(subType))) {
                continue;
            }
            if (isRecipeBindingCompatible(recipe, type, bk)) return true;
        }
        return false;
    }

    public interface RecipeMachineStateRule {
        boolean requiresLiveState(Recipe<?> recipe);
        boolean accepts(net.minecraft.world.level.block.entity.BlockEntity be, Recipe<?> recipe);
    }

    private static final java.util.List<RecipeMachineStateRule> RECIPE_MACHINE_STATE_RULES =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final java.util.Map<String, java.util.function.BiPredicate<ItemStack, ResourceLocation>> DISPLAY_RECIPE_FILTERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, java.util.function.Predicate<BindingStorage.BindingEntry>> DYNAMIC_TYPE_MATCHERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile java.util.function.BiPredicate<String, ResourceLocation> externalProcessSupportCheck =
            (regKey, processId) -> false;

    public static void registerRecipeMachineStateRule(RecipeMachineStateRule rule) {
        if (rule != null && !RECIPE_MACHINE_STATE_RULES.contains(rule)) RECIPE_MACHINE_STATE_RULES.add(rule);
    }

    public static void registerDisplayRecipeFilter(String typeId,
                                                   java.util.function.BiPredicate<ItemStack, ResourceLocation> filter) {
        if (typeId != null && filter != null) DISPLAY_RECIPE_FILTERS.put(typeId, filter);
    }

    public static void registerDynamicTypeMatcher(String typeId,
                                                  java.util.function.Predicate<BindingStorage.BindingEntry> matcher) {
        if (typeId != null && matcher != null) DYNAMIC_TYPE_MATCHERS.put(typeId, matcher);
    }

    public static void registerExternalProcessSupportCheck(
            java.util.function.BiPredicate<String, ResourceLocation> check) {
        if (check != null) externalProcessSupportCheck = check;
    }

    private static boolean requiresLiveMachineState(Recipe<?> recipe) {
        for (RecipeMachineStateRule rule : RECIPE_MACHINE_STATE_RULES) {
            if (rule.requiresLiveState(recipe)) return true;
        }
        return false;
    }

    public static boolean isRecipeBindingCompatible(
            Recipe<?> recipe,
            ModType type, @Nullable String blockKey) {
        return compatibilityCheck.isCompatible(recipe, type, blockKey);
    }

    public static boolean isRecipeBindingCompatible(
            Recipe<?> recipe, ModType type, @Nullable String blockKey,
            @Nullable Level level, BlockPos pos) {
        return isRecipeBindingCompatible(recipe, type, blockKey)
                && matchesRecipeMachineState(recipe, level, pos);
    }

    private static boolean matchesRecipeMachineState(
            Recipe<?> recipe, @Nullable Level level, BlockPos pos) {
        for (RecipeMachineStateRule rule : RECIPE_MACHINE_STATE_RULES) {
            if (rule.requiresLiveState(recipe)) {
                if (level != null && level.hasChunkAt(pos) && !rule.accepts(level.getBlockEntity(pos), recipe)) {
                    return false;
                }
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
        if (cache != null
                && (cache.tick == tick
                    || (cache.bindingRevision == rev
                        && cache.inventoryChanges == invChanges
                        && tick >= cache.tick
                        && (tick - cache.tick) < SCAN_CACHE_TTL_TICKS))) {
            return cache;
        }

        Set<String> modTypeIds = new HashSet<>();
        Map<String, Set<String>> blockKeysByType = new HashMap<>();
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        forEachInventoryGroup(player, stacks ->
                collectBoundInfo(stacks, player, blocked, modTypeIds, blockKeysByType));

        cache = new TickCache(tick, rev, invChanges, modTypeIds, blockKeysByType);
        SCAN_CACHE.put(pid, cache);
        return cache;
    }

    /**
     * Check whether the player has at least one binding to a machine of the
     * given mod type.  Uses a per-player tick-scoped cache so that repeated
     * probes during recipe resolution only scan the full inventory once.
     */
    public static boolean hasAnyBindingForType(ServerPlayer player, ModType type) {
        if (type == ModType.GENERIC) return true;
        TickCache cache = getTickCache(player);
        return cache.modTypeIds.contains(type.id());
    }

    /** Collect all ModType IDs and blockKeys that this stack list has fresh bindings for. */
    private static void collectBoundInfo(List<ItemStack> stacks, ServerPlayer player,
                                            Set<MachineFavoriteKey> blocked,
                                            Set<String> modTypeIds,
                                            Map<String, Set<String>> blockKeysByType) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                if (isAutomationBlocked(blocked, entry)) continue;
                ModType entryType = ModType.fromBlockKey(entry.blockKey());
                if (entryType == null || !isExecutableBinding(
                        entryType, entry.blockKey())) continue;
                ResourceKey<Level> altarDim = ResourceKey.create(
                        Registries.DIMENSION, entry.dim());
                ServerLevel entryLevel = player.server.getLevel(altarDim);
                if (!isBindingFresh(entryLevel, altarDim, entry.pos(), entry.blockKey())) {
                    lazyCleanupGhostBinding(player.server, altarDim, entry.pos());
                    continue;
                }
                if (!isCraftModeUsable(entryLevel, entry.pos(), entry.blockKey())) continue;
                if (hasUsableStorageBinding(player, altarDim, entry.pos())) {
                    addCompatibleTypeIds(entryType, entry.blockKey(), modTypeIds, blockKeysByType);
                    if (isPmmoSalvageBinding(entry)) {
                        addTypeId(ModIds.ID_PMMO_SALVAGE,
                                entry.blockKey(), modTypeIds, blockKeysByType);
                    }
                }
            }
        }
    }

    private static void addCompatibleTypeIds(ModType entryType, String blockKey,
                                             Set<String> modTypeIds,
                                             Map<String, Set<String>> blockKeysByType) {
        addTypeId(entryType.id(), blockKey, modTypeIds, blockKeysByType);
        String id = entryType.id();
        if ("ironfurnaces_furnace".equals(id)) {
            addTypeId("vanilla_furnace", blockKey, modTypeIds, blockKeysByType);
        } else if ("ironfurnaces_blast_furnace".equals(id)) {
            addTypeId("vanilla_blast_furnace", blockKey, modTypeIds, blockKeysByType);
        } else if ("ironfurnaces_smoker".equals(id)) {
            addTypeId("vanilla_smoker", blockKey, modTypeIds, blockKeysByType);
        } else if (ModIds.ID_CANDLELIGHT_COOKING_POT.equals(id)
                || ModIds.ID_BAKERY_COOKING_POT.equals(id)) {
            // Let's Do 三种锅共用 farm_and_charm 的 CookingPotRecipe；配方分类
            // 的规范类型是宴会锅，因此共享配方必须能发现另外两种物理锅绑定。
            addTypeId(ModIds.ID_FC_COOKING_POT, blockKey, modTypeIds, blockKeysByType);
        }
    }

    private static void addTypeId(String typeId, String blockKey,
                                  Set<String> modTypeIds,
                                  Map<String, Set<String>> blockKeysByType) {
        modTypeIds.add(typeId);
        blockKeysByType.computeIfAbsent(typeId, key -> new HashSet<>()).add(blockKey);
    }

    public static boolean isCompatibleMachineType(ModType requested, ModType bound) {
        if (requested == null || bound == null) return false;
        return MachineTypeCompatibility.isCompatible(
                requested.id(), bound.id());
    }

    /** Resolve the delegate type for a binding accepted by a recipe type. */
    public static ModType executionTypeForBinding(ModType requested, ModType bound) {
        return isCompatibleMachineType(requested, bound) ? bound : requested;
    }

    // ── event handlers ──────────────────────────────────────────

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
            RSIntegrationNetwork
                    .clearNetworkResolutionCache();
        }
    }

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!RSIntegrationConfig.ENABLE_BINDING.get()) return;
        if (!(event.getLevel() instanceof Level level)) return;
        ResourceKey<Level> dim = level.dimension();
        BlockPos pos = event.getPos();
        var state = level.getBlockState(pos);
        BlockPos rootPos = rootPosResolver.resolve(
                level, pos, state.getBlock(), state.getBlock().getClass().getName());
        boolean samePos = rootPos.equals(pos);

        boolean cachedBinding = isBound(dim, pos) || (!samePos && isBound(dim, rootPos));

        MinecraftServer server = level.getServer();
        int indexedEntries = 0;
        if (server != null) {
            indexedEntries += MachineBindingService.removeEverywhere(server, dim.location(), pos);
            if (!samePos) {
                indexedEntries += MachineBindingService.removeEverywhere(server, dim.location(), rootPos);
            }
        }

        // 兼容尚未迁移的旧终端：仅扫描可能携带旧列表 NBT 的在线玩家；收藏仅在位置存在绑定或清理时移除。
        int removedEntries = 0;
        if (server != null) {
            boolean hadBinding = cachedBinding || indexedEntries > 0;
            MachineFavoritesSavedData favorites = hadBinding ? MachineFavoritesSavedData.get(server) : null;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (hadBinding || MachineBindingService.mayCarryLegacyBindings(p)) {
                    removedEntries += cleanupPlayerNBT(p, dim.location(), pos);
                    if (!samePos) removedEntries += cleanupPlayerNBT(p, dim.location(), rootPos);
                }
                if (favorites != null) {
                    favorites.removeAt(p.getUUID(), dim.location(), pos);
                    if (!samePos) favorites.removeAt(p.getUUID(), dim.location(), rootPos);
                }
            }
            if (!hadBinding && removedEntries > 0) {
                MachineFavoritesSavedData lateFavorites = MachineFavoritesSavedData.get(server);
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    lateFavorites.removeAt(p.getUUID(), dim.location(), pos);
                    if (!samePos) lateFavorites.removeAt(p.getUUID(), dim.location(), rootPos);
                }
            }
        }
        if (!cachedBinding && indexedEntries == 0 && removedEntries == 0) return;

        unbindAll(dim, pos);
        if (!samePos) unbindAll(dim, rootPos);
        SCAN_CACHE.clear();
        RsiCore.LOGGER.debug(
                "[RSI-Bind] Auto-cleaned binding at dim={} brokenPos={} rootPos={} "
                        + "indexed={} legacyEntries={} (block broken)",
                dim.location(), pos, rootPos, indexedEntries, removedEntries);

        if (server != null) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                RSIntegrationNetwork
                        .invalidateNetworkResolution(p.getUUID());
                MachineBindingSyncBridge.send(p);
            }
        }
    }

    private static int cleanupPlayerNBT(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        int[] removed = {0};
        forEachCarriedStack(player, stack -> {
            if (cleanupBindingEntry(player, stack, dim, pos)) removed[0]++;
        });
        return removed[0];
    }

    private static boolean cleanupBindingEntry(ServerPlayer player, ItemStack stack, ResourceLocation dim, BlockPos pos) {
        if (stack.isEmpty()) return false;
        if (BindingStorage.hasBinding(player.server, stack, dim, pos)) {
            BindingStorage.removeBinding(player.server, stack, dim, pos);
            RsiCore.LOGGER.debug("[RSI-Bind] Removed stale NBT binding: dim={} pos={}", dim, pos);
            return true;
        }
        return false;
    }

    /**
     * Enumerate all bound machines of a given mod type. Used to find a
     * suitable machine for executing a multi-block craft step.
     */
    public static List<BoundMachine> getBoundMachinesForType(ServerPlayer player, ModType type) {
        return getBoundMachinesForType(player, type, null);
    }

    /** Enumerate machines that can execute this exact recipe. */
    public static List<BoundMachine> getBoundMachinesForRecipe(
            ServerPlayer player, ModType type, ResourceLocation recipeId) {
        return getBoundMachinesForRecipe(player, type, recipeId, false);
    }

    /** 诊断用：保留被自动化黑名单排除的匹配机器。 */
    public static List<BoundMachine> getBlockedMachinesForRecipe(
            ServerPlayer player, ModType type, ResourceLocation recipeId) {
        List<BoundMachine> including =
                getBoundMachinesForRecipe(player, type, recipeId, true);
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        if (blocked.isEmpty()) return List.of();
        return including.stream()
                .filter(machine -> machine.blockKey() != null
                        && blocked.contains(new MachineFavoriteKey(
                        machine.dim(), machine.pos(), machine.blockKey())))
                .toList();
    }

    private static List<BoundMachine> getBoundMachinesForRecipe(
            ServerPlayer player, ModType type, ResourceLocation recipeId,
            boolean includeBlocked) {
        Recipe<?> recipe = player.serverLevel()
                .getRecipeManager().byKey(recipeId).orElse(null);
        String subType = type == ModType.EXTERNAL_INTEGRATION
                ? null
                : recipe != null
                        ? recipeMachineSubType(recipe, type)
                        : recipeSubTypeHint(recipeId);
        Set<MachineFavoriteKey> blocked = includeBlocked
                ? Set.of() : blockedMachines(player);
        return getBoundMachinesForType(
                player, type, subType, recipeId, recipe, blocked);
    }

    /**
     * Enumerate all bound machines of a given mod type, optionally filtered
     * by a machine sub-type hint (e.g. "wissen_crystallizer" for WR recipes).
     * This avoids probing machines of the wrong sub-type during async chains.
     */
    // Aether sub-type IDs under the "aether" parent fallback.
    // When a recipe resolves to the generic "aether" ModType we also
    // search these concrete machine types — machine blockKeys are
    // prefixed with the sub-type name (e.g. "aether_freezer||..."),
    // so fromBlockKey returns the sub-type, not "aether".
    private static final String[] AETHER_SUB_IDS = {"aether_freezer", "aether_incubator", "aether_altar"};

    public static List<BoundMachine> getBoundMachinesForType(ServerPlayer player, ModType type,
                                                              @Nullable String subTypeHint) {
        return getBoundMachinesForType(player, type, subTypeHint, null, null);
    }

    private static List<BoundMachine> getBoundMachinesForType(
            ServerPlayer player, ModType type, @Nullable String subTypeHint,
            @Nullable ResourceLocation recipeId,
            @Nullable Recipe<?> recipe) {
        return getBoundMachinesForType(player, type, subTypeHint, recipeId, recipe,
                blockedMachines(player));
    }

    private static List<BoundMachine> getBoundMachinesForType(
            ServerPlayer player, ModType type, @Nullable String subTypeHint,
            @Nullable ResourceLocation recipeId,
            @Nullable Recipe<?> recipe,
            Set<MachineFavoriteKey> blocked) {
        List<BoundMachine> result = new ArrayList<>();
        forEachInventoryGroup(player, stacks -> collectBindingsForType(
                stacks, type, subTypeHint, recipeId, recipe, player, blocked, result));
        // Aether fallback: the generic "aether" ModType acts as a recipe
        // classifier but machines are bound under concrete sub-types.
        if ("aether".equals(type.id()) && result.isEmpty()) {
            for (String subId : AETHER_SUB_IDS) {
                ModType subType = ModType.byId(subId);
                if (subType != ModType.GENERIC) {
                    forEachInventoryGroup(player, stacks ->
                            collectBindingsForType(stacks, subType, subTypeHint, recipeId,
                                    recipe, player, blocked, result));
                }
            }
        }
        // 类型根回退：部分处理器把整族配方挂在根类型上（如 youkaishomecoming），
        // 而机器实际绑定在具体的机器子类型（youkaishomecoming_ferment）。根类型
        // 查不到机器时，按配方类映射出的具体类型再查一次，避免“机器已绑定却提示
        // 没有可用机器”。
        if (result.isEmpty() && recipe != null) {
            collectRootTypeFallback(player, type, recipeId, recipe, blocked, result);
        }
        return result;
    }

    /**
     * 根类型查不到机器时的补充查找：先按配方类映射出的具体机器类型查，
     * 再按“根类型 id + 下划线”前缀枚举同族子类型。只在根类型结果为空时执行，
     * 因此不会改变原本按根类型绑定的工作流。
     */
    private static void collectRootTypeFallback(ServerPlayer player, ModType type,
                                                @Nullable ResourceLocation recipeId,
                                                Recipe<?> recipe,
                                                Set<MachineFavoriteKey> blocked,
                                                List<BoundMachine> out) {
        if (type == null || type == ModType.GENERIC
                || type == ModType.EXTERNAL_INTEGRATION) return;
        Set<String> tried = new HashSet<>();
        tried.add(type.id());
        String classHint = ModType.filterForRecipeClass(recipe.getClass().getName());
        if (classHint != null && tried.add(classHint)) {
            ModType mapped = ModType.byId(classHint);
            if (mapped != ModType.GENERIC) {
                collectForSpecificType(player, mapped, recipeId, recipe, blocked, out);
            }
        }
        if (!out.isEmpty()) return;
        for (ModType candidate : ModType.values()) {
            if (candidate == ModType.GENERIC || !tried.add(candidate.id())) continue;
            if (!candidate.id().startsWith(type.id() + "_")) continue;
            collectForSpecificType(player, candidate, recipeId, recipe, blocked, out);
            if (!out.isEmpty()) return;
        }
    }

    private static void collectForSpecificType(ServerPlayer player, ModType specificType,
                                               @Nullable ResourceLocation recipeId,
                                               Recipe<?> recipe,
                                               Set<MachineFavoriteKey> blocked,
                                               List<BoundMachine> out) {
        String subType = recipeMachineSubType(recipe, specificType);
        forEachInventoryGroup(player, stacks -> collectBindingsForType(
                stacks, specificType, subType, recipeId, recipe, player, blocked, out));
    }

    private static boolean scanBindingsForType(List<ItemStack> stacks, ServerPlayer player, ModType type) {
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                ModType entryType = ModType.fromBlockKey(entry.blockKey());
                if (isAutomationBlocked(blocked, entry)) continue;
                if (!isCompatibleMachineType(type, entryType)
                        && !(ModIds.ID_PMMO_SALVAGE
                        .equals(type.id()) && isPmmoSalvageBinding(entry))) continue;
                ResourceKey<Level> altarDim = ResourceKey.create(
                        Registries.DIMENSION, entry.dim());
                ServerLevel entryLevel = player.server.getLevel(altarDim);
                if (!isBindingFresh(entryLevel, altarDim, entry.pos(), entry.blockKey())) {
                    lazyCleanupGhostBinding(player.server, altarDim, entry.pos());
                    continue;
                }
                if (hasUsableStorageBinding(player, altarDim, entry.pos())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectBindingsForType(List<ItemStack> stacks, ModType type,
                                                String subTypeHint,
                                                @Nullable ResourceLocation recipeId,
                                                @Nullable Recipe<?> recipe,
                                                ServerPlayer player,
                                                Set<MachineFavoriteKey> blocked,
                                                List<BoundMachine> out) {
        // A resolved recipe supplies the canonical class/ID mapping from
        // recipeMachineSubType(). Public callers without a recipe still pass a
        // raw recipe-folder hint and need the legacy one-time normalization.
        String normalized = bindingSubTypeFilter(subTypeHint, type, recipe != null);
        ResourceLocation externalProcessId =
                type == ModType.EXTERNAL_INTEGRATION && recipe != null
                        ? externalProcessIdResolver.resolve(
                        recipe,
                        player.serverLevel().registryAccess())
                        : null;

        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                if (isAutomationBlocked(blocked, entry)) continue;
                ModType entryType = ModType.fromBlockKey(entry.blockKey());
                boolean externalRecipeBinding =
                        isExternalRecipeBinding(
                                type,
                                recipe,
                                entry,
                                externalProcessId
                        );
                if (externalRecipeBinding) {
                    // 已通过方块注册 ID 与 process 校验。
                } else if (!isCompatibleMachineType(type, entryType)
                        && !(ModIds.ID_PMMO_SALVAGE
                        .equals(type.id()) && isPmmoSalvageBinding(entry))) {
                    continue;
                }
                if (!isExecutableBinding(type, entry.blockKey())) continue;
                if (recipeId != null) {
                    var displayFilter = DISPLAY_RECIPE_FILTERS.get(type.id());
                    if (displayFilter != null && !displayFilter.test(entry.displayStack(), recipeId)) {
                        continue;
                    }
                }
                if (recipe != null
                        && !isRecipeBindingCompatible(recipe, type, entry.blockKey())) continue;
                if (normalized != null && entry.blockKey() != null
                        && !entry.blockKey().toLowerCase(Locale.ROOT).contains(normalized)) {
                    continue;
                }
                ResourceKey<Level> altarDim = ResourceKey.create(
                        Registries.DIMENSION, entry.dim());
                ServerLevel entryLevel = player.server.getLevel(altarDim);
                if (!isBindingFresh(entryLevel, altarDim, entry.pos(), entry.blockKey())) {
                    lazyCleanupGhostBinding(player.server, altarDim, entry.pos());
                    continue;
                }
                if (!isCraftModeUsable(entryLevel, entry.pos(), entry.blockKey())) continue;
                if (recipe != null && !matchesRecipeMachineState(recipe, entryLevel, entry.pos())) continue;
                if (!hasUsableStorageBinding(player, altarDim, entry.pos())) continue;
                // Keep the concrete binding type. A recipe can deliberately use a
                // compatible alias (notably vanilla_furnace -> ironfurnaces_furnace),
                // but execution must still instantiate the bound machine's delegate.
                // Falling back to the requested type is required for compatibility
                // routes such as PMMO salvage that do not represent a delegate alias.
                ModType executionType = executionTypeForBinding(type, entryType);
                out.add(new BoundMachine(entry.dim(), entry.pos(), executionType, entry.blockKey()));
            }
        }
    }

    /**
     * 诊断：说明某个配方 + 机器类型为什么找不到可用绑定机器。
     * 返回各层过滤的命中计数，玩家反馈日志时可直接看出是哪一步把候选清空。
     */
    public static String diagnoseMachines(ServerPlayer player, ModType type,
                                          @Nullable ResourceLocation recipeId,
                                          @Nullable Recipe<?> recipe) {
        if (player == null || type == null || player.server == null) return "unavailable";
        // 0 总数 1 黑名单 2 类型不兼容 3 不可自动化 4 配方不兼容
        // 5 方块实体失效 6 无存储端点 7 子类型过滤 8 机器模式不可用(发电机)
        int[] counts = new int[9];
        List<String> matched = new ArrayList<>();
        Set<MachineFavoriteKey> blocked = blockedMachines(player);
        String normalized = recipe != null ? recipeMachineSubType(recipe, type) : null;
        forEachInventoryGroup(player, stacks -> {
            for (ItemStack stack : stacks) {
                if (stack.isEmpty()) continue;
                for (BindingStorage.BindingEntry entry : BindingStorage.getBindings(player.server, stack)) {
                    ModType entryType = ModType.fromBlockKey(entry.blockKey());
                    boolean sameFamily = type.equals(entryType)
                            || entry.blockKey() != null
                            && entry.blockKey().startsWith(type.id() + "||");
                    if (!sameFamily) continue;
                    counts[0]++;
                    if (isAutomationBlocked(blocked, entry)) {
                        counts[1]++;
                        continue;
                    }
                    if (!isCompatibleMachineType(type, entryType)
                            && !(ModIds.ID_PMMO_SALVAGE.equals(type.id())
                            && isPmmoSalvageBinding(entry))) {
                        counts[2]++;
                        continue;
                    }
                    if (!isExecutableBinding(type, entry.blockKey())) {
                        counts[3]++;
                        continue;
                    }
                    if (recipe != null
                            && !isRecipeBindingCompatible(recipe, type, entry.blockKey())) {
                        counts[4]++;
                        continue;
                    }
                    if (normalized != null && entry.blockKey() != null
                            && !entry.blockKey().toLowerCase(Locale.ROOT)
                            .contains(normalized)) {
                        counts[7]++;
                        continue;
                    }
                    ResourceKey<Level> dim = ResourceKey.create(
                            Registries.DIMENSION, entry.dim());
                    ServerLevel level = player.server.getLevel(dim);
                    if (!isBindingFresh(level, dim, entry.pos(), entry.blockKey())) {
                        counts[5]++;
                        continue;
                    }
                    if (!isCraftModeUsable(level, entry.pos(), entry.blockKey())
                            || recipe != null && !matchesRecipeMachineState(recipe, level, entry.pos())) {
                        counts[8]++;
                        continue;
                    }
                    if (!hasUsableStorageBinding(player, dim, entry.pos())) {
                        counts[6]++;
                        continue;
                    }
                    if (matched.size() < 4) matched.add(entry.dim() + "@" + entry.pos());
                }
            }
        });
        return "matched=" + matched + " total=" + counts[0] + " blocked=" + counts[1]
                + " incompatible=" + counts[2] + " notExecutable=" + counts[3]
                + " recipeIncompatible=" + counts[4] + " stale=" + counts[5]
                + " noStorage=" + counts[6] + " subtype=" + counts[7]
                + " generatorMode=" + counts[8];
    }

    static boolean isExternalRecipeBinding(
            ModType type,
            @Nullable Recipe<?> recipe,
            BindingStorage.BindingEntry entry,
            @Nullable ResourceLocation processId
    ) {
        return type == ModType.EXTERNAL_INTEGRATION
                && recipe != null
                && entry != null
                && externalProcessSupportCheck.test(entry.blockRegKey(), processId);
    }

    static boolean isAutomationBlocked(Set<MachineFavoriteKey> blocked,
                                       BindingStorage.BindingEntry entry) {
        return blocked != null && entry != null && blocked.contains(new MachineFavoriteKey(
                entry.dim(), entry.pos(), entry.blockKey()));
    }

    private static Set<MachineFavoriteKey> blockedMachines(ServerPlayer player) {
        if (player == null || player.server == null || player.server.overworld() == null) {
            return Set.of();
        }
        return Set.copyOf(MachineFavoritesSavedData.get(player.server)
                .getBlocked(player.getUUID()));
    }

    static String bindingSubTypeFilter(String hint, ModType type,
                                       boolean recipeSubtypeAlreadyResolved) {
        return recipeSubtypeAlreadyResolved ? hint : normalizeSubType(hint, type);
    }

    /**
     * Rebuilds the in-memory backend binding from the connector NBT when
     * necessary, then validates the backend-qualified storage session. The
     * previous implementation called only the RS coordinate resolver here,
     * so BD bindings were visible to the client JEI mixin but were discarded
     * from the server's bound-machine passport.
     */
    private static boolean hasUsableStorageBinding(ServerPlayer player,
                                                    ResourceKey<Level> dim,
                                                    BlockPos pos) {
        GlobalPos key = GlobalPos.of(dim, pos);
        List<AltarBinding> bindings = BINDINGS.valuesFor(key, player.getUUID());
        if (bindings.isEmpty() && rebuildBindingFromNBT(player, dim, pos)) {
            bindings = BINDINGS.valuesFor(key, player.getUUID());
        }
        for (AltarBinding binding : bindings) {
            if (AltarBinding.RS_NETWORK.equals(binding.type())) {
                if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                        && rsBindingCheck.isAvailable(player, binding)) {
                    return true;
                }
                continue;
            }
            if (AltarBinding.BD_NETWORK.equals(binding.type())) {
                CompoundTag data = binding.data();
                if (!data.contains("networkId", Tag.TAG_INT)) continue;
                int networkId = data.getInt("networkId");
                if (networkId < 0) continue;
                try {
                    StorageReference reference = new StorageReference(
                            new StorageBackendId("beyonddimensions"), Integer.toString(networkId));
                    if (storageAvailabilityCheck.isAvailable(reference, player)) return true;
                } catch (RuntimeException | LinkageError ignored) {
                    // Optional BD backend failures are treated as unavailable.
                }
            }
        }
        return false;
    }

    private static boolean isPmmoSalvageBinding(BindingStorage.BindingEntry entry) {
        var matcher = DYNAMIC_TYPE_MATCHERS.get(ModIds.ID_PMMO_SALVAGE);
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

    /**
     * 机器当前工作模式是否仍能执行该族配方。更多熔炉插上发电机增幅后会切到
     * 发电机模式，只把燃料转成能量，不再执行熔炼、烧炼和烟熏。递归合成的
     * 候选判定与最终机器枚举都必须排除这类绑定，否则规划会把它当成可用机器，
     * 执行阶段才报“不支持机器模式”。
     */
    static boolean isCraftModeUsable(@Nullable ServerLevel level, BlockPos pos,
                                     @Nullable String blockKey) {
        if (level == null || pos == null || blockKey == null) return true;
        if (!blockKey.startsWith(IRON_FURNACE_KEY_PREFIX)) return true;
        // 区块未加载时读不到方块实体，和 isBindingFresh 一样保持乐观判定。
        if (!level.isLoaded(pos)) return true;
        return !FurnaceMachineAccess.isGeneratorMode(level.getBlockEntity(pos));
    }

    /**
     * Extract a possible machine subtype from a recipe ID.
     *
     * <p>CraftTweaker owns the namespace of every recipe it adds and preserves
     * the script-provided name as the path. That name is arbitrary grouping,
     * even when it contains a slash, so it cannot describe the target machine.
     * KubeJS likewise uses {@code kjs/} as an origin marker for unnamed custom
     * recipes.</p>
     */
    @Nullable
    public static String recipeSubTypeHint(@Nullable ResourceLocation recipeId) {
        if (recipeId == null || "crafttweaker".equals(recipeId.getNamespace())) return null;
        String path = recipeId.getPath();
        int slash = path.indexOf('/');
        if (slash <= 0) return null;
        String hint = path.substring(0, slash).toLowerCase(Locale.ROOT);
        return "kjs".equals(hint) ? null : hint;
    }

    /**
     * Resolve the concrete machine family from recipe class metadata first.
     * Recipe IDs are frequently flat or script-owned, while the registered JEI
     * class mapping still identifies the physical workstation reliably.
     */
    @Nullable
    static String recipeMachineSubType(Recipe<?> recipe,
                                       ModType type) {
        if (recipe == null) return null;
        if (type != null) {
            String typeId = type.id();
            // Farmer's Delight 的烹饪配方类会被多个叶子锅具复用。这里必须
            // 先接受具体锅类型，不能再拿共享配方的类映射去过滤绑定键。
            if (isSharedCookingPotLeaf(type)) return null;
            // YHK 三种锅共用 PotCookingRecipe 类，必须用配方结果携带的锅具容器
            // 分类；共享类名映射只会命中注册顺序中的第一种锅。
            if (typeId.equals("youkaishomecoming_cooking_small")
                    || typeId.equals("youkaishomecoming_cooking_short")
                    || typeId.equals("youkaishomecoming_cooking_large")) {
                ModType classified = ModType.classifyRecipe(recipe);
                if (classified == null || classified == ModType.GENERIC) return null;
                return classified.id().equals(typeId) ? null : classified.id();
            }
            // 这些锅复用同一个 Lets Do CookingPotRecipe，JEI 类映射无法区分
            // farm_and_charm、candlelight 和 bakery 的物理机器。
            if (typeId.equals(ModIds.ID_FC_COOKING_POT)
                    || typeId.equals(ModIds.ID_CANDLELIGHT_COOKING_POT)
                    || typeId.equals(ModIds.ID_BAKERY_COOKING_POT)) {
                // pot_cooking/ 只是共享配方目录，不是机器子类型。若继续用它
                // 过滤绑定键，汤锅和宴会锅都会被误判为“没有可用机器”。
                return null;
            }
        }
        String classHint = ModType.filterForRecipeClass(recipe.getClass().getName());
        if (classHint != null && !classHint.equals(type.id())) {
            // Class mappings already contain the canonical binding filter. A
            // second normalization misroutes WR crystal infusion to the iterator.
            return classHint;
        }
        return normalizeSubType(recipeSubTypeHint(recipe.getId()), type);
    }

    static boolean isSharedCookingPotLeaf(@Nullable ModType type) {
        if (type == null) return false;
        return "farmersdelight_cooking_pot".equals(type.id())
                || ModIds.ID_MD_COPPER_POT.equals(type.id())
                || ModIds.ID_DD_MONSTER_POT.equals(type.id());
    }

    /** Map recipe-ID sub-type names to canonical machine-prefix names.
     *  Wizards Reborn names its recipe category "crystal_infusion"
     *  but the machine prefix used during binding is "crystal_ritual".
     *  WR recipes registered by third-party mods (e.g. Goety Cataclysm)
     *  may use their own path prefixes like "focus" — these are still
     *  crystal ritual recipes executed on the same Wissen Crystallizer.
     *  Malum names its recipe category "spirit_infusion" but the
     *  machine prefix used during binding is "spirit_altar". */
    static String normalizeSubType(String hint, ModType type) {
        if (hint == null) return null;
        // KubeJS assigns every unnamed custom recipe an ID shaped as
        // <recipe-type-namespace>:kjs/<content-id>. The "kjs" segment is an
        // origin marker shared by all recipe types, not a machine subtype.
        if ("kjs".equals(hint)) return null;
        if (type == null) return hint;
        // PMMO exposes one globally configured salvage interaction block. The
        // synthetic recipe path starts with pmmo_salvage, but an existing
        // binding may legitimately retain the owning mod's block key.
        if (ModIds.ID_PMMO_SALVAGE.equals(type.id())) {
            return null;
        }
        // These vanilla ModTypes each represent exactly one machine. A slash in a
        // datapack/KubeJS recipe ID (for example minecraft:kjs/win_15) is only a
        // namespace-like folder and must not be treated as a machine subtype.
        if (type.id().startsWith("vanilla_") || "smithing".equals(type.id())) {
            return null;
        }
        // 两类祭坛都只有一种执行机器，原生或脚本配方目录不能限制机器绑定。
        if (ModIds.TOUHOU_LITTLE_MAID.equals(type.id())
                || ModIds.ID_CTHULHU_FLESH_ALTAR.equals(type.id())) {
            return null;
        }
        if (ModIds.ID_BIOMANCY_DIGESTER.equals(type.id())
                || ModIds.ID_BIOMANCY_BIO_LAB.equals(type.id())
                || ModIds.ID_BIOMANCY_DECOMPOSER.equals(type.id())
                || ModIds.ID_BIOMANCY_BIO_FORGE.equals(type.id())) {
            return null;
        }
        // 余烬配方按金属和材料分目录，目录名不代表机器类型。
        if (ModIds.ID_EMBERS_MELTER.equals(type.id())
                || ModIds.ID_EMBERS_MIXER.equals(type.id())
                || ModIds.ID_EMBERS_STAMPER.equals(type.id())
                || ModIds.ID_EMBERS_MINI_BOILER.equals(type.id())) {
            return null;
        }
        // Ars recipe IDs may be grouped by content tier rather than machine
        // type. Ars Extensions, for example, uses greater/ and ultimate/ for
        // recipes that still run on the normal Enchanting Apparatus. The
        // concrete Ars ModType already distinguishes apparatus from imbuement.
        if (ModIds.ID_ARS_APPARATUS.equals(type.id())
                || ModIds.ID_ARS_IMBUEMENT.equals(type.id())
                || ModIds.ID_ARS_SCRIBES_TABLE.equals(type.id())) {
            return null;
        }
        // Avaritia recipe paths do not identify the four table tiers. The
        // handler compares recipe.getTier() against the concrete bound block.
        if (ModIds.ID_AVARITIA_CRAFTING.equals(type.id())) {
            return null;
        }
        // 终末工作台只有一种机器，end/ 等目录是配方分类。
        if (ModIds.ID_UNTIL_ETERNITY_END_CRAFTING.equals(type.id())) {
            return null;
        }
        // MythicBotany exposes one Mana Infuser recipe type and one physical
        // machine, but its native IDs use the unrelated folder
        // "mythicbotany_infusion/". Once the serializer has selected this leaf
        // ModType, recipe folders (including explicit KubeJS IDs) must not
        // override the machine binding.
        if ("mythicbotany_mana_infuser".equals(type.id())) {
            return null;
        }
        // CrockPot's birdcage has one physical workstation. Its native
        // parrot_feeding/ folder describes the operation, not a separately
        // bindable machine (whose binding key is simply "birdcage").
        if ("crockpot_birdcage".equals(type.id())) {
            return null;
        }
        if (ModIds.WIZARDS_REBORN.equals(type.id())) {
            if ("crystal_infusion".equals(hint)) {
                return "crystal_ritual";
            }
            if ("crystal_ritual".equals(hint)) {
                return "arcane_iterator";
            }
            if ("focus".equals(hint)) {
                return null;
            }
        }
        if (ModIds.MALUM.equals(type.id()) && "spirit_infusion".equals(hint)) {
            return "spirit_altar";
        }
        if (ModIds.ID_FA_CLIBANO.equals(type.id())) {
            return null;
        }
        // Market recipes use market/<entry-uuid>. "market" identifies the
        // virtual recipe family, not a machine subtype; every entry executes
        // through the same bound Farming for Blockheads Market.
        if (ModIds.FARMINGFORBLOCKHEADS.equals(type.id())) {
            return null;
        }
        // Cursed Infuser is also a leaf machine type. Goety organizes recipe
        // IDs in content folders such as shade/shade_stone; "shade" describes
        // the recipe family, not a different machine binding.
        if ("goety_cursed_infuser".equals(type.id())) {
            return null;
        }
        if ("vanilla_brewing_stand".equals(type.id())) {
            return null;
        }
        // malum_spirit_crucible is a leaf type — all recipes are Spirit Crucible
        // recipes and all bindings are Spirit Crucible bindings.  Sub-type
        // filtering is unnecessary and can cause false negatives when the
        // blockKey format doesn't cleanly contain the recipe path prefix.
        if ("malum_spirit_crucible".equals(type.id())) {
            return null;
        }
        // malum_runic_workbench — same situation.  The JEI recipe type
        // "runeworking" is not a substring of "runic_workbench", so the
        // sub-type filter would reject all bindings.
        if ("malum_runic_workbench".equals(type.id())) {
            return null;
        }
        // Better Summoning Rituals 只有一种可绑定祭坛；配方路径只是内容分组。
        if (ModIds.ID_SUMMONING_RITUALS.equals(type.id())) {
            return null;
        }
        // 金属成型配方路径只是内容分组，不能限制同一种机器的绑定。
        if (ModIds.ID_AETHERWORKS_METAL_FORMER.equals(type.id())) return null;
        // Aetherworks names its recipe category "aetherium_anvil" but the
        // block description ID uses "forge_anvil".
        if (ModType.byId(ModIds.ID_AETHERWORKS_ANVIL) == type && "aetherium_anvil".equals(hint)) {
            return "forge_anvil";
        }
        // Vanilla campfire bindings use the block description ID, so their
        // campfire_cooking/ recipe folder can safely narrow the candidate.
        // Farmer's Delight deliberately uses one ModType for both skillets and
        // campfires; narrowing that type to "campfire" would incorrectly reject
        // a bound skillet for third-party IDs such as campfire_cooking/foo.
        if ("campfire_cooking".equals(hint) && "vanilla_campfire".equals(type.id())) {
            return "campfire";
        }
        // CrockPot registers smoker recipes under "smoking/" but the
        // blockKey uses "block.minecraft.smoker" — not "smoking".
        if ("vanilla_smoker".equals(type.id()) && "smoking".equals(hint)) {
            return "smoker";
        }
        if (ModIds.CROCKPOT.equals(type.id())) {
            return null;
        }
        // Eidolon's shared ModType covers two different physical machines.
        // Class/category metadata distinguishes them even when recipe IDs such
        // as eidolon:crimson_gem have no path prefix.
        if (ModIds.EIDOLON.equals(type.id())) {
            if ("ritual".equals(hint) || "rituals".equals(hint)) return "brazier";
            if ("crucible".equals(hint)) return "crucible";
            return null;
        }
        // TACZ gun smith table handles all recipe types (gun/ammo/attachments).
        // Sub-type filtering would reject ammo & attachment recipes since the
        // blockKey "tacz||block.tacz.workbench_a" doesn't contain those prefixes.
        if (ModIds.TACZ.equals(type.id())) {
            return null;
        }
        // Goety recipe folders identify content groups, not machine subtypes.
        // Confluence workshop recipe IDs likewise use folders such as "goety/"
        // to group imported recipes; every one executes on the same workshop.
        if (ModIds.GOETY.equals(type.id()) || "goety_brazier".equals(type.id())
                || "confluence".equals(type.id())) {
            return null;
        }
        // farmersrespite_kettle is a leaf type — every KettleRecipe runs on the
        // Kettle block.  The recipe path prefix is "brewing" (the recipe type /
        // data directory), which is NOT a machine sub-type; the blockKey
        // "farmersrespite_kettle||block.farmersrespite.kettle" does not contain
        // "brewing", so filtering by it would drop the only correct binding.
        if (ModIds.ID_FR_KETTLE.equals(type.id())) {
            return null;
        }
        // These integrations each expose one concrete workstation. Recipe paths
        // are content grouping only (for example iss_csw:amalgamator/fire_pearl
        // and rs_integration:irons_spellbooks/scroll_forge/...), so treating the
        // first path segment as a machine subtype rejects the valid binding.
        if ("iss_csw_spell_forge".equals(type.id())
                || "irons_spellbooks_scroll_forge".equals(type.id())
                || "irons_spellbooks_arcane_anvil".equals(type.id())) {
            return null;
        }
        // Botania recipe paths are data-pack folders, not machine sub-types.
        if (type.id().startsWith("botania_")) {
            return null;
        }
        // farmersdelight_skillet handles both skillet and campfire blocks —
        // sub-type filtering by recipe path (e.g. "campfire_cooking") would
        // reject skillet bindings even though they accept the recipe.
        if (ModIds.ID_FD_SKILLET.equals(type.id())) {
            return null;
        }
        // Cooking Pot is a leaf machine type as well. Add-ons commonly group
        // compatible recipes under their own namespace folders, which must not
        // be interpreted as a different physical pot.
        if (isSharedCookingPotLeaf(type)) {
            return null;
        }
        // Cutting Board is also a leaf machine type. Native Farmer's Delight
        // IDs use folders such as salvaging/ to group recipe content; those
        // folders do not name another machine and must not reject a bound board.
        if (ModIds.ID_FD_CUTTING_BOARD.equals(type.id())) {
            return null;
        }
        // Aether recipe path prefixes (freezing/incubating/enchanting) don't
        // match block keys (freezer/incubator/altar).  Sub-type filtering
        // is handled by validateAndInit() in AetherFurnaceBatchDelegate.
        // Covers both the generic "aether" fallback and the split sub-types
        // (aether_freezer, aether_incubator, aether_altar).
        if (ModIds.AETHER.equals(type.id()) || type.id().startsWith(ModIds.AETHER + "_")) {
            return null;
        }
        return hint;
    }

}
