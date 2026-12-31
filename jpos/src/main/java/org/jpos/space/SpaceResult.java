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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Outcome of one execution. Each probe refers to its own occurrence in the description.
 *
 * @param <V> the space value type
 */
public final class SpaceResult<V> {
    private final boolean applied;
    private final Map<SpaceAction.Probe<V>,V> values;

    SpaceResult(boolean applied, Map<SpaceAction.Probe<V>,V> values) {
        this.applied = applied;
        this.values = Collections.unmodifiableMap(new HashMap<>(values));
    }

    /**
     * False when the leading guard found no live head.
     *
     * @return true if the action applied, false if its guard missed
     */
    public boolean applied() { return applied; }

    /**
     * Returns the observed value, or null for an empty probe.
     *
     * @param probe the result slot from the executed action
     * @return the observed value, or null if the queue was empty
     * @throws IllegalArgumentException if this execution did not evaluate the probe
     */
    public V value(SpaceAction.Probe<V> probe) {
        if (!values.containsKey(probe))
            throw new IllegalArgumentException("probe was not evaluated by this execution");
        return values.get(probe);
    }
}
