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

import java.util.*;
import java.util.function.Function;

/** Retains pending insertions until commit, so consumed writes generate no listener events. */
final class ExecScope<K,V> implements SpaceTxn<K,V> {
    private record Write<K,V>(K key, V value, boolean front, long lifetime) {}
    private static final class Ends<K,V> {
        final Deque<Write<K,V>> front = new ArrayDeque<>();
        final Deque<Write<K,V>> back = new ArrayDeque<>();
    }
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();
    private final Queues<K,V> storage;
    interface Queues<K,V> {
        default Object queueId(K key) { return key; }
        V head(K key, boolean take);
        void clear(K key);
        void insert(K key, V value, boolean front, long lifetime);
    }
    private final Map<Object, Ends<K,V>> pending = new HashMap<>();
    private final List<Write<K,V>> order = new ArrayList<>();
    private final Set<Write<K,V>> surviving = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Thread owner = Thread.currentThread();
    private boolean open = true;
    private boolean failed;
    /** What made the first failed operation fail, when it threw; kept for the final report. */
    private Throwable failure;

    ExecScope(Queues<K,V> storage) {
        this.storage = storage;
    }

    static void checkNesting() {
        if (ACTIVE.get() != null) throw new IllegalStateException("nested exec");
    }

    <R> R run(Function<SpaceTxn<K,V>,R> body) {
        checkNesting();
        ACTIVE.set(true);
        try {
            R result = body.apply(this);
            if (failed) throw failed();
            for (var w : order)
                if (surviving.contains(w)) storage.insert(w.key, w.value, w.front, w.lifetime);
            return result;
        } finally {
            open = false;
            ACTIVE.remove();
        }
    }

    private Ends<K,V> access(K key) {
        if (Thread.currentThread() != owner || !open) throw new IllegalStateException("outside exec scope");
        if (failed) throw failed();
        // Fail closed if validation, dynamic locking or a backend read/clear throws.
        failed = true;
        Objects.requireNonNull(key);
        if (key instanceof Template)
            throw new IllegalArgumentException("templates are unsupported");
        return pending.computeIfAbsent(storage.queueId(key), ignored -> new Ends<>());
    }

    private IllegalStateException failed() {
        return new IllegalStateException("transaction operation failed", failure);
    }

    /** Runs one operation of the view and remembers why it failed, if it does. */
    private <T> T op(java.util.function.Supplier<T> operation) {
        boolean wasFailed = failed;
        try {
            return operation.get();
        } catch (RuntimeException | Error e) {
            // a call from outside the scope, or on a scope that had already failed, is not a new failure
            if (!wasFailed && failed && failure == null) failure = e;
            throw e;
        }
    }

    public V inp(K key) { return op(() -> read(key, true)); }
    public V rdp(K key) { return op(() -> read(key, false)); }
    private V read(K key, boolean take) {
        var ends = access(key);
        var queue = ends.front;
        V value = null;
        if (queue.isEmpty()) {
            value = storage.head(key, take);
            queue = ends.back;
        }
        if (value == null && !queue.isEmpty()) {
            var w = queue.getFirst();
            value = w.value;
            if (take) surviving.remove(queue.removeFirst());
        }
        failed = false;
        return value;
    }

    public void wipe(K key) { op(() -> { clear(key, access(key)); failed = false; return null; }); }
    private void clear(K key, Ends<K,V> ends) {
        storage.clear(key);
        ends.front.forEach(surviving::remove);
        ends.back.forEach(surviving::remove);
        ends.front.clear();
        ends.back.clear();
    }
    public void put(K k, V v, long t) { op(() -> { write(k, v, t, false, true); return null; }); }
    public void push(K k, V v, long t) { op(() -> { write(k, v, t, true, false); return null; }); }
    public void out(K k, V v, long t) { op(() -> { write(k, v, t, false, false); return null; }); }
    private void write(K key, V value, long t, boolean front, boolean replace) {
        var ends = access(key);
        Objects.requireNonNull(value);
        if (replace) clear(key, ends);
        var w = new Write<>(key, value, front, t);
        if (front) ends.front.addFirst(w); else ends.back.addLast(w);
        surviving.add(w);
        order.add(w);
        failed = false;
    }
}
