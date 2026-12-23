package dev.jellywater.jellyfin;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The link a frame stores. Every player near a frame receives its link, so it names the server by its id and
 * holds neither the address of the server nor anything secret. Each game fills in its own address and sign-in.
 * <p>
 * The host ends in {@code .invalid}, a name reserved to never exist: a game without the add-on asks nobody.
 *
 * @param serverId id of the server, or null when a pasted link does not say
 * @param itemId   id of the movie, episode or video
 */
public record FrameLink(String serverId, String itemId) {
    public static final String HOST = "jellyfin.invalid";

    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern ITEM = Pattern.compile("[?&]id=([0-9a-fA-F-]{32,36})(?=&|$)");
    private static final Pattern SERVER = Pattern.compile("[?&]serverId=([0-9a-fA-F-]{32,36})(?=&|$)");

    public FrameLink {
        serverId = serverId == null ? null : id(serverId);
        itemId = id(itemId);
        if (itemId == null) throw new IllegalArgumentException("Not a Jellyfin item id");
    }

    /** Reads a link of this add-on, or one copied from the address bar of Jellyfin's web page; null for any other link. */
    public static FrameLink parse(final URI uri) {
        if (uri == null || uri.getHost() == null && uri.getRawAuthority() == null) return null;
        final String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return null;

        if (HOST.equalsIgnoreCase(uri.getHost())) {
            final String[] parts = String.valueOf(uri.getPath()).split("/");
            if (parts.length != 3 || id(parts[1]) == null || id(parts[2]) == null) return null;
            return new FrameLink(parts[1], parts[2]);
        }

        // THE WEB PAGE KEEPS ITS PLACE BEHIND THE #: https://host/web/#/details?id=...&serverId=...
        final String place = uri.getRawFragment();
        if (place == null || !String.valueOf(uri.getPath()).contains("/web") || !place.matches("!?/?(details|item)\\b.*")) return null;
        final Matcher item = ITEM.matcher(place);
        if (!item.find() || id(item.group(1)) == null) return null;
        final Matcher server = SERVER.matcher(place);
        return new FrameLink(server.find() ? server.group(1) : null, item.group(1));
    }

    /** The text to put on a frame. */
    public String text() {
        if (this.serverId == null) throw new IllegalStateException("A frame link needs its server");
        return "https://" + HOST + "/" + this.serverId + "/" + this.itemId;
    }

    // IDS COME WITH AND WITHOUT DASHES; ONE FORM KEEPS TWO LINKS TO ONE VIDEO EQUAL
    private static String id(final String text) {
        if (text == null) return null;
        final String id = text.replace("-", "").toLowerCase(Locale.ROOT);
        return ID.matcher(id).matches() ? id : null;
    }
}
