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

/** Immutable ordered description of one action on ordinary keys in a single space. */
public final class SpaceAction<K,V> {
    /** A result slot for a particular probe, including an unsuccessful probe. */
    public static sealed class Probe<V> permits Binding {
        private Probe() { }
    }

    /** A successful leading guard supplies a non-null operand for subsequent writes. */
    public static final class Binding<V> extends Probe<V> {
        private Binding() { }
    }

    private enum Op { OUT, PUSH, PUT, WIPE, INP, RDP, WHEN_INP, WHEN_RDP }
    private record Step<K,V>(Op op, K key, V literal, Probe<V> slot, long lease) { }
    private final List<Step<K,V>> steps;
    private final Set<K> keys;

    private SpaceAction(List<Step<K,V>> steps) {
        this.steps = List.copyOf(steps);
        Set<K> distinct = new LinkedHashSet<>();
        for (var step : steps) distinct.add(step.key);
        keys = Collections.unmodifiableSet(distinct);
    }

    /** All keys declared by this action, in order of first use. */
    public Set<K> keys() { return keys; }

    public static <K,V> Builder<K,V> builder() { return new Builder<>(); }

    /** Builds a reusable description. Keys and literal values must remain stable during execution. */
    public static final class Builder<K,V> {
        private final List<Step<K,V>> steps = new ArrayList<>();
        private Binding<V> guard;

        private Builder() { }

        private void add(Op op, K key, V value, Probe<V> slot, long lease) {
            Objects.requireNonNull(key, "key");
            if (key instanceof Template)
                throw new IllegalArgumentException("actions require ordinary keys");
            steps.add(new Step<>(op, key, value, slot, lease));
        }

        private Binding<V> guard(Op op, K key) {
            if (!steps.isEmpty()) throw new IllegalStateException("a guard must be the first operation");
            Binding<V> binding = new Binding<>();
            add(op, key, null, binding, 0);
            guard = binding;
            return binding;
        }

        /** Try to take the head. An empty queue skips the body. */
        public Binding<V> whenInp(K key) { return guard(Op.WHEN_INP, key); }

        /** Try to read the head. An empty queue skips the body. */
        public Binding<V> whenRdp(K key) { return guard(Op.WHEN_RDP, key); }

        private Probe<V> probe(Op op, K key) {
            Probe<V> result = new Probe<>();
            add(op, key, null, result, 0);
            return result;
        }

        /** Take the current head, returning an optional result without guarding later operations. */
        public Probe<V> inp(K key) { return probe(Op.INP, key); }

        /** Read the current head, returning an optional result without guarding later operations. */
        public Probe<V> rdp(K key) { return probe(Op.RDP, key); }

        /** Remove every occurrence for this key at this point in the sequence. */
        public Builder<K,V> wipe(K key) {
            add(Op.WIPE, key, null, null, 0);
            return this;
        }

        /** Append the supplied value. */
        public Builder<K,V> out(K key, V value) { return out(key, value, 0); }

        /** Append the supplied value, leased for the given milliseconds when positive. */
        public Builder<K,V> out(K key, V value, long lifetime) {
            add(Op.OUT, key, Objects.requireNonNull(value, "value"), null, lifetime);
            return this;
        }

        /** Append the guarded value. */
        public Builder<K,V> out(K key, Binding<V> value) { return out(key, value, 0); }

        /** Append the guarded value, leased for the given milliseconds when positive. */
        public Builder<K,V> out(K key, Binding<V> value, long lifetime) {
            Objects.requireNonNull(value, "binding");
            if (value != guard) throw new IllegalArgumentException("binding belongs to another action");
            add(Op.OUT, key, null, value, lifetime);
            return this;
        }

        /** Prepend the supplied value. */
        public Builder<K,V> push(K key, V value) { return push(key, value, 0); }

        /** Prepend the supplied value, leased for the given milliseconds when positive. */
        public Builder<K,V> push(K key, V value, long lifetime) {
            add(Op.PUSH, key, Objects.requireNonNull(value, "value"), null, lifetime);
            return this;
        }

        /** Prepend the guarded value. */
        public Builder<K,V> push(K key, Binding<V> value) { return push(key, value, 0); }

