# Jellywater

Jellyfin support for [WATERFrAMES](https://github.com/SrRapero720/waterframes) 3, as a separate client-side mod.
Minecraft 1.21.1, NeoForge and Fabric.

- **Connect with a code.** Press `J`, type the server address, and enter the code shown in any Jellyfin app that has Quick Connect. No password is typed into the game.
- **Link a frame.** Look at a frame, press `J`, give it a name, press *Link this frame*. Several frames can be linked; the marked one is where videos play.
- **Play from another device.** The game appears in Jellyfin apps as a device to play on, named `WaterFrames - <player>`. Play, pause, seek, stop, next, previous, volume and mute work, and the place in a film is saved.
- **Search in the game.** WATERFrAMES' own search finds films and episodes of the library.
- **Paste a link.** A link copied from Jellyfin's web page (`.../web/#/details?id=...`) plays on a frame. Unlike the links the add-on makes, a pasted one shows the server's address to everybody near the frame.

## How it works

A frame's link is sent to every player near it, so it holds only the ids of the server and the video
(`https://jellyfin.invalid/<server>/<video>`), never an address or a sign-in. Each game opens it with the account of its own player.
Whoever watches therefore needs this mod and an account on the same Jellyfin server.

The Minecraft server needs WATERFrAMES, not this mod. It still decides who may change which frame and from how far away.

| Where | What |
|---|---|
| `common/.../jellyfin` | Jellyfin requests, the remote session, the WATERMeDIA platform. No Minecraft classes |
| `common/.../client` | Screen, saved settings, and `FrameControl`, the only class that touches WATERFrAMES |
| `neoforge`, `fabric` | One entry point each |
| `docs/PROTOCOL.md` | How an app finds and controls a game |
| `docs/TESTING.md` | How to run the tests and what was tried by hand |

## Building

`./gradlew build` with any Java from 21 on; the right one is downloaded. The jars land in `neoforge/build/libs` and `fabric/build/libs`.
`./gradlew :neoforge:runClient` and `:fabric:runClient` start the game with everything installed.

## What is saved

`config/jellywater/state.json` holds the sign-in, the linked frames and a random id of this install. The sign-in is stored as plain text,
readable only by the user of the computer on Linux and macOS. **Never put this file in a modpack.** *Disconnect* removes the sign-in here and on the server.

## Known limits

- Films play as the original file. There is no smaller version for slow connections, and a format WATERMeDIA cannot decode does not play.
- WATERMeDIA receives the text subtitles, but WATERFrAMES 3.0.0-alpha.2 has no way to show or choose them. The same goes for other audio languages.
- Players without an account see a dark frame and a hint. There is no guest viewing.
- One Jellyfin server at a time.
- Other apps control one frame at a time, and only while its player is close enough for WATERFrAMES to allow it.
- WATERMeDIA can be set to play only listed sites. `jellyfin.invalid` has to be on that list then.
- It uses WATERFrAMES classes that are not a promised API (`DisplayTile`, `DisplayData`, `DisplayNetwork`, `DisplayList`, `WaterFramesConfig`), so a new version may need changes in `FrameControl`.

## Before publishing

- `modauthor` and `modlicense` in `gradle.properties` are placeholders for the owner to decide.
- WATERMeDIA's licence forbids shipping it inside another mod and selling add-ons. This mod only depends on it.
