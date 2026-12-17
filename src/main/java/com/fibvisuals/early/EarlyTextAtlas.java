package com.fibvisuals.early;

import org.lwjgl.BufferUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL32C.*;

/**
 * Generates an anti-aliased bold sans-serif ASCII font atlas using Java AWT.
 * Dynamically sizes the atlas height so ALL printable ASCII characters (32..126)
 * fit without truncation (fixes the '?' fallback on large bold fonts).
 */
public final class EarlyTextAtlas {
    private static final Logger LOGGER = LoggerFactory.getLogger("fibvisuals/early");
    private static final int ATLAS_W = 2048;
    private static final int FIRST_CHAR = 32;
    private static final int LAST_CHAR = 126;

    public record Glyph(float u0, float v0, float u1, float v1, int width, int height, int advance) {}

    private final Map<Character, Glyph> glyphs = new HashMap<>();
    private final int textureId;
    private final int lineHeight;
    private final int ascent;

    public EarlyTextAtlas(int pixelSize) {
        Font font = pickBoldSansFont(pixelSize);
        int pad = 10;

        // First pass: measure font metrics and compute required atlas height
        BufferedImage probe = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = probe.createGraphics();
        pg.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        pg.setFont(font);
        FontMetrics fmProbe = pg.getFontMetrics();
        this.lineHeight = fmProbe.getHeight();
        this.ascent = fmProbe.getAscent();

        int simX = pad;
        int simY = pad;
        for (char c = FIRST_CHAR; c <= LAST_CHAR; c++) {
            int adv = Math.max(1, fmProbe.charWidth(c));
            int cellW = adv + 10;
            if (simX + cellW + pad >= ATLAS_W) {
                simX = pad;
                simY += lineHeight + pad;
            }
            simX += cellW + pad;
        }
        pg.dispose();

        int rawH = simY + lineHeight + pad;
        int atlasH = 256;
        while (atlasH < rawH && atlasH < 4096) {
            atlasH <<= 1;
        }

        // Second pass: render every glyph cleanly into the sized atlas
        BufferedImage img = new BufferedImage(ATLAS_W, atlasH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setFont(font);
        g.setColor(new Color(0, 0, 0, 0));
        g.fillRect(0, 0, ATLAS_W, atlasH);
        g.setColor(Color.WHITE);

        FontMetrics fm = g.getFontMetrics();
        int x = pad;
        int y = pad;
        int packed = 0;
        for (char c = FIRST_CHAR; c <= LAST_CHAR; c++) {
            int adv = Math.max(1, fm.charWidth(c));
            int cellW = adv + 10;
            if (x + cellW + pad >= ATLAS_W) {
                x = pad;
                y += lineHeight + pad;
            }
            if (y + lineHeight + pad > atlasH) {
                LOGGER.warn("EarlyTextAtlas ran out of space at char '{}' (size={}, atlas={}x{})", c, pixelSize, ATLAS_W, atlasH);
                break;
            }
            g.drawString(String.valueOf(c), x + 2, y + ascent);
            float u0 = x / (float) ATLAS_W;
            float v0 = y / (float) atlasH;
            float u1 = (x + cellW) / (float) ATLAS_W;
            float v1 = (y + lineHeight) / (float) atlasH;
            glyphs.put(c, new Glyph(u0, v0, u1, v1, cellW, lineHeight, adv));
            x += cellW + pad;
            packed++;
        }
        g.dispose();

        LOGGER.info("Built EarlyTextAtlas (size={}px, atlas={}x{}, glyphs={})", pixelSize, ATLAS_W, atlasH, packed);

        int[] pixels = new int[ATLAS_W * atlasH];
        img.getRGB(0, 0, ATLAS_W, atlasH, pixels, 0, ATLAS_W);
        ByteBuffer buf = BufferUtils.createByteBuffer(ATLAS_W * atlasH * 4);
        for (int argb : pixels) {
            int a = (argb >> 24) & 0xFF;
            int r = (argb >> 16) & 0xFF;
            int gr = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            buf.put((byte) r).put((byte) gr).put((byte) b).put((byte) a);
        }
        buf.flip();

        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, ATLAS_W, atlasH, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        glBindTexture(GL_TEXTURE_2D, 0);
        this.textureId = tex;
    }

    private static Font pickBoldSansFont(int size) {
        String[] candidates = {"Inter", "Segoe UI", "Helvetica Neue", "Arial", "Liberation Sans", Font.SANS_SERIF};
        for (String name : candidates) {
            Font f = new Font(name, Font.BOLD, size);
            if (f.getFamily().equalsIgnoreCase(name) || name.equals(Font.SANS_SERIF)) {
                return f;
            }
        }
        return new Font(Font.SANS_SERIF, Font.BOLD, size);
    }

    public int textureId() {
        return textureId;
    }

    public int lineHeight() {
        return lineHeight;
    }

    public Glyph glyph(char c) {
        Glyph g = glyphs.get(c);
        if (g != null) return g;
        Glyph space = glyphs.get(' ');
        return space != null ? space : glyphs.get('?');
    }

    public void dispose() {
        if (textureId != 0) {
            glDeleteTextures(textureId);
        }
    }
}
