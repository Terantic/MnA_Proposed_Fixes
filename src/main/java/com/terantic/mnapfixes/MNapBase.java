package com.terantic.mnapfixes;

import com.terantic.mnapfixes.config.MnapConfig;

import com.mojang.logging.LogUtils;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import org.slf4j.Logger;

// The value here should match an entry in the META-INF/mods.toml file
@Mod(MNapBase.MODID)
public class MNapBase
{
    // Define mod id in a common place for everything to reference
    public static final String MODID = "mnapfixes";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();

    public MNapBase(FMLJavaModLoadingContext context)
    {
        IEventBus modEventBus = context.getModEventBus();

        // Register the commonSetup method for modloading
        modEventBus.addListener(this::commonSetup);
        context.registerConfig(ModConfig.Type.SERVER, MnapConfig.SPEC);
        modEventBus.addListener(MnapConfig::onLoad);
        modEventBus.addListener(MnapConfig::onReload);

    }

    private void commonSetup(final FMLCommonSetupEvent event)
    {
        // Some common setup code
        LOGGER.info("MnA Proposed Fixes loaded");
    }
}
