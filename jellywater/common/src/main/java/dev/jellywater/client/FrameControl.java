package dev.jellywater.client;

import dev.jellywater.jellyfin.Account;
import dev.jellywater.jellyfin.FrameLink;
import dev.jellywater.jellyfin.JellyfinClient;
import dev.jellywater.jellyfin.JellyfinException;
import dev.jellywater.jellyfin.RemoteSession;
import me.srrapero720.waterframes.WaterFrames;
import me.srrapero720.waterframes.WaterFramesConfig;
import me.srrapero720.waterframes.client.display.DisplayList;
import me.srrapero720.waterframes.common.block.data.DisplayData;
import me.srrapero720.waterframes.common.block.entity.DisplayTile;
import me.srrapero720.waterframes.common.network.DisplayNetwork;
import me.srrapero720.waterframes.common.network.packets.DataListSyncPacket;
import me.srrapero720.waterframes.common.network.packets.VolumePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Turns requests of Jellyfin apps into what the WATERFrAMES screens send. The Minecraft server still judges every
 * one by its own permissions and distance, as if the player had pressed the buttons.
 * <p>
 * This is the only class that touches WATERFrAMES. Its fields belong to the game thread.
 */
public final class FrameControl implements RemoteSession.Listener {
    private static final double LOOK_DISTANCE = 32;
    private static final int REPORT_TICKS = 200;
    private static final int START_LIMIT_TICKS = 1_200;
    private static final int SETTLE_TICKS = 10;
    private static final int HOLD_TICKS = 40;
    private static final int HINT_TICKS = 40;
    private static final long JUMP_MS = 3_000;
    private static final long REWOUND_MS = 500;

    private final Store store;

    // WHERE A NEW VIDEO HAS TO BEGIN. A FRAME CANNOT JUMP BEFORE IT KNOWS THE LENGTH OF ITS VIDEO
    private Store.Frame startFrame;
    private String startUrl;
    private long startMs;
    private int startAge;
    private int startKnown;

    // WHAT THE JELLYFIN SERVER WAS LAST TOLD
    private String reported;
    private long reportedMs;
    private boolean reportedPaused;
    private int reportedVolume;
    private boolean reportedMuted;
    private int reportAge;

    // A FRAME NEEDS A MOMENT TO OBEY: WHAT IT SHOWS UNTIL THEN IS STILL THE OLD STATE
    private int hold;
    private int hintAge;

    public FrameControl(final Store store) { this.store = store; }

    // LINKING

    /** Name of the world or server the player is in, null outside of one. */
    public static String world() {
        final Minecraft game = Minecraft.getInstance();
        if (game.level == null) return null;
        if (game.getSingleplayerServer() != null) return "world:" + game.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        final ServerData server = game.getCurrentServer();
        return "server:" + (server == null ? "?" : server.ip);
    }

    /** The frame the player looks at, null when it is none. */
    public static BlockPos looking() {
        final Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return null;
        final HitResult hit = game.player.pick(LOOK_DISTANCE, 0, false);
        return hit instanceof final BlockHitResult block && hit.getType() == HitResult.Type.BLOCK && game.level.getBlockEntity(block.getBlockPos()) instanceof DisplayTile ? block.getBlockPos() : null;
    }

