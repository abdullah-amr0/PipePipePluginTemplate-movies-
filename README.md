# MoviesHub — PipePipe plugin

MoviesHub is one PipePipe service that aggregates several movie and series
sources behind a single search screen:

| Source id | Content | Backend |
| --------- | ------- | ------- |
| `movieshub` | Movies (TMDB + archive.org / Jellyfin) | Cloudflare Worker in [`worker/`](worker/) |
| `netflix` | Netflix catalogue | NetMirror |
| `primevideo` | Prime Video catalogue | NetMirror |
| `hotstar` | Hotstar / Disney+ catalogue | NetMirror |
| `cimaclub` | Arabic movies and series (subbed and dubbed) | CimaClub |
| `wecima` | Arabic movies and series (subbed and dubbed) | Wecima |
| `myseed` | Arabic movies and series (subbed and dubbed) | MySeed (ArabSeed) |
| `movizland` | Arabic movies and series | MovizLand |
| `fushaar` | Arabic movies and series | Fushaar |
| `cima4u` | Arabic movies and series | Cima4U |
| `topcinema` | Arabic movies and series | TopCinema |
| `tuktuk` | Arabic movies and series | TukTukCinema |
| `akwam` | Arabic movies, series and anime | Akwam |
| `aflaam` | Arabic movies and series | Aflaam (direct 1080p/720p/480p/360p MP4 links) |
| `5tv` | Arabic movies and series (subbed and dubbed) | 5TV |
| `pressplay` | Foreign movies and series (720p/1080p with subtitles) | PressPlayZ / VidNext |
| `cimawebas` | Arabic movies and series (subbed and dubbed) | CimaWebas / سيما وبس |
| `arabsed` | Arabic movies, series and programs | ArabSeed / عرب سيد |
| `egybest` | Arabic movies and series (subbed and dubbed) | EgyBest / ايجي بست |

Movies open as normal videos. Series are exposed as playlists whose items are
the episodes of every season. Searches from all enabled sources are merged:
one result is shown per title (matching normalized Arabic/English titles and
year), collecting every provider and every dubbed/subtitled edition of that
title in a single entry.

Inside a merged result:

- the **quality menu** lists every quality of every contributing source,
  labelled with the source name (and edition when relevant);
- the **audio/dubbing menu** lists one entry per source, edition and language
  (`Provider · edition · language`), so switching the audio track switches
  both the source and the language;
- **subtitles** from every source are merged and deduplicated.

For series, episodes are merged across sources by season and episode number,
so each episode item carries every provider that has it. HLS masters are
inspected in the plugin: every video variant becomes its own quality and, when
the master lists separate audio renditions (`EXT-X-MEDIA:TYPE=AUDIO`), every
audio language is exposed as a selectable audio track plus any subtitle tracks.
NetMirror sources additionally expose every available audio language from the
API.

Each source has its own on/off switch in the plugin settings; the base URLs of
the Worker, the WordPress sources, CimaClub, PressPlayZ, CimaWebas, ArabSeed and
EgyBest can also be changed there.

### Performance

- Searches run all enabled providers in parallel and wait up to 45 seconds so
  slower Arabic sites are not dropped; successful provider searches are cached
  for 5 minutes and reused on the next search.
- Successful searches are cached for 5 minutes, series episode lists for 20
  minutes and resolved playable streams for 5 minutes, so repeating a search or
  reopening an item is instant.
- The WordPress providers request only the featured media embed
  (`_embed=wp:featuredmedia`) and run the dubbed search at the same time as the
  normal one. Their title and episode lookups no longer block each other.
- Embed resolution and HLS master parsing run several requests at once, and
  CimaClub builds series results from the search card without downloading each
  episode page during search.

The WordPress sources (MovizLand, Fushaar, Cima4U, TopCinema, TukTuk, Akwam,
Wecima, MySeed, CimaClub, CimaWebas, ArabSeed and EgyBest) use each site's search and watch
servers. EgyBest's `watch/?url=<base64>` server buttons are decoded before
resolution, and MP4Upload is supported alongside the other hosts. Their embeds are resolved in the plugin: the
1vid/MP4Plus/AnaFast/Vidoba/VidSpeed/VideoTube/OkStream/StreamRuby/EarnVids
family (direct MP4s, packed players and HLS masters), StreamHG/minochinos/
StreamWish (`hls2`/`hls3`/`hls4` masters), the TopCinema `play.php` iframe
wrapper, Uqload, Doodstream aliases, UpDown, Mixdrop, Voe, Streamtape, Vidmoly,
the `mycima-my.com` wrapper player, and plain HLS masters with every variant,
audio track and subtitle listed separately. PressPlayZ talks to the VidNext
API directly (stream sources and VTT subtitles per title/season/episode).

