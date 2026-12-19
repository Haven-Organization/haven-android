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

**Widgets with their site in the app** have `url` the path of their page in a folder, from `bundled.json`'s folder,
such as `bridges/nostr/index.html?user=$matrix_user_id&theme=$theme`, and an `export` that tells the build how to make
the folder from the widget's own repository: nothing of the site is kept in this repository. On every build, the build
looks up the newest commit of `repo`'s `branch` (`main` if not given) and fetches it, so each build has the widget's
latest version; `commit` (a full hash) in place of `branch` pins it to that one instead. It runs `python <command>
<folder>` in it, and writes `config` beside the page as `config.json`. The export must need only Python's standard
library. The newest checkout of each is kept in `build/haven-bundled-sites/`, so a commit is only downloaded once; the
build needs `git`, Python 3 (`HAVEN_PYTHON`, else `python3`) and a connection to the repository on every build (it stops
if it can't reach it). Such a widget's id can only have a-z, 0-9 and `-`.

The app serves the folder at `https://<id>.a<number>.bundled.haven-android.invalid/` (without `.a<number>` for number 0),
from inside the widget's web view only (with `WebViewAssetLoader`; the name is never looked up). The number is the Matrix
account's on this device, so each account has storage of its own, deleted when it's signed out (`BundledSiteStorage`). So each one has an https origin, and storage, of its own: not
Element Call's (`appassets.androidplatform.net`), nor another widget's, nor the page Haven puts widgets in. It opens like
any widget, with `widgetId` and `parentUrl` added and `$theme` and the `$matrix_*` placeholders filled, and talks to
Haven through the widget API the same way. It isn't added to a room: when the user picks one, it runs in it as it is.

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
- The Fediverse, Bluesky and Nostr bridges' widgets (ids `fediverse`, `bluesky` and `nostr`, as on Desktop), made from
  [matrix-appservice-activitypub](https://github.com/Haven-Organization/matrix-appservice-activitypub),
  [matrix-appservice-atproto](https://github.com/Haven-Organization/matrix-appservice-atproto) and
  [matrix-appservice-nostr](https://github.com/Haven-Organization/matrix-appservice-nostr) with their
  `python -m bridge.widget_export`, into `bridges/<id>/`. Each export's `README.txt` says how its page works. Everyone
  always gets the page in the app, so fixes to a widget reach users with a new release. The exports can also run a
  bridge's current page instead (`--live` and `live`): Haven doesn't use that, so no code comes from a bridge's server.
  The `config` sets them up for glowers.club and haven.software:
  - `bridges`: which bridge the page signs in to (OpenID, through the widget API, as the hosted widget does). Users of
    glowers.club and haven.software sign in to their own server's bridge straight away. Users of any other server
    start without a bridge, browsing straight from the sources (Mastodon servers, Bluesky's AppView, Nostr relays),
    and are offered Sign In to haven.software's bridge (`"sign_in": "ask"`).
    A bridge's own page (its `url` and `/widget`) in a room, or added to Apps from one, opens the copy in the app instead.
  - The widgets' post buttons send messages and reactions as the user, delete their own, and upload files, once the user
    agrees, each time the widget is opened (`RoomlessWidgetDriver`). They name the room, so they work without one chosen.
  - Fediverse's `instances` are the servers its Home lists to start with. Nostr's relays are the ones in its page.

  The pages reach https://glowers.club, https://haven.software, https://pds.glowers.club, https://pds.haven.software,
  https://nostr.glowers.club and https://nostr.haven.software (which allow any origin for
  `/widget/api/`), and the sources they browse, over https and wss. The app allows any https
  host, so there's nothing to set for that.

  Each build takes the newest commit on each repository's main, and its log says which (`fediverse's widget: ... at
  <commit>`). To hold one at a version, give its `commit` in place of `branch`. The
  servers it's for are in its `config`.
- Buzzar, 3D worlds, a widget at https://buzzar.haven.software. `renderMain` in its url has it draw on the page's main
  thread: from a worker, as it would otherwise, the picture freezes in web views.
