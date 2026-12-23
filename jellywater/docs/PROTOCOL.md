# Controlling a game from an app

There is no private channel between an app and the game. Both talk to the Jellyfin server with its normal API, so any app can do this, and nothing has to be opened in a router.

## 1. Connect

The game starts Quick Connect and shows a code. The app, signed in, approves it:

    POST /QuickConnect/Authorize?code=123456

The game belongs to the account that approved.

## 2. Find the games

    GET /Sessions

A game is a session with `Client` equal to `WaterFrames` and `SupportsRemoteControl` true. `DeviceName` is `WaterFrames - <player>`, `DeviceId` is stable for one install.
It is there while Minecraft runs, also outside a world. `NowPlayingItem` and `PlayState` tell what plays on the frame, refreshed every 10 seconds and at once after a change.

## 3. Play

    POST /Sessions/{Id}/Playing?playCommand=PlayNow&itemIds=a,b,c&startIndex=0&startPositionTicks=0

Movies, episodes and videos; a series or season has to be sent as its episodes. At most 128 fit on a frame. Every `playCommand` acts like `PlayNow`.
Positions count ticks, 10,000 per millisecond.
With more than one id the frame's loop is switched off, so the next one follows by itself. WATERFrAMES starts the list again after the last.

## 4. Control

| Request | Values |
|---|---|
| `POST /Sessions/{Id}/Playing/{command}` | `Pause`, `Unpause`, `PlayPause`, `Stop`, `NextTrack`, `PreviousTrack`, `Seek?seekPositionTicks=` |
| `POST /Sessions/{Id}/Command` | `{"Name":"SetVolume","Arguments":{"Volume":"40"}}`, or `VolumeUp`, `VolumeDown`, `Mute`, `Unmute`, `ToggleMute` |

The server answers 204 as soon as the game got the message. It does not say whether a frame played it: when none is linked or the player is too far away, only the player is told, above the hotbar.
An app can notice by `NowPlayingItem` staying empty.

## 5. Disconnect

    DELETE /Devices?id={DeviceId}

ends the sign-in of the game (administrators only). Everybody can disconnect inside the game.
