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

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import me.brandonli.mineswap.page.accessor.PageAccessor;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds page writes that are waiting to be applied, and remembers the newest waiting write of every page so that
 * reads can see it.
 *
 * <p>Writes may be queued from any thread. Applying them is meant for the server's main thread.
 */
public final class PageWriteBuffer {

  private static final Logger LOGGER = LoggerFactory.getLogger(PageWriteBuffer.class);

  private final ConcurrentLinkedQueue<PageWriteTask> queue;
  private final ConcurrentHashMap<Long, PageWriteTask> latest;

  public PageWriteBuffer() {
    this.queue = new ConcurrentLinkedQueue<>();
    this.latest = new ConcurrentHashMap<>();
  }

  public CompletableFuture<Void> queueWrite(final long pageId, final byte[] data) {
    final CompletableFuture<Void> future = new CompletableFuture<>();
    final PageWriteTask task = new PageWriteTask(pageId, data, future);
    this.latest.compute(pageId, (id, previous) -> {
      this.queue.add(task);
      return task;
    });
    return future;
  }

  public Optional<byte[]> findPendingWrite(final long pageId) {
    final @Nullable PageWriteTask task = this.latest.get(pageId);
    if (task == null) {
      return Optional.empty();
    }

    final byte[] copy = task.data().clone();
    return Optional.of(copy);
  }

  public int processBatch(final PageAccessor accessor, final int maxPages, final long maxNanos) {
    final long startTime = System.nanoTime();
    int processed = 0;
    while (processed < maxPages) {
      final @Nullable PageWriteTask task = this.queue.poll();
      if (task == null) {
        break;
      }

      this.apply(accessor, task);
      processed++;
      if (System.nanoTime() - startTime > maxNanos) {
        break;
      }
    }
    return processed;
  }

  public void drain(final PageAccessor accessor) {
    PageWriteTask task;
    while ((task = this.queue.poll()) != null) {
      this.apply(accessor, task);
    }
  }

  public void failAll(final Throwable error) {
    PageWriteTask task;
    while ((task = this.queue.poll()) != null) {
      this.latest.remove(task.pageId(), task);
      task.future().completeExceptionally(error);
    }
  }

  public boolean isEmpty() {
    return this.queue.isEmpty();
  }

  public int size() {
    return this.queue.size();
  }

  private void apply(final PageAccessor accessor, final PageWriteTask task) {
    try {
      accessor.writePage(task.pageId(), task.data());
    } catch (final Throwable throwable) {
      // At shutdown nothing is left to read the future, so an Error would otherwise vanish.
      if (throwable instanceof Error) {
        LOGGER.error("Could not write page {}.", task.pageId(), throwable);
      }

      this.latest.remove(task.pageId(), task);
      task.future().completeExceptionally(throwable);
      return;
    }

    this.latest.remove(task.pageId(), task);
    task.future().complete(null);
  }
}
