package com.huanghuang.rsintegration.registry;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;

import javax.annotation.Nullable;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Registered mod type for multi-block recipe classification and machine identity.
 *
 * <p>Delegate construction lives in {@code BatchDelegateRegistry} so this registry stays
 * free of execution and mod-specific dependencies.</p>
 */
public final class ModType {

    public enum PureProjectionAudit {
        UNAUDITED,
        SUPPORTED,
        CONDITIONAL,
        UNSUPPORTED
    }

    private static final Map<String, ModType> BY_ID = new LinkedHashMap<>();
    private static final Map<String, Function<Recipe<?>, ModType>> RECIPE_CLASSIFIERS =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Function<String, ModType>> CLASS_NAME_CLASSIFIERS =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Predicate<Recipe<?>>> RECIPE_EXCLUSIONS =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static volatile Supplier<? extends List<? extends String>> customGuiModsSupplier = List::of;

    private final String id;
    private volatile String[] recipePrefixes;
    private final String[] blockKeyKeywords;
    private final String[] blockKeyPrefixes;
    private final boolean virtual;
    private volatile boolean contextualInputs;
    private volatile String pureProjectionReason;
    private volatile PureProjectionAudit pureProjectionAudit = PureProjectionAudit.UNAUDITED;
    private volatile String pureProjectionAuditReason = "not audited for pure projection";

    private volatile String[][] jeiUidToFilter;
    private volatile String[][] jeiRecipePrefixes;
    private volatile String virtualJeiTooltipKey;

    public static final ModType GENERIC;
    public static final ModType FLUID_CONTAINER;
    public static final ModType CUSTOM_GUI;
    public static final ModType FARMINGFORBLOCKHEADS_MARKET;
    public static final ModType EXTERNAL_INTEGRATION;

    static {
        GENERIC = register("generic", new String[0], new String[0], new String[0]);
        GENERIC.confirmPureProjection("logical crafting has no external machine state");

        FLUID_CONTAINER = registerVirtual("fluid_container", new String[0]);
        FLUID_CONTAINER.confirmPureProjection("液体容器转换仅消耗账本材料并返回确定产物");
        FLUID_CONTAINER.virtualJeiTooltipKey = "gui.rs_integration.jei.fluid_container_craft";

        CUSTOM_GUI = register("custom_gui", new String[0], new String[0], new String[0]);
        CUSTOM_GUI.rejectPureProjection("custom GUI machine state is not represented in the DAG");

        FARMINGFORBLOCKHEADS_MARKET = register("farmingforblockheads",
                new String[0],
                new String[]{"market", "farmingforblockheads"},
                new String[]{"market"});
        FARMINGFORBLOCKHEADS_MARKET.confirmPureProjection(
                "market execution uses the standard material transaction and output capture");

        EXTERNAL_INTEGRATION = register(
                "integration_api",
                new String[0],
                new String[0],
                new String[]{"integration_api"});
        EXTERNAL_INTEGRATION.confirmPureProjection(
                "公共 API 机器由图节点内的标准 I/O 或自定义执行器完成");
    }

    private ModType(String id, String[] recipePrefixes, String[] blockKeyKeywords,
                    String[] blockKeyPrefixes, boolean virtual) {
        this.id = id;
        this.recipePrefixes = recipePrefixes;
        this.blockKeyKeywords = blockKeyKeywords;
        this.blockKeyPrefixes = blockKeyPrefixes;
        this.virtual = virtual;
    }

    public String id() { return id; }

    /** True for logical recipes that need no bound block or world interaction. */
    public boolean isVirtual() { return virtual; }

    @Nullable
    public String pureProjectionReason() { return pureProjectionReason; }

    public PureProjectionAudit pureProjectionAudit() { return pureProjectionAudit; }

    public String pureProjectionAuditReason() { return pureProjectionAuditReason; }

    public ModType confirmPureProjection(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason");
        if (pureProjectionAudit == PureProjectionAudit.UNSUPPORTED) {
            throw new IllegalStateException(id + " already rejects pure projection");
        }
        pureProjectionAuditReason = reason;
        pureProjectionAudit = PureProjectionAudit.SUPPORTED;
        return this;
    }

    public ModType rejectPureProjection(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason");
        pureProjectionReason = reason;
        pureProjectionAuditReason = reason;
        pureProjectionAudit = PureProjectionAudit.UNSUPPORTED;
        return this;
    }

    /** 机器上的实物会改变本次用料，递归采集和预览复用都必须检查现场。 */
    public ModType withContextualInputs() {
        contextualInputs = true;
        return this;
    }

    public boolean hasContextualInputs() {
        return contextualInputs;
    }

