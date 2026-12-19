package com.fibvisuals.scene;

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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.UUIDUtil;
import net.minecraft.util.Mth;

import java.util.UUID;

/**
 * Renders the local player's live skin (auto-detecting wide/slim arms + all outer layers)
 * with procedural idle poses & subtle mouse-tracking gaze — with zero ClientLevel or Entity dependencies.
 */
public final class MenuPlayerRenderer {
    private boolean skinRequested = false;
    private volatile ResourceLocation skinLocation;
    private volatile boolean slimModel = false;

    private PlayerModel<AbstractClientPlayer> wideModel;
    private PlayerModel<AbstractClientPlayer> slimPlayerModel;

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
        }
    }

    public void invalidateModels() {
        wideModel = null;
        slimPlayerModel = null;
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

        resetModelParts(model);
        applyPoseAndAnimation(model, scene.playerPose(), timeSec, normMouseX, normMouseY);
        syncOuterLayers(model);

        poseStack.pushPose();
        poseStack.translate(scene.playerX(), scene.playerY(), scene.playerZ());
        poseStack.mulPose(Axis.YP.rotationDegrees(scene.playerYaw()));

        // Vanilla LivingEntityRenderer coordinate flip: model +Y goes downward, feet sit at y = +1.5
        poseStack.scale(-1.0f, -1.0f, 1.0f);
        poseStack.translate(0.0f, -1.501f, 0.0f);

        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(skinLocation));
        model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
        poseStack.popPose();
    }

    private void applyPoseAndAnimation(
            PlayerModel<AbstractClientPlayer> m,
            MenuSceneDefinition.PlayerPose pose,
            float t,
            float normMouseX,
            float normMouseY
    ) {
        float breath = Mth.sin(t * 1.65f);
        float slowSway = Mth.sin(t * 0.72f);

        // Smooth natural gaze tracking toward mouse cursor
        float targetYaw = Mth.clamp(normMouseX * 0.34f, -0.38f, 0.38f);
        float targetPitch = Mth.clamp(normMouseY * 0.20f, -0.22f, 0.24f);
        smoothHeadYaw += (targetYaw - smoothHeadYaw) * 0.08f;
        smoothHeadPitch += (targetPitch - smoothHeadPitch) * 0.08f;

        switch (pose) {
            case SIT_CAMPFIRE -> {
                // Sitting on the log facing the campfire, leaning slightly forward and warming hands
                float sitDrop = 10.5f; // lowers hips onto the log seat
                m.body.y = sitDrop;
                m.head.y = sitDrop + 0.35f + breath * 0.14f;
                m.rightArm.y = sitDrop + 2.0f + breath * 0.10f;
                m.leftArm.y = sitDrop + 2.0f + breath * 0.10f;
                m.rightLeg.y = sitDrop + 11.2f;
                m.leftLeg.y = sitDrop + 11.2f;

                // Forward lean toward fire + gentle breathing
                m.body.xRot = 0.16f + breath * 0.022f;
                m.body.yRot = slowSway * 0.03f;

                // Legs bent seated & slightly apart
                m.rightLeg.xRot = -1.36f;
                m.rightLeg.yRot = 0.22f;
                m.rightLeg.zRot = 0.06f;
                m.leftLeg.xRot = -1.28f;
                m.leftLeg.yRot = -0.26f;
                m.leftLeg.zRot = -0.06f;

                // Hands held forward toward the flames with subtle warming/rubbing motion
                float warmCycle = Mth.sin(t * 2.4f);
                float warmAlt = Mth.cos(t * 1.9f);
                m.rightArm.xRot = -0.84f + warmCycle * 0.045f + breath * 0.02f;
                m.rightArm.yRot = -0.28f + warmAlt * 0.035f;
                m.rightArm.zRot = -0.14f;

                m.leftArm.xRot = -0.80f - warmCycle * 0.045f + breath * 0.02f;
                m.leftArm.yRot = 0.30f - warmAlt * 0.035f;
                m.leftArm.zRot = 0.14f;

                // Head: gently watches fire, subtly tracks mouse
                float glance = Mth.sin(t * 0.45f) * 0.07f;
                m.head.yRot = -0.08f + glance + smoothHeadYaw;
                m.head.xRot = 0.14f + breath * 0.018f + smoothHeadPitch;
            }
            case STAND_WATCH -> {
                // Alert sentry stance at the quarantine checkpoint
                m.body.xRot = 0.04f + breath * 0.015f;
                m.body.yRot = -0.12f + slowSway * 0.04f;

                m.rightArm.xRot = -0.18f + breath * 0.025f;
                m.rightArm.zRot = 0.08f;
                m.leftArm.xRot = -0.35f - breath * 0.02f;
                m.leftArm.yRot = 0.18f;
                m.leftArm.zRot = -0.10f;

                m.rightLeg.xRot = -0.06f;
                m.rightLeg.yRot = 0.12f;
                m.rightLeg.zRot = 0.04f;
                m.leftLeg.xRot = 0.08f;
                m.leftLeg.yRot = -0.14f;
                m.leftLeg.zRot = -0.04f;

                float scan = Mth.sin(t * 0.55f) * 0.16f;
                m.head.yRot = 0.12f + scan + smoothHeadYaw;
                m.head.xRot = -0.02f + breath * 0.015f + smoothHeadPitch;
            }
            case SIT_REST -> {
                float sitDrop = 10.5f;
                m.body.y = sitDrop;
                m.head.y = sitDrop + 0.5f + breath * 0.15f;
                m.rightArm.y = sitDrop + 2.1f;
                m.leftArm.y = sitDrop + 2.1f;
                m.rightLeg.y = sitDrop + 11.2f;
                m.leftLeg.y = sitDrop + 11.2f;

                m.body.xRot = 0.22f + breath * 0.025f;
                m.rightLeg.xRot = -1.40f;
                m.rightLeg.yRot = 0.25f;
                m.leftLeg.xRot = -1.35f;
                m.leftLeg.yRot = -0.22f;

                m.rightArm.xRot = -0.58f;
                m.rightArm.zRot = -0.08f;
                m.leftArm.xRot = -0.55f;
                m.leftArm.zRot = 0.08f;

                m.head.yRot = smoothHeadYaw * 0.85f;
                m.head.xRot = 0.20f + breath * 0.02f + smoothHeadPitch;
            }
        }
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
