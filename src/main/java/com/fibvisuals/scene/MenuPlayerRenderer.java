package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.Util;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.loading.FMLPaths;

import javax.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Renders the local player's live skin at authentic adult vanilla 0.9375 proportions
 * (explicitly setting model.young = false) with:
 * - Pre-TitleScreen skin preloading (FMLClientSetupEvent / FMLLoadCompleteEvent)
 * - Articulated knee-joint leg bones (6px thigh + 6px shin + 0.25f outer pants)
 * - Articulated elbow-joint arm bones (6px upper arm + 6px forearm + 0.25f outer sleeves, wide & slim)
 * - Restrained, heavy, cinematic idle stances (80% composed stillness + rare deliberate signature beat)
 * - 6 click-on-character interactive reactions with annoyance escalation & tactical SFX (no subtitles)
 * - Hero-scaled direct TaCZ GunDisplayInstance + BedrockGunModel rendering on TitleScreen
 */
public final class MenuPlayerRenderer {
    private record SkinData(ResourceLocation location, boolean slim) {}
    private static final int MAX_SKIN_FETCH_ATTEMPTS = 3;
    private static final long SKIN_RETRY_DELAY_NANOS = 15_000_000_000L;
    private static final int HTTP_CONNECT_TIMEOUT_MS = 6000;
    private static final int HTTP_READ_TIMEOUT_MS = 7000;

    private static volatile boolean localSkinChecked = false;
    private static volatile boolean manualOverrideActive = false;
    private static volatile boolean loadedFromDiskCache = false;
    private static volatile boolean skinManagerRequested = false;
    private static volatile boolean skinFetchInFlight = false;
    private static volatile int skinPreloadAttempts = 0;
    private static volatile long nextSkinRetryNanos = 0L;
    private static volatile boolean customSkinLoaded = false;
    private static volatile SkinData cachedSkin;
    @Nullable
    private static volatile ResourceLocation registeredDynamicSkinLoc;

    // Hero scale multiplier so TaCZ pistols read crisply in 3D menu close-up
    private static final float TACZ_HERO_GUN_SCALE = 1.48f;

    public enum ClickReaction {
        NONE(0.0f),
        WAVE_OFF(2.15f),       // 摆手嫌弃 ("别碰我")
        POINT_CAMERA(2.35f),   // 伸手指镜头 ("你等着")
        AIM_AT_CAMERA(2.55f),  // 狂戳终极警告: 举枪直指镜头
        SALUTE(1.95f),         // 随性双指敬礼
        FACEPALM_SIGH(2.10f),  // 抬手扶额轻叹
        GUN_CHECK(1.95f);      // 利落检枪

        final float durationSec;
        ClickReaction(float durationSec) { this.durationSec = durationSec; }
    }

    private static final class ArticulatedArmRig {
        final ModelPart root;
        final ModelPart rightUpper;
        final ModelPart rightForearm;
        final ModelPart leftUpper;
        final ModelPart leftForearm;
        final boolean slim;

        ArticulatedArmRig(boolean slim) {
            this.slim = slim;
            MeshDefinition mesh = new MeshDefinition();
            PartDefinition rootDef = mesh.getRoot();
            CubeDeformation sleeveDeform = new CubeDeformation(0.25f);
            float w = slim ? 3.0f : 4.0f;
            float rOffX = slim ? -2.0f : -3.0f;
            float armY = slim ? 2.5f : 2.0f;

            // Right arm: inner (40, 16) + outer sleeve (40, 32), split at elbow y=+4.0f (6px upper + 6px forearm)
            PartDefinition rUp = rootDef.addOrReplaceChild("right_upper",
                    CubeListBuilder.create().texOffs(40, 16).addBox(rOffX, -2.0f, -2.0f, w, 6.0f, 4.0f),
                    PartPose.offset(-5.0f, armY, 0.0f));
            rUp.addOrReplaceChild("right_upper_sleeve",
                    CubeListBuilder.create().texOffs(40, 32).addBox(rOffX, -2.0f, -2.0f, w, 6.0f, 4.0f, sleeveDeform),
                    PartPose.ZERO);

            PartDefinition rFore = rUp.addOrReplaceChild("right_forearm",
                    CubeListBuilder.create().texOffs(40, 22).addBox(rOffX, -0.25f, -2.0f, w, 6.0f, 4.0f),
                    PartPose.offset(0.0f, 4.0f, 0.0f));
            rFore.addOrReplaceChild("right_forearm_sleeve",
                    CubeListBuilder.create().texOffs(40, 38).addBox(rOffX, -0.25f, -2.0f, w, 6.0f, 4.0f, sleeveDeform),
                    PartPose.ZERO);

            // Left arm: inner (32, 48) + outer sleeve (48, 48), split at elbow y=+4.0f (6px upper + 6px forearm)
            PartDefinition lUp = rootDef.addOrReplaceChild("left_upper",
                    CubeListBuilder.create().texOffs(32, 48).addBox(-1.0f, -2.0f, -2.0f, w, 6.0f, 4.0f),
                    PartPose.offset(5.0f, armY, 0.0f));
            lUp.addOrReplaceChild("left_upper_sleeve",
                    CubeListBuilder.create().texOffs(48, 48).addBox(-1.0f, -2.0f, -2.0f, w, 6.0f, 4.0f, sleeveDeform),
                    PartPose.ZERO);

            PartDefinition lFore = lUp.addOrReplaceChild("left_forearm",
                    CubeListBuilder.create().texOffs(32, 54).addBox(-1.0f, -0.25f, -2.0f, w, 6.0f, 4.0f),
                    PartPose.offset(0.0f, 4.0f, 0.0f));
            lFore.addOrReplaceChild("left_forearm_sleeve",
                    CubeListBuilder.create().texOffs(48, 54).addBox(-1.0f, -0.25f, -2.0f, w, 6.0f, 4.0f, sleeveDeform),
                    PartPose.ZERO);

            this.root = LayerDefinition.create(mesh, 64, 64).bakeRoot();
            this.rightUpper = root.getChild("right_upper");
            this.rightForearm = rightUpper.getChild("right_forearm");
            this.leftUpper = root.getChild("left_upper");
            this.leftForearm = leftUpper.getChild("left_forearm");
        }

        void reset() {
            root.setPos(0.0f, 0.0f, 0.0f);
            root.setRotation(0.0f, 0.0f, 0.0f);
            float armY = slim ? 2.5f : 2.0f;
            rightUpper.setPos(-5.0f, armY, 0.0f);
            rightUpper.setRotation(0.0f, 0.0f, 0.0f);
            rightForearm.setPos(0.0f, 4.0f, 0.0f);
            rightForearm.setRotation(0.0f, 0.0f, 0.0f);
            leftUpper.setPos(5.0f, armY, 0.0f);
            leftUpper.setRotation(0.0f, 0.0f, 0.0f);
            leftForearm.setPos(0.0f, 4.0f, 0.0f);
            leftForearm.setRotation(0.0f, 0.0f, 0.0f);
        }

        void translateToHand(HumanoidArm arm, PoseStack poseStack) {
            root.translateAndRotate(poseStack);
            if (arm == HumanoidArm.RIGHT) {
                rightUpper.translateAndRotate(poseStack);
                rightForearm.translateAndRotate(poseStack);
                if (slim) poseStack.translate(0.03125f, 0.0f, 0.0f);
            } else {
                leftUpper.translateAndRotate(poseStack);
                leftForearm.translateAndRotate(poseStack);
                if (slim) poseStack.translate(-0.03125f, 0.0f, 0.0f);
            }
            // Compensate the +4px (0.25 block) elbow child offset so wrist matches vanilla translateToHand exactly
            poseStack.translate(0.0f, -0.25f, 0.0f);
        }
    }

    private PlayerModel<AbstractClientPlayer> wideModel;
    private PlayerModel<AbstractClientPlayer> slimPlayerModel;

    // Articulated knee-joint leg rig
    private ModelPart articulatedLegsRoot;
    private ModelPart rightThigh;
    private ModelPart rightShin;
    private ModelPart leftThigh;
    private ModelPart leftShin;

    // Articulated elbow-joint arm rigs (wide 4px & slim 3px)
    private ArticulatedArmRig wideArms;
    private ArticulatedArmRig slimArms;

    // Click interaction state
    private ClickReaction activeReaction = ClickReaction.NONE;
    private float reactionStartTimeSec = -100.0f;
    private float lastRenderTimeSec = 0.0f;
    private float lastPokeTimeSec = -100.0f;
    private int pokeStreak = 0;
    private int calmClickCounter = 0;

