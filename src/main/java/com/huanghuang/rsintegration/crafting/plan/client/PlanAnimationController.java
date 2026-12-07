package com.huanghuang.rsintegration.crafting.plan.client;

import net.minecraft.Util;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** 卡片错峰入场，未启动动画时直接展示最终状态。 */
@OnlyIn(Dist.CLIENT)
public final class PlanAnimationController {
    private static final long ENTRY_DURATION_MS = 300;
    private static final long STAGGER_DELAY_MS = 50;

    private long animationStartTime = -1;
    private int cardCount;

    /** Start or restart the animation for {@code cardCount} cards. */
    public void start(int cardCount) {
        this.animationStartTime = Util.getMillis();
        this.cardCount = Math.max(0, cardCount);
    }

    /** Reset the animation to its completed state. */
    public void reset() {
        this.animationStartTime = -1;
        this.cardCount = 0;
    }

    public float getProgress(int cardIndex) {
        if (animationStartTime < 0) return 1.0f;
        long elapsed = Util.getMillis() - animationStartTime;
        long cardStart = cardIndex * STAGGER_DELAY_MS;
        if (elapsed < cardStart) return 0.0f;
        float cardProgress = (float) (elapsed - cardStart) / (float) ENTRY_DURATION_MS;
        return Math.min(1.0f, cardProgress);
    }

    public int getSlideOffset(int cardIndex, int maxOffset) {
        float progress = getProgress(cardIndex);
        // Ease-out cubic: 1 - (1-t)^3
        float eased = 1.0f - (1.0f - progress) * (1.0f - progress) * (1.0f - progress);
        return (int) ((1.0f - eased) * maxOffset);
    }

    /** 仅在动画的前半段渐显。 */
    public float getAlpha(int cardIndex) {
        float progress = getProgress(cardIndex);
        return Math.min(1.0f, progress * 2.0f);
    }

    public boolean isActive() {
        return animationStartTime >= 0;
    }

    /** Returns true when all cards have completed their animations. */
    public boolean isFinished() {
        if (animationStartTime < 0) return true;
        return getProgress(Math.max(0, cardCount - 1)) >= 1.0f;
    }
}
