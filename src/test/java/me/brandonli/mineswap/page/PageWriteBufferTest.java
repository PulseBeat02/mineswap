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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import me.brandonli.mineswap.page.accessor.PageAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class PageWriteBufferTest {

  private static final int BATCH_LIMIT = 100;
  private static final long NO_TIME_LIMIT = Long.MAX_VALUE;

  private FakeAccessor accessor;
  private PageWriteBuffer buffer;

  @BeforeEach
  void setUp() {
    this.accessor = new FakeAccessor();
    this.buffer = new PageWriteBuffer();
  }

  @Test
  void shouldShowAWriteThatIsStillQueued() {
    final byte[] data = this.page(1);
    this.buffer.queueWrite(5, data);

    final Optional<byte[]> pending = this.buffer.findPendingWrite(5);

    assertTrue(pending.isPresent());
    assertArrayEquals(data, pending.orElseThrow());
    assertNotSame(data, pending.orElseThrow());
  }

  @Test
  void shouldShowNothingForAPageWithoutAQueuedWrite() {
    this.buffer.queueWrite(5, this.page(1));

    final Optional<byte[]> pending = this.buffer.findPendingWrite(6);

    assertTrue(pending.isEmpty());
  }

  @Test
  void shouldShowTheNewestWriteOfAPage() {
    final byte[] newest = this.page(2);
    this.buffer.queueWrite(5, this.page(1));
    this.buffer.queueWrite(5, newest);

    this.buffer.processBatch(this.accessor, 1, NO_TIME_LIMIT);

    final Optional<byte[]> pending = this.buffer.findPendingWrite(5);
    assertArrayEquals(newest, pending.orElseThrow());

    this.buffer.processBatch(this.accessor, 1, NO_TIME_LIMIT);
    assertTrue(this.buffer.findPendingWrite(5).isEmpty());
    assertArrayEquals(newest, this.accessor.readPage(5L));
  }

  @Test
  void shouldForgetAWriteOnceItIsApplied() {
    final CompletableFuture<Void> future = this.buffer.queueWrite(5, this.page(1));

    this.buffer.processBatch(this.accessor, BATCH_LIMIT, NO_TIME_LIMIT);

    assertTrue(this.buffer.findPendingWrite(5).isEmpty());
    assertTrue(future.isDone());
    assertFalse(future.isCompletedExceptionally());
  }

  @Test
  void shouldForgetAWriteThatFailed() {
    this.accessor.failing.add(5L);
    final CompletableFuture<Void> future = this.buffer.queueWrite(5, this.page(1));

    this.buffer.processBatch(this.accessor, BATCH_LIMIT, NO_TIME_LIMIT);

    assertTrue(this.buffer.findPendingWrite(5).isEmpty());
    assertThrows(CompletionException.class, future::join);
  }

  @Test
  void shouldKeepApplyingWritesAfterOneFails() {
    this.accessor.failing.add(5L);
    final CompletableFuture<Void> failed = this.buffer.queueWrite(5, this.page(1));
    final CompletableFuture<Void> applied = this.buffer.queueWrite(6, this.page(2));

    this.buffer.processBatch(this.accessor, BATCH_LIMIT, NO_TIME_LIMIT);

    assertTrue(failed.isCompletedExceptionally());
    assertTrue(applied.isDone());
    assertFalse(applied.isCompletedExceptionally());
    assertArrayEquals(this.page(2), this.accessor.readPage(6L));
  }

  @Test
  void shouldFailAndForgetAWriteThatThrowsAnError() {
    this.accessor.erroring.add(5L);
    final CompletableFuture<Void> failed = this.buffer.queueWrite(5, this.page(1));

    this.buffer.processBatch(this.accessor, BATCH_LIMIT, NO_TIME_LIMIT);

    final CompletionException exception = assertThrows(CompletionException.class, failed::join);
    assertInstanceOf(NoSuchMethodError.class, Objects.requireNonNull(exception.getCause()));
    assertTrue(this.buffer.findPendingWrite(5).isEmpty());
  }

  @Test
  void shouldKeepDrainingAfterAWriteThrowsAnError() {
    this.accessor.erroring.add(5L);
    final CompletableFuture<Void> failed = this.buffer.queueWrite(5, this.page(1));
    final CompletableFuture<Void> applied = this.buffer.queueWrite(6, this.page(2));

    this.buffer.drain(this.accessor);

    assertTrue(failed.isCompletedExceptionally());
    assertTrue(applied.isDone());
    assertFalse(applied.isCompletedExceptionally());
    assertArrayEquals(this.page(2), this.accessor.readPage(6L));
  }

  @Test
  void shouldApplyEveryQueuedWriteWhenDraining() {
    this.buffer.queueWrite(1, this.page(1));
    this.buffer.queueWrite(2, this.page(2));

    this.buffer.drain(this.accessor);

    assertEquals(2, this.accessor.pages.size());
    assertTrue(this.buffer.isEmpty());
  }

  @Test
  void shouldFailEveryQueuedWriteAndForgetThem() {
    final CompletableFuture<Void> future = this.buffer.queueWrite(1, this.page(1));

    this.buffer.failAll(new AssertionError("stopped"));

    assertTrue(future.isCompletedExceptionally());
    assertTrue(this.buffer.findPendingWrite(1).isEmpty());
    assertTrue(this.buffer.isEmpty());
  }

  private byte[] page(final int marker) {
    final byte[] data = new byte[Page.PAGE_SIZE_BYTES];
    data[0] = (byte) marker;
    return data;
  }

  private static final class FakeAccessor implements PageAccessor {

    private final Map<Long, byte[]> pages = new HashMap<>();
    private final Set<Long> failing = new HashSet<>();
    private final Set<Long> erroring = new HashSet<>();

    @Override
    public void writePage(final long pageId, final byte[] data) {
      if (this.failing.contains(pageId)) {
        throw new IllegalStateException("Cannot write page " + pageId);
      }

      if (this.erroring.contains(pageId)) {
        throw new NoSuchMethodError("Cannot write page " + pageId);
      }

      this.pages.put(pageId, data);
    }

    @Override
    public byte[] readPage(final long pageId) {
      return this.pages.getOrDefault(pageId, new byte[Page.PAGE_SIZE_BYTES]);
    }
  }
}
