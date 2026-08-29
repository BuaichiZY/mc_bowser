package cn.mcbowser.client.browser;

import cn.mcbowser.McBowser;
import cn.mcbowser.block.entity.DisplayPanelBlockEntity;
import cn.mcbowser.client.McBowserClientConfig;
import cn.mcbowser.network.DisplayActionPayload;
import cn.mcbowser.screen.DisplayStructure;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefRequestContext;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Owns the Chromium instances shown by in-world display structures. */
public final class DisplayBrowserManager {
    private static final int[] ZOOM_PERCENTAGES = {25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200};
    private static final String FREEZE_MEDIA_SCRIPT = """
            (() => {
              window.__mcBowserFrozen = true;
              const hold = media => {
                if (!(media instanceof HTMLMediaElement)) return;
                if (media.__mcBowserResumeAfterFreeze === undefined) {
                  media.__mcBowserResumeAfterFreeze = !media.paused && !media.ended;
                }
                if (!media.paused) media.pause();
              };
              document.querySelectorAll('video,audio').forEach(hold);
              if (!window.__mcBowserFreezeObserver) {
                window.__mcBowserFreezeObserver = new MutationObserver(() => {
                  if (window.__mcBowserFrozen) document.querySelectorAll('video,audio').forEach(hold);
                });
                window.__mcBowserFreezeObserver.observe(document.documentElement, {childList:true, subtree:true});
                document.addEventListener('play', event => {
                  if (window.__mcBowserFrozen && event.target instanceof HTMLMediaElement) hold(event.target);
                }, true);
              }
            })();
            """;
    private static final String RESUME_MEDIA_SCRIPT = """
            (() => {
              window.__mcBowserFrozen = false;
              document.querySelectorAll('video,audio').forEach(media => {
                const resume = media.__mcBowserResumeAfterFreeze === true;
                delete media.__mcBowserResumeAfterFreeze;
                if (resume) media.play().catch(() => {});
              });
            })();
            """;
    private static final Map<Key, Session> SESSIONS = new ConcurrentHashMap<>();
    private static boolean popupHandlerInstalled;
    private static boolean loadHandlerInstalled;
    private static boolean audioHandlerInstalled;
    private static volatile boolean browserDataClearing;

    private DisplayBrowserManager() {}

