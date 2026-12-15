package com.huanghuang.rsintegration.mods.emi;

/** 为 RSI 自注册的原生 EMI 配方暴露原始配方/任务快照，供 EmiCraftButtonResolver 复用。 */
interface EmiBackedRecipe {
    Object rsi$sourceRecipe();
}
