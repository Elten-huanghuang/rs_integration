package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.common.crafting.conditions.IConditionSerializer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/** 解析配方、进度时使用本轮数据包的标签，不能读取尚未替换的旧世界标签。 */
record LovinCondition(int food, boolean boss, boolean quests) implements ICondition {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "lovin_active");

    @Override public ResourceLocation getID() { return ID; }

    @Override public boolean test(IContext context) {
        if (context == IContext.TAGS_INVALID) return false;
        int registered = LovinGate.availableFoods();
        var tag = context.getTag(LovinGate.MAGGOTS);
        int tagged = LovinGate.mask(id -> tag.stream().anyMatch(holder ->
                id.equals(ForgeRegistries.ITEMS.getKey(holder.value()))));
        return LovinGate.allowed(LovinConfig.enabled(), ModList.get().isLoaded("yuusha"), registered, tagged)
                && hasFood(registered)
                && (!boss || LovinGate.boss()) && (!quests || LovinGate.quests());
    }

    boolean hasFood(int available) {
        return switch (food) {
            case -1 -> true;
            case -2 -> (available & LovinFood.ORDINARY) != 0;
            case -3 -> (available & LovinFood.ORDINARY) != 0 && (available & LovinFood.COSMIC) != 0;
            case -4 -> (available & LovinFood.ALL) == LovinFood.ALL;
            default -> food >= 0 && food < LovinFood.IDS.size() && (available & (1 << food)) != 0;
        };
    }

    static final class Serializer implements IConditionSerializer<LovinCondition> {
        @Override public ResourceLocation getID() { return ID; }
        @Override public LovinCondition read(JsonObject json) {
            return new LovinCondition(GsonHelper.getAsInt(json, "food", -1),
                    GsonHelper.getAsBoolean(json, "boss", false), GsonHelper.getAsBoolean(json, "quests", false));
        }
        @Override public void write(JsonObject json, LovinCondition value) {
            if (value.food != -1) json.addProperty("food", value.food);
            if (value.boss) json.addProperty("boss", true);
            if (value.quests) json.addProperty("quests", true);
        }
    }
}
