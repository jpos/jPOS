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

import java.io.*;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

import com.sleepycat.je.*;
import com.sleepycat.persist.EntityStore; 
import com.sleepycat.persist.StoreConfig; 
import com.sleepycat.persist.EntityCursor;
import com.sleepycat.persist.PrimaryIndex;
import com.sleepycat.persist.SecondaryIndex;
import com.sleepycat.persist.model.Entity;
import com.sleepycat.persist.model.Persistent;
import com.sleepycat.persist.model.PrimaryKey;
import com.sleepycat.persist.model.SecondaryKey;
import com.sleepycat.persist.model.Relationship;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.jpos.iso.ISOUtil;
import org.jpos.util.Log;
import org.jpos.util.Loggeable;
import org.jpos.util.Serializer;

/**
 * BerkeleyDB Jave Edition based persistent space implementation
 *
 * @author Alejandro Revilla
 * @since 1.6.5

 * @param <K> the key type
 * @param <V> the value type
 */
@SuppressWarnings("unchecked")
public class JESpace<K,V> extends Log implements LocalSpace<K,V>, PersistentSpace, Loggeable, Runnable {
    /** BerkeleyDB JE environment instance. */
    Environment dbe = null;
    /** BerkeleyDB JE entity store. */
    EntityStore store = null;
    /** Primary index for Ref entities. */
    PrimaryIndex<Long, Ref> pIndex = null;
    /** Primary index for GCRef entities. */
    PrimaryIndex<Long,GCRef> gcpIndex = null;
    /** Secondary index for Ref entities by key. */
    SecondaryIndex<String,Long, Ref> sIndex = null;
    /** Secondary index for GCRef entities by expiration time. */
    SecondaryIndex<Long,Long,GCRef> gcsIndex = null;
    /** Semaphore used to prevent concurrent GC runs. */
    Semaphore gcSem = new Semaphore(1);
    /** Local space used to manage space listeners. */
    LocalSpace<Object,SpaceListener> sl;
    /** Resolution in milliseconds for non-blocking read polling. */
    private static final long NRD_RESOLUTION = 500L;
    /** Delay in milliseconds between GC runs. */
    public static final long GC_DELAY = 15*1000L;
    /** Default transaction timeout in milliseconds. */
    public static final long DEFAULT_TXN_TIMEOUT = 30*1000L;
    /** Default lock timeout in milliseconds. */
    public static final long DEFAULT_LOCK_TIMEOUT = 120*1000L;
    private static final Serializer.DeserializationLimits DEFAULT_SERIAL_LIMITS =
        new Serializer.DeserializationLimits(32, 500_000, 8_388_608, 64L * 1024 * 1024);
    /** Future handle for the scheduled GC task. */
    private Future gcTask;
    private final Serializer.DeserializationLimits serialLimits;
    private final boolean allowPackagerMetadata;
    /** Attempts made at an operation that keeps being chosen as a deadlock victim. */
    private static final int MAX_DEADLOCK_ATTEMPTS = 10;
    private final ReentrantReadWriteLock queueLock = new ReentrantReadWriteLock();
    /** True for an instance handed out by {@link #getSpace(String, String)}. */
    private volatile boolean shared;
    private boolean released;   // guarded by queueLock's write lock

    /** Registry mapping space names to their JESpace instances. */
    static final Map<String,Space> spaceRegistrar = 
        new HashMap<String,Space> ();

