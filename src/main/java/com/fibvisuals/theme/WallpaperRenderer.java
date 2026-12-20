package com.fibvisuals.theme;

import com.fibvisuals.FibVisuals;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Shared continuous-time dynamic wallpaper renderer used by:
 * Stage 2 (FibLoadingOverlay), Dirt-Screen replacement, and Stage 3 (FibTitleScreen fallback).
 *
 * Wallpaper-first presentation (Option C):
 * - Locks onto ONE chosen wallpaper per loading session (no restless auto-slideshow / PPT crossfade).
 * - Ultra-restrained ambient breathing zoom + gentle mouse parallax + floating fungal spores + soft edge vignette.
 * - Optional manual wallpaper switch via click / arrow keys using a clean Dip-to-Dark breath transition (zero ghosting).
 * - Background async decoding never jumps or mutates the currently displayed slide index.
 * - Full releaseTextures(mc) hook called on world join (LoggingIn) so in-game VRAM overhead is ~0 MiB.
 */
public final class WallpaperRenderer {
    private static final WallpaperRenderer INSTANCE = new WallpaperRenderer();
    private static final float SWITCH_DIP_OUT_SEC = 0.26f;
    private static final float SWITCH_DIP_IN_SEC = 0.38f;
    private static final int SWITCH_DARK_RGB = 0x080608;

    private final long startNanos = System.nanoTime();
    private final Map<ResourceLocation, Boolean> textureExistsCache = new ConcurrentHashMap<>();
    private final List<LoadedSlide> loadedSlides = new ArrayList<>();
    private final Queue<DecodedSlide> pendingUploads = new ConcurrentLinkedQueue<>();
    private final AtomicInteger loadGeneration = new AtomicInteger(0);
    private final Random sessionRng = new Random();

    private boolean slidesInitialized = false;
    private volatile boolean slidesDirty = false;
    private boolean externalDirInitialized = false;
    private int externalFileSignature = 0;

    // Locked single-wallpaper state & manual Dip-to-Dark switch state
    private int currentSlideIndex = 0;
    private int lastSessionSlideIndex = -1;
    private int pendingSwitchIndex = -1;
    private boolean switchingOut = false;
    private boolean switchingIn = false;
    private float switchElapsedSec = 0.0f;
    private long lastRenderNanos = System.nanoTime();

    private Spore[] spores = new Spore[0];
    private float smoothMouseX = 0.0f;
    private float smoothMouseY = 0.0f;

    private record LoadedSlide(ResourceLocation textureId, int width, int height) {}

    private record DecodedSlide(int generation, String texPrefix, String label, NativeImage image) {}

    private record SlideSource(@Nullable Path externalPath, @Nullable ResourceLocation resourceLoc, String label) {}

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

    /**
     * Called on ResourceManager reload. Only refreshes ResourceLocation existence cache and marks slides dirty
     * if external hot-drop files actually changed — never interrupts an active Stage 2 wallpaper mid-load.
     */
    public void onResourceReload(Minecraft mc) {
        textureExistsCache.clear();
        if (mc != null && slidesInitialized) {
            Path externalDir = mc.gameDirectory.toPath().resolve("config").resolve("fibvisuals").resolve("wallpapers");
            int newSig = computeExternalSignature(listExternalWallpapers(externalDir));
            if (newSig != externalFileSignature) {
                slidesDirty = true;
            }
        }
    }

    public void invalidateCache() {
        textureExistsCache.clear();
        slidesDirty = true;
    }

    /**
     * Begins a fresh loading session by picking a different wallpaper (without repeating the last one)
     * when multiple wallpapers are already loaded.
     */
    public void beginNewSession() {
        int count = loadedSlides.size();
        if (count <= 1) {
            currentSlideIndex = 0;
            return;
        }
        int next = sessionRng.nextInt(count);
        if (next == lastSessionSlideIndex) {
            next = (next + 1 + sessionRng.nextInt(count - 1)) % count;
        }
        currentSlideIndex = next;
        lastSessionSlideIndex = next;
        pendingSwitchIndex = -1;
        switchingOut = false;
        switchingIn = false;
        switchElapsedSec = 0.0f;
    }

