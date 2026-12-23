package dev.jellywater.jellyfin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** The few requests the add-on makes to a Jellyfin server. Every call blocks, so none may run on the game thread. */
public final class JellyfinClient {
    /** Jellyfin counts time in ticks of 100 nanoseconds. */
    public static final long TICKS_PER_MS = 10_000L;

    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    // A REDIRECT IS FOLLOWED ONLY WHILE LOOKING FOR A SERVER: LATER ON IT COULD CARRY THE TOKEN SOMEWHERE ELSE
    private static final HttpClient FINDER = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).followRedirects(HttpClient.Redirect.NORMAL).build();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();

    private final Device device;
    private final String url;
    private final Account account;

    private JellyfinClient(final Device device, final String url, final Account account) {
        this.device = device;
        this.url = url;
        this.account = account;
    }

    /** A client signed in as {@code account}. */
    public static JellyfinClient of(final Device device, final Account account) {
        return new JellyfinClient(device, account.url(), account);
    }

    // FINDING A SERVER AND SIGNING IN

    /** A server that answered. */
    public record Server(String url, String id, String name) {}

    /** What the player types on another device, and the secret that later turns it into a sign-in. */
    public record Code(String code, String secret) {
        @Override
        public String toString() { return "Code[" + this.code + "]"; }
    }

    /** Finds the server behind an address as people type it, with or without scheme and port. */
    public static Server find(final Device device, final String typed) throws JellyfinException {
        JellyfinException last = null;
        for (final String base: candidates(typed)) {
            try {
                final HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/System/Info/Public"))
                        .timeout(TIMEOUT).header("Authorization", device.authorization(null)).header("Accept", "application/json").build();
                final HttpResponse<String> answer = send(FINDER, request);
                final JsonObject info = object(parse(answer.body()));
                final String id = text(info, "Id");
                if (id == null) throw new JellyfinException("No Jellyfin server answers there", 0, null);
                // THE ADDRESS IT ENDED UP AT AFTER REDIRECTS IS THE ONE TO KEEP
                final String landed = answer.uri().toString();
                final int path = landed.indexOf("/System/Info/Public");
                return new Server(path < 0 ? base : landed.substring(0, path), id, text(info, "ServerName", "Jellyfin"));
            } catch (final IllegalArgumentException malformed) {
                last = new JellyfinException("That is not an address", 0, malformed);
            } catch (final JellyfinException failure) {
                last = failure;
            }
        }
        throw last != null ? last : new JellyfinException("That is not an address", 0, null);
    }

    /** The addresses worth trying for {@code typed}, best first. */
    static List<String> candidates(final String typed) {
        String text = typed == null ? "" : typed.strip();
        final int web = text.indexOf("/web");
        if (web > 0) text = text.substring(0, web);
        text = text.replaceAll("/+$", "");
        if (text.isEmpty()) return List.of();
        if (text.matches("(?i)https?://.+")) return List.of(text);
        if (text.contains("://")) return List.of();
        final List<String> found = new ArrayList<>(List.of("https://" + text, "http://" + text));
        if (!text.matches(".*:\\d+(/.*)?")) {
            final int slash = text.indexOf('/');
            found.add("http://" + (slash < 0 ? text + ":8096" : text.substring(0, slash) + ":8096" + text.substring(slash)));
        }
        return found;
    }

    /** Asks for a Quick Connect code. */
    public static Code startCode(final Device device, final Server server) throws JellyfinException {
        try {
            final JsonObject answer = object(new JellyfinClient(device, server.url(), null).call("POST", "/QuickConnect/Initiate", null));
            return new Code(text(answer, "Code", ""), text(answer, "Secret", ""));
        } catch (final JellyfinException e) {
            if (e.status() == 401) throw new JellyfinException("Quick Connect is switched off on this server", e.status(), e);
            throw e;
        }
    }

    /** The sign-in once the code was approved, null while it waits. A code that ran out throws with status 404. */
    public static Account pollCode(final Device device, final Server server, final Code code) throws JellyfinException {
        final JellyfinClient client = new JellyfinClient(device, server.url(), null);
        final JsonObject state = object(client.call("GET", "/QuickConnect/Connect?secret=" + escape(code.secret()), null));
        if (!bool(state, "Authenticated")) return null;
        final JsonObject body = new JsonObject();
        body.addProperty("Secret", code.secret());
        final JsonObject answer = object(client.call("POST", "/Users/AuthenticateWithQuickConnect", body));
        final JsonObject user = object(answer.get("User"));
        final Account account = new Account(server.url(), server.id(), server.name(), text(user, "Id"), text(user, "Name", "?"), text(answer, "AccessToken"));
        if (!account.complete()) throw new JellyfinException("The server sent an incomplete sign-in", 0, null);
        return account;
    }

    /** Ends this sign-in on the server too. */
    public void logout() throws JellyfinException { this.call("POST", "/Sessions/Logout", null); }

    // LIBRARY

    /** One movie, episode or other video. {@code width} and the like are zero when the server does not know them. */
    public record Video(String id, String type, String title, String overview, long durationMs, boolean folder, String sourceId,
                        int width, int height, float fps, List<Subtitle> subtitles) {}

    /** A text subtitle the server can deliver as a file. */
    public record Subtitle(int index, String name, String language) {}

    public Video video(final String itemId) throws JellyfinException {
        return video(object(this.call("GET", "/Items/" + escape(itemId) + "?userId=" + escape(this.account.userId()), null)));
    }

    /** Movies, episodes and videos whose name matches {@code query}. */
    public List<Video> search(final String query, final int limit) throws JellyfinException {
        final JsonObject answer = object(this.call("GET", "/Items?userId=" + escape(this.account.userId()) + "&recursive=true&includeItemTypes=Movie,Episode,Video,MusicVideo"
                + "&searchTerm=" + escape(query) + "&limit=" + limit, null));
        final List<Video> found = new ArrayList<>();
        for (final JsonElement item: array(answer, "Items")) found.add(video(object(item)));
        return found;
    }

    /** Address of the untouched file; it needs {@link #authorization()}. */
    public URI stream(final Video video) {
        return URI.create(this.url + "/Videos/" + escape(video.id()) + "/stream?static=true" + (video.sourceId() == null ? "" : "&mediaSourceId=" + escape(video.sourceId())));
    }

    public URI subtitle(final Video video, final Subtitle subtitle) {
        final String source = video.sourceId() == null ? video.id() : video.sourceId();
        return URI.create(this.url + "/Videos/" + escape(video.id()) + "/" + escape(source) + "/Subtitles/" + subtitle.index() + "/0/Stream.srt");
    }

    /** Address of the poster, which servers show without a sign-in. */
    public URI poster(final String itemId) {
        return URI.create(this.url + "/Items/" + escape(itemId) + "/Images/Primary?maxHeight=480&quality=90");
    }

    /** Header value every media request needs. */
    public String authorization() { return this.device.authorization(this.account.token()); }

    // WHAT PLAYS HERE, SO OTHER APPS SHOW IT AND THE PLACE IS KEPT

    /** Moments of a playback the server hears about. */
    public enum Moment {
        START("/Sessions/Playing"), PROGRESS("/Sessions/Playing/Progress"), STOP("/Sessions/Playing/Stopped");

        private final String path;

        Moment(final String path) { this.path = path; }
    }

    public void report(final Moment moment, final String itemId, final long positionMs, final boolean paused, final int volume, final boolean muted) throws JellyfinException {
        final JsonObject body = new JsonObject();
        body.addProperty("ItemId", itemId);
        body.addProperty("PositionTicks", Math.max(0, positionMs) * TICKS_PER_MS);
        if (moment != Moment.STOP) {
            body.addProperty("IsPaused", paused);
            body.addProperty("IsMuted", muted);
            body.addProperty("VolumeLevel", Math.clamp(volume, 0, 100));
            body.addProperty("CanSeek", true);
            body.addProperty("PlayMethod", "DirectPlay");
        }
        this.call("POST", moment.path, body);
    }

    /** Tells the server which commands of other apps this session follows. */
    void capabilities() throws JellyfinException {
        final JsonObject body = new JsonObject();
        body.add("PlayableMediaTypes", names("Video"));
        body.add("SupportedCommands", names("PlayState", "VolumeUp", "VolumeDown", "Mute", "Unmute", "ToggleMute", "SetVolume"));
        body.addProperty("SupportsMediaControl", true);
        this.call("POST", "/Sessions/Capabilities/Full", body);
    }

    URI socket() {
        return URI.create(this.url.replaceFirst("(?i)^http", "ws") + "/socket?deviceId=" + escape(this.device.id()));
    }

    // REQUESTS

    private JsonElement call(final String method, final String path, final JsonObject body) throws JellyfinException {
        final HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(this.url + path)).timeout(TIMEOUT)
                .header("Authorization", this.device.authorization(this.account == null ? null : this.account.token()))
                .header("Accept", "application/json");
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return parse(send(HTTP, request.build()).body());
    }

    private static HttpResponse<String> send(final HttpClient http, final HttpRequest request) throws JellyfinException {
        final HttpResponse<String> answer;
        try {
            answer = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JellyfinException("Cancelled", 0, e);
        } catch (final IOException e) {
            throw new JellyfinException("The server cannot be reached", 0, e);
        }
        final int status = answer.statusCode();
        if (status >= 200 && status < 300) return answer;
        throw new JellyfinException(switch (status) {
            case 401 -> "The sign-in is no longer valid";
            case 403 -> "This account may not do that";
            case 404 -> "The server does not have that";
            default -> "The server answered with error " + status;
        }, status, null);
    }

    private static Video video(final JsonObject item) {
        final String type = text(item, "Type", "");
        String title = text(item, "Name", "?");
        final String series = text(item, "SeriesName");
        if (series != null) {
            final int season = number(item, "ParentIndexNumber"), episode = number(item, "IndexNumber");
            title = series + (season > 0 && episode > 0 ? " S" + season + "E" + episode : "") + " - " + title;
        } else if (number(item, "ProductionYear") > 0) {
            // SOME LIBRARIES KEEP THE YEAR IN THE NAME
            final String year = " (" + number(item, "ProductionYear") + ")";
            if (!title.endsWith(year)) title += year;
        }

        final JsonArray sources = array(item, "MediaSources");
        final JsonObject source = sources.isEmpty() ? new JsonObject() : object(sources.get(0));
        int width = 0, height = 0;
        float fps = 0;
        final List<Subtitle> subtitles = new ArrayList<>();
        for (final JsonElement element: array(source, "MediaStreams")) {
            final JsonObject stream = object(element);
            final String kind = text(stream, "Type", "");
            if (kind.equals("Video") && width == 0) {
                width = Math.max(0, number(stream, "Width"));
                height = Math.max(0, number(stream, "Height"));
                fps = stream.has("RealFrameRate") && stream.get("RealFrameRate").isJsonPrimitive() ? Math.max(0, stream.get("RealFrameRate").getAsFloat()) : 0;
            } else if (kind.equals("Subtitle") && bool(stream, "IsTextSubtitleStream")) {
                subtitles.add(new Subtitle(number(stream, "Index"), text(stream, "DisplayTitle"), text(stream, "Language")));
            }
        }
        final long ticks = item.has("RunTimeTicks") && item.get("RunTimeTicks").isJsonPrimitive() ? item.get("RunTimeTicks").getAsLong() : 0;
        return new Video(text(item, "Id", ""), type, title, text(item, "Overview"), Math.max(0, ticks / TICKS_PER_MS), bool(item, "IsFolder"),
                text(source, "Id"), width, height, fps, List.copyOf(subtitles));
    }

    // JSON

    static JsonElement parse(final String body) throws JellyfinException {
        if (body == null || body.isBlank()) return new JsonObject();
        try {
            return JsonParser.parseString(body);
        } catch (final JsonParseException e) {
            throw new JellyfinException("No Jellyfin server answers there", 0, e);
        }
    }

    static JsonObject object(final JsonElement element) { return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject(); }

    static JsonArray array(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static String text(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    static String text(final JsonObject object, final String key, final String otherwise) {
        final String value = text(object, key);
        return value == null ? otherwise : value;
    }

    static int number(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsInt() : 0;
    }

    static boolean bool(final JsonObject object, final String key) {
        final JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsBoolean();
    }

    private static JsonArray names(final String... names) {
        final JsonArray array = new JsonArray();
        for (final String name: names) array.add(name);
        return array;
    }

    private static String escape(final String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }
}
