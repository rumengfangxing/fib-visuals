package com.fibvisuals.theme;

import com.fibvisuals.FibVisuals;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Shared continuous-time dynamic wallpaper renderer used by:
 * Stage 2 (FibLoadingOverlay), Dirt-Screen replacement, and Stage 3 (FibTitleScreen fallback).
 *
 * Supports frame-1 direct DynamicTexture loading (both PNG and JPEG) from:
 * 1. External hot-drop directory: config/fibvisuals/wallpapers/
 * 2. Bundled jar classpath (/assets/fibvisuals/textures/gui/wallpaper/loading_01..05.jpg)
 *    with ResourceManager fallback for resource-pack overrides.
 * Renders with true aspect-ratio object-fit: cover, sub-pixel Ken Burns slow zoom,
 * and smoothstep crossfade transitions.
 */
public final class WallpaperRenderer {
    private static final WallpaperRenderer INSTANCE = new WallpaperRenderer();

    private final long startNanos = System.nanoTime();
    private final Map<ResourceLocation, Boolean> textureExistsCache = new HashMap<>();
    private final List<LoadedSlide> loadedSlides = new ArrayList<>();

    private boolean slidesInitialized = false;
    private volatile boolean slidesDirty = false;
    private int slideStartOffset = 0;

    private Spore[] spores = new Spore[0];
    private float smoothMouseX = 0.0f;
    private float smoothMouseY = 0.0f;

    private record LoadedSlide(ResourceLocation textureId, int width, int height) {}

    private static final class Spore {
        float x, y;
        float speedX, speedY;
        float size;
        float alpha;
        boolean crimson;
    }

    private WallpaperRenderer() {
        initSpores(36);
    }

    public static WallpaperRenderer get() {
        return INSTANCE;
    }

    public void invalidateCache() {
        textureExistsCache.clear();
        slidesDirty = true;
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

        // 2. Dynamic wallpaper: slideshow (default), sequence, or parallax layers
        boolean drewTexture = false;
        String mode = theme.getWallpaperMode();
        if ("slideshow".equalsIgnoreCase(mode)) {
            ensureSlidesLoaded(mc, theme);
            if (!loadedSlides.isEmpty()) {
                renderSlideshow(g, width, height, t, theme, overlayAlpha);
                drewTexture = true;
            }
        } else if ("sequence".equalsIgnoreCase(mode) && theme.getSequenceFrameCount() > 0) {
            ResourceManager rm = mc.getResourceManager();
            int frameIdx = ((int) (t * theme.getSequenceFps())) % theme.getSequenceFrameCount();
            ResourceLocation frameLoc = ResourceLocation.tryParse(theme.getSequencePrefix() + String.format("%03d.png", frameIdx));
            if (frameLoc != null && textureExists(rm, frameLoc)) {
                drawLegacyStretch(g, frameLoc, width, height, 0f, 0f, overlayAlpha);
                drewTexture = true;
            }
        } else {
            ResourceManager rm = mc.getResourceManager();
            List<FibThemeConfig.WallpaperLayer> layers = theme.getLayers();
            for (FibThemeConfig.WallpaperLayer layer : layers) {
                if (textureExists(rm, layer.texture())) {
                    float ox = (-smoothMouseX * width * layer.parallax()) + (float) Math.sin(t * 0.18f) * (width * 0.006f);
                    float oy = (-smoothMouseY * height * layer.parallax()) + (float) Math.cos(t * 0.14f) * (height * 0.005f);
                    drawLegacyStretch(g, layer.texture(), width, height, ox, oy, layer.alpha() * overlayAlpha);
                    drewTexture = true;
                }
            }
            // Fallback to bundled slideshow if parallax layers do not exist
            if (!drewTexture) {
                ensureSlidesLoaded(mc, theme);
                if (!loadedSlides.isEmpty()) {
                    renderSlideshow(g, width, height, t, theme, overlayAlpha);
                    drewTexture = true;
                }
            }
        }

        if (!drewTexture) {
            renderProceduralBackdrop(g, width, height, t, theme.getAccentColor(), overlayAlpha);
        }

        // 3. Subtle dark scrim calibrated for dark voxel scenes + crisp UI legibility
        int topScrim = withAlpha(0xFF0A0709, 0.22f * overlayAlpha);
        int botScrim = withAlpha(0xFF060405, 0.58f * overlayAlpha);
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
        int edgeColor = withAlpha(0xFF050304, 0.42f * overlayAlpha);
        g.fill(0, 0, 10, height, edgeColor);
        g.fill(width - 10, 0, width, height, edgeColor);
    }

