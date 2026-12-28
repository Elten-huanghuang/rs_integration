package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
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
    public static final String ENTITY_ID_TAG = MobModelDollData.ENTITY_ID_TAG;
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

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        // 方块上的交互仍交给 BlockItem.useOn，只有主手对空使用才喂头顶的大鹅。
        if (hand == InteractionHand.MAIN_HAND && feedWorn(player, held)) {
            return InteractionResultHolder.sidedSuccess(held, level.isClientSide);
        }
        return InteractionResultHolder.pass(held);
    }

    @Override
    public boolean overrideStackedOnOther(ItemStack stack, Slot slot, ClickAction action, Player player) {
        // 走原版容器点击，服务端拿到的是菜单中真实的光标物品。
        return action == ClickAction.SECONDARY && CuriosAccess.isPresent()
                && DollCurioItem.isGooseSlot(slot) && feedWorn(player, stack);
    }

    private static boolean feedWorn(Player player, ItemStack stack) {
        if (stack.isEmpty() || !GooseService.wearing(player)) return false;
        ResourceLocation id = entityId(stack);
        if (id == null) return false;
        if (player.level().isClientSide) return true;
        if (!(player instanceof ServerPlayer serverPlayer)) return false;
        GooseService.FeedResult result = GooseService.feed(serverPlayer, stack);
        if (result == GooseService.FeedResult.REJECTED) return true;

        ServerLevel level = serverPlayer.serverLevel();
        boolean first = result == GooseService.FeedResult.FIRST;
        GooseRegistry.reactWorn(serverPlayer, id);
        level.sendParticles(first ? ParticleTypes.HAPPY_VILLAGER : ParticleTypes.HEART,
                player.getX(), player.getY() + player.getBbHeight() + 0.35, player.getZ(),
                first ? 8 : 4, 0.2, 0.12, 0.2, 0.02);
        if (first) {
            level.playSound(null, player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.65F, 1.2F);
        }
        level.playSound(null, player.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 0.75F, 1.05F);
        return true;
    }

    public static ItemStack create(ResourceLocation entityId) {
        ItemStack stack = new ItemStack(RsiItems.MOB_MODEL_DOLL.get());
        setEntityId(stack, entityId);
        return stack;
    }

    public static void setEntityId(ItemStack stack, ResourceLocation entityId) {
        if (isSupported(entityId)) MobModelDollData.setEntityId(stack, entityId);
        else stack.removeTagKey(MobModelDollData.ENTITY_ID_TAG);
    }

    /** Returns the raw preserved entity ID even if the source mod is currently absent. */
    @Nullable
    public static ResourceLocation rawEntityId(ItemStack stack) {
        return MobModelDollData.entityId(stack);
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
    }
}
