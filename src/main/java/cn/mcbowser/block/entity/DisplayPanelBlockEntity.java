package cn.mcbowser.block.entity;

import cn.mcbowser.McBowser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

public final class DisplayPanelBlockEntity extends BlockEntity {
    private boolean displayEnabled;
    private String browserUrl = "";
    private String compatibleMediaUrl = "";
    private long mediaStartedAt;
    private long mediaPausedTicks;
    private long displayDisabledAt;
    private int zoomPercent = 100;
    private int brightnessPercent = 125;
    private boolean compatibleMediaLooping;

    public DisplayPanelBlockEntity(BlockPos pos, BlockState state) {
        super(McBowser.DISPLAY_PANEL_BLOCK_ENTITY.get(), pos, state);
    }

    public boolean isDisplayEnabled() { return displayEnabled; }
    public String getBrowserUrl() { return browserUrl; }
    public String getCompatibleMediaUrl() { return compatibleMediaUrl; }
    public long getMediaStartedAt() { return mediaStartedAt; }
    public long getMediaPausedTicks() { return mediaPausedTicks; }
    public int getZoomPercent() { return zoomPercent; }
    public int getBrightnessPercent() { return brightnessPercent; }
    public boolean isCompatibleMediaLooping() { return compatibleMediaLooping; }

    public void setDisplayEnabled(boolean displayEnabled, long gameTime) {
        if (this.displayEnabled == displayEnabled) return;
        if (displayEnabled) {
            if (displayDisabledAt > 0L && mediaStartedAt > 0L) {
                long pauseStartedAt = Math.max(displayDisabledAt, mediaStartedAt);
                mediaPausedTicks += Math.max(0L, gameTime - pauseStartedAt);
            }
            displayDisabledAt = 0L;
        } else {
            displayDisabledAt = gameTime;
        }
        this.displayEnabled = displayEnabled;
        setChangedAndSync();
    }

    public void setBrowserUrl(String browserUrl) {
        this.browserUrl = browserUrl;
        this.compatibleMediaUrl = "";
        this.mediaStartedAt = 0L;
        this.mediaPausedTicks = 0L;
        this.compatibleMediaLooping = false;
        setChangedAndSync();
    }

    public void setCompatibleMedia(String sourceUrl, long startedAt, boolean looping) {
        this.compatibleMediaUrl = sourceUrl;
        this.mediaStartedAt = startedAt;
        this.mediaPausedTicks = 0L;
        this.compatibleMediaLooping = looping;
        if (!displayEnabled) this.displayDisabledAt = startedAt;
        setChangedAndSync();
    }

    public void setZoomPercent(int zoomPercent) {
        int clamped = Math.max(25, Math.min(200, zoomPercent));
        if (this.zoomPercent == clamped) return;
        this.zoomPercent = clamped;
        setChangedAndSync();
    }

    public void setBrightnessPercent(int brightnessPercent) {
        int clamped = Math.max(50, Math.min(300, brightnessPercent));
        if (this.brightnessPercent == clamped) return;
        this.brightnessPercent = clamped;
        setChangedAndSync();
    }

    private void setChangedAndSync() {
        setChanged();
        if (level != null && !level.isClientSide()) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        displayEnabled = input.getBooleanOr("DisplayEnabled", false);
        browserUrl = input.getStringOr("BrowserUrl", "");
        compatibleMediaUrl = input.getStringOr("CompatibleMediaUrl", "");
        mediaStartedAt = input.getLongOr("MediaStartedAt", 0L);
        mediaPausedTicks = input.getLongOr("MediaPausedTicks", 0L);
        displayDisabledAt = input.getLongOr("DisplayDisabledAt", 0L);
        zoomPercent = Math.max(25, Math.min(200, input.getIntOr("ZoomPercent", 100)));
        brightnessPercent = Math.max(50, Math.min(300, input.getIntOr("BrightnessPercent", 125)));
        compatibleMediaLooping = input.getBooleanOr("CompatibleMediaLooping", false);
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putBoolean("DisplayEnabled", displayEnabled);
        output.putString("BrowserUrl", browserUrl);
        output.putString("CompatibleMediaUrl", compatibleMediaUrl);
        output.putLong("MediaStartedAt", mediaStartedAt);
        output.putLong("MediaPausedTicks", mediaPausedTicks);
        output.putLong("DisplayDisabledAt", displayDisabledAt);
        output.putInt("ZoomPercent", zoomPercent);
        output.putInt("BrightnessPercent", brightnessPercent);
        output.putBoolean("CompatibleMediaLooping", compatibleMediaLooping);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveCustomOnly(registries);
    }

    @Override
    public @Nullable Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
