package com.fibvisuals.mixin;

import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.WallpaperRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla dirt loading backgrounds with the unified FIB dynamic wallpaper.
 */
@Mixin(Screen.class)
public abstract class ScreenDirtBackgroundMixin {
    @Shadow
    public int width;

    @Shadow
    public int height;

    @Inject(method = "renderDirtBackground", at = @At("HEAD"), cancellable = true)
    private void fibvisuals$replaceDirtBackground(GuiGraphics guiGraphics, CallbackInfo ci) {
        FibThemeConfig theme = FibThemeConfig.get();
        if (!theme.isEnableCustomDirtBackground()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        theme.ensureLoaded(mc);
        WallpaperRenderer.get().render(guiGraphics, this.width, this.height, this.width * 0.5f, this.height * 0.5f, 1.0f);
        ci.cancel();
    }
}
