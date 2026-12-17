package com.fibvisuals.early;

import java.awt.BasicStroke;
import java.awt.Canvas;
import java.awt.Color;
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
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.font.TextAttribute;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Pure Java AWT hardware-double-buffered 60 FPS splash window for Windows Stage 1.
 * Runs on its own native Win32 AWT-Windows message pump, completely decoupled from
 * main-thread FML/Mixin scanning, GLFW, OpenGL, and Ixeris — eliminating "(Not Responding)" freezes.
 *
 * Opening sequence:
 * 1. Black screen + crisp white MOJANG STUDIOS intro card (fade in -> hold -> fade out, ~2.9s).
 * 2. Cross-dissolve into FIB dark film-grain backdrop + crimson scramble/decrypt typography.
 */
final class WindowsAwtSplashWindow {
    record WindowGeometry(int x, int y, int width, int height, boolean maximized) {}

    private static final Color BG_BLACK = Color.BLACK;
    private static final Color BG_DARK = new Color(12, 9, 11);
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
    private final Supplier<String> statusSupplier;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final long startNanos = System.nanoTime();
    private final BufferedImage[] grainTiles = new BufferedImage[8];
    private final String fontFamily;

    private Frame frame;
    private Canvas canvas;
    private Thread paintThread;
    private boolean scrambleStarted = false;
    private float smoothProgress = 0.04f;
    private long lastFrameNanos = System.nanoTime();

    WindowsAwtSplashWindow(int physicalWidth, int physicalHeight, ScrambleAnimator animator, Supplier<String> statusSupplier) {
        this.animator = animator;
        this.statusSupplier = statusSupplier;
        this.fontFamily = pickBoldSansFamily();
        buildGrainTiles();
        createAndShow(physicalWidth, physicalHeight);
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
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        // Phase A: Pure black background + white MOJANG STUDIOS intro fade-in / hold / fade-out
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

        // 3. Subtitle readout
        String status = statusSupplier.get();
        if (status != null && !status.isEmpty()) {
            String trimmed = status.length() > 64 ? status.substring(0, 64) + "..." : status;
            Font subFont = new Font(fontFamily, Font.PLAIN, 13);
            g.setFont(subFont);
            FontMetrics sfm = g.getFontMetrics(subFont);
            int sw = sfm.stringWidth(trimmed);
            g.setColor(new Color(TEXT_SUB.getRed(), TEXT_SUB.getGreen(), TEXT_SUB.getBlue(),
                    clampByte(Math.round(TEXT_SUB.getAlpha() * fibAlpha))));
            g.drawString(trimmed, (w - sw) / 2, h - 32);
        }

        // 4. Smooth crimson hairline progress bar
        float target = Math.min(0.96f, 1.0f - (float) Math.exp(-fibSec * 0.065f));
        smoothProgress += (target - smoothProgress) * Math.min(1.0f, dt * 3.0f);
        int barMargin = Math.round(w * 0.14f);
        int barW = Math.max(40, w - barMargin * 2);
        int barH = 3;
        int barY = h - 20;
        g.setColor(new Color(BAR_TRACK.getRed(), BAR_TRACK.getGreen(), BAR_TRACK.getBlue(),
                clampByte(Math.round(BAR_TRACK.getAlpha() * fibAlpha))));
        g.fillRect(barMargin, barY, barW, barH);
        g.setColor(new Color(BAR_FILL.getRed(), BAR_FILL.getGreen(), BAR_FILL.getBlue(),
                clampByte(Math.round(BAR_FILL.getAlpha() * fibAlpha))));
        g.fillRect(barMargin, barY, Math.round(barW * smoothProgress), barH);

        // Smooth dissolve from black during first 0.45s of FIB phase
        if (fibAlpha < 0.995f) {
            int blackOverlay = clampByte(Math.round((1.0f - fibAlpha) * 255f));
            g.setColor(new Color(0, 0, 0, blackOverlay));
            g.fillRect(0, 0, w, h);
        }
    }

