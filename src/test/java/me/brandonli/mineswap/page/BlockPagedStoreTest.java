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

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

final class BlockPagedStoreTest {

  @Test
  void shouldFailTheReadWhenItThrowsAnError() {
    final CompletableFuture<byte[]> future = new CompletableFuture<>();

    BlockPagedStore.completeFrom(
        () -> {
          throw new NoSuchMethodError("boom");
        },
        future);

    assertTrue(future.isCompletedExceptionally());
    final CompletionException exception = assertThrows(CompletionException.class, future::join);
    assertInstanceOf(NoSuchMethodError.class, Objects.requireNonNull(exception.getCause()));
  }
}
