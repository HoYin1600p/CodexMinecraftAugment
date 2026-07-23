# World Interaction

This layer was implemented in CMA `0.4.0` after embedded Baritone and before external control. It exposes stable semantic actions so the future link does not need to implement movement, targeting, or registry inspection itself.

## Checkpoints and Movement

- Named checkpoints record dimension, exact position, yaw, pitch, and capture time. They remain in memory for the current client process.
- Checkpoint return delegates coordinate movement to Baritone, then restores the saved view and reports final position error.
- Relative-forward and cardinal walking hold Minecraft's normal forward mapping while measuring actual horizontal displacement.
- Relative turn and world-space look actions set a deterministic camera direction.
- Walks stop on collision or correction stalls, excessive lateral deviation, unexpected screens, death, dimension changes, cancellation, and timeout.

Simple unobstructed movement remains in CMA. Routes around terrain and obstacles may delegate to the embedded Baritone adapter.

## World Perception

- Loaded blocks are inspected inside a bounded sphere with a configurable per-tick work budget. Scans never request unloaded chunks.
- Block results report registry ID, position, state properties, block-entity/fluid identity when present, distance, and line-of-sight visibility. Arbitrary block-entity NBT is intentionally excluded.
- Nearby loaded entities report registry ID, UUID, numeric ID, position, bounds, name, distance, visibility, alive state, and health when available.
- Crosshair inspection refreshes Minecraft's normal pick result and reports miss, block, or entity data.
- Radius and result count are rejected before execution when they exceed configured limits.

## Verified Interaction

- Block aiming targets the center of the block's current voxel shape; entity aiming targets its bounding-box center.
- Use and attack actions refresh the raycast and require the expected registry ID plus an optional block position or entity UUID.
- Input is dispatched through Minecraft's normal use or attack key mapping, keeping multiplayer servers authoritative.
- Action results contain the validated target and immediate post-input state. A successful action means the validated input was dispatched; callers should inspect `stateChanged`, opened-screen, entity, or later observation data for the domain-specific outcome.

For a request such as finding and toggling a lever, a caller can inspect for `minecraft:lever`, navigate near the returned position, aim, verify and use that exact block, then inspect the returned state. The scenario layer can compose that sequence as one queued operation. Image recognition remains a fallback for objects not represented in client world state.
