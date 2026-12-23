# Litematica Printer — Hana

**English** | [简体中文](README.zh-CN.md)

[![Modrinth](https://img.shields.io/modrinth/dt/nriQwbvD?logo=modrinth&label=Modrinth)](https://modrinth.com/mod/litematica-printer-hana)
[![License](https://img.shields.io/github/license/Yur1Ca/litematica-printer)](LICENSE.md)

**Litematica Printer — Hana** is a client-side Fabric mod for Litematica. Load a schematic, gather the materials, and walk through your build. The printer places blocks within reach to match the schematic.

The Workbench also lets you switch to mining, filling, covering, fluid removal, or bedrock breaking. For larger builds, use the material list to check what you need and restock from shulker boxes or a server's Void Warehouse.

This independently maintained fork builds on earlier Litematica Printer projects. It includes a rewritten bedrock-breaking workflow and ongoing improvements to schematic scanning and block placement.

## Download and installation

- [Modrinth](https://modrinth.com/mod/litematica-printer-hana) offers the universal JAR. Use it for installation and updates through your launcher.
- [GitHub Releases](https://github.com/Yur1Ca/litematica-printer/releases) offers both the universal JAR and standalone JARs for specific Minecraft versions. Releases use numbered `RC` tags.

For manual installation, place one printer JAR and the required dependencies listed below in your instance's `mods` folder. Choose either the universal JAR or the standalone JAR for your Minecraft version.

## Supported Minecraft versions

The `master` branch supports the following Minecraft versions on **Fabric**. Check the compatibility list for the release you download.

- 1.21.11
- 26.1, 26.1.1, 26.1.2
- 26.2
- 26.3
- 26.4, 26.4.1

Need support for another Minecraft version? Open a feature request (功能建议) in [GitHub Issues](https://github.com/Yur1Ca/litematica-printer/issues/new/choose) and include the Minecraft version you need. **We're currently considering requests for Fabric only. Ports to Forge, NeoForge, and other mod loaders are outside our current plans.**

The archived [`old` branch](https://github.com/Yur1Ca/litematica-printer/tree/old) preserves the code for earlier versions and is no longer maintained.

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

## Quick start

1. Load a schematic in Litematica and gather the materials you need.
2. Press the default shortcut `Z + Y` to open settings. On the **Workbench**, select **Single Mode** and **Printing**.
3. Move close to the schematic and press `Caps Lock` to start. Walk through the build to bring more blocks within reach.
4. Press `Caps Lock` again to stop.

Use the **Workbench** to choose what runs. In **Single Mode**, click a task to switch to it. In **Multi Mode**, toggle each task independently. Use the sidebar to adjust settings for each task. On narrow screens, a drop-down menu replaces the sidebar.

Search by name or pinyin at the top of the screen, or select **All settings** in the lower left. Hover over an option to read its description.

## Features

### Printing and performance

- Player-centered placement ordered by distance.
- Scanner caching and time-budgeted iteration for large schematic areas.
- Packet-based placement for faster operation without client-side ghost blocks.
- Placement progress and missing-material HUDs.
- Server-lag and round-trip-time safeguards for mixed-material printing.
- Safer handling for directional and state-sensitive blocks.
- Before starting or resuming a queued block removal, the printer checks the schematic and the world again. If another player has already fixed the block, the printer cancels that removal.

### Building tools

- Fill within the active schematic or selection area.
- Drain water and lava source blocks.
- Mine blocks within the selected area.
- Use Covering mode to spawn-proof surfaces in the selected area.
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
- Use [GitHub Issues](https://github.com/Yur1Ca/litematica-printer/issues/new/choose) for reproducible bugs, block support problems, feature requests, and requests for additional Minecraft versions on Fabric.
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

GitHub Actions builds the mod when its source changes on `master`. Pushes and pull requests produce build artifacts only. When a maintainer publishes a numbered RC on GitHub, the workflow attaches the universal and standalone JARs to the release. The workflow also publishes the universal JAR to Modrinth unless the release is marked as a pre-release.

## Contributors and acknowledgements

- [@kripypastishka](https://github.com/kripypastishka) improved leaf placement, bucket use, and Nether portal ignition. They also added safeguards against breaking blocks that players have already fixed, optimized the scan retry queue, and completed the Russian translation.
- [bunny_i](https://github.com/bunnyi116) provided extensive support and contributed to the project.

Thanks to the following projects for the foundations and integrations used in this mod.

- [aleksilassila/litematica-printer](https://github.com/aleksilassila/litematica-printer) for the original project.
- [zhaixianyu/litematica-printer](https://github.com/zhaixianyu/litematica-printer) for earlier fixes and features.
- [MoRanpcy/quickshulker](https://github.com/MoRanpcy/quickshulker) for Quick Shulker integration.
- [bunnyi116/fabric-bedrock-miner](https://github.com/bunnyi116/fabric-bedrock-miner) for the bedrock-breaking foundation.

Thank you to everyone who tests the mod, reports issues, contributes code, or supports the project.

## License

This project is licensed under the [GNU Affero General Public License v3.0](LICENSE.md).
