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
package me.brandonli.mineswap.page;

import com.google.common.base.Preconditions;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import me.brandonli.mineswap.MineSwap;
import me.brandonli.mineswap.page.accessor.PageAccessor;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitScheduler;

public final class BlockPagedStore implements PageStore {

  private final MineSwap plugin;
  private final ParallelPageQueue writeQueue;

  public BlockPagedStore(final MineSwap plugin) {
    this.plugin = plugin;
    this.writeQueue = new ParallelPageQueue(plugin);
  }

  @Override
  public CompletableFuture<Void> queueWritePage(final long pageId, final byte[] data) {
    Preconditions.checkArgument(
        data.length == Page.PAGE_SIZE_BYTES,
        "Expected " + Page.PAGE_SIZE_BYTES + " bytes, got " + data.length);
    return this.writeQueue.queueWrite(pageId, data);
  }

  @Override
  public CompletableFuture<byte[]> readPageAsync(final long pageId) {
    final CompletableFuture<byte[]> future = new CompletableFuture<>();
    if (Bukkit.isPrimaryThread()) {
      this.completeRead(pageId, future);
      return future;
    }

    final BukkitScheduler scheduler = Bukkit.getScheduler();
    scheduler.runTask(this.plugin, () -> this.completeRead(pageId, future));
    return future;
  }

  public byte[] readPage(final long pageId) {
    return this.readPageAsync(pageId).join();
  }

  public int getQueueSize() {
    return this.writeQueue.size();
  }

  public void shutdown() {
    this.writeQueue.shutdown();
  }

  private void completeRead(final long pageId, final CompletableFuture<byte[]> future) {
    completeFrom(() -> this.readOnMainThread(pageId), future);
  }

  static void completeFrom(final Supplier<byte[]> read, final CompletableFuture<byte[]> future) {
    try {
      final byte[] result = read.get();
      future.complete(result);
    } catch (final Throwable throwable) {
      future.completeExceptionally(throwable);
    }
  }

  private byte[] readOnMainThread(final long pageId) {
    final PageAccessor accessor = this.plugin.getPageAccessor();
    final Optional<byte[]> pending = this.writeQueue.findPendingWrite(pageId);
    return pending.orElseGet(() -> accessor.readPage(pageId));
  }
}
