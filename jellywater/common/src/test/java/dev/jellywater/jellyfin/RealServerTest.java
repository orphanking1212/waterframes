package dev.jellywater.jellyfin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.watermedia.api.platform.Platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** The whole trip against a real Jellyfin server; docs/TESTING.md tells how to start one. Skipped without it. */
@EnabledIfEnvironmentVariable(named = "JELLYFIN_URL", matches = ".+")
class RealServerTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String URL = System.getenv("JELLYFIN_URL");
    private static final String APP = "MediaBrowser Client=\"Test app\", Device=\"Test\", DeviceId=\"test-app\", Version=\"1\"";

    private static String app(final String method, final String path, final String body, final String token) throws Exception {
        final HttpResponse<String> answer = HTTP.send(HttpRequest.newBuilder(URI.create(URL + path)).header("Content-Type", "application/json")
                .header("Authorization", token == null ? APP : APP + ", Token=\"" + token + "\"").method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(answer.statusCode() < 300, method + " " + path + " " + answer.statusCode());
        return answer.body();
    }

    private static void await(final String what, final BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 150 && !done.getAsBoolean(); i++) Thread.sleep(100);
        assertTrue(done.getAsBoolean(), what);
    }

    private static JsonObject session(final String token, final String device) throws Exception {
        for (final var each: JsonParser.parseString(app("GET", "/Sessions", "", token)).getAsJsonArray())
            if (device.equals(JellyfinClient.text(each.getAsJsonObject(), "DeviceId"))) return each.getAsJsonObject();
        return null;
    }

    @Test
    void connectsPlaysReportsAndLeaves() throws Exception {
        final JsonObject login = new JsonObject();
        login.addProperty("Username", System.getenv("JELLYFIN_USER"));
        login.addProperty("Pw", System.getenv("JELLYFIN_PASSWORD"));
        final String token = JellyfinClient.text(JsonParser.parseString(app("POST", "/Users/AuthenticateByName", login.toString(), null)).getAsJsonObject(), "AccessToken");

        // SIGN IN WITH A CODE APPROVED BY ANOTHER APP
        final Device device = new Device("jellywater-test-" + System.nanoTime(), "WaterFrames - Test", "1.0");
        final JellyfinClient.Server server = JellyfinClient.find(device, URL);
        final JellyfinClient.Code code = JellyfinClient.startCode(device, server);
        assertNull(JellyfinClient.pollCode(device, server, code));
        app("POST", "/QuickConnect/Authorize?code=" + code.code(), "", token);
        final Account account = JellyfinClient.pollCode(device, server, code);
        assertNotNull(account);
        final JellyfinClient client = JellyfinClient.of(device, account);

        // FIND A FILM AND READ ITS FILE AND SUBTITLE
        final JellyfinPlatform platform = new JellyfinPlatform(device, () -> account);
        final var found = platform.search("Harbor", 5);
        assertEquals(1, found.size());
        final Platform.Source source = platform.resolve(found.getFirst().uri()).sources().getFirst();
        final HttpResponse<byte[]> file = HTTP.send(HttpRequest.newBuilder(source.qualities().getFirst().uri()).header("Authorization", client.authorization()).header("Range", "bytes=100-199").build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(206, file.statusCode());
        assertEquals(100, file.body().length);
        final HttpResponse<String> text = HTTP.send(HttpRequest.newBuilder(source.subtitleTracks().getFirst().uri()).header("Authorization", client.authorization()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, text.statusCode());
        assertTrue(text.body().contains("Hello from the harbor"));

        // BE A DEVICE OTHER APPS PLAY ON
        final RemoteSessionTest.Notes notes = new RemoteSessionTest.Notes();
        final String item = FrameLink.parse(found.getFirst().uri()).itemId();
        try (RemoteSession session = new RemoteSession(client, notes)) {
            await("online", () -> notes.heard.contains("online true"));
            final JsonObject seen = session(token, device.id());
            assertNotNull(seen);
            assertEquals("WaterFrames", JellyfinClient.text(seen, "Client"));
            assertTrue(JellyfinClient.bool(seen, "SupportsRemoteControl"), seen.toString());
            final String id = JellyfinClient.text(seen, "Id");
            app("POST", "/Sessions/" + id + "/Playing?playCommand=PlayNow&itemIds=" + item + "&startPositionTicks=300000000", "", token);
            await("play", () -> notes.heard.contains("play [" + item + "] 0 30000") || notes.heard.stream().anyMatch(line -> line.startsWith("play ") && line.replace("-", "").equals("play [" + item + "] 0 30000")));
            app("POST", "/Sessions/" + id + "/Playing/Seek?seekPositionTicks=450000000", "", token);
            app("POST", "/Sessions/" + id + "/Playing/Pause", "", token);
            app("POST", "/Sessions/" + id + "/Command", "{\"Name\":\"SetVolume\",\"Arguments\":{\"Volume\":\"40\"}}", token);
            await("controls", () -> notes.heard.containsAll(List.of("seek 45000", "pause PAUSE", "volume 40")));

            client.report(JellyfinClient.Moment.START, item, 1_000, false, 50, false);
            client.report(JellyfinClient.Moment.PROGRESS, item, 45_000, true, 50, false);
            final JsonObject playing = session(token, device.id());
            assertTrue(playing.has("NowPlayingItem"));
            assertEquals(450_000_000L, playing.getAsJsonObject("PlayState").get("PositionTicks").getAsLong());
            client.report(JellyfinClient.Moment.STOP, item, 45_000, true, 0, false);

            // A SIGN-IN ENDED ELSEWHERE IS NOTICED
            client.logout();
            await("signed out", () -> notes.heard.contains("signed out"));
        }
        assertTrue(assertThrows(JellyfinException.class, () -> client.video(item)).signedOut());
    }
}