    private final Map<String, ItemStack> itemCache = new HashMap<>();
    private final Map<String, DirectTaczModel> directTaczCache = new HashMap<>();
    private final Map<String, Long> taczNextRetryNanos = new HashMap<>();
    private final Map<String, Integer> taczRetryCounts = new HashMap<>();
    private final Set<String> failedCustomItems = new HashSet<>();
    private boolean loggedTaczProbe = false;

    private static final class DirectTaczModel {
        final ItemStack stack;
        final Object gunModel;
        final ResourceLocation texture;
        final Object transformScale;
        final String displayId;
        final Method setRenderHandMethod;
        final Method gunItemTransformsApplyMethod;
        final Method bedrockRenderMethod;
        final int bedrockRenderOverload; // 7, 11, or 6

        DirectTaczModel(ItemStack stack, Object gunModel, ResourceLocation texture, Object transformScale, String displayId,
                        Method setRenderHandMethod, Method gunItemTransformsApplyMethod,
                        Method bedrockRenderMethod, int bedrockRenderOverload) {
            this.stack = stack;
            this.gunModel = gunModel;
            this.texture = texture;
            this.transformScale = transformScale;
            this.displayId = displayId;
            this.setRenderHandMethod = setRenderHandMethod;
            this.gunItemTransformsApplyMethod = gunItemTransformsApplyMethod;
            this.bedrockRenderMethod = bedrockRenderMethod;
            this.bedrockRenderOverload = bedrockRenderOverload;
        }
    }

