package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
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
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Renders the local player's live skin at authentic adult vanilla 0.9375 proportions
 * (explicitly setting model.young = false) with:
 * - Pre-TitleScreen skin preloading (FMLClientSetupEvent / FMLLoadCompleteEvent)
 * - Articulated knee-joint leg bones (thigh + shin + matching pants overlay from live 64x64 skin UV)
 * - Three completely distinct scene stances + rich procedural hand/arm choreography (no head mouse-tracking)
 * - Hero-scaled direct TaCZ GunDisplayInstance + BedrockGunModel rendering on TitleScreen
 */
public final class MenuPlayerRenderer {
    // Shared static skin cache so FMLClientSetupEvent preload is immediately available on TitleScreen frame 1
    private static volatile boolean skinPreloadRequested = false;
    private static volatile ResourceLocation cachedSkinLocation;
    private static volatile boolean cachedSlimModel = false;

    // Hero scale multiplier so TaCZ pistols read crisply in 3D menu close-up
    private static final float TACZ_HERO_GUN_SCALE = 1.48f;

    private PlayerModel<AbstractClientPlayer> wideModel;
    private PlayerModel<AbstractClientPlayer> slimPlayerModel;

    // Articulated knee-joint leg rig (6px thigh + 6px shin + 0.25px outer pants layer)
    private ModelPart articulatedLegsRoot;
    private ModelPart rightThigh;
    private ModelPart rightShin;
    private ModelPart leftThigh;
    private ModelPart leftShin;

    private final Map<String, ItemStack> itemCache = new HashMap<>();
    private final Map<String, Optional<DirectTaczModel>> directTaczCache = new HashMap<>();
    private final Set<String> failedCustomItems = new HashSet<>();
    private boolean loggedTaczProbe = false;

    /**
     * Direct TaCZ 3D Bedrock model handle resolved from ClientIndexManager.GUN_DISPLAY
     * (already populated during client resource reload even when mc.level == null).
     */
    private static final class DirectTaczModel {
        final ItemStack stack;
        final Object gunModel;
        final ResourceLocation texture;
        final Object transformScale;
        final String displayId;

        DirectTaczModel(ItemStack stack, Object gunModel, ResourceLocation texture, Object transformScale, String displayId) {
            this.stack = stack;
            this.gunModel = gunModel;
            this.texture = texture;
            this.transformScale = transformScale;
            this.displayId = displayId;
        }
    }