        /** Prepend the guarded value, leased for the given milliseconds when positive. */
        public Builder<K,V> push(K key, Binding<V> value, long lifetime) {
            Objects.requireNonNull(value, "binding");
            if (value != guard) throw new IllegalArgumentException("binding belongs to another action");
            add(Op.PUSH, key, null, value, lifetime);
            return this;
        }

        /** Replace the queue with the supplied value. */
        public Builder<K,V> put(K key, V value) { return put(key, value, 0); }

        /** Replace the queue with the supplied value, leased for the given milliseconds when positive. */
        public Builder<K,V> put(K key, V value, long lifetime) {
            add(Op.PUT, key, Objects.requireNonNull(value, "value"), null, lifetime);
            return this;
        }

        /** Replace the queue with the guarded value. */
        public Builder<K,V> put(K key, Binding<V> value) { return put(key, value, 0); }

        /** Replace the queue with the guarded value, leased for the given milliseconds when positive. */
        public Builder<K,V> put(K key, Binding<V> value, long lifetime) {
            Objects.requireNonNull(value, "binding");
            if (value != guard) throw new IllegalArgumentException("binding belongs to another action");
            add(Op.PUT, key, null, value, lifetime);
            return this;
        }

        public SpaceAction<K,V> build() { return new SpaceAction<>(steps); }
    }

    /**
     * Backend adapter bound to a single isolated execution. All mutations, including destructive
     * probes, must be reversible until the implementing space commits.
     */
    public interface Queues<K,V> {
        default Object queueId(K key) { return key; }
        V head(K key, boolean take);
        void clear(K key);
        void insert(K key, V value, boolean front, long lifetime);
    }

    private static final class Write<K,V> {
        final K key;
        final V value;
        final boolean front;
        final long lifetime;
        Write(K key, V value, boolean front, long lifetime) {
            this.key = key;
            this.value = value;
            this.front = front;
            this.lifetime = lifetime;
        }
    }
    private static final class Pending<K,V> {
        final Deque<Write<K,V>> front = new ArrayDeque<>();
        final Deque<Write<K,V>> back = new ArrayDeque<>();
    }

    /**
     * Interpret the description inside the backend's isolation and rollback boundary.
     * Writes that survive the action are inserted in declaration order, with their specified
     * queue ends and lease durations. This method itself neither commits nor sends notifications.
     */
    public SpaceResult<V> evaluate(Queues<K,V> queues) {
        Map<Probe<V>,V> values = new HashMap<>();
        Map<Object,Pending<K,V>> pending = new HashMap<>();
        Set<Write<K,V>> writes = new LinkedHashSet<>();
        for (var step : steps) {
            Pending<K,V> q = pending.computeIfAbsent(queues.queueId(step.key), ignored -> new Pending<>());
            if (step.op == Op.PUT || step.op == Op.WIPE) {
                queues.clear(step.key);
                q.front.forEach(writes::remove);
                q.back.forEach(writes::remove);
                q.front.clear();
                q.back.clear();
            }
            switch (step.op) {
                case WIPE -> { }
                case OUT, PUSH, PUT -> {
                    V value = step.slot == null ? step.literal : values.get(step.slot);
                    var w = new Write<>(step.key, value, step.op == Op.PUSH, step.lease);
                    writes.add(w);
                    if (w.front) q.front.addFirst(w);
                    else q.back.addLast(w);
                }
                case INP, RDP, WHEN_INP, WHEN_RDP -> {
                    boolean take = step.op == Op.INP || step.op == Op.WHEN_INP;
                    var end = q.front;
                    V head = null;
                    if (end.isEmpty()) {
                        head = queues.head(step.key, take);
                        end = q.back;
                    }
                    if (head == null && !end.isEmpty()) {
                        var w = end.getFirst();
                        head = w.value;
                        if (take) {
                            writes.remove(w);
                            end.removeFirst();
                        }
                    }
                    values.put(step.slot, head);
                    if (head == null && (step.op == Op.WHEN_INP || step.op == Op.WHEN_RDP))
                        return new SpaceResult<>(false, values);
                }
            }
        }
        for (var w : writes) queues.insert(w.key, w.value, w.front, w.lifetime);
        return new SpaceResult<>(true, values);
    }
}
