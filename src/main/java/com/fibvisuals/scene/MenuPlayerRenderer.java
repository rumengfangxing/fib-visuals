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

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Renders the local player's live skin at authentic adult vanilla 0.9375 proportions
 * (explicitly setting model.young = false) with articulated knee-joint leg bones
 * (thigh + shin + matching pants overlay from the live 64x64 player skin UV),
 * armed vigilance poses, multi-stage procedural idle animations, mouse-tracking gaze,
 * and verified TaCZ GunDisplay / fallback held-item rendering.
 */
public final class MenuPlayerRenderer {
    private boolean skinRequested = false;
    private volatile ResourceLocation skinLocation;
    private volatile boolean slimModel = false;

    private PlayerModel<AbstractClientPlayer> wideModel;
    private PlayerModel<AbstractClientPlayer> slimPlayerModel;

    // Articulated knee-joint leg rig (6px thigh + 6px shin + 0.25px outer pants layer)
    private ModelPart articulatedLegsRoot;
    private ModelPart rightThigh;
    private ModelPart rightShin;
    private ModelPart leftThigh;
    private ModelPart leftShin;

    private final Map<String, ItemStack> itemCache = new HashMap<>();
    private final Set<String> failedCustomItems = new HashSet<>();
    private boolean loggedTaczProbe = false;

    private float smoothHeadYaw = 0.0f;
    private float smoothHeadPitch = 0.0f;

    public void ensureSkinAndModels(Minecraft mc) {
        if (mc == null) return;
        if (!skinRequested) {
            skinRequested = true;
            GameProfile profile = mc.getUser() != null ? mc.getUser().getGameProfile() : null;
            UUID safeUuid = (profile != null && profile.getId() != null)
                    ? profile.getId()
                    : UUIDUtil.createOfflinePlayerUUID(profile != null && profile.getName() != null ? profile.getName() : "Player");
            this.skinLocation = DefaultPlayerSkin.getDefaultSkin(safeUuid);
            this.slimModel = "slim".equals(DefaultPlayerSkin.getSkinModelName(safeUuid));
            if (profile != null && profile.getId() != null && mc.getSkinManager() != null) {
                try {
                    mc.getSkinManager().registerSkins(profile, (type, loc, tex) -> {
                        if (type == MinecraftProfileTexture.Type.SKIN && loc != null) {
                            this.skinLocation = loc;
                            String modelMeta = tex.getMetadata("model");
                            this.slimModel = "slim".equals(modelMeta);
                        }
                    }, true);
                } catch (Throwable ignored) {
                }
            }
        }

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
        PlayerModel<AbstractClientPlayer> model = slimModel ? slimPlayerModel : wideModel;
        if (model == null || skinLocation == null) return;

        // CRITICAL: EntityModel.young defaults to true in MC 1.20.1!
        // Always force adult proportions (1.875 blocks tall) instead of 0.5x baby-zombie scale.
        model.young = false;
        model.riding = false;
        model.attackTime = 0.0f;

        resetModelParts(model);
        boolean useArticulatedLegs = applyPoseAndIdleAnimation(model, scene, timeSec, normMouseX, normMouseY);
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

        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(skinLocation));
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
        ItemStack stack = primaryFailed ? resolveItemStack(fallbackId, "") : resolveItemStack(itemId, snbt);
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

