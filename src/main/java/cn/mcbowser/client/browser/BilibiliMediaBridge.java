package cn.mcbowser.client.browser;

import cn.mcbowser.client.McBowserClientConfig;
import cn.mcbowser.network.DisplayActionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts a Bilibili video-page URL into the configured remote compatibility endpoint. */
public final class BilibiliMediaBridge {
    private static final Pattern BVID_IN_VIDEO_URL = Pattern.compile(
            "(?i)^https?://(?:www\\.)?bilibili\\.com/video/(BV[0-9A-Za-z]{10})(?:[/\\?#].*)?$");

    private BilibiliMediaBridge() {}

    public static void play(DisplayBrowserManager.Session session) {
        String url = session.browser().getURL();
        Matcher matcher = BVID_IN_VIDEO_URL.matcher(url == null ? "" : url.trim());
        if (!matcher.matches()) {
            message("message.mc_bowser.compat_bilibili_only");
            return;
        }

        String captured = matcher.group(1);
        String bvid = "BV" + captured.substring(2);
        long loop = McBowserClientConfig.playbackEndBehavior()
                == McBowserClientConfig.PlaybackEndBehavior.LOOP ? 1L : 0L;
        ClientPacketDistributor.sendToServer(new DisplayActionPayload(session.structure().origin(),
                DisplayActionPayload.PLAY_COMPATIBLE_MEDIA, bvid, loop));
        message("message.mc_bowser.compat_started", bvid);
    }

    private static void message(String key, Object... arguments) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.translatable(key, arguments));
    }
}
