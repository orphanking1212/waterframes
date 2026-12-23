package dev.jellywater.jellyfin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Keeps this game listed as a device to play on, and hears what other Jellyfin apps ask of it. The connection
 * goes out from here to the server, so no port has to be open. It comes back by itself after a failure.
 */
public final class RemoteSession implements AutoCloseable {
    /** What to do with a request. Every method is called from the thread of the session. */
    public interface Listener {
        /** Play {@code itemIds}, starting with the one at {@code index}. */
        void play(List<String> itemIds, int index, long startMs);

        void pause(PauseMode mode);
        void stop();
        void seek(long ms);
        void next();
        void previous();

        /** Set the volume, 0 to 100. */
        void volume(int volume);

        /** Turn the volume up or down one step. */
        void volumeStep(boolean up);

        /** Mute, unmute, or switch when null. */
        void mute(Boolean muted);

        /** The connection came up or went down. */
        void online(boolean online);

        /** The server no longer accepts this sign-in; the session has ended for good. */
        void signedOut();
    }

    public enum PauseMode { PAUSE, RESUME, TOGGLE }

    private static final int KEEP_ALIVE_SECONDS = 25;
    private static final int MAX_WAIT_SECONDS = 60;
    private static final int MAX_MESSAGE = 1 << 20;

    private final JellyfinClient client;
    private final Listener listener;
    private final Thread thread;
    private volatile boolean closed;

    public RemoteSession(final JellyfinClient client, final Listener listener) {
        this.client = client;
        this.listener = listener;
        this.thread = new Thread(this::run, "Jellywater-Session");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    @Override
    public void close() {
        this.closed = true;
        this.thread.interrupt();
    }

    private void run() {
        int wait = 2;
        while (!this.closed) {
            final CountDownLatch ended = new CountDownLatch(1);
            WebSocket socket = null;
            boolean up = false;
            try {
                // ASKED FIRST: IT SAYS CLEARLY WHEN THE SIGN-IN WAS REVOKED, WHICH A REFUSED SOCKET DOES NOT
                this.client.capabilities();
                socket = JellyfinClient.HTTP.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                        .header("Authorization", this.client.authorization())
                        .buildAsync(this.client.socket(), new Reader(ended)).get(15, TimeUnit.SECONDS);
                // THE SERVER FORGETS THE CAPABILITIES OF A SESSION THAT WAS NOT OPEN YET
                this.client.capabilities();
                up = true;
                wait = 2;
                this.listener.online(true);
                while (!ended.await(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
                    socket.sendText("{\"MessageType\":\"KeepAlive\"}", true).get(10, TimeUnit.SECONDS);
            } catch (final JellyfinException e) {
                if (e.signedOut() && !this.closed) {
                    this.closed = true;
                    this.listener.signedOut();
                }
            } catch (final InterruptedException e) {
                // ONLY close() INTERRUPTS
                this.closed = true;
            } catch (final Exception e) {
                // A LOST CONNECTION; THE NEXT ROUND TRIES AGAIN
            } finally {
                if (socket != null) socket.abort();
                if (up) this.listener.online(false);
            }
            if (this.closed) return;
            try {
                Thread.sleep(wait * 1_000L);
            } catch (final InterruptedException e) {
                return;
            }
            wait = Math.min(MAX_WAIT_SECONDS, wait * 2);
        }
    }

    // COLLECTS THE PIECES OF A MESSAGE AND HANDS THE WHOLE ONE OVER
    private final class Reader implements WebSocket.Listener {
        private final CountDownLatch ended;
        private final StringBuilder text = new StringBuilder();

        private Reader(final CountDownLatch ended) { this.ended = ended; }

        @Override
        public CompletionStage<?> onText(final WebSocket socket, final CharSequence data, final boolean last) {
            if (this.text.length() + data.length() <= MAX_MESSAGE) this.text.append(data);
            if (last) {
                final String message = this.text.toString();
                this.text.setLength(0);
                // ONE BROKEN MESSAGE MUST NOT TAKE THE CONNECTION DOWN
                try {
                    if (!RemoteSession.this.closed) handle(message, RemoteSession.this.listener);
                } catch (final JellyfinException | RuntimeException ignored) {}
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(final WebSocket socket, final int code, final String reason) {
            this.ended.countDown();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(final WebSocket socket, final Throwable error) { this.ended.countDown(); }
    }

    static void handle(final String message, final Listener listener) throws JellyfinException {
        final JsonObject root = JellyfinClient.object(JellyfinClient.parse(message));
        final JsonObject data = JellyfinClient.object(root.get("Data"));
        switch (JellyfinClient.text(root, "MessageType", "")) {
            case "Play" -> {
                final List<String> ids = new ArrayList<>();
                for (final JsonElement id: JellyfinClient.array(data, "ItemIds")) ids.add(id.getAsString());
                if (ids.isEmpty()) return;
                final int index = Math.clamp(JellyfinClient.number(data, "StartIndex"), 0, ids.size() - 1);
                listener.play(ids, index, ms(data, "StartPositionTicks"));
            }
            case "Playstate" -> {
                switch (JellyfinClient.text(data, "Command", "")) {
                    case "Pause" -> listener.pause(PauseMode.PAUSE);
                    case "Unpause" -> listener.pause(PauseMode.RESUME);
                    case "PlayPause" -> listener.pause(PauseMode.TOGGLE);
                    case "Stop" -> listener.stop();
                    case "Seek" -> listener.seek(ms(data, "SeekPositionTicks"));
                    case "NextTrack" -> listener.next();
                    case "PreviousTrack" -> listener.previous();
                    default -> {}
                }
            }
            case "GeneralCommand" -> {
                switch (JellyfinClient.text(data, "Name", "")) {
                    case "VolumeUp" -> listener.volumeStep(true);
                    case "VolumeDown" -> listener.volumeStep(false);
                    case "Mute" -> listener.mute(true);
                    case "Unmute" -> listener.mute(false);
                    case "ToggleMute" -> listener.mute(null);
                    // THE ARGUMENTS ARRIVE AS TEXT
                    case "SetVolume" -> listener.volume(Math.clamp(Integer.parseInt(JellyfinClient.text(JellyfinClient.object(data.get("Arguments")), "Volume", "")), 0, 100));
                    default -> {}
                }
            }
            default -> {}
        }
    }

    private static long ms(final JsonObject data, final String key) {
        final JsonElement value = data.get(key);
        return value != null && value.isJsonPrimitive() ? Math.max(0, value.getAsLong() / JellyfinClient.TICKS_PER_MS) : 0;
    }
}
