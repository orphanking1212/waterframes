package dev.jellywater.jellyfin;

import java.io.IOException;

/** A request the server refused or never answered. */
public class JellyfinException extends IOException {
    private final int status;

    public JellyfinException(final String message, final int status, final Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** HTTP status, or zero when no answer came. */
    public int status() { return this.status; }

    /** The sign-in is no longer valid: it was revoked, or its user is gone. */
    public boolean signedOut() { return this.status == 401; }
}
