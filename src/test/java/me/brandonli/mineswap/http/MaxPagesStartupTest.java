/*
 * This file is part of MineSwap, a poor guy's RAM alternative
 * Copyright (C) Brandon Li <https://brandonli.me/>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package me.brandonli.mineswap.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import me.brandonli.mineswap.page.PageStore;
import me.brandonli.mineswap.page.accessor.MapPageIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The page limit is read once per JVM, so every bad value is tried in a JVM of its own. */
final class MaxPagesStartupTest {

  private static final long TIMEOUT_SECONDS = 60;
  private static final int REJECTED_EXIT_CODE = 3;

  @TempDir
  Path directory;

  @Test
  void shouldRejectAPageLimitThatIsNotANumberBeforeBinding() throws Exception {
    this.assertRejected("abc", "Property mineswap.maxPages must be a whole number, got 'abc'");
  }

  @Test
  void shouldRejectAPageLimitOfZeroBeforeBinding() throws Exception {
    this.assertRejected("0", "Property mineswap.maxPages must be positive, got 0");
  }

  /** Starts a server on the given port and reports why it could not. */
  public static void main(final String[] args) {
    final PageStore store = new PageStore() {
      @Override
      public CompletableFuture<Void> queueWritePage(final long pageId, final byte[] data) {
        return new CompletableFuture<>();
      }

      @Override
      public CompletableFuture<byte[]> readPageAsync(final long pageId) {
        return new CompletableFuture<>();
      }
    };
    final HTTPMineSwapServer server = new HTTPMineSwapServer(store, Executors.newSingleThreadExecutor());
    try {
      server.start(Integer.parseInt(args[0]));
    } catch (final IllegalArgumentException exception) {
      System.out.println(exception.getMessage());
      System.exit(REJECTED_EXIT_CODE);
    } finally {
      server.stop();
    }
  }

  private void assertRejected(final String limit, final String message) throws IOException, InterruptedException {
    final Path output = this.directory.resolve("output.txt");
    // The port stays taken, so an attempt to bind it would fail with a different error.
    try (final ServerSocket taken = new ServerSocket(0, 1, InetAddress.getByName(HTTPMineSwapServer.BIND_HOST))) {
      final List<String> command = List.of(
          Path.of(System.getProperty("java.home"), "bin", "java").toString(),
          "-D" + MapPageIds.MAX_PAGES_PROPERTY + "=" + limit,
          "-cp",
          System.getProperty("java.class.path"),
          MaxPagesStartupTest.class.getName(),
          Integer.toString(taken.getLocalPort()));
      final Process process = new ProcessBuilder(command)
          .redirectErrorStream(true)
          .redirectOutput(output.toFile())
          .start();
      try {
        assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS), "The server did not stop");
      } finally {
        process.destroyForcibly();
      }

      final String printed = Files.readString(output);
      assertEquals(REJECTED_EXIT_CODE, process.exitValue(), printed);
      assertTrue(printed.contains(message), printed);
    }
  }
}
