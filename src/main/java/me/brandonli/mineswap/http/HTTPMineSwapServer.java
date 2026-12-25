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

import com.google.common.base.Preconditions;
import com.google.common.primitives.Ints;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import me.brandonli.mineswap.MineSwap;
import me.brandonli.mineswap.page.BlockPagedStore;
import me.brandonli.mineswap.page.Page;
import me.brandonli.mineswap.page.PageStore;
import me.brandonli.mineswap.page.accessor.MapPageIds;
import me.brandonli.mineswap.utils.IOUtils;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Serves pages over HTTP. The server only listens on the loopback interface and has no authentication, so only
 * programs on the same machine can reach it.
 */
public final class HTTPMineSwapServer implements MineSwapServer {

  static final String BIND_HOST = "127.0.0.1";

  private final @Nullable MineSwap plugin;
  private final PageStore store;
  private final ExecutorService responseExecutor;

  private @Nullable Javalin app;

  public HTTPMineSwapServer(final MineSwap plugin, final BlockPagedStore store) {
    this(plugin, store, Executors.newVirtualThreadPerTaskExecutor());
  }

  HTTPMineSwapServer(final PageStore store, final ExecutorService responseExecutor) {
    this(null, store, responseExecutor);
  }

  private HTTPMineSwapServer(
      final @Nullable MineSwap plugin, final PageStore store, final ExecutorService responseExecutor) {
    this.plugin = plugin;
    this.store = store;
    this.responseExecutor = responseExecutor;
  }

  public void start() {
    this.start(Page.PAGE_PORT);
  }

  void start(final int port) {
    Preconditions.checkArgument(this.app == null, "Server is already running");
    MapPageIds.maxPages(); // a bad property must fail before the port is bound
    final Javalin app = Javalin.create();
    app.get("/", this::handleDefaultMessage);
    app.get("/page", this::handlePageGet);
    app.put("/page", this::handlePagePut);
    app.start(BIND_HOST, port);
    this.app = app;
  }

  public void stop() {
    final @Nullable Javalin running = this.app;
    this.app = null;
    if (running != null) {
      running.stop();
    }

    this.responseExecutor.shutdown();
  }

  int getPort() {
    final @Nullable Javalin running = this.app;
    if (running == null) {
      throw new IllegalStateException("Server is not running");
    }

    return running.port();
  }

  private void executeResponse(final Runnable command) {
    try {
      this.responseExecutor.execute(command);
    } catch (final RejectedExecutionException exception) {
      command.run();
    }
  }

  private void handleDefaultMessage(final Context context) {
    context.result(RUNNING_MESSAGE);
  }

  private void handlePagePut(final Context context) {
    final OptionalInt optionalId = this.validatePageId(context);
    if (optionalId.isEmpty()) {
      return;
    }

    final int id = optionalId.getAsInt();
    final String body = context.body();
    final byte[] res;
    try {
      res = IOUtils.decodeFromBase64(body);
    } catch (final IllegalArgumentException e) {
      this.error(context, ERROR_INVALID_BASE64);
      return;
    }

    if (res.length != Page.PAGE_SIZE_BYTES) {
      this.error(context, ERROR_INVALID_PAGE_SIZE);
      return;
    }

    final CompletableFuture<Void> future = this.store.queueWritePage(id, res);
    final CompletableFuture<Void> response =
        future.whenCompleteAsync((result, failure) -> {}, this::executeResponse);
    context.future(() -> response.thenRun(() -> context.status(HttpStatus.OK)));
  }

  private void handlePageGet(final Context context) {
    final OptionalInt optionalId = this.validatePageId(context);
    if (optionalId.isEmpty()) {
      return;
    }

    final int id = optionalId.getAsInt();
    final CompletableFuture<byte[]> future = this.store.readPageAsync(id);
    final CompletableFuture<byte[]> response =
        future.whenCompleteAsync((result, failure) -> {}, this::executeResponse);
    final CompletableFuture<String> encoded = response.thenApply(IOUtils::encodeIntoBase64);
    context.future(() -> encoded.thenAccept(context::result));
  }

  private OptionalInt validatePageId(final Context context) {
    final String pageId = context.queryParam("id");
    if (pageId == null) {
      this.error(context, ERROR_MISSING_ID);
      return OptionalInt.empty();
    }

    final Integer id = Ints.tryParse(pageId);
    if (id == null || id < 0 || id >= MapPageIds.maxPages()) {
      this.error(context, ERROR_INVALID_ID);
      return OptionalInt.empty();
    }

    return OptionalInt.of(id);
  }

  @Override
  public MineSwap getPlugin() {
    final @Nullable MineSwap owner = this.plugin;
    if (owner == null) {
      throw new IllegalStateException("This server has no plugin");
    }

    return owner;
  }

  @Override
  public @Nullable Javalin getApp() {
    return this.app;
  }
}
