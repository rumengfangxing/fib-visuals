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
 * (explicitly setting model.young = false) with armed vigilance poses, multi-stage
 * procedural idle animations, mouse-tracking gaze, and validated held-item rendering
 * (auto-verifying TaCZ client gun assets before rendering to prevent missing-texture quads).
 */
public final class MenuPlayerRenderer {
    private boolean skinRequested = false;
    private volatile ResourceLocation skinLocation;
    private volatile boolean slimModel = false;

    private PlayerModel<AbstractClientPlayer> wideModel;
    private PlayerModel<AbstractClientPlayer> slimPlayerModel;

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
    }

    public void invalidateModels() {
        wideModel = null;
        slimPlayerModel = null;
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
        applyPoseAndIdleAnimation(model, scene, timeSec, normMouseX, normMouseY);
        syncOuterLayers(model);

        poseStack.pushPose();
        poseStack.translate(scene.playerX(), scene.playerY(), scene.playerZ());
        poseStack.mulPose(Axis.YP.rotationDegrees(scene.playerYaw()));

        // Authentic vanilla LivingEntityRenderer adult player scale (0.9375) & Y-flip
        poseStack.scale(-0.9375f, -0.9375f, 0.9375f);
        poseStack.translate(0.0f, -1.501f, 0.0f);

        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(skinLocation));
        model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);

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

            // Special TaCZ verification: only return a TaCZ gun ItemStack if its client gun index & display
            // are actually loaded on TitleScreen; otherwise return EMPTY so fallback triggers cleanly (zero missingno!)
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
     * Reflectively verifies TaCZ client gun assets on TitleScreen before building a gun ItemStack.
     * Prevents TaCZ's GunItemRendererWrapper from drawing a giant purple-black missing texture quad
     * when a gun ID is absent from the installed gun packs or when server/common sync has not run yet.
     */
    @SuppressWarnings("unchecked")
    private ItemStack resolveVerifiedTaczGun(Item gunItem, String snbt) {
        try {
            String preferredIdStr = "tacz:glock_17";
            CompoundTag parsedTag = null;
            if (snbt != null && !snbt.isBlank()) {
                parsedTag = TagParser.parseTag(snbt);
                if (parsedTag.contains("GunId")) {
                    preferredIdStr = parsedTag.getString("GunId");
                }
            }
            ResourceLocation preferredId = ResourceLocation.tryParse(preferredIdStr);

            Class<?> timelessApi = Class.forName("com.tacz.guns.api.TimelessAPI");
            Method getClientGunIndex = timelessApi.getMethod("getClientGunIndex", ResourceLocation.class);
            Method getAllClientGunIndex = timelessApi.getMethod("getAllClientGunIndex");

            ResourceLocation matchedId = null;
            Object matchedClientIndex = null;

            if (preferredId != null) {
                Optional<?> prefOpt = (Optional<?>) getClientGunIndex.invoke(null, preferredId);
                if (prefOpt != null && prefOpt.isPresent()) {
                    matchedId = preferredId;
                    matchedClientIndex = prefOpt.get();
                }
            }

            Set<Map.Entry<ResourceLocation, Object>> allClient = (Set<Map.Entry<ResourceLocation, Object>>) getAllClientGunIndex.invoke(null);
            int totalClientGuns = allClient != null ? allClient.size() : 0;

            if (matchedId == null && allClient != null && !allClient.isEmpty()) {
                // Prefer any installed pistol from the modpack's gun packs
                for (Map.Entry<ResourceLocation, Object> entry : allClient) {
                    String path = entry.getKey().getPath().toLowerCase();
                    if (path.contains("glock") || path.contains("pistol") || path.contains("deagle")
                            || path.contains("m9") || path.contains("usp") || path.contains("p320")
                            || path.contains("cz75") || path.contains("1911")) {
                        matchedId = entry.getKey();
                        matchedClientIndex = entry.getValue();
                        break;
                    }
                }
                if (matchedId == null) {
                    Map.Entry<ResourceLocation, Object> first = allClient.iterator().next();
                    matchedId = first.getKey();
                    matchedClientIndex = first.getValue();
                }
            }

            // Also verify GunDisplay / CommonGunIndex if TaCZ requires it on TitleScreen
            boolean displayReady = false;
            if (matchedId != null && matchedClientIndex != null) {
                ItemStack candidate = new ItemStack(gunItem);
                CompoundTag tag = parsedTag != null ? parsedTag.copy() : new CompoundTag();
                tag.putString("GunId", matchedId.toString());
                if (!tag.contains("GunFireMode")) tag.putString("GunFireMode", "SEMI");
                if (!tag.contains("GunCurrentAmmoCount")) tag.putInt("GunCurrentAmmoCount", 15);
                candidate.setTag(tag);

                // Check TimelessAPI.getGunDisplay(ItemStack) if present (TaCZ 1.1.x)
                try {
                    Method getGunDisplay = timelessApi.getMethod("getGunDisplay", ItemStack.class);
                    Optional<?> dispOpt = (Optional<?>) getGunDisplay.invoke(null, candidate);
                    displayReady = (dispOpt != null && dispOpt.isPresent());
                } catch (NoSuchMethodException e) {
                    // Older TaCZ 1.0.x uses ClientGunIndex directly
                    displayReady = true;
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
                FibVisuals.LOGGER.info("TaCZ TitleScreen probe: clientGuns={} (none ready before world load), using fallback weapon",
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

    private void applyPoseAndIdleAnimation(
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
                m.body.yRot = -0.18f + breathSlow * 0.025f;
                m.body.xRot = 0.04f + breath * 0.014f;
                m.head.y = breath * 0.10f;

                // Braced asymmetric stance (left foot slightly forward, right braced back)
                m.leftLeg.xRot = -0.14f;
                m.leftLeg.yRot = -0.16f;
                m.leftLeg.zRot = -0.05f;
                m.rightLeg.xRot = 0.16f;
                m.rightLeg.yRot = 0.18f;
                m.rightLeg.zRot = 0.05f;

                if (twoHanded) {
                    m.rightArm.y = 2.0f + breath * 0.12f;
                    m.leftArm.y = 2.0f + breath * 0.12f;

                    m.rightArm.xRot = -0.82f + breath * 0.022f - weaponShift * 0.07f;
                    m.rightArm.yRot = -0.34f + breathSlow * 0.02f;
                    m.rightArm.zRot = 0.06f;

                    m.leftArm.xRot = -0.92f + breath * 0.020f - weaponShift * 0.06f;
                    m.leftArm.yRot = 0.62f - breathSlow * 0.02f;
                    m.leftArm.zRot = -0.04f;
                } else {
                    // Single-handed tactical pistol low-ready stance
                    m.rightArm.y = 2.0f + breath * 0.11f;
                    m.leftArm.y = 2.0f + breath * 0.10f;

                    m.rightArm.xRot = -0.62f + breath * 0.024f - weaponShift * 0.09f;
                    m.rightArm.yRot = -0.18f + breathSlow * 0.02f;
                    m.rightArm.zRot = 0.08f;

                    m.leftArm.xRot = -0.22f - breath * 0.018f;
                    m.leftArm.yRot = 0.20f;
                    m.leftArm.zRot = -0.12f;
                }

                float scanYaw = (lookLeftPulse * -0.26f) + (lookRightPulse * 0.22f);
                m.head.yRot = 0.10f + scanYaw + smoothHeadYaw;
                m.head.xRot = 0.02f + breath * 0.015f - weaponShift * 0.04f + smoothHeadPitch;
            }
            case SIT_ARMED_CAMPFIRE -> {
                m.body.xRot = 0.10f + breath * 0.018f;
                m.body.yRot = -0.08f + breathSlow * 0.025f;
                m.head.y = 0.15f + breath * 0.12f;

                // Legs bent forward naturally off the front edge of the spruce log
                m.rightLeg.xRot = -1.36f;
                m.rightLeg.yRot = 0.24f;
                m.rightLeg.zRot = 0.06f;
                m.leftLeg.xRot = -1.26f;
                m.leftLeg.yRot = -0.22f;
                m.leftLeg.zRot = -0.05f;

                if (twoHanded) {
                    m.rightArm.xRot = -0.68f + breath * 0.022f - weaponShift * 0.05f;
                    m.rightArm.yRot = -0.30f;
                    m.rightArm.zRot = 0.08f;

                    m.leftArm.xRot = -0.76f + breath * 0.020f - weaponShift * 0.04f;
                    m.leftArm.yRot = 0.56f;
                    m.leftArm.zRot = -0.05f;
                } else {
                    m.rightArm.xRot = -0.48f + breath * 0.024f - weaponShift * 0.08f;
                    m.rightArm.yRot = -0.18f;
                    m.rightArm.zRot = 0.14f;

                    m.leftArm.xRot = -0.56f + breath * 0.018f;
                    m.leftArm.yRot = 0.34f + Mth.sin(t * 1.4f) * 0.04f;
                    m.leftArm.zRot = -0.08f;
                }

                float fireGlancePitch = lookLeftPulse * 0.14f - lookRightPulse * 0.05f;
                float scanYaw = (lookLeftPulse * -0.16f) + (lookRightPulse * 0.24f);
                m.head.yRot = 0.08f + scanYaw + smoothHeadYaw;
                m.head.xRot = 0.08f + fireGlancePitch + breath * 0.016f + smoothHeadPitch;
            }
            case STAND_WATCH -> {
                m.body.xRot = 0.03f + breath * 0.015f;
                m.body.yRot = -0.10f + breathSlow * 0.03f;
                m.head.y = breath * 0.10f;

                m.rightArm.xRot = -0.26f + breath * 0.022f;
                m.rightArm.zRot = 0.08f;
                m.leftArm.xRot = -0.34f - breath * 0.018f;
                m.leftArm.yRot = 0.16f;
                m.leftArm.zRot = -0.08f;

                m.rightLeg.xRot = 0.10f;
                m.rightLeg.yRot = 0.14f;
                m.leftLeg.xRot = -0.08f;
                m.leftLeg.yRot = -0.12f;

                float scanYaw = (lookLeftPulse * -0.22f) + (lookRightPulse * 0.22f);
                m.head.yRot = 0.06f + scanYaw + smoothHeadYaw;
                m.head.xRot = -0.02f + breath * 0.015f + smoothHeadPitch;
            }
            case SIT_REST -> {
                m.body.xRot = 0.14f + breath * 0.02f;
                m.head.y = 0.20f + breath * 0.12f;

                m.rightLeg.xRot = -1.38f;
                m.rightLeg.yRot = 0.22f;
                m.leftLeg.xRot = -1.32f;
                m.leftLeg.yRot = -0.20f;

                m.rightArm.xRot = -0.36f + breath * 0.018f;
                m.rightArm.zRot = 0.10f;
                m.leftArm.xRot = -0.40f + breath * 0.018f;
                m.leftArm.zRot = -0.10f;

                m.head.yRot = smoothHeadYaw * 0.85f + (lookRightPulse * 0.18f);
                m.head.xRot = 0.12f + breath * 0.018f + smoothHeadPitch;
            }
        }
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
