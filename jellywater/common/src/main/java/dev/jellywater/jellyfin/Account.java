package dev.jellywater.jellyfin;

/**
 * A Jellyfin sign-in of this game. It never leaves this computer except towards its own server.
 *
 * @param url      base address of the server, without a trailing slash
 * @param serverId id the server gives itself, the part of a link that says which server it belongs to
 */
public record Account(String url, String serverId, String serverName, String userId, String userName, String token) {
    /** Whether every field a request needs is there; a hand-edited or damaged file may lack some. */
    public boolean complete() {
        return filled(this.url) && filled(this.serverId) && filled(this.userId) && filled(this.token);
    }

    private static boolean filled(final String text) { return text != null && !text.isBlank(); }

    /** Leaves the token out, so it never reaches a log. */
    @Override
    public String toString() { return "Account[" + this.userName + " on " + this.serverName + "]"; }
}
