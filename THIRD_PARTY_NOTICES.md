# Third-party notices

This repository does not bundle Mindustry, Coopanion, or third-party source/binaries. It
interoperates with them at runtime and was developed with reference to the following projects:

| Project | License | Relationship |
|---|---|---|
| [Mindustry](https://github.com/Anuken/Mindustry) | GPL-3.0 | The game. The Java mod is compiled against a user-supplied Mindustry jar and runs inside the game process. |
| [Coopanion](https://github.com/Pal-AI-Lab/Coopanion) | AGPL-3.0-or-later | The host application. The extension is a Cortico/Coopanion World and runs inside its Core process. |
| [PwA / cortico-world-pwa](https://github.com/BigFatFish4Wm/PwA) | MIT | Design reference for the local-HTTP bridge + World extension pattern (tool/event declarations, endpoint discovery, event polling). No code or assets were copied. |

The project itself is licensed **AGPL-3.0-or-later**; see `LICENSE`. AGPLv3 is compatible with
GPLv3 and satisfies the network-use copyleft of the Coopanion host. If you distribute modified
versions or binaries, keep the license and corresponding source available.

Mindustry and Coopanion are trademarks/works of their respective authors; this project is not
affiliated with or endorsed by them.
