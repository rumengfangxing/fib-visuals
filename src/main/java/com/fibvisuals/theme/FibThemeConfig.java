package com.fibvisuals.theme;

import com.fibvisuals.FibVisuals;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Data-driven theme and DLC extension registry loaded from:
 * - assets/fibvisuals/fib_visuals/theme.json (base theme)
 * - assets/<dlc_namespace>/fib_visuals/extension.json (future DLC extensions)
 *
 * Uses volatile immutable list snapshots so concurrent renders never hit ConcurrentModificationException on F3+T reload.
 */
public final class FibThemeConfig {
    private static final ResourceLocation THEME_PATH = ResourceLocation.fromNamespaceAndPath(FibVisuals.MOD_ID, "fib_visuals/theme.json");
    private static final FibThemeConfig INSTANCE = new FibThemeConfig();

    public record WallpaperLayer(ResourceLocation texture, float parallax, float alpha) {}
    public record NoticeEntry(String tag, String title, String body) {}
    public record DlcBadge(String namespace, String name, String version, int accentRgb) {}

    private volatile boolean loaded = false;
    private volatile boolean enableCustomTitleScreen = true;
    private volatile boolean enableCustomLoadingOverlay = true;
    private volatile boolean enableCustomDirtBackground = true;
    private volatile boolean enable3dMenuScene = true;

    private volatile String brandTitle = "FUNGAL INFECTION";
    private volatile String brandSubtitle = "BLASPHEMY  //  PRE-RELEASE";
    private volatile int accentColor = 0xFFFF1F1F;
    private volatile int backgroundColor = 0xFF0D0A0C;

    private volatile String wallpaperMode = "slideshow";
    private volatile List<WallpaperLayer> layers = List.of();
    private volatile List<ResourceLocation> slides = defaultSlides();
    private volatile float slideDurationSeconds = 8.5f;
    private volatile float fadeDurationSeconds = 1.6f;
    private volatile float kenBurnsZoom = 0.045f;
    private volatile boolean shuffleSlides = true;
    private volatile String sequencePrefix = "fibvisuals:textures/gui/wallpaper_seq/frame_";
    private volatile int sequenceFrameCount = 0;
    private volatile int sequenceFps = 12;
    private volatile int sporeCount = 36;
    private volatile float grainStrength = 0.08f;
    private volatile float scanlineAlpha = 0.04f;

    private volatile List<NoticeEntry> notices = List.of(
            new NoticeEntry("PRE-RELEASE", "隔离区终端已上线", "本版本为《菌染亵渎》预发布切片。")
    );
    private volatile List<String> loadingTips = List.of(
            "档案 01：隔离协议失效后，旧世界军工义体与禁忌巫术成为仅存的两条防线。"
    );
    private volatile List<DlcBadge> dlcBadges = List.of();

    private FibThemeConfig() {}

    private static List<ResourceLocation> defaultSlides() {
        List<ResourceLocation> defaults = new ArrayList<>(5);
        for (int i = 1; i <= 5; i++) {
            defaults.add(ResourceLocation.fromNamespaceAndPath(
                    FibVisuals.MOD_ID,
                    String.format("textures/gui/wallpaper/loading_%02d.jpg", i)
            ));
        }
        return List.copyOf(defaults);
    }

    public static FibThemeConfig get() {
        return INSTANCE;
    }

    public void ensureLoaded(Minecraft mc) {
        if (!loaded && mc != null && mc.getResourceManager() != null) {
            reload(mc.getResourceManager());
        }
    }

