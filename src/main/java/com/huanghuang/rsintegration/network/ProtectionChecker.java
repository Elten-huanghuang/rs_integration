package com.huanghuang.rsintegration.network;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;

/**
 * Checks whether a player is allowed to interact with a block at a given
 * position, respecting external protection/claim mods (FTB Chunks, Cadmus).
 *
 * <p>All checks are performed via reflection so that these mods remain
 * optional dependencies. A loaded provider that cannot be queried is treated
 * as indeterminate, logged, and denied. This prevents API drift from silently
 * bypassing protection on multiplayer servers.</p>
 */
public final class ProtectionChecker {

    public enum Decision { ALLOW, DENY, UNKNOWN }
    public enum Reason {
        MOD_NOT_INSTALLED, UNCLAIMED, OWNER, ALLY, EXPLICIT_DENY,
        CLAIM_LOOKUP_FAILED, OWNER_LOOKUP_FAILED, API_FAILURE
    }
    public record ProtectionResult(Decision decision, Reason reason, String provider) {
        public boolean permitted() { return decision == Decision.ALLOW; }
    }

    private static final String TAG = "[RSI-Protect]";
    private static final LogSampler FAILURE_LOGS = new LogSampler(60_000L);
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final Class<?>[] CHUNK_POS_PARAM = {ChunkPos.class};
    private static final Class<?>[] LEVEL_BLOCK_POS_PARAMS = {ServerLevel.class, BlockPos.class};
    private static final Class<?>[] LEVEL_CHUNK_POS_PARAMS = {ServerLevel.class, ChunkPos.class};
    private static final Class<?>[] UUID_PARAM = {UUID.class};
    private static final Class<?>[] PLAYER_PARAM = {ServerPlayer.class};

    private ProtectionChecker() {}

    public static ProtectionResult check(ServerPlayer player, ServerLevel level, BlockPos pos) {
        ProtectionResult strongest = new ProtectionResult(Decision.ALLOW, Reason.MOD_NOT_INSTALLED, "none");
        if (ModList.get().isLoaded(ModIds.FTB_CHUNKS)) {
            strongest = merge(strongest, toResult("ftb_chunks", checkFTBChunks(player, level, pos)));
        }
        if (ModList.get().isLoaded(ModIds.CADMUS)) {
            strongest = merge(strongest, toResult("cadmus", checkCadmus(player, level, pos)));
        }
        return strongest;
    }

    private static ProtectionResult toResult(String provider, boolean allowed) {
        return new ProtectionResult(
                allowed ? Decision.ALLOW : Decision.DENY,
                allowed ? Reason.UNCLAIMED : Reason.EXPLICIT_DENY,
                provider);
    }

    private static ProtectionResult merge(ProtectionResult a, ProtectionResult b) {
        if (a.decision == Decision.DENY || b.decision == Decision.DENY) return a.decision == Decision.DENY ? a : b;
        if (a.decision == Decision.UNKNOWN || b.decision == Decision.UNKNOWN) return a.decision == Decision.UNKNOWN ? a : b;
        return b;
    }

    public static boolean canInteract(ServerPlayer player, ServerLevel level, BlockPos pos) {
        ProtectionResult result = check(player, level, pos);
        if (!result.permitted()) {
            RsiCore.LOGGER.info("{} {} denied {} at {} in {}", TAG, result.provider(),
                    player.getGameProfile().getName(), pos, level.dimension().location());
        }
        return result.permitted();
    }

    // ── Reflection probe helpers ──────────────────────────────────

    @Nullable
    private static Object invokeStatic(Class<?> clazz, String methodName, Class<?>[] paramTypes, Object... args) {
        Optional<Object> result = probeStatic(clazz, methodName, paramTypes, args);
        return result == null ? null : result.orElse(null);
    }

    /** Returns null if the static method is absent or throws; Optional.empty() if it returned null. */
    @Nullable
    private static Optional<Object> probeStatic(Class<?> clazz, String methodName, Class<?>[] paramTypes, Object... args) {
        Method m = Reflect.findMethod(clazz, methodName, paramTypes);
        if (m == null) return null;
        try {
            return Optional.ofNullable(m.invoke(null, args));
        } catch (Exception e) {
            RsiCore.LOGGER.debug("{} reflection probe failed", TAG, e);
            return null;
        }
    }

    /** Returns null if the instance method is absent or throws; Optional.empty() if it returned null. */
    @Nullable
    private static Optional<Object> probeInstance(Object target, String methodName, Class<?>[] paramTypes, Object... args) {
        MethodHandle mh = Reflect.methodHandle(target.getClass(), methodName, paramTypes);
        if (mh != null) {
            try {
                Object[] all = new Object[args.length + 1];
                all[0] = target;
                System.arraycopy(args, 0, all, 1, args.length);
                return Optional.ofNullable(mh.invokeWithArguments(all));
            } catch (Throwable t) {
                RsiCore.LOGGER.debug("{} reflection probe failed", TAG, t);
                return null;
            }
        }
        Method m = Reflect.findMethod(target.getClass(), methodName, paramTypes);
        if (m == null) return null;
        try {
            return Optional.ofNullable(m.invoke(target, args));
        } catch (Exception e) {
            RsiCore.LOGGER.debug("{} reflection probe failed", TAG, e);
            return null;
        }
    }

