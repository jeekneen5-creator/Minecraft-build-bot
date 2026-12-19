# Sleek Client

A Fabric client mod for **Minecraft 26.3** (Java 25, Fabric Loader 0.20.1+) implementing a human-like survival schematic builder with native A* navigation, bamboo scaffolding, automated chest restocking, underground excavation, and a customizable overlay UI.

## Requirements

- **JDK 25** (configured via `JAVA_HOME` or your IDE/Gradle toolchain)
- **Minecraft 26.3** with Fabric Loader `>=0.20.1` and Fabric API

## Build & Test

```bash
./gradlew test build
```

Compiled mod jars are written to `build/libs/`. On Linux/macOS, ensure `./gradlew` is executable (`chmod +x ./gradlew`).

## Controls

| Key | Action |
| --- | --- |
| `Right Shift` | Open / close the Sleek dashboard |
| `P` | Pause / resume active building or digging |
| `G` | Open radial quick-action menu |

## Architecture Overview

- `com.sleek.human` — Look trajectories (`HumanLookController`), timing/personality engine (`HumanRhythmEngine`), hotbar switching (`HumanHotbarController`), container cursor motion (`GuiCursorMotion`), navigation (`HumanNavigator`), building (`HumanPlacer`), scaffolding (`ScaffoldController`), excavation (`AutoDigController`), water clutches, ender-pearl escape, and XP bottle repair.
- `com.sleek.human.core` — Pure, Minecraft-independent math (`RhythmMath`, `LookTrajectoryMath`) covered by JUnit 5 tests.
- `com.sleek.blueprint` — `.litematic`, Sponge `.schem`, and vanilla `.nbt` parsing, placement management, and material tracking.
- `com.sleek.survival` — Chest discovery, shopping lists, tool selection, and restocking (`SurvivalSupplyManager`).
- `com.sleek.conformance` — Single-click arbitration (`ClickArbiter`), click-tick rotation pinning (`RotationFreeze`), motion gating (`StationaryGate`), per-face reach validation (`ReachCheck` / `core.ReachGeometry`), packet tracing (`ProtocolTrace`), and safety guards (`StaffSafetyGuard`).
- `com.sleek.config` — Persisted config (`config/sleek-client.json`), per-world session state, and UI theme profiles.
- `com.sleek.ui` — Dashboard, HUD, radial menu, intro guide, schematic preview, and theme studio.

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
