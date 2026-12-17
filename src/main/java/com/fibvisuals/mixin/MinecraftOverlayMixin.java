package com.fibvisuals.mixin;

import com.fibvisuals.loading.FibLoadingOverlay;
import com.fibvisuals.theme.FibThemeConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.Overlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Guarantees Stage 2 (FibLoadingOverlay) runs even when FML earlyWindowControl = false
 * or during F3+T resource reloads.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftOverlayMixin {
    @ModifyVariable(method = "setOverlay", at = @At("HEAD"), argsOnly = true)
    private Overlay fibvisuals$replaceLoadingOverlay(Overlay overlay) {
        if (overlay instanceof LoadingOverlay loading
                && !(overlay instanceof FibLoadingOverlay)
                && FibThemeConfig.get().isEnableCustomLoadingOverlay()) {
            LoadingOverlayAccessor acc = (LoadingOverlayAccessor) loading;
            return new FibLoadingOverlay(
                    (Minecraft) (Object) this,
                    acc.fibvisuals$getReload(),
                    acc.fibvisuals$getOnFinish(),
                    acc.fibvisuals$isFadeIn()
            );
        }
        return overlay;
    }
}
