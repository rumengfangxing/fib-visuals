package com.fibvisuals.early;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Pure Java AWT hardware-double-buffered 60 FPS splash window for Windows Stage 1.
 * Runs on its own native Win32 AWT-Windows message pump, completely decoupled from
 * main-thread FML/Mixin scanning, GLFW, OpenGL, and Ixeris — eliminating "(Not Responding)" freezes.
 */
final class WindowsAwtSplashWindow {
    private static final Color BG_DARK = new Color(12, 9, 11);
    private static final Color TEXT_WHITE = new Color(245, 242, 243);
    private static final Color TEXT_RED = new Color(255, 31, 31);
    private static final Color TEXT_SUB = new Color(184, 178, 184, 200);
    private static final Color BAR_TRACK = new Color(89, 31, 36, 150);
    private static final Color BAR_FILL = new Color(255, 31, 31, 242);

    private final ScrambleAnimator animator;
    private final Supplier<String> statusSupplier;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final long startNanos = System.nanoTime();
    private final BufferedImage[] grainTiles = new BufferedImage[8];
    private final String fontFamily;

    private Frame frame;
    private Canvas canvas;
    private Thread paintThread;
    private float smoothProgress = 0.04f;
    private long lastFrameNanos = System.nanoTime();

    WindowsAwtSplashWindow(int width, int height, ScrambleAnimator animator, Supplier<String> statusSupplier) {
        this.animator = animator;
        this.statusSupplier = statusSupplier;
        this.fontFamily = pickBoldSansFamily();
        buildGrainTiles();
        createAndShow(width, height);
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

    private void createAndShow(int width, int height) {
        Runnable initTask = () -> {
            frame = new Frame("Fungal Infection : Blasphemy");
            frame.setBackground(BG_DARK);
            frame.setResizable(true);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    close();
                    System.exit(0);
                }
            });

            canvas = new Canvas();
            canvas.setPreferredSize(new Dimension(width, height));
            canvas.setBackground(BG_DARK);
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

        animator.reset();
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

        // 1. Animated 24fps film-grain tile background
        int grainFrame = (int) (timeSec * 24.0f);
        BufferedImage tile = grainTiles[Math.floorMod(grainFrame, grainTiles.length)];
        int ox = -Math.floorMod(grainFrame * 37, 128);
        int oy = -Math.floorMod(grainFrame * 23, 128);
        for (int ty = oy; ty < h; ty += 128) {
            for (int tx = ox; tx < w; tx += 128) {
                g.drawImage(tile, tx, ty, null);
            }
        }

        // Subtle crimson breathing glow from bottom-center
        int pulseAlpha = (int) (14 + 10 * (0.5 + 0.5 * Math.sin(timeSec * 1.2)));
        g.setPaint(new GradientPaint(0, h * 0.45f, new Color(40, 4, 8, 0), 0, h, new Color(110, 10, 16, pulseAlpha)));
        g.fillRect(0, 0, w, h);

        // Occasional film dust specks & faint vertical scratch (deterministic per 24fps frame)
        Random frameRnd = new Random(grainFrame * 1103515245L + 12345L);
        int specks = 4 + frameRnd.nextInt(5);
        for (int i = 0; i < specks; i++) {
            int sx = frameRnd.nextInt(w);
            int sy = frameRnd.nextInt(h);
            int sz = frameRnd.nextFloat() > 0.75f ? 2 : 1;
            int sa = 70 + frameRnd.nextInt(110);
            g.setColor(new Color(215, 205, 202, sa));
            g.fillRect(sx, sy, sz, sz);
        }
        if (frameRnd.nextFloat() > 0.70f) {
            int lx = frameRnd.nextInt(w);
            g.setColor(new Color(220, 210, 210, 24));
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
                int a = Math.max(0, Math.min(255, Math.round(gf.alpha() * 255f)));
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
            g.setColor(TEXT_SUB);
            g.drawString(trimmed, (w - sw) / 2, h - 32);
        }

        // 4. Smooth crimson hairline progress bar
        float target = Math.min(0.96f, 1.0f - (float) Math.exp(-timeSec * 0.065f));
        smoothProgress += (target - smoothProgress) * Math.min(1.0f, dt * 3.0f);
        int barMargin = Math.round(w * 0.14f);
        int barW = Math.max(40, w - barMargin * 2);
        int barH = 3;
        int barY = h - 20;
        g.setColor(BAR_TRACK);
        g.fillRect(barMargin, barY, barW, barH);
        g.setColor(BAR_FILL);
        g.fillRect(barMargin, barY, Math.round(barW * smoothProgress), barH);
    }

    int[] getWindowBounds() {
        Frame f = this.frame;
        Canvas c = this.canvas;
        if (f == null || !f.isDisplayable()) {
            return new int[]{100, 100, 854, 480};
        }
        try {
            Point loc = f.getLocationOnScreen();
            Insets ins = f.getInsets();
            int cw = c != null ? Math.max(320, c.getWidth()) : Math.max(320, f.getWidth() - ins.left - ins.right);
            int ch = c != null ? Math.max(200, c.getHeight()) : Math.max(200, f.getHeight() - ins.top - ins.bottom);
            return new int[]{loc.x + ins.left, loc.y + ins.top, cw, ch};
        } catch (Throwable ignored) {
            return new int[]{100, 100, 854, 480};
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
