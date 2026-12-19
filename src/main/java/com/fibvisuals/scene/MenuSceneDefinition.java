package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import javax.annotation.Nullable;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Data-driven 3D main menu scene definition + registry.
 * Automatically discovers custom scenes from assets/<namespace>/fib_visuals/scenes/*.json
 * so future DLCs or resource packs can drop in Structure Block .nbt scenes & held items with zero code.
 */
public final class MenuSceneDefinition {
    public enum PlayerPose {
        STAND_TACTICAL,
        SIT_ARMED_CAMPFIRE,
        STAND_WATCH,
        SIT_REST
    }

    private final String id;
    private final String displayName;
    @Nullable
    private final ResourceLocation structureNbt;
    private final String builtInPreset;

    private final float camX, camY, camZ;
    private final float lookX, lookY, lookZ;
    private final float fov;
    private final float parallaxStrength;

    private final float playerX, playerY, playerZ;
    private final float playerYaw;
    private final PlayerPose playerPose;

    private final String mainHandItem;
    private final String mainHandNbt;
    private final String mainHandFallback;
    private final boolean twoHanded;

    private final String offHandItem;
    private final String offHandNbt;
    private final String offHandFallback;

    private final float lightX, lightY, lightZ;
    private final boolean hasCampfireFlames;
    private final int glowRgb;
    private final int skyTopRgb;
    private final int skyBottomRgb;
    private final float fogStart;
    private final float fogEnd;
    private final int emberCount;
    private final int sporeCount;

    public MenuSceneDefinition(
            String id, String displayName, @Nullable ResourceLocation structureNbt, String builtInPreset,
            float camX, float camY, float camZ, float lookX, float lookY, float lookZ, float fov, float parallaxStrength,
            float playerX, float playerY, float playerZ, float playerYaw, PlayerPose playerPose,
            String mainHandItem, String mainHandNbt, String mainHandFallback, boolean twoHanded,
            String offHandItem, String offHandNbt, String offHandFallback,
            float lightX, float lightY, float lightZ, boolean hasCampfireFlames,
            int glowRgb, int skyTopRgb, int skyBottomRgb, float fogStart, float fogEnd,
            int emberCount, int sporeCount
    ) {
        this.id = id;
        this.displayName = displayName;
        this.structureNbt = structureNbt;
        this.builtInPreset = builtInPreset;
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.lookX = lookX;
        this.lookY = lookY;
        this.lookZ = lookZ;
        this.fov = fov;
        this.parallaxStrength = parallaxStrength;
        this.playerX = playerX;
        this.playerY = playerY;
        this.playerZ = playerZ;
        this.playerYaw = playerYaw;
        this.playerPose = playerPose;
        this.mainHandItem = mainHandItem;
        this.mainHandNbt = mainHandNbt;
        this.mainHandFallback = mainHandFallback;
        this.twoHanded = twoHanded;
        this.offHandItem = offHandItem;
        this.offHandNbt = offHandNbt;
        this.offHandFallback = offHandFallback;
        this.lightX = lightX;
        this.lightY = lightY;
        this.lightZ = lightZ;
        this.hasCampfireFlames = hasCampfireFlames;
        this.glowRgb = glowRgb;
        this.skyTopRgb = skyTopRgb;
        this.skyBottomRgb = skyBottomRgb;
        this.fogStart = fogStart;
        this.fogEnd = fogEnd;
        this.emberCount = emberCount;
        this.sporeCount = sporeCount;
    }

    public String id() { return id; }
    public String displayName() { return displayName; }
    @Nullable public ResourceLocation structureNbt() { return structureNbt; }
    public String builtInPreset() { return builtInPreset; }
    public float camX() { return camX; }
    public float camY() { return camY; }
    public float camZ() { return camZ; }
    public float lookX() { return lookX; }
    public float lookY() { return lookY; }
    public float lookZ() { return lookZ; }
    public float fov() { return fov; }
    public float parallaxStrength() { return parallaxStrength; }
    public float playerX() { return playerX; }
    public float playerY() { return playerY; }
    public float playerZ() { return playerZ; }
    public float playerYaw() { return playerYaw; }
    public PlayerPose playerPose() { return playerPose; }
    public String mainHandItem() { return mainHandItem; }
    public String mainHandNbt() { return mainHandNbt; }
    public String mainHandFallback() { return mainHandFallback; }
    public boolean twoHanded() { return twoHanded; }
    public String offHandItem() { return offHandItem; }
    public String offHandNbt() { return offHandNbt; }
    public String offHandFallback() { return offHandFallback; }
    public float lightX() { return lightX; }
    public float lightY() { return lightY; }
    public float lightZ() { return lightZ; }
    public boolean hasCampfireFlames() { return hasCampfireFlames; }
    public int glowRgb() { return glowRgb; }
    public int skyTopRgb() { return skyTopRgb; }
    public int skyBottomRgb() { return skyBottomRgb; }
    public float fogStart() { return fogStart; }
    public float fogEnd() { return fogEnd; }
    public int emberCount() { return emberCount; }
    public int sporeCount() { return sporeCount; }

