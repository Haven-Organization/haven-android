# Bundled apps

Widgets and games can be built into the app, for everyone to have with no room to join first, like Haven Desktop's
`haven.apps.bundled`. A build has none by default. To build with your own, make a folder with a `bundled.json` and the
files it names, and set `HAVEN_BUNDLED_APPS` in the environment, or `haven.bundledApps` in `local.properties`, to its path
(from the project's folder, or an absolute one), then build as usual:

```
HAVEN_BUNDLED_APPS=/path/to/my-apps ./gradlew assembleFdroidScDefaultRelease
```

The build stops if the folder isn't right, such as when a file named in it isn't there. Releases are built with the apps
in `bundled-apps/` (`.github/workflows/release.yml`). `bundled.json` is in Desktop's format:

```json
{
    "bundled": [
        {
            "id": "notes",
            "type": "widget",
            "name": "Notes",
            "url": "https://notes.example.org/widget?user=$matrix_user_id&room=$matrix_room_id&theme=$theme",
            "avatar": "mxc://example.org/abcdef"
        },
        { "id": "chess", "type": "game", "name": "Chess", "url": "games/chess.xdc", "icon": "games/chess.png" },
        { "id": "turtle", "type": "game", "name": "Turtle", "url": "mxc://example.org/ghijkl", "flash": true }
    ]
}
```

They show in everyone's apps before their own, and each user can pin or hide them, but not remove them. A bundled game
isn't shown to someone who has the same one (by its file, or its MXC) in their apps already. `id` is what a user's
choices about the app are kept under: don't change it, and use the same one as on Desktop for the same app, so a user's
choices follow them. Each entry needs `id`, `type`, `name` and `url`.

**Widgets** start without a room: `$matrix_room_id` in the url is empty until the user picks one. A widget can ask for the
user to pick one with a `software.haven.choose_room` widget API request (`fromWidget`, no data). `avatar` is an `mxc://`
URI or an https URL. `widget_type` (default `m.custom`) and `data` are as in a widget's state event. For https sites only:

- `"shared_memory": true` lets the widget's site use shared memory (`SharedArrayBuffer`), if it also sends a
  `Document-Isolation-Policy` header. All of the app's web pages are in one process, so hostile code there could in theory
  read the memory of other widgets, games and calls: only for a site you trust. It takes a recent web view (about version
  153); with an older one, the widget offers to open the site in the browser instead.
- `"microphone": true` lets the site ask for the microphone. The user is asked each time they open the widget. Without it,
  the microphone is refused.
- `"world_relay": true` lets the widget act as the user in 3D worlds (rooms of type `org.matrix.msc3815.world`, unencrypted)
  without signing in, once they agree, as on Desktop. Haven does a fixed list of named actions for it, checking and asking
  about them, and never gives it the access token, keys or other rooms. Users can turn it off in Settings > Apps. See
  `features/widgets/impl/.../worldrelay`.

**Games** are webxdc (`.xdc`) or Flash (`.swf`, in a build with Ruffle, see [haven-flash.md](haven-flash.md)) files, from:

- a file in the app: put it in the folder (such as in `games/`), with `url` its path from there. It makes the app that
  much bigger;
- an `mxc://` URI that all users' servers can fetch. It's downloaded when it's first played, and kept in the device's game
  cache;
- an `https://` URL.

A game's save and moves are kept by a hash of its file, so a new version of the file starts afresh. `flash` says what kind
of file it is when its url doesn't end in `.swf`. `icon` is an image next to `bundled.json`, an `mxc://` URI or an https
URL.

## What's in releases

- [CrappyBird](https://github.com/ArcaneCircle/CrappyBird) 1.5.0, MIT licensed: `bundled-apps/games/CrappyBird_1.5.0.xdc`,
  its release's `app.xdc` as it is, with its icon and license beside it. Keep a bundled file's license with it.
- Buzzar, 3D worlds, a widget at https://buzzar.haven.software. `renderMain` in its url has it draw on the page's main
  thread: from a worker, as it would otherwise, the picture freezes in web views.
