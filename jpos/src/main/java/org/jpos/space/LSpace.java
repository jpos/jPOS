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

import org.jpos.jfr.SpaceEvent;
import org.jpos.util.Loggeable;

import java.io.PrintStream;
import java.io.Serializable;
import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * LSpace (Loom-optimized Space) implementation with per-key locking for Virtual Thread efficiency.
 *
 * <p>This implementation addresses the thundering herd problem in traditional Space implementations
 * by using per-key {@link ReentrantLock} and {@link Condition} objects instead of global synchronization.
 * With Virtual Threads (Project Loom), this prevents thousands of threads from being
 * unnecessarily woken up when only one is relevant.</p>
 *
 * <p>Key features:
 * <ul>
 *   <li>Per-key isolation: Each key has its own lock and condition variables</li>
 *   <li>Targeted wakeups: Only threads waiting on a specific key are signaled</li>
 *   <li>Virtual Thread optimized: Scales efficiently with thousands of concurrent threads</li>
 *   <li>Full LocalSpace compatibility: Drop-in replacement with same API and behavior</li>
 *   <li>JFR instrumentation: All operations emit SpaceEvent for monitoring</li>
 * </ul>
 *
 * <p>Lifecycle: an LSpace is a transient space, so {@link #close()} is a no-op. Lease cleanup runs
 * on a periodic task that only holds a weak reference to the space; once the space becomes
 * unreachable the task is cancelled and the space can be garbage-collected.</p>
 *
 * Concurrency notes (core safety invariants):
 * - Never remove a KeyEntry from entries while threads are waiting on that entry's hasValue Condition,
 *   otherwise those waiters can be stranded forever (future out() creates a new KeyEntry+Condition).
 * - Blocking rd()/in() must never return null unless interrupted (or timed out for timed variants).
 *
 * @author Alejandro Revilla
 * @version $Revision$ $Date$
 * @since 3.0

 * @param <K> the key type
 * @param <V> the value type
 */
@SuppressWarnings("unchecked")
public class LSpace<K,V> implements LocalSpace<K,V>, Loggeable, Runnable {
    private final ConcurrentHashMap<K, KeyEntry> entries;
    private volatile LocalSpace<K, SpaceListener<K,V>> sl;
    private final ScheduledFuture<?> gcFuture;
    private final Object[] expLocks = new Object[] { new Object(), new Object() };

    /** GC sweep delay in milliseconds. */
    public static final long GCDELAY = 5 * 1000;
    private static final long GCLONG = 60_000L;
    private static final long NRD_RESOLUTION = 500L;
    private static final int MAX_ENTRIES_IN_DUMP = 1000;

    private static final long ONE_MILLION = 1_000_000L; // millis -> nanos
    private static final long NO_TIMEOUT = -1L;         // producers: no lease

    /**
     * Longest span measured in one step of {@link System#nanoTime()} arithmetic (about 146 years).
     * Steps stay within half of the {@code long} range so that differences never overflow;
     * {@link Deadline} carries whatever part of a lifetime or wait budget exceeds it.
     */
    static final long MAX_NANOS = Long.MAX_VALUE / 2;
    static final long MAX_MILLIS = MAX_NANOS / ONE_MILLION;

    private final Set<K>[] expirables;
    private long lastLongGC = System.nanoTime();
    private static final Cleaner CLEANER = Cleaner.create();

    /**
     * Per-key synchronization and queue structure.
     */
    private static class KeyEntry {
        final ReentrantLock lock = new ReentrantLock();
        final Condition hasValue = lock.newCondition();   // signaled when value added
        final Condition isEmpty = lock.newCondition();    // signaled when queue becomes empty (for nrd)
        LinkedList<Object> queue = new LinkedList<>();
        volatile boolean hasExpirable = false;
        volatile boolean execPending = false;

        /**
         * Locks this entry for an operation made on the space itself.
         *
         * An exec callback holds the lock of every key it has used and works on a private
         * copy of its queue. An operation made on the space from inside the callback would
         * act on the queue the copy replaces at commit, and be lost, or wait for a change
         * that only the callback could make; it is refused instead.
         */
        void lockOutsideExec() {
            lock.lock();
            if (lock.getHoldCount() > 1) {
                lock.unlock();
                throw new IllegalStateException(
                  "key is in use by the exec callback running on this thread; use the SpaceTxn view");
            }
        }
    }


    /** Default constructor. */
    public LSpace() {
        super();
        this.entries = new ConcurrentHashMap<>(256);
        this.expirables = new Set[] {
          ConcurrentHashMap.newKeySet(),
          ConcurrentHashMap.newKeySet()
        };
        // The executor must not retain this space: the task holds a weak reference
        // and the cleaner cancels it once the space is unreachable.
        GCTask task = new GCTask(this);
        this.gcFuture = SpaceFactory.getGCExecutor().scheduleAtFixedRate(task, GCDELAY, GCDELAY, TimeUnit.MILLISECONDS);
        task.future = gcFuture;
        CLEANER.register(this, new GCCancel(gcFuture));
    }

    // -------------------------
    // JFR tagging helper (patch)
    // -------------------------
    private String jfrTag(Object keyOrTemplate) {
        if (keyOrTemplate instanceof Template) {
            Object k = ((Template) keyOrTemplate).getKey();
            return "" + k;
        }
        return "" + keyOrTemplate;
    }


    // Only exec callbacks acquire several entry locks. They run one at a time, to avoid lock-order cycles.
    private final Object execSerial = new Object();
    // Key listings may run during a callback, but must see its membership changes together.
    private final Object keyPublication = new Object();

    private void requireOutsideExec() {
        if (Thread.holdsLock(execSerial))
            throw new IllegalStateException(
              "exec callback is running on this thread; use the SpaceTxn view");
    }


    @Override
    public <R> R exec(java.util.function.Function<SpaceTxn<K,V>,R> body) {
        ExecScope.checkNesting();
        Objects.requireNonNull(body);
        var notices = new ArrayList<Map.Entry<K,V>>();
        R result;
        synchronized (execSerial) {
            result = runExec(body, notices);
        }
        if (sl != null)
            notices.forEach(n -> notifyListeners(n.getKey(), n.getValue()));
        return result;
    }

    private <R> R runExec(java.util.function.Function<SpaceTxn<K,V>,R> body, List<Map.Entry<K,V>> notices) {
        var locked = new LinkedHashMap<K,KeyEntry>();
        var copies = new HashMap<K,LinkedList<Object>>();
        class Locks {
            void acquire(K key) {
                if (locked.containsKey(key)) return;
                while (true) {
                    KeyEntry e = entries.computeIfAbsent(key, ignored -> {
                        KeyEntry entry = new KeyEntry();
                        entry.execPending = true;
                        return entry;
                    });
                    e.lock.lock();
                    if (entries.get(key) == e) {
                        locked.put(key, e);
                        copies.put(key, new LinkedList<>(e.queue));
                        return;
                    }
                    e.lock.unlock();
                }
            }
        }
        var locks = new Locks();
        R result;
        try {
            result = new ExecScope<K,V>(new ExecScope.Queues<K,V>() {
                public Object queueId(K key) { locks.acquire(key); return key; }
                public V head(K key, boolean take) {
                    var queue = copies.get(key);
                    while (!queue.isEmpty()) {
                        Object first = queue.getFirst();
                        Object value = first instanceof Expirable e ? e.getValue() : first;
                        if (value == null || take) queue.removeFirst();
                        if (value != null) return (V) value;
                    }
                    return null;
                }
                public void clear(K key) { copies.get(key).clear(); }
                public void insert(K key, V value, boolean front, long lifetime) {
                    Object entry = lifetime > 0 ? new Expirable(value, new Deadline(System.nanoTime(), lifetime)) : value;
                    if (front) copies.get(key).addFirst(entry);
                    else copies.get(key).addLast(entry);
                    notices.add(Map.entry(key, value));
                }
            }).run(body);
            locked.forEach((key, entry) -> {
                entry.queue = copies.get(key);
                entry.hasExpirable = entry.queue.stream().anyMatch(Expirable.class::isInstance);
                if (entry.hasExpirable) registerExpirable(key, 1);
                else unregisterExpirable(key);
                if (!entry.queue.isEmpty()) entry.hasValue.signalAll();
            });
        } finally {
            try {
                synchronized (keyPublication) {
                    for (KeyEntry entry : locked.values()) {
                        if (!entry.queue.isEmpty())
                            entry.execPending = false;
                        else if (!entry.lock.hasWaiters(entry.hasValue))
                            entry.execPending = true; // housekeeping will retire this entry
                    }
                }
            } finally {
                locked.forEach((key, entry) -> {
                    try {
                        postFetchHousekeeping(key, entry);
                    } finally {
                        entry.lock.unlock();
                    }
                });
            }
        }
        return result;
    }

    // ========== Producer (enqueuing) operations ==========

    @FunctionalInterface
    private interface Enqueuer {
        void enqueue(KeyEntry entry, Object value);
    }

    @Override
    public void out(K key, V value) {
        out(key, value, NO_TIMEOUT);
    }

    @Override
    public void out(K key, V value, long timeout) {
        enqueueValue("out", key, value, timeout, (ent,v) -> ent.queue.addLast(v));
    }

    @Override
    public void push(K key, V value) {
        push(key, value, NO_TIMEOUT);
    }

    @Override
    public void push(K key, V value, long timeout) {
        enqueueValue("push", key, value, timeout, (ent,v) -> ent.queue.addFirst(v));
    }

    @Override
    public void put(K key, V value) {
        put(key, value, NO_TIMEOUT);
    }

    @Override
    public void put(K key, V value, long timeout) {
        enqueueValue("put", key, value, timeout, (ent,v) -> {
            ent.queue.clear();
            ent.queue.addLast(v);
            ent.hasExpirable = timeout > 0;
            if (!ent.hasExpirable)
                unregisterExpirable(key);
        });
    }

    /**
     * Common method for all enqueuing operations (out, push, put, with/out timeout)
     */
    private void enqueueValue(String opTag, K key, V value, long timeout, Enqueuer op) {
        var jfr = new SpaceEvent(opTag + (timeout > 0 ? ":tim" : ""), "" + key);
        jfr.begin();
        try {
            if (key == null || value == null)
                throw new NullPointerException("key=" + key + ", value=" + value);

            final boolean leased = timeout > 0;
            Object v = value;
            if (leased)
                v = new Expirable(value, new Deadline(System.nanoTime(), timeout));

            while (true) {
                KeyEntry entry = entries.computeIfAbsent(key, k -> new KeyEntry());

                entry.lockOutsideExec();
                try {
                    if (entries.get(key) != entry) {
                        continue;
                    }

                    op.enqueue(entry, v);
                    entry.execPending = false;

                    if (leased) {
                        entry.hasExpirable = true;
                        registerExpirable(key, timeout);
                    }

                    // Wake ALL waiters on this key: several rd() can read the same value, and a
                    // template waiter may match this value even if the queue was not empty.
                    entry.hasValue.signalAll();

                    break;
                } finally {
                    entry.lock.unlock();
                }
            }

            if (sl != null)
                notifyListeners(key, value);
        } finally {
            jfr.commit();
        }
    }


    @Override
    public V rdp(Object key) {
        var jfr = new SpaceEvent("rdp", "" + key);
        jfr.begin();
        try {
            if (key instanceof Template)
                return (V) getObjectNonBlocking((Template) key, false);
            return (V) getHeadNonBlocking((K) key, false);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V inp(Object key) {
        var jfr = new SpaceEvent("inp", "" + key);
        jfr.begin();
        try {
            if (key instanceof Template)
                return (V) getObjectNonBlocking((Template) key, true);
            return (V) getHeadNonBlocking((K) key, true);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V in(Object key) {
        String op = key instanceof Template ? "in:tmpl" : "in";
        var jfr = new SpaceEvent(op, jfrTag(key));
        jfr.begin();
        try {
            if (key instanceof Template)
                return inTemplate((Template) key);
            return inKey((K) key);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V in(Object key, long timeout) {
        String op = key instanceof Template ? "in:tim:tmpl" : "in:tim";
        var jfr = new SpaceEvent(op, jfrTag(key));
        jfr.begin();
        try {
            if (key instanceof Template)
                return inTemplate((Template) key, timeout);
            return inKey((K) key, timeout);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V rd(Object key) {
        String op = key instanceof Template ? "rd:tmpl" : "rd";
        var jfr = new SpaceEvent(op, jfrTag(key));
        jfr.begin();
        try {
            if (key instanceof Template)
                return rdTemplate((Template) key);
            return rdKey((K) key);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V rd(Object key, long timeout) {
        String op = key instanceof Template ? "rd:tim:tmpl" : "rd:tim";
        var jfr = new SpaceEvent(op, jfrTag(key));
        jfr.begin();
        try {
            if (key instanceof Template)
                return rdTemplate((Template) key, timeout);
            return rdKey((K) key, timeout);
        } finally {
            jfr.commit();
        }
    }

    @Override
    public void nrd(Object key) {
        var jfr = new SpaceEvent("nrd", "" + key);
        jfr.begin();
        try {
            K k = (K) key;
            while (true) {
                KeyEntry entry = entries.get(k);
                if (entry == null)
                    return;

                entry.lockOutsideExec();
                try {
                    Object obj = getHead(entry, k, false);
                    if (obj == null) {
                        postFetchHousekeeping(k, entry);
                        return;
                    }
                    try {
                        entry.isEmpty.await(NRD_RESOLUTION, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                } finally {
                    entry.lock.unlock();
                }
            }
        } finally {
            jfr.commit();
        }
    }

    @Override
    public V nrd(Object key, long timeout) {
        var jfr = new SpaceEvent("nrd:tim", "" + key);
        jfr.begin();
        try {
            K k = (K) key;
            final boolean wait = timeout > 0;   // zero or negative: one immediate check
            final Deadline deadline = wait ? new Deadline(System.nanoTime(), timeout) : null;

            while (true) {
                KeyEntry entry = entries.get(k);
                if (entry == null)
                    return null;

                entry.lockOutsideExec();
                try {
                    V obj = (V) getHead(entry, k, false);
                    if (obj == null) {
                        postFetchHousekeeping(k, entry);
                        return null;
                    }
                    if (!wait)
                        return obj;
                    long remaining = deadline.remaining(System.nanoTime());
                    if (remaining <= 0)
                        return obj;

                    long waitTime = Math.min(NRD_RESOLUTION * ONE_MILLION, remaining);
                    try {
                        entry.isEmpty.awaitNanos(waitTime);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return obj;
                    }
                } finally {
                    entry.lock.unlock();
                }
            }
        } finally {
            jfr.commit();
        }
    }

    @Override
    public boolean existAny(K[] keys) {
        requireKeys(keys);
        return anyPresent(keys);
    }

    @Override
    public boolean existAny(K[] keys, long timeout) {
        requireKeys(keys);
        var jfr = new SpaceEvent("existAny:tim", Integer.toString(keys.length));
        jfr.begin();
        try {
            if (keys.length == 0)
                return false;
            if (anyPresent(keys))
                return true;
            if (timeout <= 0)       // zero or negative: one immediate check
                return false;

            final Deadline deadline = new Deadline(System.nanoTime(), timeout);
            final long pollInterval = 10 * ONE_MILLION;

            while (true) {
                long remaining = deadline.remaining(System.nanoTime());
                if (remaining <= 0)
                    return false;
                if (Thread.currentThread().isInterrupted())
                    return false;   // interrupt flag is left set for the caller

                LockSupport.parkNanos(Math.min(pollInterval, remaining));

                if (anyPresent(keys))
                    return true;
            }
        } finally {
            jfr.commit();
        }
    }

    /** Validates the whole array before any key is inspected. */
    private void requireKeys(K[] keys) {
        Objects.requireNonNull(keys, "keys");
        for (K key : keys)
            Objects.requireNonNull(key, "key");
    }

    private boolean anyPresent(K[] keys) {
        for (K key : keys) {
            if (rdp(key) != null)
                return true;
        }
        return false;
    }

    @Override
    public void run() {
        try {
            gc();
        } catch (Exception e) {
            e.printStackTrace(); // should never happen
        }
    }

    /** Runs a garbage-collection sweep to remove expired space entries. */
    public void gc() {
        gc(0);
        if (System.nanoTime() - lastLongGC > GCLONG * ONE_MILLION) {
            gc(1);
            lastLongGC = System.nanoTime();
        }
    }

    private void gc(int generation) {
        var jfr = new SpaceEvent("gc", Integer.toString(generation));
        jfr.begin();

        Set<K> keysToCheck;
        synchronized (expLocks[generation]) {
            keysToCheck = new HashSet<>(expirables[generation]);
            expirables[generation].clear();
        }
        for (K key : keysToCheck) {
            KeyEntry entry = entries.get(key);
            if (entry == null)
                continue;

            entry.lock.lock();
            try {
                boolean stillHasExpirable = false;
                boolean sawAnyExpirable = false;

                Iterator<Object> iterator = entry.queue.iterator();
                while (iterator.hasNext()) {
                    Object obj = iterator.next();
                    if (obj instanceof Expirable) {
                        sawAnyExpirable = true;
                        Object value = ((Expirable) obj).getValue();
                        if (value == null) {
                            iterator.remove();
                        } else {
                            stillHasExpirable = true;
                        }
                    }
                }

                entry.hasExpirable = stillHasExpirable;

                if (stillHasExpirable) {
                    synchronized (expLocks[generation]) {
                        expirables[generation].add(key);
                    }
                    // Queue might have changed (expired items removed), wake any rd/in waiters.
                    entry.hasValue.signalAll();
                } else {
                    // No longer has expirables anywhere; ensure we don't keep the key in either generation set.
                    if (sawAnyExpirable)
                        unregisterExpirable(key);
                }

                // Apply the same safe empty-entry policy used everywhere else.
                if (entry.queue.isEmpty()) {
                    postFetchHousekeeping(key, entry);
                }
            } finally {
                entry.lock.unlock();
            }

            Thread.yield();
        }

        if (sl != null) {
            // Same monitor as addListener, so a listener being registered is not dropped.
            synchronized (this) {
                if (sl != null && sl.getKeySet().isEmpty())
                    sl = null;
            }
        }

        jfr.commit();
    }

    @Override
    public int size(Object key) {
        requireOutsideExec();
        var jfr = new SpaceEvent("size", "" + key);
        jfr.begin();

        int size = 0;
        KeyEntry entry = entries.get((K) key);
        if (entry != null) {
            entry.lock.lock();
            try {
                size = entry.queue.size();
            } finally {
                entry.lock.unlock();
            }
        }

        jfr.commit();
        return size;
    }

    @Override
    public void addListener(Object key, SpaceListener listener) {
        synchronized (this) {
            getSL().out((K) key, listener);
        }
    }

    @Override
    public void addListener(Object key, SpaceListener listener, long timeout) {
        synchronized (this) {
            getSL().out((K) key, listener, timeout);
        }
    }

    @Override
    public void removeListener(Object key, SpaceListener listener) {
        LocalSpace<K, SpaceListener<K,V>> localSl = sl;
        if (localSl != null) {
            localSl.inp((K) new ObjectTemplate(key, listener));
        }
    }

    /** Returns true if this space contains no entries.
     * @return true if empty
     */
    public boolean isEmpty() {
        requireOutsideExec();
        synchronized (keyPublication) {
            for (KeyEntry entry : entries.values()) {
                if (!entry.execPending)
                    return false;
            }
            return true;
        }
    }

    @Override
    public Set<K> getKeySet() {
        requireOutsideExec();
        List<K> keys = new ArrayList<>();
        collectVisibleKeys(keys, Integer.MAX_VALUE);
        return new HashSet<>(keys);
    }

    /** Count all visible keys, retaining only as many as the caller will use. */
    private int collectVisibleKeys(List<K> keys, int limit) {
        synchronized (keyPublication) {
            int count = 0;
            for (var e : entries.entrySet()) {
                if (!e.getValue().execPending) {
                    if (count < limit)
                        keys.add(e.getKey());
                    count++;
                }
            }
            return count;
        }
    }

    /** Returns all current keys as a space-separated string.
     * @return space-separated key list
     */
    public String getKeysAsString() {
        StringBuilder sb = new StringBuilder();
        Object[] keys = getKeySet().toArray();
        for (int i = 0; i < keys.length; i++) {
            if (i > 0)
                sb.append(' ');
            sb.append(keys[i]);
        }
        return sb.toString();
    }

    @Override
    public void dump(PrintStream p, String indent) {
        var jfr = new SpaceEvent("dump", "");
        jfr.begin();

        requireOutsideExec();
        List<K> keys = new ArrayList<>();
        int displayLimit = MAX_ENTRIES_IN_DUMP + 2; // retain the existing dump truncation point
        int count = collectVisibleKeys(keys, displayLimit);
        if (count > MAX_ENTRIES_IN_DUMP * 100) {
            p.printf("%sWARNING - space too big, size=%d%n", indent, count);
            jfr.commit();
            return;
        }
        for (K key : keys)
            p.printf("%s<key count='%d'>%s</key>%n", indent, size(key), key);
        if (keys.size() == displayLimit)
            p.printf("%s...%n%s...%n", indent, indent);
        p.printf("%s key-count: %d%n", indent, count);

        int exp0 = expirables[0].size();
        int exp1 = expirables[1].size();
        p.printf("%s    gcinfo: %d,%d%n", indent, exp0, exp1);

        jfr.commit();
    }

    /** Notifies all registered listeners for the given key/value pair.
     * @param key the space key
     * @param value the new value
     */
    public void notifyListeners(Object key, Object value) {
        var jfr = new SpaceEvent("notify", "" + key);
        jfr.begin();
        LocalSpace<K, SpaceListener<K,V>> localSl = sl;  // Capture volatile read once
        if (localSl == null) {
            jfr.commit();
            return;
        }
        Object[] listeners = null;
        LSpace<K, SpaceListener<K,V>> lsl = (LSpace<K, SpaceListener<K,V>>) localSl;
        KeyEntry slEntry = lsl.entries.get((K) key);
        if (slEntry != null) {
            slEntry.lock.lock();
            try {
                listeners = slEntry.queue.toArray();
            } finally {
                slEntry.lock.unlock();
            }
        }

        if (listeners != null) {
            for (Object listener : listeners) {
                Object o = listener;
                if (o instanceof Expirable)
                    o = ((Expirable) o).getValue();
                if (o instanceof SpaceListener)
                    ((SpaceListener) o).notify(key, value);
            }
        }

        jfr.commit();
    }

    /**
     * Non-standard method (required for space replication) - use with care.
     * @return snapshot map of all entries
     */
    public Map getEntries() {
        requireOutsideExec();
        Map<K, List> result = new HashMap<>();
        for (K key : getKeySet()) {
            KeyEntry entry = entries.get(key);
            if (entry == null)
                continue;
            entry.lock.lock();
            try {
                if (!entry.execPending && entries.get(key) == entry)
                    result.put(key, new LinkedList<>(entry.queue));
            } finally {
                entry.lock.unlock();
            }
        }
        return result;
    }

    /**
     * Non-standard method (required for space replication) - use with care.
     * @param entries the entries map to load into this space
     */
    public void setEntries(Map entries) {
        requireOutsideExec();
        synchronized (execSerial) {
            this.entries.clear();
            for (var e : (Set<Map.Entry>)entries.entrySet()) {
                K key =  (K)e.getKey();
                List<V> list = (List<V>)e.getValue();
                KeyEntry entry = this.entries.computeIfAbsent(key, k -> new KeyEntry());
                entry.lock.lock();
                try {
                    entry.queue.clear();
                    entry.queue.addAll(list);
                    // Conservatively: if replication injects Expirables, caller should also registerExpirable appropriately.
                    // We do not attempt to infer expirables here.
                } finally {
                    entry.lock.unlock();
                }
            }
        }
    }

    /**
     * No-op: an LSpace is a transient space and holds no resources that need an explicit release.
     * Queued entries, listeners and active waits are preserved and the space remains usable.
     * Lease cleanup stops by itself once the space is no longer reachable.
     */
    @Override
    public void close() {
    }

    // ========== Blocking (deduplicated) ==========

    private V inKey(K key) {
        return awaitValue(key, entry -> getHead(entry, key, true), false, 0L);
    }

    private V inKey(K key, long timeout) {
        return awaitValue(key, entry -> getHead(entry, key, true), true, timeout);
    }

    private V rdKey(K key) {
        return awaitValue(key, entry -> getHead(entry, key, false), false, 0L);
    }

    private V rdKey(K key, long timeout) {
        return awaitValue(key, entry -> getHead(entry, key, false), true, timeout);
    }

    private V inTemplate(Template tmpl) {
        K key = (K) tmpl.getKey();
        return awaitValue(key, entry -> getObject(entry, key, tmpl, true), false, 0L);
    }

    private V inTemplate(Template tmpl, long timeout) {
        K key = (K) tmpl.getKey();
        return awaitValue(key, entry -> getObject(entry, key, tmpl, true), true, timeout);
    }

    private V rdTemplate(Template tmpl) {
        K key = (K) tmpl.getKey();
        return awaitValue(key, entry -> getObject(entry, key, tmpl, false), false, 0L);
    }

    private V rdTemplate(Template tmpl, long timeout) {
        K key = (K) tmpl.getKey();
        return awaitValue(key, entry -> getObject(entry, key, tmpl, false), true, timeout);
    }

    // ========== Non-blocking helpers ==========

    /**
     * Get head of queue (non-blocking version for rdp/inp).
     * Uses safe empty-entry cleanup via postFetchHousekeeping to avoid orphaning waiters.
     */
    private Object getHeadNonBlocking(K key, boolean remove) {
        KeyEntry entry = entries.get(key);
        if (entry == null)
            return null;

        entry.lockOutsideExec();
        try {
            if (entries.get(key) != entry)
                return null;

            Object result = getHead(entry, key, remove);

            if (remove) {
                // If remove emptied the queue, postFetchHousekeeping will handle safe removal/signals.
                postFetchHousekeeping(key, entry);
            }
            return result;
        } finally {
            entry.lock.unlock();
        }
    }

    /**
     * Get object matching template (non-blocking version for rdp/inp).
     * Uses safe empty-entry cleanup via postFetchHousekeeping to avoid orphaning waiters.
     */
    private Object getObjectNonBlocking(Template tmpl, boolean remove) {
        K key = (K) tmpl.getKey();
        KeyEntry entry = entries.get(key);
        if (entry == null)
            return null;

        entry.lockOutsideExec();
        try {
            if (entries.get(key) != entry)
                return null;

            Object result = getObject(entry, key, tmpl, remove);

            if (remove) {
                postFetchHousekeeping(key, entry);
            }
            return result;
        } finally {
            entry.lock.unlock();
        }
    }

    /**
     * Get head of queue.
     * MUST be called with entry.lock held.
     */
    private Object getHead(KeyEntry entry, K key, boolean remove) {
        Object result = null;
        boolean wasExpirable = false;

        while (result == null && !entry.queue.isEmpty()) {
            Object obj = entry.queue.getFirst();

            if (obj instanceof Expirable) {
                Object value = ((Expirable) obj).getValue();
                wasExpirable = true;

                if (value == null) {
                    entry.queue.removeFirst();
                    continue;
                } else {
                    result = value;
                }
            } else {
                result = obj;
            }

            if (remove && result != null) {
                entry.queue.removeFirst();
            }
        }

        if (entry.queue.isEmpty()) {
            entry.hasExpirable = false;
            if (wasExpirable)
                unregisterExpirable(key);
        }

        return result;
    }

    /**
     * Get object matching template.
     * MUST be called with entry.lock held.
     */
    private Object getObject(KeyEntry entry, K key, Template tmpl, boolean remove) {
        Object result = null;
        Iterator<Object> iterator = entry.queue.iterator();
        boolean wasExpirable = false;

        while (iterator.hasNext()) {
            Object obj = iterator.next();

            if (obj instanceof Expirable) {
                Object value = ((Expirable) obj).getValue();
                if (value == null) {
                    iterator.remove();
                    wasExpirable = true;
                    continue;
                } else {
                    obj = value;
                }
            }

            if (tmpl.equals(obj)) {
                result = obj;
                if (remove)
                    iterator.remove();
                break;
            }
        }

        if (entry.queue.isEmpty()) {
            entry.hasExpirable = false;
            if (wasExpirable)
                unregisterExpirable(key);
        }

        return result;
    }

    // ========== Listener-space helpers ==========

    /** MUST be called with this space's monitor held. */
    private LocalSpace<K, SpaceListener<K,V>> getSL() {
        if (sl == null)
            sl = new LSpace<>();
        return sl;
    }

    private void registerExpirable(K k, long t) {
        int g = (t > GCLONG) ? 1 : 0;
        synchronized (expLocks[g]) {
            expirables[g].add(k);
        }
    }

    private void unregisterExpirable(K k) {
        synchronized (expLocks[0]) {
            synchronized (expLocks[1]) {
                expirables[0].remove(k);
                expirables[1].remove(k);
            }
        }
    }

    // ========== Blocking core (shared) ==========

    @FunctionalInterface
    private interface Fetcher {
        Object fetch(KeyEntry entry);
    }

    /**
     * Common wait-loop for rd/in operations (key or template).
     *
     * Ensures:
     * - A timed call with a zero or negative budget makes one immediate check and never waits.
     * - Positive budgets are honoured in full, see {@link Deadline}.
     * - An interrupted wait returns null with the thread's interrupt flag set, timed or not.
     * - No premature null returns due to entry replacement (retries outer loop).
     * - Empty computeIfAbsent-created entries are removed on timeout/interrupt (postFetchHousekeeping).
     * - Does not orphan waiters because postFetchHousekeeping refuses to remove if hasValue waiters exist.
     */
    @SuppressWarnings("unchecked")
    private V awaitValue(K key, Fetcher fetcher, boolean timed, long timeoutMillis) {
        if (timed && timeoutMillis <= 0)
            return fetchNow(key, fetcher);

        final Deadline deadline = timed ? new Deadline(System.nanoTime(), timeoutMillis) : null;

        for (;;) {
            final KeyEntry entry = entries.computeIfAbsent(key, k -> new KeyEntry());

            entry.lockOutsideExec();
            try {
                if (entries.get(key) != entry)
                    continue;

                for (;;) {
                    Object obj = fetcher.fetch(entry);
                    if (obj != null) {
                        postFetchHousekeeping(key, entry);
                        return (V) obj;
                    }

                    try {
                        if (!timed) {
                            entry.hasValue.await();
                        } else {
                            long remaining = deadline.remaining(System.nanoTime());
                            if (remaining <= 0) {
                                // Avoid leaking empty entries created by computeIfAbsent when timing out.
                                postFetchHousekeeping(key, entry);
                                return null;
                            }
                            // The loop fetches again and re-reads the deadline after every wake-up.
                            entry.hasValue.awaitNanos(remaining);
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        // Avoid leaking an empty entry created by computeIfAbsent for an interrupted waiter.
                        postFetchHousekeeping(key, entry);
                        return null;
                    }

                    // If someone removed/replaced the entry, restart outer loop to bind to the current entry.
                    if (entries.get(key) != entry)
                        break;
                } // inner loop
            } finally {
                entry.lock.unlock();
            }
        } // outer loop
    }

    /** One immediate check for timed rd/in calls with a zero or negative budget. */
    @SuppressWarnings("unchecked")
    private V fetchNow(K key, Fetcher fetcher) {
        KeyEntry entry = entries.get(key);
        if (entry == null)
            return null;

        entry.lockOutsideExec();
        try {
            if (entries.get(key) != entry)
                return null;
            Object obj = fetcher.fetch(entry);
            postFetchHousekeeping(key, entry);
            return (V) obj;
        } finally {
            entry.lock.unlock();
        }
    }

    /**
     * Housekeeping that must run under entry.lock:
     * - Wake nrd waiters when queue becomes empty.
     * - Remove entry only if queue is empty AND no waiters are parked on hasValue (prevents orphaning).
     */
    private void postFetchHousekeeping(K key, KeyEntry entry) {
        if (!entry.queue.isEmpty())
            return;

        // Always wake nrd waiters when empty.
        entry.isEmpty.signalAll();

        // Remove only when safe (no hasValue waiters).
        if (entries.get(key) == entry && !entry.lock.hasWaiters(entry.hasValue)) {
            entries.remove(key, entry);
        }
    }

    /**
     * End of a lifetime or wait budget of any positive length in milliseconds.
     *
     * {@link System#nanoTime()} differences are only meaningful within {@link #MAX_NANOS},
     * so the deadline is kept as the end of a current step of at most that length plus the
     * milliseconds still owed after it. Each time a step is found to have ended, the next
     * one is taken from what is owed, and the deadline is reached once nothing is left.
     * The current time is passed in by the caller.
     */
    static final class Deadline implements Serializable {
        private static final long serialVersionUID = 1L;

        private long stepEnd;   // nanoTime at which the current step ends
        private long owed;      // milliseconds remaining after the current step

        Deadline(long now, long millis) {
            long step = Math.min(millis, MAX_MILLIS);
            this.stepEnd = now + step * ONE_MILLION;
            this.owed = millis - step;
        }

        /**
         * @param now current {@link System#nanoTime()}
         * @return nanoseconds left in the current step; zero or negative once the deadline is reached
         */
        synchronized long remaining(long now) {
            long remaining = stepEnd - now;
            while (remaining <= 0 && owed > 0) {
                long step = Math.min(owed, MAX_MILLIS);
                stepEnd += step * ONE_MILLION;
                owed -= step;
                remaining = stepEnd - now;
            }
            return remaining;
        }

        /** Orders by the time at which the whole deadline is reached. */
        int compareTo(Deadline other) {
            long dOwed = this.owed - other.owed;
            if (dOwed > 4 * MAX_MILLIS)     // larger than any difference between step ends
                return 1;
            if (dOwed < -4 * MAX_MILLIS)
                return -1;
            long dStep = this.stepEnd - other.stepEnd;
            long millis = dOwed + dStep / ONE_MILLION;
            return millis != 0 ? Long.signum(millis) : Long.signum(dStep % ONE_MILLION);
        }
    }

    /**
     * Expirable wrapper for values with timeout.
     */
    static class Expirable implements Comparable, Serializable {
        private static final long serialVersionUID = 0xA7F22BF5;

        Object value;
        final Deadline deadline;

        Expirable(Object value, Deadline deadline) {
            super();
            this.value = value;
            this.deadline = deadline;
        }

        boolean isExpired() {
            return isExpired(System.nanoTime());
        }

        boolean isExpired(long now) {
            return deadline.remaining(now) <= 0;
        }

        @Override
        public String toString() {
            return getClass().getName()
              + "@" + Integer.toHexString(hashCode())
              + ",value=" + value.toString()
              + ",expired=" + isExpired();
        }

        Object getValue() {
            return isExpired() ? null : value;
        }

        @Override
        public int compareTo(Object other) {
            return deadline.compareTo(((Expirable) other).deadline);
        }
    }

    /**
     * Periodic lease cleanup. Holds the space weakly so the executor does not keep it alive.
     */
    private static final class GCTask implements Runnable {
        private final WeakReference<LSpace<?,?>> ref;
        volatile ScheduledFuture<?> future;

        private GCTask(LSpace<?,?> space) {
            this.ref = new WeakReference<>(space);
        }

        @Override
        public void run() {
            LSpace<?,?> space = ref.get();
            if (space != null) {
                space.run();
            } else {
                ScheduledFuture<?> f = future;
                if (f != null)
                    f.cancel(false);
            }
        }
    }

    /**
     * Cleaner action: cancels the periodic task of an unreachable space.
     * Must not reference the space, or it would never become unreachable.
     */
    private static final class GCCancel implements Runnable {
        private final ScheduledFuture<?> future;

        private GCCancel(ScheduledFuture<?> future) {
            this.future = future;
        }

        @Override
        public void run() {
            future.cancel(false);
        }
    }

    // =========================
    // Test-only visibility hooks
    // =========================
    // Package-private on purpose (same package as tests).
    // These methods are intended strictly for unit tests that validate internal invariants.
    ScheduledFuture<?> gcFutureForTest() {
        return gcFuture;
    }

    boolean isExpirableTrackedForTest(K key) {
        synchronized (expLocks[0]) {
            synchronized (expLocks[1]) {
                return expirables[0].contains(key) || expirables[1].contains(key);
            }
        }
    }

    boolean isExpirableTrackedForTest(K key, int generation) {
        synchronized (expLocks[generation]) {
            return expirables[generation].contains(key);
        }
    }

    void forceTrackExpirableForTest(K key, int generation) {
        synchronized (expLocks[generation]) {
            expirables[generation].add(key);
        }
    }
}