    public static Session getOrCreate(Level level, DisplayStructure structure) {
        Key key = Key.of(level, structure);
        Session existing = SESSIONS.get(key);
        if (existing != null) return existing;

        installPopupHandler();
        installLoadHandler();
        installAudioHandler();
        int pixelsPerBlock = Math.max(96, Math.min(160,
                Math.min(1920 / structure.width(), 1080 / structure.height())));
        String homeUrl = McBowserClientConfig.homePageUrl();
        RinkuBrowser browser = Rinku.createBrowser(
                homeUrl,
                false,
                structure.width() * pixelsPerBlock,
                structure.height() * pixelsPerBlock
        );
        browser.useBrowserControls(true);
        Session created = new Session(key, structure, browser, homeUrl);
        if (level.getBlockEntity(structure.origin()) instanceof DisplayPanelBlockEntity panel) {
            created.syncBrightness(panel.getBrightnessPercent());
        }
        SESSIONS.put(key, created);
        ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                structure.origin(), DisplayActionPayload.INITIALIZE_URL, homeUrl, 0L));
        return created;
    }

    public static Session find(Level level, DisplayStructure structure) {
        return SESSIONS.get(Key.of(level, structure));
    }

    public static Session findByOrigin(BlockPos origin) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return null;
        return SESSIONS.get(new Key(minecraft.level.dimension().identifier(), origin));
    }

    public static void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        for (Map.Entry<Key, Session> entry : SESSIONS.entrySet()) {
            Session session = entry.getValue();
            if (level == null || !session.key.dimension.equals(level.dimension().identifier())
                    || DisplayStructure.find(level, session.structure.origin()) == null) {
                session.close();
                SESSIONS.remove(entry.getKey(), session);
            } else if (level.getBlockEntity(session.structure.origin()) instanceof DisplayPanelBlockEntity panel) {
                session.sync(panel, level.getGameTime());
            }
        }
    }

    public static void closeAll() {
        SESSIONS.values().forEach(Session::close);
        SESSIONS.clear();
    }

    public static boolean isBrowserDataClearing() {
        return browserDataClearing;
    }

    /** Clears the shared HTTP cache and discards every browser's back/forward history. */
    public static CompletableFuture<Void> clearBrowserHistoryAndCache() {
        browserDataClearing = true;
        closeAll();
        if (!Rinku.isInitialized()) {
            browserDataClearing = false;
            return CompletableFuture.completedFuture(null);
        }

        CompletableFuture<Void> completed = new CompletableFuture<>();
        try {
            CefRequestContext context = CefRequestContext.getGlobalContext();
            context.clearHttpCache(() -> context.closeAllConnections(() -> completed.complete(null)));
        } catch (RuntimeException | LinkageError error) {
            completed.completeExceptionally(error);
        }
        return completed.orTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((ignored, failure) -> browserDataClearing = false);
    }

    private static void installPopupHandler() {
        if (popupHandlerInstalled) return;
        Rinku.getClient().getHandle().addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override
            public boolean onBeforePopup(CefBrowser browser, CefFrame frame, String targetUrl, String targetFrameName) {
                boolean managedByMcBowser = SESSIONS.values().stream()
                        .anyMatch(session -> session.browser().isSame(browser));
                if (!managedByMcBowser) return false;
                // Embedded OSR browsers have nowhere to display a native popup. Keep links
                // (including Bilibili video cards) in the same in-world browser instead.
                if (targetUrl != null && !targetUrl.isBlank()) browser.loadURL(targetUrl);
                return true;
            }
        });
        popupHandlerInstalled = true;
    }

    private static void installLoadHandler() {
        if (loadHandlerInstalled) return;
        Rinku.getClient().addLoadHandler(new CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(CefBrowser browser, CefFrame frame, int httpStatusCode) {
                if (frame == null || !frame.isMain() || !isManagedBrowser(browser)) return;
                String url = browser.getURL();
                if (url != null && url.toLowerCase(java.util.Locale.ROOT).contains("bilibili.com")) {
                    // Bilibili commonly opens cards in a new tab. OSR has no native tab/window,
                    // so force those navigations into this browser while leaving SPA links alone.
                    browser.executeJavaScript("""
                            (() => {
                              if (window.__mcBowserLinksPatched) return;
                              window.__mcBowserLinksPatched = true;
                              window.open = function(url) {
                                if (url) window.location.assign(String(url));
                                return window;
                              };
                              document.addEventListener('click', event => {
                                const node = event.target instanceof Element ? event.target.closest('a[href]') : null;
                                if (!node) return;
                                if (node.target === '_blank' || event.ctrlKey || event.metaKey || event.shiftKey) {
                                  event.preventDefault();
                                  event.stopImmediatePropagation();
                                  window.location.assign(node.href);
                                }
                              }, true);
                            })();
                            """, url, 0);
                }
                Session session = findSession(browser);
                if (session != null) session.onPageLoaded();
            }
        });
        loadHandlerInstalled = true;
    }

    static boolean isManagedBrowser(CefBrowser browser) {
        return findSession(browser) != null;
    }

    private static Session findSession(CefBrowser browser) {
        return SESSIONS.values().stream().filter(session -> session.browser().isSame(browser))
                .findFirst().orElse(null);
    }

    private static void installAudioHandler() {
        if (audioHandlerInstalled) return;
        Rinku.getClient().addAudioHandler(new BrowserAudioPlayer());
        audioHandlerInstalled = true;
    }

    public static final class Session {
        private final Key key;
        private final DisplayStructure structure;
        private final RinkuBrowser browser;
        private String synchronizedUrl;
        private String synchronizedMediaUrl = "";
        private long synchronizedMediaStart;
        private boolean synchronizedMediaLooping;
        private boolean enabled;
        private double pendingMediaSeek = -1.0;
        private int appliedZoomPercent = 100;
        private int pendingZoomPercent = -1;
        private int pendingZoomTicks;
        private int appliedBrightnessPercent = -1;
        private int synchronizedBrightnessPercent = 125;

        private Session(Key key, DisplayStructure structure, RinkuBrowser browser, String initialUrl) {
            this.key = key;
            this.structure = structure;
            this.browser = browser;
            this.synchronizedUrl = initialUrl;
        }

        public DisplayStructure structure() { return structure; }
        public RinkuBrowser browser() { return browser; }
        public boolean isEnabled() { return enabled; }

        public int adjustZoom(int direction) {
            int current = pendingZoomPercent >= 0 ? pendingZoomPercent : appliedZoomPercent;
            int nearestIndex = 0;
            for (int index = 1; index < ZOOM_PERCENTAGES.length; index++) {
                if (Math.abs(ZOOM_PERCENTAGES[index] - current)
                        < Math.abs(ZOOM_PERCENTAGES[nearestIndex] - current)) nearestIndex = index;
            }
            int targetIndex = Math.max(0, Math.min(ZOOM_PERCENTAGES.length - 1,
                    nearestIndex + Integer.signum(direction)));
            int target = ZOOM_PERCENTAGES[targetIndex];
            pendingZoomPercent = target;
            pendingZoomTicks = 40;
            applyZoom(target);
            ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                    structure.origin(), DisplayActionPayload.UPDATE_ZOOM, "", target));
            return target;
        }

        private void playRemoteMedia(String mediaUrl, double elapsedSeconds, boolean looping) {
            try {
                String relayUrl = LocalMediaRelay.open(this, mediaUrl, elapsedSeconds, looping);
                pendingMediaSeek = 0.0;
                browser.loadURL(relayUrl);
            } catch (java.io.IOException error) {
                McBowser.LOGGER.error("Could not start compatibility media relay for {}", mediaUrl, error);
                if (Minecraft.getInstance().player != null) {
                    Minecraft.getInstance().player.sendSystemMessage(
                            net.minecraft.network.chat.Component.translatable(
                                    "message.mc_bowser.compat_failed", error.getMessage()));
                }
            }
        }

        public void sync(DisplayPanelBlockEntity panel, long clientGameTime) {
            syncZoom(panel.getZoomPercent());
            syncBrightness(panel.getBrightnessPercent());
            boolean shouldEnable = panel.isDisplayEnabled();
            if (enabled != shouldEnable) {
                enabled = shouldEnable;
                if (enabled) resumeMedia();
                else freezeMedia();
            }
            browser.setAudioMuted(!enabled);
            if (!enabled) {
                browser.setFocus(false);
                return;
            }
            String mediaUrl = panel.getCompatibleMediaUrl();
            if (!mediaUrl.isBlank()) {
                if (!mediaUrl.equals(synchronizedMediaUrl) || panel.getMediaStartedAt() != synchronizedMediaStart
                        || panel.isCompatibleMediaLooping() != synchronizedMediaLooping) {
                    synchronizedMediaUrl = mediaUrl;
                    synchronizedMediaStart = panel.getMediaStartedAt();
                    synchronizedMediaLooping = panel.isCompatibleMediaLooping();
                    double elapsedSeconds = Math.max(0.0,
                            (clientGameTime - synchronizedMediaStart - panel.getMediaPausedTicks()) / 20.0);
                    playRemoteMedia(mediaUrl, elapsedSeconds, synchronizedMediaLooping);
                }
                applyPendingMediaSeek();
                return;
            }
            if (!synchronizedMediaUrl.isBlank()) LocalMediaRelay.close(this);
            synchronizedMediaUrl = "";
            synchronizedMediaLooping = false;
            String url = panel.getBrowserUrl();
            if (url != null && !url.isBlank() && !url.equals(synchronizedUrl)) {
                synchronizedUrl = url;
                browser.loadURL(url);
            }
            applyPendingMediaSeek();
        }

        private void syncZoom(int serverZoomPercent) {
            int clamped = Math.max(25, Math.min(200, serverZoomPercent));
            if (pendingZoomPercent >= 0) {
                if (clamped == pendingZoomPercent) {
                    pendingZoomPercent = -1;
                    pendingZoomTicks = 0;
                } else if (pendingZoomTicks-- > 0) {
                    return;
                } else {
                    pendingZoomPercent = -1;
                }
            }
            applyZoom(clamped);
        }

        private void applyZoom(int zoomPercent) {
            if (appliedZoomPercent == zoomPercent) return;
            double cefZoomLevel = Math.log(zoomPercent / 100.0) / Math.log(1.2);
            browser.setZoomLevel(cefZoomLevel);
            appliedZoomPercent = zoomPercent;
        }

        private void applyBrightness(int brightnessPercent) {
            if (appliedBrightnessPercent == brightnessPercent || browser.isLoading()) return;
            String multiplier = Double.toString(brightnessPercent / 100.0);
            String script = """
                    (() => {
                      document.documentElement.style.setProperty(
                          'filter', 'brightness(__MC_BOWSER_BRIGHTNESS__)', 'important');
                    })();
                    """.replace("__MC_BOWSER_BRIGHTNESS__", multiplier);
            browser.executeJavaScript(script, browser.getURL(), 0);
            appliedBrightnessPercent = brightnessPercent;
        }

        private void syncBrightness(int brightnessPercent) {
            synchronizedBrightnessPercent = Math.max(50, Math.min(300, brightnessPercent));
            applyBrightness(synchronizedBrightnessPercent);
        }

        public int brightnessPercent() {
            return synchronizedBrightnessPercent;
        }

        public void setBrightnessPercent(int brightnessPercent) {
            synchronizedBrightnessPercent = Math.max(50, Math.min(300, brightnessPercent));
            appliedBrightnessPercent = -1;
            applyBrightness(synchronizedBrightnessPercent);
            ClientPacketDistributor.sendToServer(new DisplayActionPayload(
                    structure.origin(), DisplayActionPayload.UPDATE_BRIGHTNESS, "", synchronizedBrightnessPercent));
        }

        public boolean isCompatiblePlayback() {
            return !synchronizedMediaUrl.isBlank();
        }

        private void onPageLoaded() {
            appliedBrightnessPercent = -1;
            applyBrightness(synchronizedBrightnessPercent);
            if (!enabled) freezeMedia();
        }

        private void freezeMedia() {
            browser.executeJavaScript(FREEZE_MEDIA_SCRIPT, browser.getURL(), 0);
        }

        private void resumeMedia() {
            browser.executeJavaScript(RESUME_MEDIA_SCRIPT, browser.getURL(), 0);
        }

        private void applyPendingMediaSeek() {
            if (pendingMediaSeek < 0.0 || browser.isLoading()) return;
            double seek = pendingMediaSeek;
            pendingMediaSeek = -1.0;
            String script = """
                    (() => {
                      document.documentElement.style.cssText = 'margin:0;width:100%;height:100%;background:#000;overflow:hidden';
                      if (document.body) document.body.style.cssText = 'margin:0;width:100%;height:100%;background:#000;overflow:hidden';
                      let attempts = 0;
                      const start = () => {
                        const v = document.querySelector('video');
                        if (!v) {
                          if (++attempts < 100) setTimeout(start, 100);
                          return;
                        }
                        Object.assign(v.style, {
                          display: 'block', position: 'fixed', inset: '0', width: '100vw', height: '100vh',
                          maxWidth: 'none', maxHeight: 'none', objectFit: 'contain', background: '#000'
                        });
                        const target = __MC_BOWSER_SEEK_SECONDS__;
                        if (target > 0 && v.seekable && v.seekable.length > 0) {
                          const end = v.seekable.end(v.seekable.length - 1);
                          v.currentTime = Math.min(target, end);
                        }
                        v.muted = false;
                        v.play().catch(() => {});
                      };
                      start();
                    })();
                    """.replace("__MC_BOWSER_SEEK_SECONDS__", Double.toString(seek));
            browser.executeJavaScript(script, browser.getURL(), 0);
            // The compatibility page setup replaces the root style declaration. Re-apply the
            // selected brightness on the next client tick after that script has run.
            appliedBrightnessPercent = -1;
        }

        public void close() {
            LocalMediaRelay.close(this);
            try {
                browser.close();
            } catch (RuntimeException error) {
                McBowser.LOGGER.warn("Failed to close display browser at {}", structure.origin(), error);
            }
        }
    }

    private record Key(Identifier dimension, BlockPos origin) {
        static Key of(Level level, DisplayStructure structure) {
            return new Key(level.dimension().identifier(), structure.origin().immutable());
        }
    }
}
