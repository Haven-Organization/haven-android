# Flash games

Flash games (`.swf` files) posted in rooms play like webxdc games when the build has
[Ruffle](https://ruffle.rs), the Flash player, built in: in the same sandbox, with the same cartridge, saves and Apps
entry, as on Haven Desktop. Without Ruffle, `.swf` files show as plain files.

Ruffle is off by default, since it adds about 29 MB to the app (two copies of the player, of which a device loads one).
Releases are built with it (`.github/workflows/release.yml`). To build with it, set `HAVEN_RUFFLE` in the environment,
or `haven.ruffle` in `local.properties`, then build as usual:

```
HAVEN_RUFFLE=0.7.1 ./gradlew assembleFdroidScDefaultRelease
```

`HAVEN_RUFFLE` takes the same values as Haven Desktop's:

- `latest`: the latest stable Ruffle release, downloaded from npm (`@ruffle-rs/ruffle`) and checked against npm's
  integrity hash.
- `0.7.1`: that release, or any other version or dist-tag npm has (such as `nightly`).
- `/path/to/ruffle`: your own copy: a folder with `ruffle.js` in it, Ruffle's `web-selfhosted` `.zip` from its GitHub
  releases, or an npm package `.tgz`.

The copy goes in the widgets module's generated assets (`features/widgets/impl/build/generated/haven/ruffle/`), with
`ruffle.json` listing its version and files. See `plugins/src/main/kotlin/extension/Ruffle.kt` and
`features/widgets/impl/.../webxdc/WebxdcFlash.kt`.
