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

package org.jpos.transaction;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.jdom2.Element;
import org.jdom2.output.Format;
import org.jdom2.output.XMLOutputter;
import org.jpos.iso.ISOUtil;
import org.jpos.log.AuditLogEvent;
import org.jpos.log.AuditLogEventConvertible;
import org.jpos.log.evt.ContextEvt;
import org.jpos.util.*;
import org.jpos.rc.Result;

import java.io.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import static org.jpos.transaction.ContextConstants.*;

/** Transaction context carrying typed key-value pairs that flow through participant pipelines. */
public class Context implements Externalizable, Loggeable, Cloneable, Pausable, AuditLogEventConvertible {
    @Serial
    private static final long serialVersionUID = 2604524947983441462L;
    private static final int MAX_EXTERNALIZED_ENTRIES = 10_000;
    private transient Map<Object,Object> map; // transient map
    private Map<Object,Object> pmap;          // persistent (serializable) map
    private transient boolean trace = false;
    private CompletableFuture<Integer> pausedFuture;
    private long timeout;
    private final Lock lock = new ReentrantLock();
    /** Default constructor. */
    public Context () {
        super ();
    }

    /**
     * Puts an Object in the transient Map.
     * <p>
     * The key becomes transient: if it had a persistent entry, that entry is
     * removed, so the value it replaces is not serialized with this Context.
     * </p>
     * @param key the map key
     * @param value the value to store
     */
    public void put (Object key, Object value) {
        if (trace && !(key instanceof Inhibit)) {
            getProfiler().checkPoint(
                String.format("%s='%s' [%s]", getKeyName(key), value, Caller.info(1))
            );
        }
        clearPersisted (key);
        getMap().put (key, value);
        synchronized (this) {
            notifyAll();
        }
    }
    /**
     * Puts an Object in the transient or persistent Map.
     * <p>
     * The value replaces whatever the key held before in both maps. When it is
     * not stored in the persistent map, because {@code persist} is false or the
     * value is not {@link Serializable}, the key becomes transient: any
     * persistent entry it had is removed, so the value it replaces is not
     * serialized with this Context.
     * </p>
     * @param key the map key
     * @param value the value to store
     * @param persist true to also store in the persistent map
     */
    public void put (Object key, Object value, boolean persist) {
        if (trace && !(key instanceof Inhibit)) {
            getProfiler().checkPoint(
                String.format("%s(P)='%s' [%s]", getKeyName(key), value, Caller.info(1))
            );
        }
        if (persist && value instanceof Serializable)
            getPMap().put (key, value);
        else
            clearPersisted (key);
        getMap().put(key, value);
    }

    /**
     * Removes the persistent entry of a key, without creating the persistent map.
     * @param key the key
     */
    private void clearPersisted (Object key) {
        Map<Object,Object> pm = pmap;
        if (pm != null)
            pm.remove (key);
    }

    /**
     * Persists a transient entry
     * @param key the key
     */
    public void persist (Object key) {
        Object value = get(key);
        if (value instanceof Serializable)
            getPMap().put (key, value);
    }

    /**
     * Evicts a persistent entry
     * @param key the key
     */
    public void evict (Object key) {
        getPMap().remove (key);
    }

    /**
     * Get object instance from transaction context.
     *
     * @param <T> desired type of object instance
     * @param key the key of object instance
     * @return object instance if exist in context or {@code null} otherwise
     */
    public <T> T get(Object key) {
        @SuppressWarnings("unchecked")
        T obj = (T) getMap().get(key);
        return obj;
    }

    /**
     * Check if key present
     * @param key the key
     * @return true if present
     */
    public boolean hasKey(Object key) {
        return getMap().containsKey(key);
    }

    /**
     * Determines whether the specified keys are all present in the map.
     * This method accepts a variable number of key arguments and supports
     * both Object[] and String keys. When the key is a String, it can contain
     * multiple keys separated by a '|' character, and the method will return
     * true if any of those keys is present in the map. The method does not
     * support nested arrays of keys.
     *
     * @param keys A variable-length array of keys to check for in the map.
     *             These keys can be of any Object type or String containing
     *             multiple keys separated by '|'.
     * @return true if all specified keys (or any of the '|' separated keys
     *         within a String key) are present in the map, false otherwise.
     */
    public boolean hasKeys(Object... keys) {
        Map<Object,Object> m = getMap();
        return Arrays.stream(keys)
          .flatMap(obj -> obj instanceof Object[] ? Arrays.stream((Object[]) obj) : Stream.of(obj))
          .allMatch(key -> {
              if (key == null) {
                  return m.containsKey(null);  // Explicit null check
              }
              if (!(key instanceof String s)) {
                  return m.containsKey(key) || m.containsKey(key.toString().strip());
              }
              s = s.strip();
              if (s.contains("|")) {
                  return Arrays.stream(s.split("\\|"))
                    .map(String::strip)
                    .anyMatch(m::containsKey);
              }
              return m.containsKey(s);
        });
    }

