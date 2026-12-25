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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import me.brandonli.mineswap.page.Page;
import me.brandonli.mineswap.page.PageStore;
import me.brandonli.mineswap.page.accessor.MapPageIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class HTTPMineSwapServerTest {

  private static final String LOOPBACK = "127.0.0.1";

  private FakePageStore store;
  private RecordingExecutor executor;
  private HTTPMineSwapServer server;
  private HttpClient http;

  @BeforeEach
  void setUp() {
    this.store = new FakePageStore();
    this.executor = new RecordingExecutor();
    this.server = new HTTPMineSwapServer(this.store, this.executor);
    this.http = HttpClient.newHttpClient();
  }

  @AfterEach
  void tearDown() {
    this.http.close();
    this.server.stop();
  }

  @Test
  void shouldOnlyListenOnTheLoopbackInterface() throws Exception {
    final List<InetAddress> outside = this.findNonLoopbackAddresses();
    assumeTrue(!outside.isEmpty(), "This machine has no non-loopback IPv4 address");
    this.server.start(0);
    final int port = this.server.getPort();

    for (final InetAddress address : outside) {
      try (final Socket socket = new Socket()) {
        assertThrows(IOException.class, () -> socket.connect(new InetSocketAddress(address, port), 1000));
      }
    }

    final HttpResponse<String> response = this.get("/", port);
    assertEquals(200, response.statusCode());
  }

  @Test
  void shouldRejectInvalidPageIds() throws Exception {
    this.server.start(0);
    final int port = this.server.getPort();
    final List<String> invalid = List.of("-1", "abc", String.valueOf(MapPageIds.maxPages()), "2147483647");

    for (final String id : invalid) {
      final HttpResponse<String> read = this.get("/page?id=" + id, port);
      assertEquals(400, read.statusCode(), id);
      assertEquals(MineSwapServer.ERROR_INVALID_ID, read.body());

      // No body: the server answers without reading it, which can reset the connection of a client still sending.
      final HttpResponse<String> write = this.put("/page?id=" + id, port, "");
      assertEquals(400, write.statusCode(), id);
      assertEquals(MineSwapServer.ERROR_INVALID_ID, write.body());
    }

    final HttpResponse<String> missing = this.get("/page", port);
    assertEquals(400, missing.statusCode());
    assertEquals(MineSwapServer.ERROR_MISSING_ID, missing.body());

    assertTrue(this.store.reads.isEmpty());
    assertTrue(this.store.writes.isEmpty());
  }

  @Test
  void shouldAnswerAReadAndRespondThroughTheExecutor() throws Exception {
    final byte[] page = new byte[Page.PAGE_SIZE_BYTES];
    page[0] = 42;
    this.store.readResult.complete(page);
    this.server.start(0);

    final HttpResponse<String> response = this.get("/page?id=3", this.server.getPort());

    assertEquals(200, response.statusCode());
    assertEquals(Base64.getEncoder().encodeToString(page), response.body());
    assertEquals(List.of(3L), this.store.reads);
    assertEquals(1, this.executor.submissions.get());
  }

  @Test
  void shouldAnswerAFailedReadThroughTheExecutor() throws Exception {
    this.store.readResult.completeExceptionally(new IllegalStateException("boom"));
    this.server.start(0);

    final HttpResponse<String> response = this.get("/page?id=3", this.server.getPort());

    assertEquals(500, response.statusCode());
    assertEquals(1, this.executor.submissions.get());
  }

  @Test
  void shouldAnswerAWriteThroughTheExecutor() throws Exception {
    this.store.writeResult.complete(null);
    this.server.start(0);

    final HttpResponse<String> response = this.put("/page?id=2", this.server.getPort(), this.encodePage());

    assertEquals(200, response.statusCode());
    assertEquals(List.of(2L), this.store.writes);
    assertEquals(1, this.executor.submissions.get());
  }

  @Test
  void shouldAnswerAFailedWriteThroughTheExecutor() throws Exception {
    this.store.writeResult.completeExceptionally(new IllegalStateException("boom"));
    this.server.start(0);

    final HttpResponse<String> response = this.put("/page?id=2", this.server.getPort(), this.encodePage());

    assertEquals(500, response.statusCode());
    assertEquals(1, this.executor.submissions.get());
  }

  @Test
  void shouldAnswerAReadThatFailedWithAnError() throws Exception {
    this.store.readResult.completeExceptionally(new NoSuchMethodError("boom"));
    this.server.start(0);

    final HttpResponse<String> response = this.get("/page?id=3", this.server.getPort());

    assertEquals(500, response.statusCode());
  }

  @Test
  void shouldAnswerAWriteThatFailedWithAnError() throws Exception {
    this.store.writeResult.completeExceptionally(new NoSuchMethodError("boom"));
    this.server.start(0);

    final HttpResponse<String> response = this.put("/page?id=2", this.server.getPort(), this.encodePage());

    assertEquals(500, response.statusCode());
  }

  @Test
  void shouldStopQuietlyBeforeItStarted() {
    assertDoesNotThrow(this.server::stop);
  }

  @Test
  void shouldStopQuietlyAfterAFailedStart() throws IOException {
    try (final ServerSocket busy = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))) {
      final int port = busy.getLocalPort();

      assertThrows(RuntimeException.class, () -> this.server.start(port));
    }

    assertNull(this.server.getApp());
    assertDoesNotThrow(this.server::stop);
  }

  private List<InetAddress> findNonLoopbackAddresses() throws IOException {
    final List<InetAddress> found = new ArrayList<>();
    for (final NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
      if (!network.isUp()) {
        continue;
      }

      for (final InetAddress address : Collections.list(network.getInetAddresses())) {
        if (!address.isLoopbackAddress() && address.getAddress().length == 4) {
          found.add(address);
        }
      }
    }
    return found;
  }

  private String encodePage() {
    return Base64.getEncoder().encodeToString(new byte[Page.PAGE_SIZE_BYTES]);
  }

  private HttpResponse<String> get(final String path, final int port) throws Exception {
    final HttpRequest request = HttpRequest.newBuilder(this.uri(path, port)).GET().build();
    return this.http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> put(final String path, final int port, final String body) throws Exception {
    final HttpRequest request = HttpRequest.newBuilder(this.uri(path, port))
        .PUT(HttpRequest.BodyPublishers.ofString(body))
        .build();
    return this.http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(final String path, final int port) {
    return URI.create("http://" + LOOPBACK + ":" + port + path);
  }

  private static final class FakePageStore implements PageStore {

    private final List<Long> reads = new CopyOnWriteArrayList<>();
    private final List<Long> writes = new CopyOnWriteArrayList<>();
    private final CompletableFuture<byte[]> readResult = new CompletableFuture<>();
    private final CompletableFuture<Void> writeResult = new CompletableFuture<>();

    @Override
    public CompletableFuture<Void> queueWritePage(final long pageId, final byte[] data) {
      this.writes.add(pageId);
      return this.writeResult;
    }

    @Override
    public CompletableFuture<byte[]> readPageAsync(final long pageId) {
      this.reads.add(pageId);
      return this.readResult;
    }
  }

  private static final class RecordingExecutor extends ThreadPoolExecutor {

    private final AtomicInteger submissions = new AtomicInteger();

    RecordingExecutor() {
      super(1, 1, 0L, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    }

    @Override
    public void execute(final Runnable command) {
      this.submissions.incrementAndGet();
      super.execute(command);
    }
  }
}
