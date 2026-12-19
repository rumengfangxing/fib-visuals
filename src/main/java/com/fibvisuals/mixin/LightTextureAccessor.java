package com.fibvisuals.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Allows MenuSceneRenderer to populate LightTexture when mc.level == null (TitleScreen),
 * preventing uninitialized all-black lightmaps before the player enters a world.
 */
@Mixin(LightTexture.class)
public interface LightTextureAccessor {
    @Accessor("lightPixels")
    NativeImage fibvisuals$getLightPixels();

    @Accessor("lightTexture")
    DynamicTexture fibvisuals$getLightTexture();
}
