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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import me.brandonli.mineswap.utils.IOUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class PaletteTest {

  private static final String PALETTE_RESOURCE = "palette.txt";
  private static final int BYTE_VALUES = 256;

  private List<String> palette;

  @BeforeEach
  void setUp() {
    this.palette = IOUtils.getLinesFromResource(PALETTE_RESOURCE);
  }

  @Test
  void shouldHaveAnEntryForEveryByteValue() {
    assertTrue(this.palette.size() >= BYTE_VALUES);
  }

  @Test
  void shouldNotRepeatABlock() {
    final Set<String> unique = new HashSet<>(this.palette);

    assertEquals(this.palette.size(), unique.size());
  }

  @Test
  void shouldNotUseBlocksThatChangeStateInTheByteRange() {
    for (final String block : this.palette.subList(0, BYTE_VALUES)) {
      assertFalse(block.endsWith("PRESSURE_PLATE"), block);
    }
  }

  @Test
  void shouldKeepTheReplacementsAtTheOldIndexes() {
    assertEquals("POLISHED_DEEPSLATE", this.palette.get(161));
    assertEquals("POLISHED_DIORITE", this.palette.get(181));
  }
}
