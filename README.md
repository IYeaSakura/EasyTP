# EasyTP

<div align="center">

[![PaperMC](https://img.shields.io/badge/PaperMC-1.20.1%20--%2026.4.1-004ee9?logo=minecraft&logoColor=white)](https://papermc.io/)
[![Purpur](https://img.shields.io/badge/Purpur-1.20.1%20--%2026.4.1-9b59b6)](https://purpurmc.org/)
[![Folia](https://img.shields.io/badge/Folia-1.20.1%20--%2026.3-ff9800)](https://papermc.io/software/folia)
[![Java](https://img.shields.io/badge/Java-17%2B-e76f00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Maven](https://img.shields.io/badge/Maven-3.9+-C71A36?logo=apache-maven)](https://maven.apache.org/)
[![Adventure](https://img.shields.io/badge/Adventure-MiniMessage-00bfa5?logo=bookstack)](https://docs.advntr.dev/minimessage/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

</div>

A lightweight teleport plugin for PaperMC and Purpur 1.20.1 – 1.21.11 and 26.1.2 – 26.4.1 (Folia through 26.3) providing random teleport, TPA requests, and multi-home management. All teleports use a configurable delayed countdown with movement and damage cancellation, particle effects, and MiniMessage-formatted chat output.

[Features](#features) | [Tech Stack](#tech-stack) | [Project Structure](#project-structure) | [Getting Started](#getting-started) | [Development](#development) | [Build & Deployment](#build--deployment) | [Configuration](#configuration) | [Commands & Permissions](#commands--permissions) | [Core Design](#core-design) | [Troubleshooting](#troubleshooting) | [Contributing](#contributing) | [License](#license)

---

## Features

### Random Teleport
- **Standard RTP**: Teleport to a random safe ground location within a configurable radius.
- **Spiral Sampling**: Coordinates come from a deterministic golden-angle spiral over weighted ring zones, so searching never degenerates into retry loops over oceans or lava lakes.
- **Async Validation**: Candidate chunks are inspected off the main thread through `ChunkSnapshot`s, then teleported synchronously.
- **Spatial Memory**: Cells already known to be safe or unsafe are skipped without loading a chunk, held in a bounded LRU cache and persisted to SQLite.
- **Preload Pool**: Validated locations are pooled ahead of time in hot/cold/candidate tiers, so `/rtp` usually resolves instantly.
- **Structure RTP (deprecated)**: `/rtp structure <structure>` is disabled by default behind `rtp.structure.enabled` and is slated for removal.
- **World Border Aware**: Out-of-border coordinates are rejected before any validation work.
- **Per-request performance line**: every `/rtp` writes a `[RTP-PERF]` console line with its search and total duration, process CPU time and load, heap usage, TPS and average tick time. On by default; disable with `rtp.performance-report.enabled: false`.
- **Unsafe Block Filter**: Configurable list of blocks considered unsafe for landing.
- **Liquid Avoidance**: Optionally disallow teleportation onto water, lava, kelp, and bubble columns.

### TPA Requests
- **/tpa <player>**: Request to teleport to another player.
- **/tphere <player>**: Request another player to teleport to you.
- **/tpaccept**: Accept a pending request with a single click or command.
- **/tpdeny**: Deny a pending request.
- **Clickable Messages**: Accept and deny buttons are embedded in chat with hover and click actions.
- **Request Timeout**: Pending requests expire automatically after the configured timeout.

### Homes
- **/sethome [name]**: Save the current location as a named home.
- **/home [name]**: Teleport to a saved home.
- **/delhome [name]**: Delete a saved home.
- **/homelist**: Open a paginated chest GUI listing every home.
- **Home GUI**: Left-click to teleport, shift + right-click to delete, right-click to edit; the edit menu can reset a home to your current position or rename it through chat. Icons are picked from the home's dimension (grass block, netherrack, end stone).
- **Multiple Homes**: Configurable maximum number of homes per player.
- **Persistent Storage**: Homes are stored in a built-in SQLite database (`plugins/EasyTP/data.db`). An existing `homes.yml` is imported on first start and renamed to `homes.yml.migrated`.

### Buying Home Slots
- **/buyhome [count]**: Buy extra home slots with the server currency; without an argument it shows the current limit, the next price and how many are left.
- **Emerald button in /homelist**: the same feature as a GUI button, left-click buys one.
- **Price ladder**: `home.slots.first-price` is the price of the first slot and `home.slots.formula` decides how it grows. The formula is a linear expression in `x`, the previous price:
  - `x` (default) never grows; `1.5x` multiplies by 1.5; `1.1x+50` multiplies and adds 50; `x+50` adds a flat 50; `250` is a constant.
  - Results round to whole units and never go below zero. A malformed formula is reported in the console and replaced by `x`.
- **Where the limit comes from**: `base + purchased`, capped by `home.slots.max`. Only the number of purchases is stored, so changing the base in the config applies to everyone immediately.
- **Nobody pays for nothing**: money is taken first, then the database decides how many slots are actually granted inside a transaction, and anything not granted is refunded.

### World Landmarks (/swarp)
- **/swarp**: open the landmark list, hottest first. Left-click teleports, right-click edits (your own), shift + right-click deletes — behind a confirmation screen.
- **Creating**: the list has a create button at the bottom; click it, type a name in chat, and the editor opens for the landmark you just paid for. No command needed.
- **Help**: a second button on the list (`/swarp help` opens it too) explains what every click does, so nobody has to memorise the command syntax.
- **/swarp create <name>**: create a landmark where you stand for `swarp.create-cost` (20000 by default). It **must be inside your own claim** — ownership, not trust or build permission, because a landmark invites the whole server in.
- **/swarp edit <name>**: icon (picked from your inventory, never consumed), three description lines, teleport fee, buying heat, delete.
- **Fees**: `/swarp price <name> <amount>` sets the per-teleport fee (0 = free). It is charged to the traveller and paid to the owner **on arrival**, so a cancelled countdown costs nothing.
- **Heat**:
  - Every successful visit by someone else gives the landmark +10 heat (`swarp.heat.per-teleport`).
  - Each player may contribute at most 100 points per day (`swarp.heat.daily-per-player`), to one landmark or spread over several.
  - Owners travelling to their own landmark contribute nothing (`swarp.heat.owner-contributes`).
  - Heat decays once a day by `swarp.heat.decay-percent` (5% by default) after `swarp.heat.decay-hour`; if the server is offline then, it happens on the next start.
  - Heat can also be bought: `swarp.heat.buy-price-per-100` (1000 per 100 heat by default), via `/swarp buyheat <name> <heat>`, in multiples of 100.
- **Why it works this way**: creating costs money (no spam), heat only comes from other players (no self-farming) and decays daily (the ranking turns over). The list is a record of where people actually go.

### Paid Broadcast: CTP (/ctp)
- **/ctp <message>**: pay `ctp.cost` (100 coins by default) to shout one line to the whole server. Everyone sees **`[click to teleport] YourName: message`** in chat.
- **One click and they are there**: clicking the button takes that player to **where you stood when you sent the broadcast** — not where you are now. The location is snapshotted at send time, so a broadcast that sits in chat for minutes cannot dump somebody at a spot you have long left.
- **Expiry**: the button stays clickable for `ctp.broadcast-ttl-seconds` (300 seconds by default). After that the button remains in chat history but clicking it reports that the broadcast expired, and the snapshot is dropped.
- **Money**: charged once at send time; clicking is free. Sending is rate-limited by `commands.ctp.cooldown` (60s by default). With no economy available and a price above zero, the command refuses rather than giving the service away.
- **Claims**: `griefprevention.ctp.block-target-in-claim` is **on** by default — unlike `/tpa` and `/tphere` — because a broadcast reaches strangers and must not become a back door into somebody's claim.
- **The body is plain text**: MiniMessage tags typed by a player are shown literally, so faking colours, a fake prefix, or even a fake click event does not work.
- **Permission**: `easytp.command.ctp` (default everyone). Revoking it blocks both sending and clicking.

### Migrating From EssentialsX
- **/easytp migrate-essentials [dry-run]**: Import the homes of an EssentialsX installation into EasyTP (permission `easytp.admin.migrate`, default `op`). Works from the console too.
- **Administrators Only**: The whole `/easytp` command is gated by `easytp.admin.access` (default `op`). A player without it neither sees the command nor gets to run it — the data import included.
- **Where the Data Lives**: EssentialsX keeps one YAML file per player in `plugins/Essentials/userdata`. That folder is found automatically; `migration.essentials.folder` overrides it and may point at the `userdata` folder itself or at an absolute path.
- **Both Layouts**: Files from EssentialsX 2.20 and newer are named after the player's UUID and store the world as its UUID, older files are named after the player and store the world by name. Both are read, and a world that is stored by name but was renamed since is still resolved through the world UUID.
- **Read-Only**: Nothing is written back to EssentialsX and no file is moved or deleted, so the import can be repeated and the two data sets can be compared.
- **Conflicts**: A home that already exists in EasyTP is kept, unless `migration.essentials.overwrite` is turned on.
- **Dry Run**: `dry-run` reports what would happen and writes nothing.
- **Renamed Homes**: EssentialsX allows names EasyTP does not, such as the folder home `base/room`. Such a home is imported as `base_room` and the rename is reported.
- **Skipped Homes**: A home in a world that is not loaded cannot be teleported to and is skipped, and so is the home of a player the server does not know.
- **Every Player**: The import walks every player file the EssentialsX folder holds, not only the players who are online. The report states how many of them were synced (`14/16 players synced`), and a player whose file cannot be matched to a UUID is listed by name — those homes stay in EssentialsX only.
- **Over the Limit**: Homes above `home.max-homes` are imported anyway — a home the player already had is not taken away — but the player cannot add another one until they delete one.

### Main Cities & Spawn
- **/sethub [name]**: Save the current location as a server-wide main city (permission `easytp.command.sethub`, default `op`).
- **/hub [name]**: Teleport to a main city. Everybody may travel to one; only operators may create or remove them.
- **/hubs**: List every main city with its world and coordinates, so players can see the names they may travel to.
- **/delhub [name]**: Delete a main city (permission `easytp.command.delhub`, default `op`). Works from the console too.
- **Named Cities**: A server may keep several main cities — the hub itself, the arena entrance, the market — and switch between them by name.
- **/spawn**: Teleport to the spawn point of the player's current world, like vanilla `/spawn`. Pin it to one world with `commands.spawn.world`.
- **Not a Home**: Main cities are shared by everybody and live in their own table, so a player can neither overwrite the server's spawn point with `/sethome` nor delete the main city by removing a home.
- **Persistent Storage**: Main cities are stored in the same SQLite database as the homes (`easytp_hubs` table) and are loaded into memory at startup.

### Return Trip
- **/back**: Return to where you stood before the last teleport — random teleport, home or TPA.
- **Death Point**: If you died since then, `/back` takes you to the spot you died at instead.
- **Clickable Return**: After respawning, a clickable line offers a way back to your death spot. It runs `/back` under the hood, so it obeys the same rules. Enabled by default — turn it off with `death.clickable-return.enabled: false`.
- **Toggling**: Using `/back` records where you were standing, so a second `/back` brings you straight back — the two positions swap, the way `/back` behaves on most servers.
- **In Memory Only**: The return points live in memory and are cleared when the server stops. A death point is forgotten as soon as you teleport again.
- **Cross-Dimension**: Allowed by default, because a return trip may well end in another world. Restrict it with `dimensions.back`.

### Delayed Teleport
- **Countdown Timer**: Configurable delay before teleportation completes.
- **Title Countdown**: Optional on-screen title showing remaining seconds.
- **Movement Cancellation**: Moving cancels the pending teleport.
- **Damage Cancellation**: Taking damage cancels the pending teleport.
- **Particle Effects**: Portal and enchant particles during countdown; end rod and villager particles on arrival.

### Cooldowns & Permissions
- **Per-Command Cooldowns**: Every command has its own `commands.<command>.cooldown`, counted **separately for each player** and never shared between players. `0` disables the cooldown.
- **Per-Command Delays**: Countdown length is configured per command under `commands.<command>.delay`.
- **Command Classes**: Commands are grouped into six classes, each with its own on/off switch:

  | Class | Switch | Commands |
  |-------|--------|----------|
  | RTP | `commands.rtp.enable` | `/rtp` |
  | Player teleports | `commands.player-teleport.enable` | `/tpa`, `/tphere`, `/tpaccept`, `/tpdeny` |
  | Homes | `commands.home.enable` | `/home`, `/sethome`, `/homelist`, `/delhome` |
  | Return trip | `commands.back.enable` | `/back` |
  | Main cities | `commands.hub.enable` | `/hub`, `/sethub`, `/hubs`, `/delhub` |
  | Spawn | `commands.spawn.enable` | `/spawn` |

  Disabling a class **unregisters** its commands, so players cannot see or run them. Changing a
  switch requires a server restart.
- **Admin Bypass**: `easytp.admin.bypass-cooldown` allows operators to skip cooldowns.

### Dimension Control

Two independent settings decide where teleports may happen — one is about **where a command may be
used**, the other about **where it may send the player**:

- **Per-Command Whitelist**: `dimensions.<command>` limits a command to a set of dimensions. Each
  command has its own list (`rtp`, `home`, `sethome`, `delhome`, `tpa`, `tphere`, `tpaccept`,
  `tpdeny`, `hub`, `sethub`, `delhub`, `spawn`). A missing or empty list means **no restriction**,
  which is the default.
- **Cross-Dimension Toggle**: with `teleport.allow-cross-dimension: false`, any teleport that would
  move a player into another dimension is refused and both dimensions are named in the message. This
  covers `/home`, `/tpa`, `/tphere`, accepting a request, and teleporting from the `/homelist` GUI.
  `/rtp` is unaffected — it only ever searches the player's current world.
- **Dimension-Aware Home Icons**: `/homelist` renders each home as a grass block (Overworld),
  netherrack (Nether) or end stone (The End), and the item lore names the dimension.

#### How `/homelist` is gated

`/homelist` is a **view**, so it is deliberately not dimension-gated: it opens in every dimension.
Only switching off the whole home command class (`commands.home.enable: false`) disables it. What it
can *do* is gated per action, each following its equivalent command:

| Action in the GUI | Governed by |
|-------------------|-------------|
| Left-click a home (teleport) | `dimensions.home` + `teleport.allow-cross-dimension` |
| Edit menu → reset coordinates | `dimensions.sethome` — the home would move to your current dimension |
| Shift + right-click (delete) | `dimensions.delhome` |
| Edit menu → rename | not dimension-gated — renaming never moves a home |

So with `sethome` excluding `THE_END`, a home cannot be relocated while you stand in the End; and
with `teleport.allow-cross-dimension: false` you cannot reach a home in another dimension from the
GUI, even though you can still browse the list.

### Claim Integration (GriefPrevention)

Servers running GriefPrevention can make teleports respect land claims. Four rules, each with its
own switch. Without GriefPrevention the whole section is inert and behaviour is unchanged.

| Rule | Config key | Default | Effect |
|---|---|---|---|
| Homes | `griefprevention.home.block-untrusted` | **on** | `/sethome` is refused in a claim you have no rights in; a home that later loses your trust is refused at `/home` too, naming the owner |
| `/tpa` | `griefprevention.tpa.block-target-in-claim` | off | Refuse when the target stands in a claim you have no rights in |
| `/tphere` | `griefprevention.tphere.block-target-in-claim` | off | Same — stops pulling a player out of their own claim |
| `/rtp` | `griefprevention.rtp.skip-claims` | **on** | Never land inside a claim (administrative claims included) |

The test is **"may you build here"**: your own claim, a claim you are trusted in and a claim that
granted you build permission all pass. The home GUI's *reset coordinates* follows the same rule as
`/sethome`, and `/tpaccept` re-checks, because trust can be revoked between sending and accepting.

**Why `/rtp` costs almost nothing.** Candidates are rejected **before the chunk is loaded**, so a
doomed location never triggers terrain generation. The answer comes from the plugin's own coarse
grid (32-block cells): one binary search, no allocation, no touch of GriefPrevention's structures —
which is what makes it safe to call from the async validation thread for every candidate. The index
is rebuilt every 30 seconds (`griefprevention.rtp.refresh-seconds`), and there is **one exact
lookup immediately before the teleport**, so land claimed a moment ago is still respected.

**Clearance.** `griefprevention.rtp.padding` (default 32 blocks). Because of the cell granularity the
effective clearance can reach `padding + 32`; erring wide is preferable to dropping a player into
someone's build.

**When something breaks.** If GriefPrevention's API ever changes, the plugin logs one warning and
then **allows** everything: the claim restrictions stop applying, but teleports keep working. That
is a better failure mode than locking every player out of `/home`.

**Permission.** `easytp.admin.bypass-claims` (default `op`) skips all of the above.

### Localization
- **Language Files**: Player-facing text lives in `lang/messages_en.yml` and `lang/messages_zh.yml`, selected by the `language` setting.
- **Console Logs**: Console text lives in `lang/console_en.yml` and `lang/console_zh.yml` and follows the same setting. These two files are read from the JAR only — they are not copied to `plugins/EasyTP/`, because a stale copy on disk would hide keys added by an update.
- **Fallback**: three layers, later wins — bundled English → bundled file of the same locale → the file in `plugins/EasyTP/`. The middle layer exists for upgrades: a locale file is copied to the data folder once and never overwritten, so a long-running server keeps a copy that lacks every key added since. Falling straight from that stale copy to English is what produced a Chinese menu with an English button; now the missing keys come from the bundled file of the **same language**, and only genuinely untranslated keys read as English. The console prints one line when this happens (`lang/messages_zh.yml is missing N keys…`); add those keys to the file by hand if you want to customise them.
- **Prices use `<price>` only**: the economy bridge's `format()` already returns the amount with its currency marker, so a template must not append `<currency>` as well — doing both rendered `100.00 $ coins`.
- **Structured lines stay English**: `[RTP-PERF]` and the `key=value` lines of the periodic `[DEBUG][rtp]` summary are a record format, quoted field by field in bug reports. They are deliberately not translated.
- **Comments are Chinese**: the bundled `config.yml` and `plugin.yml` are annotated in Chinese. This README remains the English reference for every key.

### Administration
- **Hot Reload**: `/easytp reload` re-applies `config.yml` and the language files without restarting the server (permission `easytp.admin.reload`, default `op`).

---

## Tech Stack

### Core Technologies

| Category | Technology | Version |
|----------|------------|---------|
| Platform | PaperMC / Purpur | 1.20.1 – 1.21.11 and 26.1.2 – 26.4.1 |
| Platform | Folia | 1.20.1 – 1.21.11 and 26.1.2 – 26.3 |
| Language | Java | 17+ (runs on the Java 21/25 servers of newer releases) |
| Build Tool | Maven | 3.9+ |
| Core API | `io.papermc.paper:paper-api` | 1.20.1-R0.1-SNAPSHOT (pinned, oldest supported) |
| Text Formatting | Adventure / MiniMessage | Provided by Paper |

### Supported Platforms

| Server | Status | Notes |
|--------|--------|-------|
| **PaperMC 1.20.1 – 1.21.11** | Supported | Compiled against the 1.20.1 API and shipped as Java 17 bytecode, so the same JAR loads on every release in this range (and on the Java 21 runtime required by 1.21.x). |
| **PaperMC 26.1.2 – 26.4.1** | Supported | The new `year.drop` versioning line. `api-version: '1.20'` is accepted by these servers, and every API the plugin uses still exists on 26.4.1. 26.4.1 is the newest Paper build but still beta; 26.3 is the current stable line. |
| **PurpurMC 1.20.1 – 1.21.11 and 26.1.2 – 26.4.1** | Supported | Purpur is a drop-in Paper replacement. EasyTP imports nothing from `org.purpurmc` and uses no NMS, so it behaves identically. |
| **Folia** | Supported | Declares `folia-supported: true` and uses only the region-aware schedulers that Paper and Folia share. Verified on Folia 26.3 (build 30). See [Folia Support](#folia-support). |

Paper 26.4.1 build 90 is the newest Paper build as of 2026-12-25 but is still beta; 26.3 is the
current stable line. Folia has no 26.4.1 build yet, so Folia verification remains at 26.3.

### Cross-version support

One JAR serves the whole range, and the build is deliberately pinned to the **oldest** API
(`1.20.1`), for two reasons:

- `api-version: '1.20'` in `plugin.yml` is what 1.20.1 reports. Declaring `26.x` would make every
  1.20.1 – 1.21.11 server reject the plugin with `Unsupported API version`, and declaring a value
  below 1.20.1 is unnecessary.
- Compiling against 1.20.1 makes it impossible to accidentally call API that only exists on a
  newer release. Anything renamed between releases is resolved at runtime by
  [`ServerCompat`](src/main/java/net/sakurain/mc/easytp/util/ServerCompat.java) instead of being
  referenced as a constant: `Material.GRASS` → `Material.SHORT_GRASS` (1.20.3) and the
  `ENCHANTMENT_TABLE` / `SMOKE_NORMAL` / `FIREWORKS_SPARK` / `VILLAGER_HAPPY` particle renames
  (1.20.5). Referencing either name directly would either fail to compile or throw
  `NoSuchFieldError` on half the supported range.

The sources are additionally verified to compile against `1.21.11`, `26.1.2`, `26.3` and `26.4.1` APIs (see
[Development](#development)), and the resulting JAR is tested on real servers:

| Server | Build tested | What was verified |
|--------|--------------|-------------------|
| Paper 1.20.1 | 196 | Plugin enables, `/easytp reload`, SQLite `data.db` created, inventory / title / item meta / PDC / MiniMessage / particle calls all succeed |
| Paper 1.21.11 | 132 | Same checks, plus the same JAR loads through Paper's plugin remapper |
| Paper 26.2 | 135 | Same checks against the Adventure 5 runtime |
| Paper 26.3 | 273 | Same checks against the Adventure 5 runtime, plus the performance-report sampler |
| Paper 26.4.1 | 90 (beta) | Smoke test: the 1.20.1-baseline JAR loads and enables on the 26.4.1 beta runtime; full API probes were not repeated |
| Purpur 26.3 | 2662 | Same checks as Paper 26.3 (Purpur is a Paper drop-in) |
| Folia 26.3 | 30 | Loads with `folia-supported: true`, enables, reloads and passes the API probes; TPS/MSPT report `n/a` there because Paper's tick-time API is unavailable on Folia |

---

## Project Structure

```
EasyTP/
├── pom.xml                                # Maven build configuration
├── LICENSE                                # MIT license
├── README.md                              # English documentation
├── README_zh.md                           # Chinese documentation
├── AGENTS.md                              # Agent-focused development guide
└── src/
    ├── main/
    │   ├── java/net/sakurain/mc/easytp/
    │   │   ├── EasyTPPlugin.java          # Plugin entry point
    │   │   ├── command/                   # One executor per command, plus tab completers
    │   │   ├── gui/                       # Home and landmark list/edit/help/confirm screens, icons, click routing
    │   │   ├── listener/
    │   │   │   └── PlayerListener.java    # Movement, damage, and quit handling
    │   │   ├── manager/
    │   │   │   ├── TeleportManager.java   # Cooldowns, delayed teleports, TPA, homes, effects
    │   │   │   ├── HubManager.java         # Server-wide main cities: cache, CRUD, teleport
    │   │   │   ├── SpawnManager.java       # The world spawn point
    │   │   │   ├── CtpManager.java         # /ctp paid broadcast: snapshots, billing, buttons
    │   │   │   └── BackHistory.java        # Return points for /back
    │   │   ├── rtp/                       # Random teleport engine
    │   │   │   ├── RtpEngine.java         # Pool scheduling, async validation, safety checks
    │   │   │   ├── RtpStorage.java        # Write-behind persistence for RTP state
    │   │   │   ├── SearchParams.java      # Config-resolved search parameters
    │   │   │   ├── memory/                # Spatial memory cache and cell states
    │   │   │   ├── pool/                  # Hot / cold / candidate preload pool
    │   │   │   ├── scheduler/             # Threading abstraction (Bukkit implementation)
    │   │   │   └── spiral/                # Spiral coordinate generator and ring zones
    │   │   ├── storage/                   # SQLite connection, home/hub repositories, records
    │   │   └── util/
    │   │       ├── MessageUtil.java       # MiniMessage loading and sending helpers
    │   │       ├── ConsoleLog.java        # Localized console templates
    │   │       └── NameValidator.java     # Shared rules for home and main city names
    │   └── resources/
    │       ├── plugin.yml                 # Plugin metadata and permissions
    │       ├── config.yml                 # Default configuration
    │       └── lang/                      # messages_en/zh.yml, console_en/zh.yml
    └── test/java/net/sakurain/mc/easytp/storage/  # JUnit 5: DatabaseManager, HomeRepository, HubRepository
```

---

## Getting Started

### Prerequisites

- **Server**: PaperMC or Purpur 1.20.1 – 1.21.11 or 26.1.2 – 26.4.1; Folia 1.20.1 – 1.21.11 or 26.1.2 – 26.3
- **Java**: OpenJDK 17 or newer (the server's own Java requirement applies: 17 for 1.20.1, 21 for
  1.21.x, 25 for 26.x)
- **Build Tool**: Maven 3.9+ (only if building from source)

### Installation

```bash
# 1. Build the plugin JAR
cd EasyTP
mvn clean package

# 2. Copy the artifact to the server plugins directory
cp target/EasyTP-1.20.1_26.4.1-1.jar /path/to/server/plugins/

# 3. Start or restart the Paper server
```

On first startup, the plugin generates:

- `plugins/EasyTP/config.yml`
- `plugins/EasyTP/data.db` (SQLite; homes and RTP spatial memory)
- `plugins/EasyTP/lang/messages_<locale>.yml` (console templates stay inside the JAR)

---

## Development

### Build Commands

| Command | Description |
|---------|-------------|
| `mvn clean package` | Build the plugin JAR (Java 17 bytecode, 1.20.1 API) |
| `mvn test` | Run the unit tests (JUnit 5; storage layer) |
| `mvn verify` | Build plus tests; the same command CI runs |
| `mvn -o clean package` | Build offline (skips remote metadata checks) |
| `mvn -Dpaper.api.version=1.21.11-R0.1-SNAPSHOT -DskipTests package` | Cross-check the sources against the 1.21.11 API |
| `mvn -Dpaper.api.version=26.3.build.278-stable -DskipTests package` | Cross-check the sources against the 26.3 API |
| `mvn -Dpaper.api.version=26.4.1.build.90-beta -DskipTests package` | Cross-check the sources against the 26.4.1 API |

> **Cross-version check.** The last two commands do not produce the shipped JAR; they prove that
> every symbol the sources reference still exists on the newer API lines. If a future release
> removes something the plugin uses, the matching command fails at compile time instead of the JAR
> throwing `NoSuchMethodError` on a player's server. They keep `-Dmaven.compiler.release=17`: only
> the API version changes, so the check still catches Java-language features the floor cannot use.
> Remember to run `mvn clean package` afterwards, because the last run leaves `target/classes`
> compiled against the newer API.

> **What the tests cover.** `mvn test` runs JUnit 5 against a real SQLite file in a temporary
> directory: schema creation, WAL, transaction commit and rollback, the home CRUD contract and the
> per-player home limit. `sqlite-jdbc` and JUnit are `test`-scoped and never enter the JAR. The RTP
> engine, the GUI and the thread-handoff paths still have no automated coverage — the plugin can only
> be verified end to end on a live server, so a green build is not a substitute for a smoke run
> against a real Paper server.

### Code Style

#### Naming Conventions

| Item | Convention | Example |
|------|------------|---------|
| Classes | PascalCase | `EasyTPPlugin.java`, `TeleportManager.java` |
| Methods | camelCase | `randomTeleport`, `sendRequest` |
| Variables | camelCase | `pendingRequests`, `cooldowns` |
| Constants | SCREAMING_SNAKE_CASE | `MINI_MESSAGE` |
| Packages | lowercase | `net.sakurain.mc.easytp.command` |

### Conventions

- Source identifiers are written in English.
- Player-facing text uses MiniMessage.
- Teleport operations that modify the player run on the main thread.
- Location searching for `/rtp` runs asynchronously, then teleports synchronously.

---

## Build & Deployment

### Production Build

```bash
cd EasyTP
mvn clean package
```

The build produces `target/EasyTP-1.20.1_26.4.1-1.jar`.

Release artifacts follow `<ProjectName>-<minSupportedPaper>_<maxSupportedPaper>-<build>.jar`,
for example `EasyTP-1.20.1_26.4.1-1.jar`; the build number increments for every release.

### Build Stages

| Stage | Description |
|-------|-------------|
| 1. Compile | Compile Java sources to Java 17 bytecode against the 1.20.1 API |
| 2. Test | JUnit 5 against a real SQLite file (storage layer); skipped by `-DskipTests` |
| 3. Package | Produce the plugin JAR |

Test dependencies (`junit-jupiter`, `sqlite-jdbc`) are `test`-scoped, so the JAR stays dependency-free.

### Deployment

1. Copy `target/EasyTP-1.20.1_26.4.1-1.jar` into the Paper server's `plugins/` directory.
2. Start or restart the server.
3. Edit `plugins/EasyTP/config.yml` to customize messages, RTP ranges, and cooldowns.

---

## Configuration

All configuration is located in `plugins/EasyTP/config.yml`.

### Default Sections

| Section | Description |
|---------|-------------|
| `language` | Locale for player messages and console logs: `en` or `zh` |
| `database` | SQLite file name |
| `commands` | Per-class switches and per-command cooldown / delay |
| `rtp` | Spiral sampling, spatial memory, preload pool, safety options |
| `home` | Maximum homes per player and the price ladder for buying more |
| `economy` | Economy backend (Vault or EasyEconomy's built-in) |
| `swarp` | World landmarks: create cost, per-player cap, heat and decay |
| `hub` | Default name of the main city |
| `tpa` | TPA switch and request timeout |
| `effects` | Particles and sounds |

### Configuration Reference

The authoritative defaults live in [`src/main/resources/config.yml`](src/main/resources/config.yml);
the generated `plugins/EasyTP/config.yml` mirrors it. Key settings:

| Key | Default | Description |
|-----|---------|-------------|
| `language` | `zh` | Locale for messages and console logs |
| `database.file` | `data.db` | SQLite file, relative to `plugins/EasyTP/` |
| `commands.<class>.enable` | `true` | Class switch: `rtp`, `player-teleport`, `home`, `back`, `hub`, `spawn`. Off = commands unregistered |
| `commands.<command>.cooldown` | `rtp` 15, `tpa`/`tphere` 15, others 0 | Cooldown in seconds, counted per player |
| `commands.<command>.delay` | `rtp`/`tpa`/`tphere` 5, `home`/`hub` 3, `back`/`spawn` 0 | Countdown in seconds |
| `rtp.enabled` | `true` | Master switch for `/rtp` |
| `rtp.performance-report.enabled` | `true` | Print one `[RTP-PERF]` line per `/rtp` with its duration and resource cost |
| `rtp.min-radius` / `max-radius` | `2000` / `5000` | Fallback band, used only when `ring-zones` is absent |
| `rtp.overworld-surface-only` | `true` | Require open sky above the landing spot in the Overworld |
| `rtp.max-scan-depth` | `16` | Blocks scanned downward from the surface |
| `rtp.spiral.grid-spacing` | `16` | Average spacing between spiral samples |
| `rtp.spiral.ring-zones` | near/mid/far | Weighted distance bands with relative weights |
| `rtp.spatial-memory.cell-size` | `32` | Spatial memory cell size in blocks |
| `rtp.spatial-memory.max-entries` | `50000` | In-memory cell cache cap (least-recently-used eviction) |
| `rtp.pool.base-size` | `12` | Preload pool size before the player-count term |
| `rtp.pool.size-multiplier` | `2.0` | Extra pooled locations per online player |
| `rtp.pool.max-validations-per-tick` | `2` | Candidate validations per tick |
| `rtp.pool.max-chunk-loads-per-tick` | `2` | Async chunk loads per tick |
| `rtp.pool.max-in-flight-loads` | `8` | Hard cap on simultaneous chunk loads (the real backpressure) |
| `rtp.pool.player-wait-timeout-seconds` | `15` | How long a queued player waits for the pool |
| `rtp.pool.max-queued-players` | `10` | Queue cap while the pool refills |
| `rtp.biome-blacklist` | oceans, rivers | Biomes skipped in the Overworld |
| `rtp.allow-liquid` | `false` | Allow landing on liquids |
| `rtp.unsafe-blocks` | lava, cactus, fire, … | Blocks that are never a safe floor |
| `rtp.structure.max-safe-distance` | `256` | Search radius around a target structure |
| `rtp.structure.enabled` | `false` | Deprecated structure RTP. Off by default |
| `home.max-homes` | `5` | Homes per player. **Global value** — per-permission limits (`easytp.max-homes.<n>`) are not implemented yet |
| `hub.default-name` | `main` | Main city used by `/hub`, `/sethub` and `/delhub` when no name is given |
| `migration.essentials.folder` | `""` | EssentialsX data folder to import from. Empty = look in `plugins/Essentials` and `plugins/EssentialsX` |
| `migration.essentials.overwrite` | `false` | Whether an existing home of the same name is replaced by the imported one |
| `death.clickable-return.enabled` | `true` | Offer a clickable way back to the death spot after respawning (runs `/back`) |
| `tpa.enabled` | `true` | Master switch for TPA requests |
| `tpa.timeout` | `30` | Seconds before a pending request expires |
| `griefprevention.enabled` | `true` | Master switch; inert when GriefPrevention is absent |
| `griefprevention.home.block-untrusted` | `true` | Refuse setting or using a home in a claim you have no rights in |
| `griefprevention.tpa.block-target-in-claim` | `false` | Refuse `/tpa` when the target is in an untrusted claim |
| `griefprevention.tphere.block-target-in-claim` | `false` | Refuse `/tphere` when the target is in an untrusted claim |
| `griefprevention.rtp.skip-claims` | `true` | `/rtp` skips every claim |
| `griefprevention.rtp.padding` | `32` | Minimum clearance from a claim boundary, in blocks |
| `griefprevention.rtp.refresh-seconds` | `30` | Claim index rebuild interval (minimum 5) |
| `teleport.show-title` | `true` | On-screen title countdown |
| `teleport.allow-cross-dimension` | `true` | Allow teleports that move a player to another dimension |
| `dimensions.<command>` | all dimensions | Dimensions a command may be used from |
| `commands.spawn.world` | `""` | World whose spawn point `/spawn` uses. Empty = the player's current world |
| `effects.enabled` | `true` | Teleport particles and sounds |
| `debug.enabled` | `false` | Verbose `[DEBUG]` console diagnostics |
| `debug.summary-interval-seconds` | `30` | How often the RTP pipeline summary is printed |

Messages are **not** stored in `config.yml`; they live in the language files described under
[Localization](#localization).

---

## Commands & Permissions

### Player Commands

| Command | Permission | Default | Description |
|---------|------------|---------|-------------|
| `/rtp` | `easytp.command.rtp` | `true` | Random teleport to a safe location |
| `/tpa <player>` | `easytp.command.tpa` | `true` | Request to teleport to a player |
| `/tphere <player>` | `easytp.command.tphere` | `true` | Request a player to teleport to you |
| `/tpaccept` | `easytp.command.tpaccept` | `true` | Accept a pending TPA request |
| `/tpdeny` | `easytp.command.tpdeny` | `true` | Deny a pending TPA request |
| `/sethome [name]` | `easytp.command.sethome` | `true` | Set a named home (defaults to `home`) |
| `/home [name]` | `easytp.command.home` | `true` | Teleport to a named home |
| `/delhome [name]` | `easytp.command.delhome` | `true` | Delete a named home |
| `/homelist` | `easytp.command.homelist` | `true` | Open the home management GUI |
| `/back` | `easytp.command.back` | `true` | Return to your previous location, or to where you died |
| `/hub [name]` | `easytp.command.hub` | `true` | Teleport to a main city (defaults to `main`) |
| `/hubs` | `easytp.command.hubs` | `true` | List every main city |
| `/spawn` | `easytp.command.spawn` | `true` | Teleport to the spawn point of your current world |
| `/buyhome [count]` | `easytp.command.buyhome` | `true` | Buy extra home slots with currency |
| `/swarp [name]` | `easytp.command.swarp` | `true` | Open the landmark list, or teleport to a landmark |
| `/swarp create/edit/delete/lore/price/buyheat` | `easytp.command.swarp` | `true` | Create, edit or delete a landmark; set its description/price; buy heat |
| `/swarp ...` (any landmark) | `easytp.command.swarp.admin` | `op` | Bypass the ownership check and creation cost |

> `/rtp structure <structure>` is **deprecated and disabled by default**. It can be re-enabled with
> `rtp.structure.enabled: true` and is planned for removal.

See [Admin Commands](#admin-commands) for `/easytp reload`.

### Admin Permissions

| Permission | Default | Description |
|------------|---------|-------------|
| `easytp.command.sethub` | `op` | Create or move a main city with `/sethub` |
| `easytp.command.delhub` | `op` | Delete a main city with `/delhub` |
| `easytp.admin.bypass-cooldown` | `op` | Bypass all teleport cooldowns |
| `easytp.admin.bypass-claims` | `op` | Bypass GriefPrevention claim restrictions |
| `easytp.admin` | `op` | The full administrator set: everything `/easytp` can do |
| `easytp.admin.access` | `op` | The command-level gate: use `/easytp` at all |
| `easytp.admin.reload` | `op` | Use `/easytp reload` |
| `easytp.admin.migrate` | `op` | Use `/easytp migrate-essentials` |

The three `/easytp` permissions form a small hierarchy, and the order of the rows above matters:

- `easytp.admin.access` is the **gate**. `/easytp` carries it as its command-level permission, so
  without it the command is neither listed nor executable. On its own it grants nothing.
- `easytp.admin.reload` and `easytp.admin.migrate` list the gate as a child, so an administrator
  who may only reload the configuration can still open the command — while the data import stays
  out of reach.
- `easytp.admin` is the whole set at once. It grants the gate and both sub-commands.

The gate deliberately does not share a prefix with the two sub-command permissions: permission
plugins treat `easytp.admin` as the parent of `easytp.admin.migrate` and hand the child out
together with the parent, which would quietly turn a single sub-command into the full set.

If your permission plugin ignores the `children` relations of `plugin.yml` — LuckPerms does that
only when `apply-bukkit-child-permissions` is turned off — grant `easytp.admin.access` next to the
sub-command you mean to hand out.

### Admin Commands

| Command | Permission | Description |
|---------|------------|-------------|
| `/sethub [name]` | `easytp.command.sethub` | Save your current position as a main city |
| `/delhub [name]` | `easytp.command.delhub` | Delete a main city (console allowed) |
| `/easytp reload` | `easytp.admin.reload` | Re-read `config.yml` and the language files |
| `/easytp migrate-essentials [dry-run]` | `easytp.admin.migrate` | Import the homes of an EssentialsX installation (console allowed) |

Both `/easytp` sub-commands additionally require the gate `easytp.admin.access`, and the console is
an operator as well — it can run both.

### Hot Reload

`/easytp reload` re-reads `config.yml` and the language files without restarting the server.

- **Applied immediately**: messages and `language`; every `commands.<command>.cooldown` / `.delay`;
  `home.max-homes`; `hub.default-name`; `commands.spawn.world`; `death.clickable-return.enabled`;
  `tpa.*`; `rtp.enabled`; `teleport.show-title`; `effects.enabled`; and the `rtp.spiral`,
  `rtp.spatial-memory`, `rtp.pool`, safety, and structure sections.
- **Needs a restart**: `commands.<class>.enable` (commands are registered once during startup) and
  `database.file` (the SQLite connection is already open). The reload detects these and tells you.
- **Fails safe**: the file is parsed before anything is applied. If `config.yml` is not valid YAML
  the reload is aborted and the running configuration keeps working — otherwise every setting would
  silently fall back to its default.

---

## Core Design

### Random Teleport Pipeline

The preloader is deliberately lazy: it does **nothing while no players are online**, and its chunk
loads are capped rather than merely rate-limited.

1. **Generate** — a background task samples coordinates from a golden-angle spiral over weighted ring zones. The spiral index is persisted per world and ring, so one full cycle never repeats a point. Generation is **self-limiting**: it counts everything already pooled or queued and stops once the target (`pool.base-size + online × pool.size-multiplier`) is met.
2. **Skip known cells** — each coordinate maps to a spatial-memory cell. Cells already recorded as unsafe are discarded without loading a chunk.
3. **Reject out-of-border** — coordinates outside the world border are dropped before any validation work.
4. **Validate** — the candidate chunk is loaded asynchronously and inspected through a `ChunkSnapshot`, so no chunk access happens on the main thread. Loads are limited to `pool.max-validations-per-tick` per tick **and** to `pool.max-in-flight-loads` outstanding at once. The in-flight cap is the important one: without it, a slow terrain generation lets pending chunk-IO requests pile up without bound.
5. **Classify** — the column is graded per environment:
   - **Overworld**: scan downward from the highest non-air block, up to `max-scan-depth`. The floor must be solid and not in `unsafe-blocks`, foot and head must be passable, and (with `overworld-surface-only`) the spot needs open sky.
   - **Nether / The End**: scan downward from below the ceiling, skipping bedrock and liquid surfaces.
6. **Pool or discard** — safe spots enter the preload pool (hot when their chunk is loaded, cold otherwise); failures are written to spatial memory so the cell is never re-checked from disk.
7. **Serve** — `/rtp` takes a ready location and starts the delayed teleport. When the pool is empty the player is queued briefly while candidates are generated on demand. A pooled location whose chunk has since unloaded is reloaded, and if it turns out to be unsafe the player falls back to a freshly generated location instead of failing outright.

### Home GUI

- `/homelist` opens a 54-slot inventory paged 45 homes at a time.
- Icons are chosen per world environment (grass block, netherrack, end stone).
- Left-click teleports, shift + right-click deletes, right-click opens the edit menu.
- The edit menu can reset a home to the player's current position or start a rename, which consumes the next chat message.

### TPA Flow

1. The requester sends a request to a target player.
2. The target receives a clickable chat message with Accept and Deny buttons.
3. If accepted, the correct player is teleported after the configured delay.
4. If denied or timed out, both parties are notified and no teleport occurs.

### Delayed Teleport Flow

1. A countdown task starts, displaying titles and spawning particles each second.
2. If the player moves or takes damage, the task is cancelled.
3. When the countdown reaches zero, the player is teleported asynchronously.
4. Arrival particles and completion messages are shown on the main thread.

---

## Folia Support

EasyTP runs unchanged on Paper, Purpur and Folia. It declares `folia-supported: true` and never
touches the legacy `BukkitScheduler`, which throws on Folia because there is no single main thread
to run work on.

### Threading model

Folia splits every world into independently ticking regions, and server API may only be touched from
the thread that owns the relevant region. The plugin is therefore written against the four
schedulers that Paper and Folia share:

| Scheduler | Used for |
|-----------|----------|
| `AsyncScheduler` | Chunk validation, spatial-memory probing and storage flushes — none of which touch server API |
| `GlobalRegionScheduler` | Pool bookkeeping and shared plugin state that belongs to no particular location |
| `RegionScheduler` | Work tied to a specific location: arrival effects, structure lookup, synchronous column scans |
| `Entity#getScheduler()` | Anything that touches a player: countdown ticks, chat, titles, GUI, teleport completion |

On Paper these land on the main thread and the async pool, so a single code path serves both
platforms. There is no separate Folia build and no runtime platform check.

Verified on Folia 26.3 (build 30): the plugin loads, enables, reloads and passes the API probes.
Chunks are only inspected from the thread that owns them — validation snapshots are taken on the
chunk's own thread and the resulting location is published from the global region. TPS and average
tick time are not exposed by Folia, so the performance report prints `tps=n/a mspt=n/a` there.

### Region-boundary rules

Three invariants keep the plugin correct under regionisation.

- **A chunk may only be read by the thread that owns its region.** `/rtp` deliberately targets
  chunks thousands of blocks away, so candidate validation goes through `getChunkAtAsync`. The two
  remaining synchronous reads are guarded by `Bukkit.isOwnedByCurrentRegion(...)`; when the guard
  fails the hot-pool entry is skipped and the ordinary asynchronous path takes over, costing one
  extra chunk load rather than a crash.
- **Effects and completion callbacks belong to different regions than the teleport itself.** An
  arrival plays its particles on the destination's region and runs its callback on the arriving
  player's region, because on Folia those are almost never the same thread.
- **The countdown rides the player.** It is scheduled through the player's entity scheduler, so it
  follows them between regions and is retired automatically when they disconnect — which replaces
  the old "is the player still online" check with the platform's own lifecycle signal.

### Tuning the search for a regionised server

Regionisation makes the RTP search cheaper in one respect and more expensive in another. Region
threads parallelise validation that Paper serialises onto a single thread, but `/rtp` still reads
chunks far outside any player's region, and each of those reads is charged to the owning region. The
existing limits cover this:

| Setting | Effect |
|---------|--------|
| `rtp.pool.max-in-flight-loads` | Caps how many chunk loads may be outstanding at once |
| `rtp.spiral.ring-zones` | Sets how far away candidates are drawn, and therefore how many cold regions the search touches |

On a Folia server, prefer a smaller `ring-zones` range than you would use on Paper.

---

## Troubleshooting

### RTP Always Fails

**Problem**: `/rtp` repeatedly reports that no safe location was found.

**Solution**:
- Confirm the world border surrounds the configured ring zones — samples outside it are rejected before validation.
- Reduce the `rtp.spiral.ring-zones` radii, or relax `rtp.biome-blacklist` / `rtp.unsafe-blocks` if they are too strict.
- Raise `rtp.spatial-memory.max-entries` if `/rtp` keeps re-checking the same regions (evicted cells are re-read from SQLite).
- For Nether or End worlds, verify the world border is large enough.
- Check the server log: failed async chunk loads are logged and surface to the player as `rtp-failed`.

### TPA Request Not Received

**Problem**: The target player does not see the request message.

**Solution**:
- Ensure `tpa.enabled` is `true`.
- Confirm the target is online and has not already blocked chat messages.
- Check that the request has not expired.

### Home Teleport Fails

**Problem**: `/home` reports that the home is not set or the world is unloaded.

**Solution**:
- Verify the home name with `/homelist`.
- Ensure the home's world is loaded.
- Check `home.max-homes` if setting a new home fails.

### Build Fails

**Problem**: `UnsupportedClassVersionError` during build.

**Solution**: Install JDK 17 or newer and set `JAVA_HOME` accordingly. The plugin ships Java 17
bytecode; the server's own requirement is higher (21 for 1.21.x, 25 for 26.x).

```bash
java -version
# Expected: openjdk version "17" or higher
```

### RTP Performance Report

Every `/rtp` writes one line to the server console when it finishes, whether it succeeded, failed or
was cancelled. It is on by default and can be switched off with
`rtp.performance-report.enabled: false`:

```
[RTP-PERF] player=Steve world=world result=success source=cold_pool dest=world[1432.5, 71.0, -388.5]
  search=487.3ms total=5.51s cpu=96.4ms(1.7% of wall) cpuLoad=8.4%
  heap=1024MB/4096MB(delta=+37MB) tps=19.99/20.00/20.00 mspt=2.9ms online=4
```

The line is emitted as a single log record; it is wrapped here for readability.

| Field | Meaning |
|-------|---------|
| `result` | `success`, `failed` (no safe location) or `cancelled` (countdown interrupted by movement, damage, quit or shutdown) |
| `search` | Command → safe location found. This is the part the plugin controls: pool hit, chunk load and queue wait. `n/a` when the request failed before a location was found |
| `total` | Command → player actually arrived, so it includes the configured countdown delay |
| `source` | `hot_pool` = the chunk was already loaded, delivery needed no load; `cold_pool` = one chunk load before delivery; `-` when nothing was delivered |
| `cpu` | Process CPU time consumed between start and finish, and its share of the wall-clock window. It can exceed 100% because the figure sums every server thread (terrain generation is multi-threaded). `n/a` for requests shorter than 250 ms, where a process-wide counter cannot be attributed meaningfully |
| `cpuLoad` | Process CPU load sampled at completion |
| `heap` | Used / max heap, and the change since the request started |
| `tps` | Server TPS over 1 / 5 / 15 minutes |
| `mspt` | Average tick time in milliseconds |
| `online` | Players online when the report was written |

CPU and heap figures are process-wide, not per-request: chunk loading and terrain generation run on
the server's chunk worker threads, so there is no single thread to attribute them to. Read them as
"what the server was doing while this teleport ran". A small `search` with `cpu` close to zero is a
pool hit that merely waited out the countdown; a large `cpu` share or a rising `mspt` means the
search itself was expensive.

### Diagnosing With Debug Logging

Set `debug.enabled: true` and run `/easytp reload` to make EasyTP describe what it is doing. Every
line is prefixed `[DEBUG][category]` so it can be grepped out of the server log; the categories are
`rtp`, `storage`, `teleport`, `cooldown` and `reload`.

The `rtp` category additionally prints a summary every `debug.summary-interval-seconds`, **including
while nobody is online** — which is the situation where these problems are hardest to notice:

```
[DEBUG][rtp] ---- RTP summary over 30s ----
[DEBUG][rtp] chunk loads: requested=36 ok=36 failed=0 slow(>=500ms)=4 slowest=1840ms
[DEBUG][rtp] throttle: in-flight=0/8 backpressureSkips=12 idleSkips=0
[DEBUG][rtp] pipeline: generated=36 borderRejected=0 memoryRejected=8 validated=28 unsafe=8
[DEBUG][rtp] serve: hot=0 cold=1 queued=0 queueRejected=0 waitTimeouts=0 staleFallbacks=0
[DEBUG][rtp] spatial memory: hits=214 misses=52 cachedCells=266
[DEBUG][rtp] storage: cellsFlushed=44 spiralFlushed=2 failures=0 pendingCells=0
[DEBUG][rtp] pool[world]: hot=12 cold=2 candidates=0 waiting=0 chunksStillLoaded=14/14
```

How to read it:

| Symptom | Meaning |
|---------|---------|
| `idleSkips=0` while nobody is online, with `requested` climbing every summary | The preloader is not resting — this is the runaway that used to exhaust the heap |
| `slow` / `slowest` consistently high | Terrain generation cannot keep up; lower `rtp.pool.max-in-flight-loads` |
| `backpressureSkips` comparable to `requested` | The in-flight cap is doing its job |
| `chunksStillLoaded` staying near the pool size while the server is idle | Those probed chunks are being pinned in memory |
| `misses` far above `hits` with a low `cachedCells` | `rtp.spatial-memory.max-entries` is too small and the LRU is thrashing |
| `pendingCells` growing | Storage flushes are failing or the database cannot keep up |
| `waitTimeouts` above zero | Players are requesting `/rtp` faster than the pool can supply |

Leave debug **off** in production: it is verbose, and every chunk load emits its own line.

---

## Contributing

Contributions are welcome. Please follow this workflow:

1. Fork the repository.
2. Create a feature branch: `git checkout -b feature/your-feature`.
3. Make changes following the code style guidelines.
4. Build and test locally: `mvn verify`.
5. Commit: `git commit -m 'feat: add new feature'`.
6. Push: `git push origin feature/your-feature`.
7. Open a Pull Request.

### Code Quality Requirements

Before submitting a PR:

- [ ] Build succeeds and tests pass (`mvn verify`)
- [ ] Code follows project naming conventions
- [ ] No compiler warnings introduced
- [ ] Player teleport operations remain on the main thread
- [ ] New messages use MiniMessage and support placeholders

---

## License

This project is licensed under the MIT License. See [LICENSE](LICENSE) file for details.

```
MIT License

Copyright (c) 2026 Yuyang.Wang

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## Contact

- **Author**: Yuyang.Wang
- **Website**: [https://sakurain.net](https://sakurain.net)
- **Email**: [Yae_SakuRain@outlook.com](mailto:Yae_SakuRain@outlook.com)
- **GitHub**: [https://github.com/IYeaSakura](https://github.com/IYeaSakura)

---

<p align="center">
  Made by Yuyang.Wang
</p>
