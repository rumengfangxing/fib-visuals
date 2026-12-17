package com.fibvisuals.theme;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Shared continuous-time dynamic wallpaper renderer used by:
 * Stage 2 (FibLoadingOverlay), Dirt-Screen replacement, and Stage 3 (FibTitleScreen).
 * Keeping a single time/particle state guarantees zero-cut visual continuity.
 */
public final class WallpaperRenderer {
    private static final WallpaperRenderer INSTANCE = new WallpaperRenderer();

    private final long startNanos = System.nanoTime();
    private final Map<ResourceLocation, Boolean> textureExistsCache = new HashMap<>();

    private Spore[] spores = new Spore[0];
    private float smoothMouseX = 0.0f;
    private float smoothMouseY = 0.0f;

    private static final class Spore {
        float x, y;
        float speedX, speedY;
        float size;
        float alpha;
        boolean crimson;
    }

    private WallpaperRenderer() {
        initSpores(48);
    }

    public static WallpaperRenderer get() {
        return INSTANCE;
    }

    public void invalidateCache() {
        textureExistsCache.clear();
    }

    public float elapsedSeconds() {
        return (System.nanoTime() - startNanos) / 1_000_000_000.0f;
    }

    public void render(GuiGraphics g, int width, int height, float mouseX, float mouseY, float overlayAlpha) {
        Minecraft mc = Minecraft.getInstance();
        FibThemeConfig theme = FibThemeConfig.get();
        theme.ensureLoaded(mc);

        if (spores.length != theme.getSporeCount()) {
            initSpores(theme.getSporeCount());
        }

        float t = elapsedSeconds();
        float targetNx = width > 0 ? (mouseX / width - 0.5f) : 0f;
        float targetNy = height > 0 ? (mouseY / height - 0.5f) : 0f;
        smoothMouseX += (targetNx - smoothMouseX) * 0.06f;
        smoothMouseY += (targetNy - smoothMouseY) * 0.06f;

        // 1. Base charcoal-black backdrop
        int bg = withAlpha(theme.getBackgroundColor(), overlayAlpha);
        g.fill(0, 0, width, height, bg);

        // 2. Dynamic wallpaper: sequence mode or parallax layers (with procedural fallback)
        boolean drewTexture = false;
        ResourceManager rm = mc.getResourceManager();
        if ("sequence".equalsIgnoreCase(theme.getWallpaperMode()) && theme.getSequenceFrameCount() > 0) {
            int frameIdx = ((int) (t * theme.getSequenceFps())) % theme.getSequenceFrameCount();
            ResourceLocation frameLoc = ResourceLocation.tryParse(theme.getSequencePrefix() + String.format("%03d.png", frameIdx));
            if (frameLoc != null && textureExists(rm, frameLoc)) {
                drawFullCover(g, frameLoc, width, height, 0f, 0f, overlayAlpha);
                drewTexture = true;
            }
        } else {
            List<FibThemeConfig.WallpaperLayer> layers = theme.getLayers();
            for (FibThemeConfig.WallpaperLayer layer : layers) {
                if (textureExists(rm, layer.texture())) {
                    float ox = (-smoothMouseX * width * layer.parallax()) + (float) Math.sin(t * 0.18f) * (width * 0.006f);
                    float oy = (-smoothMouseY * height * layer.parallax()) + (float) Math.cos(t * 0.14f) * (height * 0.005f);
                    drawFullCover(g, layer.texture(), width, height, ox, oy, layer.alpha() * overlayAlpha);
                    drewTexture = true;
                }
            }
        }

        if (!drewTexture) {
            renderProceduralBackdrop(g, width, height, t, theme.getAccentColor(), overlayAlpha);
        }

        // 3. Subtle dark scrim for crisp UI legibility
        int topScrim = withAlpha(0xFF0A0709, 0.42f * overlayAlpha);
        int botScrim = withAlpha(0xFF060405, 0.72f * overlayAlpha);
        g.fillGradient(0, 0, width, height, topScrim, botScrim);

        // 4. Floating fungal spores / film dust particles
        renderSpores(g, width, height, t, theme.getAccentColor(), overlayAlpha);

        // 5. Subtle horizontal CRT/terminal scanlines
        float scanA = theme.getScanlineAlpha() * overlayAlpha;
        if (scanA > 0.005f) {
            int scanColor = withAlpha(0xFF000000, scanA);
            for (int y = 0; y < height; y += 3) {
                g.fill(0, y, width, y + 1, scanColor);
            }
        }

        // 6. Framing vignette bars
        int edgeColor = withAlpha(0xFF050304, 0.55f * overlayAlpha);
        g.fill(0, 0, 12, height, edgeColor);
        g.fill(width - 12, 0, width, height, edgeColor);
    }

