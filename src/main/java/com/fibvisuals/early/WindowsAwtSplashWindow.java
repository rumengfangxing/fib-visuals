package com.fibvisuals.early;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.font.TextAttribute;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure Java AWT hardware-double-buffered 60 FPS splash window for Windows Stage 1.
 * Runs on its own native Win32 AWT-Windows message pump, completely decoupled from
 * main-thread FML/Mixin scanning, GLFW, OpenGL, and Ixeris — eliminating "(Not Responding)" freezes.
 *
 * Opening sequence:
 * 1. Black screen + official vanilla MOJANG STUDIOS texture (loaded from Minecraft's own assets,
 *    assembled from its 2x1 stacked 512x512 layout into the 4:1 horizontal white logo, fade in -> hold -> fade out).
 * 2. Cross-dissolve into FIB dark film-grain backdrop + crimson scramble/decrypt typography + live FML progress feed.
 */
final class WindowsAwtSplashWindow {
    private static final Logger LOGGER = LoggerFactory.getLogger("fibvisuals/early");
    private static final String MOJANG_LOGO_ENTRY = "assets/minecraft/textures/gui/title/mojangstudios.png";

    record WindowGeometry(int x, int y, int width, int height, boolean maximized) {}
    record StartupSnapshot(String statusText, float progress) {}

    private static final Color BG_BLACK = Color.BLACK;
    private static final Color TEXT_WHITE = new Color(245, 242, 243);
    private static final Color TEXT_RED = new Color(255, 31, 31);
    private static final Color TEXT_SUB = new Color(184, 178, 184, 200);
    private static final Color BAR_TRACK = new Color(89, 31, 36, 150);
    private static final Color BAR_FILL = new Color(255, 31, 31, 242);

    // Mojang Studios intro timing (seconds)
    private static final float INTRO_FADE_IN_END = 0.45f;
    private static final float INTRO_HOLD_END = 2.15f;
    private static final float INTRO_FADE_OUT_END = 2.90f;
    private static final float FIB_FADE_IN_DUR = 0.45f;

    private final ScrambleAnimator animator;
    private final Supplier<StartupSnapshot> snapshotSupplier;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final long startNanos = System.nanoTime();
    private final BufferedImage[] grainTiles = new BufferedImage[8];
    private final BufferedImage mojangLogo;
    private final String fontFamily;

    private Frame frame;
    private Canvas canvas;
    private Thread paintThread;
    private boolean scrambleStarted = false;
    private float smoothProgress = 0.04f;
    private long lastFrameNanos = System.nanoTime();
    private long lastSnapshotPollNanos = 0L;
    private StartupSnapshot cachedSnapshot = new StartupSnapshot("INITIALIZING MOD LOADER", -1.0f);
    private volatile WindowGeometry lastKnownGeometry;

    WindowsAwtSplashWindow(
            int physicalWidth,
            int physicalHeight,
            Path gameDir,
            ScrambleAnimator animator,
            Supplier<StartupSnapshot> snapshotSupplier
    ) {
        this.animator = animator;
        this.snapshotSupplier = snapshotSupplier;
        this.fontFamily = pickBoldSansFamily();
        this.mojangLogo = loadVanillaMojangLogo(gameDir);
        this.lastKnownGeometry = new WindowGeometry(100, 100, Math.max(320, physicalWidth), Math.max(200, physicalHeight), false);
        buildGrainTiles();
        createAndShow(physicalWidth, physicalHeight);
    }