    /**
     * Default Scene #1: Crimson Quarantine Perimeter (菌染封锁线)
     * Pose #1: Two-handed tactical Weaver pistol ready stance (blended combat posture),
     * light aligned to the left rose-quartz beacon (-1.5, 3.2, 0.5), drifting crimson spores (no misplaced embers).
     */
    public static MenuSceneDefinition defaultCrimsonPerimeter() {
        return new MenuSceneDefinition(
                "crimson_perimeter",
                "菌染封锁线",
                null,
                "crimson_perimeter",
                -0.88f, 2.38f, 3.45f,
                0.48f, 2.10f, -0.05f,
                42.0f, 0.22f,
                0.72f, 1.00f, 0.14f,
                156.0f, PlayerPose.STAND_TACTICAL,
                "tacz:modern_kinetic_gun", "{GunId:\"tacz:glock_17\",GunDisplayId:\"tacz:glock_17_display\"}", "minecraft:crossbow", true,
                "", "", "",
                -1.50f, 3.20f, 0.50f, false,
                0xE8242C, 0x090306, 0x22080E, 4.4f, 10.6f,
                0, 44
        );
    }

    /**
     * Scene #2: Campfire Outpost (篝火营地)
     * Pose #2: Relaxed bent-knee sitting on the front edge of the spruce log, warming left hand by the fire.
     * Light & ember/smoke emitter aligned EXACTLY to the campfire block center at (0.50, 1.35, 1.50)!
     */
    public static MenuSceneDefinition defaultCampfireOutpost() {
        return new MenuSceneDefinition(
                "campfire_outpost",
                "篝火营地",
                null,
                "campfire_outpost",
                -1.05f, 2.58f, 3.90f,
                0.66f, 2.12f, 0.35f,
                42.0f, 0.22f,
                1.68f, 1.48f, 0.88f,
                156.0f, PlayerPose.SIT_ARMED_CAMPFIRE,
                "tacz:modern_kinetic_gun", "{GunId:\"tacz:glock_17\",GunDisplayId:\"tacz:glock_17_display\"}", "minecraft:iron_sword", false,
                "", "", "",
                0.50f, 1.35f, 1.50f, true,
                0xFF6B1A, 0x070508, 0x1A0C10, 4.8f, 11.2f,
                24, 18
        );
    }

    /**
     * Scene #3: Quarantine Bunker (隔离哨站)
     * Pose #3: High-port / temple-index spec-ops sentry stance facing opposite 3/4 angle (yaw=202°),
     * with left hand checking shoulder comms/radio — completely distinct silhouette from Scene #1!
     * Light aligned directly to the left soul lantern (-1.50, 2.35, 0.50).
     */
    public static MenuSceneDefinition defaultQuarantineBunker() {
        return new MenuSceneDefinition(
                "quarantine_bunker",
                "隔离哨站",
                null,
                "quarantine_bunker",
                -0.95f, 2.36f, 3.55f,
                0.38f, 2.12f, -0.08f,
                42.0f, 0.22f,
                0.52f, 1.00f, 0.08f,
                202.0f, PlayerPose.STAND_WATCH,
                "tacz:modern_kinetic_gun", "{GunId:\"tacz:glock_17\",GunDisplayId:\"tacz:glock_17_display\"}", "minecraft:crossbow", false,
                "", "", "",
                -1.50f, 2.35f, 0.50f, false,
                0x38D4E8, 0x04070C, 0x0E1822, 4.6f, 11.0f,
                0, 24
        );
    }

