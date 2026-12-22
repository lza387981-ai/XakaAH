# XakaSpawn

Paper 1.21.11 / Java 21 plugin for XakaWorld.

- `/spawn` — teleport to the saved spawn.
- `/spawnworld` — moderator teleport to the automatically generated empty `XakaSpawn` world.
- `/crtspawn` — save current position as the server spawn.
- `/rtp` — random safe teleport in a 1000×1000 area around the main world's spawn.

Permission: `xakaspawn.setspawn` (default OP).

Install the JAR in `plugins` and restart. On first startup, the plugin creates a void world named XakaSpawn. A moderator uses `/spawnworld`, builds the lobby, stands at the desired arrival point and runs `/crtspawn`.