    /**
     * Loads Minecraft's official assets/minecraft/textures/gui/title/mojangstudios.png
     * directly from classpath or vanilla client jars (e.g. client-*-extra.jar / version jar),
     * and unfolds its stacked 512x512 layout (top half = left, bottom half = right) into the
     * authentic 4:1 horizontal white Mojang Studios logo.
     */
    private static BufferedImage loadVanillaMojangLogo(Path gameDir) {
        // 1. Try classloaders directly
        try {
            ClassLoader tccl = Thread.currentThread().getContextClassLoader();
            if (tccl != null) {
                try (InputStream is = tccl.getResourceAsStream(MOJANG_LOGO_ENTRY)) {
                    BufferedImage img = decodeAndAssembleMojangLogo(is);
                    if (img != null) {
                        LOGGER.info("Loaded vanilla mojangstudios.png from context classloader");
                        return img;
                    }
                }
            }
            try (InputStream is = ClassLoader.getSystemResourceAsStream(MOJANG_LOGO_ENTRY)) {
                BufferedImage img = decodeAndAssembleMojangLogo(is);
                if (img != null) {
                    LOGGER.info("Loaded vanilla mojangstudios.png from system classloader");
                    return img;
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Collect candidate jar files from libraryDirectory, classpath, module path, and gameDir
        List<Path> candidateJars = new ArrayList<>();
        Set<Path> libRoots = new LinkedHashSet<>();

        String libDirProp = System.getProperty("libraryDirectory");
        if (libDirProp != null && !libDirProp.isBlank()) {
            libRoots.add(Path.of(libDirProp));
        }

        // Infer .minecraft/libraries from gameDir (handles both .minecraft and .minecraft/versions/<pack>)
        if (gameDir != null) {
            Path cur = gameDir.toAbsolutePath().normalize();
            for (int depth = 0; depth < 4 && cur != null; depth++) {
                Path maybeLib = cur.resolve("libraries");
                if (Files.isDirectory(maybeLib)) {
                    libRoots.add(maybeLib);
                }
                cur = cur.getParent();
            }
        }

        // Infer libraries root & direct jars from classpath / module path
        for (String prop : new String[]{"java.class.path", "jdk.module.path"}) {
            String cp = System.getProperty(prop, "");
            for (String entry : cp.split(File.pathSeparator)) {
                if (entry == null || entry.isBlank()) continue;
                Path p = Path.of(entry);
                String name = p.getFileName() != null ? p.getFileName().toString().toLowerCase() : "";
                if (name.endsWith(".jar") && (name.contains("client") || name.contains("minecraft"))) {
                    candidateJars.add(p);
                }
                String norm = entry.replace('\\', '/');
                int idx = norm.indexOf("/libraries/");
                if (idx > 0) {
                    libRoots.add(Path.of(entry.substring(0, idx + "/libraries".length())));
                }
            }
        }

        // Search <libraries>/net/minecraft/client/** for client-*-extra.jar (holds vanilla assets) & other client jars
        for (Path libRoot : libRoots) {
            Path mcClientDir = libRoot.resolve("net").resolve("minecraft").resolve("client");
            if (Files.isDirectory(mcClientDir)) {
                try (Stream<Path> walk = Files.walk(mcClientDir, 3)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".jar"))
                            .sorted((a, b) -> {
                                boolean ae = a.getFileName().toString().contains("extra");
                                boolean be = b.getFileName().toString().contains("extra");
                                return Boolean.compare(be, ae); // check -extra.jar first
                            })
                            .forEach(candidateJars::add);
                } catch (Throwable ignored) {
                }
            }
        }

        // Also check direct version jars in gameDir (e.g. HMCL version-isolated <pack>.jar)
        if (gameDir != null && Files.isDirectory(gameDir)) {
            try (Stream<Path> list = Files.list(gameDir)) {
                list.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".jar"))
                        .forEach(candidateJars::add);
            } catch (Throwable ignored) {
            }
        }

