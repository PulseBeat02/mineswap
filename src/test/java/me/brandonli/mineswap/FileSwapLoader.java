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

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import me.brandonli.mineswap.api.MineSwapClient;
import me.brandonli.mineswap.api.MineSwapMemorySegment;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Streams one file at a time into swap memory and reports its progress to an observer.
 */
final class FileSwapLoader {

  private static final int CHUNK_BYTES = 4096;
  private static final int CACHED_PAGES = 256;
  private static final long SPARE_BYTES = 4096L;

  private final AtomicBoolean busy;
  private final String url;
  private final Observer observer;
  private final long idleDelayMilliseconds;
  private final ThreadFactory threadFactory;

  interface Observer {
    void loading(String fileName, long size);

    void progress(long bytesLoaded);

    void status(String message);

    void loaded(long milliseconds);

    void failed(String message);

    void idle();
  }

  FileSwapLoader(final String url, final Observer observer, final long idleDelayMilliseconds) {
    this(url, observer, idleDelayMilliseconds, task -> new Thread(task, "FileLoaderThread"));
  }

  FileSwapLoader(
      final String url,
      final Observer observer,
      final long idleDelayMilliseconds,
      final ThreadFactory threadFactory) {
    this.busy = new AtomicBoolean(false);
    this.url = url;
    this.observer = observer;
    this.idleDelayMilliseconds = idleDelayMilliseconds;
    this.threadFactory = threadFactory;
  }

  boolean isBusy() {
    return this.busy.get();
  }

  Optional<Thread> tryStart(final Path file) {
    if (!this.busy.compareAndSet(false, true)) {
      return Optional.empty();
    }

    try {
      final @Nullable Thread thread = this.threadFactory.newThread(() -> this.run(file));
      if (thread == null) {
        this.busy.set(false);
        return Optional.empty();
      }

      thread.start();
      return Optional.of(thread);
    } catch (final RuntimeException | Error exception) {
      this.busy.set(false);
      throw exception;
    }
  }

  boolean load(final Path file) {
    try {
      this.loadFile(file);
      return true;
    } catch (final Throwable throwable) {
      this.observer.failed("Error: " + throwable);
      return false;
    }
  }

  private void run(final Path file) {
    try {
      final boolean loaded = this.load(file);
      if (loaded) {
        this.resetAfterDelay();
      }
    } finally {
      this.busy.set(false);
    }
  }

  private void loadFile(final Path file) throws IOException {
    final long startTime = System.currentTimeMillis();
    final long size = Files.size(file);
    this.observer.loading(String.valueOf(file.getFileName()), size);
    this.observer.status("Connecting to server...");

    try (final MineSwapClient client = new MineSwapClient(this.url);
        final MineSwapMemorySegment mem =
            new MineSwapMemorySegment(client, size + SPARE_BYTES, CACHED_PAGES);
        final InputStream input = Files.newInputStream(file)) {
      this.observer.status("Loading file into Minecraft swap...");
      this.stream(input, mem);
      mem.flushAll();
    }

    final long duration = System.currentTimeMillis() - startTime;
    this.observer.loaded(duration);
  }

  private void stream(final InputStream input, final MineSwapMemorySegment mem) throws IOException {
    long offset = 0;
    byte[] chunk = input.readNBytes(CHUNK_BYTES);
    while (chunk.length > 0) {
      mem.setBytes(offset, chunk);
      offset += chunk.length;
      this.observer.progress(offset);
      chunk = input.readNBytes(CHUNK_BYTES);
    }
  }

  private void resetAfterDelay() {
    try {
      Thread.sleep(this.idleDelayMilliseconds);
    } catch (final InterruptedException exception) {
      final Thread current = Thread.currentThread();
      current.interrupt();
    }

    this.observer.idle();
  }
}
