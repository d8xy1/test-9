# Combat+TPA+Ranks (Paper 1.21.11, Java 21)

## Build
Requires JDK 21, Maven 3.9+ and internet access for the first build.

    cd CombatTPARanks
    mvn clean package

Copy `target/CombatTPARanks-1.0.0.jar` into `plugins/` next to LuckPerms (5.4+), then restart.

## Status
This update has only had a syntax check. It has not been compiled or run here.

## Differences from the request
- Plugin name is CombatTPARanks: `+` is not legal in a plugin name.
- A chest window has at most 54 slots, so 54 storage slots plus buttons is impossible.
  Pages turn by clicking OUTSIDE the window with an empty cursor (left = next, right = previous).
  `/ec 3` and `/extrainventory 2` also work.
- Paper 1.21.11 has no lunge event. The first lunge is detected from its hunger cost, then the Lunge
  enchantment is removed from carried spears for 20s and restored (level stored on the item).
- Riptide is client-side, so it is blocked with a trident item cooldown. This also stops
  throwing other tridents for those 20s.
- Commands are registered in code, not plugin.yml. Vanilla enchant is still `/minecraft:enchant`.

## Choices you may want to change
- Downgraded players: oldest homes stay usable. Unranked players who had a rank see the first
  27 slots of page 1.
- Locked extra-inventory items still drop on death (`combat.drop-locked-extra-on-death`).
- A combat logger who was never hit is credited to the last player they hit.
- Aliases defined in commands.yml, or subcommand aliases such as `/team h`, must be added to
  `combat.blocked-commands`.
- Ranks are shown with scoreboard teams; other nametag or scoreboard plugins can override them.

## Test before going live (use a copy of your world)
1. `mvn clean package` succeeds; plugin enables with no errors.
2. Migration: fill a vanilla ender chest, give a rank, check `/ec` page 1.
3. Lunge in combat: second jab must not dash, also after switching spears; enchant returns after 20s.
4. Riptide in combat: cannot charge again, also with a second trident.
5. Combat logout: items and extra inventory drop, one broadcast, player is dead on rejoin.
6. Restart during combat: nobody dies.
7. `/enchant`: bottom option costs 30, result includes the hovered enchantment, lapis and XP are taken.
8. Pearls: throw (not consumed) and trigger an old stasis chamber.
9. Die and disconnect with each menu open; count items. Kill the server process after moving items.
10. `/lp user X parent add plus`: tag, tab order and perks update at once.

## Staff ranks
owner, developer, manager, admin, srmod, mod (above the other ranks in the tab list).
LuckPerms groups use the same names.
helper is a tag with no perks. Players with no rank show as MEMBER.
