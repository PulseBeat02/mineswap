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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import me.brandonli.mineswap.page.Page;

/**
 * A page server for tests. It keeps pages in memory like the real one, and it can delay or fail requests and answer
 * with pages of the wrong length.
 */
public final class StubPageServer implements AutoCloseable {

  private static final String QUERY_PREFIX = "id=";
  private static final int WRONG_LENGTH = 10;

  private final HttpServer server;
  private final ExecutorService executor;
  private final Map<Long, byte[]> pages;
  private final List<String> requests;
  private final List<String> appliedWrites;
  private final ConcurrentLinkedQueue<Long> putDelays;
  private final AtomicInteger failingPuts;

  private volatile int getStatus;
  private volatile boolean wrongLength;
  private volatile long getDelayMilliseconds;

  public StubPageServer() throws IOException {
    this.pages = new ConcurrentHashMap<>();
    this.requests = new CopyOnWriteArrayList<>();
    this.appliedWrites = new CopyOnWriteArrayList<>();
    this.putDelays = new ConcurrentLinkedQueue<>();
    this.failingPuts = new AtomicInteger();
    this.getStatus = 200;
    this.executor = Executors.newCachedThreadPool();

    final InetAddress loopback = InetAddress.getLoopbackAddress();
    this.server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
    this.server.createContext("/page", this::handle);
    this.server.setExecutor(this.executor);
    this.server.start();
  }

  public String getUrl() {
    return "http://127.0.0.1:" + this.server.getAddress().getPort();
  }

  public void setGetStatus(final int getStatus) {
    this.getStatus = getStatus;
  }

  public void setWrongLength(final boolean wrongLength) {
    this.wrongLength = wrongLength;
  }

  public void setGetDelayMilliseconds(final long milliseconds) {
    this.getDelayMilliseconds = milliseconds;
  }

  public void queuePutDelay(final long milliseconds) {
    this.putDelays.add(milliseconds);
  }

  public void failPuts(final int count) {
    this.failingPuts.set(count);
  }

  public byte[] getPage(final long id) {
    final byte[] page = this.pages.get(id);
    if (page == null) {
      return new byte[Page.PAGE_SIZE_BYTES];
    }

    return page.clone();
  }

  public List<String> getAppliedWrites() {
    return new ArrayList<>(this.appliedWrites);
  }

  public List<String> getRequests() {
    return new ArrayList<>(this.requests);
  }

  @Override
  public void close() {
    this.server.stop(0);
    this.executor.shutdownNow();
  }

  private void handle(final HttpExchange exchange) throws IOException {
    try {
      final String query = exchange.getRequestURI().getRawQuery();
      final long id = Long.parseLong(query.substring(QUERY_PREFIX.length()));
      final String method = exchange.getRequestMethod();
      this.requests.add(method + " " + id);
      if (method.equals("GET")) {
        this.handleGet(exchange, id);
      } else {
        this.handlePut(exchange, id);
      }
    } finally {
      exchange.close();
    }
  }

  private void handleGet(final HttpExchange exchange, final long id) throws IOException {
    this.sleep(this.getDelayMilliseconds);

    final int status = this.getStatus;
    if (status != 200) {
      exchange.sendResponseHeaders(status, -1);
      return;
    }

    final byte[] page = this.wrongLength ? new byte[WRONG_LENGTH] : this.getPage(id);
    final String base64 = Base64.getEncoder().encodeToString(page);
    final byte[] body = base64.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(200, body.length);
    try (final OutputStream output = exchange.getResponseBody()) {
      output.write(body);
    }
  }

  private void handlePut(final HttpExchange exchange, final long id) throws IOException {
    final byte[] request = exchange.getRequestBody().readAllBytes();
    final String base64 = new String(request, StandardCharsets.UTF_8);
    final byte[] data = Base64.getDecoder().decode(base64);

    final Long delay = this.putDelays.poll();
    if (delay != null) {
      this.sleep(delay);
    }

    if (this.failingPuts.getAndUpdate(count -> Math.max(0, count - 1)) > 0) {
      exchange.sendResponseHeaders(500, -1);
      return;
    }

    this.pages.put(id, data);
    this.appliedWrites.add(id + ":" + data[0]);
    exchange.sendResponseHeaders(200, -1);
  }

  private void sleep(final long milliseconds) {
    if (milliseconds <= 0) {
      return;
    }

    try {
      Thread.sleep(milliseconds);
    } catch (final InterruptedException exception) {
      Thread.currentThread().interrupt();
    }
  }
}