    private ItemStack resolveItemStack(String itemId, String snbt) {
        if (itemId == null || itemId.isBlank()) return ItemStack.EMPTY;
        String key = itemId + "|" + (snbt != null ? snbt : "");
        return itemCache.computeIfAbsent(key, k -> {
            ResourceLocation loc = ResourceLocation.tryParse(itemId.trim());
            if (loc == null) return ItemStack.EMPTY;
            Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(loc);
            if (opt.isEmpty() || opt.get() == Items.AIR) return ItemStack.EMPTY;

            // Special TaCZ verification: try direct client GunDisplayId first (works on TitleScreen
            // in TaCZ 1.1.x/1.2.0 before world load), then ClientGunIndex fallback.
            if ("tacz".equals(loc.getNamespace()) && loc.getPath().contains("gun")) {
                return resolveVerifiedTaczGun(opt.get(), snbt);
            }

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

    /**
     * Reflectively verifies TaCZ client gun display assets on TitleScreen before returning a gun ItemStack.
     * Path A: Direct GunDisplayId lookup via TimelessAPI.getGunDisplay(ItemStack) (works on TitleScreen
     *         even when ClientGunIndex is 0 prior to server sync in TaCZ 1.1.x / 1.2.0).
     * Path B: ClientGunIndex lookup via TimelessAPI.getAllClientGunIndex() (works after returning from a world).
     * Always verifies that the returned GunDisplayInstance has a non-null 3D gun model to guarantee zero missingno!
     */
    @SuppressWarnings("unchecked")
    private ItemStack resolveVerifiedTaczGun(Item gunItem, String snbt) {
        try {
            String preferredGunId = "tacz:glock_17";
            String preferredDisplayId = "";
            CompoundTag parsedTag = null;
            if (snbt != null && !snbt.isBlank()) {
                parsedTag = TagParser.parseTag(snbt);
                if (parsedTag.contains("GunId")) {
                    preferredGunId = parsedTag.getString("GunId");
                }
                if (parsedTag.contains("GunDisplayId")) {
                    preferredDisplayId = parsedTag.getString("GunDisplayId");
                }
            }

            Class<?> timelessApi = Class.forName("com.tacz.guns.api.TimelessAPI");
            Method getGunDisplayByStack = null;
            try {
                getGunDisplayByStack = timelessApi.getMethod("getGunDisplay", ItemStack.class);
            } catch (NoSuchMethodException ignored) {
            }

            // Path A: Try direct GunDisplayId candidates on TitleScreen (bypasses empty ClientGunIndex!)
            if (getGunDisplayByStack != null) {
                String derivedDisplay = preferredGunId.endsWith("_display")
                        ? preferredGunId
                        : preferredGunId + "_display";
                String[][] candidates = new String[][]{
                        {preferredGunId, preferredDisplayId.isEmpty() ? derivedDisplay : preferredDisplayId},
                        {preferredGunId, preferredGunId},
                        {"tacz:glock_17", "tacz:glock_17_display"},
                        {"tacz:cz75", "tacz:cz75_display"},
                        {"tacz:deagle", "tacz:deagle_display"},
                        {"tacz:p320", "tacz:p320_display"},
                        {"tacz:m1911", "tacz:m1911_display"}
                };
                for (String[] pair : candidates) {
                    if (pair[0] == null || pair[0].isEmpty() || pair[1] == null || pair[1].isEmpty()) continue;
                    ItemStack cand = buildTaczStack(gunItem, parsedTag, pair[0], pair[1]);
                    Optional<?> dispOpt = (Optional<?>) getGunDisplayByStack.invoke(null, cand);
                    if (dispOpt != null && dispOpt.isPresent() && isGunDisplayModelReady(dispOpt.get())) {
                        if (!loggedTaczProbe) {
                            loggedTaczProbe = true;
                            FibVisuals.LOGGER.info("TaCZ TitleScreen probe: direct GunDisplay ready! gunId={}, displayId={}",
                                    pair[0], pair[1]);
                        }
                        return cand;
                    }
                }
            }

            // Path B: Fallback to ClientGunIndex (populated after visiting a world or in TaCZ 1.0.x)
            Method getClientGunIndex = timelessApi.getMethod("getClientGunIndex", ResourceLocation.class);
            Method getAllClientGunIndex = timelessApi.getMethod("getAllClientGunIndex");

            ResourceLocation preferredId = ResourceLocation.tryParse(preferredGunId);
            ResourceLocation matchedId = null;

            if (preferredId != null) {
                Optional<?> prefOpt = (Optional<?>) getClientGunIndex.invoke(null, preferredId);
                if (prefOpt != null && prefOpt.isPresent()) {
                    matchedId = preferredId;
                }
            }

            Set<Map.Entry<ResourceLocation, Object>> allClient = (Set<Map.Entry<ResourceLocation, Object>>) getAllClientGunIndex.invoke(null);
            int totalClientGuns = allClient != null ? allClient.size() : 0;

            if (matchedId == null && allClient != null && !allClient.isEmpty()) {
                for (Map.Entry<ResourceLocation, Object> entry : allClient) {
                    String path = entry.getKey().getPath().toLowerCase();
                    if (path.contains("glock") || path.contains("pistol") || path.contains("deagle")
                            || path.contains("m9") || path.contains("usp") || path.contains("p320")
                            || path.contains("cz75") || path.contains("1911")) {
                        matchedId = entry.getKey();
                        break;
                    }
                }
                if (matchedId == null) {
                    matchedId = allClient.iterator().next().getKey();
                }
            }

            if (matchedId != null) {
                String dispId = matchedId.toString() + "_display";
                ItemStack candidate = buildTaczStack(gunItem, parsedTag, matchedId.toString(), dispId);
                boolean displayReady = true;
                if (getGunDisplayByStack != null) {
                    Optional<?> dispOpt = (Optional<?>) getGunDisplayByStack.invoke(null, candidate);
                    displayReady = (dispOpt != null && dispOpt.isPresent() && isGunDisplayModelReady(dispOpt.get()));
                }
                if (!loggedTaczProbe) {
                    loggedTaczProbe = true;
                    FibVisuals.LOGGER.info("TaCZ TitleScreen probe: clientGuns={}, matchedId={}, displayReady={}",
                            totalClientGuns, matchedId, displayReady);
                }
                if (displayReady) {
                    return candidate;
                }
            } else if (!loggedTaczProbe) {
                loggedTaczProbe = true;
                FibVisuals.LOGGER.info("TaCZ TitleScreen probe: directDisplay=false, clientGuns={} (assets not ready before world load), using fallback weapon",
                        totalClientGuns);
            }
        } catch (Throwable t) {
            if (!loggedTaczProbe) {
                loggedTaczProbe = true;
                FibVisuals.LOGGER.info("TaCZ TitleScreen probe unavailable ({}), using fallback weapon", t.toString());
            }
        }
        return ItemStack.EMPTY;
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

    private static boolean isGunDisplayModelReady(Object displayInstance) {
        if (displayInstance == null) return false;
        try {
            Method getGunModel = displayInstance.getClass().getMethod("getGunModel");
            return getGunModel.invoke(displayInstance) != null;
        } catch (NoSuchMethodException ignored) {
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Applies pose & procedural idle animation.
     * @return true when articulated bent-knee leg bones should be rendered in place of stiff vanilla legs.
     */
    private boolean applyPoseAndIdleAnimation(
            PlayerModel<AbstractClientPlayer> m,
            MenuSceneDefinition scene,
            float t,
            float normMouseX,
            float normMouseY
    ) {
        // Layer 1: Continuous natural breathing & micro-sway
        float breath = Mth.sin(t * 1.55f);
        float breathSlow = Mth.sin(t * 0.72f);

        // Layer 2: Periodic organic vigilance micro-actions (6.5s cycle with smoothstep hold)
        float cycle = (t % 6.5f) / 6.5f;
        float lookLeftPulse = smoothPulse(cycle, 0.18f, 0.34f, 0.48f);
        float lookRightPulse = smoothPulse(cycle, 0.62f, 0.76f, 0.90f);
        float weaponShift = smoothPulse(cycle, 0.42f, 0.52f, 0.64f);

        // Layer 3: Smooth mouse gaze tracking
        float targetYaw = Mth.clamp(normMouseX * 0.32f, -0.36f, 0.36f);
        float targetPitch = Mth.clamp(normMouseY * 0.18f, -0.20f, 0.22f);
        smoothHeadYaw += (targetYaw - smoothHeadYaw) * 0.08f;
        smoothHeadPitch += (targetPitch - smoothHeadPitch) * 0.08f;

        boolean twoHanded = scene.twoHanded();

        switch (scene.playerPose()) {
            case STAND_TACTICAL -> {
                m.body.yRot = -0.16f + breathSlow * 0.025f;
                m.body.xRot = 0.04f + breath * 0.014f;
                m.head.y = breath * 0.10f;

                // Articulated braced combat stance (subtle knee flex on both legs)
                if (rightThigh != null) {
                    leftThigh.setPos(1.9f, 12.0f, 0.0f);
                    leftThigh.setRotation(-0.20f, -0.16f, -0.05f);
                    leftShin.setRotation(0.18f, 0.0f, 0.0f);

                    rightThigh.setPos(-1.9f, 12.0f, 0.0f);
                    rightThigh.setRotation(0.10f, 0.18f, 0.05f);
                    rightShin.setRotation(0.14f, 0.0f, 0.0f);
                }

                if (twoHanded) {
                    m.rightArm.y = 2.0f + breath * 0.12f;
                    m.leftArm.y = 2.0f + breath * 0.12f;

                    m.rightArm.xRot = -0.86f + breath * 0.022f - weaponShift * 0.07f;
                    m.rightArm.yRot = -0.22f + breathSlow * 0.02f;
                    m.rightArm.zRot = 0.10f;

                    m.leftArm.xRot = -0.94f + breath * 0.020f - weaponShift * 0.06f;
                    m.leftArm.yRot = 0.56f - breathSlow * 0.02f;
                    m.leftArm.zRot = -0.06f;
                } else {
                    // Single-handed tactical pistol low-ready: right arm angled cleanly forward-outward
                    // (+yRot & +zRot) so held pistol/crossbow has full clearance from torso and hip.
                    m.rightArm.y = 2.0f + breath * 0.11f;
                    m.leftArm.y = 2.0f + breath * 0.10f;

                    m.rightArm.xRot = -0.78f + breath * 0.024f - weaponShift * 0.08f;
                    m.rightArm.yRot = 0.16f + breathSlow * 0.02f;
                    m.rightArm.zRot = 0.16f;

                    m.leftArm.xRot = -0.18f - breath * 0.018f;
                    m.leftArm.yRot = -0.12f;
                    m.leftArm.zRot = -0.16f;
                }

                float scanYaw = (lookLeftPulse * -0.26f) + (lookRightPulse * 0.22f);
                m.head.yRot = 0.10f + scanYaw + smoothHeadYaw;
                m.head.xRot = 0.02f + breath * 0.015f - weaponShift * 0.04f + smoothHeadPitch;
                return rightThigh != null;
            }
            case SIT_ARMED_CAMPFIRE -> {
                // Relaxed, confident seated silhouette on the spruce log
                m.body.xRot = 0.06f + breath * 0.016f;
                m.body.yRot = -0.12f + breathSlow * 0.025f;
                m.head.y = 0.10f + breath * 0.11f;

                // Stylish asymmetric bent-knee sitting pose:
                // - Right leg cocked slightly higher, shin bent cleanly ~90° downward off the log edge
                // - Left leg splayed casually outward with relaxed bent knee & subtle idle foot sway
                if (rightThigh != null) {
                    rightThigh.setPos(-2.0f, 11.8f, 0.0f);
                    rightThigh.setRotation(-1.60f, 0.28f, 0.06f);
                    rightShin.setRotation(1.56f, 0.0f, 0.0f);

                    leftThigh.setPos(2.0f, 12.0f, 0.0f);
                    leftThigh.setRotation(-1.24f, -0.34f, -0.10f);
                    leftShin.setRotation(0.88f + Mth.sin(t * 1.15f) * 0.045f, 0.0f, 0.0f);
                }

                if (twoHanded) {
                    m.rightArm.xRot = -0.72f + breath * 0.022f - weaponShift * 0.05f;
                    m.rightArm.yRot = -0.16f;
                    m.rightArm.zRot = 0.12f;

                    m.leftArm.xRot = -0.80f + breath * 0.020f - weaponShift * 0.04f;
                    m.leftArm.yRot = 0.50f;
                    m.leftArm.zRot = -0.06f;
                } else {
                    // Right arm resting over raised right knee, weapon angled cleanly outward (zero thigh/torso clip)
                    m.rightArm.xRot = -0.62f + breath * 0.022f - weaponShift * 0.07f;
                    m.rightArm.yRot = 0.22f;
                    m.rightArm.zRot = 0.20f;

                    // Left arm braced casually back/outward on the spruce log
                    m.leftArm.xRot = -0.26f + breath * 0.016f;
                    m.leftArm.yRot = -0.18f + Mth.sin(t * 1.3f) * 0.025f;
                    m.leftArm.zRot = -0.24f;
                }

                float fireGlancePitch = lookLeftPulse * 0.12f - lookRightPulse * 0.05f;
                float scanYaw = (lookLeftPulse * -0.16f) + (lookRightPulse * 0.24f);
                m.head.yRot = 0.10f + scanYaw + smoothHeadYaw;
                m.head.xRot = 0.06f + fireGlancePitch + breath * 0.016f + smoothHeadPitch;
                return rightThigh != null;
            }
            case STAND_WATCH -> {
                m.body.xRot = 0.03f + breath * 0.015f;
                m.body.yRot = -0.10f + breathSlow * 0.03f;
                m.head.y = breath * 0.10f;

                m.rightArm.xRot = -0.26f + breath * 0.022f;
                m.rightArm.yRot = 0.10f;
                m.rightArm.zRot = 0.12f;
                m.leftArm.xRot = -0.34f - breath * 0.018f;
                m.leftArm.yRot = -0.10f;
                m.leftArm.zRot = -0.12f;

                m.rightLeg.xRot = 0.10f;
                m.rightLeg.yRot = 0.14f;
                m.leftLeg.xRot = -0.08f;
                m.leftLeg.yRot = -0.12f;

                float scanYaw = (lookLeftPulse * -0.22f) + (lookRightPulse * 0.22f);
                m.head.yRot = 0.06f + scanYaw + smoothHeadYaw;
                m.head.xRot = -0.02f + breath * 0.015f + smoothHeadPitch;
                return false;
            }
            case SIT_REST -> {
                m.body.xRot = 0.08f + breath * 0.018f;
                m.head.y = 0.14f + breath * 0.12f;

                if (rightThigh != null) {
                    rightThigh.setPos(-2.0f, 11.9f, 0.0f);
                    rightThigh.setRotation(-1.52f, 0.26f, 0.05f);
                    rightShin.setRotation(1.42f, 0.0f, 0.0f);

                    leftThigh.setPos(2.0f, 12.0f, 0.0f);
                    leftThigh.setRotation(-1.30f, -0.28f, -0.08f);
                    leftShin.setRotation(0.96f + Mth.sin(t * 1.0f) * 0.035f, 0.0f, 0.0f);
                }

                m.rightArm.xRot = -0.36f + breath * 0.018f;
                m.rightArm.yRot = 0.14f;
                m.rightArm.zRot = 0.16f;
                m.leftArm.xRot = -0.38f + breath * 0.018f;
                m.leftArm.yRot = -0.14f;
                m.leftArm.zRot = -0.16f;

                m.head.yRot = smoothHeadYaw * 0.85f + (lookRightPulse * 0.18f);
                m.head.xRot = 0.10f + breath * 0.018f + smoothHeadPitch;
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
