package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.google.gson.JsonElement;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import dev.ftb.mods.ftbquests.integration.item_filtering.ItemMatchingSystem;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 展示候选只用来查找配方；物品和 NBT 是否符合任务由 FTB 决定。 */
public final class QuestTaskIngredient extends Ingredient implements IngredientMatcher.AuthoritativePredicate {
    private final Predicate<ItemStack> matcher;
    @Nullable
    private final Set<Item> candidateItemTypes;

    QuestTaskIngredient(Predicate<ItemStack> matcher, List<ItemStack> candidates) {
        this(matcher, candidates, null);
    }

    QuestTaskIngredient(Predicate<ItemStack> matcher, List<ItemStack> candidates,
                        @Nullable Set<Item> candidateItemTypes) {
        super(candidates.stream().map(stack -> new ItemValue(stack.copyWithCount(1))));
        this.matcher = matcher;
        this.candidateItemTypes = candidateItemTypes == null ? null : Set.copyOf(candidateItemTypes);
    }

    /** 普通单物品任务只可能匹配配置物品这一种类型；过滤器任务必须全量扫描。 */
    static QuestTaskIngredient forTask(ItemTask task, List<ItemStack> candidates) {
        ItemStack configured = task.getItemStack();
        Set<Item> types = !configured.isEmpty() && !ItemMatchingSystem.INSTANCE.isItemFilter(configured)
                ? Set.of(configured.getItem()) : null;
        return new QuestTaskIngredient(task, candidates, types);
    }

    @Override
    @Nullable
    public Set<Item> candidateItemTypes() {
        return candidateItemTypes;
    }

    static List<ItemStack> displayItems(ItemStack configured, boolean clientDisplay,
                                        Supplier<List<ItemStack>> clientItems) {
        // FTB 的过滤器展示缓存需要客户端创造模式物品栏，不能在服务端查询。
        return clientDisplay ? clientItems.get() : List.of(configured);
    }

    static List<ItemStack> matchingCandidates(ItemStack configured, Predicate<ItemStack> matcher,
                                              Stream<StackKey> probes) {
        List<ItemStack> candidates = probes.map(StackKey::toStack)
                .filter(stack -> !stack.isEmpty() && matcher.test(stack)).toList();
        return candidates.isEmpty() ? List.of(configured) : candidates;
    }

    @Override
    public boolean test(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty() && matcher.test(stack);
    }

    @Override
    public JsonElement toJson() {
        // 相同展示物品的任务可能有不同匹配规则，不能通过展示序列化来合并需求。
        throw new UnsupportedOperationException("FTB quest task predicates are not recipe ingredients");
    }
}