    private void ensureSlidesLoaded(Minecraft mc, FibThemeConfig theme) {
        if (slidesInitialized && !slidesDirty) {
            return;
        }
        slidesDirty = false;
        slidesInitialized = true;

        // Release previously registered DynamicTextures safely on the Render thread
        for (LoadedSlide old : loadedSlides) {
            try {
                mc.getTextureManager().release(old.textureId());
            } catch (Throwable ignored) {
            }
        }
        loadedSlides.clear();

        // Priority 1: External hot-drop directory config/fibvisuals/wallpapers/
        Path externalDir = mc.gameDirectory.toPath().resolve("config").resolve("fibvisuals").resolve("wallpapers");
        List<Path> externalFiles = listExternalWallpapers(externalDir);
        int idx = 0;
        for (Path p : externalFiles) {
            LoadedSlide slide = loadSlideFromPath(mc, p, idx);
            if (slide != null) {
                loadedSlides.add(slide);
                idx++;
            }
        }

        // Priority 2: Bundled jar classpath / ResourceManager slides from theme.json
        if (loadedSlides.isEmpty()) {
            List<ResourceLocation> configured = theme.getSlides();
            for (ResourceLocation rl : configured) {
                LoadedSlide slide = loadSlideFromResource(mc, rl, idx);
                if (slide != null) {
                    loadedSlides.add(slide);
                    idx++;
                }
            }
        }

        if (!loadedSlides.isEmpty()) {
            if (theme.isShuffleSlides() && loadedSlides.size() > 1) {
                Collections.shuffle(loadedSlides, new Random());
                slideStartOffset = 0;
            } else {
                slideStartOffset = 0;
            }
            FibVisuals.LOGGER.info("Loaded {} stage-2 wallpaper slides (external={})",
                    loadedSlides.size(), !externalFiles.isEmpty());
        }
    }