Wecima automatically tries its mirrors (`mycima.fly`, `mycima.cx`,
`mycima.live`, `mycima.team`) if the configured domain stops responding.
Aflaam reads its direct MP4 quality links, and 5TV resolves its
`data-server-url` embeds (StreamHG/minochinos, morencius) while following its
rotating entry domain.

## Installing

Add this index URL as a plugin repository in PipePipe:

```
https://raw.githubusercontent.com/abdullah-amr0/PipePipePluginTemplate-movies-/main/repo/index.json
```

The plugin targets plugin API 1.1, so it works with every PipePipe release that
supports plugins (including the current stable 5.6.x).

> **Upgrading from 1.0.x:** the original signing key was lost and a new one was
> generated, so the host refuses to upgrade across the key change. Uninstall
> the old MoviesHub plugin first, then install 1.1.1.

## How it is put together

PipePipe allows one `StreamingService` per plugin, so the sources are internal
providers behind [`MoviesService`](src/main/java/com/abdullah/movies/MoviesService.java):

- [`provider/`](src/main/java/com/abdullah/movies/provider/) contains one
  `Provider` per source (search, details, series episodes). Providers return
  small `MediaItem` / `MediaDetails` models; they never know about PipePipe.
- [`MoviesSearchExtractor`](src/main/java/com/abdullah/movies/MoviesSearchExtractor.java)
  runs all enabled providers in parallel and merges their results.
- Search results carry synthetic `https://movieshub.local/...` identities
  (see [`SourceUrls`](src/main/java/com/abdullah/movies/SourceUrls.java)); the
  stream and playlist extractors decode them and call the right provider.
- [`resolver/`](src/main/java/com/abdullah/movies/resolver/) turns supported
  embed hosts into direct MP4 or HLS links with the headers each host requires,
  and [`provider/HlsExposure.java`](src/main/java/com/abdullah/movies/provider/HlsExposure.java)
  expands HLS masters into individual video variants, audio languages and
  subtitles.

Streaming never goes through the Worker except for the original MoviesHub
source. NetMirror and CimaClub requests come from the device, so the player's
IP and per-stream headers are preserved.

## Adding another source

1. Implement `Provider` and return provider-neutral models.
2. Register it in `Providers.create()` and add a `boolean` switch for it in
   `plugin.json` (for example `source_newsite`) so users can turn it off.
3. If it uses an embed host that is not Doodstream/Mixdrop, teach
   `Resolvers` about it and add the host to `Resolvers.supported()`.

Providers that keep a real, fetchable URL (like the legacy Worker) can set
`MediaItem.directUrl`; the extractor will then use its old path.

## Known limitations

- **Faselhd** and other Cloudflare-protected sites answer `403 Just a
  moment...` to plain HTTP requests. A native plugin cannot solve the
  JavaScript challenge. Supporting them needs a `cf_clearance` cookie plus a
  matching user agent from a real browser session; until such a cookie
  setting exists these sites are not enabled.
- `phisher98/cloudstream-extensions-phisher` only publishes compiled `.cs3`
  files (sources on `master`, binaries on `builds`), so a native port needs a
  decompiler. The other repos in the original request (CSX, Karma, 3arabi)
  can be added with the same `Provider` pattern.
- Extractor sites change often. Provider failures are reported as friendly
  Arabic messages and never hide results from the other sources.
- PipePipe's download dialog does not receive the audio/source track selected in
  the player. The plugin therefore keeps the merged audio list sorted so the
  dialog's default track matches the player's default source: that source's
  video-only qualities (for example Netflix/Hotstar) are listed together with
  every self-contained source's qualities, each labelled by provider. Tracks
  from other video-only providers are not offered in the dialog because
  PipePipe would pair them with the wrong default audio stream.

## Development

JDK 25 and the Android SDK (`build-tools;37.0.0`, `platforms;android-36`) are
required. `local.properties` must contain `sdk.dir` or `ANDROID_HOME` must be
set.

```
./gradlew assembleRepo     # build build/repo/myservice-<versionCode>.ppp
./gradlew :tools:index     # sign it and write build/repo/index.json
```

---

# PipePipe Plugin Template

