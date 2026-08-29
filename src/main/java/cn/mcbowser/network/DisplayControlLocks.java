package cn.mcbowser.network;

import cn.mcbowser.McBowser;
import cn.mcbowser.block.entity.DisplayPanelBlockEntity;
import cn.mcbowser.item.RemoteControlItem;
import cn.mcbowser.screen.DisplayStructure;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.net.URI;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@EventBusSubscriber(modid = McBowser.MOD_ID)
public final class DisplayControlLocks {
    private static final long TIMEOUT_TICKS = 120;
    private static final Pattern BVID = Pattern.compile("BV[0-9A-Za-z]{10}");
    private static final Map<Key, Lock> LOCKS = new ConcurrentHashMap<>();

    private DisplayControlLocks() {}

    public static void handle(DisplayActionPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        ServerLevel level = player.level();

        if (payload.action() == DisplayActionPayload.UNBIND_REMOTE) {
            ItemStack remote = remoteInHand(player, payload.timestamp());
            if (remote.isEmpty()) return;
            boolean removed = RemoteControlItem.unbind(remote);
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(removed
                    ? "message.mc_bowser.remote_unbound" : "message.mc_bowser.remote_not_bound"));
            return;
        }

        if (payload.action() == DisplayActionPayload.BIND_REMOTE) {
            ItemStack remote = remoteInHand(player, payload.timestamp());
            if (remote.isEmpty() || player.distanceToSqr(payload.origin().getCenter()) > 64.0
                    || !level.isLoaded(payload.origin())) return;
            DisplayStructure clickedStructure = DisplayStructure.find(level, payload.origin());
            if (clickedStructure == null) return;
            RemoteControlItem.bind(remote, level.dimension().identifier(), clickedStructure.origin());
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                    "message.mc_bowser.remote_bound", clickedStructure.origin().getX(),
                    clickedStructure.origin().getY(), clickedStructure.origin().getZ()));
            return;
        }

        if (!level.isLoaded(payload.origin())) return;
        DisplayStructure structure = DisplayStructure.find(level, payload.origin());
        if (structure == null || !structure.origin().equals(payload.origin())) return;
        BlockEntity raw = level.getBlockEntity(structure.origin());
        if (!(raw instanceof DisplayPanelBlockEntity panel)) return;
        Key key = new Key(level.dimension().identifier(), structure.origin());
        boolean nearby = player.distanceToSqr(structure.origin().getCenter()) <= 256.0;
        boolean remoteOwner = ownsRemotely(player, key);

        switch (payload.action()) {
            case DisplayActionPayload.TOGGLE_DISPLAY -> {
                if (nearby) panel.setDisplayEnabled(
                        !panel.isDisplayEnabled(), level.getServer().overworld().getGameTime());
            }
            case DisplayActionPayload.REQUEST_CONTROL -> {
                if (nearby) request(player, key, false);
            }
            case DisplayActionPayload.RELEASE_CONTROL -> release(player, key);
            case DisplayActionPayload.CONTROL_HEARTBEAT -> {
                if (nearby || remoteOwner) heartbeat(player, key);
            }
            case DisplayActionPayload.UPDATE_URL -> {
                if ((nearby || remoteOwner) && owns(player, key) && validUrl(payload.value())) {
                    panel.setBrowserUrl(payload.value());
                }
            }
            case DisplayActionPayload.PLAY_COMPATIBLE_MEDIA -> {
                if ((nearby || remoteOwner) && owns(player, key) && BVID.matcher(payload.value()).matches()) {
                    panel.setCompatibleMedia(DisplayActionPayload.BILIBILI_PARSER_URL + payload.value(),
                            level.getServer().overworld().getGameTime(), payload.timestamp() == 1L);
                }
            }
            case DisplayActionPayload.INITIALIZE_URL -> {
                // The first nearby client to initialize a new/legacy display publishes its
                // configured home page so every player subsequently sees the same URL.
                if ((nearby || remoteOwner) && validUrl(payload.value()) && panel.getCompatibleMediaUrl().isBlank()
                        && (panel.getBrowserUrl().isBlank()
                        || panel.getBrowserUrl().equals("https://www.bilibili.com"))) {
                    panel.setBrowserUrl(payload.value());
                }
            }
            case DisplayActionPayload.UPDATE_ZOOM -> {
                long zoomPercent = payload.timestamp();
                if ((nearby || remoteOwner) && owns(player, key)
                        && zoomPercent >= 25L && zoomPercent <= 200L) {
                    panel.setZoomPercent((int) zoomPercent);
                }
            }
            case DisplayActionPayload.UPDATE_BRIGHTNESS -> {
                long brightnessPercent = payload.timestamp();
                if ((nearby || remoteOwner) && owns(player, key)
                        && brightnessPercent >= 50L && brightnessPercent <= 300L) {
                    panel.setBrightnessPercent((int) brightnessPercent);
                }
            }
            default -> { }
        }
    }

    public static void requestRemoteControl(ServerPlayer player, ItemStack remote) {
        RemoteControlItem.Binding binding = RemoteControlItem.binding(remote).orElse(null);
        if (binding == null) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                    "message.mc_bowser.remote_not_bound"));
            return;
        }
        ServerLevel level = player.level();
        if (!level.dimension().identifier().equals(binding.dimension())
                || !hasRemoteSignal(player, level, binding.origin())) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                    "message.mc_bowser.remote_no_signal"));
            return;
        }
        DisplayStructure structure = DisplayStructure.find(level, binding.origin());
        if (structure == null || !structure.origin().equals(binding.origin())) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                    "message.mc_bowser.remote_no_signal"));
            return;
        }
        request(player, new Key(binding.dimension(), binding.origin()), true);
    }

    private static boolean hasRemoteSignal(ServerPlayer player, ServerLevel level, BlockPos origin) {
        if (!level.isLoaded(origin)) return false;
        int viewDistance = level.getServer().getPlayerList().getViewDistance();
        return player.chunkPosition().getChessboardDistance(ChunkPos.containing(origin)) <= viewDistance;
    }

    private static ItemStack remoteInHand(ServerPlayer player, long encodedHand) {
        InteractionHand hand = encodedHand == InteractionHand.OFF_HAND.ordinal()
                ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        ItemStack stack = player.getItemInHand(hand);
        return stack.is(McBowser.REMOTE_CONTROL.get()) ? stack : ItemStack.EMPTY;
    }

    private static void request(ServerPlayer player, Key key, boolean remote) {
        long now = player.level().getServer().overworld().getGameTime();
        Lock current = LOCKS.get(key);
        if (current == null || now - current.lastHeartbeat() > TIMEOUT_TICKS || current.owner().equals(player.getUUID())) {
            LOCKS.put(key, new Lock(player.getUUID(), player.getGameProfile().name(), now, remote));
            PacketDistributor.sendToPlayer(player, new ControlResultPayload(key.origin(), true, player.getGameProfile().name()));
        } else {
            PacketDistributor.sendToPlayer(player, new ControlResultPayload(key.origin(), false, current.ownerName()));
        }
    }

    private static void release(ServerPlayer player, Key key) {
        LOCKS.computeIfPresent(key, (ignored, lock) -> lock.owner().equals(player.getUUID()) ? null : lock);
    }

    private static void heartbeat(ServerPlayer player, Key key) {
        long now = player.level().getServer().overworld().getGameTime();
        LOCKS.computeIfPresent(key, (ignored, lock) -> lock.owner().equals(player.getUUID())
                ? new Lock(lock.owner(), lock.ownerName(), now, lock.remote()) : lock);
    }

    private static boolean owns(ServerPlayer player, Key key) {
        Lock lock = LOCKS.get(key);
        return lock != null && lock.owner().equals(player.getUUID());
    }

    private static boolean ownsRemotely(ServerPlayer player, Key key) {
        Lock lock = LOCKS.get(key);
        return lock != null && lock.remote() && lock.owner().equals(player.getUUID());
    }

    private static boolean validUrl(String value) {
        if (value == null || value.length() > 2048) return false;
        try {
            URI uri = URI.create(value);
            return "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    @SubscribeEvent
    public static void serverTick(ServerTickEvent.Post event) {
        long now = event.getServer().overworld().getGameTime();
        LOCKS.entrySet().removeIf(entry -> now - entry.getValue().lastHeartbeat() > TIMEOUT_TICKS);
    }

    @SubscribeEvent
    public static void playerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID playerId = event.getEntity().getUUID();
        LOCKS.entrySet().removeIf(entry -> entry.getValue().owner().equals(playerId));
    }

    private record Key(Identifier dimension, BlockPos origin) {}
    private record Lock(UUID owner, String ownerName, long lastHeartbeat, boolean remote) {}
}