    private void renderProceduralBackdrop(GuiGraphics g, int width, int height, float t, int accentRgb, float alpha) {
        // Atmospheric crimson breathing glow from lower-center
        float pulse = 0.07f + 0.04f * (float) Math.sin(t * 0.9f);
        int glow = withAlpha(accentRgb, pulse * alpha);
        int clear = withAlpha(accentRgb, 0.0f);
        g.fillGradient(0, (int) (height * 0.35f), width, height, clear, glow);

        // Slow drifting vertical quarantine light bands
        float bandOffset = (t * 14f) % (width + 240);
        int bandColor = withAlpha(0xFF2B1216, 0.14f * alpha);
        for (int i = 0; i < 3; i++) {
            int bx = (int) ((bandOffset + i * (width / 3f)) % (width + 200)) - 100;
            g.fill(bx, 0, bx + 48, height, bandColor);
        }

        // Subtle horizon grid lines evoking a tactical quarantine terminal
        int gridColor = withAlpha(0xFF4A181D, 0.16f * alpha);
        int step = Math.max(48, width / 16);
        for (int x = 0; x < width; x += step) {
            g.fill(x, 0, x + 1, height, gridColor);
        }
        int hStep = Math.max(40, height / 9);
        for (int y = 0; y < height; y += hStep) {
            g.fill(0, y, width, y + 1, gridColor);
        }
    }

    private void renderSpores(GuiGraphics g, int width, int height, float t, int accentRgb, float overlayAlpha) {
        for (Spore s : spores) {
            float px = (s.x + t * s.speedX + (float) Math.sin(t * 0.6f + s.y * 10f) * 0.008f) % 1.0f;
            float py = (s.y + t * s.speedY) % 1.0f;
            if (px < 0f) px += 1.0f;
            if (py < 0f) py += 1.0f;

            int sx = (int) (px * width);
            int sy = (int) (py * height);
            int sz = Math.max(1, Math.round(s.size));
            float flicker = 0.72f + 0.28f * (float) Math.sin(t * 2.4f + s.x * 31.0f);
            int rgb = s.crimson ? accentRgb : 0xFFE6DFE2;
            int col = withAlpha(rgb, s.alpha * flicker * overlayAlpha);
            g.fill(sx, sy, sx + sz, sy + sz, col);
        }
    }

    private void drawFullCover(GuiGraphics g, ResourceLocation tex, int width, int height, float offsetX, float offsetY, float alpha) {
        int pad = 28;
        int drawX = (int) offsetX - pad;
        int drawY = (int) offsetY - pad;
        int drawW = width + pad * 2;
        int drawH = height + pad * 2;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, Math.max(0f, Math.min(1f, alpha)));
        g.blit(tex, drawX, drawY, 0, 0, drawW, drawH, drawW, drawH);
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private boolean textureExists(ResourceManager rm, ResourceLocation loc) {
        return textureExistsCache.computeIfAbsent(loc, key -> rm.getResource(key).isPresent());
    }

    private void initSpores(int count) {
        Random rnd = new Random(0xF1B2026L);
        spores = new Spore[Math.max(0, count)];
        for (int i = 0; i < spores.length; i++) {
            Spore s = new Spore();
            s.x = rnd.nextFloat();
            s.y = rnd.nextFloat();
            s.speedX = (rnd.nextFloat() - 0.45f) * 0.012f;
            s.speedY = -0.008f - rnd.nextFloat() * 0.018f;
            s.size = rnd.nextFloat() > 0.78f ? 2.2f : 1.1f;
            s.alpha = 0.16f + rnd.nextFloat() * 0.42f;
            s.crimson = rnd.nextFloat() > 0.68f;
            spores[i] = s;
        }
    }

    public static int withAlpha(int argb, float alphaFactor) {
        int baseA = (argb >>> 24) & 0xFF;
        if (baseA == 0) baseA = 0xFF;
        int a = Math.max(0, Math.min(255, Math.round(baseA * alphaFactor)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }
}