    public ModType allowDeterministicProjection(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason");
        if (pureProjectionAudit == PureProjectionAudit.SUPPORTED) {
            throw new IllegalStateException(id + " already confirms pure projection");
        }
        pureProjectionReason = reason;
        pureProjectionAuditReason = reason;
        pureProjectionAudit = PureProjectionAudit.CONDITIONAL;
        return this;
    }

    public static void confirmReviewedPureProjection(Collection<String> reviewedTypeIds,
                                                     String reason) {
        Objects.requireNonNull(reviewedTypeIds, "reviewedTypeIds");
        for (ModType type : BY_ID.values()) {
            if (type.pureProjectionAudit == PureProjectionAudit.UNAUDITED
                    && reviewedTypeIds.contains(type.id)) {
                type.confirmPureProjection(reason);
            }
        }
    }

    public static ModType register(String id, String[] recipePrefixes,
                                   String[] blockKeyKeywords,
                                   String[] blockKeyPrefixes) {
        ModType type = new ModType(id, recipePrefixes, blockKeyKeywords, blockKeyPrefixes, false);
        BY_ID.put(id, type);
        return type;
    }

    public static ModType registerVirtual(String id, String[] recipePrefixes) {
        ModType type = new ModType(id, recipePrefixes, new String[0], new String[0], true);
        BY_ID.put(id, type);
        return type;
    }

    public static void setRecipePrefixes(String id, String... recipePrefixes) {
        ModType mt = byId(id);
        if (mt == GENERIC) return;
        mt.recipePrefixes = recipePrefixes == null ? new String[0] : recipePrefixes;
    }

