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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.ReentrantLock;
import me.brandonli.mineswap.page.Page;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * A byte-addressable memory backed by pages that live on a MineSwap server.
 *
 * <p>Pages are cached up to a limit, and the least recently used page is evicted first. A dirty page is written back
 * asynchronously when it is evicted, and is remembered until the server confirms the write: touching it again reuses
 * the remembered data, writes of one page reach the server in order, and a failed write is retried by the next
 * {@link #flushAll()} or {@link #close()}. Only when every slot for unconfirmed writes holds a failed one does an
 * eviction retry the oldest itself and report its failure, and a flush stop without trying the remaining pages.
 *
 * <p>This class is thread-safe. Every access takes one lock, so threads are serialized.
 */
public final class MineSwapMemorySegment implements MemorySegment {

  private static final int PREFETCH_PAGES = 4;
  private static final int MAX_PREFETCHED_PAGES = 8;
  private static final int MAX_PENDING_WRITES = 32;

  private final ReentrantLock lock;
  private final LinkedHashMap<Long, PageFrame> cache;
  private final LinkedHashMap<Long, CompletableFuture<byte[]>> prefetchQueue;
  private final LinkedHashMap<Long, PendingWrite> pendingWrites;
  private final MineSwapClient client;
  private final long sizeBytes;
  private final int maxPages;

  private long recentPageId;
  private @Nullable PageFrame recentFrame;

  private static final class PageFrame {
    private final byte[] data;
    private boolean dirty;

    PageFrame(final byte[] data) {
      this.data = data;
    }
  }

  private static final class PendingWrite {
    private final long pageId;
    private final byte[] data;
    private final PageFrame frame;
    private final CompletableFuture<Void> future;

    PendingWrite(
        final long pageId,
        final byte[] data,
        final PageFrame frame,
        final CompletableFuture<Void> future) {
      this.pageId = pageId;
      this.data = data;
      this.frame = frame;
      this.future = future;
    }
  }

  public MineSwapMemorySegment(
      final MineSwapClient client, final long sizeBytes, final int maxCachedPages) {
    Preconditions.checkNotNull(client, "Client cannot be null");
    Preconditions.checkArgument(sizeBytes >= 0, "Size %s cannot be negative", sizeBytes);
    Preconditions.checkArgument(
        maxCachedPages > 0, "Max cached pages %s must be positive", maxCachedPages);

    this.client = client;
    this.sizeBytes = sizeBytes;
    this.maxPages = maxCachedPages;
    this.lock = new ReentrantLock();
    this.cache = new LinkedHashMap<>(16, 0.75f, true);
    this.prefetchQueue = new LinkedHashMap<>();
    this.pendingWrites = new LinkedHashMap<>();
  }

  private PageFrame page(final long pageId) {
    final @Nullable PageFrame recent = this.recentFrame;
    if (recent != null && this.recentPageId == pageId) {
      return recent;
    }

    final @Nullable PageFrame cached = this.cache.get(pageId);
    if (cached != null) {
      this.remember(pageId, cached);
      return cached;
    }

    this.settlePendingWrites();
    final PageFrame frame = this.loadFrame(pageId);
    this.evictOverflow();
    this.cache.put(pageId, frame);
    this.remember(pageId, frame);
    this.prefetchAhead(pageId);
    return frame;
  }

  private void remember(final long pageId, final PageFrame frame) {
    this.recentPageId = pageId;
    this.recentFrame = frame;
  }

  private PageFrame loadFrame(final long pageId) {
    final @Nullable PendingWrite write = this.pendingWrites.get(pageId);
    if (write != null) {
      return this.reuseWrite(write);
    }

    final @Nullable CompletableFuture<byte[]> prefetched = this.prefetchQueue.remove(pageId);
    if (prefetched == null) {
      return new PageFrame(this.client.readPage(pageId));
    }

    return new PageFrame(this.awaitPrefetch(pageId, prefetched));
  }

  private PageFrame reuseWrite(final PendingWrite write) {
    final PageFrame frame = new PageFrame(write.data.clone());
    frame.dirty = !this.isSuccessful(write.future);
    if (write.future.isDone()) {
      this.forget(write);
    }

    return frame;
  }

  private byte[] awaitPrefetch(final long pageId, final CompletableFuture<byte[]> prefetched) {
    try {
      return prefetched.join();
    } catch (final CompletionException | CancellationException exception) {
      return this.client.readPage(pageId);
    }
  }

  private void prefetchAhead(final long currentPageId) {
    final long finalPageId = (this.sizeBytes - 1) / Page.PAGE_SIZE_BYTES;
    for (int i = 1; i <= PREFETCH_PAGES; i++) {
      final long nextPageId = currentPageId + i;
      if (nextPageId > finalPageId) {
        break;
      }

      if (this.cache.containsKey(nextPageId)
          || this.prefetchQueue.containsKey(nextPageId)
          || this.pendingWrites.containsKey(nextPageId)) {
        continue;
      }

      final CompletableFuture<byte[]> future = this.client.readPageAsync(nextPageId);
      this.prefetchQueue.put(nextPageId, future);
      this.trimPrefetchQueue();
    }
  }

  private void trimPrefetchQueue() {
    while (this.prefetchQueue.size() > MAX_PREFETCHED_PAGES) {
      final Iterator<CompletableFuture<byte[]>> iterator =
          this.prefetchQueue.values().iterator();
      final CompletableFuture<byte[]> eldest = iterator.next();
      iterator.remove();
      eldest.cancel(true);
    }
  }

  private void clearPrefetchQueue() {
    for (final CompletableFuture<byte[]> future : this.prefetchQueue.values()) {
      future.cancel(true);
    }
    this.prefetchQueue.clear();
  }

  private void evictOverflow() {
    while (this.cache.size() >= this.maxPages) {
      this.evictEldest();
    }
  }

  private void evictEldest() {
    final Iterator<Map.Entry<Long, PageFrame>> iterator = this.cache.entrySet().iterator();
    final Map.Entry<Long, PageFrame> eldest = iterator.next();
    final long pageId = eldest.getKey();
    final PageFrame frame = eldest.getValue();
    if (frame.dirty) {
      this.startWrite(pageId, frame);
    }

    iterator.remove();
    if (this.recentFrame == frame) {
      this.recentFrame = null;
    }
  }

  private void startWrite(final long pageId, final PageFrame frame) {
    final @Nullable PendingWrite previous = this.pendingWrites.get(pageId);
    if (previous == null) {
      this.awaitEvictionSlot();
    } else {
      this.awaitFailure(previous.future);
    }

    this.sendWrite(pageId, frame.data.clone(), frame);
  }

  private void awaitEvictionSlot() {
    this.settlePendingWrites();
    if (this.awaitFreeSlot()) {
      return;
    }

    final PendingWrite oldest = this.pendingWrites.values().iterator().next();
    this.client.writePage(oldest.pageId, oldest.data);
    this.forget(oldest);
  }

  private boolean awaitFreeSlot() {
    while (this.pendingWrites.size() >= MAX_PENDING_WRITES) {
      final Optional<PendingWrite> running =
          this.pendingWrites.values().stream().filter(write -> !write.future.isDone()).findFirst();
      running.ifPresent(write -> this.awaitFailure(write.future));
      this.pendingWrites.values().removeIf(write -> this.isSuccessful(write.future));
      if (running.isEmpty()) {
        break;
      }
    }

    return this.pendingWrites.size() < MAX_PENDING_WRITES;
  }

  private PendingWrite sendWrite(final long pageId, final byte[] data, final PageFrame frame) {
    final CompletableFuture<Void> future = this.client.writePageAsync(pageId, data);
    final PendingWrite write = new PendingWrite(pageId, data, frame, future);
    this.pendingWrites.remove(pageId);
    this.pendingWrites.put(pageId, write);
    return write;
  }

  private void settlePendingWrites() {
    this.pendingWrites.values().removeIf(this::isSettled);
  }

  // A cached page with an unconfirmed write is always dirty, so the cache still owns its data.
  private boolean isSettled(final PendingWrite write) {
    return write.future.isDone()
        && (this.isSuccessful(write.future) || this.cache.containsKey(write.pageId));
  }

  private void forget(final PendingWrite write) {
    this.pendingWrites.remove(write.pageId, write);
  }

  private boolean isSuccessful(final CompletableFuture<Void> future) {
    return future.isDone() && !future.isCompletedExceptionally();
  }

  private @Nullable Throwable awaitFailure(final CompletableFuture<Void> future) {
    try {
      future.join();
      return null;
    } catch (final CompletionException | CancellationException exception) {
      return exception;
    }
  }

  private void flushLocked() {
    final List<RuntimeException> failures = new ArrayList<>();
    this.retryEvictedWrites(failures);

    final List<PendingWrite> flushes = this.startFlushes(failures);
    for (final PendingWrite flush : flushes) {
      this.finishFlush(flush, failures);
    }

    this.throwFailures(failures);
  }

  private void retryEvictedWrites(final List<RuntimeException> failures) {
    for (final PendingWrite write : this.pendingWrites.values()) {
      this.awaitFailure(write.future);
    }
    this.settlePendingWrites();

    final List<PendingWrite> retries = new ArrayList<>();
    for (final PendingWrite write : List.copyOf(this.pendingWrites.values())) {
      try {
        retries.add(this.sendWrite(write.pageId, write.data, write.frame));
      } catch (final RuntimeException exception) {
        failures.add(exception);
      }
    }

    for (final PendingWrite retry : retries) {
      this.finishRetry(retry, failures);
    }
  }

  private void finishRetry(final PendingWrite retry, final List<RuntimeException> failures) {
    final @Nullable Throwable failure = this.awaitFailure(retry.future);
    if (failure == null) {
      this.forget(retry);
    } else {
      failures.add(this.retryFailure(retry.pageId, failure));
    }
  }

  // Throws what the blocking MineSwapClient.writePage() would.
  private RuntimeException retryFailure(final long pageId, final Throwable failure) {
    final @Nullable Throwable cause = failure.getCause();
    if (cause instanceof final IOException exception) {
      return new UncheckedIOException(exception);
    }

    if (cause instanceof final RuntimeException exception) {
      return exception;
    }

    return this.writeFailure(pageId, failure);
  }

  private RuntimeException writeFailure(final long pageId, final Throwable failure) {
    final String message = "Page %d could not be written".formatted(pageId);
    return new IllegalStateException(message, failure);
  }

  private List<PendingWrite> startFlushes(final List<RuntimeException> failures) {
    final List<PendingWrite> flushes = new ArrayList<>();
    for (final Map.Entry<Long, PageFrame> entry : this.cache.entrySet()) {
      final PageFrame frame = entry.getValue();
      if (!frame.dirty) {
        continue;
      }

      if (!this.awaitFreeSlot()) {
        break;
      }

      try {
        flushes.add(this.sendWrite(entry.getKey(), frame.data.clone(), frame));
      } catch (final RuntimeException exception) {
        failures.add(exception);
      }
    }
    return flushes;
  }

  private void finishFlush(final PendingWrite flush, final List<RuntimeException> failures) {
    final @Nullable Throwable failure = this.awaitFailure(flush.future);
    if (failure == null) {
      flush.frame.dirty = false;
    } else {
      failures.add(this.writeFailure(flush.pageId, failure));
    }

    this.forget(flush);
  }

  private void throwFailures(final List<RuntimeException> failures) {
    if (failures.isEmpty()) {
      return;
    }

    final RuntimeException first = failures.get(0);
    for (int i = 1; i < failures.size(); i++) {
      first.addSuppressed(failures.get(i));
    }
    throw first;
  }

  @Override
  public void flushAll() {
    this.lock.lock();
    try {
      this.flushLocked();
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void close() {
    this.lock.lock();
    try {
      this.flushLocked();
    } finally {
      this.clearPrefetchQueue();
      this.client.close();
      this.lock.unlock();
    }
  }

  int getPrefetchedPageCount() {
    this.lock.lock();
    try {
      return this.prefetchQueue.size();
    } finally {
      this.lock.unlock();
    }
  }

  private void check(final long address, final int bytes) {
    if (address < 0 || bytes < 0 || address > this.sizeBytes - bytes) {
      throw new IndexOutOfBoundsException("address=" + address);
    }
  }

  private long pageId(final long address) {
    return address / Page.PAGE_SIZE_BYTES;
  }

  private int offset(final long address) {
    return (int) (address % Page.PAGE_SIZE_BYTES);
  }

  @Override
  public byte getByte(final long addr) {
    this.check(addr, 1);
    this.lock.lock();
    try {
      final PageFrame frame = this.page(this.pageId(addr));
      return frame.data[this.offset(addr)];
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void setByte(final long address, final byte value) {
    this.check(address, 1);
    this.lock.lock();
    try {
      final PageFrame frame = this.page(this.pageId(address));
      frame.data[this.offset(address)] = value;
      frame.dirty = true;
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public byte[] getBytes(final long address, final int length) {
    this.check(address, length);
    this.lock.lock();
    try {
      final byte[] result = new byte[length];
      int remaining = length;
      int destOffset = 0;
      long currentAddr = address;
      while (remaining > 0) {
        final PageFrame frame = this.page(this.pageId(currentAddr));
        final int pageOffset = this.offset(currentAddr);
        final int bytesInPage = Math.min(remaining, Page.PAGE_SIZE_BYTES - pageOffset);
        System.arraycopy(frame.data, pageOffset, result, destOffset, bytesInPage);
        remaining -= bytesInPage;
        destOffset += bytesInPage;
        currentAddr += bytesInPage;
      }
      return result;
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void setBytes(final long address, final byte[] data) {
    this.check(address, data.length);
    this.lock.lock();
    try {
      int remaining = data.length;
      int srcOffset = 0;
      long currentAddr = address;
      while (remaining > 0) {
        final PageFrame frame = this.page(this.pageId(currentAddr));
        final int pageOffset = this.offset(currentAddr);
        final int bytesInPage = Math.min(remaining, Page.PAGE_SIZE_BYTES - pageOffset);
        System.arraycopy(data, srcOffset, frame.data, pageOffset, bytesInPage);
        frame.dirty = true;
        remaining -= bytesInPage;
        srcOffset += bytesInPage;
        currentAddr += bytesInPage;
      }
    } finally {
      this.lock.unlock();
    }
  }

  private ByteBuffer buf(final byte[] data) {
    return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
  }

  private boolean crossesPageBoundary(final long address, final int bytes) {
    return this.pageId(address) != this.pageId(address + bytes - 1);
  }

  private byte[] readBytesRaw(final long address, final int count) {
    final byte[] result = new byte[count];
    for (int i = 0; i < count; i++) {
      result[i] = this.getByte(address + i);
    }
    return result;
  }

  private void writeBytesRaw(final long address, final byte[] bytes) {
    for (int i = 0; i < bytes.length; i++) {
      this.setByte(address + i, bytes[i]);
    }
  }

  @Override
  public int getInt(final long address) {
    this.check(address, 4);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 4)) {
        return ByteBuffer.wrap(this.readBytesRaw(address, 4))
            .order(ByteOrder.LITTLE_ENDIAN)
            .getInt();
      }
      final PageFrame frame = this.page(this.pageId(address));
      return this.buf(frame.data).getInt(this.offset(address));
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void setInt(final long address, final int value) {
    this.check(address, 4);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 4)) {
        final byte[] bytes = new byte[4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(value);
        this.writeBytesRaw(address, bytes);
        return;
      }
      final PageFrame frame = this.page(this.pageId(address));
      this.buf(frame.data).putInt(this.offset(address), value);
      frame.dirty = true;
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public char getChar(final long address) {
    this.check(address, 2);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 2)) {
        return ByteBuffer.wrap(this.readBytesRaw(address, 2))
            .order(ByteOrder.LITTLE_ENDIAN)
            .getChar();
      }
      final PageFrame frame = this.page(this.pageId(address));
      return this.buf(frame.data).getChar(this.offset(address));
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void setChar(final long address, final char value) {
    this.check(address, 2);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 2)) {
        final byte[] bytes = new byte[2];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putChar(value);
        this.writeBytesRaw(address, bytes);
        return;
      }
      final PageFrame frame = this.page(this.pageId(address));
      this.buf(frame.data).putChar(this.offset(address), value);
      frame.dirty = true;
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public long getLong(final long address) {
    this.check(address, 8);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 8)) {
        return ByteBuffer.wrap(this.readBytesRaw(address, 8))
            .order(ByteOrder.LITTLE_ENDIAN)
            .getLong();
      }
      final PageFrame frame = this.page(this.pageId(address));
      return this.buf(frame.data).getLong(this.offset(address));
    } finally {
      this.lock.unlock();
    }
  }

  @Override
  public void setLong(final long address, final long value) {
    this.check(address, 8);
    this.lock.lock();
    try {
      if (this.crossesPageBoundary(address, 8)) {
        final byte[] bytes = new byte[8];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(value);
        this.writeBytesRaw(address, bytes);
        return;
      }
      final PageFrame frame = this.page(this.pageId(address));
      this.buf(frame.data).putLong(this.offset(address), value);
      frame.dirty = true;
    } finally {
      this.lock.unlock();
    }
  }
}
