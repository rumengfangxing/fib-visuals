package com.fibvisuals.mixin;

import com.fibvisuals.loading.FibLoadingOverlay;
import com.fibvisuals.theme.FibThemeConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * Guaranteed Stage 2 takeover: intercepts vanilla LoadingOverlay#render directly
 * even if Forge/FML/Minecraft constructor bypassed setOverlay or early reflection fell back.
 */
@Mixin(LoadingOverlay.class)
public abstract class LoadingOverlayMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private ReloadInstance reload;

    @Shadow
    @Final
    private Consumer<Optional<Throwable>> onFinish;

    @Shadow
    @Final
    private boolean fadeIn;

    @Unique
    private FibLoadingOverlay fibvisuals$delegate;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void fibvisuals$overrideRender(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if ((Object) this instanceof FibLoadingOverlay) {
            return;
        }
        if (!FibThemeConfig.get().isEnableCustomLoadingOverlay()) {
            return;
        }
        if (this.fibvisuals$delegate == null) {
            this.fibvisuals$delegate = new FibLoadingOverlay(this.minecraft, this.reload, this.onFinish, this.fadeIn);
        }
        this.fibvisuals$delegate.render(guiGraphics, mouseX, mouseY, partialTick);
        ci.cancel();
    }
}
