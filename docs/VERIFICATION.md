# Verification scope

## 0.12.4

Three isolated Minecraft 1.20.1 client runs with 448 external mods passed 34 checks each. The server passed 46 checks on initial startup and 48 after restart. The public bridge and lighting JAR entries match the tested builds. Minecraft 26.3 uses the previous public 0.11.0 JAR with the updated Python host.

To build from source, use JDK 17, a launcher instance with its version JSON and sibling libraries, and launch it once with Fabric API, Carpet, Trinkets and Inventory Profiles Next installed. The last two supply compile-time integration APIs. Set JAVA_HOME to the JDK and run:

```powershell
python fabric1201/build_port.py --instance "D:\Minecraft\.minecraft\versions\MyInstance"
python fabric1201/zh_cn/build_packs.py
python maintenance/test_storage.py
```

The output is in dist. Set AI_PARTNER_STAGING=1 for isolated JAR builds in fabric1201/build/validation-dist. The lifecycle utilities use separate run directories and a per-version lock. The private full-pack launcher and game data are excluded.

## 0.9.0 public release, 2026-11-13

- The locally installed private build passed 15 isolated server checks, including
  placement and inventory consumption, item frame, water bucket, thrown items,
  food effects, bow ammunition, chest transfer, crafting and cancellation, saved
  ender chest, milking, and MCP dispatch.
- Its graphical client received ordinary in-game chat through an existing Terra
  verifier thread; the companion placed one gold block and consumed exactly one
  from its own inventory. The checks used a disposable world.
- The public source builds a separate JAR with a vanilla wide Steve texture. A
  file-by-file comparison against that tested private build showed only the
  renderer class changed and the personal skin resource removed. It is therefore
  a distinct JAR, not a byte-identical copy of the private one.
- The public JAR was also launched in an isolated graphical client with the
  installed mod combination; the vanilla texture and visible companion were
  checked. The public host passed 20 offline checks and the installer four.
- Release packaging checks the current source tree, nested JAR and ZIP for the
  private skin, local configuration, user paths, credentials and saved worlds.
  No real account information or user save is included in the release.

## 0.8.0 public release, 2026-11-07

The release distributes the exact locally tested 0.8.0 mod JAR. A fresh build from
this public source matched all 71 Java/resource entries byte for byte. SHA-256 is
`0a4e342c24aca995b9385c0771e77f00ac3d323455fb98d18d3a9ac2af80c1cc`.

- November 5 isolated Java 25 / Fabric 26.3 server verification passed 11 checks.
  Coverage includes actual jump and landing physics, faster sprinting, consecutive
  two-block gaps, following across those gaps without teleport recovery, low-ceiling
  rejection, command permissions, selectors, relative coordinates and error feedback.
- November 5 graphical-client verification passed three checks for visible airborne
  position, command retry deduplication and rejection of incorrect conversation epochs.
  Ordinary in-game chat was routed to real GPT-6.1 Terra through a resumed existing
  verifier thread. Weather became clear, the clock reached noon and exactly two
  diamonds appeared in inventory. The model replied into game chat.
- The graphical test used the installed mod combination, low render distance and a
  process-local null audio backend. Audio behavior was outside that test's scope.
- November 3 verification of the preceding upgrade passed 32 server checks and five
  client checks covering demolition, crop conversion, aggro, owner-centered defense,
  trap recovery, remote inventory loading and crosshair placement.
- The public export passed 20 focused host checks and four portable-installer checks.
  These offline checks cover the current source, conversation persistence, guarded
  extension tools and installation/update behavior.

Game validation used disposable worlds. Public validation repeats offline checks
and compares the fresh build against the tested mod. Runtime logs, screenshots,
worlds and stored conversations are kept in the developer's local test directories.

Run `python host_verify.py` and `python -m unittest discover -s tests -v` for the
public offline checks. `python host_session_verify.py` calls the logged-in model
account and validates a persistent verifier conversation across a host restart.
