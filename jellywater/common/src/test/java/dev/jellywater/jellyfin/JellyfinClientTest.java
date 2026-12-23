package dev.jellywater.jellyfin;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.watermedia.api.platform.Platform;
import org.watermedia.api.platform.PlatformException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the requests against a tiny server that answers what each test needs. */
class JellyfinClientTest {
    private static final String SERVER = "fdaa52290a1e480baec48bc5ec7707d1", ITEM = "0123456789abcdef0123456789abcdef";
    private static final Device DEVICE = new Device("game-1", "WaterFrames - Alex", "1.0");

    private record Answer(int status, String body) {}

    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private HttpServer http;
    private String url;

    @BeforeEach
    void open() throws IOException {
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.http.createContext("/", exchange -> {
            this.asked.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            this.authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            final Answer answer = this.answers.getOrDefault(exchange.getRequestURI().getPath(), new Answer(404, ""));
            if (answer.status() == 302) exchange.getResponseHeaders().add("Location", answer.body());
            final byte[] body = answer.status() == 302 ? new byte[0] : answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) exchange.getResponseBody().write(body);
            exchange.close();
        });
        this.http.start();
        this.url = "http://127.0.0.1:" + this.http.getAddress().getPort();
    }

    @AfterEach
    void close() { this.http.stop(0); }

    private Account account() { return new Account(this.url, SERVER, "Films", "user-1", "alex", "secret-token"); }

    private JellyfinPlatform platform(final Account account) { return new JellyfinPlatform(DEVICE, () -> account); }

    private void film() {
        this.answers.put("/Items/" + ITEM, new Answer(200, """
                {"Id":"%s","Type":"Movie","Name":"Harbor Lights","ProductionYear":1990,"RunTimeTicks":900000000,"MediaSources":[{"Id":"src1","MediaStreams":[
                {"Type":"Video","Index":0,"Width":1280,"Height":720,"RealFrameRate":30},{"Type":"Audio","Index":1},
                {"Type":"Subtitle","Index":2,"IsTextSubtitleStream":true,"DisplayTitle":"English","Language":"eng"},
                {"Type":"Subtitle","Index":3,"IsTextSubtitleStream":false,"DisplayTitle":"Pictures"}]}]}""".formatted(ITEM)));
    }

    @Test
    void triesTheAddressesPeopleMean() {
        assertEquals(List.of("https://films.example", "http://films.example", "http://films.example:8096"), JellyfinClient.candidates(" films.example/ "));
        assertEquals(List.of("https://10.0.0.2:8096", "http://10.0.0.2:8096"), JellyfinClient.candidates("10.0.0.2:8096"));
        assertEquals(List.of("http://a.example/jelly"), JellyfinClient.candidates("http://a.example/jelly/web/#/home"));
        assertEquals(List.of("https://a.example/j", "http://a.example/j", "http://a.example:8096/j"), JellyfinClient.candidates("a.example/j"));
        assertEquals(List.of(), JellyfinClient.candidates("  "));
        assertEquals(List.of(), JellyfinClient.candidates("ftp://a.example"));
    }

    @Test
    void findsAServerAndFollowsItsRedirect() throws Exception {
        this.answers.put("/System/Info/Public", new Answer(302, "/jelly/System/Info/Public"));
        this.answers.put("/jelly/System/Info/Public", new Answer(200, "{\"Id\":\"" + SERVER + "\",\"ServerName\":\"Films\"}"));
        assertEquals(new JellyfinClient.Server(this.url + "/jelly", SERVER, "Films"), JellyfinClient.find(DEVICE, this.url));
    }

    @Test
    void saysWhenThereIsNoJellyfin() {
        this.answers.put("/System/Info/Public", new Answer(200, "<html>hello</html>"));
        assertThrows(JellyfinException.class, () -> JellyfinClient.find(DEVICE, this.url));
        assertThrows(JellyfinException.class, () -> JellyfinClient.find(DEVICE, "not an address"));
        assertThrows(JellyfinException.class, () -> JellyfinClient.find(DEVICE, ""));
    }

    @Test
    void signsInWithACode() throws Exception {
        final JellyfinClient.Server server = new JellyfinClient.Server(this.url, SERVER, "Films");
        this.answers.put("/QuickConnect/Initiate", new Answer(200, "{\"Code\":\"123456\",\"Secret\":\"s+1\"}"));
        final JellyfinClient.Code code = JellyfinClient.startCode(DEVICE, server);
        assertEquals("123456", code.code());
        assertFalse(code.toString().contains("s+1"));

        this.answers.put("/QuickConnect/Connect", new Answer(200, "{\"Authenticated\":false}"));
        assertNull(JellyfinClient.pollCode(DEVICE, server, code));
        assertTrue(this.asked.getLast().contains("secret=s%2B1"));

        this.answers.put("/QuickConnect/Connect", new Answer(200, "{\"Authenticated\":true}"));
        this.answers.put("/Users/AuthenticateWithQuickConnect", new Answer(200, "{\"AccessToken\":\"secret-token\",\"User\":{\"Id\":\"user-1\",\"Name\":\"alex\"}}"));
        assertEquals(this.account(), JellyfinClient.pollCode(DEVICE, server, code));

        this.answers.remove("/QuickConnect/Connect");
        assertEquals(404, assertThrows(JellyfinException.class, () -> JellyfinClient.pollCode(DEVICE, server, code)).status());
    }

    @Test
    void saysWhenQuickConnectIsOff() {
        this.answers.put("/QuickConnect/Initiate", new Answer(401, ""));
        final JellyfinException e = assertThrows(JellyfinException.class, () -> JellyfinClient.startCode(DEVICE, new JellyfinClient.Server(this.url, SERVER, "Films")));
        assertTrue(e.getMessage().contains("switched off"));
    }

    @Test
    void opensAVideoWithoutPuttingTheTokenInALink() throws Exception {
        this.film();
        final Platform.Resolution resolution = this.platform(this.account()).resolve(URI.create(new FrameLink(SERVER, ITEM).text()));
        final Platform.Source source = resolution.sources().getFirst();
        assertEquals("Harbor Lights (1990)", source.metadata().title());
        assertEquals(90_000, source.metadata().durationMs());
        final Platform.Quality quality = source.qualities().getFirst();
        assertEquals(this.url + "/Videos/" + ITEM + "/stream?static=true&mediaSourceId=src1", quality.uri().toString());
        assertEquals(720, quality.height());
        assertEquals(1, source.subtitleTracks().size());
        assertEquals(this.url + "/Videos/" + ITEM + "/src1/Subtitles/2/0/Stream.srt", source.subtitleTracks().getFirst().uri().toString());
        assertFalse(resolution.toString().contains("secret-token"));
        assertTrue(this.authorizations.getLast().contains("Token=\"secret-token\""));
        assertTrue(this.asked.stream().noneMatch(request -> request.contains("secret-token")));
    }

    @Test
    void explainsWhyAVideoCannotOpen() {
        final URI link = URI.create(new FrameLink(SERVER, ITEM).text());
        this.denied(null, link, "Connect your Jellyfin account");
        this.denied(this.account(), URI.create(new FrameLink(ITEM, ITEM).text()), "another Jellyfin server");
        assertTrue(this.asked.isEmpty(), "the token must not travel for a link of another server");
        this.denied(this.account(), link, "has no access");
        this.answers.put("/Items/" + ITEM, new Answer(401, ""));
        this.denied(this.account(), link, "no longer valid");
        this.answers.put("/Items/" + ITEM, new Answer(200, "{\"Id\":\"x\",\"Type\":\"Series\",\"IsFolder\":true}"));
        this.denied(this.account(), link, "whole series");
        this.http.stop(0);
        this.denied(this.account(), link, "cannot be reached");
    }

    private void denied(final Account account, final URI link, final String why) {
        final PlatformException e = assertThrows(PlatformException.class, () -> this.platform(account).resolve(link));
        assertTrue(e.getMessage().contains(why), e.getMessage());
    }

    @Test
    void leavesOtherLinksToOtherPlatforms() throws Exception {
        assertNull(this.platform(this.account()).resolve(URI.create("https://example.com/video.mp4")));
        assertNull(this.platform(null).resolve(URI.create("https://example.com/video.mp4")));
    }

    @Test
    void searches() throws Exception {
        this.answers.put("/Items", new Answer(200, "{\"Items\":[{\"Id\":\"" + ITEM + "\",\"Type\":\"Episode\",\"Name\":\"Pilot\",\"SeriesName\":\"Tides\",\"ParentIndexNumber\":1,\"IndexNumber\":2}]}"));
        final var found = this.platform(this.account()).search("ti des&x", 5);
        assertEquals("Tides S1E2 - Pilot", found.getFirst().title());
        assertEquals(new FrameLink(SERVER, ITEM).text(), found.getFirst().uri().toString());
        assertTrue(this.asked.getLast().contains("searchTerm=ti%20des%26x"));
        assertEquals(List.of(), this.platform(null).search("tides", 5));
    }

    @Test
    void remembersWhatItOpened() throws Exception {
        final URI link = URI.create(new FrameLink(SERVER, ITEM).text());
        final JellyfinPlatform platform = this.platform(null);
        assertThrows(PlatformException.class, () -> platform.resolve(link));
        platform.resolve(URI.create("https://example.com/video.mp4"));
        assertEquals(java.util.Set.of(link), platform.takeOpened());
        assertEquals(java.util.Set.of(), platform.takeOpened());
    }

    @Test
    void writesTheYearOnce() throws Exception {
        this.answers.put("/Items/" + ITEM, new Answer(200, "{\"Id\":\"x\",\"Name\":\"Tides (1992)\",\"ProductionYear\":1992}"));
        assertEquals("Tides (1992)", JellyfinClient.of(DEVICE, this.account()).video(ITEM).title());
    }

    @Test
    void neverPrintsTheToken() {
        assertFalse(this.account().toString().contains("secret-token"));
        assertEquals("MediaBrowser Client=\"WaterFrames\", Device=\"ab\", DeviceId=\"i\", Version=\"1\"", new Device("i", "a\"\u00e9\nb", "1").authorization(null));
    }
}
