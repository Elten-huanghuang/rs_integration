package com.huanghuang.rsintegration.mixin.ftbquests;

import com.huanghuang.rsintegration.feature.ftbquests.FtbQuestObjectId;
import com.huanghuang.rsintegration.mods.emi.EmiCustomCategories;
import com.huanghuang.rsintegration.util.ModIds;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.ftb.mods.ftblibrary.ui.Button;
import dev.ftb.mods.ftbquests.client.gui.quests.TaskButton;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.fml.ModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** FTB 的消耗型任务不走配方查询，屏幕鼠标事件也拿不到任务 ID 和可提交状态。 */
@Mixin(value = TaskButton.class, remap = false)
public abstract class TaskButtonEmiMixin {
    @WrapOperation(method = "onClicked", at = @At(value = "INVOKE",
            target = "Ldev/ftb/mods/ftbquests/quest/task/Task;onButtonClicked(Ldev/ftb/mods/ftblibrary/ui/Button;Z)V"),
            remap = false, require = 0)
    private void rsi$openSubmission(Task task, Button button, boolean canSubmit, Operation<Void> original) {
        if (canSubmit && task instanceof ItemTask && !Screen.hasShiftDown()
                && !ModList.get().isLoaded(ModIds.JEI)
                && EmiCustomCategories.openSubmission(FtbQuestObjectId.getId(task.getQuest()), FtbQuestObjectId.getId(task))) {
            button.playClickSound();
            return;
        }
        original.call(task, button, canSubmit);
    }
}