    /**
     * Draws a crisp, resolution-independent white MOJANG STUDIOS lockup centered on black.
     */
    private void paintMojangStudiosLogo(Graphics2D g, int w, int h, float alpha) {
        int a = clampByte(Math.round(alpha * 255f));
        Color white = new Color(255, 255, 255, a);
        Color subtleWhite = new Color(235, 235, 235, clampByte(Math.round(alpha * 220f)));

        float unit = Math.max(24f, Math.min(62f, Math.min(w * 0.058f, h * 0.115f)));
        float cx = w * 0.5f;
        float cy = h * 0.5f;

        // 1. Minimalist white Mojang "thing" emblem (geometric tilted capsule + split crest)
        float iconSize = unit * 1.45f;
        float iconX = cx - iconSize * 0.5f;
        float iconY = cy - unit * 1.55f;

        g.setColor(white);
        float strokeW = Math.max(2.0f, iconSize * 0.11f);
        g.setStroke(new BasicStroke(strokeW, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        // Outer rounded square frame
        g.draw(new RoundRectangle2D.Float(iconX, iconY, iconSize, iconSize, iconSize * 0.24f, iconSize * 0.24f));

        // Stylized inner Mojang geometric crest (diagonal ribbon + twin curls)
        Path2D.Float crest = new Path2D.Float();
        float ix = iconX + iconSize * 0.24f;
        float iy = iconY + iconSize * 0.28f;
        float iw = iconSize * 0.52f;
        float ih = iconSize * 0.44f;
        crest.moveTo(ix, iy + ih * 0.85f);
        crest.lineTo(ix + iw * 0.22f, iy + ih * 0.15f);
        crest.lineTo(ix + iw * 0.50f, iy + ih * 0.58f);
        crest.lineTo(ix + iw * 0.78f, iy + ih * 0.15f);
        crest.lineTo(ix + iw, iy + ih * 0.85f);
        g.draw(crest);

        // 2. Bold wide-tracked "MOJANG" wordmark
        Map<TextAttribute, Object> mainAttrs = new HashMap<>();
        mainAttrs.put(TextAttribute.FAMILY, fontFamily);
        mainAttrs.put(TextAttribute.WEIGHT, TextAttribute.WEIGHT_EXTRABOLD);
        mainAttrs.put(TextAttribute.SIZE, unit * 1.15f);
        mainAttrs.put(TextAttribute.TRACKING, 0.22f);
        Font mojangFont = Font.getFont(mainAttrs);

        g.setFont(mojangFont);
        FontMetrics mfm = g.getFontMetrics(mojangFont);
        String mojangText = "MOJANG";
        int mw = mfm.stringWidth(mojangText);
        int mojangY = Math.round(cy + unit * 0.65f);
        g.setColor(white);
        g.drawString(mojangText, Math.round(cx - mw * 0.5f), mojangY);

        // 3. Clean tracked "STUDIOS" subtitle
        Map<TextAttribute, Object> subAttrs = new HashMap<>();
        subAttrs.put(TextAttribute.FAMILY, fontFamily);
        subAttrs.put(TextAttribute.WEIGHT, TextAttribute.WEIGHT_SEMIBOLD);
        subAttrs.put(TextAttribute.SIZE, unit * 0.42f);
        subAttrs.put(TextAttribute.TRACKING, 0.52f);
        Font studiosFont = Font.getFont(subAttrs);

        g.setFont(studiosFont);
        FontMetrics sfm = g.getFontMetrics(studiosFont);
        String studiosText = "STUDIOS";
        int sw = sfm.stringWidth(studiosText);
        int studiosY = Math.round(mojangY + unit * 0.72f);
        g.setColor(subtleWhite);
        g.drawString(studiosText, Math.round(cx - sw * 0.5f), studiosY);
    }

    /**
     * Returns the exact physical screen-pixel geometry and maximized state of the AWT splash window,
     * accounting for Windows HiDPI display scaling so GLFW matches 1:1 on handoff.
     */
    WindowGeometry getWindowGeometry() {
        Frame f = this.frame;
        Canvas c = this.canvas;
        if (f == null || !f.isDisplayable()) {
            return new WindowGeometry(100, 100, 854, 480, false);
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
            } else {
                Point fl = f.getLocationOnScreen();
                Insets ins = f.getInsets();
                loc = new Point(fl.x + ins.left, fl.y + ins.top);
                logicalW = Math.max(320, f.getWidth() - ins.left - ins.right);
                logicalH = Math.max(200, f.getHeight() - ins.top - ins.bottom);
            }

            int px = (int) Math.round(loc.x * sx);
            int py = (int) Math.round(loc.y * sy);
            int pw = Math.max(320, (int) Math.round(logicalW * sx));
            int ph = Math.max(200, (int) Math.round(logicalH * sy));
            return new WindowGeometry(px, py, pw, ph, maximized);
        } catch (Throwable ignored) {
            return new WindowGeometry(100, 100, 854, 480, false);
        }
    }

    void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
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
