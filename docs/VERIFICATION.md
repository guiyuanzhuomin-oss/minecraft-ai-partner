# Verification scope

This release reuses the tested 0.6.0 mod JAR and the November 1 companion-host fixes.

- Java 25 / Minecraft 26.3 isolated server checks previously covered companion tasks,
  combat, explosion protection, teleport recovery, conversation epochs, local stop,
  guarded mutations, and duplicate-request handling.
- October 27 isolated graphical-client checks covered native host startup/shutdown,
  real Terra chat, game actions, player-view images with shaders, interruption, player
  skin fallback, and visible wave/reply synchronization.
- November 1: 17 focused host checks passed. A real Terra thread was reused across
  host restart, recalled previous text, and called a restored dynamic game tool.
  Automatic context was 204 characters in the two measured fixture turns, with a
  configured maximum of 2400 characters. These counts do not include tool schemas,
  fixed instructions, requested tool results, images, or accumulated conversation history.
- The final public package additionally receives offline setup/package checks and a
  build comparison. It has not received a new graphical-client run after the host fix.

Real-inference fixtures use synthetic bridge data and do not access the user's world.
Runtime logs, test screenshots, world snapshots, personal UUIDs, local paths, and
stored conversations are intentionally absent from the repository.

Run `python host_verify.py` and `python -m unittest discover -s tests -v` for offline
checks. `python host_session_verify.py` explicitly uses the logged-in model account.
No fixed response latency or universal model context-window size is guaranteed.

Public-export checks: 17 host checks + 4 installer checks passed. Fresh compilation
matched all 68 JAR entries byte-for-byte. The distributed tested JAR SHA-256 is
`215a5464fe5ec90f8a3193e2fb54f9fba7a5a90dadb991e6a53128f94558e0c8`.
