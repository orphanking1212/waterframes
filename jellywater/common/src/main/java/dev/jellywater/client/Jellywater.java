package dev.jellywater.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.jellywater.jellyfin.Account;
import dev.jellywater.jellyfin.Device;
import dev.jellywater.jellyfin.JellyfinClient;
import dev.jellywater.jellyfin.JellyfinException;
import dev.jellywater.jellyfin.JellyfinPlatform;
import dev.jellywater.jellyfin.RemoteSession;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.watermedia.api.platform.PlatformAPI;
import org.watermedia.api.player.PlayerAPI;

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Centre of the add-on: owns the sign-in, the connection to Jellyfin and the frames. Client side only. */
public final class Jellywater {
    public static final String ID = "jellywater";
    public static final Logger LOGGER = LogManager.getLogger("Jellywater");
    public static final KeyMapping KEY = new KeyMapping("key.jellywater.open", InputConstants.Type.KEYSYM, InputConstants.KEY_J, "key.categories.jellywater");

    // ONE THREAD, SO REQUESTS OF ONE PLAYER KEEP THEIR ORDER
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        final Thread thread = new Thread(task, "Jellywater-Worker");
        thread.setDaemon(true);
        return thread;
    });

    private static Store store;
    private static Device device;
    private static FrameControl control;
    private static JellyfinPlatform platform;
    private static RemoteSession session;
    private static volatile boolean online;

    private Jellywater() {}

    /** Called once by the loader, on the game thread, with the config folder. */
    public static void init(final Path config, final String version) {
        store = new Store(config);
        device = new Device(store.deviceId(), "WaterFrames - " + Minecraft.getInstance().getUser().getName(), version);
        control = new FrameControl(store);
        platform = new JellyfinPlatform(device, store::account);
        PlatformAPI.register(platform);
        connect();
    }

    /** Called after every client tick. */
    public static void tick() {
        final Minecraft game = Minecraft.getInstance();
        while (KEY.consumeClick()) if (game.screen == null) game.setScreen(new JellywaterScreen());
        if (control != null) control.tick();
    }

    public static Store store() { return store; }
    public static Device device() { return device; }
    public static FrameControl control() { return control; }

    /** Whether other apps can reach this game right now. */
    public static boolean online() { return online; }

    /** Client of the current sign-in, null without one. */
    public static JellyfinClient client() {
        final Account account = store.account();
        return account == null ? null : JellyfinClient.of(device, account);
    }

    /** Runs a request off the game thread. */
    public static void work(final Runnable task) { WORKER.execute(task); }

    public static void signIn(final Account account) {
        store.account(account);
        connect();
        refresh();
    }

    /** Forgets the sign-in here at once, and on the server as soon as it answers. */
    public static void signOut() {
        final JellyfinClient client = client();
        control.forget();
        store.account(null);
        connect();
        refresh();
        if (client != null) work(() -> {
            try {
                client.logout();
            } catch (final JellyfinException e) {
                LOGGER.warn("The server did not hear the sign-out: {}", e.getMessage());
            }
        });
    }

    private static void connect() {
        if (session != null) session.close();
        session = null;
        online = false;
        final JellyfinClient client = client();
        if (client != null) session = new RemoteSession(client, control);
    }

    // WHAT THE LAST ACCOUNT OPENED MUST NOT PLAY FOR THE NEXT ONE, AND A FRAME THAT WAITED FOR AN ACCOUNT STARTS BY ITSELF
    private static void refresh() {
        for (final URI link: platform.takeOpened()) PlayerAPI.mrl(link).reload();
        FrameControl.reloadAll();
    }

    static void online(final boolean value) {
        online = value;
        LOGGER.info(value ? "Listed in Jellyfin as a device to play on" : "Lost the connection to Jellyfin");
    }

    static void signedOut() {
        store.account(null);
        connect();
        refresh();
        say(Component.translatable("jellywater.message.signed_out"));
    }

    /** Shows a line above the hotbar. */
    static void say(final Component text) {
        final Minecraft game = Minecraft.getInstance();
        if (game.player != null) game.player.displayClientMessage(text, true);
        LOGGER.debug(text.getString());
    }
}