    public static void registerRecipeClassifier(String key, Function<Recipe<?>, ModType> classifier) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(classifier, "classifier");
        RECIPE_CLASSIFIERS.put(key, classifier);
    }

    public static void registerClassClassifier(String key, Function<String, ModType> classifier) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(classifier, "classifier");
        CLASS_NAME_CLASSIFIERS.put(key, classifier);
    }

    /** 注册配方排除规则：命中的配方跳过前缀归类，返回 null。 */
    public static void registerRecipeExclusion(String key, Predicate<Recipe<?>> predicate) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(predicate, "predicate");
        RECIPE_EXCLUSIONS.put(key, predicate);
    }

    public static void setCustomGuiModsSupplier(Supplier<? extends List<? extends String>> supplier) {
        customGuiModsSupplier = supplier == null ? List::of : supplier;
    }

    public static Collection<ModType> values() {
        return Collections.unmodifiableCollection(BY_ID.values());
    }

    public static ModType byId(String id) {
        return BY_ID.getOrDefault(id, GENERIC);
    }

    @Nullable
    public static ModType findById(String id) {
        return BY_ID.get(id);
    }

    public static void configureJei(String id, @Nullable String[][] jeiUidToFilter,
                                    @Nullable String[][] jeiRecipePrefixes) {
        configureJei(id, jeiUidToFilter, jeiRecipePrefixes, null);
    }

    public static void configureJei(String id, @Nullable String[][] jeiUidToFilter,
                                    @Nullable String[][] jeiRecipePrefixes,
                                    @Nullable String virtualJeiTooltipKey) {
        ModType mt = byId(id);
        if (mt == GENERIC) return;
        mt.jeiUidToFilter = jeiUidToFilter;
        mt.jeiRecipePrefixes = jeiRecipePrefixes;
        if (virtualJeiTooltipKey != null) {
            mt.virtualJeiTooltipKey = virtualJeiTooltipKey;
        }
    }

    @Nullable
    public String virtualJeiTooltipKey() { return virtualJeiTooltipKey; }

    @Nullable
    public static String filterForJeiUid(String uid) {
        for (ModType mt : BY_ID.values()) {
            String[][] uids = mt.jeiUidToFilter;
            if (uids != null) {
                for (String[] pair : uids) {
                    if (pair[0].equals(uid)) return pair.length >= 2 ? pair[1] : mt.id;
                }
            }
        }
        return null;
    }

    @Nullable
    public static ModType findByRecipeClass(String className) {
        ModType best = null;
        int bestLen = 0;
        for (ModType mt : BY_ID.values()) {
            String[][] prefixes = mt.jeiRecipePrefixes;
            if (prefixes != null) {
                for (String[] pair : prefixes) {
                    String prefix = pair[0];
                    if (className.startsWith(prefix) && prefix.length() > bestLen) {
                        best = mt;
                        bestLen = prefix.length();
                    }
                }
            }
        }
        return best;
    }

    @Nullable
    public static String filterForRecipeClass(String className) {
        String best = null;
        int bestLen = 0;
        for (ModType mt : BY_ID.values()) {
            String[][] prefixes = mt.jeiRecipePrefixes;
            if (prefixes != null) {
                for (String[] pair : prefixes) {
                    String prefix = pair[0];
                    if (className.startsWith(prefix) && prefix.length() > bestLen) {
                        best = pair.length >= 2 ? pair[1] : mt.id;
                        bestLen = prefix.length();
                    }
                }
            }
        }
        return best;
    }

    @Nullable
    public static ModType classifyRecipe(Recipe<?> recipe) {
        synchronized (RECIPE_CLASSIFIERS) {
            for (Function<Recipe<?>, ModType> classifier : RECIPE_CLASSIFIERS.values()) {
                try {
                    ModType matched = classifier.apply(recipe);
                    if (matched != null) return matched;
                } catch (RuntimeException e) {
                    RsiCore.LOGGER.warn("Unable to classify recipe {}", recipe.getId(), e);
                }
            }
        }
        synchronized (RECIPE_EXCLUSIONS) {
            for (Predicate<Recipe<?>> exclusion : RECIPE_EXCLUSIONS.values()) {
                try {
                    if (exclusion.test(recipe)) return null;
                } catch (RuntimeException e) {
                    RsiCore.LOGGER.warn("Unable to evaluate recipe exclusion {}", recipe.getId(), e);
                }
            }
        }
        String cn = recipe.getClass().getName();
        if (recipe instanceof SmithingTransformRecipe
                || recipe instanceof SmithingTrimRecipe) {
            return byId("smithing");
        }

        ModType classRouted = classifyRecipeClass(cn);
        if (classRouted != null) return classRouted;

        ModType best = null;
        int bestLen = 0;
        for (ModType mt : BY_ID.values()) {
            if (mt == GENERIC) continue;
            for (String prefix : mt.recipePrefixes) {
                if (cn.startsWith(prefix) && prefix.length() >= bestLen) {
                    best = mt;
                    bestLen = prefix.length();
                }
            }
        }
        return best;
    }

    @Nullable
    public static ModType classifyRecipeClass(String className) {
        if (className == null) return null;
        synchronized (CLASS_NAME_CLASSIFIERS) {
            for (Function<String, ModType> classifier : CLASS_NAME_CLASSIFIERS.values()) {
                ModType matched = classifier.apply(className);
                if (matched != null) return matched;
            }
        }
        return null;
    }

    @Nullable
    public static ModType fromBlockKey(@Nullable String blockKey) {
        if (blockKey == null) return null;
        String lower = blockKey.toLowerCase(Locale.ROOT);

        ModType best = null;
        int bestLen = 0;
        for (ModType mt : BY_ID.values()) {
            if (mt == GENERIC) continue;
            for (String prefix : mt.blockKeyPrefixes) {
                String prefixed = prefix.toLowerCase(Locale.ROOT) + "||";
                if (lower.startsWith(prefixed) && prefixed.length() > bestLen) {
                    best = mt;
                    bestLen = prefixed.length();
                }
            }
        }
        if (best != null) return best;

        best = null;
        bestLen = 0;
        for (ModType mt : BY_ID.values()) {
            if (mt == GENERIC) continue;
            for (String kw : mt.blockKeyKeywords) {
                String kwLower = kw.toLowerCase(Locale.ROOT);
                if (containsSegment(lower, kwLower) && kwLower.length() > bestLen) {
                    best = mt;
                    bestLen = kwLower.length();
                }
            }
            String idLower = mt.id().toLowerCase(Locale.ROOT);
            if (containsSegment(lower, idLower) && idLower.length() > bestLen) {
                best = mt;
                bestLen = idLower.length();
            }
        }
        if (best != null) return best;

        List<? extends String> customMods = customGuiModsSupplier.get();
        if (customMods != null) {
            for (String modId : customMods) {
                if (containsSegment(lower, modId.toLowerCase(Locale.ROOT))) return byId("custom_gui");
            }
        }
        return null;
    }

    private static boolean containsSegment(String lower, String segment) {
        int idx = lower.indexOf(segment);
        while (idx >= 0) {
            char leftChar = idx == 0 ? 0 : lower.charAt(idx - 1);
            boolean leftOk = idx == 0 || leftChar == '.' || leftChar == '_' || leftChar == '|';
            int end = idx + segment.length();
            char rightChar = end == lower.length() ? 0 : lower.charAt(end);
            boolean rightOk = end == lower.length() || rightChar == '.' || rightChar == '_' || rightChar == '|';
            if (leftOk && rightOk) return true;
            idx = lower.indexOf(segment, idx + 1);
        }
        return false;
    }

    @Override
    public String toString() { return id; }
}