Starting point for a third-party [PipePipe](https://github.com/InfinityLoop1308/PipePipe) service plugin. A plugin adds one `StreamingService` to the app. Plugins run inside PipePipe with the app's permissions, so users should only install code they trust.

## Requirements

- JDK 25 (Gradle downloads it automatically if missing)
- Android SDK with `build-tools;37.0.0` and `platforms;android-36`. Set `sdk.dir` in `local.properties` or `ANDROID_HOME`.

## Make it yours

1. Rename the package `com.example.myservice`, the classes, and `rootProject.name` in `settings.gradle`.
2. Edit `src/main/resources/plugin.json` (see below).
3. Implement `MyService`. Capabilities you don't support can return `null`; start with `getStreamLHFactory()` and `getStreamExtractor()`.

By default the plugin compiles against the extractor's `main` branch through JitPack (`extractorVersion` in `gradle.properties`). To build against a local checkout, put `extractorDir=../PipePipeExtractor` into `local.properties`.

## Libraries provided by the host

The plugin package contains only your own code. These libraries are `compileOnly` in `build.gradle` and are provided by PipePipe at runtime: the extractor, nanojson, jsoup, commons-lang3 and spotbugs-annotations. The versions in `gradle.properties` are the ones current hosts ship, but PipePipe does not guarantee them: stick to long-stable APIs. Any other library is not available at runtime, so implement what you need yourself.

## plugin.json

| Field | Rules |
| ----- | ----- |
| `pluginId` | Reverse domain, `[a-z0-9_.]`, at most 128 chars. Never change it after release. |
| `name` | Must equal the `StreamingService` name. |
| `versionCode` | Integer, increase with every release. |
| `versionName` | Shown to users. |
| `apiVersion` | `major.minor` of the plugin API you build against. This plugin uses `1.1` (string and boolean settings); a host loads plugins with the same major and a minor not above its own. |
| `author` | Required. Shown in the plugin list. |
| `entryClass` | Class implementing `PipePipePlugin`. |
| `issueUrl` | Optional, https. Where users report bugs of your plugin. When a failure comes from your code, PipePipe sends the user here instead of its own tracker; without it they are told to reach you by the author name. |
| `description` | Optional. |
| `icon` | Optional, path of a PNG/WebP in the package. Square, single color, transparent background, at most 512 px. The app tints it. |
| `settings` | Optional list of `string` or `boolean` settings. The app renders them; read the values with `context.getPreferences()` (`getString`, `getBoolean`). API 1.2 also adds `select`/`multiselect`, but they are not used here so the plugin keeps working on current stable PipePipe releases. |
| `login` | Optional cookie login: `{"url": "https://...", "cookie": "<cookie name>", "key": "<preference key>"}`. The settings page gets Login and Log out buttons. Login opens `url` in a web view and, once the cookie is set, stores the cookie header under `key` (default `login_cookies`); log out stores an empty string. Read it with `context.getPreferences()`, `addChangeListener` reports changes. `url` must be https. |
| `theme` | Optional primary colors, applied by the app as an overlay on its light, dark and black themes while your service is selected: `{"light": "#F57C00", "dark": "#A35300"}`. Colors are `#RRGGBB`. At least one of `light` and `dark` is needed, a missing one is taken from the other; the black theme uses `dark`. The status bar uses the primary color; the accent color is black in the light theme and white in the dark theme, and cannot be configured. |

The `serviceId` passed to `createService` must be handed to the `StreamingService` constructor unchanged. It is derived from `pluginId` by the host, so it is the same on every device and never changes for a given `pluginId`.

## Build, sign, publish

```
./gradlew :tools:genKey      # once, creates signing.key (keep it secret, never commit it)
./gradlew :tools:index       # builds build/repo/<name>-<versionCode>.ppp and build/repo/index.json
```

Use the same key for every release. PipePipe pins the public key on first install and rejects updates signed with another one.

Users discover plugins through [awesome-pipepipe-plugins](https://github.com/InfinityLoop1308/awesome-pipepipe-plugins):

1. Upload the `.ppp` to a stable HTTPS URL, for example a GitHub release asset.
2. Take the entry for your plugin from `build/repo/index.json` and set `package` to that absolute URL. Set `nsfw` to `true` if the content is NSFW; the generated value is always `false`.
3. Open a pull request to awesome-pipepipe-plugins that adds the entry and a row in its table, and links your source code.

`build/repo` is only build output. It may still contain packages of older versions, so check the index before copying an entry.

## CI

`.github/workflows/ci.yml` builds the plugin and generates an index with a throwaway key on every push and pull request.

The throwaway key only validates the build; nothing it signs is published. If you add a release workflow, sign with your permanent key (for example from a repository secret). PipePipe rejects updates signed with a different key than the one used at first install.

## License

GPL-3.0, same as PipePipe. See `LICENSE`.
