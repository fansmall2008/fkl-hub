# fkl-hub

**English** · [简体中文](README.zh-CN.md)

Frontend-Killer desktop hub — one desktop application (native window + embedded Chromium big-screen UI) that combines:

- **FK Guard** — starts, stops and supervises a local Frontend-Killer (FK) server
- **Device agent** — connects to an FK instance through [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk), probes RetroArch and its cores, caches game files / BIOS and launches games
- **Big-screen mode v2** — full-screen themed game browser and launcher (migrated from FK's old big-screen mode), with an environment settings dialog and per-system / platform / game core & BIOS resolution

Formerly `fkl-agent`; the repository was renamed to `fkl-hub` when the guardian (FK-Guard) was merged in.

## Repository layout

| Path | Description |
| --- | --- |
| `pom.xml` | Parent Maven POM (Java 17; modules `hub-ui`, `hub-agent`, `hub-app`) |
| `hub-ui/` | Big-screen mode v2 web assets (HTML/CSS/JS/theme packages) served by the hub-agent loopback server |
| `hub-agent/` | Agent core library: FK connection via `fkl-sdk`, RetroArch detection, core scanning, caches, launch resolution, loopback UI server |
| `hub-app/` | Desktop shell: FK-Guard process manager, environment settings, big-screen window (Swing + FlatLaf + JCEF) |
| `bin/fkl-hub.bat` / `bin/fkl-hub.sh` | Launchers for the Tomcat-style universal package (same folder works on Windows and Linux) |
| `build-hub.bat` / `build-hub.sh` | Build the Tomcat-style universal package (`bin/` + `app/` + `fk/` + optional `runtime/` + zip / tar.gz) |
| `release-hub.bat` / `release-hub.sh` | Publish a GitHub Release (`fansmall2008/fkl-hub`) and upload the built package via the `gh` CLI |
| [`docs/agent-api-v1.md`](docs/agent-api-v1.md) | Agent API v1 contract copy (single source of truth lives with FK and [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk)) |

## Status

- [x] M0 — repository skeleton, contract v1 copy (with control channel increment) and multi-module layout
- [x] M1 — agent core: config store, FK pairing & heartbeat, RetroArch probing, core scanning, game/BIOS caching and launching; desktop shell wired to the agent with the three-group environment settings (FK link / RetroArch / game mode)
- [x] M2 — FK control channel: SSE command stream, launch by command, result reporting; FK side adds the Game Mode "Run on device" dialog (device picker, command status polling), the Game Service command list / control-channel status, heartbeat playable systems / running game and admin command endpoints
- [x] M3 — big-screen mode v2: JCEF (jcefmaven) borderless full-screen shell with F11 fullscreen/window toggle, loopback UI server (127.0.0.1 random port + startup token), declarative theme packages (`default` + sample `arcade`, `extends` support, no theme JS), Steam / local game browsing, in-browser settings (theme, playable systems, local games, export/import JSON), per-system / platform / game core & BIOS inheritance, environment settings theme & monitor dropdowns with live push to a running big-screen UI, and start-into-big-screen (`--bigscreen` / `bigscreen.autostart`); falls back to the system browser when JCEF is unavailable or `-Dhub.bigscreen.browser=browser` is set
- [x] Auto-update — GitHub Releases based check-and-install updates for fkl-hub itself (self-replace script + restart, keeps `fk/` data and config, and fills missing FK kernel jar / `data/rules` / `data/themes` from the package without overwriting existing files) and for the bundled FK kernel jar (`webGamelistOper-*.jar`, swap with backup and automatic rollback, installs into `<appBase>/fk` when no FK jar exists yet and merges `data/rules` / `data/themes` from `<ver>-jar.zip` only when missing); startup auto-check, main-window button, tray menu entry, startup switch in Settings, the “Complete local components” repair action and the `--check-updates` CLI
- [ ] M4 — cleanup, packaging and documentation

## Build

Requires JDK 17 and Maven. `fkl-sdk` `0.2.0` must be installed in the local Maven repository first (`mvn install` in the `fkl-sdk` checkout).

```
mvn test
mvn package
```

`build-hub.bat` (Windows) / `build-hub.sh` (Linux) additionally require `target\webGamelistOper-<version>.jar` in the FK working copy (the parent folder of this repository) and produce the Tomcat-style universal package under `<fk-root>/distribution/fkl-hub/`. The same folder runs on Windows (`bin\fkl-hub.bat`) and Linux (`bin/fkl-hub.sh`, via `sh bin/fkl-hub.sh` or `bash bin/fkl-hub.sh`): both scripts locate the package root from their own location, prefer a bundled runtime under `runtime/<os>-<arch>/`, then `JAVA_HOME`, then `java` on `PATH`, and require Java 17+ unless built with `--with-runtime` (jlink runtime for the build platform).

The JCEF native Chromium bundle is not stored in the repository: on the first big-screen launch jcefmaven downloads and extracts it into `<home>/cache/jcef` (for the current OS/arch).


```
distribution/fkl-hub/fkl-hub-0.1.0-universal/           ready-to-run folder (bin + app + fk)
distribution/fkl-hub/fkl-hub-0.1.0-universal.zip        (Windows build, runs on both platforms)
distribution/fkl-hub/fkl-hub-0.1.0-universal.tar.gz     (Linux build, runs on both platforms)
```

## Linux distributions

Running the universal package is the same three steps on every Linux distribution (the launcher is plain POSIX `sh` and the application is platform-neutral JARs, so nothing in the package depends on the distribution):

1. Extract the package: `tar -xzf fkl-hub-<version>-universal.tar.gz`
2. Install Java 17+ (skip this step if the package was built with `--with-runtime`)
3. Run `sh bin/fkl-hub.sh` — from a terminal inside the desktop session, or with the display variables below when starting over SSH.

Only the Java installation command differs:

| Distribution | Install Java 17+ | Notes |
| --- | --- | --- |
| Debian / Ubuntu / Mint | `sudo apt install -y openjdk-17-jre` | |
| RHEL / Rocky / Alma / CentOS Stream / Fedora | `sudo dnf install -y java-17-openjdk` | Do not install only `java-17-openjdk-headless` — it lacks the X11/Swing libraries and the GUI will not start |
| Arch / Manjaro | `sudo pacman -S jre17-openjdk` | |
| openSUSE | `sudo zypper install java-17-openjdk` | |
| Alpine (musl) | `apk add openjdk17-jre` | JARs only: the bundled `--with-runtime` jlink runtime is glibc and does not run on musl; JCEF big-screen mode is unsupported |

Things that do vary between distributions:

- **Desktop session** — fkl-hub is a Swing GUI and needs a graphical session (X11 or Xvfb). On a headless server, run only the FK kernel (`fk/webGamelistOper-<version>.jar`, web UI on port 8080) and use it from a browser.
- **Starting the GUI over SSH** — export the graphical session environment first: `DISPLAY=:0`, `XDG_RUNTIME_DIR=/run/user/<uid>`, `DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/<uid>/bus`, and `XAUTHORITY` (GNOME Wayland: `/run/user/<uid>/.mutter-Xwaylandauth.*`; X11 desktops such as XFCE/MATE usually just need `DISPLAY=:0` and `~/.Xauthority`).
- **CJK fonts** — minimal installs (bare Arch, server editions) may lack CJK fonts, so Chinese text in the Swing UI renders as boxes; install `fonts-noto-cjk`, `wqy-zenhei` or equivalent.
- **Firewall** — to open the FK web UI from the LAN, allow port 8080: `ufw` on Ubuntu/Debian (`sudo ufw allow 8080/tcp`), `firewalld` on RHEL/Fedora/openSUSE (`sudo firewall-cmd --add-port=8080/tcp`).
- **Architecture and glibc** — the JARs are architecture-neutral, but Java must match the CPU (`x86_64` / `aarch64`); JDK 17 requires glibc ≥ 2.17 (CentOS 7, Ubuntu 18.04 and newer are fine). A `--with-runtime` package only bundles the runtime of the platform it was built on.

## Auto-update

fkl-hub checks GitHub Releases for updates of both itself and the FK kernel (`webGamelistOper-*.jar`) and installs them on demand: check → the user confirms in the update dialog → download → replace → restart. Nothing is installed silently.

Update sources (configurable in `guardian.properties`):

| Component | GitHub repository | Asset selected |
| --- | --- | --- |
| fkl-hub | `fansmall2008/fkl-hub` | `fkl-hub-<version>-windows-x64.zip` / `fkl-hub-<version>-linux-<arch>.tar.gz`; fallback `fkl-hub-<version>-universal.zip` (Windows) / `fkl-hub-<version>-universal.tar.gz` (Linux) |
| FK kernel | `fansmall2008/Frontend-Killer` | `<version>-jar.zip` (preferred) or `webGamelistOper-<version>.jar` |

- Entry points: background auto-check 3 s after start-up (toggle in Settings or `update.auto.check=false`, only notifies, never installs), the "Check updates" button in the main window and the "检查更新" tray menu item. The dialog lists current/latest versions, release notes, the state of the local FK components (kernel jar / `data/rules`) and installs the FK kernel and/or fkl-hub.
- FK kernel update: stops FK if it is running, backs up the old jar to `<home>/backups/fk/<name>.<timestamp>.bak`, swaps in the new jar (a changed file name is supported and `fkJar` in `guardian.properties` is updated accordingly; stale `fk.dir` / `fkJar` settings are repaired), merges `data/rules` / `data/themes` from `<ver>-jar.zip` only when missing and creates the data directory skeleton, restarts FK when it was running and rolls back to the old jar (then restarts it) if the new version fails its health check. When no FK jar is present yet the kernel is installed into the configured/valid `fk.dir` or `<appBase>/fk` (created on demand).
- fkl-hub self-update (jpackage packaged app only, not development or script/universal-package runs): downloads and validates the platform package under `<home>/update/staging-<timestamp>`, stops FK, writes an apply script (`<home>/update/apply-update-<timestamp>.ps1` on Windows / `.sh` on Linux, log in `<home>/update/update.log`), launches it detached and exits. The script waits for the old process, replaces the app files while keeping `fk/` data, configuration, cache and logs, then merges missing local components from the package's `fk/` only when absent (kernel jar when none exists; `data/rules`, `data/themes` files that do not exist yet; data directory skeleton — existing files are never overwritten and `data/database` is never touched), and relaunches fkl-hub with the original arguments; a `<home>/update/restart-fk.flag` marker makes the new process restart FK automatically. In script/universal-package runs the dialog asks you to download and replace the program files manually (the package layout is still recognised for staging/repair validation).
- Complete local components: when the local `fk/` is missing the kernel jar and/or `data/rules`, the dialog offers a "补齐本地组件" button (packaged app only) that downloads the current fkl-hub package, merges only the missing parts into the FK directory without overwriting anything, repairs stale `fk.dir` / `fkJar` settings and refreshes the main window — useful when fkl-hub is already up to date but the FK kernel or rules were removed.
- CLI check without UI: `fkl-hub --check-updates` (or `java -jar hub-app-<version>.jar --check-updates [--home=DIR] [--fk-dir=DIR]`) prints one line per component and exits without starting the hub-agent or taking the single-instance lock.

Configuration keys in `<home>/guardian.properties`:

| Key | Default | Description |
| --- | --- | --- |
| `update.auto.check` | `true` | Check for updates in the background on start-up |
| `update.api.base` | `https://api.github.com` | GitHub API base URL |
| `update.hub.repo` | `fansmall2008/fkl-hub` | Repository that publishes fkl-hub releases |
| `update.fk.repo` | `fansmall2008/Frontend-Killer` | Repository that publishes FK kernel releases |
| `update.github.token` | (empty) | Optional GitHub API token (no scopes needed); raises the API rate limit from 60 to 5000 requests/hour |

Unauthenticated GitHub API access is rate limited (HTTP 403) on some networks; the dialog then reports the error and the check can be retried later. Entering a token on the "Check updates" tab (stored as `update.github.token` in `guardian.properties`) raises the limit to 5000 requests/hour.

## Releasing fkl-hub

Auto-update relies on GitHub Releases on `fansmall2008/fkl-hub` whose asset names follow the `build-hub.bat` / `build-hub.sh` output naming. To publish a new version:

1. Bump the version in all 8 locations — the release script verifies they match: `pom.xml`, `hub-ui/pom.xml`, `hub-agent/pom.xml`, `hub-app/pom.xml`, `GuardianApp.java`, `HubInfo.java`, `build-hub.bat`, `build-hub.sh`.
2. Commit and push to `origin` first (the release tags the remote default branch).
3. Run the release script (requires the `gh` CLI, logged in with `gh auth login`):
   - Windows: `release-hub.bat 0.2.0` — builds with `build-hub.bat`, creates release `v0.2.0` and uploads `fkl-hub-0.2.0-universal.zip` from `<fk-root>/distribution/fkl-hub/`.
   - Linux: `./release-hub.sh 0.2.0` — builds with `build-hub.sh`, creates release `v0.2.0` and uploads `fkl-hub-0.2.0-universal.tar.gz`.

If release `v<version>` already exists (for example created from the other platform), the script uploads the package to that release instead; an existing asset with the same name is never overwritten. Options: `--skip-build` (reuse the existing package), `--notes-file FILE` (custom release notes, default is GitHub generated notes), `--prerelease`, `--draft`.

## Related

- [fkl-sdk](https://github.com/fansmall2008/fkl-sdk) — Agent SDK client library and protocol contract
- [Frontend-Killer](https://github.com/fansmall2008/Frontend-Killer) — FK main application (implements the server side of the Agent API)

## License

[MIT](LICENSE)
