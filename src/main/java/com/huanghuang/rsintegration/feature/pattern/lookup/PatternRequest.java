package com.huanghuang.rsintegration.feature.pattern.lookup;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;

import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageThreadGuard;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageSession;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

/** 服务端请求级只读点查。规划线程只能持有 PatternStamp 和已冻结的结果，不能持有本对象。 */
public final class PatternRequest {
    public enum Decision { HIT, MISS, UNKNOWN }
    private static final AtomicLong CONFIG_VERSION = new AtomicLong();
    private static boolean lastEnabled;
    private static final PatternRequest DISABLED_REQUEST = new PatternRequest(null, null, PatternStamp.DISABLED);
    @Nullable private final ServerPlayer player;
    @Nullable private final RefinedStorageSession session;
    private final PatternStamp stamp;
    private final Map<PatternTarget, Decision> decisions;
    private boolean stale;
    @Nullable private Thread activeSlice;

    private PatternRequest(@Nullable ServerPlayer player, @Nullable StorageSession storage, PatternStamp stamp) {
        this.player = player;
        this.session = storage instanceof RefinedStorageSession rs ? rs : null;
        this.stamp = stamp;
        this.decisions = stamp.mode() == PatternStamp.Mode.AUTHORIZED ? new HashMap<>() : Map.of();
    }

    public static boolean enabled() {
        try {
            return RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW != null
                    && RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    /** 开关变化使启用及关闭路径旧计划都失效；无关配置重载不污染默认热路径。 */
    public static synchronized boolean configChanged() {
        boolean next = enabled();
        if (next != lastEnabled) {
            lastEnabled = next;
            CONFIG_VERSION.incrementAndGet();
            return true;
        }
        return false;
    }

    /** 单次请求可用的原版空目录证明；不用于遍历、选择或查找样板。 */
    public boolean isKnownEmpty() {
        return !stale && enabled() && CONFIG_VERSION.get() == stamp.configVersion()
                && stamp.mode() == PatternStamp.Mode.AUTHORIZED && session != null && player != null
                && session.isPatternDirectoryKnownEmpty(player, stamp.version());
    }

    /** storage 必须来自本次规划已授权的 StorageSession，不能任意寻找另一个 RS 网络。 */
    public static PatternRequest open(ServerPlayer player, @Nullable StorageSession storage) {
        PatternStamp stamp = capture(player, storage);
        return stamp == PatternStamp.DISABLED ? DISABLED_REQUEST : new PatternRequest(player, storage, stamp);
    }

    private static PatternStamp capture(ServerPlayer player, @Nullable StorageSession storage) {
        if (!enabled()) return PatternStamp.DISABLED;
        StorageThreadGuard.requireServerThread(player);
        long config = CONFIG_VERSION.get();
        StorageReference reference = storage == null ? null : storage.reference();
        long version = storage instanceof RefinedStorageSession rs ? rs.patternVersion(player)
                : reference != null && ModIds.REFINED_STORAGE.equals(reference.backendId().value()) ? -1 : 0;
        PatternStamp.Mode mode = version > 0 ? PatternStamp.Mode.AUTHORIZED : version == 0 ? PatternStamp.Mode.UNAVAILABLE : PatternStamp.Mode.INDETERMINATE;
        return new PatternStamp(reference, player.getUUID(), mode, version, config);
    }

    public PatternStamp stamp() { return stamp; }

    /** freshStorage 必须由当前玩家与当前绑定重新解析；不能拿快照中的旧会话来确认。 */
    public static boolean isCurrent(ServerPlayer player, @Nullable StorageSession freshStorage, PatternStamp stamp) {
        Objects.requireNonNull(stamp, "stamp");
        return stamp.equals(capture(player, freshStorage));
    }

    /** 仅覆盖一次同步采集片；入口、出口必须配对，严禁跨 tick 持有。 */
    public void beginSlice() {
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED) return;
        if (activeSlice != null) throw new IllegalStateException("样板采集片不得重入");
        if (player == null || session == null) throw new StaleCaptureException();
        StorageThreadGuard.requireServerThread(player);
        if (!validateSlice()) throw new StaleCaptureException();
        activeSlice = Thread.currentThread();
    }

    /** 即使片内已经生成完毕，也必须先复核再允许返回，不得发布旧未命中的普通依赖图。 */
    public void endSlice() {
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED) return;
        if (activeSlice != Thread.currentThread()) throw new IllegalStateException("样板采集片所属线程不符");
        activeSlice = null;
        if (!validateSlice()) throw new StaleCaptureException();
    }

