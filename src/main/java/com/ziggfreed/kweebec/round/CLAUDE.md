# round/

- `RoundService` is the single mutating authority; `resolve` is idempotent through `RoundInstance.claimResolution`.
- `RoundStateMachine` polls at 1 Hz off-thread and hops through `world.execute`; five consecutive throwing ticks force-abort the round.
- Consume `spawnInstance` through `whenComplete`, never `.join()` on a world thread. `removeWorld` self-joins, so it runs on a dedicated daemon (`removeWorldOffThread`).
- Each member captures their own return transform. A win full-heals, in the step that gives the stats back.
- `RoundInventoryGuard` takes and gives what a round borrows: the inventory (unless `InventoryMode.KEEP`) and, in every mode, how full each stat stood (zc's `StatShareStore`), both on disk before the strip. `RoundService` alone says when: every way out ends in its `giveBack`, gear first and the stats a second later, because a maximum follows its gear on the entity's next stat pass and the engine never raises a value with it.
- Give nothing back on a round's ground (`isRoundGround`, by instance name): that world saves no player. A player who drops out without walking out goes through `RoundService.dropMember`, never `markLeft` and `unbindPlayer` by hand, and one found at home by `PlayerReady` is dropped from the round still counting them.
- A new mode registers a `RoundMode` in `ModeRegistry` at setup; `startRound` refuses an unregistered mode.
