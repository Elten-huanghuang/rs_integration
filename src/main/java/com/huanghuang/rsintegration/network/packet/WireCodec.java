package com.huanghuang.rsintegration.network.packet;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Composable, zero-reflection wire codec combinators over {@link FriendlyByteBuf}.
 * Guarantees exact byte-for-byte parity with hand-written {@code encode}/{@code decode} methods.
 */
public interface WireCodec<T> {
    void encode(T value, FriendlyByteBuf buf);

    T decode(FriendlyByteBuf buf);

    WireCodec<Integer> VAR_INT = of((v, b) -> b.writeVarInt(v), FriendlyByteBuf::readVarInt);
    WireCodec<Long> VAR_LONG = of((v, b) -> b.writeVarLong(v), FriendlyByteBuf::readVarLong);
    WireCodec<Boolean> BOOL = of((v, b) -> b.writeBoolean(v), FriendlyByteBuf::readBoolean);
    WireCodec<UUID> UUID = of((v, b) -> b.writeUUID(v), FriendlyByteBuf::readUUID);
    WireCodec<ResourceLocation> RESOURCE_LOCATION =
            of((v, b) -> b.writeResourceLocation(v), FriendlyByteBuf::readResourceLocation);
    WireCodec<BlockPos> BLOCK_POS = of((v, b) -> b.writeBlockPos(v), FriendlyByteBuf::readBlockPos);
    WireCodec<ItemStack> ITEM_STACK = of((v, b) -> b.writeItem(v), FriendlyByteBuf::readItem);

    static <T> WireCodec<T> of(BiConsumer<T, FriendlyByteBuf> encoder, Function<FriendlyByteBuf, T> decoder) {
        return new WireCodec<>() {
            @Override public void encode(T value, FriendlyByteBuf buf) { encoder.accept(value, buf); }
            @Override public T decode(FriendlyByteBuf buf) { return decoder.apply(buf); }
        };
    }

    static <T> WireCodec<T> unit(T singleton) {
        return of((v, b) -> {}, b -> singleton);
    }

    static WireCodec<String> utf(int maxLength) {
        return of((v, b) -> b.writeUtf(v, maxLength), b -> b.readUtf(maxLength));
    }

    static <E extends Enum<E>> WireCodec<E> enumOf(Class<E> type) {
        return of((v, b) -> b.writeEnum(v), b -> b.readEnum(type));
    }

    default WireCodec<T> nullable() {
        return of(
                (v, b) -> { b.writeBoolean(v != null); if (v != null) encode(v, b); },
                b -> b.readBoolean() ? decode(b) : null);
    }

    default WireCodec<List<T>> list(int maxSize) {
        return of(
                (list, b) -> {
                    if (list.size() > maxSize) throw new IllegalArgumentException("list exceeds max " + maxSize);
                    b.writeVarInt(list.size());
                    for (T item : list) encode(item, b);
                },
                b -> {
                    int size = b.readVarInt();
                    if (size < 0 || size > maxSize) throw new IllegalArgumentException("invalid list size " + size);
                    List<T> result = new ArrayList<>(size);
                    for (int i = 0; i < size; i++) result.add(decode(b));
                    return List.copyOf(result);
                });
    }

    default <R> WireCodec<R> xmap(Function<T, R> to, Function<R, T> from) {
        return of((v, b) -> encode(from.apply(v), b), b -> to.apply(decode(b)));
    }

    static <A, B, R> WireCodec<R> composite(
            WireCodec<A> ca, Function<R, A> fa,
            WireCodec<B> cb, Function<R, B> fb,
            BiFunction<A, B, R> ctor) {
        return of(
                (v, b) -> { ca.encode(fa.apply(v), b); cb.encode(fb.apply(v), b); },
                b -> ctor.apply(ca.decode(b), cb.decode(b)));
    }

    @FunctionalInterface
    interface TriFunction<A, B, C, R> { R apply(A a, B b, C c); }

    @FunctionalInterface
    interface QuadFunction<A, B, C, D, R> { R apply(A a, B b, C c, D d); }

    @FunctionalInterface
    interface PentaFunction<A, B, C, D, E, R> { R apply(A a, B b, C c, D d, E e); }

    static <A, B, C, R> WireCodec<R> composite(
            WireCodec<A> ca, Function<R, A> fa,
            WireCodec<B> cb, Function<R, B> fb,
            WireCodec<C> cc, Function<R, C> fc,
            TriFunction<A, B, C, R> ctor) {
        return of(
                (v, b) -> { ca.encode(fa.apply(v), b); cb.encode(fb.apply(v), b); cc.encode(fc.apply(v), b); },
                b -> ctor.apply(ca.decode(b), cb.decode(b), cc.decode(b)));
    }

    static <A, B, C, D, R> WireCodec<R> composite(
            WireCodec<A> ca, Function<R, A> fa,
            WireCodec<B> cb, Function<R, B> fb,
            WireCodec<C> cc, Function<R, C> fc,
            WireCodec<D> cd, Function<R, D> fd,
            QuadFunction<A, B, C, D, R> ctor) {
        return of(
                (v, b) -> {
                    ca.encode(fa.apply(v), b); cb.encode(fb.apply(v), b);
                    cc.encode(fc.apply(v), b); cd.encode(fd.apply(v), b);
                },
                b -> ctor.apply(ca.decode(b), cb.decode(b), cc.decode(b), cd.decode(b)));
    }

    static <A, B, C, D, E, R> WireCodec<R> composite(
            WireCodec<A> ca, Function<R, A> fa,
            WireCodec<B> cb, Function<R, B> fb,
            WireCodec<C> cc, Function<R, C> fc,
            WireCodec<D> cd, Function<R, D> fd,
            WireCodec<E> ce, Function<R, E> fe,
            PentaFunction<A, B, C, D, E, R> ctor) {
        return of(
                (v, b) -> {
                    ca.encode(fa.apply(v), b); cb.encode(fb.apply(v), b);
                    cc.encode(fc.apply(v), b); cd.encode(fd.apply(v), b);
                    ce.encode(fe.apply(v), b);
                },
                b -> ctor.apply(ca.decode(b), cb.decode(b), cc.decode(b), cd.decode(b), ce.decode(b)));
    }
}