    private List<Path> listExternalWallpapers(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(result::add);
        } catch (IOException e) {
            FibVisuals.LOGGER.warn("Failed to scan external wallpapers directory {}: {}", dir, e.toString());
        }
        return result;
    }

    @Nullable
    private LoadedSlide loadSlideFromPath(Minecraft mc, Path file, int idx) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            boolean isPng = file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png");
            return registerSlideBytes(mc, bytes, isPng, "fibvisuals_ext_wp_" + idx, file.getFileName().toString());
        } catch (Exception e) {
            FibVisuals.LOGGER.warn("Failed to load external wallpaper {}: {}", file, e.toString());
            return null;
        }
    }

    @Nullable
    private LoadedSlide loadSlideFromResource(Minecraft mc, ResourceLocation loc, int idx) {
        boolean isPng = loc.getPath().toLowerCase(Locale.ROOT).endsWith(".png");

        // Try ResourceManager first if already populated (allows resource pack overrides)
        try {
            ResourceManager rm = mc.getResourceManager();
            if (rm != null) {
                Optional<Resource> res = rm.getResource(loc);
                if (res.isPresent()) {
                    try (InputStream in = res.get().open()) {
                        return registerSlideBytes(mc, in.readAllBytes(), isPng, "fibvisuals_wp_" + idx, loc.toString());
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Direct classpath fallback — guaranteed available on Stage 2 Frame 1 before ReloadableResourceManager finishes
        String cpPath = "/assets/" + loc.getNamespace() + "/" + loc.getPath();
        try (InputStream in = WallpaperRenderer.class.getResourceAsStream(cpPath)) {
            if (in != null) {
                return registerSlideBytes(mc, in.readAllBytes(), isPng, "fibvisuals_wp_" + idx, cpPath);
            }
        } catch (Exception e) {
            FibVisuals.LOGGER.warn("Failed to load bundled wallpaper {}: {}", cpPath, e.toString());
        }
        return null;
    }

    @Nullable
    private LoadedSlide registerSlideBytes(Minecraft mc, byte[] bytes, boolean preferNativePng, String texPrefix, String label) {
        try {
            NativeImage nativeImg = decodeToNativeImage(bytes, preferNativePng);
            if (nativeImg == null) {
                FibVisuals.LOGGER.warn("Unsupported or unreadable wallpaper image: {}", label);
                return null;
            }
            int imgW = nativeImg.getWidth();
            int imgH = nativeImg.getHeight();
            DynamicTexture dynTex = new DynamicTexture(nativeImg);
            dynTex.setFilter(true, false);
            ResourceLocation id = mc.getTextureManager().register(texPrefix, dynTex);
            return new LoadedSlide(id, imgW, imgH);
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Failed to register DynamicTexture for {}: {}", label, t.toString());
            return null;
        }
    }

    @Nullable
    private static NativeImage decodeToNativeImage(byte[] bytes, boolean preferNativePng) throws IOException {
        if (preferNativePng) {
            try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes)) {
                return NativeImage.read(bais);
            } catch (Throwable ignored) {
                // Fall through to ImageIO
            }
        }

        BufferedImage buffered;
        try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes)) {
            buffered = ImageIO.read(bais);
        }
        if (buffered == null) {
            return null;
        }

        int w = buffered.getWidth();
        int h = buffered.getHeight();
        NativeImage nativeImg = new NativeImage(NativeImage.Format.RGBA, w, h, false);
        int[] argbRow = new int[w];
        for (int y = 0; y < h; y++) {
            buffered.getRGB(0, y, w, 1, argbRow, 0, w);
            for (int x = 0; x < w; x++) {
                int argb = argbRow[x];
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                // NativeImage.setPixelRGBA expects little-endian ABGR packed int
                int abgr = (a << 24) | (b << 16) | (g << 8) | r;
                nativeImg.setPixelRGBA(x, y, abgr);
            }
        }
        return nativeImg;
    }

    private void renderSlideshow(GuiGraphics g, int width, int height, float t, FibThemeConfig theme, float overlayAlpha) {
        int count = loadedSlides.size();
        if (count == 1) {
            float zoom = 1.0f + theme.getKenBurnsZoom() * (0.5f + 0.5f * (float) Math.sin(t * 0.14f));
            float ox = -smoothMouseX * width * 0.010f;
            float oy = -smoothMouseY * height * 0.008f;
            drawCoverSubpixel(g, loadedSlides.get(0), width, height, zoom, ox, oy, overlayAlpha);
            return;
        }

        float slideDur = theme.getSlideDurationSeconds();
        float fadeDur = theme.getFadeDurationSeconds();
        float zoomSpan = theme.getKenBurnsZoom();

        int slot = ((int) Math.floor(t / slideDur) + slideStartOffset) % count;
        int nextSlot = (slot + 1) % count;
        float localTime = t % slideDur;
        float progress = localTime / slideDur;

        // Subtle opposite pan direction per slide so consecutive slides feel cinematic
        float panDir = (slot % 2 == 0) ? 1.0f : -1.0f;
        float curZoom = 1.015f + zoomSpan * progress;
        float curOx = (-smoothMouseX * width * 0.010f) + panDir * (progress - 0.5f) * (width * 0.012f);
        float curOy = (-smoothMouseY * height * 0.008f) + (float) Math.sin(t * 0.12f) * (height * 0.004f);

        drawCoverSubpixel(g, loadedSlides.get(slot), width, height, curZoom, curOx, curOy, overlayAlpha);

        float fadeStart = slideDur - fadeDur;
        if (localTime > fadeStart && fadeDur > 0.01f) {
            float u = Math.max(0.0f, Math.min(1.0f, (localTime - fadeStart) / fadeDur));
            float blend = u * u * (3.0f - 2.0f * u); // smoothstep
            float nextPanDir = (nextSlot % 2 == 0) ? 1.0f : -1.0f;
            float nextZoom = 1.015f + zoomSpan * (u * (fadeDur / slideDur));
            float nextOx = (-smoothMouseX * width * 0.010f) + nextPanDir * (-0.5f) * (width * 0.012f);
            float nextOy = (-smoothMouseY * height * 0.008f);
            drawCoverSubpixel(g, loadedSlides.get(nextSlot), width, height, nextZoom, nextOx, nextOy, blend * overlayAlpha);
        }
    }

    /**
     * Aspect-ratio-preserving object-fit: cover using PoseStack float transforms
     * for silky-smooth sub-pixel Ken Burns motion without stretching or integer jitter.
     */
    private void drawCoverSubpixel(GuiGraphics g, LoadedSlide slide, int viewW, int viewH,
                                   float zoom, float offsetX, float offsetY, float alpha) {
        if (slide.width() <= 0 || slide.height() <= 0 || viewW <= 0 || viewH <= 0) {
            return;
        }
        float clampedAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
        if (clampedAlpha <= 0.002f) {
            return;
        }

        float scale = Math.max((float) viewW / slide.width(), (float) viewH / slide.height()) * zoom;
        float drawW = slide.width() * scale;
        float drawH = slide.height() * scale;
        float maxShiftX = Math.max(0.0f, (drawW - viewW) * 0.5f);
        float maxShiftY = Math.max(0.0f, (drawH - viewH) * 0.5f);
        float clampedOx = Math.max(-maxShiftX, Math.min(maxShiftX, offsetX));
        float clampedOy = Math.max(-maxShiftY, Math.min(maxShiftY, offsetY));
        float drawX = (viewW - drawW) * 0.5f + clampedOx;
        float drawY = (viewH - drawH) * 0.5f + clampedOy;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, clampedAlpha);
        g.pose().pushPose();
        g.pose().translate(drawX, drawY, 0.0f);
        g.pose().scale(scale, scale, 1.0f);
        g.blit(slide.textureId(), 0, 0, 0, 0, slide.width(), slide.height(), slide.width(), slide.height());
        g.pose().popPose();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private void renderProceduralBackdrop(GuiGraphics g, int width, int height, float t, int accentRgb, float alpha) {
        float pulse = 0.07f + 0.04f * (float) Math.sin(t * 0.9f);
        int glow = withAlpha(accentRgb, pulse * alpha);
        int clear = withAlpha(accentRgb, 0.0f);
        g.fillGradient(0, (int) (height * 0.35f), width, height, clear, glow);

        float bandOffset = (t * 14f) % (width + 240);
        int bandColor = withAlpha(0xFF2B1216, 0.14f * alpha);
        for (int i = 0; i < 3; i++) {
            int bx = (int) ((bandOffset + i * (width / 3f)) % (width + 200)) - 100;
            g.fill(bx, 0, bx + 48, height, bandColor);
        }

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

    private void drawLegacyStretch(GuiGraphics g, ResourceLocation tex, int width, int height, float offsetX, float offsetY, float alpha) {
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
            s.alpha = 0.14f + rnd.nextFloat() * 0.36f;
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
