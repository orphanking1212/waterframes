package dev.jellywater.jellyfin;

/**
 * How this game introduces itself to a Jellyfin server.
 *
 * @param id   stable id of this game install
 * @param name name shown in the lists of devices to play on
 */
public record Device(String id, String name, String version) {
    /** Client name of the add-on. Apps look for it to find the games, so it is part of docs/PROTOCOL.md. */
    public static final String CLIENT = "WaterFrames";

    /** Value of the Authorization header; {@code token} is null before signing in. */
    public String authorization(final String token) {
        final String base = "MediaBrowser Client=\"" + CLIENT + "\", Device=\"" + clean(this.name) + "\", DeviceId=\"" + clean(this.id) + "\", Version=\"" + clean(this.version) + "\"";
        return token == null ? base : base + ", Token=\"" + clean(token) + "\"";
    }

    // A HEADER TAKES PLAIN ASCII ONLY AND A QUOTE WOULD END THE VALUE
    private static String clean(final String text) { return text.replaceAll("[^\\x20-\\x7E]|[\"\\\\,]", ""); }
}
