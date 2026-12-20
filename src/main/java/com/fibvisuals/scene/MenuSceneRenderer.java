package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.fibvisuals.mixin.LightTextureAccessor;
import com.mojang.blaze3d.platform.Lighting;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Self-contained 3D perspective main menu scene renderer for Stage 3 (FibTitleScreen).
 * Renders a virtual block scene + live animated armed player skin + per-scene atmospheric
 * distance fog, soft ground glow, delicate rising smoke/embers/spores, and cinematic grading.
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
    private final Set<BlockPos> failedBlockPositions = new HashSet<>();
    private final Random rnd = new Random(0xF1B3D01L);
    private final float[] scratchFogColor = new float[4];
    private final Matrix4f scratchProj = new Matrix4f();
    private final Matrix4f scratchView = new Matrix4f();
    private final Matrix3f scratchNormal = new Matrix3f();
    private final Vector4f scratchClip = new Vector4f();
    private static final Vector3f KEY_LIGHT_DIR = new Vector3f(-0.42f, 0.58f, 0.68f).normalize();
    private static final Vector3f RIM_LIGHT_DIR = new Vector3f(0.58f, 0.44f, -0.68f).normalize();
    private final long startNanos = System.nanoTime();

    private List<MenuSceneDefinition> scenes = List.of(MenuSceneDefinition.defaultCrimsonPerimeter());
    private int activeIndex = 0;
    private boolean initialized = false;
    private boolean menuLightmapReady = false;
    private int lastLightmapGlowRgb = -1;
    private boolean loggedFirstFrame = false;
    private boolean loggedRenderFailure = false;
    private float smoothMouseX = 0.0f;
    private float smoothMouseY = 0.0f;
    private long lastTickNanos = System.nanoTime();

    // Projected 2D GUI hitboxes for click-on-character interaction (updated every frame)
    private boolean playerHitboxValid = false;
    private float headMinX, headMaxX, headMinY, headMaxY;
    private float bodyMinX, bodyMaxX, bodyMinY, bodyMaxY;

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
            return MenuSceneDefinition.defaultCrimsonPerimeter();
        }
        return scenes.get(Math.floorMod(activeIndex, scenes.size()));
    }

    public synchronized int getSceneCount() {
        return scenes.size();
    }

    public synchronized void releaseSceneResources() {
        world.clear();
        particles.clear();
        failedBlockPositions.clear();
        playerRenderer.invalidateModels();
        playerRenderer.resetReaction();
        initialized = false;
        menuLightmapReady = false;
        lastLightmapGlowRgb = -1;
        playerHitboxValid = false;
    }

    public synchronized void cycleScene(Minecraft mc) {
        if (scenes.size() <= 1) return;
        activeIndex = (activeIndex + 1) % scenes.size();
        menuLightmapReady = false;
        playerHitboxValid = false;
        failedBlockPositions.clear();
        playerRenderer.resetReaction();
        buildActiveScene(mc != null ? mc.getResourceManager() : null);
    }

    public boolean handleClick(Minecraft mc, double mouseX, double mouseY) {
        if (!playerHitboxValid) return false;
        if (mouseX >= headMinX && mouseX <= headMaxX && mouseY >= headMinY && mouseY <= headMaxY) {
            playerRenderer.onPlayerClicked(mc, true);
            return true;
        }
        if (mouseX >= bodyMinX && mouseX <= bodyMaxX && mouseY >= bodyMinY && mouseY <= bodyMaxY) {
            playerRenderer.onPlayerClicked(mc, false);
            return true;
        }
        return false;
    }

    private void buildActiveScene(ResourceManager rm) {
        MenuSceneDefinition def = getActiveScene();
        boolean loadedNbt = def.structureNbt() != null && world.loadStructureNbt(rm, def.structureNbt());
        if (!loadedNbt) {
            if ("campfire_outpost".equalsIgnoreCase(def.builtInPreset())) {
                world.buildCampfireOutpostPreset();
            } else if ("quarantine_bunker".equalsIgnoreCase(def.builtInPreset())) {
                world.buildQuarantineBunkerPreset();
            } else {
                world.buildCrimsonPerimeterPreset();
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
            for (int i = 0; i < 10; i++) {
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
                p.x = def.lightX() + (rnd.nextFloat() - 0.5f) * 0.26f;
                p.y = def.lightY() + (randomHeight ? rnd.nextFloat() * 2.4f : 0.04f);
                p.z = def.lightZ() + (rnd.nextFloat() - 0.5f) * 0.26f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.09f;
                p.vy = 0.42f + rnd.nextFloat() * 0.46f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.09f;
                p.size = 0.016f + rnd.nextFloat() * 0.015f;
            }
            case SMOKE -> {
                p.x = def.lightX() + (rnd.nextFloat() - 0.5f) * 0.18f;
                p.y = def.lightY() + 0.32f + (randomHeight ? rnd.nextFloat() * 2.5f : 0.0f);
                p.z = def.lightZ() + (rnd.nextFloat() - 0.5f) * 0.18f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.07f;
                p.vy = 0.22f + rnd.nextFloat() * 0.16f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.07f;
                p.size = 0.14f + rnd.nextFloat() * 0.12f;
            }
            case SPORE -> {
                p.x = (rnd.nextFloat() - 0.5f) * 7.2f;
                p.y = 0.7f + rnd.nextFloat() * 3.6f;
                p.z = -3.0f + rnd.nextFloat() * 5.6f;
                p.vx = (rnd.nextFloat() - 0.5f) * 0.09f;
                p.vy = 0.05f + rnd.nextFloat() * 0.10f;
                p.vz = (rnd.nextFloat() - 0.5f) * 0.07f;
                p.size = 0.018f + rnd.nextFloat() * 0.020f;
            }
        }
    }

    /**
     * Renders the 3D scene + per-scene atmospheric lighting layer full-screen behind the title UI.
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

        // Subtle organic fire/lamp flicker wave
        float flicker = Mth.sin(timeSec * 6.8f) * 0.35f
                + Mth.sin(timeSec * 12.9f) * 0.25f
                + Mth.sin(timeSec * 2.9f) * 0.40f;

        // Backup fog & projection state so we never leak into other screens
        float prevFogStart = RenderSystem.getShaderFogStart();
        float prevFogEnd = RenderSystem.getShaderFogEnd();
        float[] currentFog = RenderSystem.getShaderFogColor();
        System.arraycopy(currentFog, 0, scratchFogColor, 0, Math.min(4, currentFog.length));
        FogShape prevFogShape = RenderSystem.getShaderFogShape();

        RenderSystem.backupProjectionMatrix();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        modelView.setIdentity();
        RenderSystem.applyModelViewMatrix();

        float lightScreenX = width * 0.52f;
        float lightScreenY = height * 0.58f;

        try {
            ensureMenuLightTexture(mc, scene.glowRgb());

            int fbW = Math.max(1, mc.getWindow().getWidth());
            int fbH = Math.max(1, mc.getWindow().getHeight());
            float aspect = fbW / (float) fbH;

            Matrix4f proj = scratchProj.identity().perspective((float) Math.toRadians(scene.fov()), aspect, 0.1f, 64.0f);
            RenderSystem.setProjectionMatrix(proj, VertexSorting.DISTANCE_TO_ORIGIN);

            // Per-scene spherical distance fog
            float fogR = ((scene.skyBottomRgb() >> 16) & 0xFF) / 255.0f;
            float fogG = ((scene.skyBottomRgb() >> 8) & 0xFF) / 255.0f;
            float fogB = (scene.skyBottomRgb() & 0xFF) / 255.0f;
            RenderSystem.setShaderFogStart(scene.fogStart());
            RenderSystem.setShaderFogEnd(scene.fogEnd());
            RenderSystem.setShaderFogColor(fogR, fogG, fogB, 1.0f);
            RenderSystem.setShaderFogShape(FogShape.SPHERE);

            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();

            // Key light from front-left + rim light from upper-right for strong character separation
            RenderSystem.setShaderLights(KEY_LIGHT_DIR, RIM_LIGHT_DIR);

            // Camera with subtle breathing sway + mouse parallax
            float camX = scene.camX() + smoothMouseX * scene.parallaxStrength() + Mth.sin(timeSec * 0.42f) * 0.05f;
            float camY = scene.camY() - smoothMouseY * (scene.parallaxStrength() * 0.42f) + Mth.cos(timeSec * 0.35f) * 0.03f;
            float camZ = scene.camZ() + Mth.sin(timeSec * 0.28f) * 0.04f;

            Matrix4f viewMat = scratchView.identity().lookAt(
                    camX, camY, camZ,
                    scene.lookX(), scene.lookY(), scene.lookZ(),
                    0.0f, 1.0f, 0.0f
            );

            // Project light source into 2D GUI screen coordinates for screen-space bloom overlay
            Vector4f clip = scratchClip.set(scene.lightX(), scene.lightY(), scene.lightZ(), 1.0f);
            viewMat.transform(clip);
            proj.transform(clip);
            if (clip.w > 0.01f) {
                float ndcX = clip.x / clip.w;
                float ndcY = clip.y / clip.w;
                lightScreenX = (ndcX * 0.5f + 0.5f) * width;
                lightScreenY = (0.5f - ndcY * 0.5f) * height;
            }

            // Project player head & body bounds into 2D GUI coordinates for click-on-character interaction
            updatePlayerHitboxes(viewMat, proj, scene, width, height);

            PoseStack pose = new PoseStack();
            pose.last().pose().mul(viewMat);
            pose.last().normal().mul(scratchNormal.set(viewMat));

            MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
            BlockRenderDispatcher blockRenderer = mc.getBlockRenderer();

            // Render all blocks in VirtualSceneWorld with per-block safety guard (Embeddium / modded block isolation)
            for (Map.Entry<BlockPos, BlockState> entry : world.getBlocks().entrySet()) {
                BlockPos bp = entry.getKey();
                if (failedBlockPositions.contains(bp)) continue;
                BlockState state = entry.getValue();
                int light = world.computePackedLight(
                        bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5,
                        scene.lightX(), scene.lightY(), scene.lightZ(), flicker
                );
                pose.pushPose();
                pose.translate(bp.getX(), bp.getY(), bp.getZ());
                try {
                    blockRenderer.renderSingleBlock(state, pose, bufferSource, light, OverlayTexture.NO_OVERLAY);
                } catch (Throwable blockErr) {
                    failedBlockPositions.add(bp);
                    FibVisuals.LOGGER.warn("Skipping incompatible 3D menu block {} at {}: {}", state, bp, blockErr.toString());
                } finally {
                    pose.popPose();
                }
            }

            // Render live armed player skin with dedicated hero fill light so face/gear stay crisp
            int rawPlayerLight = world.computePackedLight(
                    scene.playerX(), scene.playerY() + 1.1, scene.playerZ(),
                    scene.lightX(), scene.lightY(), scene.lightZ(), flicker
            );
            int pBlock = Math.max(11, LightTexture.block(rawPlayerLight));
            int pSky = Math.max(5, LightTexture.sky(rawPlayerLight));
            int playerLight = LightTexture.pack(pBlock, pSky);
            playerRenderer.render(mc, pose, bufferSource, scene, timeSec, smoothMouseX, smoothMouseY, playerLight);

            bufferSource.endBatch();

            // Render soft ground glow + rising smoke, embers & spores (NO fake solid flame cubes!)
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
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.disableBlend();
            RenderSystem.disableDepthTest();
            Lighting.setupForFlatItems();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
            RenderSystem.setShaderFogColor(scratchFogColor[0], scratchFogColor[1], scratchFogColor[2], scratchFogColor[3]);
            RenderSystem.setShaderFogShape(prevFogShape);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }

        // 3. Screen-Space Cinematic Lighting & Atmosphere Layer (soft bloom, vignette, left menu scrim)
        renderAtmosphericGrading(g, width, height, lightScreenX, lightScreenY, scene, flicker);
        return true;
    }

    private void updatePlayerHitboxes(Matrix4f viewMat, Matrix4f proj, MenuSceneDefinition scene, int width, int height) {
        float px = scene.playerX();
        float py = scene.playerY();
        float pz = scene.playerZ();
        boolean sitting = scene.playerPose() == MenuSceneDefinition.PlayerPose.SIT_ARMED_CAMPFIRE
                || scene.playerPose() == MenuSceneDefinition.PlayerPose.SIT_REST;

        float[] top = projectToGui(viewMat, proj, px, py + 1.76f, pz, width, height);
        float[] neck = projectToGui(viewMat, proj, px, py + 1.31f, pz, width, height);
        float[] bot = projectToGui(viewMat, proj, px, py + (sitting ? 0.35f : 0.08f), pz, width, height);
        if (top == null || neck == null || bot == null) {
            playerHitboxValid = false;
            return;
        }
        float totalH = Math.max(24.0f, bot[1] - top[1]);
        float headHalfW = totalH * 0.22f;
        float bodyHalfW = totalH * 0.32f;
        float cxHead = (top[0] + neck[0]) * 0.5f;
        float cxBody = (neck[0] + bot[0]) * 0.5f;

        headMinX = cxHead - headHalfW;
        headMaxX = cxHead + headHalfW;
        headMinY = top[1] - totalH * 0.04f;
        headMaxY = neck[1];

        bodyMinX = cxBody - bodyHalfW;
        bodyMaxX = cxBody + bodyHalfW;
        bodyMinY = neck[1];
        bodyMaxY = bot[1] + totalH * 0.04f;
        playerHitboxValid = true;
    }

    private static float[] projectToGui(Matrix4f viewMat, Matrix4f proj, float wx, float wy, float wz, int width, int height) {
        Vector4f v = new Vector4f(wx, wy, wz, 1.0f);
        viewMat.transform(v);
        proj.transform(v);
        if (v.w <= 0.01f) return null;
        float sx = ((v.x / v.w) * 0.5f + 0.5f) * width;
        float sy = (0.5f - (v.y / v.w) * 0.5f) * height;
        return new float[]{sx, sy};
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

        float gr = ((scene.glowRgb() >> 16) & 0xFF) / 255.0f;
        float gg = ((scene.glowRgb() >> 8) & 0xFF) / 255.0f;
        float gb = (scene.glowRgb() & 0xFF) / 255.0f;

        if (scene.hasCampfireFlames()) {
            // Soft radial firelight pool on the ground only — real vanilla campfire flames stay crisp & unobstructed
            float poolRadius = 2.75f + flicker * 0.18f;
            emitGroundGlowDisc(bb, mat, scene.lightX(), 1.028f, scene.lightZ(), poolRadius, gr, gg, gb, 0.18f + flicker * 0.03f);
        } else {
            // Subtle per-scene ambient light pool on the floor (crimson perimeter / soul-cyan bunker)
            emitGroundGlowDisc(bb, mat, scene.lightX(), 1.028f, scene.lightZ(), 2.4f, gr, gg, gb, 0.12f);
        }

        for (SceneParticle p : particles) {
            float swayMul = p.kind == ParticleKind.EMBER ? 0.15f : (p.kind == ParticleKind.SMOKE ? 0.09f : 0.08f);
            p.x += (p.vx + Mth.sin(timeSec * 1.4f + p.phase) * swayMul) * dt;
            p.y += p.vy * dt;
            p.z += (p.vz + Mth.cos(timeSec * 1.2f + p.phase) * swayMul) * dt;

            switch (p.kind) {
                case EMBER -> {
                    float heightRel = p.y - scene.lightY();
                    if (heightRel > 2.9f) {
                        respawnParticle(p, scene, false);
                        continue;
                    }
                    float fade = Mth.clamp(1.0f - heightRel / 2.9f, 0.0f, 1.0f);
                    float pulse = 0.75f + 0.25f * Mth.sin(timeSec * 9.0f + p.phase);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, p.size,
                            Mth.clamp(gr + 0.15f, 0f, 1f),
                            Mth.clamp(gg * pulse + 0.15f, 0f, 1f),
                            Mth.clamp(gb * 0.6f, 0f, 1f),
                            fade * 0.82f);
                }
                case SMOKE -> {
                    float heightRel = p.y - scene.lightY();
                    if (heightRel > 3.2f) {
                        respawnParticle(p, scene, false);
                        continue;
                    }
                    float t = Mth.clamp(heightRel / 3.2f, 0.0f, 1.0f);
                    float fade = Mth.sin(t * Mth.PI) * 0.09f;
                    float growSize = p.size * (0.85f + t * 1.05f);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, growSize, 0.24f, 0.18f, 0.17f, fade);
                }
                case SPORE -> {
                    if (p.y > 4.4f) {
                        respawnParticle(p, scene, false);
                        p.y = 0.60f;
                    }
                    float alpha = 0.28f + 0.20f * Mth.sin(timeSec * 1.8f + p.phase);
                    emitCrossQuad(bb, mat, p.x, p.y, p.z, p.size, 0.94f, 0.16f, 0.20f, alpha);
                }
            }
        }

        tess.end();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    /**
     * Screen-space atmospheric lighting pass: soft radial bloom around the light source,
     * cinematic dark vignette, and smooth left-side menu scrim.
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

        // 1. Soft radial bloom halo projected around the 3D light source (tinted by scene glow color)
        float bloomR = Math.min(width, height) * (scene.hasCampfireFlames() ? (0.36f + flicker * 0.025f) : 0.32f);
        float br = ((scene.glowRgb() >> 16) & 0xFF) / 255.0f;
        float bg = ((scene.glowRgb() >> 8) & 0xFF) / 255.0f;
        float bbl = (scene.glowRgb() & 0xFF) / 255.0f;
        float ba = scene.hasCampfireFlames() ? (0.13f + flicker * 0.02f) : 0.10f;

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

        // 2. Cinematic 4-edge vignette + left-side readable menu shadow in ONE batched pass (ImmediatelyFast-safe)
        g.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        float topFadeEnd = height * 0.20f;
        float botFadeStart = height * 0.74f;
        float leftFadeEnd = Math.max(200.0f, width * 0.42f);
        float rightFadeStart = width * 0.80f;

        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        // Top vignette
        bb.vertex(mat, 0, topFadeEnd, 0).color(0.02f, 0.012f, 0.024f, 0.0f).endVertex();
        bb.vertex(mat, width, topFadeEnd, 0).color(0.02f, 0.012f, 0.024f, 0.0f).endVertex();
        bb.vertex(mat, width, 0, 0).color(0.02f, 0.012f, 0.024f, 0.66f).endVertex();
        bb.vertex(mat, 0, 0, 0).color(0.02f, 0.012f, 0.024f, 0.66f).endVertex();

        // Bottom vignette
        bb.vertex(mat, 0, height, 0).color(0.027f, 0.016f, 0.024f, 0.78f).endVertex();
        bb.vertex(mat, width, height, 0).color(0.027f, 0.016f, 0.024f, 0.78f).endVertex();
        bb.vertex(mat, width, botFadeStart, 0).color(0.027f, 0.016f, 0.024f, 0.0f).endVertex();
        bb.vertex(mat, 0, botFadeStart, 0).color(0.027f, 0.016f, 0.024f, 0.0f).endVertex();

        // Left menu scrim gradient
        bb.vertex(mat, 0, height, 0).color(0.03f, 0.02f, 0.03f, 0.72f).endVertex();
        bb.vertex(mat, leftFadeEnd, height, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, leftFadeEnd, 0, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, 0, 0, 0).color(0.03f, 0.02f, 0.03f, 0.72f).endVertex();

        // Right edge soft vignette
        bb.vertex(mat, rightFadeStart, height, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        bb.vertex(mat, width, height, 0).color(0.03f, 0.02f, 0.03f, 0.50f).endVertex();
        bb.vertex(mat, width, 0, 0).color(0.03f, 0.02f, 0.03f, 0.50f).endVertex();
        bb.vertex(mat, rightFadeStart, 0, 0).color(0.03f, 0.02f, 0.03f, 0.0f).endVertex();
        tess.end();
        RenderSystem.disableBlend();
    }

    private static void emitGroundGlowDisc(BufferBuilder bb, Matrix4f mat, float cx, float y, float cz, float radius, float r, float g, float b, float centerAlpha) {
        int segs = 16;
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            float x0 = cx + (float) Math.cos(a0) * radius;
            float z0 = cz + (float) Math.sin(a0) * radius;
            float x1 = cx + (float) Math.cos(a1) * radius;
            float z1 = cz + (float) Math.sin(a1) * radius;
            bb.vertex(mat, cx, y, cz).color(r, g, b, centerAlpha).endVertex();
            bb.vertex(mat, cx, y, cz).color(r, g, b, centerAlpha).endVertex();
            bb.vertex(mat, x1, y, z1).color(r, g, b, 0.0f).endVertex();
            bb.vertex(mat, x0, y, z0).color(r, g, b, 0.0f).endVertex();
        }
    }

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
     * Populates vanilla LightTexture when mc.level == null (TitleScreen) tinted to the active scene's
     * mood (amber firelight, crimson perimeter alert, or soul-cyan bunker), preventing black lightmaps.
     */
    private void ensureMenuLightTexture(Minecraft mc, int glowRgb) {
        if (mc.level != null) {
            menuLightmapReady = false;
            return;
        }
        if (menuLightmapReady && lastLightmapGlowRgb == glowRgb) return;
        try {
            LightTexture lt = mc.gameRenderer.lightTexture();
            if (lt instanceof LightTextureAccessor acc) {
                NativeImage pixels = acc.fibvisuals$getLightPixels();
                DynamicTexture dynTex = acc.fibvisuals$getLightTexture();
                if (pixels != null && dynTex != null) {
                    float tintR = 0.65f + 0.35f * (((glowRgb >> 16) & 0xFF) / 255.0f);
                    float tintG = 0.58f + 0.42f * (((glowRgb >> 8) & 0xFF) / 255.0f);
                    float tintB = 0.52f + 0.48f * ((glowRgb & 0xFF) / 255.0f);

                    for (int sky = 0; sky < 16; sky++) {
                        float s = sky / 15.0f;
                        float skyR = 0.11f + s * 0.45f;
                        float skyG = 0.12f + s * 0.48f;
                        float skyB = 0.16f + s * 0.56f;
                        for (int block = 0; block < 16; block++) {
                            float b = block / 15.0f;
                            float bCurve = b * b * 0.50f + b * 0.50f;
                            // Blend scene tint at mid light toward crisp white at max light so textures stay true
                            float wMix = b * b * 0.45f;
                            float blkR = bCurve * Mth.lerp(wMix, tintR, 1.0f);
                            float blkG = bCurve * Mth.lerp(wMix, tintG, 0.96f);
                            float blkB = bCurve * Mth.lerp(wMix, tintB, 0.92f);

                            float r = Mth.clamp(Math.max(skyR, blkR) + 0.10f * Math.min(skyR, blkR), 0.12f, 1.0f);
                            float g = Mth.clamp(Math.max(skyG, blkG) + 0.10f * Math.min(skyG, blkG), 0.11f, 1.0f);
                            float bl = Mth.clamp(Math.max(skyB, blkB) + 0.10f * Math.min(skyB, blkB), 0.14f, 1.0f);

                            int ri = Math.round(r * 255.0f);
                            int gi = Math.round(g * 255.0f);
                            int bi = Math.round(bl * 255.0f);
                            int abgr = 0xFF000000 | (bi << 16) | (gi << 8) | ri;
                            pixels.setPixelRGBA(block, sky, abgr);
                        }
                    }
                    dynTex.upload();
                    menuLightmapReady = true;
                    lastLightmapGlowRgb = glowRgb;
                }
            }
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Failed to populate TitleScreen LightTexture: {}", t.toString());
        }
    }
}
