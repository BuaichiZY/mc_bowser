package cn.mcbowser.client.gui;

import cn.mcbowser.client.McBowserClientConfig;
import cn.mcbowser.client.browser.DisplayBrowserManager;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Small user-facing settings page with an action button for browser data. */
public final class McBowserSettingsScreen extends Screen {
    private final Screen parent;
    private EditBox homeUrl;
    private McBowserClientConfig.VideoQuality quality;
    private McBowserClientConfig.PlaybackEndBehavior playbackEndBehavior;
    private StringWidget status;
    private Button clearCacheButton;

    public McBowserSettingsScreen(Screen parent) {
        super(Component.translatable("mc_bowser.configuration.title"));
        this.parent = parent;
        this.quality = McBowserClientConfig.videoQuality();
        this.playbackEndBehavior = McBowserClientConfig.playbackEndBehavior();
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(420, width - 40);
        int left = (width - panelWidth) / 2;
        int top = Math.max(26, height / 2 - 105);

        addRenderableOnly(new StringWidget(left, top, panelWidth, 20, getTitle(), font));
        top += 30;
        addRenderableOnly(new StringWidget(left, top, panelWidth, 16,
                Component.translatable("mc_bowser.configuration.defaultHomeUrl"), font));
        top += 18;
        homeUrl = addRenderableWidget(new EditBox(font, left, top, panelWidth, 20,
                Component.translatable("mc_bowser.configuration.defaultHomeUrl")));
        homeUrl.setMaxLength(2048);
        homeUrl.setValue(McBowserClientConfig.homePageUrl());
        homeUrl.setTooltip(Tooltip.create(Component.translatable(
                "mc_bowser.configuration.defaultHomeUrl.tooltip")));

        top += 30;
        CycleButton<McBowserClientConfig.VideoQuality> qualityButton = CycleButton
                .builder(McBowserClientConfig.VideoQuality::getTranslatedName, quality)
                .withValues(McBowserClientConfig.VideoQuality.values())
                .withTooltip(value -> Tooltip.create(Component.translatable(
                        "mc_bowser.configuration.videoQuality.tooltip")))
                .create(left, top, panelWidth, 20,
                        Component.translatable("mc_bowser.configuration.videoQuality"),
                        (button, value) -> quality = value);
        addRenderableWidget(qualityButton);

        top += 30;
        CycleButton<McBowserClientConfig.PlaybackEndBehavior> endBehaviorButton = CycleButton
                .builder(McBowserClientConfig.PlaybackEndBehavior::getTranslatedName, playbackEndBehavior)
                .withValues(McBowserClientConfig.PlaybackEndBehavior.values())
                .withTooltip(value -> Tooltip.create(Component.translatable(
                        "mc_bowser.configuration.playbackEndBehavior.tooltip")))
                .create(left, top, panelWidth, 20,
                        Component.translatable("mc_bowser.configuration.playbackEndBehavior"),
                        (button, value) -> playbackEndBehavior = value);
        addRenderableWidget(endBehaviorButton);

        top += 30;
        clearCacheButton = addRenderableWidget(Button.builder(
                        Component.translatable("mc_bowser.configuration.clearBrowserCache"),
                        button -> clearBrowserCache())
                .bounds(left, top, panelWidth, 20).build());
        clearCacheButton.setTooltip(Tooltip.create(Component.translatable(
                "mc_bowser.configuration.clearBrowserCache.tooltip")));

        top += 26;
        status = new StringWidget(left, top, panelWidth, 18, Component.empty(), font);
        addRenderableOnly(status);

        int buttonY = Math.min(height - 30, top + 28);
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> saveAndClose())
                .bounds(left, buttonY, (panelWidth - 6) / 2, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(left + (panelWidth + 6) / 2, buttonY, (panelWidth - 6) / 2, 20).build());
    }

    private void saveAndClose() {
        String value = homeUrl.getValue().trim();
        if (!McBowserClientConfig.isValidHomeUrl(value)) {
            homeUrl.setTextColor(0xFFFF5555);
            status.setMessage(Component.translatable("mc_bowser.configuration.invalidHomeUrl"));
            return;
        }
        McBowserClientConfig.save(value, quality, playbackEndBehavior);
        onClose();
    }

    private void clearBrowserCache() {
        clearCacheButton.active = false;
        status.setMessage(Component.translatable("mc_bowser.configuration.cacheClearing"));
        DisplayBrowserManager.clearBrowserHistoryAndCache().whenComplete((ignored, failure) -> {
            if (minecraft == null) return;
            minecraft.execute(() -> {
                clearCacheButton.active = true;
                status.setMessage(Component.translatable(failure == null
                        ? "mc_bowser.configuration.cacheCleared"
                        : "mc_bowser.configuration.cacheClearFailed"));
            });
        });
    }

    @Override
    public void onClose() {
        if (minecraft != null) minecraft.setScreen(parent);
    }
}
