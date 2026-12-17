package com.fibvisuals;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

@Mod(FibVisuals.MOD_ID)
public class FibVisuals {
    public static final String MOD_ID = "fibvisuals";
    public static final Logger LOGGER = LogUtils.getLogger();

    public FibVisuals() {
        LOGGER.info("Initializing {}", MOD_ID);
    }
}