    @Nullable
    private static Object firstInvoke(Object target, String... methodNames) {
        for (String name : methodNames) {
            Object val = Reflect.invoke(target, name).orElse(null);
            if (val != null) return val;
        }
        return null;
    }

    // ── FTB Chunks ────────────────────────────────────────────────

    private static boolean checkFTBChunks(ServerPlayer player, ServerLevel level, BlockPos pos) {
        try {
            Boolean apiDecision = checkFTBChunksPublicApi(player, pos);
            if (apiDecision != null) return apiDecision;

            Class<?> ccClass = Reflect.forName("dev.ftb.mods.ftbchunks.data.ClaimedChunks").orElse(null);
            if (ccClass == null) return resolveUnknown("FTB Chunks", "provider is loaded but ClaimedChunks is unavailable");

            Object manager = getFTBChunksManager(ccClass);
            if (manager == null) return resolveUnknown("FTB Chunks", "claim manager lookup failed");

            ChunkPos chunkPos = new ChunkPos(pos);
            Optional<Object> claimOpt = probeInstance(manager, "getChunk", CHUNK_POS_PARAM, chunkPos);
            if (claimOpt == null) {
                claimOpt = probeInstance(manager, "getChunk", LEVEL_BLOCK_POS_PARAMS, level, pos);
            }
            Object claim;
            if (claimOpt != null) {
                if (claimOpt.isEmpty()) return true;
                claim = claimOpt.get();
            } else {
                Boolean claimed = probeBoolean(manager, "isWithinClaimedChunk", LEVEL_BLOCK_POS_PARAMS, level, pos);
                if (claimed == null) claimed = probeBoolean(manager, "isClaimed", CHUNK_POS_PARAM, chunkPos);
                if (claimed == null) return resolveUnknown("FTB Chunks", "claim lookup API is unavailable");
                if (!claimed) return true;
                return resolveUnknown("FTB Chunks", "claimed chunk owner lookup failed");
            }

            Object claimOwnerId = extractTeamIdFromClaim(claim);
            if (claimOwnerId == null) return resolveUnknown("FTB Chunks", "claimed chunk owner lookup failed");

            Object playerTeam = getFTBPlayerTeam(player);
            if (playerTeam == null) return resolveUnknown("FTB Chunks", "player team lookup failed");

            Object playerTeamId = firstInvoke(playerTeam, "getId", "getTeamId", "getShortName", "getName", "getOwner");
            if (playerTeamId == null) return resolveUnknown("FTB Chunks", "player team identity lookup failed");

            return claimOwnerId.equals(playerTeamId) || isFTBTeamAllied(playerTeam, claimOwnerId);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("{} FTB Chunks check error; treating result as unknown", TAG, e);
            return ProtectionFailurePolicy.permitsUnknown();
        }
    }

    /**
     * Uses the supported FTB Chunks API when available. The provider owns the
     * complete policy decision, including teams, allies, bypass permissions,
     * fake-player rules, and wilderness restrictions.
     */
    @Nullable
    private static Boolean checkFTBChunksPublicApi(ServerPlayer player, BlockPos pos) {
        Class<?> apiClass = Reflect.forName("dev.ftb.mods.ftbchunks.api.FTBChunksAPI").orElse(null);
        Class<?> protectionClass = Reflect.forName("dev.ftb.mods.ftbchunks.api.Protection").orElse(null);
        if (apiClass == null || protectionClass == null) return null;

        Object api = invokeStatic(apiClass, "api", NO_PARAMS);
        if (api == null) return null;
        if (Boolean.FALSE.equals(Reflect.invoke(api, "isManagerLoaded").orElse(null))) return null;

        Object manager = Reflect.invoke(api, "getManager").orElse(null);
        if (manager == null) return null;
        Object protection = Reflect.read(Reflect.getterHandle(protectionClass, "INTERACT_BLOCK"), null);
        if (protection == null) return null;

        Class<?>[] params = {Entity.class, InteractionHand.class, BlockPos.class, protectionClass, Entity.class};
        Object prevented = Reflect.invokeExact(manager, "shouldPreventInteraction", params,
                player, InteractionHand.MAIN_HAND, pos, protection, null).orElse(null);
        return prevented instanceof Boolean value ? !value : null;
    }