    public synchronized void reload(ResourceManager rm) {
        List<WallpaperLayer> nextLayers = new ArrayList<>();
        List<ResourceLocation> nextSlides = new ArrayList<>();
        List<NoticeEntry> nextNotices = new ArrayList<>();
        List<String> nextTips = new ArrayList<>();
        List<DlcBadge> nextBadges = new ArrayList<>();

        Optional<Resource> baseRes = rm.getResource(THEME_PATH);
        if (baseRes.isPresent()) {
            loaded = true;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(baseRes.get().open(), StandardCharsets.UTF_8))) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                applyBaseTheme(root, nextLayers, nextSlides, nextNotices, nextTips);
            } catch (Exception e) {
                FibVisuals.LOGGER.warn("Failed to parse base theme.json: {}", e.toString());
            }
        }

        if (nextSlides.isEmpty()) {
            nextSlides.addAll(defaultSlides());
        }

        // Discover DLC extensions across all loaded resource namespaces
        Map<ResourceLocation, Resource> found = rm.listResources("fib_visuals", loc -> loc.getPath().endsWith("/extension.json") || loc.getPath().equals("fib_visuals/extension.json"));
        for (Map.Entry<ResourceLocation, Resource> entry : found.entrySet()) {
            ResourceLocation loc = entry.getKey();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(entry.getValue().open(), StandardCharsets.UTF_8))) {
                JsonObject ext = JsonParser.parseReader(reader).getAsJsonObject();
                applyDlcExtension(loc.getNamespace(), ext, nextLayers, nextSlides, nextNotices, nextTips, nextBadges);
            } catch (Exception e) {
                FibVisuals.LOGGER.warn("Failed to parse DLC extension {}: {}", loc, e.toString());
            }
        }

        if (nextTips.isEmpty()) {
            nextTips.add("正在同步隔离区档案...");
        }

        this.layers = List.copyOf(nextLayers);
        this.slides = List.copyOf(nextSlides);
        this.notices = List.copyOf(nextNotices);
        this.loadingTips = List.copyOf(nextTips);
        this.dlcBadges = List.copyOf(nextBadges);

        FibVisuals.LOGGER.info("Loaded fibvisuals theme: mode={}, {} slides, {} layers, {} notices, {} tips, {} DLC extensions",
                wallpaperMode, slides.size(), layers.size(), notices.size(), loadingTips.size(), dlcBadges.size());
    }

    private void applyBaseTheme(
            JsonObject root,
            List<WallpaperLayer> nextLayers,
            List<ResourceLocation> nextSlides,
            List<NoticeEntry> nextNotices,
            List<String> nextTips
    ) {
        enableCustomTitleScreen = getBool(root, "enable_custom_title_screen", true);
        enableCustomLoadingOverlay = getBool(root, "enable_custom_loading_overlay", true);
        enableCustomDirtBackground = getBool(root, "enable_custom_dirt_background", true);
        enable3dMenuScene = getBool(root, "enable_3d_menu_scene", true);
        brandTitle = getStr(root, "brand_title", brandTitle);
        brandSubtitle = getStr(root, "brand_subtitle", brandSubtitle);
        accentColor = parseHexColor(getStr(root, "accent_color", "#FF1F1F"), 0xFFFF1F1F);
        backgroundColor = parseHexColor(getStr(root, "background_color", "#0D0A0C"), 0xFF0D0A0C);

        if (root.has("wallpaper") && root.get("wallpaper").isJsonObject()) {
            JsonObject wp = root.getAsJsonObject("wallpaper");
            wallpaperMode = getStr(wp, "mode", "slideshow");
            sporeCount = Math.max(0, Math.min(180, getInt(wp, "spore_count", 36)));
            grainStrength = getFloat(wp, "grain_strength", 0.08f);
            scanlineAlpha = getFloat(wp, "scanline_alpha", 0.04f);

            if (wp.has("slideshow") && wp.get("slideshow").isJsonObject()) {
                JsonObject ss = wp.getAsJsonObject("slideshow");
                slideDurationSeconds = Math.max(2.5f, getFloat(ss, "slide_duration_seconds", 8.5f));
                fadeDurationSeconds = Math.max(0.2f, Math.min(slideDurationSeconds * 0.45f, getFloat(ss, "fade_duration_seconds", 1.6f)));
                kenBurnsZoom = Math.max(0.0f, Math.min(0.18f, getFloat(ss, "ken_burns_zoom", 0.045f)));
                shuffleSlides = getBool(ss, "shuffle", true);
                if (ss.has("slides") && ss.get("slides").isJsonArray()) {
                    for (JsonElement el : ss.getAsJsonArray("slides")) {
                        if (el.isJsonPrimitive()) {
                            ResourceLocation rl = ResourceLocation.tryParse(el.getAsString().trim());
                            if (rl != null) {
                                nextSlides.add(rl);
                            }
                        }
                    }
                }
            }

            if (wp.has("layers") && wp.get("layers").isJsonArray()) {
                for (JsonElement el : wp.getAsJsonArray("layers")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject l = el.getAsJsonObject();
                    String tex = getStr(l, "texture", "");
                    if (!tex.isEmpty()) {
                        ResourceLocation rl = ResourceLocation.tryParse(tex);
                        if (rl != null) {
                            nextLayers.add(new WallpaperLayer(rl, getFloat(l, "parallax", 0.02f), getFloat(l, "alpha", 1.0f)));
                        }
                    }
                }
            }
            if (wp.has("sequence") && wp.get("sequence").isJsonObject()) {
                JsonObject seq = wp.getAsJsonObject("sequence");
                sequencePrefix = getStr(seq, "prefix", sequencePrefix);
                sequenceFrameCount = Math.max(0, getInt(seq, "frame_count", 0));
                sequenceFps = Math.max(1, Math.min(60, getInt(seq, "fps", 12)));
            }
        }

        appendNotices(root, nextNotices);
        appendTips(root, nextTips);
    }

    private void applyDlcExtension(
            String namespace,
            JsonObject ext,
            List<WallpaperLayer> nextLayers,
            List<ResourceLocation> nextSlides,
            List<NoticeEntry> nextNotices,
            List<String> nextTips,
            List<DlcBadge> nextBadges
    ) {
        String name = getStr(ext, "display_name", namespace.toUpperCase());
        String version = getStr(ext, "version", "1.0");
        int badgeColor = parseHexColor(getStr(ext, "accent_color", "#FF1F1F"), accentColor);
        nextBadges.add(new DlcBadge(namespace, name, version, badgeColor));

        if (ext.has("override_wallpaper_slides") && ext.get("override_wallpaper_slides").isJsonArray()) {
            nextSlides.clear();
            for (JsonElement el : ext.getAsJsonArray("override_wallpaper_slides")) {
                if (el.isJsonPrimitive()) {
                    ResourceLocation rl = ResourceLocation.tryParse(el.getAsString().trim());
                    if (rl != null) {
                        nextSlides.add(rl);
                    }
                }
            }
        }
        if (ext.has("override_wallpaper_layers") && ext.get("override_wallpaper_layers").isJsonArray()) {
            nextLayers.clear();
            for (JsonElement el : ext.getAsJsonArray("override_wallpaper_layers")) {
                if (!el.isJsonObject()) continue;
                JsonObject l = el.getAsJsonObject();
                ResourceLocation rl = ResourceLocation.tryParse(getStr(l, "texture", ""));
                if (rl != null) {
                    nextLayers.add(new WallpaperLayer(rl, getFloat(l, "parallax", 0.02f), getFloat(l, "alpha", 1.0f)));
                }
            }
        }
        appendNotices(ext, nextNotices);
        appendTips(ext, nextTips);
    }

    private void appendNotices(JsonObject obj, List<NoticeEntry> out) {
        if (!obj.has("notices") || !obj.get("notices").isJsonArray()) return;
        for (JsonElement el : obj.getAsJsonArray("notices")) {
            if (!el.isJsonObject()) continue;
            JsonObject n = el.getAsJsonObject();
            out.add(new NoticeEntry(
                    getStr(n, "tag", "INFO"),
                    getStr(n, "title", ""),
                    getStr(n, "body", "")
            ));
        }
    }

    private void appendTips(JsonObject obj, List<String> out) {
        if (!obj.has("loading_tips") || !obj.get("loading_tips").isJsonArray()) return;
        JsonArray arr = obj.getAsJsonArray("loading_tips");
        for (JsonElement el : arr) {
            if (el.isJsonPrimitive()) {
                String tip = el.getAsString().trim();
                if (!tip.isEmpty()) {
                    out.add(tip);
                }
            }
        }
    }

    private static boolean getBool(JsonObject o, String k, boolean def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsBoolean() : def;
    }

    private static String getStr(JsonObject o, String k, String def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : def;
    }

    private static int getInt(JsonObject o, String k, int def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsInt() : def;
    }

    private static float getFloat(JsonObject o, String k, float def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsFloat() : def;
    }

    private static int parseHexColor(String hex, int fallback) {
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            if (clean.length() == 6) {
                return 0xFF000000 | Integer.parseInt(clean, 16);
            } else if (clean.length() == 8) {
                return (int) Long.parseLong(clean, 16);
            }
        } catch (NumberFormatException ignored) {
        }
        return fallback;
    }

    public boolean isEnableCustomTitleScreen() { return enableCustomTitleScreen; }
    public boolean isEnableCustomLoadingOverlay() { return enableCustomLoadingOverlay; }
    public boolean isEnableCustomDirtBackground() { return enableCustomDirtBackground; }
    public boolean isEnable3dMenuScene() { return enable3dMenuScene; }
    public String getBrandTitle() { return brandTitle; }
    public String getBrandSubtitle() { return brandSubtitle; }
    public int getAccentColor() { return accentColor; }
    public int getBackgroundColor() { return backgroundColor; }
    public String getWallpaperMode() { return wallpaperMode; }
    public List<WallpaperLayer> getLayers() { return layers; }
    public List<ResourceLocation> getSlides() { return slides; }
    public float getSlideDurationSeconds() { return slideDurationSeconds; }
    public float getFadeDurationSeconds() { return fadeDurationSeconds; }
    public float getKenBurnsZoom() { return kenBurnsZoom; }
    public boolean isShuffleSlides() { return shuffleSlides; }
    public String getSequencePrefix() { return sequencePrefix; }
    public int getSequenceFrameCount() { return sequenceFrameCount; }
    public int getSequenceFps() { return sequenceFps; }
    public int getSporeCount() { return sporeCount; }
    public float getGrainStrength() { return grainStrength; }
    public float getScanlineAlpha() { return scanlineAlpha; }
    public List<NoticeEntry> getNotices() { return notices; }
    public List<String> getLoadingTips() { return loadingTips; }
    public List<DlcBadge> getDlcBadges() { return dlcBadges; }
}
