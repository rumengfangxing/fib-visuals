package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.fibvisuals.mixin.LightTextureAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Self-contained 3D perspective main menu scene renderer for Stage 3 (FibTitleScreen).
 * Renders a virtual block camp scene + live animated player skin + volumetric distance fog,
 * ground firelight halo, rising smoke/embers/spores, and screen-space cinematic bloom/vignette.
 */
public final class MenuSceneRenderer {
    private static final MenuSceneRenderer INSTANCE = new MenuSceneRenderer();

    private enum ParticleKind { EMBER, SPORE, SMOKE }

    private static final class SceneParticle {
        float x, y, z;
        float vx, vy, vz;
        float size;
        float phase;
        ParticleKind kind;
    }

    private final VirtualSceneWorld world = new VirtualSceneWorld();
    private final MenuPlayerRenderer playerRenderer = new MenuPlayerRenderer();
    private final List<SceneParticle> particles = new ArrayList<>();
    private final Random rnd = new Random(0xF1B3D01L);
    private final long startNanos = System.nanoTime();

    private List<MenuSceneDefinition> scenes = List.of(MenuSceneDefinition.defaultCampfireOutpost());
    private int activeIndex = 0;
    private boolean initialized = false;
    private boolean menuLightmapReady = false;
    private boolean loggedFirstFrame = false;
    private boolean loggedRenderFailure = false;
    private float smoothMouseX = 0.0f;
    private float smoothMouseY = 0.0f;
    private long lastTickNanos = System.nanoTime();

    private MenuSceneRenderer() {}

    public static MenuSceneRenderer get() {
        return INSTANCE;
    }

    public synchronized void reload(ResourceManager rm) {
        scenes = MenuSceneDefinition.loadAll(rm);
        if (activeIndex >= scenes.size()) {
            activeIndex = 0;
        }
        playerRenderer.invalidateModels();
        buildActiveScene(rm);
        initialized = true;
    }

    public synchronized void ensureInitialized(Minecraft mc) {
        if (!initialized && mc != null && mc.getResourceManager() != null) {
            reload(mc.getResourceManager());
        }
    }

    public synchronized MenuSceneDefinition getActiveScene() {
        if (scenes.isEmpty()) {
            return MenuSceneDefinition.defaultCampfireOutpost();
        }
        return scenes.get(Math.floorMod(activeIndex, scenes.size()));
    }

    public synchronized int getSceneCount() {
        return scenes.size();
    }

    public synchronized void cycleScene(Minecraft mc) {
        if (scenes.size() <= 1) return;
        activeIndex = (activeIndex + 1) % scenes.size();
        buildActiveScene(mc != null ? mc.getResourceManager() : null);
    }

    private void buildActiveScene(ResourceManager rm) {
        MenuSceneDefinition def = getActiveScene();
        boolean loadedNbt = def.structureNbt() != null && world.loadStructureNbt(rm, def.structureNbt());
        if (!loadedNbt) {
            if ("quarantine_bunker".equalsIgnoreCase(def.builtInPreset())) {
                world.buildQuarantineBunkerPreset();
            } else {
                world.buildCampfireOutpostPreset();
            }
        }
        initParticles(def);
    }

    private void initParticles(MenuSceneDefinition def) {
        particles.clear();
        for (int i = 0; i < def.emberCount(); i++) {
            SceneParticle p = new SceneParticle();
            p.kind = ParticleKind.EMBER;
            respawnParticle(p, def, true);
            particles.add(p);
        }
        for (int i = 0; i < def.sporeCount(); i++) {
            SceneParticle p = new SceneParticle();
            p.kind = ParticleKind.SPORE;
            respawnParticle(p, def, true);
            particles.add(p);
        }
        if (def.hasCampfireFlames()) {
            for (int i = 0; i < 12; i++) {
                SceneParticle p = new SceneParticle();
                p.kind = ParticleKind.SMOKE;
                respawnParticle(p, def, true);
                particles.add(p);
            }
        }
    }

