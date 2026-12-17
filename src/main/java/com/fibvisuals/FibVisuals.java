package com.fibvisuals;

import com.mojang.logging.LogUtils;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(FibVisuals.MOD_ID)
public class FibVisuals {
    public static final String MOD_ID = "fibvisuals";
    public static final Logger LOGGER = LogUtils.getLogger();

    public FibVisuals() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        LOGGER.info("Initializing {}", MOD_ID);
    }
}
