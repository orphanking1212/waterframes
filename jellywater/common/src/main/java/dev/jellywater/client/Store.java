package dev.jellywater.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import dev.jellywater.jellyfin.Account;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** What the add-on remembers between games, in {@code config/jellywater/state.json}. It holds the sign-in, so it is private to the user. */
public final class Store {
    /** A frame the player linked. {@code world} tells worlds and servers apart. */
    public record Frame(String name, String world, String dimension, int x, int y, int z) {
        boolean at(final Frame other) {
            return this.world.equals(other.world) && this.dimension.equals(other.dimension) && this.x == other.x && this.y == other.y && this.z == other.z;
        }

        boolean valid() { return this.name != null && this.world != null && this.dimension != null; }
    }

    private static final class State {
        String deviceId;
        String address = "";
        Account account;
        List<Frame> frames = new ArrayList<>();
        Frame current;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;
    private State state = new State();

    public Store(final Path folder) {
        this.file = folder.resolve("jellywater").resolve("state.json");
        try {
            if (Files.exists(this.file)) {
                final State read = GSON.fromJson(Files.readString(this.file), State.class);
                if (read != null) this.state = read;
            }
        } catch (final IOException | JsonParseException e) {
            Jellywater.LOGGER.warn("The saved settings cannot be read, starting over", e);
        }
        // A FILE EDITED BY HAND MAY LACK ANYTHING
        if (this.state.frames == null) this.state.frames = new ArrayList<>();
        this.state.frames.removeIf(frame -> frame == null || !frame.valid());
        if (this.state.current != null && !this.state.current.valid()) this.state.current = null;
        if (this.state.account != null && !this.state.account.complete()) this.state.account = null;
        if (this.state.address == null) this.state.address = "";
        if (this.state.deviceId == null || this.state.deviceId.isBlank()) {
            this.state.deviceId = "jellywater-" + UUID.randomUUID().toString().replace("-", "");
            this.save();
        }
    }

    public synchronized String deviceId() { return this.state.deviceId; }
    public synchronized String address() { return this.state.address; }
    public synchronized Account account() { return this.state.account; }
    public synchronized Frame current() { return this.state.current; }

    public synchronized void account(final Account account) {
        this.state.account = account;
        if (account != null) this.state.address = account.url();
        this.save();
    }

    public synchronized List<Frame> frames(final String world) {
        return this.state.frames.stream().filter(frame -> frame.world().equals(world)).toList();
    }

    /** Adds or renames a frame and makes it the one to play on. */
    public synchronized void link(final Frame frame) {
        this.state.frames.removeIf(frame::at);
        this.state.frames.add(frame);
        this.state.current = frame;
        this.save();
    }

    public synchronized void unlink(final Frame frame) {
        this.state.frames.removeIf(frame::at);
        if (this.state.current != null && this.state.current.at(frame)) this.state.current = null;
        this.save();
    }

    public synchronized void choose(final Frame frame) {
        this.state.current = frame;
        this.save();
    }

    private void save() {
        try {
            Files.createDirectories(this.file.getParent());
            final Path draft = this.file.resolveSibling("state.json.new");
            Files.deleteIfExists(draft);
            if (this.file.getFileSystem().supportedFileAttributeViews().contains("posix"))
                Files.createFile(draft, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(draft, GSON.toJson(this.state));
            Files.move(draft, this.file, StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException e) {
            Jellywater.LOGGER.error("The settings cannot be saved", e);
        }
    }
}