    private void respawnParticle(SceneParticle p, MenuSceneDefinition def, boolean randomHeight) {
        p.phase = rnd.nextFloat() * 6.283f;
        switch (p.kind) {
            case EMBER -> {
                p.x = def.lightX() + (rnd.nextFloat() - 0.5f) * 0.52f;
                p.y = def.lightY() + (randomHeight ? rnd.nextFloat() * 2.8f : -0.05f);
                p.z = def.lightZ() + (rnd.nextFloat() - 0.5f) * 0.52f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.14f;
                p.vy = 0.42f + rnd.nextFloat() * 0.55f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.14f;
                p.size = 0.022f + rnd.nextFloat() * 0.022f;
            }
            case SMOKE -> {
                p.x = def.lightX() + (rnd.nextFloat() - 0.5f) * 0.32f;
                p.y = def.lightY() + 0.25f + (randomHeight ? rnd.nextFloat() * 3.0f : 0.0f);
                p.z = def.lightZ() + (rnd.nextFloat() - 0.5f) * 0.32f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.08f;
                p.vy = 0.26f + rnd.nextFloat() * 0.18f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.08f;
                p.size = 0.18f + rnd.nextFloat() * 0.16f;
            }
            case SPORE -> {
                p.x = (rnd.nextFloat() - 0.5f) * 7.5f;
                p.y = 0.6f + rnd.nextFloat() * 3.8f;
                p.z = -3.2f + rnd.nextFloat() * 6.2f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.10f;
                p.vy = 0.06f + rnd.nextFloat() * 0.12f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.08f;
                p.size = 0.024f + rnd.nextFloat() * 0.028f;
            }
        }
    }

