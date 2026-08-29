package cn.mcbowser.client;

import cn.mcbowser.client.gui.McBowserSettingsScreen;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** Client-only bootstrap kept separate so dedicated servers never resolve Minecraft GUI classes. */
public final class McBowserClientBootstrap {
    private McBowserClientBootstrap() {}

    public static void initialize(ModContainer container) {
        OfflineJcefBootstrap.installIfBundled();
        container.registerConfig(ModConfig.Type.CLIENT, McBowserClientConfig.SPEC);
        container.registerExtensionPoint(
                IConfigScreenFactory.class,
                (mod, parent) -> new McBowserSettingsScreen(parent));
    }
}