        // Scan candidate jars for assets/minecraft/textures/gui/title/mojangstudios.png
        Set<Path> visited = new LinkedHashSet<>();
        for (Path jarPath : candidateJars) {
            Path norm = jarPath.toAbsolutePath().normalize();
            if (!visited.add(norm) || !Files.isRegularFile(norm)) continue;
            try (ZipFile zip = new ZipFile(norm.toFile())) {
                ZipEntry entry = zip.getEntry(MOJANG_LOGO_ENTRY);
                if (entry != null) {
                    try (InputStream is = zip.getInputStream(entry)) {
                        BufferedImage img = decodeAndAssembleMojangLogo(is);
                        if (img != null) {
                            LOGGER.info("Loaded vanilla mojangstudios.png from {}", norm.getFileName());
                            return img;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        LOGGER.warn("Could not locate vanilla mojangstudios.png during early startup; using clean text fallback");
        return null;
    }

    /**
     * Unfolds vanilla Minecraft's stacked 512x512 mojangstudios.png texture:
     * top half (0, 0, w, h/2) -> left half; bottom half (0, h/2, w, h/2) -> right half.
     * Matches vanilla LoadingOverlay#render UV blit geometry (120x60 + 120x60 -> 240x60, 4:1 ratio).
     */
    private static BufferedImage decodeAndAssembleMojangLogo(InputStream is) {
        if (is == null) return null;
        try {
            BufferedImage raw = ImageIO.read(is);
            if (raw == null) return null;
            int rw = raw.getWidth();
            int rh = raw.getHeight();
            if (rw <= 0 || rh <= 0) return null;

            // Already unfolded horizontal logo (e.g. custom resource pack)
            if (rw >= rh * 2) {
                return raw;
            }

            int halfH = rh / 2;
            BufferedImage assembled = new BufferedImage(rw * 2, halfH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = assembled.createGraphics();
            try {
                g.drawImage(raw, 0, 0, rw, halfH, 0, 0, rw, halfH, null);
                g.drawImage(raw, rw, 0, rw * 2, halfH, 0, halfH, rw, rh, null);
            } finally {
                g.dispose();
            }
            return assembled;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void buildGrainTiles() {
        Random rnd = new Random(0xF1B591AL);
        for (int t = 0; t < grainTiles.length; t++) {
            BufferedImage tile = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 128; y++) {
                for (int x = 0; x < 128; x++) {
                    int n = rnd.nextInt(14) - 7;
                    int r = clampByte(12 + n);
                    int g = clampByte(9 + n);
                    int b = clampByte(11 + n);
                    tile.setRGB(x, y, (r << 16) | (g << 8) | b);
                }
            }
            grainTiles[t] = tile;
        }
    }

    private void createAndShow(int physicalWidth, int physicalHeight) {
        Runnable initTask = () -> {
            double scaleX = 1.0;
            double scaleY = 1.0;
            try {
                GraphicsConfiguration gc = GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getDefaultScreenDevice().getDefaultConfiguration();
                AffineTransform tx = gc.getDefaultTransform();
                if (tx.getScaleX() > 0.1) scaleX = tx.getScaleX();
                if (tx.getScaleY() > 0.1) scaleY = tx.getScaleY();
            } catch (Throwable ignored) {
            }

            int logicalW = Math.max(320, (int) Math.round(physicalWidth / scaleX));
            int logicalH = Math.max(200, (int) Math.round(physicalHeight / scaleY));

            frame = new Frame("Fungal Infection : Blasphemy");
            frame.setBackground(BG_BLACK);
            frame.setResizable(true);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    close();
                    System.exit(0);
                }
            });
            // Continuously track user moves, resizes, and maximize toggles so geometry is never lost on handoff
            frame.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentMoved(ComponentEvent e) {
                    captureGeometryNow();
                }

                @Override
                public void componentResized(ComponentEvent e) {
                    captureGeometryNow();
                }
            });
            frame.addWindowStateListener(e -> captureGeometryNow());

            canvas = new Canvas();
            canvas.setPreferredSize(new Dimension(logicalW, logicalH));
            canvas.setBackground(BG_BLACK);
            canvas.setIgnoreRepaint(true);
            frame.add(canvas);
            frame.pack();

            Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
            int fx = Math.max(0, (screen.width - frame.getWidth()) / 2);
            int fy = Math.max(0, (screen.height - frame.getHeight()) / 2);
            frame.setLocation(fx, fy);
            frame.setVisible(true);
            canvas.createBufferStrategy(2);
            captureGeometryNow();
        };

        try {
            if (EventQueue.isDispatchThread()) {
                initTask.run();
            } else {
                EventQueue.invokeAndWait(initTask);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to create AWT early splash window", e);
        }

        lastFrameNanos = System.nanoTime();
        paintThread = new Thread(this::paintLoop, "fibvisuals-awt-splash");
        paintThread.setDaemon(true);
        paintThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
        paintThread.start();
    }

    private void paintLoop() {
        final long targetFrameNanos = 16_666_667L; // 60 FPS
        while (running.get()) {
            long frameStart = System.nanoTime();
            try {
                // Poll live FML progress directly on the paint thread so Stage 1 never freezes after setupMinecraftWindow()
                if (frameStart - lastSnapshotPollNanos >= 120_000_000L) {
                    lastSnapshotPollNanos = frameStart;
                    StartupSnapshot snap = snapshotSupplier.get();
                    if (snap != null) {
                        cachedSnapshot = snap;
                    }
                }
                renderOnce(frameStart);
            } catch (Throwable ignored) {
                if (!running.get()) break;
            }
            long elapsed = System.nanoTime() - frameStart;
            long sleepNanos = targetFrameNanos - elapsed;
            if (sleepNanos > 1_000_000L) {
                try {
                    Thread.sleep(sleepNanos / 1_000_000L, (int) (sleepNanos % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void renderOnce(long now) {
        Canvas c = this.canvas;
        if (c == null || !c.isDisplayable()) return;
        BufferStrategy bs = c.getBufferStrategy();
        if (bs == null) return;

        int w = Math.max(1, c.getWidth());
        int h = Math.max(1, c.getHeight());
        float timeSec = (now - startNanos) / 1_000_000_000.0f;
        float dt = Math.max(0.001f, Math.min(0.1f, (now - lastFrameNanos) / 1_000_000_000.0f));
        lastFrameNanos = now;

        do {
            do {
                Graphics2D g = (Graphics2D) bs.getDrawGraphics();
                try {
                    paintFrame(g, w, h, now, timeSec, dt);
                } finally {
                    g.dispose();
                }
            } while (bs.contentsRestored());
            bs.show();
            Toolkit.getDefaultToolkit().sync();
        } while (bs.contentsLost() && running.get());
    }

    private void paintFrame(Graphics2D g, int w, int h, long now, float timeSec, float dt) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        // Phase A: Pure black background + official white MOJANG STUDIOS intro fade-in / hold / fade-out
        if (timeSec < INTRO_FADE_OUT_END) {
            g.setColor(BG_BLACK);
            g.fillRect(0, 0, w, h);

            float logoAlpha;
            if (timeSec < INTRO_FADE_IN_END) {
                logoAlpha = smoothstep(timeSec / INTRO_FADE_IN_END);
            } else if (timeSec < INTRO_HOLD_END) {
                logoAlpha = 1.0f;
            } else {
                float t = (timeSec - INTRO_HOLD_END) / (INTRO_FADE_OUT_END - INTRO_HOLD_END);
                logoAlpha = 1.0f - smoothstep(t);
            }

            if (logoAlpha > 0.005f) {
                paintMojangStudiosLogo(g, w, h, logoAlpha);
            }
            return;
        }

        // Start FIB scramble timer right after Mojang intro finishes fading out
        if (!scrambleStarted) {
            scrambleStarted = true;
            animator.reset();
        }

        float fibSec = timeSec - INTRO_FADE_OUT_END;
        float fibAlpha = smoothstep(Math.min(1.0f, fibSec / FIB_FADE_IN_DUR));

        // 1. Animated 24fps film-grain tile background
        int grainFrame = (int) (fibSec * 24.0f);
        BufferedImage tile = grainTiles[Math.floorMod(grainFrame, grainTiles.length)];
        int ox = -Math.floorMod(grainFrame * 37, 128);
        int oy = -Math.floorMod(grainFrame * 23, 128);
        for (int ty = oy; ty < h; ty += 128) {
            for (int tx = ox; tx < w; tx += 128) {
                g.drawImage(tile, tx, ty, null);
            }
        }

        // Subtle crimson breathing glow from bottom-center
        int pulseAlpha = (int) ((14 + 10 * (0.5 + 0.5 * Math.sin(fibSec * 1.2))) * fibAlpha);
        g.setPaint(new GradientPaint(0, h * 0.45f, new Color(40, 4, 8, 0), 0, h, new Color(110, 10, 16, clampByte(pulseAlpha))));
        g.fillRect(0, 0, w, h);

        // Occasional film dust specks & faint vertical scratch (deterministic per 24fps frame)
        Random frameRnd = new Random(grainFrame * 1103515245L + 12345L);
        int specks = 4 + frameRnd.nextInt(5);
        for (int i = 0; i < specks; i++) {
            int sx = frameRnd.nextInt(w);
            int sy = frameRnd.nextInt(h);
            int sz = frameRnd.nextFloat() > 0.75f ? 2 : 1;
            int sa = clampByte(Math.round((70 + frameRnd.nextInt(110)) * fibAlpha));
            g.setColor(new Color(215, 205, 202, sa));
            g.fillRect(sx, sy, sz, sz);
        }
        if (frameRnd.nextFloat() > 0.70f) {
            int lx = frameRnd.nextInt(w);
            g.setColor(new Color(220, 210, 210, clampByte(Math.round(24 * fibAlpha))));
            g.drawLine(lx, 0, lx, h);
        }

        // 2. Center Scramble/Decrypt typography with auto-fit width scaling
        List<ScrambleAnimator.GlyphFrame> frames = animator.sample(now);
        if (!frames.isEmpty()) {
            StringBuilder sb = new StringBuilder(frames.size());
            for (ScrambleAnimator.GlyphFrame gf : frames) {
                sb.append(gf.ch());
            }
            int basePx = Math.max(36, Math.min(84, Math.round(w * 0.068f)));
            Font font = new Font(fontFamily, Font.BOLD, basePx);
            FontMetrics fm = g.getFontMetrics(font);
            int rawW = fm.stringWidth(sb.toString());
            int maxW = Math.round(w * 0.86f);
            if (rawW > maxW && rawW > 0) {
                int fittedPx = Math.max(20, Math.round(basePx * (maxW / (float) rawW)));
                font = new Font(fontFamily, Font.BOLD, fittedPx);
                fm = g.getFontMetrics(font);
                rawW = fm.stringWidth(sb.toString());
            }

            g.setFont(font);
            float cursorX = (w - rawW) * 0.5f;
            int baseY = Math.round((h - fm.getHeight()) * 0.48f) + fm.getAscent();

            for (ScrambleAnimator.GlyphFrame gf : frames) {
                int a = clampByte(Math.round(gf.alpha() * fibAlpha * 255f));
                g.setColor(gf.red()
                        ? new Color(TEXT_RED.getRed(), TEXT_RED.getGreen(), TEXT_RED.getBlue(), a)
                        : new Color(TEXT_WHITE.getRed(), TEXT_WHITE.getGreen(), TEXT_WHITE.getBlue(), a));
                String s = String.valueOf(gf.ch());
                g.drawString(s, Math.round(cursorX), baseY);
                cursorX += fm.charWidth(gf.ch());
            }
        }

        // 3. Live FML subtitle readout + subtle active pulse dot so Stage 1 never looks frozen
        StartupSnapshot snap = cachedSnapshot;
        String status = snap != null ? snap.statusText() : "INITIALIZING MOD LOADER";
        if (status != null && !status.isEmpty()) {
            int dotCount = ((int) (fibSec * 2.2f)) % 4;
            String dots = switch (dotCount) {
                case 1 -> ".";
                case 2 -> "..";
                case 3 -> "...";
                default -> "";
            };
            String trimmed = status.length() > 64 ? status.substring(0, 64) + "..." : status;
            String displayLine = trimmed + dots;
            Font subFont = new Font(fontFamily, Font.PLAIN, 13);
            g.setFont(subFont);
            FontMetrics sfm = g.getFontMetrics(subFont);
            int sw = sfm.stringWidth(trimmed);
            int tx = (w - sw) / 2;
            int ty = h - 32;

            // Small pulsing crimson activity LED to the left of status text
            float ledPulse = 0.45f + 0.55f * (float) (0.5 + 0.5 * Math.sin(fibSec * 4.2));
            g.setColor(new Color(TEXT_RED.getRed(), TEXT_RED.getGreen(), TEXT_RED.getBlue(),
                    clampByte(Math.round(ledPulse * fibAlpha * 230f))));
            g.fillOval(tx - 12, ty - 7, 5, 5);

            g.setColor(new Color(TEXT_SUB.getRed(), TEXT_SUB.getGreen(), TEXT_SUB.getBlue(),
                    clampByte(Math.round(TEXT_SUB.getAlpha() * fibAlpha))));
            g.drawString(displayLine, tx, ty);
        }

        // 4. Smooth crimson hairline progress bar (tracks real ProgressMeter when available + subtle scanner pulse)
        float realProg = snap != null ? snap.progress() : -1.0f;
        float target = realProg >= 0.0f
                ? Math.max(0.05f, Math.min(0.99f, realProg))
                : Math.min(0.92f, 1.0f - (float) Math.exp(-fibSec * 0.045f));
        smoothProgress += (target - smoothProgress) * Math.min(1.0f, dt * 4.5f);

        int barMargin = Math.round(w * 0.14f);
        int barW = Math.max(40, w - barMargin * 2);
        int barH = 3;
        int barY = h - 20;
        g.setColor(new Color(BAR_TRACK.getRed(), BAR_TRACK.getGreen(), BAR_TRACK.getBlue(),
                clampByte(Math.round(BAR_TRACK.getAlpha() * fibAlpha))));
        g.fillRect(barMargin, barY, barW, barH);

        int fillW = Math.max(4, Math.round(barW * smoothProgress));
        g.setColor(new Color(BAR_FILL.getRed(), BAR_FILL.getGreen(), BAR_FILL.getBlue(),
                clampByte(Math.round(BAR_FILL.getAlpha() * fibAlpha))));
        g.fillRect(barMargin, barY, fillW, barH);

        // Subtle live scanner highlight gliding across the bar so long mod-init stretches stay visibly alive
        float sweep = (fibSec * 0.42f) % 1.0f;
        int sweepW = Math.max(24, Math.round(barW * 0.14f));
        int sweepX = barMargin + Math.round((barW - sweepW) * sweep);
        g.setPaint(new GradientPaint(
                sweepX, barY, new Color(255, 110, 110, 0),
                sweepX + sweepW * 0.5f, barY, new Color(255, 165, 165, clampByte(Math.round(140 * fibAlpha))),
                true
        ));
        g.fillRect(sweepX, barY, sweepW, barH);

        // Smooth dissolve from black during first 0.45s of FIB phase
        if (fibAlpha < 0.995f) {
            int blackOverlay = clampByte(Math.round((1.0f - fibAlpha) * 255f));
            g.setColor(new Color(0, 0, 0, blackOverlay));
            g.fillRect(0, 0, w, h);
        }
    }

    /**
     * Draws the authentic vanilla Mojang Studios white logo centered on pure black,
     * matching Minecraft's LoadingOverlay proportions (d0 = min(w * 0.75, h) * 0.25; 4:1 ratio).
     */
    private void paintMojangStudiosLogo(Graphics2D g, int w, int h, float alpha) {
        if (mojangLogo != null) {
            double d0 = Math.min(w * 0.75, (double) h) * 0.25;
            double aspect = mojangLogo.getWidth() / (double) Math.max(1, mojangLogo.getHeight());
            int drawH = Math.max(24, (int) Math.round(d0));
            int drawW = Math.max(96, (int) Math.round(drawH * aspect));
            if (drawW > w * 0.84) {
                drawW = (int) Math.round(w * 0.84);
                drawH = Math.max(20, (int) Math.round(drawW / aspect));
            }
            int x = (w - drawW) / 2;
            int y = (h - drawH) / 2;

            Composite oldComp = g.getComposite();
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.max(0f, Math.min(1f, alpha))));
            g.drawImage(mojangLogo, x, y, drawW, drawH, null);
            g.setComposite(oldComp);
            return;
        }

        // Clean text-only fallback if vanilla jar could not be located
        int a = clampByte(Math.round(alpha * 255f));
        float unit = Math.max(20f, Math.min(54f, w * 0.052f));
        Map<TextAttribute, Object> attrs = new HashMap<>();
        attrs.put(TextAttribute.FAMILY, fontFamily);
        attrs.put(TextAttribute.WEIGHT, TextAttribute.WEIGHT_EXTRABOLD);
        attrs.put(TextAttribute.SIZE, unit);
        attrs.put(TextAttribute.TRACKING, 0.24f);
        Font f = Font.getFont(attrs);
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics(f);
        String text = "MOJANG STUDIOS";
        g.setColor(new Color(255, 255, 255, a));
        g.drawString(text, (w - fm.stringWidth(text)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
    }

    private void captureGeometryNow() {
        WindowGeometry computed = queryLiveGeometry();
        if (computed != null) {
            lastKnownGeometry = computed;
        }
    }

    private WindowGeometry queryLiveGeometry() {
        Frame f = this.frame;
        Canvas c = this.canvas;
        if (f == null || !f.isDisplayable()) {
            return null;
        }
        try {
            boolean maximized = (f.getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
            double sx = 1.0;
            double sy = 1.0;
            GraphicsConfiguration gc = f.getGraphicsConfiguration();
            if (gc != null) {
                AffineTransform tx = gc.getDefaultTransform();
                if (tx.getScaleX() > 0.1) sx = tx.getScaleX();
                if (tx.getScaleY() > 0.1) sy = tx.getScaleY();
            }

            Point loc;
            int logicalW;
            int logicalH;
            if (c != null && c.isShowing()) {
                loc = c.getLocationOnScreen();
                logicalW = Math.max(320, c.getWidth());
                logicalH = Math.max(200, c.getHeight());
            } else if (f.isShowing()) {
                Point fl = f.getLocationOnScreen();
                Insets ins = f.getInsets();
                loc = new Point(fl.x + ins.left, fl.y + ins.top);
                logicalW = Math.max(320, f.getWidth() - ins.left - ins.right);
                logicalH = Math.max(200, f.getHeight() - ins.top - ins.bottom);
            } else {
                return null;
            }

            int px = (int) Math.round(loc.x * sx);
            int py = (int) Math.round(loc.y * sy);
            int pw = Math.max(320, (int) Math.round(logicalW * sx));
            int ph = Math.max(200, (int) Math.round(logicalH * sy));
            return new WindowGeometry(px, py, pw, ph, maximized);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Returns the exact physical screen-pixel geometry and maximized state of the AWT splash window,
     * falling back to the last continuously captured geometry so maximized state is never lost.
     */
    WindowGeometry getWindowGeometry() {
        WindowGeometry live = queryLiveGeometry();
        if (live != null) {
            lastKnownGeometry = live;
            return live;
        }
        return lastKnownGeometry;
    }

    void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        captureGeometryNow();
        Thread t = this.paintThread;
        if (t != null) {
            t.interrupt();
        }
        Frame f = this.frame;
        if (f != null) {
            EventQueue.invokeLater(() -> {
                try {
                    f.setVisible(false);
                    f.dispose();
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private static float smoothstep(float x) {
        float t = Math.max(0.0f, Math.min(1.0f, x));
        return t * t * (3.0f - 2.0f * t);
    }

    private static String pickBoldSansFamily() {
        String[] candidates = {"Inter", "Segoe UI", "Helvetica Neue", "Arial", "Liberation Sans", Font.SANS_SERIF};
        for (String name : candidates) {
            Font f = new Font(name, Font.BOLD, 24);
            if (f.getFamily().equalsIgnoreCase(name) || name.equals(Font.SANS_SERIF)) {
                return name;
            }
        }
        return Font.SANS_SERIF;
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
