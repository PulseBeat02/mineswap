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
package me.brandonli.mineswap.page.accessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.brandonli.mineswap.page.Page;
import org.junit.jupiter.api.Test;

final class MapPageIdsTest {

  private static final long HEAP_BYTES = 4L * 1024 * 1024 * 1024;

  @Test
  void shouldStartAtTheReservedBase() {
    final int baseMapId = MapPageIds.baseMapId(0, 10);

    assertEquals(MapPageIds.MAP_ID_BASE, baseMapId);
  }

  @Test
  void shouldNotOverlapPages() {
    final int first = MapPageIds.baseMapId(0, 10);
    final int second = MapPageIds.baseMapId(1, 10);

    assertEquals(MapPageIds.MAPS_PER_PAGE, second - first);
  }

  @Test
  void shouldRejectPagesOutsideTheLimit() {
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.baseMapId(-1, 10));
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.baseMapId(10, 10));
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.baseMapId(Long.MAX_VALUE, 10));
  }

  @Test
  void shouldKeepEveryMapIdOfTheLastPageInAnInt() {
    final long limit = MapPageIds.ABSOLUTE_MAX_PAGES;

    final int lastBase = MapPageIds.baseMapId(limit - 1, limit);

    assertTrue(lastBase > 0);
    assertTrue(lastBase + MapPageIds.MAPS_PER_PAGE - 1 > 0);
  }

  @Test
  void shouldNeverGoBelowTheReservedRange() {
    final long limit = MapPageIds.ABSOLUTE_MAX_PAGES;

    final int lastBase = MapPageIds.baseMapId(limit - 1, limit);

    assertTrue(lastBase >= MapPageIds.MAP_ID_BASE);
  }

  @Test
  void shouldNotWrapAroundForAHugeLimit() {
    assertThrows(ArithmeticException.class, () -> MapPageIds.baseMapId(715_827_883L << 8, Long.MAX_VALUE));
  }

  @Test
  void shouldDefaultToHalfTheHeap() {
    final long pages = MapPageIds.computeMaxPages(null, HEAP_BYTES);

    assertEquals(HEAP_BYTES / 2 / Page.PAGE_SIZE_BYTES, pages);
  }

  @Test
  void shouldCapTheDefaultSoMapIdsFit() {
    final long pages = MapPageIds.computeMaxPages(null, Long.MAX_VALUE);

    assertEquals(MapPageIds.ABSOLUTE_MAX_PAGES, pages);
  }

  @Test
  void shouldAllowAtLeastOnePage() {
    final long pages = MapPageIds.computeMaxPages(null, 1);

    assertEquals(1, pages);
  }

  @Test
  void shouldTakeThePropertyOverride() {
    final long pages = MapPageIds.computeMaxPages("1000", HEAP_BYTES);

    assertEquals(1000, pages);
  }

  @Test
  void shouldCapThePropertyOverride() {
    final long pages = MapPageIds.computeMaxPages(Long.toString(Long.MAX_VALUE), HEAP_BYTES);

    assertEquals(MapPageIds.ABSOLUTE_MAX_PAGES, pages);
  }

  @Test
  void shouldRejectABadPropertyOverride() {
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.computeMaxPages("many", HEAP_BYTES));
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.computeMaxPages("0", HEAP_BYTES));
    assertThrows(IllegalArgumentException.class, () -> MapPageIds.computeMaxPages("-5", HEAP_BYTES));
  }
}
