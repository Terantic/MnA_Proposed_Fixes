package com.terantic.mnapfixes.mixin;

import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mna.ManaAndArtifice;
import com.mna.network.handlers.ClientMessageHandler;
import com.mna.network.messages.BaseClientMessage;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;

import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.network.NetworkEvent;

// MnA looks up the client world on the network thread.  Before the login packet has built it, Forge's lookup throws
// and the connection drops.  In that case, queue the message for the main thread, which normally runs it after the
// login packet has built the world; if there is still no world by then, the message is dropped with a warning.
@Mixin(value = ClientMessageHandler.class, remap = false)
public abstract class ClientMessageHandlerMixin {

    @Inject(method = "HandleClientMessage", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$waitForWorld(BaseClientMessage message, Supplier<NetworkEvent.Context> ctxSupplier,
            CallbackInfo ci) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        if (ctx.getDirection().getReceptionSide() != LogicalSide.CLIENT || !message.isMessageValid()
                || Minecraft.getInstance().level != null) {
            return;
        }
        ctx.setPacketHandled(true);
        String name = message.getClass().getSimpleName();
        MNapBase.LOGGER.info("MnA message {} arrived before the client world, handling it once the world exists", name);
        ctx.enqueueWork(() -> {
            Level level = Minecraft.getInstance().level;
            if (level == null) {
                MNapBase.LOGGER.warn("MnA message {} dropped: still no client world", name);
                return;
            }
            message.Handle(level, ManaAndArtifice.instance.proxy.getClientPlayer());
        });
        ci.cancel();
    }
}