    public static List<MenuSceneDefinition> loadAll(ResourceManager rm) {
        List<MenuSceneDefinition> list = new ArrayList<>();
        list.add(defaultCrimsonPerimeter());
        list.add(defaultCampfireOutpost());
        list.add(defaultQuarantineBunker());

        if (rm == null) {
            return Collections.unmodifiableList(list);
        }

        Map<ResourceLocation, Resource> found = rm.listResources("fib_visuals/scenes", loc -> loc.getPath().endsWith(".json"));
        for (Map.Entry<ResourceLocation, Resource> entry : found.entrySet()) {
            ResourceLocation loc = entry.getKey();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(entry.getValue().open(), StandardCharsets.UTF_8))) {
                JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
                MenuSceneDefinition def = parseJson(loc, obj);
                if (def != null) {
                    list.removeIf(existing -> existing.id().equals(def.id()));
                    list.add(def);
                }
            } catch (Exception e) {
                FibVisuals.LOGGER.warn("Failed to parse 3D scene definition {}: {}", loc, e.toString());
            }
        }
        return Collections.unmodifiableList(list);
    }

    @Nullable
    private static MenuSceneDefinition parseJson(ResourceLocation loc, JsonObject o) {
        String id = getStr(o, "id", loc.getNamespace() + ":" + loc.getPath());
        String displayName = getStr(o, "display_name", id);
        String nbtStr = getStr(o, "structure", "");
        ResourceLocation nbtLoc = nbtStr.isEmpty() ? null : ResourceLocation.tryParse(nbtStr);
        String preset = getStr(o, "preset", "crimson_perimeter");

        float[] cam = getVec3(o, "camera_pos", -0.80f, 2.25f, 3.15f);
        float[] look = getVec3(o, "camera_look", 0.45f, 2.02f, -0.10f);
        float fov = getFloat(o, "fov", 40.0f);
        float parallax = getFloat(o, "parallax", 0.22f);

        float[] pPos = getVec3(o, "player_pos", 0.68f, 1.00f, 0.15f);
        float pYaw = getFloat(o, "player_yaw", 160.0f);
        PlayerPose pose = parsePose(getStr(o, "player_pose", "STAND_TACTICAL"));

        String mainHand = getStr(o, "main_hand", "");
        String mainHandNbt = getStr(o, "main_hand_nbt", "");
        String mainHandFallback = getStr(o, "main_hand_fallback", "minecraft:iron_sword");
        boolean twoHanded = o.has("two_handed") && o.get("two_handed").getAsBoolean();

        String offHand = getStr(o, "off_hand", "");
        String offHandNbt = getStr(o, "off_hand_nbt", "");
        String offHandFallback = getStr(o, "off_hand_fallback", "");

        float[] lPos = getVec3(o, "light_pos", -1.50f, 3.20f, 0.50f);
        boolean flames = o.has("campfire_flames") && o.get("campfire_flames").getAsBoolean();
        int glowRgb = parseRgb(getStr(o, "glow_color", flames ? "#FF6B1A" : "#E8242C"), flames ? 0xFF6B1A : 0xE8242C);
        int skyTop = parseRgb(getStr(o, "sky_top", "#090306"), 0x090306);
        int skyBottom = parseRgb(getStr(o, "sky_bottom", "#22080E"), 0x22080E);
        float fogStart = getFloat(o, "fog_start", 4.6f);
        float fogEnd = getFloat(o, "fog_end", 11.0f);
        int embers = o.has("ember_count") ? o.get("ember_count").getAsInt() : 0;
        int spores = o.has("spore_count") ? o.get("spore_count").getAsInt() : 28;

        return new MenuSceneDefinition(
                id, displayName, nbtLoc, preset,
                cam[0], cam[1], cam[2], look[0], look[1], look[2], fov, parallax,
                pPos[0], pPos[1], pPos[2], pYaw, pose,
                mainHand, mainHandNbt, mainHandFallback, twoHanded,
                offHand, offHandNbt, offHandFallback,
                lPos[0], lPos[1], lPos[2], flames,
                glowRgb, skyTop, skyBottom, fogStart, fogEnd,
                embers, spores
        );
    }

    private static PlayerPose parsePose(String s) {
        String key = s.trim().toUpperCase();
        if ("SIT_CAMPFIRE".equals(key)) {
            return PlayerPose.SIT_ARMED_CAMPFIRE;
        }
        try {
            return PlayerPose.valueOf(key);
        } catch (Exception ignored) {
            return PlayerPose.STAND_TACTICAL;
        }
    }

    private static String getStr(JsonObject o, String k, String def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : def;
    }

    private static float getFloat(JsonObject o, String k, float def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsFloat() : def;
    }

    private static float[] getVec3(JsonObject o, String k, float dx, float dy, float dz) {
        if (o.has(k) && o.get(k).isJsonArray()) {
            JsonArray a = o.getAsJsonArray(k);
            if (a.size() >= 3) {
                return new float[]{a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
            }
        }
        return new float[]{dx, dy, dz};
    }

    private static int parseRgb(String hex, int fallback) {
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
