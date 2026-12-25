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
package me.brandonli.mineswap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import me.brandonli.mineswap.api.StubPageServer;
import me.brandonli.mineswap.page.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FileSwapLoaderTest {

  private static final int FILE_SIZE = 3 * Page.PAGE_SIZE_BYTES + 123;
  private static final long TIMEOUT_SECONDS = 10;

  @TempDir
  Path directory;

  private StubPageServer stub;
  private RecordingObserver observer;
  private Path file;
  private byte[] content;

  @BeforeEach
  void setUp() throws IOException {
    this.stub = new StubPageServer();
    this.observer = new RecordingObserver();
    this.content = new byte[FILE_SIZE];
    new Random(7).nextBytes(this.content);
    this.file = this.directory.resolve("dropped.bin");
    Files.write(this.file, this.content);
  }

  @AfterEach
  void tearDown() {
    this.stub.close();
  }

  @Test
  void shouldStreamTheFileIntoSwapMemory() {
    final FileSwapLoader loader = new FileSwapLoader(this.stub.getUrl(), this.observer, 0);

    final boolean loaded = loader.load(this.file);

    assertTrue(loaded);
    assertEquals(FILE_SIZE, this.observer.progress.get());
    assertEquals(1, this.observer.loadedCount.get());
    assertEquals(0, this.observer.failedCount.get());

    final byte[] stored = new byte[FILE_SIZE];
    for (int page = 0; page < 4; page++) {
      final byte[] pageData = this.stub.getPage(page);
      final int offset = page * Page.PAGE_SIZE_BYTES;
      final int length = Math.min(Page.PAGE_SIZE_BYTES, FILE_SIZE - offset);
      System.arraycopy(pageData, 0, stored, offset, length);
    }
    assertArrayEquals(this.content, stored);
  }

  @Test
  void shouldReportARefusedConnectionAsAFailure() throws IOException {
    final int port = this.findUnusedPort();
    final FileSwapLoader loader = new FileSwapLoader("http://127.0.0.1:" + port, this.observer, 0);

    final boolean loaded = loader.load(this.file);

    assertFalse(loaded);
    assertNotNull(this.observer.failure.get());
    assertEquals(0, this.observer.loadedCount.get());
  }

  @Test
  void shouldKeepTheErrorVisibleInsteadOfGoingIdle() throws Exception {
    final int port = this.findUnusedPort();
    final FileSwapLoader loader = new FileSwapLoader("http://127.0.0.1:" + port, this.observer, 0);

    final Optional<Thread> thread = loader.tryStart(this.file);
    thread.orElseThrow().join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

    assertEquals(1, this.observer.failedCount.get());
    assertEquals(0, this.observer.idleCount.get());
    assertFalse(loader.isBusy());
  }

  @Test
  void shouldRejectASecondLoadWhileOneIsRunning() throws Exception {
    final FileSwapLoader loader = new FileSwapLoader(this.stub.getUrl(), this.observer, 0);
    this.observer.blockProgress();

    final Optional<Thread> first = loader.tryStart(this.file);
    assertTrue(this.observer.progressStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertTrue(loader.isBusy());
    assertTrue(loader.tryStart(this.file).isEmpty());

    this.observer.releaseProgress();
    first.orElseThrow().join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
    assertFalse(loader.isBusy());
    assertEquals(1, this.observer.loadedCount.get());
    assertEquals(1, this.observer.idleCount.get());
  }

  @Test
  void shouldAcceptANewLoadAfterAThreadFailsToStart() throws Exception {
    final AtomicInteger threads = new AtomicInteger();
    final ThreadFactory factory = task -> threads.getAndIncrement() == 0 ? new UnstartableThread() : new Thread(task);
    final FileSwapLoader loader = new FileSwapLoader(this.stub.getUrl(), this.observer, 0, factory);

    assertThrows(OutOfMemoryError.class, () -> loader.tryStart(this.file));
    assertFalse(loader.isBusy());

    final Optional<Thread> second = loader.tryStart(this.file);
    second.orElseThrow().join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
    assertEquals(1, this.observer.loadedCount.get());
  }

  private int findUnusedPort() throws IOException {
    try (final ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private static final class UnstartableThread extends Thread {

    @Override
    public void start() {
      throw new OutOfMemoryError("unable to create native thread");
    }
  }

  private static final class RecordingObserver implements FileSwapLoader.Observer {

    private final AtomicLong progress = new AtomicLong();
    private final AtomicInteger loadedCount = new AtomicInteger();
    private final AtomicInteger failedCount = new AtomicInteger();
    private final AtomicInteger idleCount = new AtomicInteger();
    private final AtomicReference<String> failure = new AtomicReference<>();
    private final CountDownLatch progressStarted = new CountDownLatch(1);

    private volatile CountDownLatch progressGate = new CountDownLatch(0);

    void blockProgress() {
      this.progressGate = new CountDownLatch(1);
    }

    void releaseProgress() {
      this.progressGate.countDown();
    }

    @Override
    public void loading(final String fileName, final long size) {}

    @Override
    public void progress(final long bytesLoaded) {
      this.progress.set(bytesLoaded);
      this.progressStarted.countDown();
      try {
        this.progressGate.await();
      } catch (final InterruptedException exception) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void status(final String message) {}

    @Override
    public void loaded(final long milliseconds) {
      this.loadedCount.incrementAndGet();
    }

    @Override
    public void failed(final String message) {
      this.failure.set(message);
      this.failedCount.incrementAndGet();
    }

    @Override
    public void idle() {
      this.idleCount.incrementAndGet();
    }
  }
}
