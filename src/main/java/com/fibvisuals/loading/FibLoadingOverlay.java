package com.fibvisuals.loading;

import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.WallpaperRenderer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.util.Mth;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Stage 2 custom LoadingOverlay.
 * Smoothly fades from Stage 1's dark film-grain backdrop into the live WallpaperRenderer,
 * and crossfades seamlessly into FibTitleScreen (3D scene or 2D wallpaper) with zero cut.
 */
public class FibLoadingOverlay extends LoadingOverlay {
    private static final String STAGE2_REVEAL_PROP = "fibvisuals.stage2.reveal";
    private static final long FADE_IN_MS = 450L;
    private static final long FADE_OUT_MS = 520L;

    private final Minecraft fibMc;
    private final ReloadInstance fibReload;
    private final Consumer<Optional<Throwable>> fibOnFinish;
    private final boolean fibFadeIn;
    private final long openTimeMs;

    private long fadeOutStartMs = -1L;
    private float smoothProgress = 0.0f;
    private boolean stage1Revealed = false;
    private int renderedFrames = 0;

    public FibLoadingOverlay(Minecraft mc, ReloadInstance reload, Consumer<Optional<Throwable>> onFinish, boolean fadeIn) {
        super(mc, reload, onFinish, fadeIn);
        this.fibMc = mc;
        this.fibReload = reload;
        this.fibOnFinish = onFinish;
        this.fibFadeIn = fadeIn;
        this.openTimeMs = Util.getMillis();
    }

    private void revealStage2WindowIfPending() {
        if (stage1Revealed) {
            return;
        }
        stage1Revealed = true;
        Object hook = System.getProperties().remove(STAGE2_REVEAL_PROP);
        if (hook instanceof Runnable r) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int w = fibMc.getWindow().getGuiScaledWidth();
        int h = fibMc.getWindow().getGuiScaledHeight();
        long now = Util.getMillis();

        FibThemeConfig theme = FibThemeConfig.get();
        if (!theme.isEnableCustomLoadingOverlay()) {
            revealStage2WindowIfPending();
            super.render(g, mouseX, mouseY, partialTick);
            return;
        }

        // Reveal the hidden Minecraft window on frame 2, right after frame 1 has been swapped to the front buffer,
        // so the transition from the 60 FPS AWT splash to Stage 2 has zero blank/frozen frames.
        if (!stage1Revealed && renderedFrames >= 1) {
            revealStage2WindowIfPending();
        }

        theme.ensureLoaded(fibMc);

        if (fibReload.isDone() && fadeOutStartMs == -1L) {
            fadeOutStartMs = now;
            try {
                fibReload.checkExceptions();
                fibOnFinish.accept(Optional.empty());
            } catch (Throwable t) {
                fibOnFinish.accept(Optional.of(t));
            }
            if (fibMc.screen != null) {
                fibMc.screen.init(fibMc, w, h);
            }
        }

        float fadeInAlpha = fibFadeIn ? Mth.clamp((now - openTimeMs) / (float) FADE_IN_MS, 0.0f, 1.0f) : 1.0f;
        float fadeOutAlpha = fadeOutStartMs >= 0L ? 1.0f - Mth.clamp((now - fadeOutStartMs) / (float) FADE_OUT_MS, 0.0f, 1.0f) : 1.0f;
        float overlayAlpha = Math.min(fadeInAlpha, fadeOutAlpha);

        // If fading out into a world/screen underneath, render the screen first
        if (fadeOutStartMs >= 0L && fibMc.screen != null) {
            fibMc.screen.render(g, mouseX, mouseY, partialTick);
        }

        // When fading into 2D FibTitleScreen, the screen underneath already renders the exact same live WallpaperRenderer.
        // When 3D menu scene is enabled, keep rendering WallpaperRenderer with overlayAlpha so the wallpaper crossfades smoothly into the 3D scene.
        boolean fadingInto2dFibTitle = fadeOutStartMs >= 0L
                && !theme.isEnable3dMenuScene()
                && fibMc.screen != null
                && fibMc.screen.getClass().getName().equals("com.fibvisuals.menu.FibTitleScreen");
        if (!fadingInto2dFibTitle) {
            WallpaperRenderer.get().render(g, w, h, mouseX, mouseY, overlayAlpha);
        }

        // Progress calculation
        float rawProgress = Mth.clamp(fibReload.getActualProgress(), 0.0f, 1.0f);
        smoothProgress = Mth.lerp(0.18f, smoothProgress, rawProgress);

        Font font = fibMc.font;
        int accent = WallpaperRenderer.withAlpha(theme.getAccentColor(), overlayAlpha);
        int white = WallpaperRenderer.withAlpha(0xFFF4F1F2, overlayAlpha);
        int muted = WallpaperRenderer.withAlpha(0xFFD0C8CC, overlayAlpha * 0.92f);

        // Center brand wordmark (with subtle drop shadow for crisp contrast over wallpapers)
        String title = theme.getBrandTitle();
        float titleScale = Math.max(1.5f, Math.min(2.6f, w / 340.0f));
        int titleY = (int) (h * 0.40f);
        g.pose().pushPose();
        g.pose().translate(w / 2.0f, titleY, 0.0f);
        g.pose().scale(titleScale, titleScale, 1.0f);
        int tw = font.width(title);
        g.drawString(font, title, -tw / 2, 0, white, true);
        g.pose().popPose();

        // Subtitle + crimson divider
        String subtitle = theme.getBrandSubtitle();
        int subY = titleY + (int) (13 * titleScale);
        int subW = font.width(subtitle);
        g.drawString(font, subtitle, (w - subW) / 2, subY, accent, true);

        // Hairline progress bar
        int barW = Math.min(360, (int) (w * 0.62f));
        int barH = 2;
        int barX = (w - barW) / 2;
        int barY = (int) (h * 0.78f);
        int trackColor = WallpaperRenderer.withAlpha(0xFF3A1519, overlayAlpha * 0.80f);
        g.fill(barX, barY, barX + barW, barY + barH, trackColor);
        g.fill(barX, barY, barX + Math.round(barW * smoothProgress), barY + barH, accent);

        // Status readout + percentage
        String statusKey = smoothProgress < 0.35f
                ? "fibvisuals.loading.status.init"
                : (smoothProgress < 0.85f ? "fibvisuals.loading.status.resources" : "fibvisuals.loading.status.finalize");
        String status = Component.translatable(statusKey).getString();
        String pct = Math.round(smoothProgress * 100f) + "%";
        g.drawString(font, status, barX, barY - 12, muted, true);
        g.drawString(font, pct, barX + barW - font.width(pct), barY - 12, accent, true);

        // Rotating lore tip from theme.json / DLC extensions
        List<String> tips = theme.getLoadingTips();
        if (!tips.isEmpty()) {
            int tipIdx = (int) ((now - openTimeMs) / 4800L) % tips.size();
            String tip = tips.get(tipIdx);
            int tipW = font.width(tip);
            g.drawString(font, tip, Math.max(16, (w - tipW) / 2), barY + 12, muted, true);
        }

        renderedFrames++;

        // Complete handoff
        if (fadeOutStartMs >= 0L && (now - fadeOutStartMs) >= FADE_OUT_MS) {
            revealStage2WindowIfPending();
            fibMc.setOverlay(null);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
