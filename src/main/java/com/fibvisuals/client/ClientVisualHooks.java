package com.fibvisuals.client;

import com.fibvisuals.FibVisuals;
import com.fibvisuals.menu.FibTitleScreen;
import com.fibvisuals.scene.MenuPlayerRenderer;
import com.fibvisuals.scene.MenuSceneRenderer;
import com.fibvisuals.theme.FibThemeConfig;
import com.fibvisuals.theme.WallpaperRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;

/**
 * Client-only event hooks for theme hot-reload, early player skin preloading,
 * seamless TitleScreen takeover, and in-game VRAM/scene cleanup.
 */
public final class ClientVisualHooks {
    private static boolean allowVanillaTitleOnce = false;

    private ClientVisualHooks() {}

    public static void allowNextVanillaTitle() {
        allowVanillaTitleOnce = true;
    }

    @Mod.EventBusSubscriber(modid = FibVisuals.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModBus {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            // Trigger local player skin download on the Render thread ~10-15s before TitleScreen opens
            // (compatible with both vanilla SkinManager and CustomSkinLoader's ASM-patched FakeSkinManager).
            event.enqueueWork(MenuPlayerRenderer::preloadLocalPlayerSkin);
        }

        @SubscribeEvent
        public static void onLoadComplete(FMLLoadCompleteEvent event) {
            // Idempotent safety retry if SkinManager was not ready during FMLClientSetupEvent.
            event.enqueueWork(MenuPlayerRenderer::preloadLocalPlayerSkin);
        }

        @SubscribeEvent
        public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) (ResourceManager rm) -> {
                WallpaperRenderer.get().onResourceReload(Minecraft.getInstance());
                FibThemeConfig.get().reload(rm);
                MenuSceneRenderer.get().reload(rm);
            });
        }
    }

    @Mod.EventBusSubscriber(modid = FibVisuals.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class ForgeBus {
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void onScreenOpening(ScreenEvent.Opening event) {
            if (!FibThemeConfig.get().isEnableCustomTitleScreen()) {
                return;
            }
            if (event.getNewScreen() instanceof TitleScreen && !(event.getScreen() instanceof FibTitleScreen)) {
                if (allowVanillaTitleOnce) {
                    allowVanillaTitleOnce = false;
                    return;
                }
                FibVisuals.LOGGER.info("Replacing TitleScreen with FibTitleScreen (enable3dMenuScene={})",
                        FibThemeConfig.get().isEnable3dMenuScene());
                event.setNewScreen(new FibTitleScreen());
            }
        }

        @SubscribeEvent
        public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
            // Release ~40-80 MiB of Stage-2 wallpaper VRAM/off-heap buffers and Stage-3 3D menu caches
            // once the player enters a world; both re-initialize lazily on return to TitleScreen.
            WallpaperRenderer.get().releaseTextures(Minecraft.getInstance());
            MenuSceneRenderer.get().releaseSceneResources();
        }
    }
}