    /**
     * Returns a comma-separated string of keys that are not present in the map.
     * This method accepts a variable number of key arguments and supports
     * both Object[] and String keys. When the key is a String, it can contain
     * multiple keys separated by a '|' character, and the method will return
     * the keys not present in the map. The method does not support nested arrays of keys.
     *
     * @param keys A variable-length array of keys to check for their absence in the map.
     *             These keys can be of any Object type or String containing
     *             multiple keys separated by '|'.
     * @return A comma-separated string of keys that are not present in the map.
     *         If all the specified keys (or any of the '|' separated keys within
     *         a String key) are present in the map, an empty string is returned.
     */
    public String keysNotPresent (Object... keys) {
        Map<Object, Object> m = getMap();
        StringJoiner notFoundKeys = new StringJoiner(",");

        Arrays.stream(keys)
          .flatMap(obj -> obj instanceof Object[] ? Arrays.stream((Object[]) obj) : Stream.of(obj))
          .forEach(key -> {
              boolean keyPresent;

              if (key instanceof String s) {
                  s = s.strip();
                  if (s.contains("|")) {
                      keyPresent = Arrays.stream(s.split("\\|"))
                        .map(String::strip)
                        .anyMatch(m::containsKey);
                  } else {
                      keyPresent = m.containsKey(s);
                  }
              } else {
                  keyPresent = m.containsKey(key) || m.containsKey(key.toString().strip());
              }

              if (!keyPresent) {
                  notFoundKeys.add(key.toString().strip());
              }
          });

        return notFoundKeys.toString();
    }


    /**
     * Check key exists present persisted map
     * @param key the key
     * @return true if present
     */
    public boolean hasPersistedKey(Object key) {
        return getPMap().containsKey(key);
    }

    /**
     * Move entry to new key name
     * Moves the value from one key to another.
     * @param <T> the expected type
     * @param from source key
     * @param to destination key
     * @return the moved value (or null if source key not present)
     */
    public synchronized <T> T move(Object from, Object to) {
        T obj = get(from);
        if (obj != null) {
            put(to, obj, hasPersistedKey(from));
            remove(from);
        }
        return obj;
    }

    /**
     * Get object instance from transaction context.
     *
     * @param <T> desired type of object instance
     * @param key the key of object instance
     * @param defValue default value returned if there is no value in context
     * @return object instance if exist in context or {@code defValue} otherwise
     */
    public <T> T get(Object key, T defValue) {
        @SuppressWarnings("unchecked")
        T obj = (T) getMap().get(key);
        return obj != null ? obj : defValue;
    }

    /**
     * Removes the value associated with the given key from both transient and persistent maps.
     * @param <T> the expected type
     * @param key the key to remove
     * @return the removed value, or null
     */
    public synchronized <T> T remove(Object key) {
        getPMap().remove(key);
        @SuppressWarnings("unchecked")
        T obj = (T) getMap().remove(key);
        return obj;
    }

    /**
     * Returns the value as a String, converting it if necessary.
     * @param key the map key
     * @return the value as a String, or null
     */
    public String getString (Object key) {
        Object obj = getMap().get (key);
        if (obj instanceof String)
            return (String) obj;
        else if (obj != null)
            return obj.toString();
        return null;
    }
    /**
     * Returns the value as a String, or a default if not found.
     * @param key the map key
     * @param defValue default if not found
     * @return the value as String, or defValue
     */
    public String getString (Object key, String defValue) {
        Object obj = getMap().get (key);
        if (obj instanceof String)
            return (String) obj;
        else if (obj != null)
            return obj.toString();
        return defValue;
    }
    public void dump (PrintStream p, String indent) {
        String inner = indent + "  ";
        p.println (indent + "<context>");
        dumpMap (p, inner);
        p.println (indent + "</context>");
    }
    /**
     * Returns a structured snapshot of this Context for typed log writers
     * (e.g. {@code JsonlLogWriter}). Values are converted as follows:
     *
     * <ul>
     *   <li>{@link AuditLogEventConvertible} → nested {@link AuditLogEvent}
     *       (so a {@code PROFILER} entry becomes a structured
     *       {@link ContextEvt} payload, not a text blob)</li>
     *   <li>{@code byte[]} → hexadecimal string</li>
     *   <li>{@link Loggeable} → its {@code dump()} string</li>
     *   <li>everything else → the original value (passed to the serializer)</li>
     * </ul>
     *
     * <p>Entries whose key starts with {@code "."} or {@code "*"} are skipped,
     * mirroring {@link #dumpEntry}.</p>
     *
     * @return a {@link ContextEvt} reflecting the current transient entries
     */
    @Override
    public AuditLogEvent toAuditEvent() {
        Map<String, Object> out = new LinkedHashMap<>();
        getMapClone().forEach((k, v) -> {
            String key = getKeyName(k);
            if (k instanceof Inhibit || key.startsWith(".") || key.startsWith("*"))
                return;
            out.put(key, convertEntry(v));
        });
        return new ContextEvt(out);
    }

