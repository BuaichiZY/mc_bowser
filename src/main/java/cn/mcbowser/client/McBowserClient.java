package cn.mcbowser.client;

import cn.mcbowser.McBowser;
import cn.mcbowser.client.gui.BrowserControlScreen;
import cn.mcbowser.client.browser.DisplayBrowserManager;
import cn.mcbowser.screen.DisplayStructure;
import de.keksuccino.rinku.Rinku;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import cn.mcbowser.network.DisplayActionPayload;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = McBowser.MOD_ID, value = Dist.CLIENT)
public final class McBowserClient {
    private static int mouseRecoveryTicks;

    private McBowserClient() {}

    public static void requestMouseRecovery() {
        // Chromium may finish leaving HTML fullscreen a few frames after the GUI disappears.
        // Reassert Minecraft's normal captured cursor during that short hand-off window.
        mouseRecoveryTicks = 20;
    }

    @SubscribeEvent
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isUseItem()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null || minecraft.hitResult == null) return;

        boolean holdingRemote = minecraft.player.getItemInHand(event.getHand()).is(McBowser.REMOTE_CONTROL.get());
        if (holdingRemote && isAltDown(minecraft)) {
            if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                    && minecraft.level.getBlockState(hit.getBlockPos()).is(McBowser.DISPLAY_PANEL.get())) {
                DisplayStructure structure = DisplayStructure.find(minecraft.level, hit.getBlockPos());
                if (structure == null) {
                    minecraft.player.sendOverlayMessage(Component.translatable("message.mc_bowser.invalid_structure"));
                } else {
                    ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                            hit.getBlockPos(), DisplayActionPayload.BIND_REMOTE, "", event.getHand().ordinal()));
                }
                event.setSwingHand(false);
                event.setCanceled(true);
                return;
            }
            if (minecraft.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.MISS) {
                ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                        BlockPos.ZERO, DisplayActionPayload.UNBIND_REMOTE, "", event.getHand().ordinal()));
                event.setSwingHand(false);
                event.setCanceled(true);
                return;
            }
        }
        if (!(minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit)) return;
        if (!minecraft.level.getBlockState(hit.getBlockPos()).is(McBowser.DISPLAY_PANEL.get())) return;

        DisplayStructure structure = DisplayStructure.find(minecraft.level, hit.getBlockPos());
        if (structure == null) {
            if (minecraft.player != null) {
                minecraft.player.sendOverlayMessage(Component.translatable("message.mc_bowser.invalid_structure"));
            }
            event.setCanceled(true);
            return;
        }

        if (!Rinku.isInitialized()) {
            if (minecraft.player != null) {
                String messageKey = Rinku.isInitializationAllowed()
                        ? "message.mc_bowser.browser_initializing"
                        : "message.mc_bowser.browser_unavailable";
                minecraft.player.sendSystemMessage(Component.translatable(messageKey));
            }
            event.setCanceled(true);
            return;
        }

        try {
            DisplayBrowserManager.Session session = DisplayBrowserManager.getOrCreate(minecraft.level, structure);
            if (minecraft.player != null && minecraft.player.isShiftKeyDown()) {
                ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                        structure.origin(), DisplayActionPayload.REQUEST_CONTROL, "", 0L));
            } else {
                ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                        structure.origin(), DisplayActionPayload.TOGGLE_DISPLAY, "", 0L));
            }
        } catch (RuntimeException | LinkageError error) {
            McBowser.LOGGER.error("Failed to open the Rinku browser screen", error);
            minecraft.setScreen(null);
            if (minecraft.player != null) {
                minecraft.player.sendSystemMessage(Component.translatable("message.mc_bowser.browser_open_failed"));
            }
        }
        event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        McBowserClientConfig.initializeHomePageForCurrentLanguage();
        DisplayBrowserManager.tick();
        Minecraft minecraft = Minecraft.getInstance();
        if (mouseRecoveryTicks > 0) {
            if (minecraft.screen == null) {
                minecraft.mouseHandler.grabMouse();
                mouseRecoveryTicks--;
            } else {
                mouseRecoveryTicks = 0;
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        DisplayBrowserManager.closeAll();
    }

    private static boolean isAltDown(Minecraft minecraft) {
        return InputConstants.isKeyDown(minecraft.getWindow(), GLFW.GLFW_KEY_LEFT_ALT)
                || InputConstants.isKeyDown(minecraft.getWindow(), GLFW.GLFW_KEY_RIGHT_ALT);
    }
}
