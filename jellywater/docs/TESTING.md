# Testing

`./gradlew test` runs the tests that need nothing else.

## Against a real server

`RealServerTest` signs in with a code, searches, reads a film and its subtitle, is controlled by another app, reports its progress and notices when its sign-in ends. It runs when these are set:

    JELLYFIN_URL=http://127.0.0.1:8096 JELLYFIN_USER=... JELLYFIN_PASSWORD=... ./gradlew test

The server needs Quick Connect switched on and exactly one film with "Harbor" in its name, with an external English subtitle holding the line `Hello from the harbor`. Use a throwaway server.

Sample films need regular keyframes (`ffmpeg ... -g 60`). A film with a single keyframe cannot be jumped in, which looks like a fault of the add-on.

## By hand, in the game

Tried with 0.1.0-alpha.1 in single player on Linux, with Jellyfin 12.4:

| | NeoForge | Fabric |
|---|---|---|
| Connect with a code | yes | yes |
| Link a frame, play from another app at a given place | yes | yes |
| Seek, pause, volume, next, previous, stop, saved place | yes | yes |
| Jellyfin server stops and returns | yes | yes |
| Sign-in ended on the server | yes | yes |
| Disconnect in the game | yes | - |
| Frame without an account shows a hint | yes | - |
| Frame starts by itself after connecting | - | yes |
| Too far from the frame | yes | - |
| Search in WATERFrAMES | yes | - |

Afterwards tried on NeoForge with an existing Jellyfin server and [OrphanJelly](https://github.com/orphanking1212/OrphanJelly) 1.0 as the app: connect, link a frame, send a title to it. On Fabric with a throwaway server: start at a given place, switch from a film to a series, go on to the next episode, stop.

Not tried: a Minecraft server with several players, Windows, macOS, the finished jars in a normal launcher, many other mods at once.