    /**
     * Manually switches wallpaper with a smooth Dip-to-Dark breath transition (delta = +1 next, -1 prev).
     * Returns true if a switch was triggered.
     */
    public boolean requestManualSwitch(int delta) {
        int count = loadedSlides.size();
        if (count <= 1) {
            return false;
        }
        int baseIdx = (pendingSwitchIndex >= 0 && pendingSwitchIndex < count) ? pendingSwitchIndex : currentSlideIndex;
        int target = Math.floorMod(baseIdx + delta, count);
        if (target == currentSlideIndex && !switchingOut) {
            return false;
        }
        pendingSwitchIndex = target;
        if (!switchingOut) {
            switchingOut = true;
            switchingIn = false;
            switchElapsedSec = 0.0f;
        }
        return true;
    }

    public int getLoadedSlideCount() {
        return loadedSlides.size();
    }

    public int getCurrentSlideDisplayIndex() {
        int count = loadedSlides.size();
        if (count <= 0) return 0;
        return Math.floorMod(currentSlideIndex, count) + 1;
    }

    /**
     * Releases all DynamicTexture VRAM & off-heap NativeImage buffers safely on the Render thread.
     * Invoked when entering a world so loading wallpapers retain 0 MiB during gameplay.
     */
    public void releaseTextures(Minecraft mc) {
        if (mc == null) {
            return;
        }
        int nextGen = loadGeneration.incrementAndGet();
        Runnable task = () -> {
            drainPendingUploads();
            if (!loadedSlides.isEmpty()) {
                for (LoadedSlide old : loadedSlides) {
                    try {
                        mc.getTextureManager().release(old.textureId());
                    } catch (Throwable ignored) {
                    }
                }
                loadedSlides.clear();
                FibVisuals.LOGGER.debug("Released stage-2 wallpaper textures (gen={})", nextGen);
            }
            slidesInitialized = false;
            slidesDirty = false;
            currentSlideIndex = 0;
            pendingSwitchIndex = -1;
            switchingOut = false;
            switchingIn = false;
        };
        if (RenderSystem.isOnRenderThread()) {
            task.run();
        } else {
            RenderSystem.recordRenderCall(task::run);
        }
    }

