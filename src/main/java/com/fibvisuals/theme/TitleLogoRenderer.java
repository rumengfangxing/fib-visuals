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

import java.io.InputStream;
import java.util.Optional;

/**
 * Loads and renders the crisp transparent title logo (assets/fibvisuals/textures/gui/title_logo.png)
 * with smooth linear filtering and immediate classpath fallback on Stage 2 Frame 1.
 */
public final class TitleLogoRenderer {
    private static final ResourceLocation LOGO_RES =
            ResourceLocation.fromNamespaceAndPath(FibVisuals.MOD_ID, "textures/gui/title_logo.png");
    private static final String CLASSPATH_FALLBACK = "/assets/fibvisuals/textures/gui/title_logo.png";

    private static final TitleLogoRenderer INSTANCE = new TitleLogoRenderer();

    private ResourceLocation uploadedTextureId;
    private int texWidth = 1024;
    private int texHeight = 329;
    private boolean loadAttempted = false;

    private TitleLogoRenderer() {}

    public static TitleLogoRenderer get() {
        return INSTANCE;
    }

    public boolean ensureLoaded(Minecraft mc) {
        if (uploadedTextureId != null) {
            return true;
        }
        if (loadAttempted || mc == null) {
            return false;
        }
        loadAttempted = true;

        NativeImage img = readLogoImage(mc);
        if (img == null) {
            FibVisuals.LOGGER.warn("Title logo texture not found; falling back to text wordmark");
            return false;
        }

        DynamicTexture dynTex = null;
        try {
            texWidth = Math.max(1, img.getWidth());
            texHeight = Math.max(1, img.getHeight());
            dynTex = new DynamicTexture(img);
            dynTex.setFilter(true, false);
            uploadedTextureId = mc.getTextureManager().register("fibvisuals_title_logo", dynTex);
            FibVisuals.LOGGER.info("Loaded title logo texture ({}x{})", texWidth, texHeight);
            return true;
        } catch (Throwable t) {
            if (dynTex != null) {
                try {
                    dynTex.close();
                } catch (Throwable ignored) {
                }
            } else {
                try {
                    img.close();
                } catch (Throwable ignored) {
                }
            }
            FibVisuals.LOGGER.warn("Failed to upload title logo texture: {}", t.toString());
            return false;
        }
    }

    private static NativeImage readLogoImage(Minecraft mc) {
        // 1. Try ResourceManager first (allows resource pack overrides)
        try {
            ResourceManager rm = mc.getResourceManager();
            if (rm != null) {
                Optional<Resource> res = rm.getResource(LOGO_RES);
                if (res.isPresent()) {
                    try (InputStream in = res.get().open()) {
                        return NativeImage.read(in);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Guaranteed classpath fallback for Stage 2 Frame 1 before resource packs mount
        try (InputStream in = TitleLogoRenderer.class.getResourceAsStream(CLASSPATH_FALLBACK)) {
            if (in != null) {
                return NativeImage.read(in);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public float getAspectRatio() {
        return texWidth / (float) Math.max(1, texHeight);
    }

    public boolean draw(GuiGraphics g, Minecraft mc, float x, float y, float drawW, float drawH, float alpha) {
        if (!ensureLoaded(mc) || uploadedTextureId == null) {
            return false;
        }
        float clampedAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
        if (clampedAlpha <= 0.004f || drawW <= 1.0f || drawH <= 1.0f) {
            return true;
        }

        float scaleX = drawW / texWidth;
        float scaleY = drawH / texHeight;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, clampedAlpha);
        g.pose().pushPose();
        g.pose().translate(x, y, 0.0f);
        g.pose().scale(scaleX, scaleY, 1.0f);
        g.blit(uploadedTextureId, 0, 0, 0, 0, texWidth, texHeight, texWidth, texHeight);
        g.pose().popPose();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.disableBlend();
        return true;
    }
}
