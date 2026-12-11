package com.huanghuang.rsintegration.reflection.contract;

import com.huanghuang.rsintegration.core.RsiCore;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 反射契约注册表叶节点，供各模组探针类注册契约而不反向依赖启动校验协调器。 */
public final class ContractRegistry {
    private static final List<ReflectionContract> CONTRACTS = new ArrayList<>();
    private static final Map<String, Field> TARGET_FIELDS = new LinkedHashMap<>();

    private ContractRegistry() {}

    public static void register(ReflectionContract contract) {
        CONTRACTS.add(contract);
    }

    public static void registerTarget(String contractDescription, Field targetField) {
        targetField.setAccessible(true);
        Field existing = TARGET_FIELDS.put(contractDescription, targetField);
        if (existing != null && existing != targetField) {
            RsiCore.LOGGER.warn(
                    "[RSI-Contract] Contract description collision: '{}' was already bound to {}, now overwritten by {}",
                    contractDescription, existing, targetField);
        }
    }

    public static void registerClass(String modId, Class<?> holder, String className,
                                     String fieldName, boolean required) {
        String description = modId + "." + className.substring(className.lastIndexOf('.') + 1);
        try {
            Field targetField = holder.getDeclaredField(fieldName);
            register(new ReflectionContract(modId, description, className, required));
            registerTarget(description, targetField);
        } catch (NoSuchFieldException e) {
            throw new RuntimeException(holder.getSimpleName() + " field not found: " + fieldName, e);
        }
    }

    public static void registerRequired(String modId, Class<?> holder, String... classAndFieldPairs) {
        for (int i = 0; i < classAndFieldPairs.length; i += 2) {
            registerClass(modId, holder, classAndFieldPairs[i], classAndFieldPairs[i + 1], true);
        }
    }

    public static List<ReflectionContract> contracts() {
        return Collections.unmodifiableList(CONTRACTS);
    }

    public static Map<String, Field> targetFields() {
        return Collections.unmodifiableMap(TARGET_FIELDS);
    }
}