    public static void preloadLocalPlayerSkin() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            ensureSkinRequested(mc);
        }
    }

    public static boolean isCustomSkinReady() {
        return customSkinLoaded;
    }

    private static void ensureSkinRequested(Minecraft mc) {
        if (mc == null) return;
        GameProfile profile = mc.getUser() != null ? mc.getUser().getGameProfile() : null;
        UUID safeUuid = (profile != null && profile.getId() != null)
                ? profile.getId()
                : UUIDUtil.createOfflinePlayerUUID(profile != null && profile.getName() != null ? profile.getName() : "Player");

        if (cachedSkin == null) {
            cachedSkin = new SkinData(
                    DefaultPlayerSkin.getDefaultSkin(safeUuid),
                    "slim".equals(DefaultPlayerSkin.getSkinModelName(safeUuid))
            );
        }

        // Layer 0: Manual local override (config/fibvisuals/player_skin[_slim].png) & persistent UUID disk cache
        if (!localSkinChecked) {
            localSkinChecked = true;
            tryLoadLocalOrCachedSkin(mc, safeUuid);
        }
        if (manualOverrideActive) {
            return;
        }

        if (profile == null || profile.getId() == null) {
            return;
        }

        // Layer 1: Standard Minecraft SkinManager / CustomSkinLoader callback (also mirrors to disk cache on success)
        if (!skinManagerRequested && mc.getSkinManager() != null) {
            skinManagerRequested = true;
            try {
                FibVisuals.LOGGER.info("Preloading local player skin for {} (uuid={})", profile.getName(), profile.getId());
                final UUID profileUuid = profile.getId();
                mc.getSkinManager().registerSkins(profile, (type, loc, tex) -> {
                    if (type == MinecraftProfileTexture.Type.SKIN && loc != null && !manualOverrideActive) {
                        String modelMeta = tex != null ? tex.getMetadata("model") : null;
                        boolean slim = "slim".equals(modelMeta);
                        cachedSkin = new SkinData(loc, slim);
                        customSkinLoaded = true;
                        FibVisuals.LOGGER.info("Local player skin ready for 3D menu via SkinManager: {} (slim={})", loc, slim);
                        if (tex != null && tex.getUrl() != null && !tex.getUrl().isBlank()) {
                            cacheSkinUrlAsync(profileUuid, tex.getUrl(), slim);
                        }
                    }
                }, true);
            } catch (Throwable t) {
                FibVisuals.LOGGER.warn("SkinManager preload failed for {}: {}", profile.getName(), t.toString());
            }
        }

        // Layer 2 & 3: Retryable async direct UUID lookup on Mojang SessionServer (bypasses api.mojang.com 429)
        long nowNanos = System.nanoTime();
        boolean needsFetch = !customSkinLoaded
                && skinPreloadAttempts < MAX_SKIN_FETCH_ATTEMPTS
                && nowNanos >= nextSkinRetryNanos;
        boolean needsSilentCacheRefresh = loadedFromDiskCache && skinPreloadAttempts == 0;
        if (!skinFetchInFlight && (needsFetch || needsSilentCacheRefresh)) {
            skinFetchInFlight = true;
            int attempt = ++skinPreloadAttempts;
            final UUID profileUuid = profile.getId();
            final String profileName = profile.getName();
            Util.backgroundExecutor().execute(() -> fetchSessionServerSkinAsync(mc, profileUuid, profileName, attempt));
        }
    }

    private static Path getFibVisualsConfigDir(Minecraft mc) {
        try {
            return FMLPaths.CONFIGDIR.get().resolve("fibvisuals");
        } catch (Throwable ignored) {
            return mc.gameDirectory.toPath().resolve("config").resolve("fibvisuals");
        }
    }

    private static Path getSkinCacheDir(Minecraft mc) {
        return getFibVisualsConfigDir(mc).resolve("player_skin_cache");
    }

    private static void tryLoadLocalOrCachedSkin(Minecraft mc, UUID uuid) {
        try {
            Path configDir = getFibVisualsConfigDir(mc);
            Path manualSlim = configDir.resolve("player_skin_slim.png");
            Path manualDefault = configDir.resolve("player_skin.png");
            if (Files.isRegularFile(manualSlim)) {
                byte[] bytes = Files.readAllBytes(manualSlim);
                if (isPngBytes(bytes)) {
                    manualOverrideActive = true;
                    applyDynamicSkin(mc, bytes, true, "manual override (" + manualSlim.getFileName() + ")");
                    return;
                }
            }
            if (Files.isRegularFile(manualDefault)) {
                byte[] bytes = Files.readAllBytes(manualDefault);
                if (isPngBytes(bytes)) {
                    Boolean metaSlim = readSlimMeta(configDir.resolve("player_skin.meta"));
                    boolean slim = metaSlim != null ? metaSlim : detectSlimFromPngBytes(bytes);
                    manualOverrideActive = true;
                    applyDynamicSkin(mc, bytes, slim, "manual override (" + manualDefault.getFileName() + ")");
                    return;
                }
            }

            String uuidKey = uuid.toString().replace("-", "");
            Path cacheDir = getSkinCacheDir(mc);
            Path cachedPng = cacheDir.resolve(uuidKey + ".png");
            if (Files.isRegularFile(cachedPng)) {
                byte[] bytes = Files.readAllBytes(cachedPng);
                if (isPngBytes(bytes)) {
                    Boolean metaSlim = readSlimMeta(cacheDir.resolve(uuidKey + ".meta"));
                    boolean slim = metaSlim != null ? metaSlim : detectSlimFromPngBytes(bytes);
                    loadedFromDiskCache = true;
                    applyDynamicSkin(mc, bytes, slim, "local disk cache");
                }
            }
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Failed reading local/cached player skin: {}", t.toString());
        }
    }

    private static void fetchSessionServerSkinAsync(Minecraft mc, UUID uuid, String playerName, int attempt) {
        try {
            String uuidNoDashes = uuid.toString().replace("-", "");
            String profileUrl = "https://sessionserver.mojang.com/session/minecraft/profile/" + uuidNoDashes;
            byte[] profileBytes = httpGetBytes(profileUrl, "application/json");
            if (profileBytes == null || profileBytes.length == 0) {
                FibVisuals.LOGGER.info("Mojang SessionServer returned no profile for {} (attempt {}/{})",
                        playerName, attempt, MAX_SKIN_FETCH_ATTEMPTS);
                return;
            }

            String profileJson = new String(profileBytes, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(profileJson).getAsJsonObject();
            JsonArray properties = root.getAsJsonArray("properties");
            if (properties == null) {
                return;
            }

            String texturesBase64 = null;
            for (JsonElement elem : properties) {
                if (!elem.isJsonObject()) continue;
                JsonObject prop = elem.getAsJsonObject();
                if (prop.has("name") && "textures".equals(prop.get("name").getAsString()) && prop.has("value")) {
                    texturesBase64 = prop.get("value").getAsString();
                    break;
                }
            }
            if (texturesBase64 == null || texturesBase64.isBlank()) {
                return;
            }

            String decoded = new String(Base64.getMimeDecoder().decode(texturesBase64), StandardCharsets.UTF_8);
            JsonObject texRoot = JsonParser.parseString(decoded).getAsJsonObject();
            JsonObject textures = texRoot.getAsJsonObject("textures");
            if (textures == null || !textures.has("SKIN")) {
                return;
            }
            JsonObject skinObj = textures.getAsJsonObject("SKIN");
            if (skinObj == null || !skinObj.has("url")) {
                return;
            }

            String skinUrl = skinObj.get("url").getAsString();
            boolean slim = false;
            if (skinObj.has("metadata") && skinObj.get("metadata").isJsonObject()) {
                JsonObject meta = skinObj.getAsJsonObject("metadata");
                if (meta.has("model")) {
                    slim = "slim".equalsIgnoreCase(meta.get("model").getAsString());
                }
            }

            byte[] pngBytes = httpGetBytes(skinUrl, "image/png");
            if (!isPngBytes(pngBytes)) {
                FibVisuals.LOGGER.warn("SessionServer skin URL did not return a valid PNG (attempt {}/{})",
                        attempt, MAX_SKIN_FETCH_ATTEMPTS);
                return;
            }

            writeSkinCache(mc, uuid, pngBytes, slim);
            if (!manualOverrideActive) {
                applyDynamicSkin(mc, pngBytes, slim, "Mojang SessionServer UUID lookup");
            }
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Direct SessionServer skin lookup attempt {}/{} failed for {}: {}",
                    attempt, MAX_SKIN_FETCH_ATTEMPTS, playerName, t.toString());
        } finally {
            nextSkinRetryNanos = System.nanoTime() + SKIN_RETRY_DELAY_NANOS;
            skinFetchInFlight = false;
        }
    }

    private static void cacheSkinUrlAsync(UUID uuid, String skinUrl, boolean slim) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        Util.backgroundExecutor().execute(() -> {
            try {
                byte[] pngBytes = httpGetBytes(skinUrl, "image/png");
                if (isPngBytes(pngBytes)) {
                    writeSkinCache(mc, uuid, pngBytes, slim);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static void writeSkinCache(Minecraft mc, UUID uuid, byte[] pngBytes, boolean slim) {
        try {
            Path cacheDir = getSkinCacheDir(mc);
            Files.createDirectories(cacheDir);
            String uuidKey = uuid.toString().replace("-", "");
            Files.write(cacheDir.resolve(uuidKey + ".png"), pngBytes);
            Files.writeString(cacheDir.resolve(uuidKey + ".meta"), "slim=" + slim + "\n", StandardCharsets.UTF_8);
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Could not write player skin cache: {}", t.toString());
        }
    }

    private static void applyDynamicSkin(Minecraft mc, byte[] pngBytes, boolean slim, String sourceLabel) {
        Runnable uploadTask = () -> {
            if (manualOverrideActive && !sourceLabel.startsWith("manual override")) {
                return;
            }
            NativeImage img = null;
            try (ByteArrayInputStream bais = new ByteArrayInputStream(pngBytes)) {
                img = normalizeSkinImage(NativeImage.read(bais));
                DynamicTexture dynTex = new DynamicTexture(img);
                img = null; // ownership transferred to DynamicTexture
                ResourceLocation oldLoc = registeredDynamicSkinLoc;
                ResourceLocation newLoc = mc.getTextureManager().register("fibvisuals_player_skin", dynTex);
                registeredDynamicSkinLoc = newLoc;
                cachedSkin = new SkinData(newLoc, slim);
                customSkinLoaded = true;
                if (oldLoc != null && !oldLoc.equals(newLoc)) {
                    mc.getTextureManager().release(oldLoc);
                }
                FibVisuals.LOGGER.info("Local player skin ready for 3D menu via {}: {} (slim={})", sourceLabel, newLoc, slim);
            } catch (Throwable t) {
                if (img != null) {
                    try { img.close(); } catch (Throwable ignored) {}
                }
                FibVisuals.LOGGER.warn("Failed uploading player skin from {}: {}", sourceLabel, t.toString());
            }
        };

        if (RenderSystem.isOnRenderThread()) {
            uploadTask.run();
        } else {
            mc.execute(uploadTask);
        }
    }

    /**
     * Converts legacy 64x32 skins into 64x64 layout so modern PlayerModel UVs render left limbs cleanly.
     */
    private static NativeImage normalizeSkinImage(NativeImage raw) {
        if (raw.getWidth() != 64 || raw.getHeight() != 32) {
            return raw;
        }
        NativeImage out = new NativeImage(64, 64, true);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 64; x++) {
                out.setPixelRGBA(x, y, raw.getPixelRGBA(x, y));
            }
        }
        out.fillRect(0, 32, 64, 32, 0);
        // Copy right leg (0,16,16,16) -> left leg (16,48) and right arm (40,16,16,16) -> left arm (32,48)
        out.copyRect(4, 16, 16, 32, 4, 4, true, false);
        out.copyRect(8, 16, 16, 32, 4, 4, true, false);
        out.copyRect(0, 20, 24, 32, 4, 12, true, false);
        out.copyRect(4, 20, 16, 32, 4, 12, true, false);
        out.copyRect(8, 20, 8, 32, 4, 12, true, false);
        out.copyRect(12, 20, 16, 32, 4, 12, true, false);
        out.copyRect(44, 16, -8, 32, 4, 4, true, false);
        out.copyRect(48, 16, -8, 32, 4, 4, true, false);
        out.copyRect(40, 20, 0, 32, 4, 12, true, false);
        out.copyRect(44, 20, -8, 32, 4, 12, true, false);
        out.copyRect(48, 20, -16, 32, 4, 12, true, false);
        out.copyRect(52, 20, -8, 32, 4, 12, true, false);
        raw.close();
        return out;
    }

    @Nullable
    private static byte[] httpGetBytes(String urlStr, String acceptHeader) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(HTTP_CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(HTTP_READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "FIB-Visuals/0.1.0 (Minecraft 1.20.1)");
        conn.setRequestProperty("Accept", acceptHeader);
        try {
            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (InputStream in = conn.getInputStream()) {
                return in.readAllBytes();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static boolean isPngBytes(@Nullable byte[] bytes) {
        return bytes != null && bytes.length > 16
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47;
    }

    @Nullable
    private static Boolean readSlimMeta(Path metaFile) {
        try {
            if (!Files.isRegularFile(metaFile)) return null;
            String text = Files.readString(metaFile, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            if (text.contains("slim=true") || text.equals("slim")) return Boolean.TRUE;
            if (text.contains("slim=false") || text.equals("classic") || text.equals("default")) return Boolean.FALSE;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean detectSlimFromPngBytes(byte[] pngBytes) {
        try (ByteArrayInputStream bais = new ByteArrayInputStream(pngBytes);
             NativeImage img = NativeImage.read(bais)) {
            int w = img.getWidth();
            int h = img.getHeight();
            if (w >= 64 && h == w) {
                int scale = w / 64;
                int x1 = Math.min(w - 1, 54 * scale);
                int x2 = Math.min(w - 1, 55 * scale);
                int y1 = Math.min(h - 1, 20 * scale);
                int y2 = Math.min(h - 1, 24 * scale);
                int a1 = (img.getPixelRGBA(x1, y1) >>> 24) & 0xFF;
                int a2 = (img.getPixelRGBA(x2, y1) >>> 24) & 0xFF;
                int a3 = (img.getPixelRGBA(x1, y2) >>> 24) & 0xFF;
                return a1 == 0 && a2 == 0 && a3 == 0;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Triggered when the user clicks on the 3D character in the main menu.
     * Supports head vs body zone differentiation and consecutive-poke annoyance escalation.
     */
    public void onPlayerClicked(Minecraft mc, boolean headZone) {
        float now = lastRenderTimeSec;
        if (now - lastPokeTimeSec > 8.5f) {
            pokeStreak = 0;
        }
        lastPokeTimeSec = now;
        pokeStreak++;

        ClickReaction chosen;
        if (pokeStreak >= 6) {
            chosen = ClickReaction.AIM_AT_CAMERA;
            pokeStreak = 3; // keep slightly annoyed so next pokes stay spicy
        } else if (pokeStreak == 5) {
            chosen = ClickReaction.POINT_CAMERA;
        } else if (pokeStreak >= 3) {
            chosen = ClickReaction.WAVE_OFF;
        } else {
            // Calm first 1-2 clicks: zone-aware cool operator reactions
            calmClickCounter++;
            if (headZone) {
                chosen = (calmClickCounter % 2 == 0) ? ClickReaction.SALUTE : ClickReaction.FACEPALM_SIGH;
            } else {
                chosen = (calmClickCounter % 2 == 0) ? ClickReaction.SALUTE : ClickReaction.GUN_CHECK;
            }
        }

        activeReaction = chosen;
        reactionStartTimeSec = now;
        playReactionSound(mc, chosen);
    }

    private static void playReactionSound(Minecraft mc, ClickReaction reaction) {
        if (mc == null || mc.getSoundManager() == null) return;
        SoundEvent sound;
        float pitch;
        float vol;
        switch (reaction) {
            case AIM_AT_CAMERA -> {
                sound = SoundEvents.CROSSBOW_LOADING_END;
                pitch = 1.25f;
                vol = 0.50f;
            }
            case GUN_CHECK -> {
                sound = SoundEvents.CROSSBOW_QUICK_CHARGE_1;
                pitch = 1.35f;
                vol = 0.42f;
            }
            case POINT_CAMERA -> {
                sound = SoundEvents.ARMOR_EQUIP_CHAIN;
                pitch = 1.20f;
                vol = 0.40f;
            }
            case WAVE_OFF -> {
                sound = SoundEvents.ARMOR_EQUIP_LEATHER;
                pitch = 1.15f;
                vol = 0.42f;
            }
            case SALUTE -> {
                sound = SoundEvents.ARMOR_EQUIP_LEATHER;
                pitch = 1.30f;
                vol = 0.36f;
            }
            case FACEPALM_SIGH -> {
                sound = SoundEvents.ARMOR_EQUIP_GENERIC;
                pitch = 0.88f;
                vol = 0.34f;
            }
            default -> {
                return;
            }
        }
        try {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, vol));
        } catch (Throwable ignored) {
        }
    }

    public void ensureSkinAndModels(Minecraft mc) {
        if (mc == null) return;
        ensureSkinRequested(mc);

        if (wideModel == null && mc.getEntityModels() != null) {
            wideModel = new PlayerModel<>(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER), false);
            slimPlayerModel = new PlayerModel<>(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER_SLIM), true);
            wideModel.young = false;
            slimPlayerModel.young = false;
        }

        ensureArticulatedLimbs();
    }

    private void ensureArticulatedLimbs() {
        if (articulatedLegsRoot == null) {
            MeshDefinition mesh = new MeshDefinition();
            PartDefinition root = mesh.getRoot();
            CubeDeformation pantsDeform = new CubeDeformation(0.25f);

            PartDefinition rThigh = root.addOrReplaceChild("right_thigh",
                    CubeListBuilder.create().texOffs(0, 16).addBox(-2.0f, -0.4f, -2.0f, 4.0f, 6.4f, 4.0f),
                    PartPose.offset(-1.9f, 12.0f, 0.0f));
            rThigh.addOrReplaceChild("right_thigh_pants",
                    CubeListBuilder.create().texOffs(0, 32).addBox(-2.0f, -0.4f, -2.0f, 4.0f, 6.4f, 4.0f, pantsDeform),
                    PartPose.ZERO);

            PartDefinition rShin = rThigh.addOrReplaceChild("right_shin",
                    CubeListBuilder.create().texOffs(0, 22).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f),
                    PartPose.offset(0.0f, 6.0f, 0.0f));
            rShin.addOrReplaceChild("right_shin_pants",
                    CubeListBuilder.create().texOffs(0, 38).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f, pantsDeform),
                    PartPose.ZERO);

            PartDefinition lThigh = root.addOrReplaceChild("left_thigh",
                    CubeListBuilder.create().texOffs(16, 48).addBox(-2.0f, -0.4f, -2.0f, 4.0f, 6.4f, 4.0f),
                    PartPose.offset(1.9f, 12.0f, 0.0f));
            lThigh.addOrReplaceChild("left_thigh_pants",
                    CubeListBuilder.create().texOffs(0, 48).addBox(-2.0f, -0.4f, -2.0f, 4.0f, 6.4f, 4.0f, pantsDeform),
                    PartPose.ZERO);

            PartDefinition lShin = lThigh.addOrReplaceChild("left_shin",
                    CubeListBuilder.create().texOffs(16, 54).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f),
                    PartPose.offset(0.0f, 6.0f, 0.0f));
            lShin.addOrReplaceChild("left_shin_pants",
                    CubeListBuilder.create().texOffs(0, 54).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f, pantsDeform),
                    PartPose.ZERO);

            this.articulatedLegsRoot = LayerDefinition.create(mesh, 64, 64).bakeRoot();
            this.rightThigh = articulatedLegsRoot.getChild("right_thigh");
            this.rightShin = rightThigh.getChild("right_shin");
            this.leftThigh = articulatedLegsRoot.getChild("left_thigh");
            this.leftShin = leftThigh.getChild("left_shin");
        }

        if (wideArms == null) {
            wideArms = new ArticulatedArmRig(false);
            slimArms = new ArticulatedArmRig(true);
        }
    }

    public void resetReaction() {
        activeReaction = ClickReaction.NONE;
        pokeStreak = 0;
    }

    public void invalidateModels() {
        taczNextRetryNanos.clear();
        taczRetryCounts.clear();
        wideModel = null;
        slimPlayerModel = null;
        articulatedLegsRoot = null;
        rightThigh = null;
        rightShin = null;
        leftThigh = null;
        leftShin = null;
        wideArms = null;
        slimArms = null;
        itemCache.clear();
        directTaczCache.clear();
        failedCustomItems.clear();
        loggedTaczProbe = false;
    }

    public void render(
            Minecraft mc,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            MenuSceneDefinition scene,
            float timeSec,
            float normMouseX,
            float normMouseY,
            int packedLight
    ) {
        this.lastRenderTimeSec = timeSec;
        ensureSkinAndModels(mc);
        SkinData skinData = cachedSkin;
        ResourceLocation skin = skinData.location();
        boolean slim = skinData.slim();
        PlayerModel<AbstractClientPlayer> model = slim ? slimPlayerModel : wideModel;
        ArticulatedArmRig arms = slim ? slimArms : wideArms;
        if (model == null || skin == null || arms == null) return;

        // CRITICAL: EntityModel.young defaults to true in MC 1.20.1!
        model.young = false;
        model.riding = false;
        model.attackTime = 0.0f;

        resetModelParts(model, arms);
        applyRestrainedPoseAndReaction(model, arms, scene, timeSec);
        syncOuterLayers(model);

        // Hide stiff vanilla limbs; render articulated knees & elbows instead
        model.rightLeg.visible = false;
        model.leftLeg.visible = false;
        model.rightPants.visible = false;
        model.leftPants.visible = false;
        model.rightArm.visible = false;
        model.leftArm.visible = false;
        model.rightSleeve.visible = false;
        model.leftSleeve.visible = false;

        poseStack.pushPose();
        poseStack.translate(scene.playerX(), scene.playerY(), scene.playerZ());
        poseStack.mulPose(Axis.YP.rotationDegrees(scene.playerYaw()));

        // Authentic vanilla LivingEntityRenderer adult player scale (0.9375) & Y-flip
        poseStack.scale(-0.9375f, -0.9375f, 0.9375f);
        poseStack.translate(0.0f, -1.501f, 0.0f);

        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(skin));
        model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
        if (articulatedLegsRoot != null) {
            articulatedLegsRoot.render(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
        }
        arms.root.render(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);

        // Render held weapons directly attached to articulated forearm wrists
        renderHeldItem(mc, arms, poseStack, bufferSource, HumanoidArm.RIGHT,
                scene.mainHandItem(), scene.mainHandNbt(), scene.mainHandFallback(), packedLight);
        renderHeldItem(mc, arms, poseStack, bufferSource, HumanoidArm.LEFT,
                scene.offHandItem(), scene.offHandNbt(), scene.offHandFallback(), packedLight);

        poseStack.popPose();
    }

    private void renderHeldItem(
            Minecraft mc,
            ArticulatedArmRig arms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            HumanoidArm arm,
            String itemId,
            String snbt,
            String fallbackId,
            int packedLight
    ) {
        if ((itemId == null || itemId.isBlank()) && (fallbackId == null || fallbackId.isBlank())) {
            return;
        }

        String cacheKey = itemId + "|" + snbt;
        boolean primaryFailed = failedCustomItems.contains(cacheKey);

        if (!primaryFailed && isTaczGunId(itemId)) {
            DirectTaczModel direct = directTaczCache.get(cacheKey);
            if (direct == null) {
                long nowNanos = System.nanoTime();
                long nextRetry = taczNextRetryNanos.getOrDefault(cacheKey, 0L);
                int retries = taczRetryCounts.getOrDefault(cacheKey, 0);
                if (retries < 10 && nowNanos >= nextRetry) {
                    Optional<DirectTaczModel> resolved = resolveDirectTaczModel(itemId, snbt);
                    if (resolved.isPresent()) {
                        direct = resolved.get();
                        directTaczCache.put(cacheKey, direct);
                    } else {
                        taczRetryCounts.put(cacheKey, retries + 1);
                        taczNextRetryNanos.put(cacheKey, nowNanos + 2_000_000_000L);
                    }
                }
            }
            if (direct != null) {
                if (renderDirectTaczGun(direct, arms, poseStack, bufferSource, arm, packedLight, cacheKey)) {
                    return;
                }
                primaryFailed = true;
            }
        }

        ItemStack stack = (primaryFailed || isTaczGunId(itemId))
                ? resolveItemStack(fallbackId, "")
                : resolveItemStack(itemId, snbt);
        if (stack.isEmpty() && fallbackId != null && !fallbackId.isBlank()) {
            stack = resolveItemStack(fallbackId, "");
        }
        if (stack.isEmpty()) return;

        BakedModel baked = mc.getItemRenderer().getModel(stack, null, null, 0);
        if (baked == null || (!baked.isCustomRenderer() && baked == mc.getModelManager().getMissingModel())) {
            if (!primaryFailed) {
                failedCustomItems.add(cacheKey);
                FibVisuals.LOGGER.warn("Held item '{}' resolved to missing baked model on TitleScreen, falling back to '{}'",
                        itemId, fallbackId);
            }
            if (fallbackId != null && !fallbackId.isBlank()) {
                stack = resolveItemStack(fallbackId, "");
                if (stack.isEmpty()) return;
            } else {
                return;
            }
        }

        boolean isLeft = (arm == HumanoidArm.LEFT);
        ItemDisplayContext ctx = isLeft
                ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;

        poseStack.pushPose();
        try {
            arms.translateToHand(arm, poseStack);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            poseStack.translate((isLeft ? -1 : 1) / 16.0f, 0.125f, -0.625f);
            mc.getItemRenderer().renderStatic(
                    stack, ctx, packedLight, OverlayTexture.NO_OVERLAY, poseStack, bufferSource, null, 0
            );
        } catch (Throwable t) {
            if (!primaryFailed) {
                failedCustomItems.add(cacheKey);
                FibVisuals.LOGGER.warn("Held item '{}' failed on TitleScreen, falling back to '{}': {}",
                        itemId, fallbackId, t.toString());
            }
        } finally {
            poseStack.popPose();
        }
    }

    private static boolean isTaczGunId(String itemId) {
        if (itemId == null) return false;
        ResourceLocation loc = ResourceLocation.tryParse(itemId.trim());
        return loc != null && "tacz".equals(loc.getNamespace()) && loc.getPath().contains("gun");
    }

    @SuppressWarnings("unchecked")
    private Optional<DirectTaczModel> resolveDirectTaczModel(String itemId, String snbt) {
        try {
            ResourceLocation itemLoc = ResourceLocation.tryParse(itemId.trim());
            if (itemLoc == null) return Optional.empty();
            Optional<Item> optItem = BuiltInRegistries.ITEM.getOptional(itemLoc);
            if (optItem.isEmpty() || optItem.get() == Items.AIR) return Optional.empty();
            Item gunItem = optItem.get();

            String preferredGunId = "tacz:glock_17";
            String preferredDisplayId = "tacz:glock_17_display";
            CompoundTag parsedTag = null;
            if (snbt != null && !snbt.isBlank()) {
                parsedTag = TagParser.parseTag(snbt);
                if (parsedTag.contains("GunId")) {
                    preferredGunId = parsedTag.getString("GunId");
                }
                if (parsedTag.contains("GunDisplayId")) {
                    preferredDisplayId = parsedTag.getString("GunDisplayId");
                } else {
                    preferredDisplayId = preferredGunId + "_display";
                }
            }

            Class<?> timelessApi = Class.forName("com.tacz.guns.api.TimelessAPI");
            Method getGunDisplayByIds = null;
            try {
                getGunDisplayByIds = timelessApi.getMethod("getGunDisplay", ResourceLocation.class, ResourceLocation.class);
            } catch (NoSuchMethodException ignored) {
            }

            String[][] candidates = new String[][]{
                    {preferredGunId, preferredDisplayId},
                    {"tacz:glock_17", "tacz:glock_17_display"},
                    {"tacz:cz75", "tacz:cz75_display"},
                    {"tacz:p320", "tacz:p320_display"},
                    {"tacz:deagle", "tacz:deagle_display"},
                    {"tacz:m1911", "tacz:m1911_display"}
            };

            if (getGunDisplayByIds != null) {
                for (String[] pair : candidates) {
                    ResourceLocation gId = ResourceLocation.tryParse(pair[0]);
                    ResourceLocation dId = ResourceLocation.tryParse(pair[1]);
                    if (gId == null || dId == null) continue;
                    Optional<?> dispOpt = (Optional<?>) getGunDisplayByIds.invoke(null, dId, gId);
                    if (dispOpt != null && dispOpt.isPresent()) {
                        DirectTaczModel resolved = extractDirectModel(gunItem, parsedTag, pair[0], pair[1], dispOpt.get());
                        if (resolved != null) {
                            logTaczSuccess(resolved);
                            return Optional.of(resolved);
                        }
                    }
                }
            }

            try {
                Class<?> clientIndexManager = Class.forName("com.tacz.guns.client.resource.ClientIndexManager");
                Field gunDisplayField = clientIndexManager.getField("GUN_DISPLAY");
                Map<ResourceLocation, Object> gunDisplayMap = (Map<ResourceLocation, Object>) gunDisplayField.get(null);
                if (gunDisplayMap != null && !gunDisplayMap.isEmpty()) {
                    for (Map.Entry<ResourceLocation, Object> entry : gunDisplayMap.entrySet()) {
                        String path = entry.getKey().getPath().toLowerCase();
                        if (path.contains("glock") || path.contains("pistol") || path.contains("cz75")
                                || path.contains("p320") || path.contains("deagle") || path.contains("1911")
                                || path.contains("usp") || path.contains("m9")) {
                            String dIdStr = entry.getKey().toString();
                            String gIdStr = dIdStr.endsWith("_display")
                                    ? dIdStr.substring(0, dIdStr.length() - "_display".length())
                                    : dIdStr;
                            DirectTaczModel resolved = extractDirectModel(gunItem, parsedTag, gIdStr, dIdStr, entry.getValue());
                            if (resolved != null) {
                                logTaczSuccess(resolved);
                                return Optional.of(resolved);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            if (!loggedTaczProbe) {
                loggedTaczProbe = true;
                FibVisuals.LOGGER.info("TaCZ TitleScreen direct probe found no ready GunDisplayInstance, using fallback weapon");
            }
        } catch (Throwable t) {
            if (!loggedTaczProbe) {
                loggedTaczProbe = true;
                FibVisuals.LOGGER.info("TaCZ TitleScreen direct probe unavailable ({}), using fallback weapon", t.toString());
            }
        }
        return Optional.empty();
    }

    private static DirectTaczModel extractDirectModel(
            Item gunItem, CompoundTag parsedTag, String gunId, String displayId, Object displayInstance
    ) {
        if (displayInstance == null) return null;
        try {
            Method getGunModel = displayInstance.getClass().getMethod("getGunModel");
            Method getModelTexture = displayInstance.getClass().getMethod("getModelTexture");
            Object gunModel = getGunModel.invoke(displayInstance);
            ResourceLocation texture = (ResourceLocation) getModelTexture.invoke(displayInstance);
            if (gunModel == null || texture == null) return null;

            Object transformScale = null;
            try {
                Method getTransform = displayInstance.getClass().getMethod("getTransform");
                Object transform = getTransform.invoke(displayInstance);
                if (transform != null) {
                    Method getScale = transform.getClass().getMethod("getScale");
                    transformScale = getScale.invoke(transform);
                }
            } catch (Throwable ignored) {
            }

            ItemStack stack = buildTaczStack(gunItem, parsedTag, gunId, displayId);
            Method setRenderHand = null;
            try {
                setRenderHand = gunModel.getClass().getMethod("setRenderHand", boolean.class);
            } catch (Throwable ignored) {
            }
            Method applyTransform = null;
            try {
                Class<?> transformsCls = Class.forName("com.tacz.guns.client.renderer.item.GunItemTransforms");
                for (Method m : transformsCls.getMethods()) {
                    if ("apply".equals(m.getName()) && m.getParameterCount() == 4) {
                        applyTransform = m;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            Method renderMethod = null;
            int overload = 0;
            Class<?> modelCls = gunModel.getClass();
            try {
                renderMethod = modelCls.getMethod("render",
                        PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                        RenderType.class, int.class, int.class, MultiBufferSource.class);
                overload = 7;
            } catch (NoSuchMethodException ignored) {
            }
            if (renderMethod == null) {
                try {
                    renderMethod = modelCls.getMethod("render",
                            PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                            RenderType.class, int.class, int.class,
                            float.class, float.class, float.class, float.class, MultiBufferSource.class);
                    overload = 11;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (renderMethod == null) {
                try {
                    renderMethod = modelCls.getMethod("render",
                            PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                            RenderType.class, int.class, int.class);
                    overload = 6;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (renderMethod == null) return null;
            return new DirectTaczModel(stack, gunModel, texture, transformScale, displayId,
                    setRenderHand, applyTransform, renderMethod, overload);
        } catch (Throwable t) {
            return null;
        }
    }

    private void logTaczSuccess(DirectTaczModel resolved) {
        if (!loggedTaczProbe) {
            loggedTaczProbe = true;
            FibVisuals.LOGGER.info("TaCZ TitleScreen direct 3D pistol ready! displayId={}, texture={}",
                    resolved.displayId, resolved.texture);
        }
    }

    private boolean renderDirectTaczGun(
            DirectTaczModel direct,
            ArticulatedArmRig arms,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            HumanoidArm arm,
            int packedLight,
            String cacheKey
    ) {
        boolean isLeft = (arm == HumanoidArm.LEFT);
        ItemDisplayContext ctx = isLeft
                ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;

        poseStack.pushPose();
        try {
            arms.translateToHand(arm, poseStack);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            poseStack.translate((isLeft ? -1 : 1) / 16.0f, 0.145f, -0.65f);
            poseStack.translate(-0.5f, -0.5f, -0.5f);

            if (direct.setRenderHandMethod != null) {
                try {
                    direct.setRenderHandMethod.invoke(direct.gunModel, false);
                } catch (Throwable ignored) {
                }
            }

            boolean appliedTransform = false;
            if (direct.gunItemTransformsApplyMethod != null) {
                try {
                    direct.gunItemTransformsApplyMethod.invoke(null, ctx, direct.transformScale, direct.gunModel, poseStack);
                    appliedTransform = true;
                } catch (Throwable ignored) {
                }
            }
            if (!appliedTransform) {
                poseStack.translate(0.5, 2.0, 0.5);
                poseStack.scale(-1.0f, -1.0f, 1.0f);
            }

            poseStack.translate(0.0f, 1.5f, 0.0f);
            poseStack.scale(TACZ_HERO_GUN_SCALE, TACZ_HERO_GUN_SCALE, TACZ_HERO_GUN_SCALE);
            poseStack.translate(0.0f, -1.5f, 0.0f);

            RenderType renderType = RenderType.entityCutout(direct.texture);
            if (!invokeCachedBedrockGunRender(direct, poseStack, ctx, renderType, packedLight, bufferSource)) {
                failedCustomItems.add(cacheKey);
                return false;
            }
            return true;
        } catch (Throwable t) {
            failedCustomItems.add(cacheKey);
            FibVisuals.LOGGER.warn("Direct TaCZ pistol render failed on TitleScreen ({}), switching to fallback", t.toString());
            return false;
        } finally {
            poseStack.popPose();
        }
    }

    private static boolean invokeCachedBedrockGunRender(
            DirectTaczModel direct,
            PoseStack poseStack,
            ItemDisplayContext ctx,
            RenderType renderType,
            int packedLight,
            MultiBufferSource bufferSource
    ) throws Exception {
        if (direct.bedrockRenderMethod == null) return false;
        return switch (direct.bedrockRenderOverload) {
            case 7 -> {
                direct.bedrockRenderMethod.invoke(direct.gunModel, poseStack, direct.stack, ctx,
                        renderType, packedLight, OverlayTexture.NO_OVERLAY, bufferSource);
                yield true;
            }
            case 11 -> {
                direct.bedrockRenderMethod.invoke(direct.gunModel, poseStack, direct.stack, ctx,
                        renderType, packedLight, OverlayTexture.NO_OVERLAY,
                        1.0f, 1.0f, 1.0f, 1.0f, bufferSource);
                yield true;
            }
            case 6 -> {
                direct.bedrockRenderMethod.invoke(direct.gunModel, poseStack, direct.stack, ctx,
                        renderType, packedLight, OverlayTexture.NO_OVERLAY);
                yield true;
            }
            default -> false;
        };
    }

    private ItemStack resolveItemStack(String itemId, String snbt) {
        if (itemId == null || itemId.isBlank()) return ItemStack.EMPTY;
        String key = itemId + "|" + (snbt != null ? snbt : "");
        return itemCache.computeIfAbsent(key, k -> {
            ResourceLocation loc = ResourceLocation.tryParse(itemId.trim());
            if (loc == null) return ItemStack.EMPTY;
            Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(loc);
            if (opt.isEmpty() || opt.get() == Items.AIR) return ItemStack.EMPTY;

            ItemStack stack = new ItemStack(opt.get());
            if (snbt != null && !snbt.isBlank()) {
                try {
                    CompoundTag tag = TagParser.parseTag(snbt);
                    stack.setTag(tag);
                } catch (Exception e) {
                    FibVisuals.LOGGER.warn("Failed to parse held item NBT '{}' for '{}': {}", snbt, itemId, e.toString());
                }
            }
            return stack;
        });
    }

    private static ItemStack buildTaczStack(Item gunItem, CompoundTag baseTag, String gunId, String displayId) {
        ItemStack stack = new ItemStack(gunItem);
        CompoundTag tag = baseTag != null ? baseTag.copy() : new CompoundTag();
        tag.putString("GunId", gunId);
        if (displayId != null && !displayId.isEmpty()) {
            tag.putString("GunDisplayId", displayId);
        }
        if (!tag.contains("GunFireMode")) tag.putString("GunFireMode", "SEMI");
        if (!tag.contains("GunCurrentAmmoCount")) tag.putInt("GunCurrentAmmoCount", 17);
        stack.setTag(tag);
        return stack;
    }

    /**
     * Composed, heavy, cinema-still idle stances (80% calm stillness + 1 deliberate signature beat every ~13s),
     * blended cleanly into any active click-on-character reaction with articulated elbows & knees.
     */
    private void applyRestrainedPoseAndReaction(
            PlayerModel<AbstractClientPlayer> m,
            ArticulatedArmRig arms,
            MenuSceneDefinition scene,
            float t
    ) {
        // Calm, deep breathing (~4.4s period) — subtle composure, zero fidgeting
        float breath = Mth.sin(t * 1.42f);
        float armBaseY = arms.slim ? 2.5f : 2.0f;

        // 1. Base composed stance per scene (each with ONLY 1 rare, deliberate signature beat)
        switch (scene.playerPose()) {
            case STAND_TACTICAL -> {
                // === SCENE 1: COMPOSED TWO-HANDED BENT-ELBOW LOW-READY ===
                // Rare deliberate beat every 13.5s: brief crisp sight-aim hold (1.1s), then back to calm low-ready
                float sigCycle = (t % 13.5f) / 13.5f;
                float aimBeat = smoothHold(sigCycle, 0.36f, 0.44f, 0.54f, 0.62f);

                m.body.y = breath * 0.08f;
                m.body.yRot = -0.22f;
                m.body.xRot = 0.05f + breath * 0.016f + aimBeat * 0.03f;
                m.body.zRot = 0.0f;

                m.head.y = breath * 0.05f;
                m.head.yRot = 0.16f - aimBeat * 0.08f;
                m.head.xRot = 0.05f - breath * 0.010f - aimBeat * 0.05f;
                m.head.zRot = aimBeat * 0.06f;

                // Grounded tactical stance with subtle bent knees
                leftThigh.setPos(1.9f, 12.0f, 0.0f);
                leftThigh.setRotation(-0.22f, -0.16f, -0.05f);
                leftShin.setRotation(0.20f, 0.0f, 0.0f);

                rightThigh.setPos(-1.9f, 12.0f, 0.0f);
                rightThigh.setRotation(0.10f, 0.18f, 0.05f);
                rightShin.setRotation(0.14f, 0.0f, 0.0f);

                // Articulated bent-elbow two-handed pistol grip (no stiff straight sticks!)
                arms.rightUpper.setPos(-5.0f, armBaseY + breath * 0.10f, 0.0f);
                arms.rightUpper.setRotation(-0.32f - aimBeat * 0.42f, -0.14f, 0.14f);
                arms.rightForearm.setRotation(-0.68f - aimBeat * 0.24f, -0.10f, 0.0f);

                arms.leftUpper.setPos(5.0f, armBaseY + breath * 0.10f, 0.0f);
                arms.leftUpper.setRotation(-0.36f - aimBeat * 0.40f, 0.38f, -0.10f);
                arms.leftForearm.setRotation(-0.74f - aimBeat * 0.22f, 0.34f, 0.0f);
            }
            case SIT_ARMED_CAMPFIRE -> {
                // === SCENE 2: CINEMA-STILL BENT-ELBOW SITTING BY CAMPFIRE ===
                // Rare deliberate beat every 14.0s: calm slow glance up into the dark perimeter, then back to fire
                float sigCycle = (t % 14.0f) / 14.0f;
                float watchBeat = smoothHold(sigCycle, 0.40f, 0.48f, 0.58f, 0.68f);

                m.body.y = breath * 0.07f;
                m.body.xRot = 0.08f + breath * 0.016f - watchBeat * 0.04f;
                m.body.yRot = -0.08f + watchBeat * 0.06f;
                m.body.zRot = 0.0f;

                m.head.y = 0.08f + breath * 0.05f;
                m.head.yRot = 0.06f + watchBeat * 0.26f;
                m.head.xRot = 0.12f - breath * 0.010f - watchBeat * 0.16f;
                m.head.zRot = -watchBeat * 0.05f;

                // Clean log-edge seated knees (zero clipping, zero restless leg swinging)
                rightThigh.setPos(-2.0f, 11.8f, 0.0f);
                rightThigh.setRotation(-1.52f, 0.22f, 0.05f);
                rightShin.setRotation(1.45f, 0.0f, 0.0f);

                leftThigh.setPos(2.0f, 12.0f, 0.0f);
                leftThigh.setRotation(-1.34f, -0.26f, -0.08f);
                leftShin.setRotation(0.98f, 0.0f, 0.0f);

                // Right arm: upper arm down-forward, forearm bent casually resting across raised knee with pistol
                arms.rightUpper.setPos(-5.0f, armBaseY + breath * 0.09f, 0.0f);
                arms.rightUpper.setRotation(-0.24f, 0.12f, 0.16f);
                arms.rightForearm.setRotation(-0.52f + breath * 0.015f, 0.12f, 0.06f);

                // Left arm: relaxed elbow bent back/down resting calmly on the spruce log
                arms.leftUpper.setPos(5.0f, armBaseY + breath * 0.08f, 0.0f);
                arms.leftUpper.setRotation(-0.08f, -0.14f, -0.20f);
                arms.leftForearm.setRotation(-0.34f, 0.08f, 0.08f);
            }
            case STAND_WATCH -> {
                // === SCENE 3: COOL SPEC-OPS BENT-ELBOW HIGH-PORT SENTRY ===
                // Rare deliberate beat every 13.0s: slow calm corridor glance, then back to dead-center
                float sigCycle = (t % 13.0f) / 13.0f;
                float glanceBeat = smoothHold(sigCycle, 0.42f, 0.50f, 0.58f, 0.66f);

                m.body.y = breath * 0.07f;
                m.body.xRot = 0.02f + breath * 0.015f;
                m.body.yRot = 0.20f;
                m.body.zRot = -0.03f;

                m.head.y = breath * 0.05f;
                m.head.yRot = -0.16f - glanceBeat * 0.24f;
                m.head.xRot = 0.01f - breath * 0.010f;
                m.head.zRot = glanceBeat * 0.045f;

                // Asymmetric relaxed weight-bearing stance
                leftThigh.setPos(1.9f, 12.0f, 0.0f);
                leftThigh.setRotation(-0.04f, -0.08f, -0.04f);
                leftShin.setRotation(0.06f, 0.0f, 0.0f);

                rightThigh.setPos(-1.9f, 12.0f, 0.0f);
                rightThigh.setRotation(-0.24f, 0.22f, 0.09f);
                rightShin.setRotation(0.28f, 0.0f, 0.0f);

                // Right arm: authentic bent-elbow high-port (upper arm tucked near ribs, forearm bent up at chest/shoulder!)
                arms.rightUpper.setPos(-5.0f, armBaseY + breath * 0.09f, 0.0f);
                arms.rightUpper.setRotation(-0.28f, 0.14f, 0.16f);
                arms.rightForearm.setRotation(-1.38f + breath * 0.018f, 0.10f, 0.08f);

                // Left arm: cool relaxed hand resting on belt/hip with bent elbow
                arms.leftUpper.setPos(5.0f, armBaseY + breath * 0.08f, 0.0f);
                arms.leftUpper.setRotation(0.14f, -0.16f, -0.24f);
                arms.leftForearm.setRotation(-0.72f, 0.26f, 0.12f);
            }
            case SIT_REST -> {
                m.body.y = breath * 0.07f;
                m.body.xRot = 0.08f + breath * 0.016f;
                m.head.y = 0.10f + breath * 0.05f;
                m.head.xRot = 0.10f - breath * 0.010f;

                rightThigh.setPos(-2.0f, 11.9f, 0.0f);
                rightThigh.setRotation(-1.50f, 0.24f, 0.05f);
                rightShin.setRotation(1.40f, 0.0f, 0.0f);

                leftThigh.setPos(2.0f, 12.0f, 0.0f);
                leftThigh.setRotation(-1.32f, -0.26f, -0.08f);
                leftShin.setRotation(0.96f, 0.0f, 0.0f);

                arms.rightUpper.setPos(-5.0f, armBaseY + breath * 0.08f, 0.0f);
                arms.rightUpper.setRotation(-0.18f, 0.10f, 0.14f);
                arms.rightForearm.setRotation(-0.46f, 0.10f, 0.0f);

                arms.leftUpper.setPos(5.0f, armBaseY + breath * 0.08f, 0.0f);
                arms.leftUpper.setRotation(-0.18f, -0.10f, -0.14f);
                arms.leftForearm.setRotation(-0.46f, -0.10f, 0.0f);
            }
        }

        // 2. Overlay active click-on-character reaction with smooth ease-in / hold / ease-out
        if (activeReaction != ClickReaction.NONE) {
            float elapsed = t - reactionStartTimeSec;
            float dur = activeReaction.durationSec;
            if (elapsed < 0.0f || elapsed >= dur) {
                activeReaction = ClickReaction.NONE;
            } else {
                float u = elapsed / dur;
                applyClickReactionOverlay(m, arms, activeReaction, u);
            }
        }

        // 3. Couple pelvis (articulatedLegsRoot) and shoulders (arms.root) strictly to m.body transform
        //    so torso pitch/roll/twist NEVER causes waist detachment ("腰部脱模") or shoulder gaps!
        if (articulatedLegsRoot != null) {
            float hipOffsetX = -12.0f * Mth.sin(m.body.zRot);
            float hipOffsetY = m.body.y + 12.0f * (Mth.cos(m.body.xRot) * Mth.cos(m.body.zRot) - 1.0f);
            float hipOffsetZ = 12.0f * Mth.sin(m.body.xRot);
            articulatedLegsRoot.setPos(hipOffsetX, hipOffsetY, hipOffsetZ);
            articulatedLegsRoot.setRotation(0.0f, m.body.yRot * 0.78f, 0.0f);
        }
        arms.root.setPos(0.0f, m.body.y, 0.0f);
        arms.root.setRotation(m.body.xRot, m.body.yRot, m.body.zRot);
    }

    private void applyClickReactionOverlay(
            PlayerModel<AbstractClientPlayer> m,
            ArticulatedArmRig arms,
            ClickReaction reaction,
            float u
    ) {
        switch (reaction) {
            case WAVE_OFF -> {
                // 摆手嫌弃 ("别碰我"): raise bent left arm across chest, crisp 2-beat horizontal dismissive wave
                float env = smoothHold(u, 0.0f, 0.18f, 0.78f, 1.0f);
                float wave = Mth.sin(Mth.clamp((u - 0.16f) / 0.62f, 0.0f, 1.0f) * Mth.PI * 3.0f);

                m.head.yRot = Mth.lerp(env, m.head.yRot, -0.26f);
                m.head.zRot = Mth.lerp(env, m.head.zRot, 0.09f);
                m.body.yRot = Mth.lerp(env, m.body.yRot, m.body.yRot - 0.10f);

                arms.leftUpper.xRot = Mth.lerp(env, arms.leftUpper.xRot, -0.94f);
                arms.leftUpper.yRot = Mth.lerp(env, arms.leftUpper.yRot, 0.18f + wave * 0.18f);
                arms.leftUpper.zRot = Mth.lerp(env, arms.leftUpper.zRot, -0.22f);
                arms.leftForearm.xRot = Mth.lerp(env, arms.leftForearm.xRot, -0.84f);
                arms.leftForearm.yRot = Mth.lerp(env, arms.leftForearm.yRot, 0.16f + wave * 0.40f);
                arms.leftForearm.zRot = Mth.lerp(env, arms.leftForearm.zRot, -0.22f + wave * 0.18f);
            }
            case POINT_CAMERA -> {
                // 伸手指镜头 ("你等着"): slight lean forward, crisp left arm straight toward camera, cold stare & hold
                float env = smoothHold(u, 0.0f, 0.16f, 0.74f, 1.0f);
                float fingerTap = Mth.sin(Mth.clamp((u - 0.22f) / 0.45f, 0.0f, 1.0f) * Mth.PI * 2.0f) * 0.06f;

                m.body.xRot = Mth.lerp(env, m.body.xRot, 0.12f);
                m.body.yRot = Mth.lerp(env, m.body.yRot, -0.08f);
                m.head.yRot = Mth.lerp(env, m.head.yRot, 0.02f);
                m.head.xRot = Mth.lerp(env, m.head.xRot, 0.08f);
                m.head.zRot = Mth.lerp(env, m.head.zRot, -0.05f);

                arms.leftUpper.xRot = Mth.lerp(env, arms.leftUpper.xRot, -1.46f + fingerTap);
                arms.leftUpper.yRot = Mth.lerp(env, arms.leftUpper.yRot, 0.06f);
                arms.leftUpper.zRot = Mth.lerp(env, arms.leftUpper.zRot, -0.04f);
                arms.leftForearm.xRot = Mth.lerp(env, arms.leftForearm.xRot, -0.06f);
                arms.leftForearm.yRot = Mth.lerp(env, arms.leftForearm.yRot, 0.0f);
                arms.leftForearm.zRot = Mth.lerp(env, arms.leftForearm.zRot, 0.0f);
            }
            case AIM_AT_CAMERA -> {
                // 狂戳终极威慑: right arm snaps up cleanly aiming the TaCZ Glock 17 straight at screen center
                float env = smoothHold(u, 0.0f, 0.14f, 0.76f, 1.0f);

                m.body.yRot = Mth.lerp(env, m.body.yRot, -0.26f);
                m.body.xRot = Mth.lerp(env, m.body.xRot, 0.06f);
                m.head.yRot = Mth.lerp(env, m.head.yRot, 0.24f);
                m.head.xRot = Mth.lerp(env, m.head.xRot, 0.04f);
                m.head.zRot = Mth.lerp(env, m.head.zRot, 0.10f);

                arms.rightUpper.xRot = Mth.lerp(env, arms.rightUpper.xRot, -1.42f);
                arms.rightUpper.yRot = Mth.lerp(env, arms.rightUpper.yRot, 0.18f);
                arms.rightUpper.zRot = Mth.lerp(env, arms.rightUpper.zRot, 0.06f);
                arms.rightForearm.xRot = Mth.lerp(env, arms.rightForearm.xRot, -0.10f);
                arms.rightForearm.yRot = Mth.lerp(env, arms.rightForearm.yRot, 0.0f);
                arms.rightForearm.zRot = Mth.lerp(env, arms.rightForearm.zRot, 0.0f);

                // Left hand drops to ready balance
                arms.leftUpper.xRot = Mth.lerp(env, arms.leftUpper.xRot, -0.28f);
                arms.leftUpper.yRot = Mth.lerp(env, arms.leftUpper.yRot, -0.12f);
                arms.leftForearm.xRot = Mth.lerp(env, arms.leftForearm.xRot, -0.45f);
            }
            case SALUTE -> {
                // 随性双指敬礼: crisp bent-elbow salute to brow/temple, short hold, cool flick outward
                float env = smoothHold(u, 0.0f, 0.22f, 0.62f, 0.92f);
                float flick = smoothPulse(u, 0.60f, 0.78f, 0.96f);

                m.head.yRot = Mth.lerp(env, m.head.yRot, 0.04f);
                m.head.xRot = Mth.lerp(env, m.head.xRot, -0.05f);
                m.head.zRot = Mth.lerp(env, m.head.zRot, -0.06f);

                arms.leftUpper.xRot = Mth.lerp(env, arms.leftUpper.xRot, -1.35f + flick * 0.25f);
                arms.leftUpper.yRot = Mth.lerp(env, arms.leftUpper.yRot, 0.18f - flick * 0.40f);
                arms.leftUpper.zRot = Mth.lerp(env, arms.leftUpper.zRot, -0.48f - flick * 0.28f);
                arms.leftForearm.xRot = Mth.lerp(env, arms.leftForearm.xRot, -1.25f + flick * 0.90f);
                arms.leftForearm.yRot = Mth.lerp(env, arms.leftForearm.yRot, 0.45f - flick * 0.45f);
                arms.leftForearm.zRot = Mth.lerp(env, arms.leftForearm.zRot, 0.20f);
            }
            case FACEPALM_SIGH -> {
                // 抬手扶额轻叹: left elbow lifts cleanly to brow, head dips slightly with calm shake
                float env = smoothHold(u, 0.0f, 0.22f, 0.70f, 1.0f);
                float shake = Mth.sin(Mth.clamp((u - 0.22f) / 0.48f, 0.0f, 1.0f) * Mth.PI * 2.0f) * 0.09f;

                m.head.xRot = Mth.lerp(env, m.head.xRot, 0.22f);
                m.head.yRot = Mth.lerp(env, m.head.yRot, shake);
                m.head.zRot = Mth.lerp(env, m.head.zRot, 0.06f);

                arms.leftUpper.xRot = Mth.lerp(env, arms.leftUpper.xRot, -1.18f);
                arms.leftUpper.yRot = Mth.lerp(env, arms.leftUpper.yRot, 0.36f);
                arms.leftUpper.zRot = Mth.lerp(env, arms.leftUpper.zRot, -0.22f);
                arms.leftForearm.xRot = Mth.lerp(env, arms.leftForearm.xRot, -1.32f);
                arms.leftForearm.yRot = Mth.lerp(env, arms.leftForearm.yRot, 0.52f);
            }
            case GUN_CHECK -> {
                // 快速利落检枪: right forearm lifts & tilts Glock 45° to inspect slide, head glances down briefly
                float env = smoothHold(u, 0.0f, 0.20f, 0.68f, 1.0f);

                m.head.xRot = Mth.lerp(env, m.head.xRot, 0.24f);
                m.head.yRot = Mth.lerp(env, m.head.yRot, -0.18f);
                m.head.zRot = Mth.lerp(env, m.head.zRot, -0.07f);

                // Keep 1.48x TaCZ pistol cleanly forward & outward of torso in both standing & seated poses
                arms.rightUpper.xRot = Mth.lerp(env, arms.rightUpper.xRot, -0.88f);
                arms.rightUpper.yRot = Mth.lerp(env, arms.rightUpper.yRot, -0.10f);
                arms.rightUpper.zRot = Mth.lerp(env, arms.rightUpper.zRot, 0.28f);
                arms.rightForearm.xRot = Mth.lerp(env, arms.rightForearm.xRot, -0.62f);
                arms.rightForearm.yRot = Mth.lerp(env, arms.rightForearm.yRot, -0.20f);
                arms.rightForearm.zRot = Mth.lerp(env, arms.rightForearm.zRot, 0.48f);
            }
            case NONE -> {
            }
        }
    }

    /**
     * Smooth ease-in -> full hold -> smooth ease-out envelope (0..1).
     */
    private static float smoothHold(float u, float tInStart, float tHoldStart, float tHoldEnd, float tOutEnd) {
        if (u <= tInStart || u >= tOutEnd) return 0.0f;
        if (u < tHoldStart) {
            float x = (u - tInStart) / Math.max(0.001f, tHoldStart - tInStart);
            return x * x * (3.0f - 2.0f * x);
        }
        if (u <= tHoldEnd) return 1.0f;
        float x = (tOutEnd - u) / Math.max(0.001f, tOutEnd - tHoldEnd);
        return x * x * (3.0f - 2.0f * x);
    }

    private static float smoothPulse(float t, float tStart, float tPeak, float tEnd) {
        if (t <= tStart || t >= tEnd) return 0.0f;
        float u = t < tPeak
                ? (t - tStart) / Math.max(0.001f, tPeak - tStart)
                : (tEnd - t) / Math.max(0.001f, tEnd - tPeak);
        return u * u * (3.0f - 2.0f * u);
    }

    private static void resetModelParts(PlayerModel<AbstractClientPlayer> m, ArticulatedArmRig arms) {
        m.head.setPos(0.0f, 0.0f, 0.0f);
        m.head.setRotation(0.0f, 0.0f, 0.0f);
        m.body.setPos(0.0f, 0.0f, 0.0f);
        m.body.setRotation(0.0f, 0.0f, 0.0f);
        arms.reset();
    }

    private static void syncOuterLayers(PlayerModel<AbstractClientPlayer> m) {
        m.hat.copyFrom(m.head);
        m.jacket.copyFrom(m.body);
    }
}
