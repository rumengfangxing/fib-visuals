package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;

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
 * so future DLCs or resource packs can drop in Structure Block .nbt scenes with zero code.
 */
public final class MenuSceneDefinition {
    public enum PlayerPose {
        SIT_CAMPFIRE,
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

    private final float lightX, lightY, lightZ;
    private final boolean hasCampfireFlames;
    private final int skyTopRgb;
    private final int skyBottomRgb;
    private final int emberCount;
    private final int sporeCount;

    public MenuSceneDefinition(
            String id, String displayName, @Nullable ResourceLocation structureNbt, String builtInPreset,
            float camX, float camY, float camZ, float lookX, float lookY, float lookZ, float fov, float parallaxStrength,
            float playerX, float playerY, float playerZ, float playerYaw, PlayerPose playerPose,
            float lightX, float lightY, float lightZ, boolean hasCampfireFlames,
            int skyTopRgb, int skyBottomRgb, int emberCount, int sporeCount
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
        this.lightX = lightX;
        this.lightY = lightY;
        this.lightZ = lightZ;
        this.hasCampfireFlames = hasCampfireFlames;
        this.skyTopRgb = skyTopRgb;
        this.skyBottomRgb = skyBottomRgb;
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
    public float lightX() { return lightX; }
    public float lightY() { return lightY; }
    public float lightZ() { return lightZ; }
    public boolean hasCampfireFlames() { return hasCampfireFlames; }
    public int skyTopRgb() { return skyTopRgb; }
    public int skyBottomRgb() { return skyBottomRgb; }
    public int emberCount() { return emberCount; }
    public int sporeCount() { return sporeCount; }

    public static MenuSceneDefinition defaultCampfireOutpost() {
        // Camera offset slightly left so the campfire + sitting player frame cleanly on right-center,
        // leaving breathing room on the left for the tactical menu buttons.
        return new MenuSceneDefinition(
                "campfire_outpost",
                "篝火营地",
                null,
                "campfire_outpost",
                -1.35f, 2.55f, 4.35f,
                0.25f, 1.55f, -0.45f,
                42.0f, 0.32f,
                1.45f, 1.50f, -0.52f,
                -32.0f, PlayerPose.SIT_CAMPFIRE,
                0.5f, 1.35f, 0.5f, true,
                0x070508, 0x1A0C10,
                28, 22
        );
    }

    public static MenuSceneDefinition defaultQuarantineBunker() {
        return new MenuSceneDefinition(
                "quarantine_bunker",
                "隔离哨站",
                null,
                "quarantine_bunker",
                -1.25f, 2.35f, 4.10f,
                0.35f, 1.85f, -0.60f,
                44.0f, 0.28f,
                0.85f, 1.00f, -0.75f,
                -18.0f, PlayerPose.STAND_WATCH,
                -0.5f, 2.45f, 0.5f, false,
                0x05060A, 0x160A0E,
                8, 34
        );
    }

    public static List<MenuSceneDefinition> loadAll(ResourceManager rm) {
        List<MenuSceneDefinition> list = new ArrayList<>();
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
        String preset = getStr(o, "preset", "campfire_outpost");

        float[] cam = getVec3(o, "camera_pos", -1.35f, 2.55f, 4.35f);
        float[] look = getVec3(o, "camera_look", 0.25f, 1.55f, -0.45f);
        float fov = getFloat(o, "fov", 42.0f);
        float parallax = getFloat(o, "parallax", 0.30f);

        float[] pPos = getVec3(o, "player_pos", 1.45f, 1.50f, -0.52f);
        float pYaw = getFloat(o, "player_yaw", -32.0f);
        PlayerPose pose = parsePose(getStr(o, "player_pose", "SIT_CAMPFIRE"));

        float[] lPos = getVec3(o, "light_pos", 0.5f, 1.35f, 0.5f);
        boolean flames = o.has("campfire_flames") && o.get("campfire_flames").getAsBoolean();
        int skyTop = parseRgb(getStr(o, "sky_top", "#070508"), 0x070508);
        int skyBottom = parseRgb(getStr(o, "sky_bottom", "#1A0C10"), 0x1A0C10);
        int embers = o.has("ember_count") ? o.get("ember_count").getAsInt() : 20;
        int spores = o.has("spore_count") ? o.get("spore_count").getAsInt() : 24;

        return new MenuSceneDefinition(
                id, displayName, nbtLoc, preset,
                cam[0], cam[1], cam[2], look[0], look[1], look[2], fov, parallax,
                pPos[0], pPos[1], pPos[2], pYaw, pose,
                lPos[0], lPos[1], lPos[2], flames,
                skyTop, skyBottom, embers, spores
        );
    }

    private static PlayerPose parsePose(String s) {
        try {
            return PlayerPose.valueOf(s.trim().toUpperCase());
        } catch (Exception ignored) {
            return PlayerPose.SIT_CAMPFIRE;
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