    /**
     * Constructs a JESpace with the given name and path/parameter string.
     *
     * @param name   the space name (also used as the entity store name)
     * @param params comma-separated parameters; first element is the directory path
     * @throws SpaceError if the BerkeleyDB environment or store cannot be opened
     */
    public JESpace(String name, String params) throws SpaceError {
        super();
        try {
            EnvironmentConfig envConfig = new EnvironmentConfig();
            StoreConfig storeConfig = new StoreConfig();
            String[] p = ISOUtil.commaDecode(params);
            String path = p[0];
            serialLimits = new Serializer.DeserializationLimits(
                getPositiveParam("serial.max-depth", p, DEFAULT_SERIAL_LIMITS.maxDepth()),
                getPositiveParam("serial.max-references", p, DEFAULT_SERIAL_LIMITS.maxReferences()),
                getPositiveParam("serial.max-array-length", p, DEFAULT_SERIAL_LIMITS.maxArrayLength()),
                getPositiveParam("serial.max-bytes", p, DEFAULT_SERIAL_LIMITS.maxStreamBytes())
            );
            allowPackagerMetadata = getBooleanParam("serial.allow-packager-metadata", p, false);
            envConfig.setAllowCreate (true);
            envConfig.setTransactional(true);
            configureDurability(envConfig, p);
            envConfig.setLockTimeout(getParam("lock.timeout", p, DEFAULT_LOCK_TIMEOUT), TimeUnit.MILLISECONDS);
            envConfig.setTxnTimeout(getParam("txn.timeout", p, DEFAULT_TXN_TIMEOUT), TimeUnit.MILLISECONDS);
            storeConfig.setAllowCreate (true);
            storeConfig.setTransactional (true);

            File dir = new File(path);
            dir.mkdirs();

            dbe = new Environment (dir, envConfig);
            store = new EntityStore (dbe, name, storeConfig);
            pIndex = store.getPrimaryIndex (Long.class, Ref.class);
            gcpIndex = store.getPrimaryIndex (Long.class, GCRef.class);
            sIndex = store.getSecondaryIndex (pIndex, String.class, "key");
            gcsIndex = store.getSecondaryIndex (gcpIndex, Long.class, "expires");
            gcTask = SpaceFactory.getGCExecutor().scheduleAtFixedRate(this, GC_DELAY, GC_DELAY, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new SpaceError (e);
        }
    }

    public void out (K key, V value) {
        out (key, value, 0L);
    }
    public void out (K key, V value, long timeout) {
        enqueue(key, value, timeout, false);
    }
    public void push (K key, V value, long timeout) {
        enqueue(key, value, timeout, true);
    }
    private void enqueue(K key, V value, long timeout, boolean front) {
        requireEntry(key, value);
        requireOutsideExec();
        try {
            // A key's toString or a value's writeObject can itself use this space.
            // Run application code before taking the lock shared with takes.
            var entry = new PreparedEntry(key.toString(), value);
            queueLock.readLock().lock();
            try {
                db(() -> {
                    Transaction txn = dbe.beginTransaction(null, null);
                    try {
                        // JE assigns the id. Each attempt needs a fresh Ref and lease.
                        Ref ref = new Ref(entry, timeout);
                        if (front) {
                            pIndex.put(txn, ref);
                            pIndex.delete(txn, ref.getId());
                            ref.reverseId();
                        }
                        insert(txn, ref);
                        txn.commit();
                        txn = null;
                        return null;
                    } finally {
                        if (txn != null)
                            txn.abort();
                    }
                });
            } finally {
                queueLock.readLock().unlock();
            }
        } catch (SpaceError e) {
            throw e;
        } catch (Exception e) {
            throw new SpaceError(e);
        }
        entryAdded(key, value);
    }
    public void push (K key, V value) {
        push (key, value, 0L);
    }
    @SuppressWarnings("unchecked")
    public V rdp (Object key) {
        try {
            return (V) getObject (key, false);
        } catch (DatabaseException e) {
            throw new SpaceError (e);
        }
    }

    @SuppressWarnings("unchecked")
    public V in (Object key) {
        requireOutsideExec ();
        return (V) await (key, true, null);
    }
    @SuppressWarnings("unchecked")
    public V in (Object key, long timeout) {
        requireOutsideExec ();
        if (timeout <= 0L)
            return inp (key);       // zero or negative: one immediate check
        return (V) await (key, true, new LSpace.Deadline (System.nanoTime(), timeout));
    }

    @SuppressWarnings("unchecked")
    public V rd  (Object key) {
        requireOutsideExec ();
        return (V) await (key, false, null);
    }
    @SuppressWarnings("unchecked")
    public V rd  (Object key, long timeout) {
        requireOutsideExec ();
        if (timeout <= 0L)
            return rdp (key);       // zero or negative: one immediate check
        return (V) await (key, false, new LSpace.Deadline (System.nanoTime(), timeout));
    }

    /**
     * Waits for an entry. An interrupted wait returns null with the interrupt flag set.
     *
     * @param deadline end of the wait budget, or null to wait without limit
     */
    private synchronized Object await (Object key, boolean remove, LSpace.Deadline deadline) {
        for (;;) {
            Object obj = remove ? inp (key) : rdp (key);
            if (obj != null)
                return obj;
            try {
                if (deadline == null) {
                    this.wait ();
                } else {
                    long remaining = deadline.remaining (System.nanoTime());
                    if (remaining <= 0L)
                        return null;
                    TimeUnit.NANOSECONDS.timedWait (this, remaining);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }
    public void nrd  (Object key) {
        requireOutsideExec ();
        awaitAbsence (key);
    }
    private synchronized void awaitAbsence (Object key) {
        while (rdp (key) != null) {
            try {
                this.wait (NRD_RESOLUTION);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
    public V nrd  (Object key, long timeout) {
        requireOutsideExec ();
        return awaitAbsence (key, timeout);
    }
    private synchronized V awaitAbsence (Object key, long timeout) {
        if (timeout <= 0L)
            return rdp (key);       // zero or negative: one immediate check
        LSpace.Deadline deadline = new LSpace.Deadline (System.nanoTime(), timeout);
        for (;;) {
            V obj = rdp (key);
            if (obj == null)
                return null;
            long remaining = deadline.remaining (System.nanoTime());
            if (remaining <= 0L)
                return obj;
            try {
                TimeUnit.NANOSECONDS.timedWait (
                    this, Math.min (TimeUnit.MILLISECONDS.toNanos (NRD_RESOLUTION), remaining)
                );
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return obj;
            }
        }
    }
    @SuppressWarnings("unchecked")
    public V inp (Object key) {
        try {
            return (V) getObject (key, true);
        } catch (DatabaseException e) {
            throw new SpaceError (e);
        }
    }

    public boolean existAny (Object[] keys) {
        requireKeys (keys);
        requireOutsideExec ();
        return anyPresent (keys);
    }
    public boolean existAny (Object[] keys, long timeout) {
        requireKeys (keys);
        requireOutsideExec ();
        if (keys.length == 0)
            return false;
        if (timeout <= 0L)
            return anyPresent (keys);   // zero or negative: one immediate scan
        LSpace.Deadline deadline = new LSpace.Deadline (System.nanoTime(), timeout);
        // Scanning under the monitor, as rd and in do, so that a write is not missed.
        synchronized (this) {
            for (;;) {
                if (anyPresent (keys))
                    return true;
                long remaining = deadline.remaining (System.nanoTime());
                if (remaining <= 0L)
                    return false;
                try {
                    TimeUnit.NANOSECONDS.timedWait (this, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }
    private boolean anyPresent (Object[] keys) {
        for (Object key : keys) {
            if (rdp (key) != null)
                return true;
        }
        return false;
    }
    /** Validates the whole array before any key is inspected. */
    private static void requireKeys (Object[] keys) {
        Objects.requireNonNull (keys, "keys");
        for (Object key : keys)
            Objects.requireNonNull (key, "key");
    }
    /** Validates a producer's arguments before anything is written or removed. */
    private static void requireEntry (Object key, Object value) {
        Objects.requireNonNull (key, "key");
        Objects.requireNonNull (value, "value");
    }

    /**
     * Refuses an operation made on the space itself from inside an exec callback: it would
     * run in a transaction of its own and wait for the locks of the callback that called it.
     * Entry points that take this space's monitor check first: another thread may hold the
     * monitor while it waits for the callback to end.
     */
    private void requireOutsideExec () {
        if (queueLock.isWriteLockedByCurrentThread())
            throw new IllegalStateException(
              "exec callback is running on this thread; use the SpaceTxn view");
    }

    @Override
    public <R> R exec(java.util.function.Function<SpaceTxn<K,V>,R> body) {
        ExecScope.checkNesting();
        Objects.requireNonNull(body);
        var notices = new java.util.ArrayList<Map.Entry<K,V>>();
        R result;
        boolean interrupted = Thread.interrupted();
        queueLock.writeLock().lock();
        try {
            var config = new TransactionConfig().setSerializableIsolation(true);
            Transaction txn = dbe.beginTransaction(null, config);
            boolean committed = false;
            try {
                result = new ExecScope<K,V>(new ExecScope.Queues<K,V>() {
                    public Object queueId(K key) { return key.toString(); }
                    public V head(K key, boolean take) {
                        return (V) fetch(txn, key, take);
                    }
                    public void clear(K key) { clearKey(txn, key.toString()); }
                    public void insert(K key, V value, boolean front, long lifetime) {
                        Ref ref = new Ref(key.toString(), value, lifetime);
                        if (front) {
                            pIndex.put(txn, ref);
                            pIndex.delete(txn, ref.getId());
                            ref.reverseId();
                        }
                        JESpace.this.insert(txn, ref);
                        notices.add(Map.entry(key, value));
                    }
                }).run(body);
                txn.commit();
                committed = true;
            } catch (Throwable failure) {
                // Every exceptional exit, whatever its type: a callback written in another JVM
                // language can throw a checked exception without declaring it. The failure of
                // the callback or of the commit is what the caller needs to see.
                if (!committed) {
                    try { txn.abort(); }
                    catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                }
                throw failure;
            }
        } catch (DatabaseException e) {
            throw new SpaceError(e);
        } finally {
            queueLock.writeLock().unlock();
            if (interrupted) Thread.currentThread().interrupt();
        }
        synchronized (this) { notifyAll(); }
        if (sl != null) notices.forEach(n -> notifyListeners(n.getKey(), n.getValue()));
        return result;
    }

    private void clearKey(Transaction txn, String key) {
        try (EntityCursor<Ref> cursor = sIndex.subIndex(key).entities(txn, null)) {
            for (Ref ref = cursor.first(LockMode.RMW); ref != null; ref = cursor.next(LockMode.RMW)) {
                cursor.delete();
                if (ref.hasExpiration()) gcpIndex.delete(txn, ref.getId());
            }
        }
    }

    public void put (K key, V value, long timeout) {
        requireEntry (key, value);
        requireOutsideExec ();
        // Replacements are serialized so that two of them cannot both find the key
        // empty; readers and takers are kept out by the transaction.
        try {
            var entry = new PreparedEntry(key.toString(), value);
            queueLock.writeLock().lock();
            try {
                db (() -> {
                    Transaction txn = dbe.beginTransaction (null, null);
                    try {
                        clearKey(txn, entry.key());
                        insert (txn, new Ref (entry, timeout));
                        txn.commit(); txn = null;
                        return null;
                    } finally {
                        if (txn != null)
                            txn.abort();
                    }
                });
            } finally {
                queueLock.writeLock().unlock();
            }
        } catch (SpaceError e) {
            throw e;
        } catch (Exception e) {
            throw new SpaceError(e);
        }
        entryAdded (key, value);
    }
    /** Removes all existing entries for the key then writes a single entry (head-of-queue replacement).
     * @param key the entry key
     * @param value the new value
     */
    public void put (K key, V value) {
        put (key, value, 0L);
    }
    private void insert (Transaction txn, Ref ref) throws DatabaseException {
        pIndex.put (txn, ref);
        if (ref.hasExpiration())
            gcpIndex.putNoReturn (txn, new GCRef (ref.getId(), ref.getExpiration()));
    }
    private void entryAdded (Object key, Object value) {
        synchronized (this) {
            notifyAll ();
        }
        if (sl != null)
            notifyListeners (key, value);
    }
    /** A database operation; each run uses its own transaction. */
    private interface DbOp<T> {
        T run () throws DatabaseException;
    }
    /**
     * Runs a database operation, again if it was chosen as a deadlock victim.
     *
     * A pending interrupt is held back while the operation runs and set again
     * afterwards: Berkeley DB invalidates the whole environment when it finds the
     * calling thread interrupted.
     */
    private <T> T db (DbOp<T> op) throws DatabaseException {
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    return op.run();
                } catch (DeadlockException e) {
                    if (attempt >= MAX_DEADLOCK_ATTEMPTS)
                        throw e;
                }
            }
        } finally {
            if (interrupted)
                Thread.currentThread().interrupt();
        }
    }
    /** Runs a garbage-collection pass removing expired entries from the BDB JE store.
     * @throws DatabaseException on BDB error
     */
    public void gc () throws DatabaseException {
        requireOutsideExec ();
        if (!gcSem.tryAcquire())
            return;
        try {
            db (() -> {
                Transaction txn = dbe.beginTransaction (null, null);
                EntityCursor<GCRef> cursor = null;
                try {
                    cursor = gcsIndex.entities (
                        txn, 0L, true, Instant.now().toEpochMilli(), false, null
                    );
                    for (GCRef gcRef = cursor.first (LockMode.RMW); gcRef != null; gcRef = cursor.next (LockMode.RMW)) {
                        pIndex.delete (txn, gcRef.getId());
                        cursor.delete ();
                    }
                    cursor.close();
                    cursor = null;
                    txn.commit();
                    txn = null;
                    return null;
                } finally {
                    if (cursor != null)
                        cursor.close();
                    if (txn != null)
                        txn.abort();
                }
            });
            if (sl != null) {
                synchronized (this) {
                    if (sl != null && sl.getKeySet().isEmpty())
                        sl = null;
                }
            }
        } finally {
            gcSem.release();
        }
    }
    public void run() {
        try {
            gc();
        } catch (Exception e) {
            warn(e);
        }
    }
    /**
     * Releases the store of a space created with the constructor, so that it can be
     * opened again. A space obtained from {@link #getSpace(String, String)} or
     * {@link SpaceFactory} is shared by all its users and ignores this call.
     * A callback or operation in progress is allowed to finish first, and closing
     * a space that is already closed does nothing.
     */
    public void close () throws DatabaseException {
        requireOutsideExec ();
        if (shared)
            return;
        release ();
    }
    private void release () throws DatabaseException {
        queueLock.writeLock().lock();
        try {
            if (released)
                return;
            released = true;
            gcSem.acquireUninterruptibly();     // kept: no collection after the store is closed
            gcTask.cancel(false);
            while (!gcTask.isDone()) {
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ignored) { }
            }
            store.close ();
            dbe.close();
        } finally {
            queueLock.writeLock().unlock();
        }
    }

    /** Returns (or creates) the named JESpace stored at the given path.
     * The instance is shared: {@link #close()} has no effect on it.
     * @param name space name
     * @param path filesystem path for BDB JE environment
     * @return the JESpace instance
     */
    public synchronized static JESpace getSpace (String name, String path)
    {
        JESpace sp = (JESpace) spaceRegistrar.get (name);
        if (sp == null) {
            sp = new JESpace(name, path);
            sp.shared = true;
            spaceRegistrar.put (name, sp);
        }
        return sp;
    }
    /** Releases a shared space and forgets it, for tests that need the store closed. */
    synchronized static void releaseForTest (String name) {
        JESpace sp = (JESpace) spaceRegistrar.remove (name);
        if (sp != null)
            sp.release ();
    }
    /** Returns (or creates) the named JESpace using the name as the storage path.
     * @param name space name and storage path
     * @return the JESpace instance
     */
    public static JESpace getSpace (String name) {
        return getSpace (name, name);        
    }
    private Object getObject (Object key, boolean remove) throws DatabaseException {
        Objects.requireNonNull (key, "key");
        requireOutsideExec ();
        if (!remove)
            return db(() -> fetch(key, false));
        // A take and a multi-key callback may compete for both the primary and
        // secondary index records. Serialize takes with callbacks before entering JE.
        queueLock.readLock().lock();
        try {
            return db(() -> fetch(key, true));
        } finally {
            queueLock.readLock().unlock();
        }
    }
    private Object fetch (Object key, boolean remove) throws DatabaseException {
        Transaction txn = dbe.beginTransaction(null, null);
        try {
            Object value = fetch(txn, key, remove);
            txn.commit();
            txn = null;
            return value;
        } finally {
            if (txn != null) txn.abort();
        }
    }

    private Object fetch(Transaction txn, Object key, boolean remove) {
        Template tmpl = key instanceof Template t ? t : null;
        String storedKey = (tmpl != null ? tmpl.getKey() : key).toString();
        try (EntityCursor<Ref> cursor = sIndex.subIndex(storedKey).entities(txn, null)) {
            LockMode mode = remove ? LockMode.RMW : null;
            for (Ref ref = cursor.first(mode); ref != null; ref = cursor.next(mode)) {
                if (ref.isActive()) {
                    Object value = ref.getValue(serialLimits, allowPackagerMetadata);
                    if (tmpl != null && !tmpl.equals(value)) continue;
                    if (remove) {
                        cursor.delete();
                        if (ref.hasExpiration()) gcpIndex.delete(txn, ref.getId());
                    }
                    return value;
                }
                cursor.delete();
                if (ref.hasExpiration()) gcpIndex.delete(txn, ref.getId());
            }
            return null;
        }
    }
    private LocalSpace<Object,SpaceListener> getSL() {
        synchronized (this) {
            if (sl == null)
                sl = new TSpace<Object,SpaceListener>();
        }
        return sl;
    }

    private void notifyListeners (Object key, Object value) {
        Set<SpaceListener> listeners = new HashSet<SpaceListener>();
        synchronized (this) {
            if (sl == null)
                return;
            SpaceListener s = null;
            while ((s = sl.inp(key)) != null)
                listeners.add(s);
            for (SpaceListener spl: listeners)
                sl.out(key, spl);
        }
        for (SpaceListener spl: listeners)
            spl.notify (key, value);
    }

    public void addListener(Object key, SpaceListener listener) {
        requireOutsideExec ();
        synchronized (this) {
            getSL().out (key, listener);
        }
    }

    public void addListener(Object key, SpaceListener listener, long timeout) {
        requireOutsideExec ();
        synchronized (this) {
            getSL().out (key, listener);
        }
    }

    public void removeListener(Object key, SpaceListener listener) {
        requireOutsideExec ();
        synchronized (this) {
            if (sl != null)
                sl.inp (new ObjectTemplate (key, listener));
        }
    }

    public Set getKeySet() {
        requireOutsideExec ();
        Set res = new HashSet();
        Transaction txn = null;
        EntityCursor<Ref> cursor = null;
        try {
            txn = dbe.beginTransaction (null, null);
            cursor = sIndex.entities(txn, null);
            for (Ref ref : cursor)
                res.add(ref.getKey());
            cursor.close();
            cursor = null;
            txn.commit();
            txn = null;
        } catch (IllegalStateException ex) {
            warn (ex);
        } finally {
            if (cursor != null)
                cursor.close ();
            if (txn != null)
                txn.abort();
        }

        return res;
    }

  public int size(Object key) {
      requireOutsideExec ();
      Transaction txn = null;
      EntityCursor<Ref> cursor = null;
      try {
          txn = dbe.beginTransaction (null, null);
          cursor = sIndex.subIndex(key.toString()).entities(txn, null);
          int keyCount = 0;
          for (Ref ref : cursor)
              if (ref.isActive())
                  keyCount++;
          cursor.close();
          cursor = null;
          txn.commit();
          txn = null;
          return keyCount;
      } catch (IllegalStateException e) {
          return -1;
      } finally {
          if (cursor != null)
              cursor.close ();
          if (txn != null)
              txn.abort();
      }
  }

    private record PreparedEntry(String key, Object value) {
        private PreparedEntry {
            value = Ref.serialize(value);
        }
    }

    /**
     * Persistent entity representing a single space entry (key/value with optional expiration).
     */
    @Entity
    public static class Ref {
        @PrimaryKey(sequence="Ref.id")
        /** Auto-generated primary key for this Ref. */
        private long id;

        @SecondaryKey(relate= Relationship.MANY_TO_ONE)
        /** The space key associated with this Ref. */
        private String key;

        /** Expiration timestamp in epoch milliseconds, or 0 if no expiration. */
        private long expires;
        /** The serialized or native value stored in the space. */
        private Object value;

        /** Default constructor required by BerkeleyDB JE. */
        public Ref () {
            super();
        }

        /**
         * Constructs a Ref for the given key, value and timeout.
         *
         * @param key     the space key
         * @param value   the value to store
         * @param timeout timeout in milliseconds, or 0 for no expiration
         */
        public Ref (String key, Object value, long timeout) {
            this(new PreparedEntry(key, value), timeout);
        }

        private Ref(PreparedEntry entry, long timeout) {
            this.key = entry.key();
            this.value = entry.value();
            if (timeout > 0L)
                this.expires = expiration (Instant.now().toEpochMilli(), timeout);
        }

        /**
         * Last epoch millisecond at which an entry written at {@code now} with a
         * positive lifetime is live. When that falls beyond the range of the clock
         * the result is {@code Long.MAX_VALUE}, a time the clock never passes, so
         * the entry stays leased and is live at every time the clock can show.
         */
        static long expiration (long now, long timeout) {
            long expires = now + timeout;
            return expires < now ? Long.MAX_VALUE : expires;
        }

        /**
         * Returns the primary key id of this Ref.
         *
         * @return the primary key
         */
        public long getId() {
            return id;
        }

        /**
         * Negates the id to push this entry to the front of an ordered scan (push semantics).
         */
        public void reverseId() {
            this.id = -this.id;
        }

        /**
         * Returns {@code true} if this Ref has passed its expiration time.
         *
         * @return {@code true} if expired
         */
        public boolean isExpired () {
            return isExpired (Instant.now().toEpochMilli());
        }

        boolean isExpired (long now) {
            return expires > 0L && expires < now;
        }

        /**
         * Returns {@code true} if this Ref has not yet expired.
         *
         * @return {@code true} if still active
         */
        public boolean isActive () {
            return !isExpired();
        }

        /**
         * Returns the space key of this Ref.
         *
         * @return the key string
         */
        public Object getKey () {
            return key;
        }

        /**
         * Returns the deserialized value of this Ref.
         *
         * @return the stored value
         */
        public Object getValue () {
            return deserialize(value, DEFAULT_SERIAL_LIMITS, false);
        }

        private Object getValue (Serializer.DeserializationLimits limits, boolean allowPackagerMetadata) {
            return deserialize(value, limits, allowPackagerMetadata);
        }

        /**
         * Returns the expiration timestamp in epoch milliseconds.
         *
         * @return expiration time, or 0 if no expiration is set
         */
        public long getExpiration () {
            return expires;
        }

        /**
         * Returns {@code true} if this Ref has an expiration set.
         *
         * @return {@code true} if an expiration time is set
         */
        public boolean hasExpiration () {
            return expires > 0L;
        }
        private static boolean isPersistent (Class<?> c) {
            return
                c.isPrimitive() ||
                c.isAnnotationPresent(Entity.class) ||
                c.isAnnotationPresent(Persistent.class);
        }
        private static Object serialize (Object obj) {
            Class cls = obj.getClass();
            if (isPersistent (cls))
                return obj;

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try {
                ObjectOutputStream os = new ObjectOutputStream(baos);
                os.writeObject(obj);
                obj = baos.toByteArray();
            } catch (IOException e) {
                throw new SpaceError (e);
            }
            return obj;
        }
        private Object deserialize (
          Object obj, Serializer.DeserializationLimits limits, boolean allowPackagerMetadata
        ) {
            Class cls = obj.getClass();
            if (isPersistent (cls))
                return obj;

            try {
                // Berkeley JE has already materialized this byte[]; this limits Java deserialization.
                return allowPackagerMetadata
                  ? Serializer.deserializeWithLimitsAndAllowList(
                      (byte[]) obj, limits, "org.jpos.iso.packager."
                    )
                  : Serializer.deserializeWithLimits((byte[]) obj, limits);
            } catch (Exception e) {
                throw new SpaceError (e);
            }

        }
    }
    
    public void dump(PrintStream p, String indent) {
        requireOutsideExec ();
        Transaction txn = null;
        EntityCursor<Ref> cursor = null;
        int count = 0;
        try {
            txn = dbe.beginTransaction (null, null);
            cursor = sIndex.entities(txn, null);
            String key = null;
            int keyCount = 0;
            for (Ref ref : cursor) {
                if (ref.getKey().equals(key)) {
                    keyCount++;
                } else {
                    if (key != null) {
                        dumpKey (p, indent, key, keyCount);
                        count++;
                    }
                    keyCount = 1;
                    key = ref.getKey().toString();
                }
            }
            if (key != null) {
                dumpKey (p, indent, key, keyCount);
                count++;
            }
            p.println(indent+"<keycount>"+count+"</keycount>");
            cursor.close(); cursor = null;
            txn.commit(); txn = null;
        } catch (IllegalStateException e) {
            //Empty Cursor
            p.println(indent+"<keycount>0</keycount>");
        } finally {
            if (cursor != null)
                cursor.close ();
            if (txn != null)
                txn.abort();
        }
    }

    private void dumpKey (PrintStream p, String indent, String key, int count) {
        if (count > 0)
            p.printf ("%s<key size='%d'>%s</key>\n", indent, count, key);
        else
            p.printf ("%s<key>%s</key>\n", indent, key);
    }

    private static void configureDurability(EnvironmentConfig config, String[] params) {
        boolean specified = false;
        for (int i = 1; i < params.length; i++) {
            String[] option = params[i].split("=", 2);
            if (!EnvironmentConfig.TXN_DURABILITY.equals(option[0].trim()))
                continue;
            if (specified || option.length != 2)
                throw new IllegalArgumentException("Expected one je.txn.durability setting with a value");
            specified = true;
            // Both the URI and the JE policy use commas. Accept literal commas as well
            // as an entire value encoded as one parameter with ISOUtil.commaEncode.
            StringBuilder value = new StringBuilder(option[1].trim());
            while (i + 1 < params.length && !params[i + 1].contains("="))
                value.append(',').append(params[++i].trim());
            String policy = value.toString();
            if (!policy.matches("[A-Za-z_]+(,[A-Za-z_]+){0,2}"))
                throw new IllegalArgumentException("Invalid je.txn.durability: " + policy);
            config.setDurability(Durability.parse(policy));
        }
    }

    private long getParam (String name, String[] params, long defaultValue) {
        for (String s : params) {
            if (s.contains(name)) {
                int pos = s.indexOf('=');
                if (pos >=0 && s.length() > pos)
                    return Long.valueOf(s.substring(pos+1).trim());
            }
        }
        return defaultValue;
    }

    private long getPositiveParam (String name, String[] params, long defaultValue) {
        for (String s : params) {
            int pos = s.indexOf('=');
            if (pos >= 0 && name.equals(s.substring(0, pos).trim())) {
                long value = Long.parseLong(s.substring(pos + 1).trim());
                if (value <= 0)
                    throw new IllegalArgumentException(name + " must be positive");
                return value;
            }
            if (name.equals(s.trim()))
                throw new IllegalArgumentException(name + " must have a positive value");
        }
        return defaultValue;
    }

    private boolean getBooleanParam (String name, String[] params, boolean defaultValue) {
        for (String s : params) {
            int pos = s.indexOf('=');
            if (pos >= 0 && name.equals(s.substring(0, pos).trim())) {
                String value = s.substring(pos + 1).trim();
                if ("true".equalsIgnoreCase(value))
                    return true;
                if ("false".equalsIgnoreCase(value))
                    return false;
                throw new IllegalArgumentException(name + " must be true or false");
            }
            if (name.equals(s.trim()))
                throw new IllegalArgumentException(name + " must have a boolean value");
        }
        return defaultValue;
    }

    /**
     * Persistent entity used by the garbage collector to track expiring Ref entries.
     */
    @Entity
    public static class GCRef {
        @PrimaryKey
        /** The id of the corresponding Ref entry to be garbage collected. */
        private long id;

        @SecondaryKey(relate=Relationship.MANY_TO_ONE)
        /** Expiration timestamp in epoch milliseconds used to order GC candidates. */
        private long expires;

        /** Default constructor required by BerkeleyDB JE. */
        public GCRef () {
            super();
        }

        /**
         * Constructs a GCRef for the given Ref id and expiration time.
         *
         * @param id      the id of the Ref to be collected
         * @param expires the expiration timestamp in epoch milliseconds
         */
        public GCRef (long id, long expires) {
            this.id = id;
            this.expires = expires;
        }

        /**
         * Returns the id of the corresponding Ref entry.
         *
         * @return the Ref primary key
         */
        public long getId() {
            return id;
        }

        /**
         * Returns {@code true} if the expiration time has passed.
         *
         * @return {@code true} if this GCRef is expired
         */
        public boolean isExpired () {
            return expires > 0L && expires < Instant.now().toEpochMilli();
        }

        /**
         * Returns the expiration timestamp in epoch milliseconds.
         *
         * @return expiration time
         */
        public long getExpiration () {
            return expires;
        }
    }
}
