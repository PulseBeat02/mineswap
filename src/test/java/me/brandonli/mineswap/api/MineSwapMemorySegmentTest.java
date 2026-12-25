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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import me.brandonli.mineswap.page.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class MineSwapMemorySegmentTest {

  private static final long PAGE = Page.PAGE_SIZE_BYTES;

  private static final int PENDING_WRITE_DELAY = 500;

  private static final int ALTERNATIONS = 12;
  private static final int ALTERNATING_WRITE_DELAY = 50;

  private static final int FAILURE_ARRIVAL_MILLISECONDS = 300;
  private static final int RETRY_DELAY = 300;

  private static final int PENDING_WRITE_SLOTS = 32;
  private static final int LARGE_CACHE = 40;
  private static final int ALWAYS_FAIL = 1_000_000;

  private static final int THREADS = 4;
  private static final int PAGES_PER_THREAD = 4;
  private static final int OPERATIONS_PER_THREAD = 60;
  private static final int THREAD_VALUE_STEP = 1000;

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
  void shouldReadAnEvictedPageWhileItsWriteIsStillPending() {
    this.stub.queuePutDelay(PENDING_WRITE_DELAY);
    final MineSwapMemorySegment segment = this.createSegment(3, 1);
    segment.setByte(0, (byte) 5);
    segment.getByte(PAGE);

    final byte value = segment.getByte(0);

    assertEquals(5, value);
  }

  @Test
  void shouldWriteOnePageInOrder() {
    this.stub.queuePutDelay(PENDING_WRITE_DELAY);
    final MineSwapMemorySegment segment = this.createSegment(3, 1);
    segment.setByte(0, (byte) 1);
    segment.getByte(PAGE);
    segment.setByte(0, (byte) 2);
    segment.getByte(PAGE);
    segment.flushAll();

    final List<String> applied = this.stub.getAppliedWrites();
    assertEquals(List.of("0:1", "0:2"), applied);

    final byte stored = this.stub.getPage(0)[0];
    assertEquals(2, stored);
  }

  @Test
  void shouldAllowOnlyOneOutstandingWritePerPage() {
    for (int i = 0; i < ALTERNATIONS; i++) {
      this.stub.queuePutDelay(ALTERNATING_WRITE_DELAY);
    }

    final MineSwapMemorySegment segment = this.createSegment(2, 1);
    for (int i = 0; i < ALTERNATIONS; i++) {
      segment.setByte((i % 2) * PAGE, (byte) (i + 1));
    }

    final long puts = this.stub.getRequests().stream().filter(request -> request.startsWith("PUT")).count();
    assertTrue(puts >= ALTERNATIONS - 3, "PUTs sent while alternating: " + puts);

    segment.flushAll();
    assertEquals(ALTERNATIONS, this.stub.getPage(1)[0]);
    assertEquals(ALTERNATIONS - 1, this.stub.getPage(0)[0]);
  }

  @Test
  void shouldRetryAnEvictedWriteThatFailed() {
    this.stub.failPuts(1);
    final MineSwapMemorySegment segment = this.createSegment(3, 1);
    segment.setByte(0, (byte) 9);
    segment.getByte(PAGE);

    segment.flushAll();

    final byte stored = this.stub.getPage(0)[0];
    assertEquals(9, stored);
  }

  @Test
  void shouldKeepAnEvictedWriteThatKeepsFailing() {
    this.stub.failPuts(1000);
    final MineSwapMemorySegment segment = this.createSegment(3, 1);
    segment.setByte(0, (byte) 9);
    segment.getByte(PAGE);

    assertThrows(RuntimeException.class, segment::flushAll);

    this.stub.failPuts(0);
    segment.flushAll();
    final byte stored = this.stub.getPage(0)[0];
    assertEquals(9, stored);
  }

  @Test
  void shouldKeepADirtyPageWhenItsFlushFails() {
    this.stub.failPuts(1000);
    final MineSwapMemorySegment segment = this.createSegment(3, 2);
    segment.setByte(0, (byte) 3);

    assertThrows(RuntimeException.class, segment::flushAll);

    this.stub.failPuts(0);
    segment.flushAll();
    final byte stored = this.stub.getPage(0)[0];
    assertEquals(3, stored);
  }

  @Test
  void shouldWaitForEvictedPagesWhenFlushing() {
    this.stub.queuePutDelay(PENDING_WRITE_DELAY);
    final MineSwapMemorySegment segment = this.createSegment(3, 1);
    segment.setByte(0, (byte) 4);
    segment.getByte(PAGE);

    segment.flushAll();

    assertEquals(List.of("0:4"), this.stub.getAppliedWrites());
  }

  @Test
  void shouldCloseTheClientWhenTheFlushFails() {
    this.stub.failPuts(1000);
    final MineSwapMemorySegment segment = this.createSegment(3, 2);
    segment.setByte(0, (byte) 1);

    assertThrows(RuntimeException.class, segment::close);

    assertThrows(RuntimeException.class, () -> this.client.readPage(0));
  }

  @Test
  void shouldBoundThePrefetchedPages() {
    final MineSwapMemorySegment segment = this.createSegment(100, 2);
    for (int page = 0; page < 50; page += 10) {
      segment.getByte(page * PAGE);
    }

    final int prefetched = segment.getPrefetchedPageCount();
    assertEquals(8, prefetched);
  }

  @Test
  void shouldNotRequestPagesPastTheEnd() throws InterruptedException {
    final MineSwapMemorySegment segment = this.createSegment(2, 2);
    segment.getByte(0);
    segment.getByte(PAGE);
    Thread.sleep(200);

    final List<String> requests = this.stub.getRequests();
    assertEquals(List.of("GET 0", "GET 1"), requests.stream().sorted().toList());
  }

  @Test
  void shouldRejectInvalidArguments() {
    assertThrows(IllegalArgumentException.class, () -> new MineSwapMemorySegment(this.client, 10, 0));
    assertThrows(IllegalArgumentException.class, () -> new MineSwapMemorySegment(this.client, 10, -1));
    assertThrows(IllegalArgumentException.class, () -> new MineSwapMemorySegment(this.client, -1, 1));
  }

  @Test
  void shouldRejectAddressesThatOverflow() {
    final MineSwapMemorySegment segment = this.createSegment(2, 2);

    assertThrows(IndexOutOfBoundsException.class, () -> segment.getInt(Long.MAX_VALUE - 1));
    assertThrows(IndexOutOfBoundsException.class, () -> segment.getBytes(Long.MAX_VALUE, 8));
    assertThrows(IndexOutOfBoundsException.class, () -> segment.setByte(-1, (byte) 0));
    assertThrows(IndexOutOfBoundsException.class, () -> segment.getLong(2 * PAGE - 4));
  }

  @Test
  void shouldKeepEveryWriteWhenSeveralThreadsShareTheSegment() throws Exception {
    final MineSwapMemorySegment segment = this.createSegment(THREADS * PAGES_PER_THREAD, PAGES_PER_THREAD);
    final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
    try {
      final List<Future<?>> futures = new ArrayList<>();
      for (int thread = 0; thread < THREADS; thread++) {
        final int owner = thread;
        futures.add(pool.submit(() -> this.hammer(segment, owner)));
      }

      for (final Future<?> future : futures) {
        future.get();
      }
    } finally {
      pool.shutdownNow();
    }

    this.verify(segment);
    segment.flushAll();
    this.verifyStored();
  }

  @Test
  void shouldServeOtherPagesWhileAnEvictedWriteKeepsFailing() throws InterruptedException {
    this.stub.failPage(0);
    final MineSwapMemorySegment segment = this.createSegment(10, 1);
    segment.setByte(0, (byte) 5);
    segment.getByte(PAGE);
    Thread.sleep(FAILURE_ARRIVAL_MILLISECONDS);

    assertDoesNotThrow(() -> segment.getByte(6 * PAGE));
    final byte unsaved = segment.getByte(0);
    assertEquals(5, unsaved);

    assertDoesNotThrow(() -> segment.getByte(7 * PAGE));
    this.stub.recoverPage(0);
    segment.flushAll();
    final byte stored = this.stub.getPage(0)[0];
    assertEquals(5, stored);
  }

  @Test
  void shouldRetryFailedEvictedWritesAtTheSameTime() throws InterruptedException {
    this.stub.failPuts(ALWAYS_FAIL);
    final MineSwapMemorySegment segment = this.createSegment(10, 1);
    this.writeMarkers(segment, 4);
    segment.getByte(4 * PAGE);
    Thread.sleep(FAILURE_ARRIVAL_MILLISECONDS);

    this.stub.failPuts(0);
    this.stub.setPutDelayMilliseconds(RETRY_DELAY);
    this.stub.resetPeakRunningPuts();
    segment.flushAll();

    final int peak = this.stub.getPeakRunningPuts();
    assertTrue(peak > 1, "Concurrent PUTs: " + peak);
    this.assertMarkersStored(4);
  }

  @Test
  void shouldStopAFlushOnceEverySlotHoldsAFailedEvictedWrite() throws InterruptedException {
    final int pages = PENDING_WRITE_SLOTS + LARGE_CACHE;
    this.stub.failPuts(ALWAYS_FAIL);
    final MineSwapMemorySegment segment = this.createSegment(pages, LARGE_CACHE);
    this.writeMarkers(segment, pages);
    Thread.sleep(FAILURE_ARRIVAL_MILLISECONDS);
    final long putsBefore = this.countPuts();

    assertThrows(RuntimeException.class, segment::flushAll);
    assertEquals(PENDING_WRITE_SLOTS, this.countPuts() - putsBefore);

    this.stub.failPuts(0);
    segment.flushAll();
    this.assertMarkersStored(pages);
  }

  @Test
  void shouldStopAFlushOnceEverySlotHoldsAFailedFlushWrite() {
    this.stub.failPuts(ALWAYS_FAIL);
    final MineSwapMemorySegment segment = this.createSegment(LARGE_CACHE, LARGE_CACHE);
    this.writeMarkers(segment, LARGE_CACHE);

    assertThrows(RuntimeException.class, segment::flushAll);
    assertEquals(PENDING_WRITE_SLOTS, this.countPuts());

    this.stub.failPuts(0);
    segment.flushAll();
    this.assertMarkersStored(LARGE_CACHE);
  }

  @Test
  void shouldKeepThePageWhenNoSlotCanBeFreedForItsEviction() {
    final int pages = PENDING_WRITE_SLOTS + 1;
    this.stub.failPuts(ALWAYS_FAIL);
    final MineSwapMemorySegment segment = this.createSegment(pages + 1, 1);
    this.writeMarkers(segment, pages);

    assertThrows(IllegalStateException.class, () -> segment.getByte(pages * PAGE));
    final byte cached = segment.getByte(PENDING_WRITE_SLOTS * PAGE);
    assertEquals((byte) pages, cached);

    this.stub.failPuts(0);
    segment.flushAll();
    this.assertMarkersStored(pages);
  }

  private void writeMarkers(final MineSwapMemorySegment segment, final int pages) {
    for (int page = 0; page < pages; page++) {
      segment.setByte(page * PAGE, (byte) (page + 1));
    }
  }

  private void assertMarkersStored(final int pages) {
    for (int page = 0; page < pages; page++) {
      final byte stored = this.stub.getPage(page)[0];
      assertEquals((byte) (page + 1), stored, "Page " + page);
    }
  }

  private long countPuts() {
    return this.stub.getRequests().stream().filter(request -> request.startsWith("PUT")).count();
  }

  private MineSwapMemorySegment createSegment(final int pages, final int maxCachedPages) {
    return new MineSwapMemorySegment(this.client, pages * PAGE, maxCachedPages);
  }

  private void hammer(final MineSwapMemorySegment segment, final int owner) {
    for (int operation = 0; operation < OPERATIONS_PER_THREAD; operation++) {
      final int page = owner * PAGES_PER_THREAD + operation % PAGES_PER_THREAD;
      final int value = owner * THREAD_VALUE_STEP + operation;
      segment.setInt(page * PAGE + owner * 4L, value);
    }
  }

  private int expectedValue(final int owner, final int pageInThread) {
    int last = pageInThread;
    while (last + PAGES_PER_THREAD < OPERATIONS_PER_THREAD) {
      last += PAGES_PER_THREAD;
    }
    return owner * THREAD_VALUE_STEP + last;
  }

  private void verify(final MineSwapMemorySegment segment) {
    for (int owner = 0; owner < THREADS; owner++) {
      for (int pageInThread = 0; pageInThread < PAGES_PER_THREAD; pageInThread++) {
        final long page = (long) owner * PAGES_PER_THREAD + pageInThread;
        final int actual = segment.getInt(page * PAGE + owner * 4L);
        assertEquals(this.expectedValue(owner, pageInThread), actual);
      }
    }
  }

  private void verifyStored() {
    for (int owner = 0; owner < THREADS; owner++) {
      for (int pageInThread = 0; pageInThread < PAGES_PER_THREAD; pageInThread++) {
        final long page = (long) owner * PAGES_PER_THREAD + pageInThread;
        final byte[] stored = this.stub.getPage(page);
        final int actual = ByteBuffer.wrap(stored).order(ByteOrder.LITTLE_ENDIAN).getInt(owner * 4);
        assertEquals(this.expectedValue(owner, pageInThread), actual);
      }
    }
  }
}