    private boolean configCurrent() {
        return enabled() && CONFIG_VERSION.get() == stamp.configVersion();
    }

    private boolean validateSlice() {
        if (stale || !configCurrent() || session == null || player == null
                || session.patternVersion(player) != stamp.version()) stale = true;
        return !stale;
    }

    public static final class StaleCaptureException extends CancellationException {
        public StaleCaptureException() { super("样板网络、权限、配置或目录已变化"); }
    }

    /** 只给净缺口汇总后的主线程队列调用；采集片/搜索不得进入原生计算。 */
    public NativePatternPreview preview(PatternTarget target, long amount) {
        if (activeSlice != null) throw new IllegalStateException("样板采集期间不得原生计算");
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED || session == null || player == null) {
            return NativePatternPreview.failure(NativePatternPreview.Status.UNSUPPORTED);
        }
        StorageThreadGuard.requireServerThread(player);
        if (stale || !configCurrent()) return NativePatternPreview.failure(NativePatternPreview.Status.STALE);
        if (amount <= 0 || amount > Integer.MAX_VALUE) {
            return NativePatternPreview.failure(NativePatternPreview.Status.UNSAFE_QUANTITY);
        }
        var stack = target.toStack();
        if (stack.isEmpty()) return NativePatternPreview.failure(NativePatternPreview.Status.UNSUPPORTED);
        var preview = session.previewPattern(player, stack, amount, stamp.version());
        if (!configCurrent()) {
            stale = true;
            return NativePatternPreview.failure(NativePatternPreview.Status.STALE, preview.calculationNanos());
        }
        if (preview.status() == NativePatternPreview.Status.STALE) stale = true;
        return preview;
    }

    @Nullable
    public Map<FrozenKey, Long> readStock(Set<FrozenKey> keys) {
        if (activeSlice != null) throw new IllegalStateException("样板采集期间不得核验原生外料");
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED || session == null || player == null
                || stale || !configCurrent()) return null;
        StorageThreadGuard.requireServerThread(player);
        var counts = session.readPatternStock(player, keys, stamp.version());
        return configCurrent() ? counts : null;
    }

    @Nullable
    public Map<FrozenKey, Long> simulateStock(Map<FrozenKey, Long> required) {
        if (activeSlice != null) throw new IllegalStateException("样板采集期间不得核验原生外料");
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED || session == null || player == null
                || stale || !configCurrent()) return null;
        StorageThreadGuard.requireServerThread(player);
        var counts = session.simulatePatternStock(player, required, stamp.version());
        return configCurrent() ? counts : null;
    }

    public Decision probe(@Nullable PatternTarget target) {
        if (target == null || stale || stamp.mode() != PatternStamp.Mode.AUTHORIZED || session == null || player == null) {
            return Decision.UNKNOWN;
        }
        Thread owner = activeSlice;
        if (owner == null) {
            StorageThreadGuard.requireServerThread(player);
        } else if (owner != Thread.currentThread()) {
            throw new IllegalStateException("样板采集片只能在原服务器线程使用");
        }
        Decision cached = decisions.get(target);
        // 已命中或确定未命中只在同一受控采集片内复用；出口会再次核验整片。
        if (owner != null && cached != null) return cached;
        if (!configCurrent()) {
            stale = true;
            return Decision.UNKNOWN;
        }
        if (cached != null) {
            if (session.patternVersion(player) != stamp.version()) {
                stale = true;
                return Decision.UNKNOWN;
            }
            return cached;
        }
        var stack = target.toStack();
        if (stack.isEmpty()) return Decision.UNKNOWN;
        Boolean present = session.probePattern(player, stack, stamp.version());
        if (!configCurrent()) {
            stale = true;
            return Decision.UNKNOWN;
        }
        if (present == null) {
            if (session.patternVersion(player) != stamp.version()) stale = true;
            return Decision.UNKNOWN;
        }
        Decision decision = present ? Decision.HIT : Decision.MISS;
        decisions.put(target, decision);
        return decision;
    }
}