package com.huanghuang.rsintegration.storage.rs;

/** 已知 RS SavedData 的实际校验写入回执，仅正常关闭恢复使用。 */
public interface PatternVerifiedSave {
    void rsi$requirePatternSave();
    boolean rsi$patternSaveVerified();
}