    @Nullable
    private static Object getFTBChunksManager(Class<?> ccClass) {
        Object manager = invokeStatic(ccClass, "get", NO_PARAMS);
        if (manager != null) return manager;
        manager = invokeStatic(ccClass, "instance", NO_PARAMS);
        if (manager != null) return manager;
        return Reflect.read(Reflect.getterHandle(ccClass, "INSTANCE"), null);
    }

    @Nullable
    private static Boolean probeBoolean(Object target, String name, Class<?>[] types, Object... args) {
        return Reflect.invokeExact(target, name, types, args).orElse(null) instanceof Boolean b ? b : null;
    }

    @Nullable
    private static Object extractTeamIdFromClaim(Object claim) {
        Object teamData = Reflect.invoke(claim, "getTeamData").orElse(null);
        if (teamData != null) {
            Object id = firstInvoke(teamData, "getId", "getTeamId", "getOwner");
            if (id != null) return id;
        }
        return firstInvoke(claim, "getTeamId", "getOwningTeamId");
    }

    @Nullable
    private static Object getFTBPlayerTeam(ServerPlayer player) {
        Object manager = Reflect.forName("dev.ftb.mods.ftbteams.api.FTBTeamsAPI")
                .map(c -> invokeStatic(c, "api", NO_PARAMS))
                .flatMap(api -> Reflect.<Object>invoke(api, "getManager"))
                .orElse(null);
        if (manager != null) {
            Object team = Reflect.invokeExact(manager, "getPlayerTeam", UUID_PARAM, player.getUUID()).orElse(null);
            if (team != null) return team;
        }

        Class<?> tmClass = Reflect.forName("dev.ftb.mods.ftbteams.data.TeamManager").orElse(null);
        if (tmClass != null) {
            Object team = invokeStatic(tmClass, "getPlayerTeam", UUID_PARAM, player.getUUID());
            if (team != null) return team;
        }

        if (manager != null) {
            for (String name : new String[]{"getTeamForPlayer", "getPlayerTeamForPlayer", "getTeam"}) {
                Object team = Reflect.invokeExact(manager, name, UUID_PARAM, player.getUUID()).orElse(null);
                if (team != null) return team;
                team = Reflect.invokeExact(manager, name, PLAYER_PARAM, player).orElse(null);
                if (team != null) return team;
            }
        }
        return null;
    }

    private static boolean isFTBTeamAllied(Object playerTeam, Object claimOwnerId) {
        for (String method : new String[]{"isAlly", "isAllied"}) {
            if (Reflect.invoke(playerTeam, method, claimOwnerId).orElse(null) instanceof Boolean b) return b;
        }
        return false;
    }

    // ── Cadmus ────────────────────────────────────────────────────

    private static boolean checkCadmus(ServerPlayer player, ServerLevel level, BlockPos pos) {
        try {
            Class<?> chClass = Reflect.forName("earth.terrarium.cadmus.common.claims.ClaimHandler").orElse(null);
            if (chClass == null) return resolveUnknown("Cadmus", "provider is loaded but ClaimHandler is unavailable");

            Optional<Object> claimOpt = probeStatic(chClass, "getClaim", LEVEL_BLOCK_POS_PARAMS, level, pos);
            if (claimOpt == null) {
                claimOpt = probeStatic(chClass, "getClaim", LEVEL_CHUNK_POS_PARAMS, level, new ChunkPos(pos));
            }
            if (claimOpt == null) {
                Object claimed = invokeStatic(chClass, "isClaimed", LEVEL_BLOCK_POS_PARAMS, level, pos);
                if (claimed instanceof Boolean b) return !b;
                return resolveUnknown("Cadmus", "claim lookup API is unavailable");
            }
            if (claimOpt.isEmpty()) return true;

            Object claimInfo = claimOpt.get();
            for (String getter : new String[]{"getOwner", "getOwnerId"}) {
                if (Reflect.invoke(claimInfo, getter).orElse(null) instanceof UUID ownerUuid
                        && player.getUUID().equals(ownerUuid)) {
                    return true;
                }
            }
            if (Reflect.invoke(claimInfo, "getOwnerName").orElse(null) instanceof String name
                    && name.equals(player.getGameProfile().getName())) {
                return true;
            }
            return resolveUnknown("Cadmus", "claimed chunk owner lookup failed");
        } catch (Exception e) {
            RsiCore.LOGGER.warn("{} Cadmus check error; treating result as unknown", TAG, e);
            return ProtectionFailurePolicy.permitsUnknown();
        }
    }

    static boolean resolveUnknown(String provider, String detail) {
        if (FAILURE_LOGS.allow(provider + ':' + detail)) {
            RsiCore.LOGGER.warn("{} {} protection lookup failed ({}); denying interaction because permission could not be verified",
                    TAG, provider, detail);
        }
        return ProtectionFailurePolicy.permitsUnknown();
    }
}
