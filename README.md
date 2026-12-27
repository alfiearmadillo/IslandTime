# 🏝️ IslandTime

A **Fabric mod for Hypixel SkyBlock** that tracks your island time, minion fuel and profit per fuel day, item stats and more, with Discord alerts and one settings GUI for all of it.

> **Requires:** Minecraft **26.3** · Fabric Loader · Fabric API

## 📑 Contents

- [Installation](#-installation)
- [Features at a glance](#-features-at-a-glance)
- [Time & fuel](#-time--fuel) — [Island Time Tracking](#island-time-tracking), [Fuel Day Tracker](#fuel-day-tracker)
- [Alerts & Discord](#-alerts--discord)
- [Inventory & GUI helpers](#-inventory--gui-helpers)
- [Inspecting & highlighting](#-inspecting--highlighting)
- [Garden, Safari & Experiments](#-garden-safari--experiments)
- [Profit calculators](#-profit-calculators)
- [Accounts & skins](#-accounts--skins)
- [Commands](#-commands)
- [Configuration & data files](#-configuration--data-files)
- [Troubleshooting: the GUI debug log](#gui-debug-log)

## 📦 Installation

1. Install **Minecraft 26.3** with **Fabric Loader** and **Fabric API**.
2. Download the latest release from the [Releases](../../releases) page.
3. Put the JAR in your `.minecraft/mods` folder.

Open the settings GUI (built on **MoulConfig**) with `/it` (alias `/islandtime`). Every setting in this README lives there.

## ✨ Features at a glance

| Area | What you get |
|---|---|
| ⏱️ **Time & fuel** | [Island time tracking](#island-time-tracking) · [Fuel Day Tracker](#fuel-day-tracker) with cost and profit per fuel day |
| 🔔 **Alerts & Discord** | [Webhook alerts](#discord-webhook-alerts) · [Chat relay](#chat-relay) · [Composter](#composter-alerts), [evolution](#evolution-alerts) and [server restart](#server-restart-alerts) alerts · [Item stat tracking](#item-stat-tracking) · [Island player tracking](#island-player-tracking) |
| 🎒 **Inventory & GUI** | [Backpack preview](#backpack-preview) · [Favourite GUI](#favourite-gui) · [Tooltip helpers](#tooltip-helpers) · [Player list](#player-list) · [Sign helpers](#sign-helpers) · [Copy Skin](#copy-skin) · [Keep Resource Pack](#keep-resource-pack) |
| 🔍 **Inspecting & highlighting** | [WAILA](#waila-what-am-i-looking-at) · [Highlights](#highlights) · [Ghost command](#ghost-command) |
| 🌱 **Garden, Safari & Experiments** | [Greenhouse Blueprint](#greenhouse-blueprint) · [Critter Safari Tracker](#critter-safari-tracker) · [Experiments Solver](#experiments-solver) |
| 💰 **Profit calculators** | [Aging Items](#aging-items) · [Cookie Profit](#cookie-profit) · [Huntrap Profit](#huntrap-profit) · [Inferno Profits](#estimated-profit-and-inferno-profits) |
| 👤 **Accounts & skins** | [Microsoft login without disconnecting](#accounts) · [Skin & cape changer](#skins--capes) |

---

## ⏱️ Time & fuel

### Island Time Tracking

Tracks the time you spend on your private island, with a daily history (`/it recent`, `/it trackedIslandTime <date>`).

### Fuel Day Tracker

Tracks minion fuel and profit per real 24-hour **fuel day** in a dedicated GUI: `/it fueldays` (or `/it fueltime`).

#### Days and rows

- Placing a stack of fuel across a batch of minions (say 4 each) creates that many entries immediately: one currently ticking down, the rest future (queued) days that already carry their share of the auto-detected minion count and estimated fuel cost.
- Entries are bucketed by each physical minion's queued fuel-cycle number, so refueling a full set in sequence still records one shared next cycle instead of splitting counts because the GUIs were opened at different times.
- Refueling while fuel is active continues straight into the next 24h period. After fuel runs out, a new refuel starts from its actual fueling time and does not reuse the old expiry.
- Full stacks of fuel are supported: each unit queues another 24h day.
- Each row is titled with the day's actual start and end (`DD/MM/YY HH:mm - DD/MM/YY HH:mm`).
- A **Total Profit** widget in the top-right corner sums the final profit of every tracked day (up to the billions, e.g. `1.234B`).
- Live values refresh once per second, not every frame.
- Rows are color-graded red → yellow → green by AFK% (in [estimated profit mode](#estimated-profit-and-inferno-profits): red for a loss, yellow below 10m, green from 10m up). The day running right now has a white outline.
- Future days that haven't started show a condensed row (just minion count and fuel cost, since nothing else has happened yet) and fill in normally once their cycle begins.

#### How fuel is counted

Fuel is counted from the **Time Remaining** line of the fuel in the minion's fuel slot (whole days, so each fuel added is one more day), **not** from the stack's count. The stack count can't be trusted:

- Legendary fuel never stacks. Hypixel keeps its count at 1 and briefly shows a made-up count (3x) while a placement is answered.
- Hypixel re-sends the slot with a new item uuid about once a second.

Fuel-slot updates settle before a change is counted, so server synchronization can't split one insertion into several false fuel events. That includes the client's own prediction while a fuel is still being clicked into the slot (the slot isn't read while something is held on the cursor).

Fuel placed just before you close the GUI (or click another minion) is still counted and reported on close, even though Hypixel never sends the updated Time Remaining if the GUI was closed within about a second of the click.

#### How minions are identified

Each physical minion is identified by the permanent `uuid` of a **minion upgrade** in its upgrade slots (e.g. a Flycatcher). Upgrade items keep the same uuid forever, unlike the minion head, Enchanted Hoppers and other GUI items, which are regenerated with a fresh uuid (and a fresh `timestamp`, which is how they are filtered out) every time the menu is opened.

Minions with no usable upgrade uuid fall back to the older scheme: the armor stand's position and worn armor.

- It deliberately does **not** use the stand's entity UUID (it resets on server reload), nor whatever the stand is holding: Hypixel gives each minion a random sword every time it loads, which silently changed the key on every rejoin.
- A minion already tracked that way is migrated onto its upgrade uuid, keeping all its active and queued fuel days, the first time its GUI is opened.
- Fuel days saved under the older sword-dependent keys are re-attached by block position (which holds exactly one minion) the first time the minion is opened, so nothing stranded by a sword re-roll is lost.

Either way, fueling many minions in one sitting is tracked as that many distinct minions, not one.

#### Cost and profit

**Fuel cost**

- Each day's total is auto-estimated from a locked per-minion recipe price using Bazaar **buy-order** prices, with a manual total-cost override.
- The recipe is the full Epic (medium) Inferno Minion Fuel cost: 75× Enchanted Coal, 6.25× Enchanted Sulphur (the 25 Sulphuric Coal, each crafted from 3 Enchanted Coal and ¼ Enchanted Sulphur), 3× Very Crude Gabagool, 6× the cheapest of all five distillates, and 2× Inferno Fuel Block.
- **Gabagool Distillate Only** prices only Crude Gabagool Distillate instead, for when you aren't AFKing and it is the only viable one.
- `/it fuelcost` (or `/it fuelcost NUMBER`) shows a live breakdown of all five distillate buy-order prices and the cheapest selection. It fetches a fresh Bazaar snapshot; automatic fuel records keep the price locked at the start of their cohort.
- The per-minion price is snapshotted once per fuel cohort/batch. Existing automatic records keep their saved prices, and historical costs only change if you manually change the minion count or fuel cost. A day's total scales with its effective minion count (manual overrides included), and refueling the same batch later never changes an already recorded day's price.

**Income**

- **Mob-kill coins** per day come from a configurable 100%-AFK baseline scaled by that day's full-day AFK%, so coins accumulate steadily through the day. The displayed AFK% itself is live: while a day is in progress it shows progress against the time elapsed so far, so it doesn't look tiny.
- **Crude Gabagool** is tracked automatically from Hypixel's in-game `[Sacks]` chat messages, with a manual override and a manually entered sell price. It still works with a message-hiding mod such as SkyHanni's "Sack Change Hider", because the packet is read directly rather than from the visible chat.
- Gabagool revenue uses the live Very Crude Gabagool sell offer ÷ 192 per Crude Gabagool, then keeps that day's end-of-day VCG price for historical calculations. A manual per-day Gabagool price override is available; otherwise the row shows "auto price" (or a manual note).
- AFK% for an active, manually corrected cycle uses the time elapsed since its edited start (and can exceed 100% if the start is moved forward). Once the cycle ends, the full edited duration is used.

#### Editing

Every field is directly editable, including a manual minion-count override for when lag desyncs auto-detection.

- Minion-count, gabagool-amount and fuel-cost fields accept either an absolute value or a `+`/`-` prefixed delta (e.g. `+100000` or `-20000`) that adjusts the auto-tracked value instead of replacing it.
- Start and end times are editable in `dd/MM/yy HH:mm` format. Changing an active or queued day moves later queued days with it.
- Editing a day only applies the fields you actually changed, and editing an active or queued day no longer suppresses its "fuel day up" alert.

#### Enchanted Clock (time warps)

When Hypixel confirms `TIME WARP! You have successfully warped time for your Minions!`, the current fuel day's end and every future day (and each minion's own fuel expiry) move up by one hour, so the tracker, alerts and Discord pings follow the real fuel.

- If less than an hour of the current day is left, that day ends right away and the clipped time comes off the start of the next day, so later days stay in step.
- Warps are remembered, so the estimate for fuel that ran out while the minion menu was closed accounts for them too.

#### Fuel-day alerts

- Each fuel day gets its own **"fuel day up"** Discord alert the moment it runs out (not just once when the whole queued batch finishes), so the next queued day is already ticking by the time you're pinged.
- **Fuel Alert Only When All Fuel Expires** turns this around for setups that don't AFK: one alert once all the fuel has run out, i.e. the last queued day is over and no minion's own fuel is still burning. Fuel added in the meantime postpones it, and force-ending the cohort counts as the end. That only changes when the *first* alert goes out; whether it then repeats is up to **Repeat Fuel Alert Until**, so it still repeats by default.
- See [Discord Webhook Alerts](#discord-webhook-alerts) for the repeat options.

#### Data sets

History is kept in **data sets**, one file each in `config/IslandTime`. See [Fuel data sets](#fuel-data-sets) for how they work.

#### Estimated-profit mode

The tracker can show the **estimated profit** of the Inferno minions instead of the tracked one, for when you aren't AFKing next to them. The full explanation, including the speed-bonus table, is under [Estimated profit and Inferno Profits](#estimated-profit-and-inferno-profits) in the profit calculators.

---

## 🔔 Alerts & Discord

### Discord Webhook Alerts

Notifications go out as colored text (Minecraft's chat colors in an `ansi` code block) with the ping above it. Discord's newer renderer draws the colors; older clients and the phone apps show plain text.

| Alert | When it fires |
|---|---|
| **Island absence** | You are away from your island |
| **Tracked item issues** | The tracked item stops increasing or goes missing ([Item Stat Tracking](#item-stat-tracking)) |
| **Disconnects** | You are disconnected |
| **Server restart** | The server is about to restart ([Server Restart Alerts](#server-restart-alerts)) |
| **Composter** | It is running empty, or about to ([Composter Alerts](#composter-alerts)) |
| **Evolution** | An item evolved ([Evolution Alerts](#evolution-alerts)) |
| **Fuel day up** | A minion's queued fuel days run out ([see below](#fuel-expired-alerts)) |
| **New Year's cakes** | New Year's Celebration cakes, with a dedicated configurable webhook URL, configurable 5/15/30-minute reminders and a final 5-minute warning |

#### Fuel expired alerts

- By default the alert **repeats until you empty your sacks**, because sack storage caps mean AFKing further gains nothing.
- If you aren't AFKing (the gabagool then goes into your minions), set the **Repeat Fuel Alert Until** dropdown to *Until Minion GUI Opened* or *Don't Repeat*.
- Turn on **Fuel Alert Only When All Fuel Expires** to be told only when the whole stack of fuel has run out, rather than once per fuel day.
- Both settings are in the **Alert Speeds** category and leave the alert as it was while untouched.

Set the webhook with `/it webhook <url>`, the ping with `/it discordping <userid>`, and each alert's speed with the `*alertspeed` commands (see [Commands](#-commands)).

### Chat Relay

Bridges island chat to and from Discord through a companion bot (outbound webhook plus inbound localhost polling). Configure with `/it chatrelay`.

### Composter Alerts

Tracks your Garden composter the way SkyHanni does, to estimate when it runs empty.

- **Reads:** stored organic matter, fuel and time left from the `Composter` tab widget (the right-click Composter menu is a second source for the stored amounts), plus your Composter Speed / Cost Reduction levels from the Composter Upgrades menu.
- **Alerts:** a Discord alert when it runs empty and, optionally, a warning a configurable number of minutes beforehand (Composter category; 10 minutes by default, 0 to disable). Uses the main webhook and ping ID.
- **Setup:** enable the Composter tab widget (`/widget`) and open the Composter Upgrades menu once so the mod knows your upgrade levels.
- **Check it:** `/it composter` shows what the mod currently knows. If the composter isn't being found, `/it composter debug` (or the **Copy Debug Info** button) copies the tab list and the last Composter menu contents to your clipboard.

### Evolution Alerts

Sends one Discord alert (main webhook and ping ID) for every `EVOLUTION! Your <item> has evolved!` chat message, e.g. when your Rosewater Flask evolves.

- One chat message produces exactly one alert, with no repeats.
- The title and the item's name use the item's rarity color from the chat message (any Minecraft color; very dark ones are lightened to stay readable).
- Toggle under **Chat Alerts** in the settings GUI.

### Server Restart Alerts

Sends a Discord alert (main webhook and ping ID, like the off-island and disconnect alerts) when the server announces a restart, e.g. Hypixel's `[Important] This server will restart soon: Scheduled Reboot` followed by `You have 60 seconds to warp out!`.

- The alert gives the **restart type** (whatever follows the colon, such as Scheduled Reboot or Game Update) and the **time to warp out** (read in seconds, minutes or hours).
- The two lines are combined into one alert. If only one arrives, the alert goes out two seconds later with the other shown as Unknown.
- It is read straight from the network packet, so another mod hiding the message in chat doesn't stop it.
- Toggle under **Chat Alerts** in the settings GUI.

### Item Stat Tracking

Monitors a tracked item's `stats_book` value and alerts if it stops increasing or goes missing. Use `/it trackitem set` / `clear` for the held item.

### Island Player Tracking

Detects when visitors leave your island, with optional chat or Discord notifications.

---

## 🎒 Inventory & GUI helpers

### Backpack Preview

Hover over a backpack to see its contents in an overlay; press **Shift** to freeze it and inspect.

- Works in the plain inventory screen too, not only in a chest GUI.
- Closing a container while a preview is shown no longer leaves item tooltips hidden.
- Item counts of any size are shown, from -2,147,483,648 to 2,147,483,647 (including 0 and negative ones).
  - Counts of 1 to 99 are drawn as the game does.
  - Others are abbreviated in the slot (`1.2k`, `12k`, `1.2M`, `2.1B`, `-1.2k`; 0 and negative ones in red), with the exact `Stack size` at the bottom of the tooltip in dark gray, followed by the components and other details. This applies only to counts that aren't 1 to 99, since those are drawn exactly.

### Favourite GUI

Save and view container snapshots (e.g. minion layouts) as read-only overlays: `/it favouritegui save|view|delete <name>`.

### Tooltip helpers

| Feature | What it does |
|---|---|
| **Show Hidden Tooltips** | Reveals tooltips on items with `hide_tooltip` set (e.g. GUI filler panes). Toggle with `/it showtooltips` |
| **Component Display** | Shows chosen item components (e.g. `id`, `color`) at the bottom of tooltips in dark gray. Start a name with `pet_` to read from a pet's `petInfo` (e.g. `pet_candyUsed`) |
| **PPG Display** | Shows Price Per Gabagool in the Very Crude Gabagool sell offer menu |

### Player List

A scrollable GUI (`/it players`) to manage a list of players, with quick party and invite buttons, editable notes and head skin display.

It also mirrors recent chat to the left of the list. **Shift + right-click** a mirrored line, or hover it and press the configurable **Copy Chat Message Key** (default `C`; toggle and key are under Player List in the settings GUI and ignored while typing in the search box), to copy its full raw component structure (text and hover text, including every sibling) to the clipboard. A brief "Copied" confirmation shows. It's a diagnostic aid for reporting chat-parsing bugs and for capturing the exact text of a message you want an alert for.

### Sign Helpers

Adds paste buttons to the sign edit screen, with configurable pre-set text per line.

### Copy Skin

Copies the skin texture of a targeted player head block with `/it copyskin`, or from a skull item in any inventory or GUI by pressing a configurable keybind (default `V`). Preserves transparency. The keybind and toggle are under **Misc** in the settings GUI.

### Keep Resource Pack

Caches the Hypixel SkyBlock resource pack locally and keeps it active everywhere, even outside Hypixel, skipping the re-download if it is unchanged. When Hypixel offers a newer pack than the cached one, the new pack is downloaded and swapped in (replacing the old copy in your enabled packs, for the running game and the next launch) instead of silently staying on the old version.

---

## 🔍 Inspecting & highlighting

### WAILA (What Am I Looking At)

Inspect any targeted block or entity with `/it waila`, or bind a key in the **WAILA** settings category to run it without typing (unbound by default).

- **Blocks** show block ID, position, state properties, tile entity data, skull textures and SkyBlock custom IDs.
- **Entities** show entity type, name, entity ID, UUID, position, size, flags, tags, riding relationships, health, equipment and held/framed items (with SkyBlock IDs and head texture hashes), and full NBT.
- **Untargetable entities** that vanilla's crosshair can't hit (marker armor stands, dropped items, display entities and the like) are found by looking at them too, and are labelled "untargetable". A targetable entity under the crosshair always takes priority.
- **Beyond reach** works too: WAILA casts a ray from where you are aiming (up to a configurable range, 128 blocks by default) and inspects the first thing it hits, so blocks hide entities behind them.
- Results come with `[+ Add ... to Highlighter]` buttons. For entities, one adds the entity ID and another adds the entity name.

### Highlights

A multi-entry block and entity highlight system with its own GUI (`/it highlights`).

#### What an entry has

Each entry has a **target**, **color**, **range**, **intensity**, a **through-walls** toggle and an optional **area filter**.

| Target | Matches |
|---|---|
| a block ID | Blocks with that ID |
| `entity:armor_stand` | Any registered entity ID (`entity:item_frame`, `entity:glow_item_frame`, ...) |
| `entity:armor_stand[name=Sparkling Critter]` | An entity with a case-insensitive name filter (matching the whole name) |
| `entity:*[name=Sparkling Critter]` | Any entity type, by name |
| `sb:ID` | A SkyBlock ID |
| `skull:HASH` | A skull texture hash |

#### Per-entry options

Defaults for new entries are in the **Block Highlight** settings.

- **Partial** matches IDs and names by "contains" instead of exactly. `d` highlights every block with a `d` in its ID, `entity:ca` every entity type with `ca` in its ID (cat, cave_spider, ...), and name filters only need to contain the text. It also works for `sb:` IDs and `skull:` hashes. Air is never matched, and a scan keeps at most 20,000 block boxes.
- **Min Box** gives entities with no hitbox (marker armor stands, markers, display entities and other 0-size things, as flagged by WAILA) a 1-block highlight box so they can actually be seen. WAILA's entity buttons turn it on for hitbox-less entities.
- **Hitbox** outlines the block or entity an entry matches while you aim at it within hit range (the game only reports targets it can reach), with its own color (blank uses the highlight color) and intensity. Set the highlight's intensity to 0 to keep just the aim outline.
- **0% HP** keeps highlighting living entities at 0 HP (dying mobs still in their death animation). It is off by default, so a mob stops being highlighted as soon as it dies.

#### Worn and held items

Entity targets can also filter by what the entity **wears or holds**. Add filters after the type and name:

```text
entity:*[head=skull:HASH]                     anything with that head texture on its head
entity:zombie[chest=item:iron_chestplate]
entity:*[mainhand=sb:ASPECT_OF_THE_END]
```

- Slots: `head`, `chest`, `legs`, `feet`, `mainhand`, `offhand`.
- Values: `skull:HASH`, `sb:ID` or `item:ID`.
- Several filters must all match, and Partial makes the IDs and hashes match by "contains".
- WAILA's equipment lines come with `[+ Texture]`, `[+ SkyBlock ID]` and `[+ Item]` buttons that add exactly these filters.

#### Behavior

- Entity highlights follow moving entities smoothly (interpolated every frame, like the entity itself), drop off as soon as an entity is removed, and pick up new or renamed entities on the next game tick.
- **Smooth Entity Highlights** in the Block Highlight settings turns the interpolation off if it ever misbehaves.
- Add highlights from WAILA results, or with `/it highlight add` (see [Commands](#-commands)).

### Ghost Command

Client-side block removal with `/it ghost`.

---

## 🌱 Garden, Safari & Experiments

### Greenhouse Blueprint

A Litematica-style **ghost preview** for Garden greenhouses, copied in game from a greenhouse you have built.

#### Copying a layout

Stand in the greenhouse plot and run `/it blueprint copy` for a live preview of what would be saved: a gold frame around the 10×10 soil area and a color-coded box (with the crop's name when you are close) for every crop the mod finds, updating as you build.

A copy records three things:

1. **Blocks** in the crop layer.
2. **Armor stands.** Many custom crops are an armor stand on top of a plain crop's block, so a real nether wart and a nether wart with a stand on it are told apart. Everything the stand wears and holds is kept, plus how it faces and is posed, skull textures included.
3. **Soil floor** under every cell, so you can see which dirt types are needed to rebuild it.

When it looks right:

- `/it blueprint save <name>` keeps it.
- `/it blueprint addboard` adds it to the selected blueprint as the board for another plot (up to **three boards**, one per greenhouse plot). Each plot shows the board you last saved for it, or pick one with `/it blueprint board <n>`.
- `/it blueprint cancel` stops the preview.

#### The overlay

Once a blueprint is selected, standing in a greenhouse plot in the Garden draws everything still to be built over its cell. Whatever is already right disappears.

- **Ghost blocks** are see-through copies of the real block: the crop's model, and the right soil block wherever the floor is missing or wrong.
- **Ghost armor stands** are see-through copies of the real stand, wearing and holding what the copied one did (armor, items, custom skull textures), drawn by the game's own entity renderer.
- A **red outline** is drawn around every block (air included), soil block and armor stand (with its armor) that the layout wants and that isn't right, and around anything in the area that the layout doesn't have. It also shows over a ghost, so a wrong block in a ghost's space is still flagged. Tune it with **Outline Incorrect**, **Outline Thickness** and **Outline Opacity**.
- A **legend** shows how many of each crop and soil block are right, and can hide itself while the greenhouse matches the layout perfectly (**Hide Legend When Complete**).
- **Crops Only On Correct Floor** (needs **Check Floor**) holds back a crop's ghost, outline and name until the soil under it is right (all of it, for a big crop), so you can build the floor first. The legend says how many are being held back.
- **Highlight Crop In Reach** outlines the crop head you aim at while it is in hit range, since a head has no block border to show it can be broken.

#### How crops are matched

- Crops are matched by their **exact block**, so a red mushroom in a brown mushroom's slot counts as wrong.
- Crops that swap their block as they grow, rather than only going through the vanilla growth stages, are matched by the **armor stand with the crop's head**. A Wild Rose that is still wheat seeds, or a Moonflower, Sunflower, Cactus, Cocoa Beans, Melon, Pumpkin or mushroom that hasn't become its grown block yet, counts as right as long as its stand is the crop's. A layout copied from one is saved with the grown block.

#### Orientation and where it works

- Copies keep the world's own orientation, so they line up without turning. For a greenhouse built the other way round, use `/it blueprint rotate`, `mirror` and `align` (which fits the layout to what you have already built).
- Only active in the Garden, using the same tab-list area detection as Block Highlight, and only over plots that have a greenhouse (recognised by the Carpenter NPC). **Show In Any Plot** skips that check, and `/it blueprint status` shows what the mod sees.
- Blueprints are stored in `config/IslandTime/greenhouse_blueprints.json`.
- Ghost block models and ghost armor stands (or plain boxes), the outline, floor checking, opacity, through-walls drawing, crop names, completed-crop hiding and the legend are all configurable under the **Greenhouse Blueprint** category.

#### Blueprint list and sharing

`/it blueprint gui` (or **Open Blueprint List** in the category) opens a list styled like the player list and fuel day screens: one row per layout with its boards, crops and source, a **Use** button, a **Copy Code** button that puts a shareable import code on your clipboard, and a delete button (click twice).

**Import From Clipboard** at the top reads such a code and adds the layout as a new, selected blueprint named after the original (numbered if the name is taken). `/it blueprint import` does the same from chat, and `/it blueprint export [name]` copies a code.

- A code is a **single short line of text**: a few hundred characters for a big three-board layout. It is mostly common CJK characters, packing 14 bits per character, rather than the thousands an item-by-item copy would take. So it can be pasted into Discord or anywhere else.
- It ends in a **checksum**, so a code that was cut short or changed is refused instead of misread.
- It holds the **layout only, never anything private.** For each armor stand's items it keeps only what is needed to draw a ghost (the item, a head's skin, a leather piece's color, and the name the checks compare by), not lore, enchantments or other item data.
- Imports are checked for size and sanity first, and the long `ITGH1:` codes of earlier versions can still be imported.

### Critter Safari Tracker

An on-screen widget listing the Critter Safari critters you have **not** caught yet this run, grouped by Forest / Cavern / Icy / Haunted biome, under a centered `caught/total` counter. The list shrinks as you work through all 37, so you can see at a glance what is left.

#### Catches and escapes

- Catches are read from the `CAPTURE!` and `LOOT SHARE!` chat messages, including `SPARKLING` catches and the Hideyho "You found" variant.
- A caught critter flashes green and fades off the list over a second.
- A critter that breaks out (`The Gimmiegold escaped your Critter Capsule!`) is shown in red until you land it.

#### Announcements

Optional announcements report each biome as you clear it: `Forest done (1m 12.7s)`, and `All done (1m 12.7s)` for the one that finishes the run. They go to party chat via `/pchat`, or only to your own chat as a local `[IslandTime]` message when that is turned off. Timers start when the Safari ticket is handed in.

- **Forest Minus Macaw** reports `Forest done minus Macaw` / `All done minus Macaw` while Macaw is missing, then sends corrected `Forest done` / `All done` messages if Macaw is caught later.
- Saying `!missing` in public or party chat while inside the Safari replies in party chat with the uncaught creatures grouped as `Forest(Foxtrot, Macaw), Cavern(...)`. The reply is capped at 200 characters and ends with `(and more...)` when needed.

#### Resets and visibility

- The tracker resets when the Safari Manager starts a new run: both the party line (`[NPC] Safari Manager: Looks good to me. Have fun out there!`) and the solo line (`[NPC] Safari Manager: I already saw your ticket, so you're free to go.`).
- It is only drawn while you are inside the Safari, using the same tab-list area detection as Block Highlight. Detection matches by keyword, so the shortened `Safari` area name and the biome sub-areas all count. The gate can be turned off if detection ever fails, and the move screen shows the area name currently detected so mismatches are easy to spot.
- Toggle it, drag it anywhere on screen and scroll to resize it from the **Critter Safari** category or `/it critters`.

#### Sparkling Alert

When a `SPARKLING` critter (the variant that awards a bonus Rainbow Feather) spawns near you, an XP pling plays once, and a through-walls tracer line plus a large floating `SPARKLING` label mark it out. The alert, its sound, the tracer, the tracer color and the name tag are all configurable in the Critter Safari category.

### Experiments Solver

Helpers for the **Experimentation Table**: a solver for the **Chronomatron** and **Ultrasequencer** add-ons, and a tracker for **Superpairs**. Everything is under the **Experiments** category, grouped into sections: *Chronomatron & Ultrasequencer*, *Add-on Highlights*, *Add-on Completion Tint*, *Superpairs* and *Superpairs Highlights*.

#### How it reads the game

Unlike a solver that appends to a sequence as events arrive, this one **reads the whole board after every container packet** the server sends (and every tick), so nothing depends on catching a particular moment. It doesn't depend on the window being focused or on frames being drawn either, so it keeps following the game while you are tabbed out.

#### Chronomatron and Ultrasequencer

- **Highlights.** Chronomatron highlights every pad of the color to click next, and the color after it in a dimmer shade. Ultrasequencer highlights the next slot and the one after it.
- **Chronomatron's pattern** is rebuilt from scratch in every "Remember the pattern!" phase. A pad that lights up for less than a tick is still seen, a repeated color counts twice, pads still lit from your own last clicks are ignored, and a missing note is filled in from the previous round.
- **Ultrasequencer's progress** comes from both the clicks the game sent and the numbers that reappear on the board, so a click right as the timer starts is not lost.
- The phase is read from the status slot, so it works whether the game shows the glowstone or the clock.
- **Prevent Misclicks** drops clicks that aren't the next one in the sequence, since a wrong click ends the game.
- **Show Status** adds a line above the screen with the round, your progress and the next color. "Sequence unknown" means the pattern was missed for that round.
- **Path Line** joins the slot to click next to the one after it, and **Cursor Line** joins your mouse to the slot to click next. Where a color covers several slots, the closest ones are used.
- **Completion tint:** the whole screen is tinted once you have finished a chosen number of rounds (**Chronomatron Complete At** / **Ultrasequencer Complete At**; 0 turns it off).

#### Superpairs

Works like SkyHanni's: every card is read from the board after each update, and what is known about each card decides how it is outlined.

- **Highlights** (each color is configurable): a collected pair, two face-down cards known to match, a card seen once, a power-up.
- **Show Clicked Items** shows a card that was turned over earlier *as that card*, tooltip included, in place of its face-down tile. This only happens while the screen is being drawn, so your clicks and cursor never see the swap.
- **Summary panel** beside the screen lists the collected pairs, matches and power-ups, and how many pairs, power-ups and single cards are still to be found.
- **Unseen Tiles** (in the summary) accounts for every tile you haven't seen yet. Each single card you have seen has its partner among them, and so does any power-up still missing (a board has two), so what's left over is the number of pairs you know nothing about.
- **Highlight Best XP Only:** when that number is 0, there is nothing new to find by turning more tiles over. Only the known XP pair worth the most is then highlighted, plus any single XP card worth more than it (its partner could be a better pair). Rewards that aren't XP keep their highlight.
- **XP Numbers** writes the XP of each `134k Enchanting Exp` card on the card.
- **Clicks As Stack Size** writes your remaining clicks on the cauldron as its stack size.
- **Selection Line** draws a line to your mouse from whatever is waiting for your next click, so it is plain whether the next click is a first card or a second:
  - a card you have turned over while you pick the one to match it with, or
  - an Instant Find diamond while it waits for the tile to reveal.
  
  Other power-ups draw no line of their own, and clicking one leaves a line that is already there, so a selected card stays selected through it. Clicking the diamond while a card is selected drops that card's line, since the diamond is then the one waiting.
- **Ultra-Rare Alert** plays a sound and sends a chat message when an ultra-rare book is turned over. Ultra-rare items without such a lore line are not covered yet.
- **End of the game:** when the clicks run out, the game turns every leftover card face up. That reveal is ignored so it doesn't overwrite what you found. Only the card of your last click is still accepted, since the click counter reaches 0 a moment before that card flips.

#### Feel

- **Use Middle Click** sends your clicks in the three screens as middle clicks. A middle click has no effect on your own copy of the screen (nothing is lifted onto the cursor, nothing for the server to correct), so the games feel smoother. Turn it off if a screen ever ignores a click.
- **Hide Tooltips** can be switched on separately for Chronomatron and Ultrasequencer. In Superpairs there are four switches, so you can hide only what you don't need: **Hide XP Tooltips** (XP cards, whose XP is already written on them), **Hide Power-up Tooltips**, **Hide Unrevealed Tooltips** (face-down tiles you haven't seen yet) and **Hide Other Tooltips** (other rewards on the board). Only the board's own tiles are ever hidden: the clicks cauldron and your inventory always show their tooltips. A card you have seen before counts as what it is shown as. An old "hide Superpairs tooltips" setting that was on is carried over as all four on.

#### If something goes wrong

`/it experimentlog` arms a recording of the next game you open, including what the solver made of the board and of each click. See [the GUI debug log](#gui-debug-log).

---

## 💰 Profit calculators

The settings and a run button for each profit command (`/it agingItems`, `/it cookieProfit`, `/it huntrapProfit`, `/it infernoProfits`) are together in one **Profit Calculators** category: the four run buttons at the top and an accordion of settings for each below. They used to be under Misc (and, for the Inferno estimate, Fuel Cycles); existing values are carried over the first time the config is loaded.

### Aging Items

Compares **profit per hour** for all levelling items (Bottle of Jyrre, Dark Cacao Truffle, Discrite, Moby-Duck, Not Very Moldy Bread, Rosewater Flask) using live Bazaar prices.

- Configure time-bag and inventory slot counts for estimated hourly income under **Profit Calculators > Aging Items**, which also has a **Compare Now** button.
- Add or remove custom item pairs with `/it agingItems add <agingId> <agedId>` and `/it agingItems remove <agingId>`; `/it agingItems list` shows them.

### Cookie Profit

Compares **profit per bit** from spending Booster Cookie bits on Kismet Feathers, Magma Buckets and Plasma Buckets using live Bazaar prices, including the material costs (enchanted lava buckets) of crafted items. Set your bits-per-cookie under **Profit Calculators > Cookie Profit**. Run it with `/it cookieProfit`.

### Huntrap Profit

`/it huntrapProfit` ranks Huntrap placement locations by **estimated shard profit per hour** for five traps, using live Bazaar prices.

- Configure the Huntrap type, Hunter Fortune, Desert Temple buff, Forest/Combat Trap attribute levels and how many locations to show under **Profit Calculators > Huntrap Profit**.
- Profit is estimated from the average catch time (the 16–24h range averages 20h, reduced by the Huntrap tier and sped up by the buffs). Locations that can catch several shards split their catches by weight, or evenly when no weight is known.
- Hover a shard to see every factor of its calculation.

<details>
<summary><b>Huntrap data editor</b> (<code>/it huntrapEditor</code>)</summary>

<br>

Edit the data in game with **Edit Huntrap Data** (Profit Calculators > Huntrap Profit) or `/it huntrapEditor`: a list screen styled like the player list.

- Each location has **Disable/Enable**, **Edit** and delete buttons. **+ Add Location** takes a name and a placement.
- **Shards** opens the catalog of shards (Bazaar id, rarity and category). Each has Disable/Enable too, and deleting one removes it from every location that catches it.
- Inside a location:
  - **Rename / Move** changes its name and placement.
  - **+ Add Shard** picks a shard (with a search box) and its weight.
  - **Disable/Enable** turns that shard off at this location.
  - **Weight** changes one (leave it blank for unknown).
  - **X** removes the shard.
- **Disabling** keeps the data but leaves it out of `/it huntrapProfit` as if it wasn't there. A disabled location isn't ranked, and a disabled shard (at one location or everywhere) is dropped from the odds, so the remaining shards' chances are worked out from their own total. A location with every shard disabled is skipped. Disabled rows are greyed out and say so.
- Deleting needs a second click. **Reset To Defaults** brings back the built-in data (everything enabled).
- Edits are saved in `config/IslandTime/huntrap_locations.json`. Once that file exists it replaces the built-in data entirely, so shards or locations added in later mod updates only appear after a reset.

</details>

### Estimated profit and Inferno Profits

Both the Fuel Day Tracker's **estimated profit** mode and `/it infernoProfits` estimate what Inferno minions earn from item drops, for when you aren't AFKing next to them. Their options are under **Profit Calculators > Inferno Profits**.

#### In the Fuel Day Tracker

The **Profit: Actual/Estimated** button next to Data Sets switches the shown data set (it is a per-data-set setting, and applies to the set being shown whether or not it is in use). In estimated mode:

- Each started day shows its **Est. profit** (estimated return minus its fuel cost, and minus the Capsaicin Eyedrops if they are on) in green (10m or more), yellow (under 10m) or red (a loss), and its row is tinted the same way.
- The second blue line shows the estimated return, eyedrop cost and fuel grade. Hover it to see how it was worked out.
- The Total Profit box becomes **Est. Total Profit**.
- The Data Sets menu and `/it fuel` use the estimated profit for that set too.

#### `/it infernoProfits [MINIONS]`

Runs the same estimate for a **whole fuel day on each of the three fuels at once**: Rare (Fuel Gabagool), Epic (Heavy Gabagool) and Legendary (Hypergolic Gabagool). Hover a fuel for the full breakdown.

- It uses the minions of the current cohort (the current day's minion count, including a manual one). Give a number, e.g. `/it infernoProfits 31`, to use another count.
- It uses the minion tier, speed bonuses, Super Compactor, **Capsaicin Eyedrops** and prices from the Inferno Profits options, whatever **Fuel Grade (if unknown)** is set to. It is never AFK mode.
- Loot is valued the same way as in the tracker (Bazaar sell offer; see below). Partial amounts count as an expected number of drops, so 0.1 Inferno Apex is a tenth of its price.
- Eyedrops are only counted for Legendary fuel, and cost what they do in the Fuel Day Tracker.

<details>
<summary><b>How the fuel is priced in <code>/it infernoProfits</code></b></summary>

<br>

The fuel is priced the way `/it fuelcost` does with **Gabagool Distillate Only**, at the Bazaar buy order, per minion: 2 Inferno Fuel Block and 6 Crude Gabagool Distillate, plus the Sulphuric Coal and Very Crude Gabagool the Gabagool is made of:

| Fuel | Sulphuric Coal | Very Crude Gabagool |
|---|---|---|
| Rare | 1 | ⅛ |
| Epic (what the Fuel Day Tracker uses) | 25 | 3 |
| Legendary (12 Heavy Gabagool and 1 Sulphuric Coal) | 301 | 36 |

Sulphuric Coal is priced from what it is crafted from, 3 Enchanted Coal and ¼ Enchanted Sulphur each, so:

| Fuel | Enchanted Coal | Enchanted Sulphur |
|---|---|---|
| Rare | 3 | 0.25 |
| Epic | 75 | 6.25 |
| Legendary | 903 | 75.25 |

The cost in the Fuel Day Tracker and `/it fuelcost` is priced the same way.

</details>

<details>
<summary><b>How the estimate is worked out</b> (speed bonuses, drops, eyedrops, prices)</summary>

<br>

The estimate counts **one spawn and one kill per Crude Gabagool** (a minion makes one every two actions), at a speed worked out from the bonuses below. Each can be switched on in the Inferno Profits options; their descriptions give the same numbers, to check them against the game.

| Speed source | Bonus |
|---|---|
| Rising Celsius | +18% per Inferno minion on the island, up to 10 minions (+180%). Taken from each day's own minion count, no toggle |
| Flycatcher | +20% (needs Spider Slayer 6) |
| Second Flycatcher | +20% |
| Beacon V + Power Crystal | +10% |
| Beacon V + Scorched Power Crystal | +11% (the +10% plus 1% for the Scorched Power Crystal) |
| Postcard | +5% |
| Mithril Infusion | +10% |
| Free Will | +10% (assuming the minion stays loyal) |
| Super Compactor 3000 | no speed change; compacts 192 Crude Gabagool into 1 Very Crude Gabagool |

**Speed.** The bonuses are all added into one percentage (so +20% and +10% make +30%, not +32%). Only the fuel's own bonus (Fuel +1000%, Heavy +1500%, Hypergolic +2000%) multiplies on top of that sum. The minion tier sets the base time between actions (I 1013s down to XI 697s), and the result is rounded down to whole ticks. Nothing stops you turning on two Flycatchers plus a compactor, even though a minion only has two upgrade slots, so that can't happen in game.

**Fuel grade.** It is taken from the fueling messages, which show the color of the fuel that was placed (blue Rare, purple Epic, gold Legendary). A day with more than one grade uses the most used one. The **Fuel Grade (if unknown)** option is only used for a day where no grade was seen.

**Drops.**

- Rare and Epic fuel only count Crude Gabagool.
- Hypergolic fuel also counts its rare drops, per harvest: Chili Pepper 1 in 136, Inferno Vertex 1 in 5,950, Reaper Pepper 1 in 458,182, Inferno Apex 1 in 1,309,091 (doubled for tier X and XI minions) and Gabagool the Fish 1 in 3,927,273. It also counts 1 Hypergolic Ionized Ceramics per minion per fuel day.
- The estimate is for minions you aren't AFKing next to, so it is **item drops only**, with no mob-kill coins, over the whole fuel day.

**Capsaicin Eyedrops.**

- The toggle multiplies the chance of each per-harvest rare drop by 1.3 (not the ceramics), assumes they are used on every minion every day, and subtracts their crafting cost from the estimated profit.
- One craft (4 Chili Pepper, 128 Exportable Carrots, 128 Enchanted Carrot and 1 Water Hydra Head) makes 3 eyedrops, and each day crafts enough for its minions, rounded up: 31 minions need 11 crafts, which makes 33.
- Like the rare drops, the eyedrops do nothing, and cost nothing, with the other fuels.

**Prices.**

- Everything is valued at the **Bazaar sell offer** taken at the moment each fuel day ended, and that price is saved on the day, so each day keeps its own prices and its profit doesn't change as the Bazaar moves. (A fuel day's fuel *cost* is still the one from when it was fueled.)
- A day still running uses the live price until it ends.
- A day that ended while the game was closed gets the price of the next time it is open. It is retried until the Bazaar answers, even across restarts.
- A day that ended before prices were recorded, or that is missing some of them, is given the current ones once when the data set is loaded and keeps those from then on (the tooltip says so).
- Gabagool the Fish and the Water Hydra Head aren't on the Bazaar, so they are worth the prices you type in **Gabagool the Fish Price** (default 5m) and **Water Hydra Head Price** (default 1.5m). `5000000`, `5,000,000`, `5m`, `750k` and `2b` all work; a blank or invalid entry uses the default.
- With the Super Compactor on, Crude Gabagool is valued as Very Crude Gabagool with decimals (a partial one counts as its share), falling back to the Crude price if the Very Crude one is missing.

**Days and clocks.**

- A day that a time warp cut to 23 hours (now recorded on the day and shown as "Time warped" on its row) still gets its full 24 hours of production.
- Days stay whole 24-hour days when the clocks change for daylight saving. Days are counted by calendar date, so the 25-hour local day doesn't merge two days into one and the 23-hour one doesn't skip a date. A whole-day time you typed in by hand that is an hour off only because of the clock change counts as whole days.

</details>

---

## 👤 Accounts & skins

### Accounts

`/it account` (or the **Accounts** config category) logs a Microsoft account in through Microsoft's code page, so the mod never sees a password.

- The login is swapped into the running game, so an expired or soon-to-expire login (they last 24 hours) is renewed **without disconnecting** from the server you are on. A server only checks it when you join.
- Accounts logged in this way are saved, so you can switch between them from the screen (a switch applies to the next server you join). A saved account's login is renewed in the background shortly before it expires (**Renew Login Automatically**).
- Mods that read the login once at startup keep their old copy.

<details>
<summary><b>Storage and setup</b></summary>

<br>

- **What is kept.** Only the Microsoft refresh token, never a password, in `config/IslandTime/accounts.dat`. It is encrypted with Windows DPAPI (tied to your Windows user) or, on other systems, AES-256-GCM with a key in `accounts.key` that only your user can read.
- **Where it goes.** It stays on your computer and is never part of exported settings or logs. Do not share the `config/IslandTime` folder with it in.
- **Setup.** Logging in needs a **Microsoft Client ID** (Accounts > Microsoft Client ID): an Azure app registration for personal Microsoft accounts with public client flows enabled, which Microsoft must approve for Minecraft (aka.ms/AppRegInfo).

</details>

### Skins & capes

`/it skin` (or the Accounts config category) changes the skin and cape on the account in use.

- **Paste Skin** reads a 64×64 or 64×32 image (or a copied `.png` file) from the clipboard.
- **Set Skin...** takes a PNG path or a texture hash.
- **Model** picks classic or slim.
- Capes owned by the account can be worn or hidden.

**Saved skins** sit below the capes and are stored in `config/IslandTime/saved_skins.json` and `config/IslandTime/skins/`:

- **Save** keeps the skin the account has now (its image, model and the cape worn with it) under a name. **Set Skin...** can save what it applies.
- **Use** applies a saved skin and puts its cape back on if the account owns it.
- **Rename**, and a delete button (click twice).

**More ways to set a skin:**

- `/it skin paste`, `/it skin hash <hash>` and `/it skin reset` do the same from chat.
- WAILA's skull output has a **[Use As My Skin]** button.
- **Set Skin Keybind** (unbound by default) makes the head you hover in an inventory your skin.

The change is made to your Mojang account straight away, but servers read your skin when you join, so others see it after you reconnect. It only needs the login the game is already using.

---

## ⌨️ Commands

`/islandtime` is an alias for `/it`; every command works under both prefixes. Everything can also be configured from the GUI (`/it`). `/it help [page]` lists commands in game.

### General and time

| Command | Description |
|---|---|
| `/it` | Open the settings GUI |
| `/it help [page]` | View help pages |
| `/it recent` | Show the last 7 days of island time |
| `/it trackedIslandTime <date>` | Show a specific date (`DD-MM-YY`) |
| `/it trackislandtime <on\|off>` | Enable/disable island time tracking |

### Fuel and minions

| Command | Description |
|---|---|
| `/it fueltime` · `/it fueldays` | Open the Fuel Day Tracker GUI (per-fuel-day fuel/profit stats) |
| `/it fueltime <YYYY-MM-DD>` | Show a quick chat summary for a specific day |
| `/it fuelcost [NUMBER]` | Bazaar buy-order cost breakdown for one fuel or `NUMBER` fuels: all five distillate prices and the cheapest selection (or Crude Gabagool Distillate when **Gabagool Distillate Only** is on) |
| `/it infernoProfits [MINIONS]` | What the minions of your current fuel cohort (or `MINIONS` minions) earn in a whole fuel day on Rare, Epic and Legendary fuel, using the Profit Calculators > Inferno Profits options (never AFK mode). Hover a fuel for the full breakdown |
| `/it datasets` | Open the fuel data set list: create, view, rename, switch between and delete data sets |
| `/it trackfuelcycles <on\|off>` | Enable/disable fuel cycle tracking |
| `/it minionfuelmessages <on\|off>` | Toggle minion fuel chat messages |

### Alerts, Discord and tracking

| Command | Description |
|---|---|
| `/it webhook <url\|clear>` | Set or clear the Discord webhook |
| `/it discordping <userid\|clear>` | Set or clear the Discord ping user ID |
| `/it trackedalertspeed <speed>` | Set the tracked item alert speed (`off`/`fast`/`normal`/`slow`) |
| `/it islandalertspeed <speed>` | Set the island alert speed |
| `/it disconnectalertspeed <speed>` | Set the disconnect alert speed |
| `/it trackitem set\|clear` | Track/untrack the held item |
| `/it islandleavemessages <on\|off>` | Toggle island-leave chat messages |
| `/it chatrelay` | View/configure chat relay settings |
| `/it composter` | Composter tracking status: last reading (tab widget or Composter menu), known upgrade levels, estimated time until empty and which resource runs out first |

> **Fuel Expired Alert Speed** is only in the settings GUI, under **Alert Speeds**. Pings repeat until you empty your sacks by default; **Repeat Fuel Alert Until** can instead stop them when you open a minion's menu, or send the alert once only; **Fuel Alert Only When All Fuel Expires** alerts only once all queued fuel has run out.

### Inventory and GUI

| Command | Description |
|---|---|
| `/it favouritegui save\|view\|delete <name>` | Manage saved container snapshots |
| `/it favouritegui toggle` | Enable/disable container snapshot tracking |
| `/it showtooltips` | Toggle hidden tooltip visibility |
| `/it players` | Open the player list GUI (add/edit/delete/party/invite) |
| `/it ghost` | Client-side block removal tool |
| `/it copyskin` | Copy the skin texture of the targeted player head to the clipboard (reads from the local cache) |

### Inspecting and highlighting

| Command | Description |
|---|---|
| `/it waila` | Inspect the block or entity you're aiming at, including untargetable entities and anything out of reach within the configured range. Can also be bound to a key in the WAILA settings |
| `/it highlight` · `/it highlights` | Open the Highlights GUI |
| `/it highlight add <target> [color] [partial] [minsize] [hitbox] [zerohp]` | Add a highlight entry (see [Highlights](#highlights) for targets and worn-item filters). `partial` matches IDs and names by "contains" (e.g. `/it highlight add entity:ca partial`), `minsize` gives hitbox-less entities a 1-block box, `hitbox` outlines the target while you aim at it, `zerohp` keeps highlighting entities at 0 HP. Using them on an existing entry turns them on for it |
| `/it highlight remove <target>` | Remove a highlight entry by target |

### Garden and Safari

| Command | Description |
|---|---|
| `/it critters` | Open the Critter Safari widget mover (drag the widget to reposition it) |
| `!missing` *(in chat)* | Reply in party chat with the uncaught Critter Safari creatures grouped by biome |
| `/it blueprint copy` | Preview the greenhouse area of the Garden plot you stand in: a frame around it and a box for every crop (block and armor stand, with what the stands wear and hold) that would be copied. The soil under them is copied too |
| `/it blueprint save [name]\|addboard\|cancel` | Save what the preview shows as a new blueprint, add it to the selected blueprint as another plot's board, or stop the preview |
| `/it blueprint list\|select <name>\|delete <name>` | List, switch between and delete copied blueprints |
| `/it blueprint gui` | Open the blueprint list: select or delete layouts, copy a shareable import code, or import one from the clipboard |
| `/it blueprint export [name]\|import` | Copy the import code of the selected (or named) blueprint, or import the blueprint whose code is on the clipboard |
| `/it blueprint board <n>` | Use board `n` of a multi-board layout for the plot you are standing in |
| `/it blueprint rotate [left\|right]\|mirror\|align` | Turn or mirror the blueprint; `align` picks the direction that best fits what you have already built |
| `/it blueprint toggle\|status` | Switch the overlay on or off, or check why it isn't showing (Garden, plot and greenhouse detection) |

### Profit calculators

| Command | Description |
|---|---|
| `/it agingItems` | Compare profit/hour for all configured aging items using Bazaar prices |
| `/it agingItems add <agingId> <agedId>` | Add a custom aging item pair by SkyBlock IDs |
| `/it agingItems remove <agingId>` | Remove an aging item pair |
| `/it agingItems list` | List all configured aging item pairs |
| `/it cookieProfit` | Compare profit/bit for spending cookie bits (Kismet, Magma Bucket, Plasma Bucket) |
| `/it huntrapProfit` | Rank Huntrap locations by estimated shard profit/hour (5 traps) using Bazaar prices; hover a shard for the full calculation |
| `/it huntrapEditor` | Open the Huntrap data editor (same as **Edit Huntrap Data** in Profit Calculators > Huntrap Profit) |

### Accounts and skins

| Command | Description |
|---|---|
| `/it account` | Open the accounts screen: log in through Microsoft, switch between saved accounts and renew the login in use without disconnecting |
| `/it skin` | Open the skin and cape screen |
| `/it skin paste` · `/it skin pasteslim` | Set your skin from the clipboard (classic / slim) |
| `/it skin hash <hash>` | Set your skin from a texture hash |
| `/it skin reset` | Restore the default skin |
| `/it skin save <name>` · `/it skin use <name>` | Save the skin the account has now (image, model and cape), and apply a saved one later |

### Diagnostics

| Command | Description |
|---|---|
| `/it guilog [start\|stop\|status\|note <text>]` | Record a diagnostic log of container GUI activity to `config/IslandTime/gui-debug/` while it runs ([details](#gui-debug-log)) |
| `/it experimentlog [start\|stop\|status\|note <text>]` | Arm a recording of the next Chronomatron, Ultrasequencer or Superpairs game you open, including what the Experiments solver made of the board and of each click ([details](#gui-debug-log)) |
| `/it wifi [on\|off\|toggle\|status]` | Freeze the connection like switching wifi off (nothing is sent or received, nothing is lost; it all goes through in order when you switch it back on). `off` freezes, `on` releases. Keybind, auto unpause, a chat trigger and freeze-after-command are in the **Wifi Pause** category. After about 30 seconds frozen the game times out, as on real wifi |
| `/it disconnectdebug [start\|stop\|status\|note <text>]` | Record how the connection behaves while you switch your real wifi off and on (traffic per second, gaps and bursts, keep-alives, timeouts, disconnect reason) to `config/IslandTime/disconnect-debug/`. Run `/it wifi` with it on to compare the two. Chat is not recorded |
| `/it altarlog [start\|stop\|status\|note <text>]` | Passively record Draconic Altar sacrifice results (only chat lines about the altar and its rewards, with millisecond timestamps) to `config/IslandTime/altar-log/` so the roll pattern can be analysed. Sends one ping request per sacrifice to record the real latency; nothing is predicted |
| `/it ping` | Measure your real round-trip time to the server with a single ping request. Hypixel's tab-list latency is not a measurement of the connection, so the restart alert uses this instead |
| `/it lag` | Move and resize the "No packets received for X.Xs" warning that appears when nothing has arrived from the server for a while. When it shows (default 2 seconds), its position and its size are in the **Connection Warning** category |
| `/it minionid` | With a minion's GUI open, show how that minion is being identified and what each upgrade slot contains, including why an upgrade's uuid was rejected |
| `/it fueltime debug` | Inject a fake day record and attempt a save |
| `/it composter debug` | Copy the tab list lines and the last Composter menu contents to the clipboard, for when the composter is not found |

---

## 🗂️ Configuration & data files

All settings are in the settings GUI (`/it`). Settings are saved in the `config` folder as `islandtime*.txt` files (and `fuel_days.json` for the Fuel Day Tracker).

> ⚠️ **Never share these files publicly.** They contain your Discord webhook URL.

| File (in `config/IslandTime` unless noted) | What it holds |
|---|---|
| `islandtime*.txt` (in `config`) | Settings |
| `fuel_days.json` etc. | Fuel Day Tracker history, one file per [data set](#fuel-data-sets) |
| `fuel_datasets.json` | Which data set is in use |
| `minion_identities.json` | Which permanent upgrade uuid belongs to which tracked minion |
| `greenhouse_blueprints.json` | Greenhouse blueprints |
| `huntrap_locations.json` | Edited Huntrap data (replaces the built-in data once it exists) |
| `accounts.dat`, `accounts.key` | Saved Microsoft logins (see [Accounts](#accounts)) |
| `saved_skins.json`, `skins/` | Saved skins |
| `gui-debug/` | [GUI debug logs](#gui-debug-log) |

### Fuel data sets

The Fuel Day Tracker keeps its history in **data sets**, each in its own file in `config/IslandTime`.

- There are always two built-in ones: **Main** (`fuel_days.json`, your real data) and **Debug** (`fuel_days_test.json`, what the old "Use Test Data File" toggle switched to). Any you create are stored as `fuel_days_set_<id>.json`.
- Open the list with the **Open Data Sets** button in the Fuel Cycles config category, the **Data Sets** button in the Fuel Day Tracker, or `/it datasets`.
- In the list:
  - **+ New Data Set** creates an empty one (optionally using it right away).
  - **View** browses a set in the Fuel Day Tracker. It is read-only and doesn't change what is being used. A set that is only being viewed shows a banner saying so, with a **Use This Data Set** button at the top.
  - **Rename** gives a set another name (the built-in ones too; only the name changes, not its file).
  - **Use** makes it the set that new fuel is recorded into.
  - A custom set that isn't in use can be deleted (click the X twice).
- The set in use is saved in `config/IslandTime/fuel_datasets.json` and is the one shown the next time you start the game.
- Switching saves the current set first and keeps its own backups. An older install that had the test file switched on starts on the Debug set.
- Going back and forth between a set's day view (**View**) and the Data Sets list replaces the open screen rather than stacking them, so Esc always closes straight back to wherever you first opened either of them (the game, if that was a command or the config).

### Minion identities

`config/IslandTime/minion_identities.json` records which permanent upgrade uuid belongs to which tracked minion. It is shared by all fuel data sets and written automatically the first time each minion's GUI is opened. Deleting it only costs the mod its memory of past minion identities, which it rebuilds as each minion is opened again.

It holds one record per minion (its canonical id, name, position, and the upgrade uuids that resolve to it), with the armor-stand equipment string shared in an `armorTypes` table at the top rather than repeated on every entry. Files written by earlier versions used a flat alias list; those are detected and converted automatically on the next launch, with nothing lost.

### `fuel_days.json` layout

Each minion's fuel state is one record in a `minions` list (its key, name, position, fuel expiry and queued units), and each day lists the short refs (`m1`, `m2`, ...) of the minions counted toward it rather than repeating their full keys.

Earlier versions stored this as three separate maps keyed by the full minion key, which repeated each key (up to ~210 characters for a coordinate-based one) hundreds of times at the top of the file. Both layouts load, so existing saves, test files and older backups are read unchanged and are rewritten in the new layout on the next save.

---

<a id="gui-debug-log"></a>

## 🩺 GUI debug log

Two commands write a log of what happens in container GUIs, to `config/IslandTime/gui-debug/gui-debug-<date>-<time>.log`. Both are off by default and cost nothing while off. Chat is not recorded.

| Command | Use it for |
|---|---|
| `/it guilog start` … `stop` | Everything in container GUIs (minion menus, the Bazaar, chests...). It exists to pin down fuel counting bugs (a fuel counted twice, or not at all) by showing, in order, what you did, what the game predicted and what the server answered. It also ends on disconnect or when the file reaches 64 MB |
| `/it experimentlog` | The next Chronomatron, Ultrasequencer or Superpairs game you open. It waits for the game to open, records it, and saves the file when you leave the experiment screens (or on `/it experimentlog stop`) |

Use `note <text>` with either command to mark a moment ("closed this one instantly", or the round it went wrong on) so it can be found in the file, and `status` to see whether it is running.

### What `/it experimentlog` adds

On top of the slot changes, packets and clicks, it writes `TRACKER SOLVER` lines whenever they change:

- the status and round items the solver read, and the lit pads or numbers it saw;
- the sequence it believed (`?` for a note it missed) and its progress;
- for each click, the item clicked, whether it matched the sequence and whether it was dropped.

Comparing them with the packets shows whether a note was never sent, sent and missed, or misread.

<details>
<summary><b>Log format</b></summary>

<br>

Every line is `time +msSinceStart tTickNumber TYPE details`, flushed straight to the file.

| Type | What it records |
|---|---|
| `OPEN`, `OPEN_SLOT`, `SLOT`, `CURSOR`, `STATE`, `CLOSE` | The menu as it opens (every non-empty slot), every change to a slot or to the item on the mouse between ticks (old → new), changes of the menu's state id, and the moment it closes (a change made in the same tick as the close is included) |
| `CLICK_RAW`, `KEY` | Mouse presses and key presses in the GUI, with the hovered slot and item, before the game acts on them |
| `CLICK_SENT`, `CLICK_PREDICTED` | The click the game sends to the server, then what the client predicted it would do before the server answered |
| `PACKET_IN`, `PACKET_DONE` | Each container packet from the server (slot, whole-menu contents, cursor item, close, open) with all its fields, just before and just after the client applies it. Each shows the client's state, which is how an answer that arrives after the GUI was closed shows up |
| `MINION_CLICK` | An armor stand being right-clicked, which is how a minion GUI is attributed to a physical minion |
| `TRACKER` | Every decision the minion fuel tracker makes: which minion it is tracking, when the baseline is locked, when it is waiting for the cursor to clear or the slot to settle, what it compared (the fuel's Time Remaining in days, or its stack count when it has none), a placement it saw in flight, what it counted, the chat message it sent, and why nothing was counted when the GUI closed. Lines starting `TRACKER SOLVER` come from the Experiments solver |

**Items** are written as `count "name" fp=<fingerprint> sbId=<SkyBlock id> uuid=<item uuid>`. The first time a fingerprint appears, an `ITEMDEF` line just before it holds that item's full data: name, lore and every item component as SNBT. The fingerprint covers the count, so two lines with the same `fp` are the same item, uuid included, and the same item at another count has another `fp`.

The end of the file counts the lines of each type, which shows which hooks never fired.

</details>

### Sharing a log

Chat is not recorded and the log holds no account name, but item data can include whatever the item carries (a Hypixel item uuid, or a player name on some items), so **look through it before sharing it**. To share it, copy the file into the repository (e.g. a `debug-logs` folder) and push it.
