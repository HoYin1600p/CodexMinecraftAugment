# World Interaction Plan

This milestone is the next implementation target after embedded Baritone and before external control. The link tool should expose stable semantic actions, not raw key presses that still require movement and targeting logic in the transport.

## Checkpoints and Movement

- Record named checkpoints containing dimension, position, yaw, and pitch.
- Restore view exactly and navigate back to a checkpoint through normal server-authoritative movement.
- Walk an absolute cardinal direction or a distance relative to the current view.
- Turn by a relative angle and look at a world-space position.
- Measure actual player displacement every tick and account for server correction.
- Stop on collision stalls, unexpected screens, death, dimension changes, cancellation, and timeout.

Simple unobstructed movement remains in CMA. Routes around terrain and obstacles may delegate to the embedded Baritone adapter.

## World Perception

- Inspect loaded blocks in a bounded radius with a per-tick work budget.
- Report registry ID, block position, state properties, distance, and visibility candidates.
- Inspect nearby entities with registry ID, UUID, position, bounds, health when available, and distance.
- Report the current Minecraft hit result as miss, block, or entity.
- Avoid whole-chunk scans on the render thread and reject requests outside configured limits.

## Verified Interaction

- Aim at the center or selected face of a block/entity bounding shape.
- Raycast after aiming and require the expected registry ID and position before input.
- Use normal Minecraft use/attack key paths so multiplayer servers remain authoritative.
- Return structured failures for occlusion, reach limits, target changes, and unsuccessful interaction.

For a request such as finding and toggling a lever, CMA should locate `minecraft:lever` semantically, navigate to a reachable position, aim, verify the crosshair hit, use the block, and report the observed result. Image recognition remains a fallback for objects not represented in client world state.
