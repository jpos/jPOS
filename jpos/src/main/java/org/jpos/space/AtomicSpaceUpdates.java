/*
 * jPOS Project [http://jpos.org]
 * Copyright (C) 2000-2026 jPOS Software SRL
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.jpos.space;

import java.util.List;
import java.util.Map;

/** Optional space capability for updating several string keys in one storage transaction. */
public interface AtomicSpaceUpdates {
    /**
     * Removes every entry under the removal keys, then replaces every entry under each
     * replacement key with one unleased value. If a key occurs in both, its replacement wins.
     * All changes commit together. Insertion listeners run after the commit.
     *
     * @param replacements non-null keys and values to replace, in iteration order
     * @param removals non-null keys to clear
     */
    void updateAtomically(Map<String, ?> replacements, List<String> removals);
}