    private static Object convertEntry(Object v) {
        if (v == null)
            return null;
        if (v instanceof AuditLogEventConvertible c)
            return c.toAuditEvent();
        if (v instanceof byte[] b)
            return ISOUtil.hexString(b);
        if (v instanceof short[] s)
            return Arrays.toString(s);
        if (v instanceof int[] i)
            return Arrays.toString(i);
        if (v instanceof long[] l)
            return Arrays.toString(l);
        if (v instanceof Object[] o)
            return Arrays.toString(o);
        if (v instanceof Loggeable l) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (PrintStream ps = new PrintStream(baos)) {
                l.dump(ps, "");
            }
            return baos.toString().trim();
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((mk, mv) -> out.put(String.valueOf(mk), convertEntry(mv)));
            return out;
        }
        if (v instanceof Collection<?> col) {
            List<Object> out = new ArrayList<>(col.size());
            for (Object e : col)
                out.add(convertEntry(e));
            return out;
        }
        if (v instanceof String || v instanceof Number ||
            v instanceof Boolean || v instanceof Character ||
            v instanceof Enum<?>) {
            return v;
        }
        // Anything else (Netty FullHttpRequest, JPA proxy, third-party
        // infra types, …) — render with toString() so the JSON writer
        // never falls over on an opaque type, but the log pipeline still
        // gets a human-readable value.
        return v.toString();
    }
    /**
     * Retrieves a persistent value by key, waiting up to {@code timeout} milliseconds.
     * @param <T> the expected return type
     * @param key the key
     * @param timeout maximum wait time in milliseconds
     * @return the value, or {@code null} on timeout
     */
    @SuppressWarnings("unchecked")
    public synchronized <T> T get (Object key, long timeout) {
        T obj;
        long now = System.currentTimeMillis();
        long end = now + timeout;
        while ((obj = (T) getMap().get (key)) == null &&
                (now = System.currentTimeMillis()) < end)
        {
            try {
                if (end > now)
                    this.wait (end - now);
            } catch (InterruptedException ignored) { }
        }
        return obj;
    }
    public void writeExternal (ObjectOutput out) throws IOException {
        out.writeByte (0);  // reserved for future expansion (version id)
        Set s = getPMap().entrySet();
        out.writeInt (s.size());
        Iterator iter = s.iterator();
        while (iter.hasNext()) {
            Map.Entry entry = (Map.Entry) iter.next();
            out.writeObject(entry.getKey());
            out.writeObject(entry.getValue());
        }
    }
    public void readExternal  (ObjectInput in) 
        throws IOException, ClassNotFoundException
    {
        in.readByte();  // ignore version for now
        int size = in.readInt();
        if (size < 0)
            throw new InvalidObjectException("Negative entry count in serialized Context");
        if (size > MAX_EXTERNALIZED_ENTRIES)
            throw new InvalidObjectException("Too many entries in serialized Context");
        Map<Object,Object> entries = new LinkedHashMap<>();
        for (int i=0; i<size; i++) {
            String k = (String) in.readObject();
            Object v = in.readObject();
            entries.put (k, v);
        }
        getMap().putAll(entries);
        getPMap().putAll(entries);
    }

    /**
     * Creates a copy of the current Context object.
     * <p>
     * This method clones the Context object, creating new synchronized map containers
     * that are independent of the original. However, the keys and values themselves
     * are <b>not cloned</b> - both Context instances will share references to the same
     * key/value objects. Structural changes (add/remove operations) to one Context's
     * maps will not affect the other, but modifications to mutable key/value objects
     * will be visible in both Contexts.
     * </p>
     * <p>
     * The cloned Context preserves the thread-safety characteristics through
     * {@code Collections.synchronizedMap} wrappers.
     * </p>
     *
     * @return a copy of the current Context object with independent map containers
     * @throws AssertionError if cloning is not supported, which should not happen
     */
    @Override
    public Context clone() {
        try {
            Context context = (Context) super.clone();
            if (map != null) {
                context.map = Collections.synchronizedMap (new LinkedHashMap<>());
                context.map.putAll(map);
            }
            if (pmap != null) {
                context.pmap = Collections.synchronizedMap (new LinkedHashMap<>());
                context.pmap.putAll(pmap);
            }
            return context;
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(); // Should not happen
        }
    }

    /**
     * Creates a clone of the current Context instance, including only the specified keys.
     * This method accepts a variable number of key arguments and supports both
     * Object[] and String keys. When the key is a String, it can contain multiple
     * keys separated by a '|' character. The method does not support nested arrays of keys.
     *
     * @param keys A variable-length array of keys to include in the cloned context.
     *             These keys can be of any Object type or String containing multiple
     *             keys separated by '|'.
     * @return A cloned Context instance containing only the specified keys and
     *         their associated values from the original context. If none of the
     *         specified keys are present in the original context, an empty Context
     *         instance is returned.
     */
    public Context clone(Object... keys) {
        Context clonedContext = new Context();
        Map<Object, Object> m = getMap();
        Map<Object, Object> pm = getPMap();
        Arrays.stream(keys)
          .flatMap(obj -> obj instanceof Object[] ? Arrays.stream((Object[]) obj) : Stream.of(obj))
          .flatMap(obj -> {
              if (obj == null) {
                  return Stream.of((Object) null);  // Handle null as a key
              } else if (obj instanceof String s) {
                  s = s.strip();
                  return Arrays.stream(s.split("\\|"))
                    .map(String::strip)
                    .map(str -> (Object) str);  // Split strings into keys
              } else {
                  Object fallback = obj.toString().strip();
                  return Stream.of(obj, fallback);
              }
          })
          .filter(m::containsKey)  // Check if the key exists in the map
          .forEachOrdered(key -> clonedContext.put(key, m.get(key), pm.containsKey(key)));
        return clonedContext;
    }

    /**
     * Merges the entries from the provided Context object into the current Context.
     * <p>
     * This method iterates over the entries in the given Context object 'c' and adds or updates
     * the entries in the current Context. If an entry already exists in the current Context,
     * its value will be updated. If an entry is marked as persisted in the given Context object,
     * it will also be marked as persisted in the current Context; otherwise it becomes transient
     * here too, and any persistent entry the current Context had for that key is removed.
     * Entries of the current Context whose keys are not in the given one are left untouched.
     * </p>
     *
     * @param c the Context object whose entries should be merged into the current Context
     */
    public void merge(Context c) {
        if (c != null) {
            c.getMap().forEach((key, value) -> put(key, value, c.hasPersistedKey(key)));
        }
    }
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Context context = (Context) o;
        return trace == context.trace &&
          Objects.equals(map, context.map) &&
          Objects.equals(pmap, context.pmap);
    }

    @Override
    public int hashCode() {
        return Objects.hash(map, pmap, trace);
    }

    /**
     * Returns the persistent map, creating it lazily.
     * @return persistent map
     */
    private synchronized Map<Object,Object> getPMap() {
        if (pmap == null)
            pmap = Collections.synchronizedMap (new LinkedHashMap<> ());
        return pmap;
    }
    /**
     * Returns the transient map, creating it lazily.
     * @return transient map
     */
    public synchronized Map<Object,Object> getMap() {
        if (map == null)
            map = Collections.synchronizedMap (new LinkedHashMap<>());
        return map;
    }

    /**
     * Returns a snapshot copy of the transient map.
     * @return a new map containing all current transient entries
     */
    @JsonIgnore
    public Map<Object,Object> getMapClone() {
        Map<Object,Object> cloned = Collections.synchronizedMap (new LinkedHashMap<>());
        synchronized(getMap()) {
            cloned.putAll(map);
        }
        return cloned;
    }

    /**
     * Dumps all map entries to the output stream.
     * @param p output stream
     * @param indent indentation prefix
     */
    protected void dumpMap (PrintStream p, String indent) {
        if (map != null) {
            getMapClone().entrySet().forEach(e -> dumpEntry(p, indent, e));
        }
    }

    /**
     * Dumps a single map entry to the output stream.
     * @param p output stream
     * @param indent indentation prefix
     * @param entry the map entry to dump
     */
    protected void dumpEntry (PrintStream p, String indent, Map.Entry<Object,Object> entry) {
        String key = getKeyName(entry.getKey());
        if (entry.getKey() instanceof Inhibit || key.startsWith(".") || key.startsWith("*"))
            return; // see jPOS-63

        p.printf("%s%s%s: ", indent, key, pmap != null && pmap.containsKey(key) ? "(P)" : "");
        Object value = entry.getValue();
        if (value instanceof Loggeable) {
            p.println();
            try {
                ((Loggeable) value).dump(p, indent + " ");
            } catch (Exception ex) {
                ex.printStackTrace(p);
            }
            p.print(indent);
        } else if (value instanceof Element) {
            p.println();
            XMLOutputter out = new XMLOutputter(Format.getPrettyFormat());
            out.getFormat().setLineSeparator(System.lineSeparator());
            try {
                out.output((Element) value, p);
            } catch (IOException ex) {
                ex.printStackTrace(p);
            }
            p.println();
        } else if (value instanceof byte[] b) {
            p.println();
            p.println(ISOUtil.hexdump(b));
            p.print(indent);
        }
        else if (value instanceof short[]) {
            p.print (Arrays.toString((short[]) value));
        } else if (value instanceof int[]) {
            p.print(Arrays.toString((int[]) value));
        } else if (value instanceof long[]) {
            p.print(Arrays.toString((long[]) value));
        } else if (value instanceof Object[]) {
            p.print (ISOUtil.normalize(Arrays.toString((Object[]) value), true));
        }
        else if (value instanceof LogEvent) {
            ((LogEvent) value).dump(p, indent);
            p.print(indent);
        } else if (value != null) {
            try {
                LogUtil.dump(p, indent, value.toString());
            } catch (Exception ex) {
                ex.printStackTrace(p);
            }
        }
        p.println();
    }

    /**
     * return a LogEvent used to store trace information
     * about this transaction.
     * If there's no LogEvent there, it creates one.
     * @return LogEvent
     */
    synchronized public LogEvent getLogEvent () {
        LogEvent evt = get (LOGEVT.toString());
        if (evt == null) {
            evt = new LogEvent ();
            evt.setNoArmor(true);
            put (LOGEVT.toString(), evt);
        }
        return evt;
    }
    /**
     * return (or creates) a Profiler object
     * @return Profiler object
     */
    synchronized public Profiler getProfiler () {
        Profiler prof = get (PROFILER.toString());
        if (prof == null) {
            prof = new Profiler();
            put (PROFILER.toString(), prof);
        }
        return prof;
    }

    /**
     * return (or creates) a Resultr object
     * @return Profiler object
     */
    synchronized public Result getResult () {
        Result result = get (RESULT.toString());
        if (result == null) {
            result = new Result();
            put (RESULT.toString(), result);
        }
        return result;
    }

    /**
     * Adds a trace message to the context log event.
     * @param msg trace information
     */
    public void log (Object msg) {
        if (msg != getMap()) // prevent recursive call to dump (and StackOverflow)
            getLogEvent().addMessage (msg);
    }
    /**
     * Adds a checkpoint to the context profiler.
     * @param detail descriptive label for this checkpoint
     */
    public void checkPoint (String detail) {
        getProfiler().checkPoint (detail);
    }

    /**
     * Returns whether tracing is enabled for this context.
     * @return true if tracing is active
     */
    public boolean isTrace() {
        return trace;
    }
    /**
     * Enables or disables tracing for this context.
     * @param trace true to enable tracing
     */
    public void setTrace(boolean trace) {
        if (trace)
            getProfiler();
        this.trace = trace;
    }

    @Override
    public Future<Integer> pause() {
        try {
            lock.lock();
            if (pausedFuture == null)
                pausedFuture = new CompletableFuture<>();
            else if (!pausedFuture.isDone())
                throw new IllegalStateException("already paused");
        } finally {
            lock.unlock();
        }
        return pausedFuture;
    }

    @Override
    public void resume(int result) {
        try {
            lock.lock();
            if (pausedFuture == null)
                pausedFuture = new CompletableFuture<>();
            pausedFuture.complete(result);
        } finally {
            lock.unlock();
        }
    }
    @Override
    public void reset () {
        try {
            lock.lock();
            pausedFuture = null;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long getTimeout() {
        return timeout;
    }

    @Override
    public void setTimeout(long timeout) {
        this.timeout = timeout;
    }

    private String getKeyName(Object keyObject) {
        return keyObject instanceof String ? (String) keyObject :
          Caller.shortClassName(keyObject.getClass().getName())+"."+ keyObject;
    }
}
