package dev.jellywater.jellyfin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RemoteSessionTest {
    /** Writes down what it was asked. */
    static final class Notes implements RemoteSession.Listener {
        final List<String> heard = java.util.Collections.synchronizedList(new ArrayList<>());

        @Override public void play(final List<String> ids, final int index, final long ms) { this.heard.add("play " + ids + " " + index + " " + ms); }
        @Override public void pause(final RemoteSession.PauseMode mode) { this.heard.add("pause " + mode); }
        @Override public void stop() { this.heard.add("stop"); }
        @Override public void seek(final long ms) { this.heard.add("seek " + ms); }
        @Override public void next() { this.heard.add("next"); }
        @Override public void previous() { this.heard.add("previous"); }
        @Override public void volume(final int volume) { this.heard.add("volume " + volume); }
        @Override public void volumeStep(final boolean up) { this.heard.add("step " + up); }
        @Override public void mute(final Boolean muted) { this.heard.add("mute " + muted); }
        @Override public void online(final boolean online) { this.heard.add("online " + online); }
        @Override public void signedOut() { this.heard.add("signed out"); }
    }

    private static List<String> heard(final String... messages) throws JellyfinException {
        final Notes notes = new Notes();
        for (final String message: messages) RemoteSession.handle(message, notes);
        return notes.heard;
    }

    @Test
    void understandsPlay() throws Exception {
        assertEquals(List.of("play [a, b] 1 5000", "play [a] 0 0"), heard(
                "{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"a\",\"b\"],\"StartIndex\":1,\"StartPositionTicks\":50000000,\"PlayCommand\":\"PlayNow\"}}",
                "{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"a\"],\"StartIndex\":9}}",
                "{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[]}}"));
    }

    @Test
    void understandsControls() throws Exception {
        assertEquals(List.of("pause PAUSE", "pause RESUME", "pause TOGGLE", "stop", "seek 1000", "next", "previous"), heard(
                state("Pause"), state("Unpause"), state("PlayPause"), state("Stop"), "{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"Seek\",\"SeekPositionTicks\":10000000}}", state("NextTrack"), state("PreviousTrack")));
        assertEquals(List.of("step true", "step false", "mute true", "mute false", "mute null", "volume 100"), heard(
                general("VolumeUp"), general("VolumeDown"), general("Mute"), general("Unmute"), general("ToggleMute"),
                "{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetVolume\",\"Arguments\":{\"Volume\":\"400\"}}}"));
    }

    private static String state(final String command) { return "{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"" + command + "\"}}"; }
    private static String general(final String name) { return "{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"" + name + "\"}}"; }

    @Test
    void ignoresTheRest() throws Exception {
        assertEquals(List.of(), heard("", "[]", "{}", "{\"MessageType\":\"KeepAlive\"}", "{\"MessageType\":\"Playstate\"}", "{\"MessageType\":\"Play\",\"Data\":\"x\"}"));
        assertThrows(JellyfinException.class, () -> heard("{broken"));
    }
}
