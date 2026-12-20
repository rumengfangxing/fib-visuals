package com.fibvisuals.loading;

import com.fibvisuals.scene.MenuPlayerRenderer;
import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.WallpaperRenderer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.util.Mth;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Stage 2 custom LoadingOverlay.
 * Uses a strict clamped-dt state machine so synchronous stalls inside fibOnFinish NEVER skip Dip-to-Black:
 *   LOADING         -> Wallpaper slideshow + progress UI (with built-in CN/EN fallback before lang pack mounts)
 *   DIP_TO_BLACK    -> 0.34s smooth fade to 100% opaque obsidian black (#080608) BEFORE calling fibOnFinish
 *   EXEC_FINISH     -> Runs fibOnFinish behind the already-presented 100% black curtain (hides 1-10s stall!)
 *   BLACK_HOLD      -> 0.14s base hold (+ up to 0.40s waiting for custom player skin) while 3D menu warms up
 *   FADE_FROM_BLACK -> 0.48s smoothstep reveal into the live 3D main menu, then detaches overlay
 */
public class FibLoadingOverlay extends LoadingOverlay {
    private static final String STAGE2_REVEAL_PROP = "fibvisuals.stage2.reveal";
    private static final long FADE_IN_MS = 450L;
    private static final float DIP_TO_BLACK_SEC = 0.34f;
    private static final float BLACK_HOLD_MIN_SEC = 0.14f;
    private static final float BLACK_HOLD_MAX_SKIN_WAIT_SEC = 0.54f;
    private static final float FADE_FROM_BLACK_SEC = 0.48f;
    private static final float MAX_FRAME_DT_SEC = 0.05f;
    private static final int BLACK_CURTAIN_RGB = 0x080608;

    private enum Phase {
        LOADING,
        DIP_TO_BLACK,
        EXEC_FINISH,
        BLACK_HOLD,
        FADE_FROM_BLACK,
        DONE
    }

    private final Minecraft fibMc;
    private final ReloadInstance fibReload;
    private final Consumer<Optional<Throwable>> fibOnFinish;
    private final boolean fibFadeIn;
    private final long openTimeMs;

    private Phase phase = Phase.LOADING;
    private float phaseElapsedSec = 0.0f;
    private long lastFrameNanos = System.nanoTime();
    private float smoothProgress = 0.0f;
    private boolean stage1Revealed = false;
    private boolean finishExecuted = false;
    private int renderedFrames = 0;

    public FibLoadingOverlay(Minecraft mc, ReloadInstance reload, Consumer<Optional<Throwable>> onFinish, boolean fadeIn) {
        super(mc, reload, onFinish, fadeIn);
        this.fibMc = mc;
        this.fibReload = reload;
        this.fibOnFinish = onFinish;
        this.fibFadeIn = fadeIn;
        this.openTimeMs = Util.getMillis();
        // Start async custom skin fetch early in Stage 2 so the real skin is ready before the black curtain lifts
        MenuPlayerRenderer.preloadLocalPlayerSkin();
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

    private static float smoothstep(float u) {
        float c = Mth.clamp(u, 0.0f, 1.0f);
        return c * c * (3.0f - 2.0f * c);
    }

    private float computeClampedDt() {
        long nowNanos = System.nanoTime();
        float dt = (nowNanos - lastFrameNanos) / 1_000_000_000.0f;
        lastFrameNanos = nowNanos;
        if (dt < 0.0f || Float.isNaN(dt)) {
            return 0.016f;
        }
        return Math.min(MAX_FRAME_DT_SEC, dt);
    }

    private void executeOnFinishSafely(int w, int h) {
        if (finishExecuted) {
            return;
        }
        finishExecuted = true;
        Screen beforeFinish = fibMc.screen;
        try {
            fibReload.checkExceptions();
            fibOnFinish.accept(Optional.empty());
        } catch (Throwable t) {
            fibOnFinish.accept(Optional.of(t));
        }
        // Only re-init if fibOnFinish did not already replace & initialize the screen
        if (fibMc.screen != null && fibMc.screen == beforeFinish) {
            fibMc.screen.init(fibMc, w, h);
        }
        // Discard synchronous stall elapsed inside fibOnFinish so post-finish black hold & reveal are never skipped
        lastFrameNanos = System.nanoTime();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int w = fibMc.getWindow().getGuiScaledWidth();
        int h = fibMc.getWindow().getGuiScaledHeight();
        long now = Util.getMillis();
        float dt = computeClampedDt();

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
            // Refresh GUI dimensions in case reveal maximized the window on this frame
            w = fibMc.getWindow().getGuiScaledWidth();
            h = fibMc.getWindow().getGuiScaledHeight();
        }

        theme.ensureLoaded(fibMc);
        float fadeInAlpha = fibFadeIn ? Mth.clamp((now - openTimeMs) / (float) FADE_IN_MS, 0.0f, 1.0f) : 1.0f;

        switch (phase) {
            case LOADING -> {
                renderLoadingBackdropAndUi(g, w, h, mouseX, mouseY, now, theme, fadeInAlpha);
                if (fibReload.isDone() && renderedFrames >= 1) {
                    phase = Phase.DIP_TO_BLACK;
                    phaseElapsedSec = 0.0f;
                }
            }
            case DIP_TO_BLACK -> {
                // Phase 1: Wallpaper stays visible while obsidian black curtain smoothly fades in (0 -> 1)
                phaseElapsedSec += dt;
                float u = phaseElapsedSec / DIP_TO_BLACK_SEC;
                renderLoadingBackdropAndUi(g, w, h, mouseX, mouseY, now, theme, fadeInAlpha);
                drawBlackCurtain(g, w, h, smoothstep(u));
                if (u >= 1.0f) {
                    // Present a full 100% opaque black frame before running synchronous fibOnFinish on the next frame
                    phase = Phase.EXEC_FINISH;
                    phaseElapsedSec = 0.0f;
                }
            }
            case EXEC_FINISH -> {
                // Screen is already 100% black on front buffer; run fibOnFinish invisibly behind the curtain
                drawBlackCurtain(g, w, h, 1.0f);
                executeOnFinishSafely(w, h);
                phase = Phase.BLACK_HOLD;
                phaseElapsedSec = 0.0f;
            }
            case BLACK_HOLD -> {
                // Phase 2: Silently warm up FibTitleScreen 3D scene behind 100% black; wait briefly for custom skin
                phaseElapsedSec += dt;
                if (fibMc.screen != null) {
                    fibMc.screen.render(g, mouseX, mouseY, partialTick);
                }
                drawBlackCurtain(g, w, h, 1.0f);
                boolean skinReady = MenuPlayerRenderer.isCustomSkinReady();
                boolean holdComplete = phaseElapsedSec >= BLACK_HOLD_MIN_SEC
                        && (skinReady || phaseElapsedSec >= BLACK_HOLD_MAX_SKIN_WAIT_SEC);
                if (holdComplete) {
                    phase = Phase.FADE_FROM_BLACK;
                    phaseElapsedSec = 0.0f;
                }
            }
            case FADE_FROM_BLACK -> {
                // Phase 3: Black curtain smoothly fades out (1 -> 0) to reveal live main menu with zero double-exposure
                phaseElapsedSec += dt;
                if (fibMc.screen != null) {
                    fibMc.screen.render(g, mouseX, mouseY, partialTick);
                }
                float revealU = phaseElapsedSec / FADE_FROM_BLACK_SEC;
                float blackAlpha = 1.0f - smoothstep(revealU);
                if (blackAlpha > 0.004f) {
                    drawBlackCurtain(g, w, h, blackAlpha);
                }
                if (revealU >= 1.0f) {
                    phase = Phase.DONE;
                    revealStage2WindowIfPending();
                    fibMc.setOverlay(null);
                }
            }
            case DONE -> {
                if (fibMc.screen != null) {
                    fibMc.screen.render(g, mouseX, mouseY, partialTick);
                }
                fibMc.setOverlay(null);
            }
        }

        renderedFrames++;
    }

    private void renderLoadingBackdropAndUi(
            GuiGraphics g, int w, int h, int mouseX, int mouseY, long now, FibThemeConfig theme, float overlayAlpha
    ) {
        WallpaperRenderer.get().render(g, w, h, mouseX, mouseY, overlayAlpha);

        float rawProgress = Mth.clamp(fibReload.getActualProgress(), 0.0f, 1.0f);
        smoothProgress = Mth.lerp(0.18f, smoothProgress, rawProgress);

        Font font = fibMc.font;
        int accent = WallpaperRenderer.withAlpha(theme.getAccentColor(), overlayAlpha);
        int white = WallpaperRenderer.withAlpha(0xFFF4F1F2, overlayAlpha);
        int muted = WallpaperRenderer.withAlpha(0xFFD0C8CC, overlayAlpha * 0.92f);

        // Center brand wordmark
        String title = theme.getBrandTitle();
        float titleScale = Math.max(1.5f, Math.min(2.6f, w / 340.0f));
        int titleY = (int) (h * 0.40f);
        g.pose().pushPose();
        g.pose().translate(w / 2.0f, titleY, 0.0f);
        g.pose().scale(titleScale, titleScale, 1.0f);
        int tw = font.width(title);
        g.drawString(font, title, -tw / 2, 0, white, true);
        g.pose().popPose();

        // Subtitle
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

        // Status readout + percentage (with early CN/EN fallback before lang pack is mounted)
        String statusKey = smoothProgress < 0.35f
                ? "fibvisuals.loading.status.init"
                : (smoothProgress < 0.85f ? "fibvisuals.loading.status.resources" : "fibvisuals.loading.status.finalize");
        String status = resolveStatusText(statusKey);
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
    }

    private String resolveStatusText(String key) {
        String translated = Component.translatable(key).getString();
        if (!translated.equals(key)) {
            return translated;
        }
        String lang = (fibMc.options != null && fibMc.options.languageCode != null)
                ? fibMc.options.languageCode.toLowerCase(Locale.ROOT)
                : "";
        boolean isChinese = lang.startsWith("zh");
        return switch (key) {
            case "fibvisuals.loading.status.init" -> isChinese ? "正在挂载隔离区协议" : "MOUNTING QUARANTINE MODULES";
            case "fibvisuals.loading.status.resources" -> isChinese ? "正在解密资源档案" : "DECRYPTING RESOURCE ARCHIVES";
            case "fibvisuals.loading.status.finalize" -> isChinese ? "正在建立终端链接" : "ESTABLISHING TERMINAL LINK";
            default -> isChinese ? "正在初始化系统" : "INITIALIZING SYSTEM";
        };
    }

    private static void drawBlackCurtain(GuiGraphics g, int w, int h, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255.0f)));
        if (a <= 0) return;
        g.fill(0, 0, w, h, (a << 24) | BLACK_CURTAIN_RGB);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
