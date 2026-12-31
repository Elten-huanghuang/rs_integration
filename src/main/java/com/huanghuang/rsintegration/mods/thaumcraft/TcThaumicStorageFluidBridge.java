package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.util.ModIds;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeProxy;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import dev.tc4port.thaumcraft.api.aspect.AspectApi;
import dev.tc4port.thaumcraft.api.aspect.AspectDefinition;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 与 Thaumic Storage 源质流体的零编译链接协同桥接。
 *
 * <p>仅通过 Forge 流体注册表、{@link FluidStack} 与 RS 标准 {@link INetwork}
 * 读写 {@code thaumicstorage:<ns>_<path>} 静态流体与
 * {@code thaumicstorage:dynamic_essentia}（{@code {Aspect:"<ns>:<path>"}}）动态流体，
 * 换算比例为 {@code 1 mB == 1 essentia}。</p>
 */
public final class TcThaumicStorageFluidBridge {
    public static final ResourceLocation DYNAMIC_ESSENTIA_FLUID_ID =
            new ResourceLocation(ModIds.THAUMIC_STORAGE, "dynamic_essentia");
    public static final ResourceLocation INFUSION_PROVIDER_BLOCK_ENTITY_ID =
            new ResourceLocation(ModIds.THAUMIC_STORAGE, "infusion_provider");
    public static final String DYNAMIC_ASPECT_NBT_KEY = "Aspect";

    private static final String THAUMCRAFT_PREFIX = ModIds.THAUMCRAFT + "_";

    private TcThaumicStorageFluidBridge() {}

    public static boolean isEnabled() {
        ModList modList = ModList.get();
        if (modList == null
                || !modList.isLoaded(ModIds.REFINED_STORAGE)
                || !modList.isLoaded(ModIds.THAUMIC_STORAGE)) {
            return false;
        }
        return RSIntegrationConfig.COMMON_SPEC != null
                && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                && RSIntegrationConfig.ENABLE_THAUMIC_STORAGE_INTEROP != null
                && RSIntegrationConfig.ENABLE_THAUMIC_STORAGE_INTEROP.get();
    }

    /** 计算要素对应的 Thaumic Storage 静态源质流体注册名。 */
    public static ResourceLocation staticFluidId(ResourceLocation aspectId) {
        return new ResourceLocation(
                ModIds.THAUMIC_STORAGE,
                aspectId.getNamespace() + "_" + aspectId.getPath());
    }

    public static ResourceLocation staticFluidId(AspectId aspect) {
        return staticFluidId(aspect.value());
    }

    public static boolean isDynamicEssentiaFluid(@Nullable ResourceLocation fluidId) {
        return DYNAMIC_ESSENTIA_FLUID_ID.equals(fluidId);
    }

    /** 构造 Thaumic Storage 动态源质流体所需的最小 NBT 标签。 */
    public static CompoundTag dynamicAspectTag(ResourceLocation aspectId) {
        CompoundTag tag = new CompoundTag();
        tag.putString(DYNAMIC_ASPECT_NBT_KEY, aspectId.toString());
        return tag;
    }

    /**
     * 将 Thaumic Storage 流体注册名与 NBT 反解析为要素 {@link ResourceLocation}。
     *
     * <p>静态流体拒绝带非空 NBT；动态流体要求包含完整命名空间的 {@code Aspect} 字符串标签。</p>
     */
    @Nullable
    public static ResourceLocation aspectIdForFluid(@Nullable ResourceLocation fluidId,
                                                    @Nullable CompoundTag tag) {
        if (fluidId == null || !ModIds.THAUMIC_STORAGE.equals(fluidId.getNamespace())) {
            return null;
        }
        if (DYNAMIC_ESSENTIA_FLUID_ID.equals(fluidId)) {
            if (tag == null || !tag.contains(DYNAMIC_ASPECT_NBT_KEY, Tag.TAG_STRING)) {
                return null;
            }
            String raw = tag.getString(DYNAMIC_ASPECT_NBT_KEY);
            int colon = raw.indexOf(':');
            if (colon <= 0 || colon >= raw.length() - 1) {
                return null;
            }
            return ResourceLocation.tryParse(raw);
        }
        if (tag != null && !tag.isEmpty()) {
            return null;
        }
        String path = fluidId.getPath();
        if (path.startsWith(THAUMCRAFT_PREFIX) && path.length() > THAUMCRAFT_PREFIX.length()) {
            return ResourceLocation.tryParse(
                    ModIds.THAUMCRAFT + ":" + path.substring(THAUMCRAFT_PREFIX.length()));
        }
        int sep = path.indexOf('_');
        if (sep <= 0 || sep >= path.length() - 1) {
            return null;
        }
        return ResourceLocation.tryParse(path.substring(0, sep) + ":" + path.substring(sep + 1));
    }

    /** 判断指定方块实体是否为与当前 RS 网络相连的 Thaumic Storage 注魔供给器，用于去重。 */
    public static boolean isSameNetworkProvider(@Nullable BlockEntity blockEntity,
                                                @Nullable INetwork rsNetwork) {
        if (blockEntity == null || rsNetwork == null || !isEnabled()) return false;
        ResourceLocation beId = ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(blockEntity.getType());
        if (!INFUSION_PROVIDER_BLOCK_ENTITY_ID.equals(beId)) return false;
        if (blockEntity instanceof INetworkNodeProxy<?> proxy) {
            INetworkNode node = proxy.getNode();
            return node != null && node.getNetwork() == rsNetwork;
        }
        return false;
    }

