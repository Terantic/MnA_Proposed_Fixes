package com.terantic.mnapfixes.debug;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class BenchCommand {

    @SubscribeEvent 
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        MNapBase.LOGGER.info("Registering MNapFixes Debug Commands");
        event.getDispatcher().register(
            Commands.literal("mnapfixes")
                .requires(src -> src.hasPermission(2))
                .then(
                    Commands.literal("bench")
                        .then(
                            Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                                .then(
                                    Commands.argument("rings", IntegerArgumentType.integer(0,30))
                                        .executes(BenchCommand::run)
                                )
                        )   
                )
        );
    }

    private static int run(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        BlockPos origin = BlockPos.containing(ctx.getSource().getPosition());

        MNapBase.LOGGER.info("bench: structure={} rings={} origin={}", structure.key().location(), rings, origin);
        ctx.getSource().sendSuccess(() -> Component.literal(
            "bench: " + structure.key().location() + ", " + rings + " rings, from " + origin.toShortString()),false);
        return Command.SINGLE_SUCCESS;
    }
    
}