    /**
     * Renders the 3D scene + atmospheric lighting layer full-screen behind the title UI,
     * returning false if an error occurs so callers can cleanly fall back to 2D WallpaperRenderer.
     */
    public boolean render(GuiGraphics g, int width, int height, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return false;
        ensureInitialized(mc);

        MenuSceneDefinition scene = getActiveScene();
        long now = System.nanoTime();
        float timeSec = (now - startNanos) / 1_000_000_000.0f;
        float dt = Mth.clamp((now - lastTickNanos) / 1_000_000_000.0f, 0.001f, 0.05f);
        lastTickNanos = now;

        float targetMX = width > 0 ? (mouseX / (float) width - 0.5f) * 2.0f : 0.0f;
        float targetMY = height > 0 ? (mouseY / (float) height - 0.5f) * 2.0f : 0.0f;
        smoothMouseX += (targetMX - smoothMouseX) * 0.07f;
        smoothMouseY += (targetMY - smoothMouseY) * 0.07f;

        // 1. Moody night sky backdrop gradient in 2D before 3D depth pass
        int topCol = 0xFF000000 | scene.skyTopRgb();
        int botCol = 0xFF000000 | scene.skyBottomRgb();
        g.fillGradient(0, 0, width, height, topCol, botCol);
        g.flush();

        // Warm firelight flicker wave
        float flicker = Mth.sin(timeSec * 7.3f) * 0.35f
                + Mth.sin(timeSec * 13.7f) * 0.25f
                + Mth.sin(timeSec * 3.1f) * 0.40f;

        // Backup fog & projection state so we never leak into other screens
        float prevFogStart = RenderSystem.getShaderFogStart();
        float prevFogEnd = RenderSystem.getShaderFogEnd();
        float[] prevFogColor = RenderSystem.getShaderFogColor().clone();
        FogShape prevFogShape = RenderSystem.getShaderFogShape();

        RenderSystem.backupProjectionMatrix();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        modelView.setIdentity();
        RenderSystem.applyModelViewMatrix();

        float lightScreenX = width * 0.56f;
        float lightScreenY = height * 0.62f;

        try {
            int fbW = Math.max(1, mc.getWindow().getWidth());
            int fbH = Math.max(1, mc.getWindow().getHeight());
            float aspect = fbW / (float) fbH;

            Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(scene.fov()), aspect, 0.1f, 64.0f);
            RenderSystem.setProjectionMatrix(proj, VertexSorting.DISTANCE_TO_ORIGIN);

            // Distance fog blends the outer clearing edges seamlessly into the night horizon
            float fogR = ((scene.skyBottomRgb() >> 16) & 0xFF) / 255.0f;
            float fogG = ((scene.skyBottomRgb() >> 8) & 0xFF) / 255.0f;
            float fogB = (scene.skyBottomRgb() & 0xFF) / 255.0f;
            RenderSystem.setShaderFogStart(4.6f);
            RenderSystem.setShaderFogEnd(10.8f);
            RenderSystem.setShaderFogColor(fogR, fogG, fogB, 1.0f);
            RenderSystem.setShaderFogShape(FogShape.SPHERE);

            ensureMenuLightTexture(mc);

            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();

            // Dramatic warm key light from fire + cool dim rim light
            RenderSystem.setShaderLights(
                    new Vector3f(-0.45f, 0.65f, 0.60f).normalize(),
                    new Vector3f(0.55f, 0.40f, -0.72f).normalize()
            );

            // Camera with subtle breathing sway + mouse parallax
            float camX = scene.camX() + smoothMouseX * scene.parallaxStrength() + Mth.sin(timeSec * 0.42f) * 0.08f;
            float camY = scene.camY() - smoothMouseY * (scene.parallaxStrength() * 0.45f) + Mth.cos(timeSec * 0.35f) * 0.04f;
            float camZ = scene.camZ() + Mth.sin(timeSec * 0.28f) * 0.05f;

            Matrix4f viewMat = new Matrix4f().lookAt(
                    camX, camY, camZ,
                    scene.lookX(), scene.lookY(), scene.lookZ(),
                    0.0f, 1.0f, 0.0f
            );

            // Project light source into 2D GUI screen coordinates for screen-space bloom overlay
            Vector4f clip = new Vector4f(scene.lightX(), scene.lightY(), scene.lightZ(), 1.0f);
            viewMat.transform(clip);
            proj.transform(clip);
            if (clip.w > 0.01f) {
                float ndcX = clip.x / clip.w;
                float ndcY = clip.y / clip.w;
                lightScreenX = (ndcX * 0.5f + 0.5f) * width;
                lightScreenY = (0.5f - ndcY * 0.5f) * height;
            }

            PoseStack pose = new PoseStack();
            pose.last().pose().mul(viewMat);
            pose.last().normal().mul(new Matrix3f(viewMat));

            MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
            BlockRenderDispatcher blockRenderer = mc.getBlockRenderer();

            // Render all blocks in VirtualSceneWorld with distance-based firelight
            for (Map.Entry<BlockPos, BlockState> entry : world.getBlocks().entrySet()) {
                BlockPos bp = entry.getKey();
                BlockState state = entry.getValue();
                int light = world.computePackedLight(
                        bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5,
                        scene.lightX(), scene.lightY(), scene.lightZ(), flicker
                );
                pose.pushPose();
                pose.translate(bp.getX(), bp.getY(), bp.getZ());
                blockRenderer.renderSingleBlock(state, pose, bufferSource, light, OverlayTexture.NO_OVERLAY);
                pose.popPose();
            }

            // Render live player skin with idle pose & mouse gaze
            int playerLight = world.computePackedLight(
                    scene.playerX(), scene.playerY() + 0.9, scene.playerZ(),
                    scene.lightX(), scene.lightY(), scene.lightZ(), flicker
            );
            playerRenderer.render(mc, pose, bufferSource, scene, timeSec, smoothMouseX, smoothMouseY, playerLight);

            bufferSource.endBatch();

            // Render 3D ground firelight halo + glowing flame core + rising smoke, embers & spores
            updateAndRenderVolumetrics(pose, scene, timeSec, dt, flicker);
            if (!loggedFirstFrame) {
                loggedFirstFrame = true;
                FibVisuals.LOGGER.info("3D menu scene rendered successfully: '{}' ({} blocks, lightmapReady={})",
                        scene.id(), world.getBlocks().size(), menuLightmapReady);
            }
        } catch (Throwable t) {
            if (!loggedRenderFailure) {
                loggedRenderFailure = true;
                FibVisuals.LOGGER.error("3D menu scene render failed, falling back to 2D wallpaper", t);
            }
            return false;
        } finally {
            RenderSystem.disableDepthTest();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
            RenderSystem.setShaderFogColor(prevFogColor[0], prevFogColor[1], prevFogColor[2], prevFogColor[3]);
            RenderSystem.setShaderFogShape(prevFogShape);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }

