package cn.mcbowser.client;

import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.TranslatableEnum;

import java.net.URI;

/** Client preferences exposed through NeoForge's Mods configuration screen. */
public final class McBowserClientConfig {
    public static final String ENGLISH_HOME_URL = "https://www.google.com/";
    public static final String CHINESE_HOME_URL = "https://www.bing.com/";
    public static final String HOME_INITIALIZED_KEY = "homePageLanguageInitialized";
    private static final String LEGACY_HOME_URL = "https://www.bilibili.com";
    public static final ModConfigSpec SPEC;
    private static final ModConfigSpec.ConfigValue<String> DEFAULT_HOME_URL;
    private static final ModConfigSpec.BooleanValue HOME_PAGE_INITIALIZED;
    private static final ModConfigSpec.EnumValue<VideoQuality> VIDEO_QUALITY;
    private static final ModConfigSpec.EnumValue<PlaybackEndBehavior> PLAYBACK_END_BEHAVIOR;
    private static boolean homeInitialized;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        DEFAULT_HOME_URL = builder
                .comment("The http/https home page opened by the browser Home button.")
                .translation("mc_bowser.configuration.defaultHomeUrl")
                // Keep the existing key and old default for upgrades. A separate hidden
                // migration marker lets users intentionally choose Bilibili afterwards.
                .define("defaultHomeUrl", LEGACY_HOME_URL, McBowserClientConfig::validWebUrl);
        HOME_PAGE_INITIALIZED = builder
                .comment("Internal one-time language home-page migration marker.")
                .define(HOME_INITIALIZED_KEY, false);
        VIDEO_QUALITY = builder
                .comment("Maximum resolution used by real-time Bilibili compatibility playback.")
                .translation("mc_bowser.configuration.videoQuality")
                .defineEnum("videoQuality", VideoQuality.P720);
        PLAYBACK_END_BEHAVIOR = builder
                .comment("What compatibility playback does when the parsed video reaches the end.")
                .translation("mc_bowser.configuration.playbackEndBehavior")
                .defineEnum("playbackEndBehavior", PlaybackEndBehavior.PAUSE);
        SPEC = builder.build();
    }

    private McBowserClientConfig() {}

    public static String homePageUrl() {
        if (!SPEC.isLoaded()) return languageHomeUrl();
        String configured = DEFAULT_HOME_URL.get().trim();
        if (!HOME_PAGE_INITIALIZED.get() && configured.equals(LEGACY_HOME_URL)) return languageHomeUrl();
        return configured;
    }

    public static VideoQuality videoQuality() {
        return SPEC.isLoaded() ? VIDEO_QUALITY.get() : VideoQuality.P720;
    }

    public static PlaybackEndBehavior playbackEndBehavior() {
        return SPEC.isLoaded() ? PLAYBACK_END_BEHAVIOR.get() : PlaybackEndBehavior.PAUSE;
    }

    public static boolean isValidHomeUrl(String value) {
        return validWebUrl(value);
    }

    public static void save(String homeUrl, VideoQuality quality, PlaybackEndBehavior endBehavior) {
        if (!isValidHomeUrl(homeUrl)) throw new IllegalArgumentException("Invalid browser home URL");
        DEFAULT_HOME_URL.set(homeUrl.trim());
        VIDEO_QUALITY.set(quality);
        PLAYBACK_END_BEHAVIOR.set(endBehavior);
        HOME_PAGE_INITIALIZED.set(true);
        SPEC.save();
        homeInitialized = true;
    }

    /** Saves the language-dependent default exactly once, without overriding custom values. */
    public static void initializeHomePageForCurrentLanguage() {
        if (homeInitialized || !SPEC.isLoaded()) return;
        String configured = DEFAULT_HOME_URL.get().trim();
        if (!HOME_PAGE_INITIALIZED.get()) {
            if (configured.equals(LEGACY_HOME_URL)) DEFAULT_HOME_URL.set(languageHomeUrl());
            HOME_PAGE_INITIALIZED.set(true);
            SPEC.save();
        }
        homeInitialized = true;
    }

    private static String languageHomeUrl() {
        Minecraft minecraft = Minecraft.getInstance();
        String language = minecraft == null || minecraft.getLanguageManager() == null
                ? java.util.Locale.getDefault().toLanguageTag()
                : minecraft.getLanguageManager().getSelected();
        String normalized = language.toLowerCase(java.util.Locale.ROOT).replace('-', '_');
        return normalized.startsWith("zh_") || normalized.equals("zh") || normalized.equals("lzh")
                ? CHINESE_HOME_URL : ENGLISH_HOME_URL;
    }

    private static boolean validWebUrl(Object value) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 2048) return false;
        try {
            URI uri = URI.create(text.trim());
            return "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public enum VideoQuality implements TranslatableEnum {
        P360(640, "800k", "1000k", "2000k"),
        P480(854, "1200k", "1500k", "3000k"),
        P720(1280, "1800k", "2200k", "4400k"),
        P1080(1920, "3500k", "4500k", "9000k");

        private final int maximumWidth;
        private final String bitrate;
        private final String maximumBitrate;
        private final String bufferSize;

        VideoQuality(int maximumWidth, String bitrate, String maximumBitrate, String bufferSize) {
            this.maximumWidth = maximumWidth;
            this.bitrate = bitrate;
            this.maximumBitrate = maximumBitrate;
            this.bufferSize = bufferSize;
        }

        public int maximumWidth() { return maximumWidth; }
        public String bitrate() { return bitrate; }
        public String maximumBitrate() { return maximumBitrate; }
        public String bufferSize() { return bufferSize; }

        @Override
        public Component getTranslatedName() {
            return Component.translatable("mc_bowser.configuration.videoQuality." + name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    public enum PlaybackEndBehavior implements TranslatableEnum {
        PAUSE,
        LOOP;

        @Override
        public Component getTranslatedName() {
            return Component.translatable("mc_bowser.configuration.playbackEndBehavior."
                    + name().toLowerCase(java.util.Locale.ROOT));
        }
    }

}