    public static Store.Frame frame(final String name, final BlockPos pos) {
        return new Store.Frame(name, world(), Minecraft.getInstance().level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
    }

    // THE CHOSEN FRAME, OR NULL AFTER TELLING THE PLAYER WHY IT CANNOT BE USED
    private DisplayTile target() {
        final Minecraft game = Minecraft.getInstance();
        final Store.Frame frame = this.store.current();
        final String world = world();
        if (world == null) {
            Jellywater.LOGGER.info("Ignored a request: no world is open");
            return null;
        }
        if (frame == null || !frame.world().equals(world)) {
            Jellywater.say(Component.translatable("jellywater.message.no_frame"));
            return null;
        }
        final DisplayTile tile = tile(frame);
        if (tile == null) {
            Jellywater.say(Component.translatable("jellywater.message.too_far", frame.name()));
            return null;
        }
        // THE SAME REACH THE SERVER USES. ASKING ANYWAY WOULD BE IGNORED WITHOUT A WORD
        final double reach = Math.max(WaterFramesConfig.maxRcDis(), game.player.blockInteractionRange() + 3);
        if (WaterFrames.getDistance(tile, game.player.position()) >= reach) {
            Jellywater.say(Component.translatable("jellywater.message.too_far", frame.name()));
            return null;
        }
        return tile;
    }

    private static DisplayTile tile(final Store.Frame frame) {
        final Minecraft game = Minecraft.getInstance();
        if (frame == null || game.level == null || !frame.world().equals(world()) || !frame.dimension().equals(game.level.dimension().location().toString())) return null;
        final BlockPos pos = new BlockPos(frame.x(), frame.y(), frame.z());
        return game.level.isLoaded(pos) && game.level.getBlockEntity(pos) instanceof final DisplayTile tile ? tile : null;
    }

    private void onTarget(final Consumer<DisplayTile> action) {
        Minecraft.getInstance().execute(() -> {
            final DisplayTile tile = this.target();
            if (tile != null) action.accept(tile);
        });
    }

    /** Opens the media of every frame in sight again. */
    static void reloadAll() { DisplayList.reloadAll(); }

    // REQUESTS

    @Override
    public void play(final List<String> itemIds, final int index, final long startMs) {
        Jellywater.LOGGER.info("An app asked to play {} video(s) from {} ms", itemIds.size(), startMs);
        this.onTarget(tile -> {
            final Account account = this.store.account();
            if (account == null) return;
            // A FRAME KEEPS A LIMITED LIST: THE ENTRIES FROM THE CHOSEN ONE ON MATTER MOST
            final int from = itemIds.size() <= DisplayData.MAX_PLAYLIST ? 0 : Math.min(index, itemIds.size() - DisplayData.MAX_PLAYLIST);
            final List<DisplayData.Entry> entries = new ArrayList<>();
            for (final String id: itemIds.subList(from, Math.min(itemIds.size(), from + DisplayData.MAX_PLAYLIST)))
                entries.add(new DisplayData.Entry(new FrameLink(account.serverId(), id).text(), 0, Minecraft.getInstance().player.getUUID()));

            final String url = entries.get(index - from).url();
            final boolean same = url.equals(tile.data.getUrl());
            // A FRAME LOOPS FROM THE START, WHICH REPEATS ONE EPISODE INSTEAD OF GOING ON TO THE NEXT
            if (entries.size() > 1 && tile.data.loop) tile.loop(true, false);
            DisplayNetwork.sendServer(new DataListSyncPacket(tile.getBlockPos(), DisplayData.listTag(entries, index - from)));
            if (!tile.data.active) tile.setActive(true, true);
            tile.setPause(true, false);
            // A VIDEO THAT WAS ALREADY THERE KEEPS ITS PLACE UNLESS TOLD OTHERWISE
            this.startUrl = same || startMs > 0 ? url : null;
            this.startFrame = this.store.current();
            this.startMs = startMs;
            this.startAge = 0;
            this.startKnown = 0;
            Jellywater.say(Component.translatable("jellywater.message.sent", this.store.current().name()));
            Jellywater.LOGGER.info("Sent it to the frame at {}", tile.getBlockPos().toShortString());
        });
    }

    @Override
    public void pause(final RemoteSession.PauseMode mode) {
        this.onTarget(tile -> tile.setPause(true, switch (mode) {
            case PAUSE -> true;
            case RESUME -> false;
            case TOGGLE -> !tile.data.paused;
        }));
    }

    @Override
    public void stop() {
        this.onTarget(tile -> {
            this.startUrl = null;
            tile.setStop(true);
            this.reportStop();
            this.hold = HOLD_TICKS;
        });
    }

    @Override public void seek(final long ms) { this.onTarget(tile -> tile.seek(true, ms)); }
    @Override public void next() { this.onTarget(tile -> tile.nextUrl(true)); }
    @Override public void previous() { this.onTarget(tile -> tile.prevUrl(true)); }
    @Override public void volume(final int volume) { this.onTarget(tile -> DisplayNetwork.sendServer(new VolumePacket(tile.getBlockPos(), volume))); }

    @Override
    public void volumeStep(final boolean up) {
        this.onTarget(tile -> {
            if (up) tile.volumeUp(true);
            else tile.volumeDown(true);
        });
    }

    @Override
    public void mute(final Boolean muted) { this.onTarget(tile -> tile.setMute(true, muted == null ? !tile.data.muted : muted)); }

    @Override public void online(final boolean online) { Minecraft.getInstance().execute(() -> Jellywater.online(online)); }
    @Override public void signedOut() { Minecraft.getInstance().execute(Jellywater::signedOut); }

    // EVERY TICK

    public void tick() {
        final Minecraft game = Minecraft.getInstance();
        if (game.level == null) {
            this.startUrl = null;
            this.reportStop();
            return;
        }
        this.tickStart();
        this.tickReport();
        if (++this.hintAge >= HINT_TICKS) {
            this.hintAge = 0;
            this.hint();
        }
    }

    // A FRAME THAT CANNOT OPEN ITS VIDEO STAYS DARK WITHOUT A WORD, SO THE PLAYER LOOKING AT IT LEARNS WHY
    private void hint() {
        final Minecraft game = Minecraft.getInstance();
        final BlockPos pos = this.store.account() == null && game.screen == null ? looking() : null;
        if (pos == null || !(game.level.getBlockEntity(pos) instanceof final DisplayTile tile) || tile.data.getUrl() == null || link(tile.data.getUrl()) == null) return;
        Jellywater.say(Component.translatable("jellywater.message.needs_account", Jellywater.KEY.getTranslatedKeyMessage()));
    }

    private void tickStart() {
        if (this.startUrl == null) return;
        if (++this.startAge > START_LIMIT_TICKS) {
            this.startUrl = null;
            return;
        }
        final DisplayTile tile = tile(this.startFrame);
        if (tile == null || !this.startUrl.equals(tile.data.getUrl()) || tile.display == null || tile.display.duration() <= 0) return;
        // THIS GAME KNOWS THE LENGTH A MOMENT BEFORE THE SERVER DOES
        if (++this.startKnown < SETTLE_TICKS) return;
        this.startUrl = null;
        this.hold = HOLD_TICKS;
        tile.seek(true, this.startMs);
    }

    private void tickReport() {
        final DisplayTile tile = tile(this.store.current());
        final FrameLink link = tile == null || tile.data.getUrl() == null ? null : link(tile.data.getUrl());
        final Account account = this.store.account();
        final boolean playing = link != null && account != null && tile.display != null && tile.display.duration() > 0 && tile.data.active
                && link.text().equals(new FrameLink(account.serverId(), link.itemId()).text()) && !tile.display.isEnded();
        if (!playing || this.reported != null && !this.reported.equals(link.itemId())) this.reportStop();
        // THE PLACE BEFORE THE FIRST JUMP IS NOT WHERE THE PLAYER IS: REPORTING IT WOULD LOSE THE SAVED ONE
        if (this.hold > 0) this.hold--;
        if (!playing || this.startUrl != null || this.hold > 0) return;

        final boolean paused = tile.data.paused;
        final long before = this.reportedMs, now = tile.display.time();
        if (this.reported == null) {
            // A STOPPED FRAME STAYS QUIET UNTIL IT RUNS AGAIN
            if (paused) return;
            this.reported = link.itemId();
            this.reportedMs = now;
            this.report(JellyfinClient.Moment.START, tile);
            return;
        }
        // THE STOP BUTTON OF A FRAME PAUSES AND REWINDS; THE PLACE TO KEEP IS THE ONE BEFORE
        if (paused && now < REWOUND_MS && before >= REWOUND_MS) {
            this.reportStop();
            return;
        }
        this.reportedMs = now;
        if (++this.reportAge >= REPORT_TICKS || paused != this.reportedPaused || Math.abs(now - before) > JUMP_MS || tile.data.volume != this.reportedVolume || tile.data.muted != this.reportedMuted)
            this.report(JellyfinClient.Moment.PROGRESS, tile);
    }

    private static FrameLink link(final String url) {
        try {
            final FrameLink link = FrameLink.parse(URI.create(url));
            return link == null || link.serverId() == null ? null : link;
        } catch (final IllegalArgumentException notALink) {
            return null;
        }
    }

    private void report(final JellyfinClient.Moment moment, final DisplayTile tile) {
        this.reportAge = 0;
        this.reportedPaused = tile.data.paused;
        this.reportedVolume = tile.data.volume;
        this.reportedMuted = tile.data.muted;
        send(moment, this.reported, this.reportedMs, tile.data.paused, tile.data.volume, tile.data.muted);
    }

    private void reportStop() {
        if (this.reported == null) return;
        send(JellyfinClient.Moment.STOP, this.reported, this.reportedMs, true, 0, false);
        this.reported = null;
    }

    private static void send(final JellyfinClient.Moment moment, final String item, final long ms, final boolean paused, final int volume, final boolean muted) {
        final JellyfinClient client = Jellywater.client();
        if (client == null) return;
        Jellywater.work(() -> {
            try {
                client.report(moment, item, ms, paused, volume, muted);
            } catch (final JellyfinException e) {
                Jellywater.LOGGER.debug("The server did not hear the progress: {}", e.getMessage());
            }
        });
    }

    /** The sign-in is about to go: says goodbye while it still counts. */
    void forget() {
        this.startUrl = null;
        this.reportStop();
    }
}