        // 3. Screen-Space Cinematic Lighting & Atmosphere Layer (bloom halo, vignette, warm rim haze)
        renderAtmosphericGrading(g, width, height, lightScreenX, lightScreenY, scene, flicker);
        return true;
    }

    private void updateAndRenderVolumetrics(PoseStack pose, MenuSceneDefinition scene, float timeSec, float dt, float flicker) {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4f mat = pose.last().pose();
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);

        if (scene.hasCampfireFlames()) {
            float fx = scene.lightX();
            float fy = scene.lightY() + 0.05f + flicker * 0.03f;
            float fz = scene.lightZ();

            // Warm radial firelight pool on the ground around the campfire
            float poolRadius = 2.65f + flicker * 0.22f;
            emitGroundGlowDisc(bb, mat, fx, 1.035f, fz, poolRadius, 1.0f, 0.42f, 0.10f, 0.24f + flicker * 0.04f);
            emitGroundGlowDisc(bb, mat, fx, 1.040f, fz, poolRadius * 0.45f, 1.0f, 0.68f, 0.22f, 0.28f + flicker * 0.04f);

            // Soft glowing flame core above logs
            float rOuter = 0.44f + flicker * 0.05f;
            emitCrossQuad(bb, mat, fx, fy, fz, rOuter, 1.0f, 0.36f, 0.08f, 0.34f);
            emitCrossQuad(bb, mat, fx, fy - 0.04f, fz, rOuter * 0.52f, 1.0f, 0.78f, 0.28f, 0.52f);
        } else {
            // Subtle cool/crimson checkpoint lamp glow
            emitGroundGlowDisc(bb, mat, scene.lightX(), 1.035f, scene.lightZ(), 2.2f, 0.35f, 0.72f, 0.85f, 0.14f);
        }

        for (SceneParticle p : particles) {
            float swayMul = p.kind == ParticleKind.EMBER ? 0.16f : (p.kind == ParticleKind.SMOKE ? 0.10f : 0.09f);
            p.x += (p.vx + Mth.sin(timeSec * 1.4f + p.phase) * swayMul) * dt;
            p.y += p.vy * dt;
            p.z += (p.vz + Mth.cos(timeSec * 1.2f + p.phase) * swayMul) * dt;

            switch (p.kind) {
                case EMBER -> {
                    float heightRel = p.y - scene.lightY();
                    if (heightRel > 3.2f) {
                        respawnParticle(p, scene, false);
                        continue;
                    }
                    float fade = Mth.clamp(1.0f - heightRel / 3.2f, 0.0f, 1.0f);
                    float pulse = 0.75f + 0.25f * Mth.sin(timeSec * 9.0f + p.phase);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, p.size, 1.0f, 0.45f * pulse + 0.2f, 0.10f, fade * 0.90f);
                }
                case SMOKE -> {
                    float heightRel = p.y - scene.lightY();
                    if (heightRel > 3.5f) {
                        respawnParticle(p, scene, false);
                        continue;
                    }
                    float t = Mth.clamp(heightRel / 3.5f, 0.0f, 1.0f);
                    float fade = Mth.sin(t * Mth.PI) * 0.13f;
                    float growSize = p.size * (0.85f + t * 1.15f);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, growSize, 0.22f, 0.16f, 0.15f, fade);
                }
                case SPORE -> {
                    if (p.y > 4.6f) {
                        respawnParticle(p, scene, false);
                        p.y = 0.55f;
                    }
                    float alpha = 0.30f + 0.22f * Mth.sin(timeSec * 1.8f + p.phase);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, p.size, 0.92f, 0.14f, 0.18f, alpha);
                }
            }
        }

        tess.end();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    /**
     * Screen-space atmospheric lighting pass: soft radial bloom around the fire/lamp,
     * cinematic dark vignette, and subtle crimson-charcoal horizon haze.
     */
    private void renderAtmosphericGrading(
            GuiGraphics g,
            int width,
            int height,
            float lightX,
            float lightY,
            MenuSceneDefinition scene,
            float flicker
    ) {
        g.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4f mat = g.pose().last().pose();
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.getBuilder();

        // 1. Soft radial bloom halo projected around the 3D light source
        float bloomR = Math.min(width, height) * (scene.hasCampfireFlames() ? (0.44f + flicker * 0.03f) : 0.34f);
        float br = scene.hasCampfireFlames() ? 1.0f : 0.25f;
        float bg = scene.hasCampfireFlames() ? 0.42f : 0.68f;
        float bbl = scene.hasCampfireFlames() ? 0.10f : 0.85f;
        float ba = scene.hasCampfireFlames() ? (0.17f + flicker * 0.025f) : 0.11f;

        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int segs = 28;
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            float x0 = lightX + (float) Math.cos(a0) * bloomR;
            float y0 = lightY + (float) Math.sin(a0) * bloomR;
            float x1 = lightX + (float) Math.cos(a1) * bloomR;
            float y1 = lightY + (float) Math.sin(a1) * bloomR;
            bb.vertex(mat, lightX, lightY, 0).color(br, bg, bbl, ba).endVertex();
            bb.vertex(mat, lightX, lightY, 0).color(br, bg, bbl, ba).endVertex();
            bb.vertex(mat, x1, y1, 0).color(br, bg, bbl, 0.0f).endVertex();
            bb.vertex(mat, x0, y0, 0).color(br, bg, bbl, 0.0f).endVertex();
        }
        tess.end();

        // 2. Cinematic 4-edge vignette + left-side readable menu shadow
        RenderSystem.disableBlend();
        g.fillGradient(0, 0, width, (int) (height * 0.22f), 0xB0050306, 0x00050306);
        g.fillGradient(0, (int) (height * 0.72f), width, height, 0x00070406, 0xCC070406);

        // Smooth horizontal left-to-right shadow fade so left menu stays crisp without a hard box edge
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        float leftFadeEnd = Math.max(220.0f, width * 0.44f);
        float rightFadeStart = width * 0.78f;

        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        // Left menu scrim gradient
        bb.vertex(mat, 0, height, 0).color(0.03f, 0.02f, 0.03f, 0.74f).endVertex();
        bb.vertex(mat, leftFadeEnd, height, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, leftFadeEnd, 0, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, 0, 0, 0).color(0.03f, 0.02f, 0.03f, 0.74f).endVertex();

        // Right edge soft vignette
        bb.vertex(mat, rightFadeStart, height, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, width, height, 0).color(0.03f, 0.02f, 0.03f, 0.55f).endVertex();
        bb.vertex(mat, width, 0, 0).color(0.03f, 0.02f, 0.03f, 0.55f).endVertex();
        bb.vertex(mat, rightFadeStart, 0, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        tess.end();
        RenderSystem.disableBlend();
    }

    /**
     * Emits an octagonal soft-edged warm light disc lying horizontally on the ground.
     */
    private static void emitGroundGlowDisc(BufferBuilder bb, Matrix4f mat, float cx, float y, float cz, float radius, float r, float g, float b, float centerAlpha) {
        int segs = 16;
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            float x0 = cx + (float) Math.cos(a0) * radius;
            float z0 = cz + (float) Math.sin(a0) * radius;
            float x1 = cx + (float) Math.cos(a1) * radius;
            float z1 = cz + (float) Math.sin(a1) * radius;
            // Degenerate quad (triangle fan slice) compatible with QUADS batch
            bb.vertex(mat, cx, y, cz).color(r, g, b, centerAlpha).endVertex();
            bb.vertex(mat, cx, y, cz).color(r, g, b, centerAlpha).endVertex();
            bb.vertex(mat, x1, y, z1).color(r, g, b, 0.0f).endVertex();
            bb.vertex(mat, x0, y, z0).color(r, g, b, 0.0f).endVertex();
        }
    }

    /**
     * Emits two crossed quads centered at (x, y, z) so particles look volumetric from any camera angle.
     */
    private static void emitCrossQuad(BufferBuilder bb, Matrix4f mat, float x, float y, float z, float s, float r, float g, float b, float a) {
        bb.vertex(mat, x - s, y - s, z).color(r, g, b, a).endVertex();
        bb.vertex(mat, x + s, y - s, z).color(r, g, b, a).endVertex();
        bb.vertex(mat, x + s, y + s, z).color(r, g, b, a).endVertex();
        bb.vertex(mat, x - s, y + s, z).color(r, g, b, a).endVertex();

        bb.vertex(mat, x, y - s, z - s).color(r, g, b, a).endVertex();
        bb.vertex(mat, x, y - s, z + s).color(r, g, b, a).endVertex();
        bb.vertex(mat, x, y + s, z + s).color(r, g, b, a).endVertex();
        bb.vertex(mat, x, y + s, z - s).color(r, g, b, a).endVertex();
    }

    /**
     * Populates vanilla LightTexture when mc.level == null (TitleScreen) so block & player shaders
     * do not sample an uninitialized all-black 16x16 lightmap texture on GL_TEXTURE2.
     */
    private void ensureMenuLightTexture(Minecraft mc) {
        if (mc.level != null) {
            menuLightmapReady = false;
            return;
        }
        if (menuLightmapReady) return;
        try {
            LightTexture lt = mc.gameRenderer.lightTexture();
            if (lt instanceof LightTextureAccessor acc) {
                NativeImage pixels = acc.fibvisuals$getLightPixels();
                DynamicTexture dynTex = acc.fibvisuals$getLightTexture();
                if (pixels != null && dynTex != null) {
                    for (int sky = 0; sky < 16; sky++) {
                        float s = sky / 15.0f;
                        float skyR = 0.08f + s * 0.42f;
                        float skyG = 0.09f + s * 0.45f;
                        float skyB = 0.14f + s * 0.54f;
                        for (int block = 0; block < 16; block++) {
                            float b = block / 15.0f;
                            float bCurve = b * b * 0.55f + b * 0.45f;
                            float blkR = bCurve * 1.00f;
                            float blkG = bCurve * (0.64f + 0.30f * b);
                            float blkB = bCurve * (0.34f + 0.42f * b);

                            float r = Mth.clamp(Math.max(skyR, blkR) + 0.10f * Math.min(skyR, blkR), 0.10f, 1.0f);
                            float g = Mth.clamp(Math.max(skyG, blkG) + 0.10f * Math.min(skyG, blkG), 0.09f, 1.0f);
                            float bl = Mth.clamp(Math.max(skyB, blkB) + 0.10f * Math.min(skyB, blkB), 0.12f, 1.0f);

                            int ri = Math.round(r * 255.0f);
                            int gi = Math.round(g * 255.0f);
                            int bi = Math.round(bl * 255.0f);
                            int abgr = 0xFF000000 | (bi << 16) | (gi << 8) | ri;
                            pixels.setPixelRGBA(block, sky, abgr);
                        }
                    }
                    dynTex.upload();
                    menuLightmapReady = true;
                }
            }
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Failed to populate TitleScreen LightTexture: {}", t.toString());
        }
    }
}
