package cn.mcbowser.client;

import cn.mcbowser.client.browser.DisplayBrowserManager;
import cn.mcbowser.client.gui.BrowserControlScreen;
import cn.mcbowser.network.ControlResultPayload;
import cn.mcbowser.network.DisplayActionPayload;
import cn.mcbowser.screen.DisplayStructure;
import de.keksuccino.rinku.Rinku;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

public final class ClientControlState {
    private ClientControlState() {}

    public static void handle(ControlResultPayload payload, IPayloadContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!payload.granted()) {
            if (minecraft.player != null) minecraft.player.sendSystemMessage(
                    Component.translatable("message.mc_bowser.control_busy", payload.ownerName()));
            return;
        }
        if (!Rinku.isInitialized()) {
            if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.translatable(
                    Rinku.isInitializationAllowed() ? "message.mc_bowser.browser_initializing"
                            : "message.mc_bowser.browser_unavailable"));
            ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                    payload.origin(), DisplayActionPayload.RELEASE_CONTROL, "", 0L));
            return;
        }
        DisplayBrowserManager.Session session = DisplayBrowserManager.findByOrigin(payload.origin());
        if (session == null && minecraft.level != null && minecraft.level.isLoaded(payload.origin())) {
            DisplayStructure structure = DisplayStructure.find(minecraft.level, payload.origin());
            if (structure != null && structure.origin().equals(payload.origin())) {
                session = DisplayBrowserManager.getOrCreate(minecraft.level, structure);
            }
        }
        if (session != null) minecraft.setScreen(new BrowserControlScreen(session));
        else {
            if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.translatable(
                    "message.mc_bowser.remote_no_signal"));
            ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                    payload.origin(), DisplayActionPayload.RELEASE_CONTROL, "", 0L));
        }
    }
}