    static boolean isSameNetworkProviderObject(@Nullable BlockEntity blockEntity,
                                               @Nullable Object rsNetwork) {
        return rsNetwork instanceof INetwork net && isSameNetworkProvider(blockEntity, net);
    }

    static Map<AspectId, Long> scanNetworkObject(@Nullable Object rsNetwork) {
        return rsNetwork instanceof INetwork net ? scanNetwork(net) : Map.of();
    }

    static int extractObject(@Nullable Object rsNetwork, @Nullable AspectId aspect,
                             int amount, boolean simulate) {
        return rsNetwork instanceof INetwork net ? extract(net, aspect, amount, simulate) : 0;
    }

    /** 构造指定要素的源质流体栈；优先静态流体，不存在时回退至动态源质流体。 */
    public static FluidStack stackFor(@Nullable AspectId aspect, int amount) {
        if (aspect == null || amount <= 0) return FluidStack.EMPTY;
        Fluid staticFluid = ForgeRegistries.FLUIDS.getValue(staticFluidId(aspect));
        if (staticFluid != null && staticFluid != Fluids.EMPTY) {
            return new FluidStack(staticFluid, amount);
        }
        Fluid dynamicFluid = ForgeRegistries.FLUIDS.getValue(DYNAMIC_ESSENTIA_FLUID_ID);
        if (dynamicFluid != null && dynamicFluid != Fluids.EMPTY) {
            return new FluidStack(dynamicFluid, amount, dynamicAspectTag(aspect.value()));
        }
        return FluidStack.EMPTY;
    }

    /** 扫描 RS 网络流体缓存中的全部 Thaumic Storage 源质流体（1 mB = 1 源质）。 */
    public static Map<AspectId, Long> scanNetwork(@Nullable INetwork network) {
        if (!isEnabled() || network == null || !network.canRun()
                || network.getFluidStorageCache() == null) {
            return Map.of();
        }
        Map<AspectId, Long> found = new LinkedHashMap<>();
        for (StackListEntry<FluidStack> entry : network.getFluidStorageCache().getList().getStacks()) {
            FluidStack stack = entry.getStack();
            if (stack == null || stack.isEmpty() || stack.getAmount() <= 0) continue;
            AspectId aspect = aspectForFluidStack(stack);
            if (aspect != null) {
                found.merge(aspect, (long) stack.getAmount(), SaturatingLongMath::add);
            }
        }
        return found.isEmpty() ? Map.of() : Collections.unmodifiableMap(found);
    }

    /**
     * 从 RS 网络流体存储抽取指定要素源质。
     *
     * <p>依次尝试静态流体与带精确 {@code Aspect} NBT 的动态流体，总扣减量不超过 {@code amount}。</p>
     */
    public static int extract(@Nullable INetwork network, @Nullable AspectId aspect,
                              int amount, boolean simulate) {
        if (!isEnabled() || network == null || !network.canRun()
                || aspect == null || amount <= 0) {
            return 0;
        }
        Action action = simulate ? Action.SIMULATE : Action.PERFORM;
        int extracted = 0;

        Fluid staticFluid = ForgeRegistries.FLUIDS.getValue(staticFluidId(aspect));
        if (staticFluid != null && staticFluid != Fluids.EMPTY) {
            FluidStack template = new FluidStack(staticFluid, amount);
            FluidStack taken = network.extractFluid(template, amount, action);
            if (taken != null && !taken.isEmpty()) {
                extracted += Math.min(amount, taken.getAmount());
            }
        }

        int remaining = amount - extracted;
        if (remaining > 0) {
            Fluid dynamicFluid = ForgeRegistries.FLUIDS.getValue(DYNAMIC_ESSENTIA_FLUID_ID);
            if (dynamicFluid != null && dynamicFluid != Fluids.EMPTY) {
                FluidStack template = new FluidStack(
                        dynamicFluid, remaining, dynamicAspectTag(aspect.value()));
                FluidStack taken = network.extractFluid(template, remaining, action);
                if (taken != null && !taken.isEmpty()) {
                    extracted += Math.min(remaining, taken.getAmount());
                }
            }
        }
        return extracted;
    }

    @Nullable
    private static AspectId aspectForFluidStack(FluidStack stack) {
        ResourceLocation fluidId = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
        if (fluidId == null || !ModIds.THAUMIC_STORAGE.equals(fluidId.getNamespace())) {
            return null;
        }
        CompoundTag tag = stack.getTag();
        if (!DYNAMIC_ESSENTIA_FLUID_ID.equals(fluidId) && (tag == null || tag.isEmpty())) {
            AspectId exact = matchRegisteredStaticAspect(fluidId);
            if (exact != null) return exact;
        }
        ResourceLocation parsed = aspectIdForFluid(fluidId, tag);
        if (parsed == null) return null;
        AspectId candidate = AspectId.of(parsed);
        return AspectApi.contains(candidate) ? candidate : null;
    }

    @Nullable
    private static AspectId matchRegisteredStaticAspect(ResourceLocation fluidId) {
        for (AspectDefinition def : AspectApi.definitions().values()) {
            if (fluidId.equals(staticFluidId(def.id()))) {
                return def.id();
            }
        }
        return null;
    }
}
