# Bundled apps

Widgets and games can be given to everyone with the app, with no room to join first, like Haven Desktop's
`haven.apps.bundled`. They're defined by a file built into the app:
`features/social/impl/src/main/assets/haven_apps/bundled.json`, in Desktop's format:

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

They show in everyone's apps before their own, and each user can pin or hide them, but not remove them. `id` is what a
user's choices about the app are kept under: don't change it, and use the same one as on Desktop for the same app, so a
user's choices follow them. Each entry needs `id`, `type`, `name` and `url`. An entry that isn't right is ignored, with a
warning in the log.

**Widgets** start without a room: `$matrix_room_id` in the url is empty until the user picks one. A widget can ask for the
user to pick one with a `software.haven.choose_room` widget API request (`fromWidget`, no data). `avatar` is an `mxc://`
URI or an https URL. `widget_type` (default `m.custom`) and `data` are as in a widget's state event.

**Games** are webxdc (`.xdc`) or Flash (`.swf`, in a build with Ruffle, see [haven-flash.md](haven-flash.md)) files, from:

- a file in the app: put it next to `bundled.json` (such as in `haven_apps/games/`), with `url` its path from there. It
  makes the app that much bigger;
- an `mxc://` URI that all users' servers can fetch. It's downloaded when it's first played, and kept in the device's game
  cache;
- an `https://` URL.

A game's save and moves are kept by a hash of its file, so a new version of the file starts afresh. `flash` says what kind
of file it is when its url doesn't end in `.swf`. `icon` is an image next to `bundled.json`, an `mxc://` URI or an https
URL.
