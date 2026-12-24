# Kweebec Nightmare

A standalone co-op horror minigame for Hytale, set in a Void-blighted Emerald Grove at perpetual midnight where the gentle Kweebec tree-folk have been twisted into something that hunts. You play **Relight & Escape**, a chase in its own instanced world: relight the corrupted grove-shrines to open the Heartwood Gate before the **Blighted Kweebec** runs you down.

1-4 player co-op, or solo against the AI.

> **Status: 1.4.0 is the current public build, the Update 8 release, which no longer needs Perfect Utils; a server still on Update 7 stays on 1.3.1.** The Chase round ("Relight & Escape") is complete: the Warden fights three phases on the game's own boss bar, the hunters arrive on a schedule and the Heartwood Gate opens on the killing blow, all of it on the game's encounter scripts through Ziggfreed's CommonLib 3.0.0 or newer. The top-down survival mode is next. See [patch notes](patch-notes/) for what is live.

## The chase loop (Relight & Escape)

1. **Nightfall** - spawn into a dim grove, scout, and claim a hiding spot (hollow logs and bushes hide tree-folk well).
2. **The ritual** - relight the grove-shrines. Each is a hold-in-place ritual that pins you in place and makes noise the hunter can hear. The longer the night runs and the more shrines you light, the faster and darker it gets.
3. **The escape** - the final shrine opens the Heartwood Gate and sounds an alarm that locks the hunter onto the nearest sapling. Beyond the gate is the Heartwood platform: the party must gather on it and HOLD it together until extraction completes, and the timer resets if anyone is dragged off. How many of you have to make it depends on the difficulty (the survivors still on their feet, or on the hardest night the whole party rescued and assembled).

Caught saplings are cocooned in roots and can be cut free by a teammate. Plays solo (one survivor, one AI hunter) or co-op for up to four.

**Glowing mushrooms** scattered through the grove (and stashed in the deep crypt) can be gathered and thrown, each bursting differently: stun a hunter, knock it flying, slow it to a slog, or blast it for real damage. When the corrupted Warden rises, damage-bursting mushrooms keep sprouting around it so you can wear the boss down.

Two achievements give you a title each. No Light to Follow asks you to win a round on Hardcore and gives "the Unbroken". The Warden Falls gives "Wardenbane" to everyone who took a real part in the fight that brought down the Blight Warden. Both sit in your achievement book under Kweebec Nightmare, and an earned title goes straight into the title picker.

## Standalone, with optional MMO Skill Tree integration

Kweebec Nightmare runs the minigame on its own; [MMO Skill Tree](https://www.curseforge.com/hytale/mods/mmo-skill-tree) is **optional**. Installed alongside it, surviving a night feeds your skill progression (quest, achievement, and reward hooks, and thrown glow-mushrooms train the Artillery skill); without it, the minigame grants its own self-contained rewards. That dependency is declared optional, so the jar loads either way.

## Install

Drop `KweebecNightmare-<version>.jar` into your server `Mods/` folder, along with its one required companion mod, **Ziggfreed's CommonLib** (3.0.0 or newer, which the server loads first). Requires a Hytale Update 8 (0.8.x) server; this build won't load on Update 7.

In a singleplayer world that already exists, tick both jars in that world's Mods tab; Hytale leaves a
newly added mod off there, and a dedicated server does not need the step.

## Build from source

```powershell
.\build.ps1                  # build the jar, install it if a Mods folder is known
.\build.ps1 -Install:$false  # build only
```
Java 25. The Hytale server jar path is configured in `gradle.properties`. Set `HYTALE_MODS_DIR` once to auto-install on build. See [CLAUDE.md](CLAUDE.md) for the developer guide.

## Roadmap

- **Last Light Till Dawn** (planned, not in the mod yet) - a top-down survival mode: hold a heart-sapling against waves of corrupted Kweebec until dawn.
