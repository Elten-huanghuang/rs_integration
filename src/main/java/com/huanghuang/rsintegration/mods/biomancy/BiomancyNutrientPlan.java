package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.CraftNode.MachineState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/** 只对已冻结的一台机器和实物燃料做计算；不读取世界、库存或模组回调。 */
final class BiomancyNutrientPlan {
    private static final int MAX_STATES = 8_192;
    private static final int MAX_DEPTH = 256;

    private BiomancyNutrientPlan() {}

    record MachineStock(int amount, int capacity, int residentCount, int residentValue) {
        MachineStock {
            if (amount < 0 || capacity < amount || residentCount < 0 || residentValue < 0) {
                throw new IllegalArgumentException("无效的机器营养快照");
            }
        }
    }

    /** 上游按营养膏优先、备用燃料按效率排序冻结；同一实物身份只能出现一次。 */
    record Supply(StackKey key, long available, int value, int stackLimit) {
        Supply {
            Objects.requireNonNull(key, "燃料身份");
            if (available <= 0 || value <= 0 || stackLimit <= 0) {
                throw new IllegalArgumentException("无效的外部营养燃料快照");
            }
        }
    }

    record Fuel(StackKey key, int count, int value) {}

    record Run(int minimumStartingAmount, int residentUsed, List<Fuel> externalFuel, int remainingAmount) {
        Run {
            externalFuel = List.copyOf(externalFuel);
        }
    }

    record FrozenRun(UUID machine, int cost, int mainSlots, @Nullable StackKey resident,
                     Run nutrients) implements MachineState {}

    /** 仅接受同一台机器上仍可按原顺序兑现的整件燃料。 */
    static boolean canReplay(Run run, MachineStock current, int cost) {
        if (cost < 0 || current.amount() < run.minimumStartingAmount()) return false;
        if (current.amount() >= cost) return run.residentUsed() == 0 && run.externalFuel().isEmpty();
        if (current.residentCount() < run.residentUsed()
                || !run.externalFuel().isEmpty() && current.residentCount() != run.residentUsed()
                || run.residentUsed() > BiomancyFuelPolicy.absorbableItems(
                        current.capacity() - current.amount(), current.residentValue())) return false;
        int amount = current.amount() + run.residentUsed() * current.residentValue();
        for (Fuel fuel : run.externalFuel()) {
            if (fuel.count() > BiomancyFuelPolicy.absorbableItems(current.capacity() - amount, fuel.value())) {
                return false;
            }
            amount += fuel.count() * fuel.value();
        }
        return amount >= cost;
    }

    /** null 是供给不足；超限单独抛出，不能写成缺料。 */
    @Nullable
    static List<Run> freeze(MachineStock machine, List<Supply> sources, List<Integer> costPerRun) {
        if (costPerRun.size() > MAX_DEPTH || sources.size() > MAX_STATES) throw new Limit();
        if (sources.stream().map(Supply::key).distinct().count() != sources.size()) {
            throw new IllegalArgumentException("营养燃料库存身份重复");
        }
        if (costPerRun.stream().anyMatch(cost -> cost < 0)) throw new IllegalArgumentException("营养成本未冻结");
        if (costPerRun.stream().anyMatch(cost -> cost > machine.capacity())) return null;
        var search = new Search(machine, List.copyOf(sources), List.copyOf(costPerRun));
        return search.run(0, machine.amount(), machine.residentCount(), 0) ? List.copyOf(search.runs) : null;
    }

    static final class Limit extends RuntimeException {}

    private static final class Search {
        final MachineStock machine;
        final List<Supply> supplies;
        final List<Integer> costs;
        final long[] remaining;
        final List<Run> runs = new ArrayList<>();
        int work;

        Search(MachineStock machine, List<Supply> supplies, List<Integer> costs) {
            this.machine = machine;
            this.supplies = supplies;
            this.costs = costs;
            this.remaining = supplies.stream().mapToLong(Supply::available).toArray();
        }

        boolean run(int index, int amount, int resident, int depth) {
            if (index == costs.size()) return true;
            int used = amount < costs.get(index) ? Math.min(resident,
                    BiomancyFuelPolicy.absorbableItems(machine.capacity() - amount, machine.residentValue())) : 0;
            return fill(index, amount, amount + used * machine.residentValue(), resident - used,
                    used, 0, new ArrayList<>(), depth);
        }

        boolean fill(int index, int starting, int amount, int resident, int used, int firstSupply,
                     List<Fuel> current, int depth) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (++work > MAX_STATES || depth > MAX_DEPTH) throw new Limit();
            int cost = costs.get(index);
            if (amount >= cost) {
                runs.add(new Run(starting, used, current, amount - cost));
                if (run(index + 1, amount - cost, resident, depth + 1)) return true;
                runs.remove(runs.size() - 1);
                return false;
            }
            // 原槽还有实物时不能覆盖，外部燃料只在原槽腾空后才能放入。
            if (resident > 0) return false;
            for (int s = firstSupply; s < supplies.size(); s++) {
                if (++work > MAX_STATES) throw new Limit();
                Supply supply = supplies.get(s);
                int limit = (int) Math.min(remaining[s],
                        BiomancyFuelPolicy.absorbableItems(machine.capacity() - amount, supply.value()));
                int useful = BiomancyFuelPolicy.requiredItems(cost - amount, supply.value(), limit);
                for (int count = useful; count > 0; count--) {
                    remaining[s] -= count;
                    int mark = current.size();
                    for (int left = count; left > 0;) {
                        if (++work > MAX_STATES) throw new Limit();
                        int size = Math.min(left, supply.stackLimit());
                        current.add(new Fuel(supply.key(), size, supply.value()));
                        left -= size;
                    }
                    if (fill(index, starting, amount + count * supply.value(), 0, used, s + 1,
                            current, depth + 1)) return true;
                    current.subList(mark, current.size()).clear();
                    remaining[s] += count;
                }
            }
            return false;
        }
    }
}
