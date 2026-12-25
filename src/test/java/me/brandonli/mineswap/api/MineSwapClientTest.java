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
package me.brandonli.mineswap.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import me.brandonli.mineswap.page.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class MineSwapClientTest {

  private static final long WRITE_TIMEOUT_SECONDS = 5;

  private StubPageServer stub;
  private MineSwapClient client;

  @BeforeEach
  void setUp() throws IOException {
    this.stub = new StubPageServer();
    this.client = new MineSwapClient(this.stub.getUrl());
  }

  @AfterEach
  void tearDown() {
    this.client.close();
    this.stub.close();
  }

  @Test
  void shouldFailAReadThatAnswersAnErrorStatus() {
    this.stub.setGetStatus(500);

    assertThrows(IllegalStateException.class, () -> this.client.readPage(0));
  }

  @Test
  void shouldFailAnAsyncReadThatAnswersAnErrorStatus() {
    this.stub.setGetStatus(500);

    final CompletionException exception =
        assertThrows(CompletionException.class, () -> this.client.readPageAsync(0).join());
    assertInstanceOf(IllegalStateException.class, Objects.requireNonNull(exception.getCause()));
  }

  @Test
  void shouldFailAReadWithAWrongLength() {
    this.stub.setWrongLength(true);

    assertThrows(IllegalStateException.class, () -> this.client.readPage(0));
  }

  @Test
  void shouldFailAnAsyncReadWithAWrongLength() {
    this.stub.setWrongLength(true);

    final CompletionException exception =
        assertThrows(CompletionException.class, () -> this.client.readPageAsync(0).join());
    assertInstanceOf(IllegalStateException.class, Objects.requireNonNull(exception.getCause()));
  }

  @Test
  void shouldFailAWriteThatAnswersAnErrorStatus() {
    this.stub.failPuts(10);
    final byte[] page = new byte[Page.PAGE_SIZE_BYTES];

    assertThrows(IllegalStateException.class, () -> this.client.writePage(0, page));

    final CompletionException exception =
        assertThrows(CompletionException.class, () -> this.client.writePageAsync(0, page).join());
    assertInstanceOf(IllegalStateException.class, Objects.requireNonNull(exception.getCause()));
  }

  @Test
  void shouldThrowAnUncheckedExceptionWhenTheConnectionIsRefused() throws IOException {
    final int port = this.findUnusedPort();
    final byte[] page = new byte[Page.PAGE_SIZE_BYTES];

    try (final MineSwapClient refused = new MineSwapClient("http://127.0.0.1:" + port)) {
      assertThrows(UncheckedIOException.class, () -> refused.readPage(0));
      assertThrows(UncheckedIOException.class, () -> refused.writePage(0, page));
    }
  }

  @Test
  void shouldRestoreTheInterruptFlagWhenInterrupted() {
    this.stub.setGetDelayMilliseconds(300);
    Thread.currentThread().interrupt();

    try {
      assertThrows(IllegalStateException.class, () -> this.client.readPage(0));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void shouldWaitForAnInFlightWriteWhenClosing() {
    this.stub.queuePutDelay(400);
    final byte[] page = new byte[Page.PAGE_SIZE_BYTES];
    page[0] = 7;

    final CompletableFuture<Void> write = this.client.writePageAsync(0, page);
    this.client.close();

    assertEquals(List.of("0:7"), this.stub.getAppliedWrites());
    assertDoesNotThrow(() -> write.get(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
  }

  private int findUnusedPort() throws IOException {
    try (final ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
