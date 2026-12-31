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

/**
 * Queue operations within one atomic callback. Probes return immediately on an empty queue.
 * Ordinary keys and non-null values follow the corresponding Space queue ordering rules.
 * Positive lifetimes start when surviving entries are installed. Use this view only from
 * the calling thread during the callback.
 * @param <K> key type
 * @param <V> value type
 */
public interface SpaceTxn<K,V> {
    /** Take the first live entry.
     * @param key the queue key
     * @return the entry, or null on a miss
     */
    V inp(K key);
    /** Read the first live entry.
     * @param key the queue key
     * @return the entry, or null on a miss
     */
    V rdp(K key);
    /** Remove all entries under the key.
     * @param key the queue key
     */
    void wipe(K key);
    /** Replace all entries with one value.
     * @param key the queue key
     * @param value the value to store
     * @param lifetime milliseconds until expiration, or nonpositive for an unleased value
     */
    void put(K key, V value, long lifetime);
    /** Prepend a value.
     * @param key the queue key
     * @param value the value to store
     * @param lifetime milliseconds until expiration, or nonpositive for an unleased value
     */
    void push(K key, V value, long lifetime);
    /** Append a value.
     * @param key the queue key
     * @param value the value to store
     * @param lifetime milliseconds until expiration, or nonpositive for an unleased value
     */
    void out(K key, V value, long lifetime);
    /** Replace all entries with one value.
     * @param key the queue key
     * @param value the value to store
     */
    default void put(K key, V value) { put(key, value, 0); }
    /** Prepend a value.
     * @param key the queue key
     * @param value the value to store
     */
    default void push(K key, V value) { push(key, value, 0); }
    /** Append a value.
     * @param key the queue key
     * @param value the value to store
     */
    default void out(K key, V value) { out(key, value, 0); }
}
