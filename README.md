[![Build](https://github.com/PulseBeat02/mineswap/actions/workflows/build.yml/badge.svg)](https://github.com/PulseBeat02/mineswap/actions)

# Memory in Minecraft
why not
## Building

The build needs a JDK 25 for its toolchain, and `./gradlew runServer` needs a JetBrains Runtime 25. Gradle downloads
both through the Foojay toolchain resolver when they are missing, so the first build needs network access. The plugin
itself is compiled for Java 21, which is what Paper 1.21.11 runs on.

## Server

- The HTTP server listens on `127.0.0.1:8080` only, and has no authentication. Clients on other machines cannot reach
  it.
- Pages are stored in map ids starting at `1 << 30`, above the ids that vanilla hands out to player maps. Pages
  written by an earlier version in map ids 0 and up are not read any more.
- Every stored page stays in server memory until the server restarts. The number of pages is limited to half of the
  maximum heap divided by the page size (98,304 bytes). Set `-Dmineswap.maxPages=<n>` to change the limit. Requests
  for a page id at or above the limit are rejected with `400`.
