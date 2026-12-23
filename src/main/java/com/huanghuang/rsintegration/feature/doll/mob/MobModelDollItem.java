package com.huanghuang.rsintegration.feature.doll.mob;

import com.huanghuang.rsintegration.feature.doll.GooseService;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Consumer;

/** A single collected entity model. Placeable on a display pedestal or fed directly to a Goose Doll. */
public final class MobModelDollItem extends BlockItem {
    public static final String ENTITY_ID_TAG = "EntityId";
    private static volatile Consumer<Consumer<IClientItemExtensions>> clientExtensionInitializer = c -> {};

    public MobModelDollItem(Block block) {
        super(block, new Properties());
    }

    public static void registerClientExtensionInitializer(
            Consumer<Consumer<IClientItemExtensions>> initializer) {
        if (initializer != null) clientExtensionInitializer = initializer;
    }

    @Override
    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
        clientExtensionInitializer.accept(consumer);
    }

    public static ItemStack create(ResourceLocation entityId) {
        ItemStack stack = new ItemStack(com.huanghuang.rsintegration.core.RsiItems.MOB_MODEL_DOLL.get());
        setEntityId(stack, entityId);
        return stack;
    }

    public static void setEntityId(ItemStack stack, ResourceLocation entityId) {
        if (isSupported(entityId)) stack.getOrCreateTag().putString(ENTITY_ID_TAG, entityId.toString());
        else stack.removeTagKey(ENTITY_ID_TAG);
    }

    /** Returns the raw preserved entity ID even if the source mod is currently absent. */
    @Nullable
    public static ResourceLocation rawEntityId(ItemStack stack) {
        if (!stack.hasTag() || !stack.getTag().contains(ENTITY_ID_TAG, 8)) return null;
        return ResourceLocation.tryParse(stack.getTag().getString(ENTITY_ID_TAG));
    }

    @Nullable
    public static ResourceLocation entityId(ItemStack stack) {
        ResourceLocation id = rawEntityId(stack);
        return id != null && isSupported(id) ? id : null;
    }

    /** Compatibility-friendly name for callers that treat the NBT value as an entity type id. */
    @Nullable
    public static ResourceLocation typeId(ItemStack stack) {
        return entityId(stack);
    }

    public static boolean isSupported(ResourceLocation id) {
        if (id == null || !ForgeRegistries.ENTITY_TYPES.containsKey(id)) return false;
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        return GooseService.isCollectibleType(type, id);
    }

    @Override
    public Component getName(ItemStack stack) {
        ResourceLocation id = entityId(stack);
        if (id == null) {
            ResourceLocation raw = rawEntityId(stack);
            return raw == null ? Component.translatable("item.rs_integration.mob_model_doll")
                    : Component.translatable("item.rs_integration.mob_model_doll.named", Component.literal(raw.toString()));
        }
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        return Component.translatable("item.rs_integration.mob_model_doll.named",
                type == null ? Component.literal(id.toString()) : Component.translatable(type.getDescriptionId()));
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        ResourceLocation id = entityId(stack);
        if (id == null) {
            ResourceLocation raw = rawEntityId(stack);
            tooltip.add((raw == null
                    ? Component.translatable("item.rs_integration.mob_model_doll.missing")
                    : Component.translatable("item.rs_integration.mob_model_doll.missing_id", raw.toString()))
                    .withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("item.rs_integration.mob_model_doll.help")
                .withStyle(ChatFormatting.GRAY));
    }
}