    /**
     * Invoked on the Render thread during FMLClientSetupEvent / FMLLoadCompleteEvent
     * so vanilla SkinManager and CustomSkinLoader finish fetching before TitleScreen opens.
     */
    public static void preloadLocalPlayerSkin() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            ensureSkinRequested(mc);
        }
    }

    private static void ensureSkinRequested(Minecraft mc) {
        if (mc == null) return;
        GameProfile profile = mc.getUser() != null ? mc.getUser().getGameProfile() : null;
        if (cachedSkinLocation == null) {
            UUID safeUuid = (profile != null && profile.getId() != null)
                    ? profile.getId()
                    : UUIDUtil.createOfflinePlayerUUID(profile != null && profile.getName() != null ? profile.getName() : "Player");
            cachedSkinLocation = DefaultPlayerSkin.getDefaultSkin(safeUuid);
            cachedSlimModel = "slim".equals(DefaultPlayerSkin.getSkinModelName(safeUuid));
        }

        if (skinPreloadRequested) return;
        if (profile == null || profile.getId() == null || mc.getSkinManager() == null) {
            return;
        }

        skinPreloadRequested = true;
        try {
            FibVisuals.LOGGER.info("Preloading local player skin for {} (uuid={})", profile.getName(), profile.getId());
            mc.getSkinManager().registerSkins(profile, (type, loc, tex) -> {
                if (type == MinecraftProfileTexture.Type.SKIN && loc != null) {
                    cachedSkinLocation = loc;
                    String modelMeta = tex != null ? tex.getMetadata("model") : null;
                    cachedSlimModel = "slim".equals(modelMeta);
                    FibVisuals.LOGGER.info("Local player skin ready for 3D menu: {} (slim={})", loc, cachedSlimModel);
                }
            }, true);
        } catch (Throwable t) {
            FibVisuals.LOGGER.warn("Early player skin preload failed: {}", t.toString());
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

        ensureArticulatedLegs();
    }

    private void ensureArticulatedLegs() {
        if (articulatedLegsRoot != null) return;

        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        CubeDeformation pantsDeform = new CubeDeformation(0.25f);

        // Right leg: inner UV (0, 16) split into 6px thigh (0, 16) + 6px shin (0, 22);
        // right_pants UV (0, 32) split into thigh (0, 32) + shin (0, 38).
        PartDefinition rThigh = root.addOrReplaceChild("right_thigh",
                CubeListBuilder.create().texOffs(0, 16).addBox(-2.0f, 0.0f, -2.0f, 4.0f, 6.0f, 4.0f),
                PartPose.offset(-1.9f, 12.0f, 0.0f));
        rThigh.addOrReplaceChild("right_thigh_pants",
                CubeListBuilder.create().texOffs(0, 32).addBox(-2.0f, 0.0f, -2.0f, 4.0f, 6.0f, 4.0f, pantsDeform),
                PartPose.ZERO);

        PartDefinition rShin = rThigh.addOrReplaceChild("right_shin",
                CubeListBuilder.create().texOffs(0, 22).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f),
                PartPose.offset(0.0f, 6.0f, 0.0f));
        rShin.addOrReplaceChild("right_shin_pants",
                CubeListBuilder.create().texOffs(0, 38).addBox(-2.0f, -0.25f, -2.0f, 4.0f, 6.0f, 4.0f, pantsDeform),
                PartPose.ZERO);

        // Left leg: inner UV (16, 48) split into 6px thigh (16, 48) + 6px shin (16, 54);
        // left_pants UV (0, 48) split into thigh (0, 48) + shin (0, 54).
        PartDefinition lThigh = root.addOrReplaceChild("left_thigh",
                CubeListBuilder.create().texOffs(16, 48).addBox(-2.0f, 0.0f, -2.0f, 4.0f, 6.0f, 4.0f),
                PartPose.offset(1.9f, 12.0f, 0.0f));
        lThigh.addOrReplaceChild("left_thigh_pants",
                CubeListBuilder.create().texOffs(0, 48).addBox(-2.0f, 0.0f, -2.0f, 4.0f, 6.0f, 4.0f, pantsDeform),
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

    public void invalidateModels() {
        wideModel = null;
        slimPlayerModel = null;
        articulatedLegsRoot = null;
        rightThigh = null;
        rightShin = null;
        leftThigh = null;
        leftShin = null;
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
        ensureSkinAndModels(mc);
        ResourceLocation skin = cachedSkinLocation;
        PlayerModel<AbstractClientPlayer> model = cachedSlimModel ? slimPlayerModel : wideModel;
        if (model == null || skin == null) return;

        // CRITICAL: EntityModel.young defaults to true in MC 1.20.1!
        // Always force adult proportions (1.875 blocks tall) instead of 0.5x baby-zombie scale.
        model.young = false;
        model.riding = false;
        model.attackTime = 0.0f;

        resetModelParts(model);
        boolean useArticulatedLegs = applyPoseAndIdleAnimation(model, scene, timeSec);
        syncOuterLayers(model);

        if (useArticulatedLegs && articulatedLegsRoot != null) {
            model.rightLeg.visible = false;
            model.leftLeg.visible = false;
            model.rightPants.visible = false;
            model.leftPants.visible = false;
        }

        poseStack.pushPose();
        poseStack.translate(scene.playerX(), scene.playerY(), scene.playerZ());
        poseStack.mulPose(Axis.YP.rotationDegrees(scene.playerYaw()));

        // Authentic vanilla LivingEntityRenderer adult player scale (0.9375) & Y-flip
        poseStack.scale(-0.9375f, -0.9375f, 0.9375f);
        poseStack.translate(0.0f, -1.501f, 0.0f);

        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(skin));
        model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
        if (useArticulatedLegs && articulatedLegsRoot != null) {
            articulatedLegsRoot.render(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
        }

        // Render held weapons / equipment directly attached to hand bones
        renderHeldItem(mc, model, poseStack, bufferSource, HumanoidArm.RIGHT,
                scene.mainHandItem(), scene.mainHandNbt(), scene.mainHandFallback(), packedLight);
        renderHeldItem(mc, model, poseStack, bufferSource, HumanoidArm.LEFT,
                scene.offHandItem(), scene.offHandNbt(), scene.offHandFallback(), packedLight);

        poseStack.popPose();
    }

    private void renderHeldItem(
            Minecraft mc,
            PlayerModel<AbstractClientPlayer> model,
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

        // Path 1: Direct TaCZ BedrockGunModel rendering on TitleScreen
        if (!primaryFailed && isTaczGunId(itemId)) {
            Optional<DirectTaczModel> directOpt = directTaczCache.computeIfAbsent(cacheKey,
                    k -> resolveDirectTaczModel(itemId, snbt));
            if (directOpt.isPresent()) {
                if (renderDirectTaczGun(directOpt.get(), model, poseStack, bufferSource, arm, packedLight, cacheKey)) {
                    return;
                }
                primaryFailed = true;
            }
        }

        // Path 2: Standard vanilla / non-TaCZ item rendering (or fallback weapon if TaCZ gun unavailable)
        ItemStack stack = (primaryFailed || isTaczGunId(itemId))
                ? resolveItemStack(fallbackId, "")
                : resolveItemStack(itemId, snbt);
        if (stack.isEmpty() && fallbackId != null && !fallbackId.isBlank()) {
            stack = resolveItemStack(fallbackId, "");
        }
        if (stack.isEmpty()) return;

        // Guard against missing baked models (magenta/black checker cube)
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
            model.translateToHand(arm, poseStack);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            poseStack.translate((isLeft ? -1 : 1) / 16.0f, 0.125f, -0.625f);
            mc.getItemRenderer().renderStatic(
                    stack, ctx, packedLight, OverlayTexture.NO_OVERLAY, poseStack, bufferSource, null, 0
            );
        } catch (Throwable t) {
            if (!primaryFailed) {
                failedCustomItems.add(cacheKey);
                FibVisuals.LOGGER.warn("Held item '{}' failed on TitleScreen (mc.level==null), falling back to '{}': {}",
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
            return new DirectTaczModel(stack, gunModel, texture, transformScale, displayId);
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

    /**
     * Renders the resolved TaCZ BedrockGunModel directly in hand space using GunItemTransforms.apply(...)
     * plus a 1.48x hero menu scale boost around the grip pivot so the pistol silhouette reads clearly.
     */
    private boolean renderDirectTaczGun(
            DirectTaczModel direct,
            PlayerModel<AbstractClientPlayer> model,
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
            model.translateToHand(arm, poseStack);
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0f));
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0f));
            poseStack.translate((isLeft ? -1 : 1) / 16.0f, 0.145f, -0.65f);
            // Match ItemRenderer.render() pre-translation expected by GunItemTransforms.apply()
            poseStack.translate(-0.5f, -0.5f, -0.5f);

            // Disable first-person hand rendering on the BedrockGunModel if supported
            try {
                Method setRenderHand = direct.gunModel.getClass().getMethod("setRenderHand", boolean.class);
                setRenderHand.invoke(direct.gunModel, false);
            } catch (Throwable ignored) {
            }

            // Apply TaCZ's exact third-person hand origin & scale transform
            boolean appliedTransform = false;
            try {
                Class<?> transformsCls = Class.forName("com.tacz.guns.client.renderer.item.GunItemTransforms");
                for (Method m : transformsCls.getMethods()) {
                    if ("apply".equals(m.getName()) && m.getParameterCount() == 4) {
                        m.invoke(null, ctx, direct.transformScale, direct.gunModel, poseStack);
                        appliedTransform = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!appliedTransform) {
                poseStack.translate(0.5, 2.0, 0.5);
                poseStack.scale(-1.0f, -1.0f, 1.0f);
            }

            // Hero close-up scale boost centered on TaCZ's grip pivot (0, 1.5, 0)
            poseStack.translate(0.0f, 1.5f, 0.0f);
            poseStack.scale(TACZ_HERO_GUN_SCALE, TACZ_HERO_GUN_SCALE, TACZ_HERO_GUN_SCALE);
            poseStack.translate(0.0f, -1.5f, 0.0f);

            RenderType renderType = RenderType.entityCutout(direct.texture);
            if (!invokeBedrockGunRender(direct.gunModel, poseStack, direct.stack, ctx, renderType, packedLight, bufferSource)) {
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

    private static boolean invokeBedrockGunRender(
            Object gunModel,
            PoseStack poseStack,
            ItemStack stack,
            ItemDisplayContext ctx,
            RenderType renderType,
            int packedLight,
            MultiBufferSource bufferSource
    ) throws Exception {
        Class<?> cls = gunModel.getClass();
        try {
            Method m7 = cls.getMethod("render",
                    PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                    RenderType.class, int.class, int.class, MultiBufferSource.class);
            m7.invoke(gunModel, poseStack, stack, ctx, renderType, packedLight, OverlayTexture.NO_OVERLAY, bufferSource);
            return true;
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Method m11 = cls.getMethod("render",
                    PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                    RenderType.class, int.class, int.class,
                    float.class, float.class, float.class, float.class, MultiBufferSource.class);
            m11.invoke(gunModel, poseStack, stack, ctx, renderType, packedLight, OverlayTexture.NO_OVERLAY,
                    1.0f, 1.0f, 1.0f, 1.0f, bufferSource);
            return true;
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Method m6 = cls.getMethod("render",
                    PoseStack.class, ItemStack.class, ItemDisplayContext.class,
                    RenderType.class, int.class, int.class);
            m6.invoke(gunModel, poseStack, stack, ctx, renderType, packedLight, OverlayTexture.NO_OVERLAY);
            return true;
        } catch (NoSuchMethodException ignored) {
        }
        return false;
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
     * Applies 3 completely distinct scene stances + rich procedural hand/arm choreography.
     * Head mouse-tracking is intentionally disabled so gaze stays cinematic and never jerks toward UI buttons.
     *
     * @return true when articulated bent-knee leg bones should be rendered in place of stiff vanilla legs.
     */
    private boolean applyPoseAndIdleAnimation(
            PlayerModel<AbstractClientPlayer> m,
            MenuSceneDefinition scene,
            float t
    ) {
        // Layer 1: Natural asymmetric human breathing (~3.4s period)
        float breathPhase = t * 1.85f;
        float breath = Mth.sin(breathPhase) + 0.22f * Mth.sin(breathPhase * 2.0f - 0.5f);
        float breathChest = breath * 0.85f;

        // Layer 2: Slow organic weight shift (~9.2s coprime rhythm)
        float weightShift = Mth.sin(t * 0.68f);
        float secondarySway = Mth.cos(t * 0.43f + 0.7f);

        // Layer 3: Multi-beat non-repeating choreography across coprime cycles (7.8s, 10.7s, 13.4s)
        float cycleScan = (t % 7.8f) / 7.8f;
        float cycleAction = (t % 10.7f) / 10.7f;
        float cycleGesture = (t % 13.4f) / 13.4f;

        float lookLeftPulse = smoothPulse(cycleScan, 0.08f, 0.28f, 0.46f);
        float lookRightPulse = smoothPulse(cycleScan, 0.56f, 0.74f, 0.92f);
        float actionBeatA = smoothPulse(cycleAction, 0.14f, 0.34f, 0.56f);
        float actionBeatB = smoothPulse(cycleAction, 0.62f, 0.78f, 0.94f);
        float gestureBeat = smoothPulse(cycleGesture, 0.22f, 0.45f, 0.70f);

        boolean twoHanded = scene.twoHanded();

        switch (scene.playerPose()) {
            case STAND_TACTICAL -> {
                // === SCENE 1: TWO-HANDED TACTICAL PISTOL WEAVER / SIGHT-CHECK STANCE ===
                // actionBeatA = raise pistol into crisp high-ready sight alignment & sweep
                // actionBeatB = tilt pistol inward to inspect slide/chamber while off-hand checks mag/grip
                float bodyDrop = Mth.clamp(breathChest * 0.18f + Math.abs(weightShift) * 0.14f + actionBeatA * 0.18f, -0.20f, 0.45f);
                m.body.y = bodyDrop;
                m.body.yRot = -0.22f + weightShift * 0.06f + (lookRightPulse - lookLeftPulse) * 0.08f;
                m.body.xRot = 0.06f + breathChest * 0.036f + actionBeatA * 0.04f;
                m.body.zRot = weightShift * 0.030f;

                float scanYaw = (lookLeftPulse * -0.34f) + (lookRightPulse * 0.30f) - (actionBeatB * 0.14f);
                float scanPitch = (lookLeftPulse * -0.04f) + (lookRightPulse * 0.03f) + (actionBeatB * 0.18f) - (actionBeatA * 0.05f);
                float headTilt = (lookLeftPulse * -0.075f) + (lookRightPulse * 0.065f)
                        + (actionBeatA * 0.09f) + (actionBeatB * 0.06f);

                m.head.y = bodyDrop - breathChest * 0.08f;
                m.head.yRot = 0.14f + scanYaw;
                m.head.xRot = 0.02f - breathChest * 0.022f + scanPitch;
                m.head.zRot = headTilt;

                // Braced combat stance with active weight-transfer knee flex
                if (rightThigh != null) {
                    float flexL = 0.22f + Math.max(0.0f, weightShift) * 0.09f + actionBeatA * 0.08f;
                    float flexR = 0.16f + Math.max(0.0f, -weightShift) * 0.09f + actionBeatA * 0.06f;

                    leftThigh.setPos(1.9f, 12.0f + bodyDrop * 0.45f, 0.0f);
                    leftThigh.setRotation(-0.24f - flexL * 0.35f, -0.18f, -0.06f);
                    leftShin.setRotation(flexL, 0.0f, 0.0f);

                    rightThigh.setPos(-1.9f, 12.0f + bodyDrop * 0.45f, 0.0f);
                    rightThigh.setRotation(0.12f - flexR * 0.25f, 0.20f, 0.06f);
                    rightShin.setRotation(flexR, 0.0f, 0.0f);
                }

                if (twoHanded) {
                    float sweepYaw = (lookRightPulse * 0.16f) - (lookLeftPulse * 0.14f);
                    m.rightArm.y = 2.0f + bodyDrop + breathChest * 0.22f - actionBeatA * 0.25f;
                    m.leftArm.y = 2.0f + bodyDrop + breathChest * 0.22f - actionBeatA * 0.22f;

                    // Right arm: low-ready -> lifts smoothly into aimed sightline (actionBeatA) -> tilts inward for slide check (actionBeatB)
                    m.rightArm.xRot = -0.92f + breathChest * 0.042f - actionBeatA * 0.46f - actionBeatB * 0.24f;
                    m.rightArm.yRot = -0.18f + sweepYaw - actionBeatA * 0.08f - actionBeatB * 0.22f;
                    m.rightArm.zRot = 0.10f + breathChest * 0.024f + actionBeatB * 0.28f;

                    // Left support hand: cups pistol grip during aim, drops slightly to check mag/belt during actionBeatB
                    m.leftArm.xRot = -0.96f + breathChest * 0.038f - actionBeatA * 0.44f + actionBeatB * 0.42f;
                    m.leftArm.yRot = 0.56f + sweepYaw * 0.8f + actionBeatA * 0.08f - actionBeatB * 0.32f;
                    m.leftArm.zRot = -0.06f - breathChest * 0.020f - actionBeatB * 0.16f;
                } else {
                    m.rightArm.y = 2.0f + bodyDrop + breathChest * 0.24f;
                    m.leftArm.y = 2.0f + bodyDrop + breathChest * 0.20f;

                    m.rightArm.xRot = -0.78f + breathChest * 0.048f - actionBeatA * 0.36f - actionBeatB * 0.20f;
                    m.rightArm.yRot = 0.16f + weightShift * 0.05f - actionBeatB * 0.22f;
                    m.rightArm.zRot = 0.16f + breathChest * 0.030f + actionBeatB * 0.24f;

                    m.leftArm.xRot = -0.18f - breathChest * 0.038f - gestureBeat * 0.32f;
                    m.leftArm.yRot = -0.12f + gestureBeat * 0.20f;
                    m.leftArm.zRot = -0.16f - breathChest * 0.030f;
                }
                return rightThigh != null;
            }
            case SIT_ARMED_CAMPFIRE -> {
                // === SCENE 2: RELAXED BENT-KNEE SITTING BY CAMPFIRE ===
                // gestureBeat = left hand reaches out to warm by the campfire flames, hovers gently, then rests back on log
                // actionBeatA = right hand lifts pistol off knee, tilts sideways to inspect slide/chamber, then lowers
                float leanForward = Mth.sin(t * 0.55f) * 0.045f + gestureBeat * 0.075f + actionBeatA * 0.035f;
                float bodyRise = breathChest * 0.16f;
                m.body.y = bodyRise;
                m.body.xRot = 0.06f + leanForward + breathChest * 0.034f;
                m.body.yRot = -0.10f + weightShift * 0.055f + gestureBeat * 0.08f;
                m.body.zRot = secondarySway * 0.028f - gestureBeat * 0.03f;

                float fireGlancePitch = lookLeftPulse * 0.16f - lookRightPulse * 0.06f + actionBeatA * 0.18f + gestureBeat * 0.12f;
                float scanYaw = (lookLeftPulse * -0.22f) + (lookRightPulse * 0.30f) - (actionBeatA * 0.14f) + (gestureBeat * 0.12f);
                float headTilt = (lookLeftPulse * 0.065f) + (lookRightPulse * -0.075f) + (actionBeatA * -0.08f) + secondarySway * 0.030f;

                m.head.y = 0.08f + bodyRise - breathChest * 0.06f;
                m.head.yRot = 0.08f + scanYaw;
                m.head.xRot = 0.05f + fireGlancePitch - breathChest * 0.020f;
                m.head.zRot = headTilt;

                if (rightThigh != null) {
                    rightThigh.setPos(-2.0f, 11.8f, 0.0f);
                    rightThigh.setRotation(-1.52f + breathChest * 0.015f, 0.22f, 0.05f);
                    rightShin.setRotation(1.45f - breathChest * 0.015f, 0.0f, 0.0f);

                    float footSwing = Mth.sin(t * 1.35f) * 0.12f + Mth.sin(t * 0.62f) * 0.05f;
                    leftThigh.setPos(2.0f, 12.0f, 0.0f);
                    leftThigh.setRotation(-1.32f + footSwing * 0.14f, -0.26f, -0.08f);
                    leftShin.setRotation(0.95f + footSwing, 0.0f, 0.0f);
                }

                m.rightArm.y = 2.0f + bodyRise + breathChest * 0.22f - actionBeatA * 0.22f;
                m.leftArm.y = 2.0f + bodyRise + breathChest * 0.18f;

                // Right arm: rests on knee -> smoothly raises & tilts Glock sideways to inspect (actionBeatA)
                m.rightArm.xRot = -0.62f + breathChest * 0.042f - actionBeatA * 0.56f;
                m.rightArm.yRot = 0.22f - actionBeatA * 0.36f + weightShift * 0.04f;
                m.rightArm.zRot = 0.20f + breathChest * 0.026f + actionBeatA * 0.34f;

                // Left arm: casually braced on log -> reaches forward toward campfire to warm hand (gestureBeat)
                float warmHover = Mth.sin(t * 3.2f) * 0.055f * gestureBeat;
                m.leftArm.xRot = -0.26f + leanForward * 0.4f + breathChest * 0.030f - gestureBeat * 0.72f + warmHover;
                m.leftArm.yRot = -0.18f + secondarySway * 0.05f + gestureBeat * 0.42f;
                m.leftArm.zRot = -0.24f - breathChest * 0.025f + gestureBeat * 0.16f;
                return rightThigh != null;
            }
            case STAND_WATCH -> {
                // === SCENE 3: HIGH-PORT / TEMPLE-INDEX SPEC-OPS SENTRY STANCE ===
                // Completely distinct silhouette from Scene #1:
                // - Right hand holds pistol up at shoulder/chest high-port (barrel angled cleanly up-forward)
                // - Left hand rests near hip/belt and periodically raises to check shoulder/collar comms radio (gestureBeat)
                // - Asymmetric relaxed weight-bearing stance with bent right knee
                float bodyDrop = breathChest * 0.16f + Math.abs(weightShift) * 0.10f;
                m.body.y = bodyDrop;
                m.body.xRot = 0.02f + breathChest * 0.032f - actionBeatB * 0.03f;
                m.body.yRot = 0.18f + weightShift * 0.065f;
                m.body.zRot = -0.035f + weightShift * 0.035f;

                // Articulated asymmetric sentry legs (weight on left leg, right leg stepped slightly out & relaxed)
                if (rightThigh != null) {
                    leftThigh.setPos(1.9f, 12.0f + bodyDrop * 0.4f, 0.0f);
                    leftThigh.setRotation(-0.04f, -0.08f, -0.04f);
                    leftShin.setRotation(0.06f + Math.max(0.0f, weightShift) * 0.05f, 0.0f, 0.0f);

                    rightThigh.setPos(-1.9f, 12.0f + bodyDrop * 0.4f, 0.0f);
                    rightThigh.setRotation(-0.26f + weightShift * 0.04f, 0.24f, 0.10f);
                    rightShin.setRotation(0.32f - weightShift * 0.04f, 0.0f, 0.0f);
                }

                // Right arm: iconic high-port shoulder-index pistol hold -> occasionally lowers into ready sweep (actionBeatA)
                m.rightArm.y = 2.0f + bodyDrop + breathChest * 0.22f - (1.0f - actionBeatA) * 0.15f;
                m.rightArm.xRot = -1.62f + breathChest * 0.045f + actionBeatA * 0.72f - actionBeatB * 0.14f;
                m.rightArm.yRot = 0.24f - actionBeatA * 0.20f + weightShift * 0.04f;
                m.rightArm.zRot = 0.28f + breathChest * 0.028f - actionBeatA * 0.14f;

                // Left arm: relaxed at hip/belt -> periodically raises to touch collar/shoulder radio (gestureBeat)
                m.leftArm.y = 2.0f + bodyDrop + breathChest * 0.18f;
                m.leftArm.xRot = -0.22f - breathChest * 0.032f - gestureBeat * 1.42f + secondarySway * 0.04f;
                m.leftArm.yRot = -0.14f + gestureBeat * 0.68f;
                m.leftArm.zRot = -0.26f - breathChest * 0.026f + gestureBeat * 0.36f;

                // Head: calm sentry surveillance + slight nod during radio check (gestureBeat)
                float radioNod = Mth.sin(gestureBeat * Mth.PI * 2.0f) * 0.07f * gestureBeat;
                float scanYaw = (lookLeftPulse * -0.32f) + (lookRightPulse * 0.28f) + (gestureBeat * -0.14f);
                m.head.y = bodyDrop - breathChest * 0.06f;
                m.head.yRot = -0.14f + scanYaw;
                m.head.xRot = -0.02f - breathChest * 0.020f + radioNod + actionBeatA * 0.06f;
                m.head.zRot = (lookLeftPulse * -0.065f) + (lookRightPulse * 0.065f) + (gestureBeat * 0.09f);
                return rightThigh != null;
            }
            case SIT_REST -> {
                float bodyRise = breathChest * 0.16f;
                m.body.y = bodyRise;
                m.body.xRot = 0.08f + breathChest * 0.036f + secondarySway * 0.03f;
                m.body.yRot = weightShift * 0.045f;
                m.head.y = 0.12f + bodyRise - breathChest * 0.06f;

                if (rightThigh != null) {
                    rightThigh.setPos(-2.0f, 11.9f, 0.0f);
                    rightThigh.setRotation(-1.50f, 0.24f, 0.05f);
                    rightShin.setRotation(1.40f, 0.0f, 0.0f);

                    float footSwing = Mth.sin(t * 1.15f) * 0.10f;
                    leftThigh.setPos(2.0f, 12.0f, 0.0f);
                    leftThigh.setRotation(-1.30f + footSwing * 0.12f, -0.26f, -0.08f);
                    leftShin.setRotation(0.96f + footSwing, 0.0f, 0.0f);
                }

                m.rightArm.y = 2.0f + bodyRise + breathChest * 0.20f;
                m.leftArm.y = 2.0f + bodyRise + breathChest * 0.20f;
                m.rightArm.xRot = -0.36f + breathChest * 0.036f - actionBeatA * 0.24f;
                m.rightArm.yRot = 0.14f;
                m.rightArm.zRot = 0.16f + breathChest * 0.022f;
                m.leftArm.xRot = -0.38f + breathChest * 0.036f - gestureBeat * 0.28f;
                m.leftArm.yRot = -0.14f;
                m.leftArm.zRot = -0.16f - breathChest * 0.022f;

                m.head.yRot = (lookRightPulse * 0.24f) - (lookLeftPulse * 0.20f);
                m.head.xRot = 0.10f - breathChest * 0.020f;
                m.head.zRot = (lookRightPulse * -0.06f) + (lookLeftPulse * 0.05f);
                return rightThigh != null;
            }
        }
        return false;
    }

    private static float smoothPulse(float t, float tStart, float tPeak, float tEnd) {
        if (t <= tStart || t >= tEnd) return 0.0f;
        float u = t < tPeak
                ? (t - tStart) / Math.max(0.001f, tPeak - tStart)
                : (tEnd - t) / Math.max(0.001f, tEnd - tPeak);
        return u * u * (3.0f - 2.0f * u);
    }

    private static void resetModelParts(PlayerModel<AbstractClientPlayer> m) {
        m.head.setPos(0.0f, 0.0f, 0.0f);
        m.head.setRotation(0.0f, 0.0f, 0.0f);
        m.body.setPos(0.0f, 0.0f, 0.0f);
        m.body.setRotation(0.0f, 0.0f, 0.0f);
        m.rightArm.setPos(-5.0f, 2.0f, 0.0f);
        m.rightArm.setRotation(0.0f, 0.0f, 0.0f);
        m.leftArm.setPos(5.0f, 2.0f, 0.0f);
        m.leftArm.setRotation(0.0f, 0.0f, 0.0f);
        m.rightLeg.setPos(-1.9f, 12.0f, 0.0f);
        m.rightLeg.setRotation(0.0f, 0.0f, 0.0f);
        m.leftLeg.setPos(1.9f, 12.0f, 0.0f);
        m.leftLeg.setRotation(0.0f, 0.0f, 0.0f);
        m.rightLeg.visible = true;
        m.leftLeg.visible = true;
        m.rightPants.visible = true;
        m.leftPants.visible = true;
    }

    private static void syncOuterLayers(PlayerModel<AbstractClientPlayer> m) {
        m.hat.copyFrom(m.head);
        m.jacket.copyFrom(m.body);
        m.rightSleeve.copyFrom(m.rightArm);
        m.leftSleeve.copyFrom(m.leftArm);
        m.rightPants.copyFrom(m.rightLeg);
        m.leftPants.copyFrom(m.leftLeg);
    }
}
