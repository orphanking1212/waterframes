package dev.jellywater.jellyfin;

import org.watermedia.api.platform.Platform;
import org.watermedia.api.platform.PlatformException;
import org.watermedia.api.platform.PlatformResult;
import org.watermedia.api.util.HttpHeaders;
import org.watermedia.api.util.MediaType;
import org.watermedia.api.util.Metadata;
import org.watermedia.api.util.Track;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Teaches WATERMeDIA to open Jellyfin links and to search the library of the signed-in player. */
public final class JellyfinPlatform implements Platform {
    private final Device device;
    private final Supplier<Account> account;
    // LINKS ASKED FOR SINCE THE ACCOUNT LAST CHANGED
    private final Set<URI> opened = ConcurrentHashMap.newKeySet();

    /** @param account the current sign-in, or null while there is none; asked from any thread */
    public JellyfinPlatform(final Device device, final Supplier<Account> account) {
        this.device = device;
        this.account = account;
    }

    @Override
    public String name() { return "Jellyfin"; }

    @Override
    public Resolution resolve(final URI uri) throws PlatformException {
        final FrameLink link = FrameLink.parse(uri);
        if (link == null) return null;
        this.opened.add(uri);
        final Account account = this.account.get();
        if (account == null) throw new PlatformException(this.name(), "Connect your Jellyfin account to watch this");
        // THE TOKEN GOES TO ITS OWN SERVER ONLY, WHATEVER ADDRESS A LINK CAME WITH
        if (link.serverId() != null && !link.serverId().equalsIgnoreCase(account.serverId().replace("-", "")))
            throw new PlatformException(this.name(), "This video is on another Jellyfin server than " + account.serverName());

        final JellyfinClient client = JellyfinClient.of(this.device, account);
        final JellyfinClient.Video video;
        try {
            video = client.video(link.itemId());
        } catch (final JellyfinException e) {
            throw new PlatformException(this.name(), e.status() == 404 ? account.userName() + " has no access to this video" : e.getMessage(), e);
        }
        if (video.folder()) throw new PlatformException(this.name(), "Choose a movie or an episode, not a whole " + (video.type().isEmpty() ? "folder" : video.type().toLowerCase(Locale.ROOT)));

        final URI stream = client.stream(video);
        final HttpHeaders headers = HttpHeaders.defaults(stream).set("Authorization", client.authorization());
        final List<Track> subtitles = new ArrayList<>();
        for (final JellyfinClient.Subtitle subtitle: video.subtitles()) subtitles.add(new Track(subtitle.name(), subtitle.language(), client.subtitle(video, subtitle)));
        return new Resolution(null, new Source(MediaType.VIDEO, client.poster(video.id()), new Metadata(video.title(), video.overview(), null, video.durationMs(), account.serverName()),
                headers, List.of(new Quality(stream, video.width(), video.height(), video.fps())), null, subtitles));
    }

    /** Hands over the links opened so far. WATERMeDIA remembers their answers, which belong to the account that asked. */
    public Set<URI> takeOpened() {
        final Set<URI> links = Set.copyOf(this.opened);
        this.opened.removeAll(links);
        return links;
    }

    @Override
    public List<PlatformResult> search(final String query, final int limit) throws PlatformException {
        final Account account = this.account.get();
        if (account == null) return List.of();
        final JellyfinClient client = JellyfinClient.of(this.device, account);
        try {
            final List<PlatformResult> found = new ArrayList<>();
            for (final JellyfinClient.Video video: client.search(query, limit))
                found.add(new PlatformResult(this, video.title(), client.poster(video.id()), URI.create(new FrameLink(account.serverId(), video.id()).text())));
            return found;
        } catch (final JellyfinException | IllegalArgumentException e) {
            throw new PlatformException(this.name(), "Failed to search: " + e.getMessage(), e);
        }
    }
}
