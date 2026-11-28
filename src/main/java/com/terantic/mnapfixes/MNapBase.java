package com.terantic.mnapfixes;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

// Entry point--registers server config and listeners.  Everything else is mixins and event subscribers.
@Mod(MNapBase.MODID)
public class MNapBase {
    // The mod ID.  Spoken as "Em-nap-fixes".
    public static final String MODID = "mnapfixes";
    public static final Logger LOGGER = LogUtils.getLogger();

    @SuppressWarnings("removal")
    public MNapBase() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        modEventBus.addListener(this::commonSetup);
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, MnapConfig.SPEC);
        modEventBus.addListener(MnapConfig::onLoad);
        modEventBus.addListener(MnapConfig::onReload);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        LOGGER.info("MnA Proposed Fixes loaded");
    }
}
