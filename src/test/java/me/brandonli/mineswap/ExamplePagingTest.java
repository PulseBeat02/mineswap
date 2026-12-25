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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import me.brandonli.mineswap.page.Page;
import me.brandonli.mineswap.page.accessor.MapPageIds;
import org.junit.jupiter.api.Test;

final class ExamplePagingTest {

  private static final int ELEMENTS = 1 << 28;
  private static final int SAMPLE_STEP = ELEMENTS / 1024;

  private static final Path BUILD_SCRIPT = Path.of("build.gradle.kts");
  private static final Pattern SERVER_HEAP = Pattern.compile("\"-Xmx(\\d+)([mg])\"");

  @Test
  void shouldComputeTheHighlightIndexWithoutOverflow() {
    assertEquals(512, ExamplePaging.highlightIndexOf(ELEMENTS / 2));
    assertEquals(1023, ExamplePaging.highlightIndexOf(ELEMENTS - 1));
    assertEquals(9, ExamplePaging.highlightIndexOf(2_500_000));
  }

  @Test
  void shouldMapOnlyEvenlySpacedIndexesToSamples() {
    assertEquals(-1, ExamplePaging.sampleSlotOf(1));
    assertEquals(0, ExamplePaging.sampleSlotOf(0));
    assertEquals(1, ExamplePaging.sampleSlotOf(SAMPLE_STEP));
    assertEquals(1023, ExamplePaging.sampleSlotOf(SAMPLE_STEP * 1023));
  }

  @Test
  void shouldFitTheDemoInThePageLimitOfTheDevelopmentServer() throws IOException {
    final String script = Files.readString(BUILD_SCRIPT);
    final Matcher heap = SERVER_HEAP.matcher(script);
    assertTrue(heap.find(), "No server heap in " + BUILD_SCRIPT);

    final String amount = Objects.requireNonNull(heap.group(1));
    final String suffix = Objects.requireNonNull(heap.group(2));
    final long unit = suffix.equals("g") ? 1L << 30 : 1L << 20;
    final long limit = MapPageIds.computeMaxPages(null, Long.parseLong(amount) * unit);
    final long demoPages = Math.ceilDiv(ExamplePaging.MEMORY_SIZE, Page.PAGE_SIZE_BYTES);
    assertTrue(demoPages <= limit, "The demo needs " + demoPages + " pages, the limit is " + limit);
  }
}
