package com.huanghuang.rsintegration.crafting.plan;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Selects the unresolved raw-material leaves shown by the plan material bill. */
public final class MissingMaterialBookmarkList {
    private MissingMaterialBookmarkList() {}

    public static List<ItemStack> from(PlanResponse plan) {
        if (plan.outcome().incomplete()) return List.of();
        return plan.materials().entrySet().stream()
                .filter(entry -> entry.getValue().missingCount() > 0)
                .map(entry -> entry.getKey().stack(1))
                .toList();
    }

    /** Every concrete item exposed by the missing list, including diagnostic-only items. */
    public static List<ItemStack> bookmarkableItems(PlanResponse plan) {
        List<ItemStack> result = new ArrayList<>();
        for (TextEntry entry : textEntries(plan)) {
            if (!entry.bookmarkable()) continue;
            boolean duplicate = result.stream().anyMatch(existing ->
                    ItemStack.isSameItemSameTags(existing, entry.bookmark()));
            if (!duplicate) result.add(entry.bookmark().copyWithCount(1));
        }
        return List.copyOf(result);
    }

    /** 从原始预览读取独立的缺料诊断，避免把补足后的库存缺口重新显示出来。 */
    static List<Component> unitemizedShortages(PlanResponse preview) {
        if (preview.outcome().incomplete()) return List.of();
        List<Component> warnings = preview.modWarnings() == null ? List.of() : preview.modWarnings().stream()
                .filter(warning -> warning.getContents() instanceof TranslatableContents translated
                        && "rsi.cooler.fuel_shortage".equals(translated.getKey()))
                .distinct()
                .toList();
        if (!warnings.isEmpty() || preview.outcome() != PlanOutcome.MISSING_INPUTS
                || !textEntries(preview).isEmpty()) return warnings;
        return List.of(preview.diagnostics().stream()
                .filter(diagnostic -> diagnostic.code() == IntegrationDiagnosticCode.NBT_MISMATCH
                        || diagnostic.code() == IntegrationDiagnosticCode.MISSING_MATERIALS)
                .findFirst()
                .map(IntegrationDiagnostic::clientMessage)
                .orElseGet(() -> Component.translatable(IntegrationDiagnosticCode.MISSING_MATERIALS.translationKey())));
    }

    /** Resolve plain missing diagnostics into localized, individually bookmarkable labels. */
    public static List<TextEntry> textEntries(PlanResponse plan) {
        if (plan.outcome().incomplete()) return List.of();
        List<ItemStack> candidates = from(plan);
        List<TextEntry> result = new ArrayList<>();
        Set<Integer> usedCandidates = new HashSet<>();
        List<String> missing = plan.missing() == null ? List.of() : plan.missing();
        Map<String, Boolean> satisfied = missing.isEmpty() ? Map.of() : satisfiedMaterialDiagnostics(plan);

        for (String raw : missing) {
            String label = raw == null ? "" : raw.trim();
            if (satisfied.getOrDefault(normalize(label), false)) continue;
            Match match = resolve(label, candidates, usedCandidates);
            if (match == null) {
                if (!label.isEmpty()) result.add(new TextEntry(label, ItemStack.EMPTY, 0));
                continue;
            }
            // A diagnostic may resolve to a registered item that is not part
            // of this plan's shortage bill. Keep it bookmarkable, but do not
            // mark a real candidate as consumed.
            if (match.index() >= 0) {
                usedCandidates.add(match.index());
            }
            ItemStack stack = match.stack().copyWithCount(1);
            PlanResponse.Availability availability = plan.availability(stack);
            long shortage = availability == null ? 1L
                    : Math.max(1, availability.missingCount());
            result.add(new TextEntry(stack.getHoverName().getString(), stack, shortage));
        }

        // The resolver's diagnostic list is intentionally compact and can be
        // empty when the material bill itself is what discovered the shortage
        // (for example, a direct terminal preview or a partially supplied
        // alternative).  The material bill is authoritative for the concrete
        // item/count pair, so append every shortage that was not represented by
        // a diagnostic entry.  This keeps the warning complete without
        // reintroducing duplicate rows for the same shortage.
        for (int i = 0; i < candidates.size(); i++) {
            if (usedCandidates.contains(i)) continue;
            ItemStack stack = candidates.get(i);
            PlanResponse.Availability availability = plan.availability(stack);
            long shortage = availability == null ? 1L
                    : Math.max(1, availability.missingCount());
            result.add(new TextEntry(stack.getHoverName().getString(),
                    stack.copyWithCount(1), shortage));
        }
        return List.copyOf(result);
    }

    private static Match resolve(String raw, List<ItemStack> candidates,
                                 Set<Integer> usedCandidates) {
        String normalized = normalize(raw);
        int hintStart = raw.indexOf(" \u00a7");
        String identity = hintStart >= 0 ? raw.substring(0, hintStart) : raw;
        ResourceLocation id = ResourceLocation.tryParse(normalize(identity));
        if (id != null) {
            var item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR) {
                for (int i = 0; i < candidates.size(); i++) {
                    if (!usedCandidates.contains(i) && candidates.get(i).getItem() == item) {
                        return new Match(i, candidates.get(i));
                    }
                }
                return new Match(-1, new ItemStack(item));
            }
        }

        int containedMatch = -1;
        for (int i = 0; i < candidates.size(); i++) {
            if (usedCandidates.contains(i)) continue;
            ItemStack candidate = candidates.get(i);
            String name = normalize(candidate.getHoverName().getString());
            ResourceLocation candidateId = ForgeRegistries.ITEMS.getKey(candidate.getItem());
            String idText = candidateId == null ? "" : candidateId.toString();
            if (normalized.equals(name) || normalized.equals(idText)) {
                return new Match(i, candidate);
            }
            if (!name.isEmpty() && normalized.contains(name)) {
                if (containedMatch >= 0) return null;
                containedMatch = i;
            }
        }
        if (containedMatch >= 0) return new Match(containedMatch, candidates.get(containedMatch));
        return null;
    }

    /** 库存补足后，旧快照里的物品名称诊断不能继续把这一项显示为缺 1 个。 */
    private static Map<String, Boolean> satisfiedMaterialDiagnostics(PlanResponse plan) {
        Map<String, Boolean> satisfied = new HashMap<>();
        for (var entry : plan.materials().entrySet()) {
            ItemStack stack = entry.getKey().stack(1);
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
            boolean enough = entry.getValue().missingCount() == 0;
            satisfied.merge(normalize(stack.getHoverName().getString()), enough, (left, right) -> left && right);
            if (id != null) satisfied.merge(id.toString(), enough, (left, right) -> left && right);
        }
        return satisfied;
    }

    private static String normalize(String value) {
        String stripped = ChatFormatting.stripFormatting(value);
        return (stripped == null ? "" : stripped.trim()).toLowerCase(Locale.ROOT);
    }

    public record TextEntry(String label, ItemStack bookmark, long missingCount) {
        public TextEntry {
            label = label == null ? "" : label;
            bookmark = bookmark == null ? ItemStack.EMPTY : bookmark.copyWithCount(1);
            missingCount = Math.max(0L, missingCount);
        }

        public boolean bookmarkable() {
            return !bookmark.isEmpty();
        }
    }

    private record Match(int index, ItemStack stack) {}
}
