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

import com.google.common.base.Preconditions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import me.brandonli.mineswap.page.Page;
import me.brandonli.mineswap.utils.IOUtils;

/**
 * Talks to a MineSwap server over HTTP.
 *
 * <p>Failed requests throw {@link UncheckedIOException} for I/O failures and {@link IllegalStateException} for
 * interrupted calls and for unexpected responses. Every failure is unchecked and never an {@link Error}. This class
 * is thread-safe.
 */
public final class MineSwapClient implements AutoCloseable {

  private static final String REQUEST_FORMAT = "%s/page?id=%d";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private static final int STATUS_OK = 200;
  private static final int STATUS_ACCEPTED = 202;

  private final HttpClient client;
  private final ExecutorService executor;
  private final String url;

  public MineSwapClient(final String url) {
    this.url = url;
    this.executor = Executors.newVirtualThreadPerTaskExecutor();
    this.client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(TIMEOUT)
        .executor(this.executor)
        .build();
  }

  public byte[] readPage(final long id) {
    Preconditions.checkArgument(id >= 0, "Page ID cannot be negative");

    final HttpRequest request = this.createReadRequest(id);
    final HttpResponse<byte[]> response = this.send(request);
    return this.decodePage(response);
  }

  public CompletableFuture<byte[]> readPageAsync(final long id) {
    Preconditions.checkArgument(id >= 0, "Page ID cannot be negative");

    final HttpRequest request = this.createReadRequest(id);
    return this.client
        .sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
        .thenApply(this::decodePage);
  }

  public void writePage(final long id, final byte[] data) {
    final HttpRequest request = this.createWriteRequest(id, data);
    final HttpResponse<byte[]> response = this.send(request);
    this.checkWritten(response);
  }

  public CompletableFuture<Void> writePageAsync(final long id, final byte[] data) {
    final HttpRequest request = this.createWriteRequest(id, data);
    return this.client
        .sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
        .thenAccept(this::checkWritten);
  }

  @Override
  public void close() {
    this.client.close();
    this.executor.close();
  }

  private HttpRequest createReadRequest(final long id) {
    final String request = REQUEST_FORMAT.formatted(this.url, id);
    final URI uri = URI.create(request);
    return HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build();
  }

  private HttpRequest createWriteRequest(final long id, final byte[] data) {
    Preconditions.checkArgument(id >= 0, "Page ID cannot be negative");
    Preconditions.checkNotNull(data, "Page data cannot be null");
    Preconditions.checkArgument(
        data.length == Page.PAGE_SIZE_BYTES,
        "Page data must be exactly " + Page.PAGE_SIZE_BYTES + " bytes");

    final String base64 = IOUtils.encodeIntoBase64(data);
    final String request = REQUEST_FORMAT.formatted(this.url, id);
    final URI uri = URI.create(request);
    final HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.ofString(base64);
    return HttpRequest.newBuilder(uri).timeout(TIMEOUT).PUT(publisher).build();
  }

  private HttpResponse<byte[]> send(final HttpRequest request) {
    try {
      return this.client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    } catch (final IOException exception) {
      throw new UncheckedIOException(exception);
    } catch (final InterruptedException exception) {
      final Thread current = Thread.currentThread();
      current.interrupt();
      throw new IllegalStateException("Request was interrupted", exception);
    }
  }

  private byte[] decodePage(final HttpResponse<byte[]> response) {
    final int code = response.statusCode();
    Preconditions.checkState(code == STATUS_OK, "ReadPage failed: HTTP %s", code);

    final String base64 = new String(response.body()).trim();
    final byte[] data = IOUtils.decodeFromBase64(base64);
    Preconditions.checkState(
        data.length == Page.PAGE_SIZE_BYTES, "Decoded page size %s is incorrect", data.length);

    return data;
  }

  private void checkWritten(final HttpResponse<byte[]> response) {
    final int code = response.statusCode();
    Preconditions.checkState(
        code == STATUS_OK || code == STATUS_ACCEPTED, "WritePage failed: HTTP %s", code);
  }
}