    private void drainPendingUploads() {
        DecodedSlide pending;
        while ((pending = pendingUploads.poll()) != null) {
            try {
                pending.image().close();
            } catch (Throwable ignored) {
            }
        }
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

        long nowNanos = System.nanoTime();
        float dt = Math.max(0.001f, Math.min(0.05f, (nowNanos - lastRenderNanos) / 1_000_000_000.0f));
        lastRenderNanos = nowNanos;

        float t = elapsedSeconds();
        float targetNx = width > 0 ? (mouseX / width - 0.5f) : 0f;
        float targetNy = height > 0 ? (mouseY / height - 0.5f) : 0f;
        smoothMouseX += (targetNx - smoothMouseX) * 0.05f;
        smoothMouseY += (targetNy - smoothMouseY) * 0.05f;

        // 1. Base charcoal-black backdrop
        int bg = withAlpha(theme.getBackgroundColor(), overlayAlpha);
        g.fill(0, 0, width, height, bg);

        // 2. Dynamic wallpaper: locked single wallpaper (default), sequence, or parallax layers
        boolean drewTexture = false;
        String mode = theme.getWallpaperMode();
        if ("slideshow".equalsIgnoreCase(mode) || "wallpaper".equalsIgnoreCase(mode)) {
            ensureSlidesLoaded(mc, theme);
            uploadOnePendingSlide(mc);
            if (!loadedSlides.isEmpty()) {
                renderLockedWallpaper(g, width, height, t, dt, overlayAlpha);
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
            if (!drewTexture) {
                ensureSlidesLoaded(mc, theme);
                uploadOnePendingSlide(mc);
                if (!loadedSlides.isEmpty()) {
                    renderLockedWallpaper(g, width, height, t, dt, overlayAlpha);
                    drewTexture = true;
                }
            }
        }

        if (!drewTexture) {
            renderProceduralBackdrop(g, width, height, t, theme.getAccentColor(), overlayAlpha);
        }

        // 3. Subtle dark scrim calibrated for dark voxel scenes + crisp UI legibility
        int topScrim = withAlpha(0xFF0A0709, 0.20f * overlayAlpha);
        int botScrim = withAlpha(0xFF060405, 0.56f * overlayAlpha);
        g.fillGradient(0, 0, width, height, topScrim, botScrim);

        // 4. Floating fungal spores / film dust particles
        renderSpores(g, width, height, t, theme.getAccentColor(), overlayAlpha);

        // 5. Batched single-draw-call horizontal CRT/terminal scanlines
        float scanA = theme.getScanlineAlpha() * overlayAlpha;
        if (scanA > 0.005f) {
            renderScanlinesBatched(g, width, height, scanA);
        }

        // 6. Soft cinematic 4-edge gradient vignette (replaces hard 10px side bars)
        renderSoftVignette(g, width, height, overlayAlpha);
    }

    private void renderLockedWallpaper(GuiGraphics g, int width, int height, float t, float dt, float overlayAlpha) {
        int count = loadedSlides.size();
        if (count <= 0) {
            return;
        }
        if (currentSlideIndex < 0 || currentSlideIndex >= count) {
            currentSlideIndex = 0;
        }

        // Advance manual Dip-to-Dark breath transition if active
        float switchDarkAlpha = 0.0f;
        if (switchingOut) {
            switchElapsedSec += dt;
            float u = Mth.clamp(switchElapsedSec / SWITCH_DIP_OUT_SEC, 0.0f, 1.0f);
            switchDarkAlpha = smoothstep(u);
            if (u >= 1.0f) {
                if (pendingSwitchIndex >= 0 && pendingSwitchIndex < count) {
                    currentSlideIndex = pendingSwitchIndex;
                    lastSessionSlideIndex = currentSlideIndex;
                }
                pendingSwitchIndex = -1;
                switchingOut = false;
                switchingIn = true;
                switchElapsedSec = 0.0f;
                switchDarkAlpha = 1.0f;
            }
        } else if (switchingIn) {
            switchElapsedSec += dt;
            float u = Mth.clamp(switchElapsedSec / SWITCH_DIP_IN_SEC, 0.0f, 1.0f);
            switchDarkAlpha = 1.0f - smoothstep(u);
            if (u >= 1.0f) {
                switchingIn = false;
                switchElapsedSec = 0.0f;
                switchDarkAlpha = 0.0f;
            }
        }

        // Ultra-restrained wallpaper breathing: 1.02x base + gentle ±0.8% 28-second breath + subtle mouse parallax
        float breath = (float) Math.sin(t * 0.22f);
        float zoom = 1.022f + 0.008f * breath;
        float ox = -smoothMouseX * width * 0.008f;
        float oy = -smoothMouseY * height * 0.006f;

        drawCoverSubpixel(g, loadedSlides.get(currentSlideIndex), width, height, zoom, ox, oy, overlayAlpha);

        if (switchDarkAlpha > 0.004f) {
            int a = Math.max(0, Math.min(255, Math.round(switchDarkAlpha * overlayAlpha * 255.0f)));
            if (a > 0) {
                g.fill(0, 0, width, height, (a << 24) | SWITCH_DARK_RGB);
            }
        }
    }

    private void renderSoftVignette(GuiGraphics g, int width, int height, float overlayAlpha) {
        g.flush();
        Matrix4f mat = g.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        float edgeA = 0.44f * Mth.clamp(overlayAlpha, 0.0f, 1.0f);
        float sideW = Math.max(24.0f, width * 0.08f);
        float topH = Math.max(18.0f, height * 0.07f);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        // Left edge fade
        bb.vertex(mat, 0, height, 0).color(0.02f, 0.01f, 0.015f, edgeA).endVertex();
        bb.vertex(mat, sideW, height, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        bb.vertex(mat, sideW, 0, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        bb.vertex(mat, 0, 0, 0).color(0.02f, 0.01f, 0.015f, edgeA).endVertex();
        // Right edge fade
        bb.vertex(mat, width - sideW, height, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        bb.vertex(mat, width, height, 0).color(0.02f, 0.01f, 0.015f, edgeA).endVertex();
        bb.vertex(mat, width, 0, 0).color(0.02f, 0.01f, 0.015f, edgeA).endVertex();
        bb.vertex(mat, width - sideW, 0, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        // Top subtle crown fade
        bb.vertex(mat, 0, topH, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        bb.vertex(mat, width, topH, 0).color(0.02f, 0.01f, 0.015f, 0.0f).endVertex();
        bb.vertex(mat, width, 0, 0).color(0.02f, 0.01f, 0.015f, edgeA * 0.7f).endVertex();
        bb.vertex(mat, 0, 0, 0).color(0.02f, 0.01f, 0.015f, edgeA * 0.7f).endVertex();
        tess.end();
        RenderSystem.disableBlend();
    }

    private void ensureSlidesLoaded(Minecraft mc, FibThemeConfig theme) {
        if (slidesInitialized && !slidesDirty) {
            return;
        }
        slidesDirty = false;
        slidesInitialized = true;
        int gen = loadGeneration.incrementAndGet();

        drainPendingUploads();
        for (LoadedSlide old : loadedSlides) {
            try {
                mc.getTextureManager().release(old.textureId());
            } catch (Throwable ignored) {
            }
        }
        loadedSlides.clear();
        currentSlideIndex = 0;
        pendingSwitchIndex = -1;
        switchingOut = false;
        switchingIn = false;

        // Priority 1: External hot-drop directory config/fibvisuals/wallpapers/
        Path externalDir = mc.gameDirectory.toPath().resolve("config").resolve("fibvisuals").resolve("wallpapers");
        ensureExternalDirReady(externalDir);
        List<Path> externalFiles = listExternalWallpapers(externalDir);
        externalFileSignature = computeExternalSignature(externalFiles);

        List<SlideSource> sources = new ArrayList<>();
        if (!externalFiles.isEmpty()) {
            for (Path p : externalFiles) {
                sources.add(new SlideSource(p, null, p.getFileName().toString()));
            }
        } else {
            for (ResourceLocation rl : theme.getSlides()) {
                sources.add(new SlideSource(null, rl, rl.toString()));
            }
        }

        if (sources.isEmpty()) {
            return;
        }

        if (theme.isShuffleSlides() && sources.size() > 1) {
            Collections.shuffle(sources, sessionRng);
        }

        // Decode & upload ONLY slide 0 synchronously for instant Frame-1 display;
        // slide 0 stays locked as the session wallpaper while slides 1..N decode silently in background.
        SlideSource first = sources.get(0);
        NativeImage firstImg = decodeSource(mc, first);
        if (firstImg != null) {
            LoadedSlide uploaded = uploadNativeImage(mc, firstImg, "fibvisuals_wp_" + gen + "_0", first.label());
            if (uploaded != null) {
                loadedSlides.add(uploaded);
                currentSlideIndex = 0;
                lastSessionSlideIndex = 0;
            }
        }

        if (sources.size() > 1) {
            List<SlideSource> rest = List.copyOf(sources.subList(1, sources.size()));
            Util.backgroundExecutor().execute(() -> {
                for (int i = 0; i < rest.size(); i++) {
                    if (loadGeneration.get() != gen) {
                        return;
                    }
                    SlideSource src = rest.get(i);
                    NativeImage img = decodeSource(mc, src);
                    if (img != null) {
                        if (loadGeneration.get() != gen) {
                            img.close();
                            return;
                        }
                        pendingUploads.add(new DecodedSlide(gen, "fibvisuals_wp_" + gen + "_" + (i + 1), src.label(), img));
                    }
                }
            });
        }

        FibVisuals.LOGGER.info("Stage-2 wallpaper ready: locked on 1/{} (click/arrow to switch, external={})",
                sources.size(), !externalFiles.isEmpty());
    }

    private void uploadOnePendingSlide(Minecraft mc) {
        int curGen = loadGeneration.get();
        DecodedSlide next = pendingUploads.poll();
        while (next != null && next.generation() != curGen) {
            try {
                next.image().close();
            } catch (Throwable ignored) {
            }
            next = pendingUploads.poll();
        }
        if (next != null) {
            LoadedSlide uploaded = uploadNativeImage(mc, next.image(), next.texPrefix(), next.label());
            if (uploaded != null) {
                loadedSlides.add(uploaded);
            }
        }
    }

    private static int computeExternalSignature(List<Path> files) {
        int h = files.size();
        for (Path p : files) {
            h = 31 * h + p.getFileName().toString().hashCode();
        }
        return h;
    }

    private void ensureExternalDirReady(Path dir) {
        if (externalDirInitialized) {
            return;
        }
        externalDirInitialized = true;
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Path readme = dir.resolve("README.txt");
            if (!Files.exists(readme)) {
                String text = "Fungal Infection : Blasphemy — Custom Loading Wallpapers\n"
                        + "Drop any .png, .jpg, or .jpeg images (16:9 recommended) into this folder.\n"
                        + "Images here override the 5 built-in wallpapers automatically (press F3+T in-game to hot-reload).\n";
                Files.writeString(readme, text, StandardCharsets.UTF_8);
            }
            FibVisuals.LOGGER.info("Custom wallpaper hot-drop folder: {}", dir.toAbsolutePath());
        } catch (Throwable ignored) {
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
    private NativeImage decodeSource(Minecraft mc, SlideSource src) {
        try {
            if (src.externalPath() != null) {
                byte[] bytes = Files.readAllBytes(src.externalPath());
                boolean isPng = src.label().toLowerCase(Locale.ROOT).endsWith(".png");
                return decodeToNativeImage(bytes, isPng);
            }
            ResourceLocation loc = src.resourceLoc();
            if (loc == null) {
                return null;
            }
            boolean isPng = loc.getPath().toLowerCase(Locale.ROOT).endsWith(".png");

            // Try ResourceManager first (allows resource pack overrides)
            try {
                ResourceManager rm = mc.getResourceManager();
                if (rm != null) {
                    Optional<Resource> res = rm.getResource(loc);
                    if (res.isPresent()) {
                        try (InputStream in = res.get().open()) {
                            return decodeToNativeImage(in.readAllBytes(), isPng);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            // Direct classpath fallback — guaranteed available on Stage 2 Frame 1
            String cpPath = "/assets/" + loc.getNamespace() + "/" + loc.getPath();
            try (InputStream in = WallpaperRenderer.class.getResourceAsStream(cpPath)) {
                if (in != null) {
                    return decodeToNativeImage(in.readAllBytes(), isPng);
                }
            }
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Failed to decode wallpaper {}: {}", src.label(), t.toString());
        }
        return null;
    }

    @Nullable
    private LoadedSlide uploadNativeImage(Minecraft mc, NativeImage nativeImg, String texPrefix, String label) {
        DynamicTexture dynTex = null;
        try {
            int imgW = nativeImg.getWidth();
            int imgH = nativeImg.getHeight();
            dynTex = new DynamicTexture(nativeImg);
            dynTex.setFilter(true, false);
            ResourceLocation id = mc.getTextureManager().register(texPrefix, dynTex);
            return new LoadedSlide(id, imgW, imgH);
        } catch (Throwable t) {
            if (dynTex != null) {
                try {
                    dynTex.close();
                } catch (Throwable ignored) {
                }
            } else {
                try {
                    nativeImg.close();
                } catch (Throwable ignored) {
                }
            }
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

        // Fast-path for standard 3-byte BGR JPEGs (avoids BufferedImage.getRGB color-model conversion)
        if (buffered.getType() == BufferedImage.TYPE_3BYTE_BGR
                && buffered.getRaster().getDataBuffer() instanceof DataBufferByte db) {
            byte[] data = db.getData();
            int idx = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int b = data[idx++] & 0xFF;
                    int g = data[idx++] & 0xFF;
                    int r = data[idx++] & 0xFF;
                    nativeImg.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
                }
            }
            return nativeImg;
        }

        int[] argbRow = new int[w];
        for (int y = 0; y < h; y++) {
            buffered.getRGB(0, y, w, 1, argbRow, 0, w);
            for (int x = 0; x < w; x++) {
                int argb = argbRow[x];
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                nativeImg.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        return nativeImg;
    }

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
        RenderSystem.disableBlend();
    }

    private void renderScanlinesBatched(GuiGraphics g, int width, int height, float alpha) {
        g.flush();
        Matrix4f mat = g.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int y = 0; y < height; y += 3) {
            bb.vertex(mat, 0, y + 1, 0).color(0.0f, 0.0f, 0.0f, alpha).endVertex();
            bb.vertex(mat, width, y + 1, 0).color(0.0f, 0.0f, 0.0f, alpha).endVertex();
            bb.vertex(mat, width, y, 0).color(0.0f, 0.0f, 0.0f, alpha).endVertex();
            bb.vertex(mat, 0, y, 0).color(0.0f, 0.0f, 0.0f, alpha).endVertex();
        }
        tess.end();
        RenderSystem.disableBlend();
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
        RenderSystem.disableBlend();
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

    private static float smoothstep(float u) {
        float c = Mth.clamp(u, 0.0f, 1.0f);
        return c * c * (3.0f - 2.0f * c);
    }

    public static int withAlpha(int argb, float alphaFactor) {
        int baseA = (argb >>> 24) & 0xFF;
        if (baseA == 0) baseA = 0xFF;
        int a = Math.max(0, Math.min(255, Math.round(baseA * alphaFactor)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }
}
