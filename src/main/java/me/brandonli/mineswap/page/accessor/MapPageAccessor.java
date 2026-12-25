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

import static java.util.Objects.requireNonNull;

import me.brandonli.mineswap.page.Page;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.checkerframework.checker.nullness.qual.Nullable;

public final class MapPageAccessor implements PageAccessor {

  private static final int MAP_SIZE = MapPageIds.MAP_SIZE;
  private static final int MAP_BYTES = MapPageIds.MAP_BYTES;
  private static final int MAPS_PER_PAGE = MapPageIds.MAPS_PER_PAGE;

  private static final double MARKER_CENTER = 1 << 24;

  private final ServerLevel level;
  private final MapItemSavedData marker;

  public MapPageAccessor() {
    final World world = requireNonNull(Bukkit.getWorld(Page.PAGE_WORLD_NAME));
    final CraftWorld craftWorld = (CraftWorld) world;
    this.level = craftWorld.getHandle();
    this.marker = createFreshMapData(this.level);
  }

  @Override
  public void writePage(final long pageId, final byte[] data) {
    final int baseMapId = MapPageIds.baseMapId(pageId);
    for (int i = 0; i < MAPS_PER_PAGE; i++) {
      this.requireNotForeign(baseMapId + i);
    }

    int dataOffset = 0;
    for (int i = 0; i < MAPS_PER_PAGE && dataOffset < data.length; i++) {
      final int mapId = baseMapId + i;
      final MapItemSavedData mapData = this.getOrCreateMapData(mapId);
      final byte[] colors = mapData.colors;
      final int bytesToWrite = Math.min(MAP_BYTES, data.length - dataOffset);
      System.arraycopy(data, dataOffset, colors, 0, bytesToWrite);
      mapData.setColorsDirty(0, 0);
      mapData.setColorsDirty(MAP_SIZE - 1, MAP_SIZE - 1);
      dataOffset += bytesToWrite;
    }
  }

  @Override
  public byte[] readPage(final long pageId) {
    final int baseMapId = MapPageIds.baseMapId(pageId);
    final byte[] out = new byte[Page.PAGE_SIZE_BYTES];
    int dataOffset = 0;
    for (int i = 0; i < MAPS_PER_PAGE && dataOffset < out.length; i++) {
      final int mapId = baseMapId + i;
      final @Nullable MapItemSavedData mapData = this.getMapData(mapId);
      if (mapData == null) {
        dataOffset += MAP_BYTES;
        continue;
      }

      this.requireOwned(mapId, mapData);
      final byte[] colors = mapData.colors;
      final int bytesToRead = Math.min(MAP_BYTES, out.length - dataOffset);
      System.arraycopy(colors, 0, out, dataOffset, bytesToRead);
      dataOffset += bytesToRead;
    }
    return out;
  }

  private static MapItemSavedData createFreshMapData(final ServerLevel level) {
    final ResourceKey<Level> dimensionKey = level.dimension();
    return MapItemSavedData.createFresh(MARKER_CENTER, MARKER_CENTER, (byte) 0, false, false, dimensionKey);
  }

  private MapItemSavedData getOrCreateMapData(final int mapId) {
    final MapId id = new MapId(mapId);
    MapItemSavedData mapData = this.level.getMapData(id);
    if (mapData == null) {
      mapData = createFreshMapData(this.level);
      this.level.setMapData(id, mapData);
    }

    return mapData;
  }

  private @Nullable MapItemSavedData getMapData(final int mapId) {
    final MapId id = new MapId(mapId);
    return this.level.getMapData(id);
  }

  private void requireNotForeign(final int mapId) {
    final @Nullable MapItemSavedData mapData = this.getMapData(mapId);
    if (mapData != null) {
      this.requireOwned(mapId, mapData);
    }
  }

  private void requireOwned(final int mapId, final MapItemSavedData mapData) {
    if (this.isOwned(mapData)) {
      return;
    }

    final String message = "Map %d exists but was not created by MineSwap".formatted(mapId);
    throw new IllegalStateException(message);
  }

  private boolean isOwned(final MapItemSavedData mapData) {
    return mapData.dimension.equals(this.marker.dimension)
        && mapData.centerX == this.marker.centerX
        && mapData.centerZ == this.marker.centerZ;
  }
}
