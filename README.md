# Litematica Printer — Hana

**English** | [简体中文](README.zh-CN.md)

[![GitHub Actions](https://github.com/Yur1Ca/litematica-printer/actions/workflows/build.yml/badge.svg)](https://github.com/Yur1Ca/litematica-printer/actions/workflows/build.yml)
[![Modrinth](https://img.shields.io/modrinth/dt/nriQwbvD?logo=modrinth&label=Modrinth)](https://modrinth.com/mod/litematica-printer-hana)
[![GitHub release](https://img.shields.io/github/v/release/Yur1Ca/litematica-printer?include_prereleases&label=GitHub)](https://github.com/Yur1Ca/litematica-printer/releases)
[![License](https://img.shields.io/github/license/Yur1Ca/litematica-printer)](LICENSE.md)

Litematica Printer — Hana is a client-side Fabric mod that adds automated schematic building to Litematica. It restores a schematic by placing the correct blocks around the player and also provides filling, fluid removal, mining, bedrock breaking, inventory assistance, and related utilities.

This repository is an independently maintained continuation of earlier Litematica Printer forks, with a rewritten bedrock-breaking workflow, scanner and iterator improvements, and additional building features.

## Download and release channels

- [Modrinth](https://modrinth.com/mod/litematica-printer-hana) provides the multi-version Wrapper JAR and is recommended when launcher or Mod Menu update detection is desired.
- [GitHub Releases](https://github.com/Yur1Ca/litematica-printer/releases) also provides standalone JARs for individual Minecraft versions.
- Automated `devXXX` builds are published as **Alpha** versions.
- Manual runs of the `release` workflow on `master` publish **Beta** versions to GitHub Releases and Modrinth.
- There is currently no stable release channel.

## Supported Minecraft versions

The `master` branch supports the following Minecraft versions.

- 1.21.11
- 26.1.x
- 26.2
- 26.3

The [`old` branch](https://github.com/Yur1Ca/litematica-printer/tree/old) preserves the complete project snapshot from before this split, including its earlier Minecraft version support. It is archived and no longer maintained; automatic builds and development publishing only run for `master`. Historical validation reports describe the version matrix at the time they were written.

## Requirements

Required:

- [Fabric Loader](https://fabricmc.net/)
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [MaLiLib](https://modrinth.com/mod/malilib)
- [Litematica](https://modrinth.com/mod/litematica)

Optional integrations:

- [Tweakeroo](https://modrinth.com/mod/tweakeroo)
- [Quick Shulker](https://github.com/MoRanpcy/quickshulker)
- [Take It Out](https://modrinth.com/mod/takeitout), where a compatible version is available
- [Neko-Carpet-Addition](https://github.com/YoshinoShizuka/Neko-Carpet-Addition), for server-side Void Warehouse integration with a matching server version

Dependency versions must match the Minecraft version being launched.

## Features

### Printing and performance

- Player-centered placement ordered by distance.
- Scanner caching and time-budgeted iteration for large schematic areas.
- Packet-based placement for faster operation without client-side ghost blocks.
- Placement progress and missing-material HUDs.
- Server-lag and round-trip-time safeguards for mixed-material printing.
- Safer handling for directional and state-sensitive blocks.

### Building tools

- Fill within the active schematic or selection area.
- Drain water and lava source blocks.
- Mine blocks within the selected area.
- Independent handling of extra blocks and wrong-state blocks.
- Bedrock-breaking mode with an allowlist.
- Waterlogged block placement and ice-breaking water placement.
- Replacement of dead coral in the schematic using live coral.

### Inventory integrations

- Bind **Sync Containers**, select an empty main-hand slot, point at a template chest, barrel, shulker box, hopper, dispenser, dropper or crafter, then press the hotkey. Container sync runs independently of the master work switch. It fills the template slots in batches in the background, keeping the world view open. It processes containers of the same type and capacity within the Litematica area selection. Double chests count as one container. Move within normal interaction range of each target.
- Crafters synchronize items only, preserving each target's disabled slots. A template item that conflicts with a disabled target slot pauses the task. The recipe result preview is excluded.
- Materials come from your inventory and surplus returns there. Missing items or storage space pauses the task. Press the hotkey to retry after resolving it. Press it while running to cancel once the current transfer settles. Main hand, armor, offhand and protected hotbar slots are excluded. Remote retrieval integrations are not required.
- If the server forcibly closes a container during transfer, synchronization waits for a full inventory confirmation before pausing. The server handles the carried stack; vanilla may drop items that cannot fit in your inventory.

- Quick Shulker material retrieval and ordered return.
- Take It Out can handle manual pick-block and Easy Place through its own supported inputs when Printer's enabled material sources have no item.
- Void Warehouse: retrieve missing materials from the server warehouse and optionally include its stock in the material list's available counts. The server needs a matching version of [Neko-Carpet-Addition](https://github.com/YoshinoShizuka/Neko-Carpet-Addition), with both the `voidWarehouse` and `voidWarehouseRestock` Carpet rules enabled.
- Void Warehouse leftovers: restocking hands out whole stacks, so unused remainders are returned to the warehouse in bulk - once printing stops, and while printing whenever 3 or fewer inventory slots are free. Only items the warehouse actually supplied are returned; your own stacks are never touched.
- Void Warehouse direct placement: in survival mode, ordinary block placements prefer stock held by the server warehouse. The server reserves one item for vanilla placement, without sending a stack through your inventory; carried materials remain available. Cancelled or failed attempts normally refund it. If a third-party hook throws after placement starts and the outcome is uncertain, that one item is charged conservatively. Requires a matching Neko-Carpet-Addition server with `voidWarehouse`, `voidWarehouseRestock` and the new `voidWarehouseDirectPlace` rule enabled. The new server rule defaults to `false`.
- With Easy Place enabled, precise warehouse placement uses server-side Servux to preserve supported facing and block-state properties, respecting its Easy Place settings and permissions. Update both the printer and Neko-Carpet-Addition to matching versions with this support (R2), and install Servux on the server; no additional client dependency is needed. Older servers or servers without Servux keep the usual precise placement and restock path. Easy Place can stay enabled throughout.
- Buckets, tools, repeated clicks and specialized block items such as doors, beds and signs keep the usual placement and restock path. Unsupported servers, empty warehouse candidates and rejected direct clicks also fall back to that path. Direct placement uses server-confirmed block updates; material list stock snapshots are never used to authorize consumption. Server rules are renegotiated every 5 seconds.
- Enable `voidWarehouseRestock`, `voidWarehouseDirectPlace`, `voidWarehouseMaterialList` and `voidWarehouseReturn` in the printer settings as needed. All four client options are disabled by default. Direct placement has its own client switch; the separate restock switch controls inventory restocking during fallback.
- Material switching safeguards intended to prevent placement with the previous hotbar item.

The printer also contains special placement logic for many vanilla blocks, including stairs, doors, trapdoors, hoppers, chests, levers, redstone wire, vines, hanging plants, grindstones, crafters, flower clusters, and other directional blocks.

## Basic usage

1. Load a schematic in the world with Litematica.
2. Move within interaction range of the schematic blocks.
3. Press `Caps Lock` to enable the printer.
4. Adjust printer settings in the configuration screen when required by the server.

Most options include tooltips in the configuration interface. There is not yet an official full tutorial.

## Known unsupported content

Some content cannot currently be printed reliably and may be skipped or placed with an incorrect state:

- Skulls, signs, banners, and other blocks with unusually complex state or data handling.
- Cauldrons containing fluids.
- Entities such as item frames, armor stands, and paintings.
- Non-vanilla content unless it is explicitly supported.

If a vanilla block is placed incorrectly even at a conservative work interval, submit a [block support report](https://github.com/Yur1Ca/litematica-printer/issues/new/choose).

## Troubleshooting

### The printer does not work after being enabled

- Some anti-cheat systems reject the printer's silent rotation or placement interaction.
- A very short work interval can exceed a server's placement-rate limit. Increase the interval or try packet-based printing when the server supports it.
- Account or session state can occasionally interfere with interaction packets. Reconnecting the account or server may help.

### Blocks are placed with the wrong state

- Server anti-cheat or high latency may prevent the simulated rotation from being accepted.
- The work interval may be too short for the server to acknowledge material switching and placement.
- The block may require placement logic that is not implemented yet. Please include its block ID, target state, Minecraft version, printer version, and a reproducible example in the issue.

### Quick Shulker does not work

- The server must support opening shulker boxes from the inventory for the selected integration mode.
- The configured mode must match the mod or server behavior actually available.
- Litematica's `pickBlockableSlots` must contain usable hotbar slots and should not be filled entirely with shulker boxes.

![Recommended pick-block slots](预设位置.png)

### Client debug logging

1. In your launcher's **JVM arguments** for this Minecraft instance, add `-Dprint.debug=true` and restart the game.
2. Reproduce the issue and note what you were doing and the approximate time.
3. Before starting the game again, attach the instance's `logs/latest.log` to your report. Search for `[PrinterDebug] client started` to check that logging was enabled. Other `[PrinterDebug]` entries show why work paused, which source supplied materials, and what happened during placement, mining or container transfers.

Logging is off by default. Repeated events of the same kind are sampled, so a log line can represent one of many placements or tool changes. To turn logging off, remove the argument and restart. If you still use an older debug flag, set `-Dprint.debug=false` and restart to override it.

## Support and contributing

- Use [GitHub Discussions](https://github.com/Yur1Ca/litematica-printer/discussions) for installation help, configuration questions, compatibility discussions, and general feedback.
- Use [GitHub Issues](https://github.com/Yur1Ca/litematica-printer/issues/new/choose) only for reproducible bugs, block support problems, and concrete feature requests.
- Search existing Issues and Discussions before opening a new report.
- Keep one independently reproducible problem per Issue and attach `latest.log`, crash reports, screenshots, or short recordings where relevant.

## Building

JDK 25 is required. Build all supported Minecraft targets and the Wrapper with:

```bash
./gradlew :fabricWrapper:build
```

Build outputs:

- Multi-version Wrapper: `fabricWrapper/build/libs/`
- Standalone version JARs: `fabricWrapper/build/libs/jars/`

The first build downloads Minecraft and mod dependencies and may require a working connection to their Maven repositories.

Push builds on `master` compile and package all supported versions, but run tests only for the main development version in `versions/mainProject` (currently `26.1`). Pull requests keep the full test matrix. Manual runs of the `build` workflow default to `full`, with `main` also available. The local build command above still runs all checks. Runs of the `build` workflow upload a `gradle-profile` artifact with task timings; compare it with the Actions step timings to distinguish cache restoration from compilation and tests.

For a Beta release, run the `release` workflow from `master` and provide `target_release_tag`. It builds the complete Wrapper with all checks, uploads the Wrapper and all four standalone JARs to the specified GitHub Release, and publishes the Wrapper to Modrinth. There is no separate legacy version set on `master`.

## Acknowledgements

- [bunny_i](https://github.com/bunnyi116) for broad support and contributions to the project.
- [aleksilassila/litematica-printer](https://github.com/aleksilassila/litematica-printer) for the original project.
- [zhaixianyu/litematica-printer](https://github.com/zhaixianyu/litematica-printer) for earlier fixes and features.
- [MoRanpcy/quickshulker](https://github.com/MoRanpcy/quickshulker) for Quick Shulker integration.
- [bunnyi116/fabric-bedrock-miner](https://github.com/bunnyi116/fabric-bedrock-miner) for the bedrock-breaking foundation.
- Everyone who tests, reports issues, contributes code, or supports the project.

## License

This project is licensed under the [GNU Affero General Public License v3.0](LICENSE.md).
