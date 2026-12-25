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

import com.google.common.base.Preconditions;
import me.brandonli.mineswap.page.Page;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Maps page ids to the ids of the Minecraft maps that store them.
 *
 * <p>Pages live in a reserved id range far above the ids that the server hands out to player maps, and the number
 * of pages is limited so that every map id fits in an {@code int} and the pages stay within the server's heap.
 */
public final class MapPageIds {

  public static final int MAP_SIZE = 128;
  public static final int MAP_BYTES = MAP_SIZE * MAP_SIZE;
  public static final int MAPS_PER_PAGE = (Page.PAGE_SIZE_BYTES + MAP_BYTES - 1) / MAP_BYTES;

  public static final int MAP_ID_BASE = 1 << 30;

  public static final String MAX_PAGES_PROPERTY = "mineswap.maxPages";

  public static final long ABSOLUTE_MAX_PAGES = (Integer.MAX_VALUE - (long) MAP_ID_BASE + 1) / MAPS_PER_PAGE;

  private static final int HEAP_DIVISOR = 2;

  // Zero until first use: parsing in a static initializer would bury a bad property in a class initialization error.
  private static volatile long cachedMaxPages;

  private MapPageIds() {
    throw new UnsupportedOperationException("This is a utility class and cannot be instantiated");
  }

  public static long maxPages() {
    long limit = cachedMaxPages;
    if (limit == 0) {
      final String property = System.getProperty(MAX_PAGES_PROPERTY);
      final long maxHeapBytes = Runtime.getRuntime().maxMemory();
      limit = computeMaxPages(property, maxHeapBytes);
      cachedMaxPages = limit;
    }

    return limit;
  }

  public static long computeMaxPages(final @Nullable String property, final long maxHeapBytes) {
    if (property == null) {
      final long heapPages = maxHeapBytes / HEAP_DIVISOR / Page.PAGE_SIZE_BYTES;
      return Math.max(1, Math.min(heapPages, ABSOLUTE_MAX_PAGES));
    }

    final long requested = parseMaxPages(property);
    return Math.min(requested, ABSOLUTE_MAX_PAGES);
  }

  public static int baseMapId(final long pageId) {
    return baseMapId(pageId, maxPages());
  }

  public static int baseMapId(final long pageId, final long maxPages) {
    Preconditions.checkArgument(
        pageId >= 0 && pageId < maxPages, "Page %s must be between 0 and %s", pageId, maxPages - 1);

    final long mapId = MAP_ID_BASE + pageId * MAPS_PER_PAGE;
    return Math.toIntExact(mapId);
  }

  private static long parseMaxPages(final String property) {
    final long requested;
    try {
      requested = Long.parseLong(property.trim());
    } catch (final NumberFormatException exception) {
      final String message = "Property %s must be a whole number, got '%s'".formatted(MAX_PAGES_PROPERTY, property);
      throw new IllegalArgumentException(message, exception);
    }

    Preconditions.checkArgument(requested > 0, "Property %s must be positive, got %s", MAX_PAGES_PROPERTY, requested);
    return requested;
  }
}
