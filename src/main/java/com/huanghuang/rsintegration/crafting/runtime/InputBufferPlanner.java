package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;

import java.util.List;

/** 保留旧入口委托，实际规划逻辑收口在 {@link InputBufferContract}。 */
public final class InputBufferPlanner {
    private InputBufferPlanner() {}

    public static InputBufferPlan plan(int requestedOperations, int configuredCapacity,
                                       List<InputBufferContract.InputSlot> inputSpecs,
                                       List<OutputContract.Port> outputSpecs) {
        return InputBufferContract.plan(requestedOperations, configuredCapacity, inputSpecs, outputSpecs);
    }
}
