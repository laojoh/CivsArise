# CivsArise

CivsArise is a Minecraft 1.21.1 NeoForge mod about exploring and conquering naturally generated civilizations with friends.

## Planned direction

- Explore and conquer naturally generated civilizations that become stronger farther from world origin.
- Build seven civilization tiers, with distinct settlement populations and military equipment.
- Add player-recruited NPCs and multiplayer-safe ownership.
- Allow eligible AI civilizations to launch raids, with warnings as armies approach.
- Keep Create compatibility optional for the core mod.

## First prototype

Use `/civs tier` in the Overworld to inspect the estimated civilization tier at your current position. Tiers rise with distance from `(0, 0)`. Each 5,000-block band blends into the next tier using a stable location-and-seed roll. These distances are tuning values for the prototype.

## Development

Use JDK 21 and Gradle with the NeoForge 1.21.1 project configuration. Run `gradle build` to compile and `gradle runClient` to launch a development client.
