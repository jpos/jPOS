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

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.BaseUnits;
import org.HdrHistogram.AtomicHistogram;
import org.jdom2.Attribute;
import org.jdom2.Element;
import org.jdom2.Namespace;
import org.jpos.core.Configuration;
import org.jpos.core.XmlConfigurable;
import org.jpos.core.ConfigurationException;
import org.jpos.log.evt.Txn;
import org.jpos.metrics.MeterInfo;
import org.jpos.function.TriConsumer;
import org.jpos.function.TriFunction;
import org.jpos.jfr.TMEvent;
import org.jpos.metrics.MeterFactory;
import org.jpos.q2.QBeanSupport;
import org.jpos.q2.QFactory;
import org.jpos.space.*;
import org.jpos.util.*;

import java.io.PrintStream;
import java.io.Serializable;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import org.jpos.iso.ISOUtil;
import org.jpos.util.Metrics;

import static org.jpos.transaction.ContextConstants.LOGEVT;
import static org.jpos.transaction.ContextConstants.TIMESTAMP;


/**
 * Multi-participant transaction manager.
 *
 * <p>Reads contexts from a configured input space, walks each transaction
 * through its prepare/commit/abort lifecycle, and persists state to a
 * persistent space so in-flight transactions can be recovered after a
 * restart.</p>
 */
@SuppressWarnings("unchecked")
public class TransactionManager
    extends QBeanSupport
    implements Runnable, TransactionConstants, TransactionManagerMBean, Loggeable, MetricsProvider {

    /** Creates an unconfigured manager; configuration is supplied by Q2 at deploy time. */
    public TransactionManager() {}

    /** Space-key prefix used to persist a transaction's serialised context. */
    public static final String  CONTEXT    = "$CONTEXT.";
    /** Space-key prefix used to persist a transaction's lifecycle state. */
    public static final String  STATE      = "$STATE.";
    /** Space-key prefix used to persist a transaction's group execution stack. */
    public static final String  GROUPS     = "$GROUPS.";
    /** Persistent-space key suffix under which the next transaction id is kept when recovery is enabled. */
    public static final String  HEAD       = "$HEAD";
    /** Persistent-space key suffix under which the oldest unfinished transaction id is kept when recovery is enabled. */
    public static final String  TAIL       = "$TAIL";
    /**
     * Persistent-space key suffix of the marker stored once the recovery bounds have been
     * checked against the records in the space; while it is absent the stored bounds are
     * not trusted.
     */
    public static final String  BOUNDS     = "$BOUNDS";
    /** Value of the {@link #BOUNDS} marker. */
    private static final Integer BOUNDS_VERSION = 1;
    /** Space-key under which retried transactions are queued for re-execution. */
    public static final String  RETRY_QUEUE = "$RETRY_QUEUE";
    /** State marker indicating a transaction is in the prepare phase. */
    public static final Integer PREPARING  = 0;
    /** State marker indicating a transaction is in the commit phase. */
    public static final Integer COMMITTING = 1;
    /** State marker indicating a transaction has reached its terminal state. */
    public static final Integer DONE       = 2;
    private static final String ENUM_KEY_PREFIX = "enum:";
    /** Group name used when no explicit group is configured. */
    public static final String  DEFAULT_GROUP = "";
    /** Hard ceiling on participants traversed per transaction (loop prevention). */
    public static final long    MAX_PARTICIPANTS = 1000;  // loop prevention
    /** Default maximum time, in milliseconds, that a session waits for input. */
    public static final long    MAX_WAIT = 15000L;
    /** Configured group-name to participant-list mapping. */
    protected Map<String,List<TransactionParticipant>> groups;
    // by identity: two participants that are equal to each other are still two participants
    private Set<Destroyable> destroyables = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final List<String> CONTEXT_DECLARATIONS = List.of("requires", "provides", "optional");
    /** Attributes of a reference that replace those of its definition. */
    private static final Set<String> OVERRIDABLE_ATTRIBUTES = Set.of("logger", "realm", "timeout", "max-time");
    /** Children of a reference that replace those of its definition. */
    private static final Set<String> OVERRIDABLE = Set.of("property", "requires", "provides", "optional");
    /** Participant definitions by id; only used while the groups are being built. */
    private Map<String,Element> participantDefinitions = Map.of();
    private Metrics metrics;
    private Map<TransactionParticipant,ParticipantParams> params = new IdentityHashMap<>();
    private long globalMaxTime;

    private Space<String,Object> sp;
    private Space<String,Object> psp;
    private Space<String,Object> isp;  // real input space
    private Space<String,Object> iisp; // internal input space
    private String queue;
    private Lock tailLock = new ReentrantLock();
    private final List<TransactionStatusListener> statusListeners = new ArrayList<>();
    private boolean hasStatusListeners;
    private boolean doRecover;
    private boolean callSelectorOnAbort;
    private boolean abortOnMisconfiguredGroups;
    private int sessions;
    private int maxSessions;
    private int threshold;
    private int maxActiveTransactions;
    private final AtomicInteger activeSessions = new AtomicInteger();
    /** Guards the wait for a free session; see {@link #awaitCapacity()}. */
    private final Lock capacityLock = new ReentrantLock();
    private final Condition capacityAvailable = capacityLock.newCondition();
    /** How long the dispatcher waits for a free session before it reports the heavy load. */
    private static final long HEAVY_LOAD_NOTICE = 100L;
    /** How long one read of the queue lasts; bounds the time a stopped dispatcher takes to notice. */
    private static final long QUEUE_WAIT = 1000L;
    /** The thread taking transactions from the queue since the last start, null when stopped. */
    private volatile Thread dispatcher;
    /** The dispatcher of the previous start, until it is known to have finished. */
    private volatile Thread retiredDispatcher;
    private final AtomicInteger pausedSessions = new AtomicInteger();

    private final AtomicLong head = new AtomicLong();
    private final AtomicLong tail = new AtomicLong();
    /**
     * Transaction ids are reserved in the persistent space in blocks of this size, and the
     * tail is stored once it has advanced this far, so that the recovery bounds cost a write
     * every {@code ID_BLOCK} transactions instead of every transaction. After a restart ids
     * continue from the end of the last reserved block.
     */
    static final long ID_BLOCK = 1000;
    /** Ids handed out to transactions that have not finished; guarded by {@code tailLock}. */
    private final TreeSet<Long> unfinished = new TreeSet<>();
    /** First id not covered by the head stored in the persistent space. */
    private volatile long reservedHead;
    /** Tail as last stored in the persistent space. */
    private long storedTail;

    private long retryInterval = 5000L;
    private long retryTimeout  = 60000L;
    private long pauseTimeout  = 60000L;
    private boolean abortOnPauseTimeout = true;
    private Runnable retryTask = null;
    private TPS tps;
    private ExecutorService executor;
    private final List<Meter> meters = new ArrayList<>();

    private Gauge activeSessionsGauge;
    private Counter transactionCounter;
    private boolean freezeLog;
    /** Trace id of each transaction being processed, by transaction id. */
    private final Map<Long,String> traceIds = new ConcurrentHashMap<>();
    private UUID uuid = UUID.randomUUID();

    @Override
    protected String defaultRealm() {
        return Realm.TXN;
    }

    @Override
    public void initService () throws ConfigurationException {
        queue = cfg.get ("queue", null);
        if (queue == null)
            throw new ConfigurationException ("queue property not specified");
        sp  = SpaceFactory.getSpace (cfg.get ("space"));
        isp = iisp = SpaceFactory.getSpace (cfg.get ("input-space", cfg.get ("space")));
        psp  = SpaceFactory.getSpace (cfg.get ("persistent-space", this.toString()));
        doRecover = cfg.getBoolean ("recover", psp instanceof PersistentSpace);
        tail.set(cfg.getLong ("initial-tail", 1));
        head.set(tail.get());
        if (doRecover) {
            try {
                psp.exec(tx -> null);
            } catch (UnsupportedOperationException e) {
                throw new ConfigurationException("Recovery requires Space.exec on persistent-space '"
                  + cfg.get("persistent-space", this.toString()) + "' (" + psp.getClass().getName() + ")", e);
            }
            initBounds ();
        }
        groups = new HashMap<>();
        initParticipants (getPersist());
        initStatusListeners (getPersist());
        executor = QFactory.executorService(cfg.getBoolean("virtual-threads", true));
    }

    @Override
    public void startService () throws Exception {
        recover();
        if (tps != null)
            tps.stop();
        tps = new TPS (cfg.getBoolean ("auto-update-tps", true));
        startDispatcher();
        if (psp.rdp (RETRY_QUEUE) != null)
            checkRetryTask();

        if (iisp != isp) {
            Thread.ofPlatform().unstarted(
              new InputQueueMonitor()
            ).start();
        }
        NameRegistrar.register(getName(), this);
    }

    @Override
    public void stopService () {
        NameRegistrar.unregister(getName());
        retireDispatcher();
        if (iisp != isp)
            for (Object o=iisp.inp(queue); o != null; o=iisp.inp(queue))
                isp.out(queue, o); // push back to replicated space

        meters.forEach(getServer().getMeterRegistry()::remove);
        tps.stop();
        for (Destroyable destroyable : destroyables) {
            try {
                destroyable.destroy();
            } catch (Throwable t) {
                getLog().warn (t);
            }
        }
    }
    /**
     * Enqueues a context at the tail of the input queue (FIFO ordering).
     *
     * @param context serialisable transaction context
     */
    public void queue (Serializable context) {
        iisp.out(queue, context);
    }
    /**
     * Pushes a context onto the head of the input queue (LIFO ordering).
     *
     * @param context serialisable transaction context
     */
    public void push (Serializable context) {
        iisp.push(queue, context);
    }
    /**
     * Returns the configured input queue name.
     *
     * @return the name of the input queue this manager consumes from
     */
    @SuppressWarnings("unused")
    public String getQueueName() {
        return queue;
    }
    /**
     * Returns the volatile space used for in-flight transaction state.
     *
     * @return the working {@link Space}
     */
    public Space getSpace() {
        return sp;
    }
    /**
     * Returns the externally visible input space used for queueing contexts.
     *
     * @return the input {@link Space}
     */
    public Space getInputSpace() {
        return isp;
    }
    /**
     * Returns the persistent space used to recover in-flight transactions
     * across restarts.
     *
     * @return the persistent {@link Space}
     */
    public Space getPersistentSpace() {
        return psp;
    }

    /**
     * Starts the thread that takes transactions from the queue.
     *
     * There is one such thread at a time: the admission of transactions relies on it. The
     * one of a previous start may still be coming back from the queue, so it is waited for
     * before its replacement can take anything.
     */
    private void startDispatcher() throws InterruptedException {
        Thread previous = retiredDispatcher;
        if (previous != null) {
            previous.join (MAX_WAIT);
            if (previous.isAlive())
                throw new IllegalStateException ("previous dispatcher of " + getName() + " has not finished");
            retiredDispatcher = null;
        }
        Thread t = Thread.ofPlatform().unstarted (this);
        dispatcher = t;
        t.start();
    }

    /**
     * Tells the dispatcher that it is no longer the one of this manager, and wakes it if
     * it is waiting for a session. If it is reading the queue it finds out when the read
     * returns, within {@link #QUEUE_WAIT}.
     */
    private void retireDispatcher() {
        capacityLock.lock();
        try {
            if (dispatcher != null)
                retiredDispatcher = dispatcher;
            dispatcher = null;
            capacityAvailable.signalAll();
        } finally {
            capacityLock.unlock();
        }
    }

    /** True while the manager is running and {@code t} is the dispatcher of its current start. */
    private boolean dispatching (Thread t) {
        return dispatcher == t && running();
    }

    @Override
    public void run () {
        Thread me = Thread.currentThread();
        while (dispatching (me)) {
            // Nothing is taken from the queue while every session is busy, so that queued
            // transactions keep their order. This thread is the only one that starts
            // sessions: once it has seen a free one, it stays free until it is used below.
            if (heavyLoaded() && !awaitCapacity (me))
                continue;
            Object obj = iisp.in (queue, QUEUE_WAIT);
            if (obj instanceof Serializable context) {
                if (!dispatching (me)) {
                    // stopped while reading: the transaction goes back to the head of the
                    // queue, for the next start
                    isp.push (queue, context);
                    break;
                }
                if (context instanceof Context ctx)
                    ctx.log ("active=%d, maxSessions=%d".formatted(getActiveSessions(), maxSessions));
                int session = activeSessions.incrementAndGet();
                transactionCounter.increment();
                executor.execute(() -> {
                    try {
                        runTransaction(context, session);
                    } finally {
                        releaseSession();
                    }
                });
            }
        }
    }

    /**
     * Waits until a session is free.
     *
     * Whether to wait is decided under {@link #capacityLock}: {@link #releaseSession()} and
     * {@link #retireDispatcher()} take it before they signal, so neither a session released
     * nor a stop requested just before the wait is missed.
     *
     * @param me the calling dispatcher
     * @return true if a session is free; false if this dispatcher has been retired or the
     *         wait was interrupted, in which case the caller checks again
     */
    private boolean awaitCapacity (Thread me) {
        long wait = HEAVY_LOAD_NOTICE;
        while (true) {
            boolean timedOut;
            capacityLock.lock();
            try {
                if (!dispatching (me))
                    return false;
                if (!heavyLoaded())
                    return true;
                timedOut = !capacityAvailable.await (wait, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return false;
            } finally {
                capacityLock.unlock();
            }
            if (timedOut && wait == HEAVY_LOAD_NOTICE && heavyLoaded()) {
                // said once per wait, and outside the lock: logging must not hold up
                // the sessions that are finishing
                getLog().info ("HeavyLoaded - active sessions: " + getActiveSessions());
                wait = MAX_WAIT;
            }
        }
    }

    /**
     * Gives back the session of a transaction that has ended, however it ended, and wakes
     * the dispatcher if that session is the one that brings the manager below its limit.
     */
    private void releaseSession() {
        if (activeSessions.decrementAndGet() == maxSessions - 1)
            signalCapacity();
    }

    /** Wakes the dispatcher if it is waiting for a session; it checks again and may wait on. */
    void signalCapacity() {
        capacityLock.lock();
        try {
            capacityAvailable.signalAll();
        } finally {
            capacityLock.unlock();
        }
    }

    private void runTransaction (Serializable context, int session) {
        long id = 0;
        List<TransactionParticipant> members;
        Iterator<TransactionParticipant> iter;
        boolean abort;
        LogEvent evt;
        Profiler prof;
        Thread thread = Thread.currentThread();

        prof = null;
        evt = null;
        thread.setName (getName() + "-" + session + ":idle");
        int action = -1;
        id = nextId ();
        TMEvent tme = new TMEvent(getName(), id);
        Txn txn = new Txn(getName(), id);

        tme.begin();
        try {
            if (hasStatusListeners)
                notifyStatusListeners (session, TransactionStatusEvent.State.READY, id, "", null);

            Chronometer chronometer = new Chronometer(getStart(context));

            abort = false;
            members = new ArrayList<> ();
            iter = getParticipants (DEFAULT_GROUP).iterator();
            String traceId = getTraceId(id, context);
            traceIds.put(id, traceId);
            evt = new LogEvent()
              .withSource(log)
              .withTraceId(traceId);
            evt.addMessage(txn);
            evt.addMessage(context);
            prof = new Profiler();
            snapshot (id, context, PREPARING);
            action = prepare (session, id, context, members, iter, abort, evt, prof, chronometer);
            switch (action) {
                case PREPARED:
                    if (members.size() > 0) {
                        if (doRecover)
                            setState(id, COMMITTING);
                        commit(session, id, context, members, false, evt, prof);
                    }
                    break;
                case ABORTED:
                    if (members.size() > 0) {
                        abort(session, id, context, members, false, evt, prof);
                    }
                    break;
                case RETRY:
                    psp.out (RETRY_QUEUE, context);
                    checkRetryTask();
                    break;
                case NO_JOIN:
                    break;
            }
            // A finished transaction leaves no record behind: after a crash it is simply
            // not there to replay. That it is done only matters to let the tail advance,
            // which is kept in memory.
            if (doRecover)
                purge (id, true);
            finished (id);
            tps.tick();
        } catch (Throwable t) {
            if (evt == null)
                getLog().fatal (t); // should never happen
            else
                evt.addMessage (t);
        } finally {
            try {
                if (hasStatusListeners) {
                    notifyStatusListeners (
                      session,
                      TransactionStatusEvent.State.DONE,
                      id, "", context);
                }
                if (evt != null && (action == PREPARED || action == ABORTED || (action == -1 && prof != null))) {
                    switch (action) {
                        case PREPARED :
                            evt.setTag("commit");
                            break;
                        case ABORTED :
                            evt.setTag ("abort");
                            break;
                        case -1:
                            evt.setTag ("undefined");
                            break;
                    }
                    if (getInTransit() > Math.max(maxActiveTransactions, activeSessions.get()) * 100L) {
                        evt.addMessage("WARNING: IN-TRANSIT TOO HIGH");
                    }
                    evt.addMessage (
                      String.format (" %s, elapsed=%dms",
                        tmInfo(),
                        prof.getElapsedInMillis()
                      )
                    );
                    evt.addMessage (prof);
                    try {
                        Logger.log(freeze(context, evt, prof));
                    } catch (Throwable t) {
                        getLog().error(t);
                    }
                }
                tme.commit();
            } finally {
                // whatever a status listener or the logger does, nothing is kept
                // for a transaction that has ended
                traceIds.remove(id);
            }
        }
    }

    @Override
    public long getTail () {
        return tail.get();
    }

    @Override
    public long getHead () {
        return head.get();
    }

    /**
     * Returns the count of transactions that have been picked up but not yet completed.
     *
     * @return number of in-flight transactions
     */
    public long getInTransit () {
        return head.get() - tail.get();
    }

    @Override
    public void setConfiguration (Configuration cfg) throws ConfigurationException {
        super.setConfiguration (cfg);
        retryInterval = cfg.getLong ("retry-interval", retryInterval);
        retryTimeout  = cfg.getLong ("retry-timeout", retryTimeout);
        pauseTimeout  = cfg.getLong ("pause-timeout", pauseTimeout);
        abortOnPauseTimeout = cfg.getBoolean("abort-on-pause-timeout", true);
        maxActiveTransactions = cfg.getInt  ("max-active-sessions", 0);
        sessions = cfg.getInt ("sessions", 1);
        threshold = cfg.getInt ("threshold", sessions / 2);
        maxSessions = cfg.getInt ("max-sessions", sessions);
        globalMaxTime = cfg.getLong("max-time", 0L);
        if (maxSessions < sessions)
            throw new ConfigurationException("max-sessions < sessions");
        if (maxActiveTransactions > 0) {
            if (maxActiveTransactions < sessions)
                throw new ConfigurationException("max-active-sessions < sessions");
            if (maxActiveTransactions < maxSessions)
                throw new ConfigurationException("max-active-sessions < max-sessions");
        }
        callSelectorOnAbort = cfg.getBoolean("call-selector-on-abort", true);
        metrics = new Metrics(new AtomicHistogram(cfg.getLong("metrics-highest-trackable-value", 60000), 2));
        abortOnMisconfiguredGroups = cfg.getBoolean("abort-on-misconfigured-groups");

        try {
            activeSessionsGauge = MeterFactory.gauge
              (getServer().getMeterRegistry(), MeterInfo.TM_ACTIVE, Tags.of("name", getName()), BaseUnits.SESSIONS, activeSessions::get
            );
            transactionCounter = MeterFactory.counter
              (getServer().getMeterRegistry(), MeterInfo.TM_COUNTER, Tags.of("name", getName())
            );
            meters.add(activeSessionsGauge);
            meters.add(transactionCounter);
        } catch (Exception e) {
            throw new ConfigurationException (e);
        }
        freezeLog = cfg.getBoolean("freeze-log", true);
    }
    /**
     * Registers a listener that observes transaction lifecycle transitions.
     *
     * @param l listener to add
     */
    public void addListener (TransactionStatusListener l) {
        synchronized (statusListeners) {
            statusListeners.add (l);
            hasStatusListeners = true;
        }
    }
    /**
     * Removes a previously registered status listener.
     *
     * @param l listener to remove
     */
    public void removeListener (TransactionStatusListener l) {
        synchronized (statusListeners) {
            statusListeners.remove(l);
            hasStatusListeners = !statusListeners.isEmpty();
        }
    }
    /**
     * Returns the TPS counter that tracks transactions per second for this manager.
     *
     * @return the {@link TPS} counter
     */
    public TPS getTPS() {
        return tps;
    }

    @Override
    public String getTPSAsString() {
        return tps.toString();
    }

    @Override
    public float getTPSAvg() {
        return tps.getAvg();
    }

    @Override
    public int getTPSPeak() {
        return tps.getPeak();
    }

    @Override
    public Date getTPSPeakWhen() {
        return new Date(tps.getPeakWhen());
    }

    @Override
    public long getTPSElapsed() {
        return tps.getElapsed();
    }

    @Override
    public void resetTPS() {
        tps.reset();
    }

    @Override
    public Metrics getMetrics() {
        return metrics;
    }

    @Override
    public void dump (PrintStream ps, String indent) {
        ps.printf ("%s%s%n", indent, tmInfo());
        if (metrics != null) {
            metrics.dump(ps, indent);
        }
    }

    /**
     * Walks {@code members} in order, invoking each participant's commit phase
     * and recording trace and timer information.
     *
     * @param session  session index that owns this transaction
     * @param id       transaction identifier
     * @param context  serialised transaction context
     * @param members  participants whose commit hooks will run
     * @param recover  when {@code true}, the manager is replaying a transaction
     *                 after restart and should call {@link ContextRecovery}
     * @param evt      optional log event to receive trace messages, or {@code null}
     * @param prof     optional profiler to receive checkpoints, or {@code null}
     */
    protected void commit
        (int session, long id, Serializable context, List<TransactionParticipant> members, boolean recover, LogEvent evt, Profiler prof)
    {
        for (TransactionParticipant p :members) {
            var jfr = new TMEvent.Commit("%s:%s".formatted(getName(), p.getClass().getName()), id);
            jfr.begin();
            ParticipantParams pp = getParams(p);
            if (recover && p instanceof ContextRecovery cr) {
                context = recover (cr, id, context, pp, true);
                if (evt != null)
                    evt.addMessage (Trace.of("commit-recover", getName(p)));
            }
            if (hasStatusListeners)
                notifyStatusListeners (
                    session, TransactionStatusEvent.State.COMMITING, id, getName(p), context
                );
            commitOrAbort (p, id, context, pp, this::commit);
            if (evt != null) {
                evt.addMessage (Trace.of("commit", getName(p)));
                if (prof != null)
                    prof.checkPoint (" commit: " + getName(p));
            }
            jfr.commit();
        }
    }
    /**
     * Walks {@code members} in order, invoking each participant's abort phase
     * and recording trace and timer information.
     *
     * @param session  session index that owns this transaction
     * @param id       transaction identifier
     * @param context  serialised transaction context
     * @param members  participants whose abort hooks will run
     * @param recover  when {@code true}, the manager is replaying a transaction
     *                 after restart and should call {@link ContextRecovery}
     * @param evt      optional log event to receive trace messages, or {@code null}
     * @param prof     optional profiler to receive checkpoints, or {@code null}
     */
    protected void abort
        (int session, long id, Serializable context, List<TransactionParticipant> members, boolean recover, LogEvent evt, Profiler prof)
    {
        for (TransactionParticipant p :members) {
            ParticipantParams pp = getParams(p);
            if (recover && p instanceof ContextRecovery cr) {
                context = recover (cr, id, context, pp, false);
                if (evt != null)
                    evt.addMessage (Trace.of("abort-recover", getName(p)));
            }
            if (hasStatusListeners)
                notifyStatusListeners (
                    session, TransactionStatusEvent.State.ABORTING, id, getName(p), context
                );

            commitOrAbort (p, id, context, pp, this::abort);
            if (evt != null) {
                evt.addMessage (Trace.of("abort", getName(p)));
                if (prof != null)
                    prof.checkPoint ("  abort: " + getName(p));
            }
        }
    }
    /**
     * Invokes {@link AbortParticipant#prepareForAbort(long, Serializable)} on
     * {@code p} when applicable, swallowing exceptions and recording timer
     * metrics.
     *
     * @param p       participant
     * @param id      transaction identifier
     * @param context serialised transaction context
     * @return result code from the participant; {@code ABORTED} when it threw,
     *         so that it still joins and receives {@code abort}; or
     *         {@code ABORTED | NO_JOIN} when {@code p} is not an {@link AbortParticipant}
     */
    protected int prepareForAbort
        (TransactionParticipant p, long id, Serializable context)
    {
        Chronometer c = new Chronometer();
        try {
            if (p instanceof AbortParticipant) {
                setThreadName(id, "prepareForAbort", p);
                return ((AbortParticipant)p).prepareForAbort (id, context);
            }
        } catch (Throwable t) {
            logParticipantWarning("PREPARE-FOR-ABORT: " + id, id, context, p, t);
            // The hook started and may hold resources: keep the participant in the
            // transaction so that it receives abort.
            return ABORTED;
        } finally {
            getParams(p).timers.prepareForAbortTimer.record (c.elapsed(), TimeUnit.MILLISECONDS);
            if (metrics != null)
                metrics.record(getName(p) + "-prepare-for-abort", c.elapsed());
        }
        return ABORTED | NO_JOIN;
    }
    /**
     * Invokes the prepare phase on {@code p}, swallowing exceptions (logged as
     * warnings) and recording timer metrics.
     *
     * @param p       participant
     * @param id      transaction identifier
     * @param context serialised transaction context
     * @return result code from the participant, or {@code ABORTED} when {@code p} threw
     */
    protected int prepare
        (TransactionParticipant p, long id, Serializable context)
    {
        Chronometer c = new Chronometer();
        try {
            setThreadName(id, "prepare", p);
            return p.prepare (id, context);
        } catch (Throwable t) {
            logParticipantWarning("PREPARE: " + id, id, context, p, t);
        } finally {
            getParams(p).timers.prepareTimer.record (c.elapsed(), TimeUnit.MILLISECONDS);
            if (metrics != null) {
                metrics.record(getName(p) + "-prepare", c.elapsed());
            }
        }
        return ABORTED;
    }
    /**
     * Invokes the commit phase on {@code p}, swallowing exceptions (logged as
     * warnings) and recording timer metrics.
     *
     * @param p       participant
     * @param id      transaction identifier
     * @param context serialised transaction context
     */
    protected void commit
        (TransactionParticipant p, long id, Serializable context)
    {
        Chronometer c = new Chronometer();
        try {
            setThreadName(id, "commit", p);
            p.commit(id, context);
        } catch (Throwable t) {
            logParticipantWarning("COMMIT: " + id, id, context, p, t);
        } finally {
            getParams(p).timers.commitTimer.record (c.elapsed(), TimeUnit.MILLISECONDS);
            if (metrics != null)
                metrics.record(getName(p) + "-commit", c.elapsed());
        }
    }
    /**
     * Invokes the abort phase on {@code p}, swallowing exceptions (logged as
     * warnings) and recording timer metrics.
     *
     * @param p       participant
     * @param id      transaction identifier
     * @param context serialised transaction context
     */
    protected void abort
        (TransactionParticipant p, long id, Serializable context)
    {
        Chronometer c = new Chronometer();
        try {
            setThreadName(id, "abort", p);
            p.abort(id, context);
        } catch (Throwable t) {
            logParticipantWarning("ABORT: " + id, id, context, p, t);
        } finally {
            getParams(p).timers.abortTimer.record (c.elapsed(), TimeUnit.MILLISECONDS);
            if (metrics != null)
                metrics.record(getName(p) + "-abort", c.elapsed());
        }
    }
    /**
     * Drives the prepare phase across {@code iter}, accumulating results into
     * {@code members} and aborting on retry signals or participant exceptions.
     *
     * @param session     session index that owns this transaction
     * @param id          transaction identifier
     * @param context     serialised transaction context
     * @param members     accumulator of participants whose prepare ran
     * @param iter        participant iterator (may include selectors / groups)
     * @param abort       when {@code true}, drive the prepare-for-abort path
     * @param evt         optional log event to receive trace messages, or {@code null}
     * @param prof        optional profiler to receive checkpoints, or {@code null}
     * @param chronometer chronometer used to enforce {@code max-time}
     * @return the bitwise OR of every participant result, suitable for the
     *         lifecycle dispatcher
     */
    protected int prepare
        (int session, long id, Serializable context, List<TransactionParticipant> members, Iterator<TransactionParticipant> iter, boolean abort, LogEvent evt, Profiler prof, Chronometer chronometer)
    {
        boolean retry = false;
        for (int i=0; iter.hasNext (); i++) {
            int action;
            if (i > MAX_PARTICIPANTS) {
                getLog().warn (
                    "loop detected - transaction " +id + " aborted."
                );
                return ABORTED;
            }
            TransactionParticipant p = iter.next();

            ParticipantParams pp = getParams(p);
            if (!abort && pp.maxTime > 0 && chronometer.elapsed() > pp.maxTime) {
                abort = true;
                if (evt != null)
                    evt.addMessage("    forcedAbort: " + getName(p) + " elapsed=" + chronometer.elapsed());
            }

            TMEvent jfr;
            if (abort) {
                jfr = new TMEvent.PrepareForAbort("%s:%s".formatted(getName(), p.getClass().getName()), id);
                jfr.begin();
                if (hasStatusListeners)
                    notifyStatusListeners (
                        session, TransactionStatusEvent.State.PREPARING_FOR_ABORT, id, getName(p), context
                    );

                action = prepareOrAbort (p, id, context, pp, this::prepareForAbort);

                if (evt != null && p instanceof AbortParticipant) {
                    evt.addMessage(Trace.of("prepareForAbort", getName(p)));
                    if (prof != null)
                        prof.checkPoint ("prepareForAbort: " + getName(p));
                }
            } else {
                if (hasStatusListeners)
                    notifyStatusListeners (
                        session, TransactionStatusEvent.State.PREPARING, id, getName(p), context
                    );

                jfr = new TMEvent.Prepare("%s:%s".formatted(getName(), p.getClass().getName()), id);
                jfr.begin();

                chronometer.lap();
                action = prepareOrAbort (p, id, context, pp, this::prepare);
                boolean timeout = pp.timeout > 0 && chronometer.partial() > pp.timeout;
                boolean maxTime = pp.maxTime > 0 && chronometer.elapsed() > pp.maxTime;
                if (timeout || maxTime)
                    action &= (PREPARED ^ 0xFFFF);

                abort  = (action & PREPARED) == ABORTED;
                retry  = (action & RETRY) == RETRY;

                if (evt != null) {
                    evt.addMessage (Trace.of("prepare", getName(p),
                            (abort ? " ABORTED" : " PREPARED")
                            + (timeout ? " TIMEOUT" : "")
                            + (maxTime ? " MAX_TIMEOUT" : "")
                            + (retry ? " RETRY" : "")
                            + ((action & READONLY) == READONLY ? " READONLY" : "")
                            + ((action & NO_JOIN) == NO_JOIN ? " NO_JOIN" : ""))
                    );
                    if (prof != null)
                        prof.checkPoint ("prepare: " + getName(p));
                }
            }

            if ((action & READONLY) == 0) {
                Chronometer c = new Chronometer();
                snapshot (id, context);
                getParams(p).timers.snapshotTimer.record (c.elapsed(), TimeUnit.MILLISECONDS);
                if (metrics != null)
                    metrics.record(getName(p) + "-snapshot", c.elapsed());
            }
            if ((action & NO_JOIN) == 0) {
                members.add (p);
            }
            // The selection made here depends on the state of the transaction once this
            // participant's outcome is known, not on the value it returned: when bound to
            // abort, an AbortGroupSelector is asked for cleanup groups, a plain GroupSelector
            // gets the usual call, and neither is called if call-selector-on-abort is false.
            if (p instanceof GroupSelector && (!abort || callSelectorOnAbort)) {
                String groupName = null;
                Chronometer c = new Chronometer();
                try {
                    groupName = abort && p instanceof AbortGroupSelector ags ?
                        ags.selectForAbort (id, context) :
                        ((GroupSelector)p).select (id, context);
                } catch (Exception e) {
                    if (evt != null) 
                        evt.addMessage ("       selector: " + getName(p) + " " + e.getMessage());
                    else 
                        getLog().error ("       selector: " + getName(p) + " " + e.getMessage());
                    if (!abort) {
                        // A failed selection aborts the transaction, even if the participant
                        // asked for a retry; the selector is not asked again.
                        abort = true;
                        retry = false;
                    }
                } finally {
                    if (metrics != null)
                        metrics.record(getName(p) + "-selector", c.lap());
                }
                if (evt != null) {
                    evt.addMessage (Trace.of("selector", groupName, ""));
                }
                if (groupName != null) {
                    StringTokenizer st = new StringTokenizer (groupName, " ,");
                    List<TransactionParticipant> participants = new ArrayList();
                    while (st.hasMoreTokens ()) {
                        String grp = st.nextToken();
                        if (doRecover)
                            addGroup (id, grp);
                        if (evt != null && groups.get(grp) == null) {
                            evt.addMessage ("                 WARNING: group '" + grp + "' not configured");
                            if (abortOnMisconfiguredGroups)
                                abort = true;
                        }
                        participants.addAll (getParticipants (grp));
                    }
                    while (iter.hasNext())
                        participants.add (iter.next());

                    iter = participants.iterator();
                }
            }
            jfr.commit();
        }
        return abort ? retry ? RETRY : ABORTED : PREPARED;
    }
    /**
     * Returns the configured participants for a named group.
     *
     * @param groupName group name (use {@link #DEFAULT_GROUP} for the default chain)
     * @return participants in declaration order; an empty list when {@code groupName}
     *         is unknown
     */
    protected List<TransactionParticipant> getParticipants (String groupName) {
        List<TransactionParticipant> participants = groups.get (groupName);
        if (participants == null) {
            participants = new ArrayList();
        }
        return participants;
    }
    /**
     * Returns the participant chain for a specific transaction, combining the
     * default group with any groups pushed onto the persistent execution stack.
     *
     * @param id transaction identifier
     * @return participants to invoke in order
     */
    protected List<TransactionParticipant> getParticipants (long id) {
    	// Use a local copy of participant to avoid adding the 
        // GROUP participant to the DEFAULT_GROUP
    	List<TransactionParticipant> participantsChain = new ArrayList<>();
        List<TransactionParticipant> participants = getParticipants (DEFAULT_GROUP);
        // Add DEFAULT_GROUP participants 
        participantsChain.addAll(participants);
        String key = getKey(GROUPS, id);
        String grp;
        // now add participants of Group 
        while ( (grp = (String) psp.inp (key)) != null) {
            participantsChain.addAll (getParticipants (grp));
        }
        return participantsChain;
    }

    /**
     * Instantiates and registers any {@code <status-listener>} children of the
     * QBean descriptor.
     *
     * @param config descriptor element
     * @throws ConfigurationException if a listener cannot be instantiated or configured
     */
    protected void initStatusListeners (Element config)  throws ConfigurationException{
        final Iterator iter = config.getChildren ("status-listener").iterator();
        while (iter.hasNext()) {
            final Element e = (Element) iter.next();
            final QFactory factory = getFactory();
            final TransactionStatusListener listener = (TransactionStatusListener) factory.newInstance (QFactory.getAttributeValue (e, "class"));
            factory.setConfiguration (listener, config);
            addListener(listener);
        }
    }

    /**
     * Builds the default participant group plus any named {@code <group>}
     * children from the QBean descriptor, after indexing the participants
     * defined under {@code <participant-definitions>}.
     *
     * @param config descriptor element
     * @throws ConfigurationException if a group is missing a name, duplicates an
     *                                existing group, a participant definition or
     *                                reference is not valid, or a participant
     *                                fails to instantiate
     */
    protected void initParticipants (Element config)
        throws ConfigurationException
    {
        participantDefinitions = initParticipantDefinitions (config);
        try {
            groups.put (DEFAULT_GROUP,  initGroup (config));
            for (Element e : config.getChildren("group")) {
                String name = QFactory.getAttributeValue (e, "name");
                if (name == null)
                    throw new ConfigurationException ("missing group name");
                if (groups.containsKey(name)) {
                    throw new ConfigurationException (
                        "Group '" + name + "' already defined"
                    );
                }
                groups.put (name, initGroup (e));
            }
        } finally {
            participantDefinitions = Map.of();
        }
    }

    /**
     * Indexes the participants defined under {@code <participant-definitions>}.
     * A definition is only configuration: nothing is instantiated here. A disabled definition
     * is checked and indexed like any other, so that the references to it remain valid.
     *
     * @param config descriptor element
     * @return the definitions by id
     * @throws ConfigurationException if a definition has no id or no class, repeats an id,
     *                                or carries something that belongs in a route
     */
    private Map<String,Element> initParticipantDefinitions (Element config)
        throws ConfigurationException
    {
        Map<String,Element> definitions = new HashMap<>();
        for (Element block : config.getChildren ("participant-definitions")) {
            for (Element def : block.getChildren ()) {
                if (!"participant".equals (def.getName ()))
                    throw invalidParticipant ("unexpected <" + def.getName () + "> in participant-definitions");
                String id = QFactory.getAttributeValue (def, "id");
                if (id == null || id.isBlank ())
                    throw invalidParticipant ("participant definition without an id");
                if (def.getAttribute ("ref") != null)
                    throw invalidParticipant ("participant definition '" + id + "' cannot have a ref");
                String clazz = QFactory.getAttributeValue (def, "class");
                if (clazz == null || clazz.isBlank ())
                    throw invalidParticipant ("participant definition '" + id + "' has no class");
                if (definitions.putIfAbsent (id, def) != null)
                    throw invalidParticipant ("participant definition '" + id + "' already defined");
            }
        }
        return definitions;
    }

    /**
     * Instantiates the participants declared inside a {@code <group>} element,
     * skipping any that are explicitly disabled. A participant declared with
     * {@code ref} is created from the definition it names, as if that definition
     * had been written in its place; it is skipped if either the reference or
     * the definition is disabled.
     *
     * @param e group element
     * @return participants in declaration order
     * @throws ConfigurationException if a reference is not valid or a participant fails to instantiate
     */
    protected List<TransactionParticipant> initGroup (Element e)
        throws ConfigurationException
    {
        List<TransactionParticipant> group = new ArrayList<>();
        // A copy of the list: a participant that detaches the element it is configured with
        // must not make the one after it disappear from the route.
        for (Element el : new ArrayList<> (e.getChildren ("participant"))) {
            if (QFactory.isEnabled(el)) {
                Element def = resolveParticipant(e, el);
                if (def == el)
                    group.add(createParticipant(el));
                else if (QFactory.isEnabled(def))
                    group.add(createReferencedParticipant(e, el, def));
                else
                    getLog().warn ("participant ignored (definition enabled='" + QFactory.getEnabledAttribute(def) + "'): ref=" + el.getAttributeValue("ref"));
            } else {
                String ref = el.getAttributeValue("ref");
                getLog().warn ("participant ignored (enabled='" + QFactory.getEnabledAttribute(el) + "'): "
                  + (ref != null ? "ref=" + ref : el.getAttributeValue("class") + "/" + el.getAttributeValue("realm")));
            }
        }
        return group;
    }

    /**
     * Returns the element that configures an enabled participant of a route: the element
     * itself when it names a class, or the definition it refers to.
     */
    private Element resolveParticipant (Element group, Element el) throws ConfigurationException {
        String where = " in " + ("group".equals (group.getName ()) ?
            "group '" + QFactory.getAttributeValue (group, "name") + "'" : "the default group");
        boolean hasClass = el.getAttribute ("class") != null;
        if (el.getAttribute ("ref") == null) {
            if (!hasClass)
                throw invalidParticipant ("participant without class or ref" + where);
            return el;
        }
        String ref = QFactory.getAttributeValue (el, "ref");
        if (hasClass)
            throw invalidParticipant ("participant with both class and ref '" + ref + "'" + where);
        if (ref == null || ref.isBlank ())
            throw invalidParticipant ("participant with a blank ref" + where);
        for (Attribute a : el.getAttributes ()) {
            // xml:base and the like, as added by XInclude, say nothing about the participant
            if (Namespace.XML_NAMESPACE.equals (a.getNamespace ()))
                continue;
            String name = a.getName ();
            if (!a.getNamespaceURI ().isEmpty () || (!"ref".equals (name) && !"enabled".equals (name)
              && !OVERRIDABLE_ATTRIBUTES.contains (name)))
                throw invalidParticipant ("participant ref '" + ref + "'" + where
                  + " cannot override '" + a.getQualifiedName () + "'; configure it in the definition");
        }
        Element def = participantDefinitions.get (ref);
        if (def == null)
            throw invalidParticipant ("participant ref '" + ref + "'" + where + " is not defined");
        return def;
    }

    /**
     * Creates a participant from its definition, adjusted by what the reference says for this
     * place in the route:
     * <ul>
     *   <li>{@code logger}, {@code realm}, {@code timeout} and {@code max-time} of the reference
     *       replace the definition's;</li>
     *   <li>a {@code property} of the reference replaces the properties of that name in the
     *       definition, and {@code requires}, {@code provides} and {@code optional} replace the
     *       definition's; the participant is created from the result, so it has a configuration
     *       of its own;</li>
     *   <li>any other XML content is given to the participant in a second
     *       {@link XmlConfigurable#setConfiguration(Element)} call, after the one made with its
     *       definition.</li>
     * </ul>
     */
    private TransactionParticipant createReferencedParticipant (Element group, Element ref, Element def)
        throws ConfigurationException
    {
        // Anything the transaction manager does not read itself, in any namespace, is the participant's.
        boolean ownContent = false;
        for (Element child : ref.getChildren ()) {
            if (!child.getNamespaceURI ().isEmpty () || !OVERRIDABLE.contains (child.getName ()))
                ownContent = true;
        }
        // Always a copy: a participant is free to change the element it is configured with,
        // and that must not reach the definition or another reference.
        Element effective = def.clone ();
        for (String name : OVERRIDABLE_ATTRIBUTES) {
            if (ref.getAttribute (name) != null)
                effective.setAttribute (name, ref.getAttributeValue (name));
        }
        for (String declaration : CONTEXT_DECLARATIONS) {
            Element replacement = ref.getChild (declaration);
            if (replacement != null) {
                effective.removeChildren (declaration);
                effective.addContent (replacement.clone ());
            }
        }
        Set<String> replaced = new HashSet<> ();
        for (Element property : ref.getChildren ("property"))
            replaced.add (property.getAttributeValue ("name"));
        effective.getChildren ("property").removeIf (
            property -> property.getAttribute ("name") != null && replaced.contains (property.getAttributeValue ("name")));
        for (Element property : ref.getChildren ("property"))
            effective.addContent (property.clone ());
        TransactionParticipant participant = createParticipant (effective);
        if (ownContent) {
            if (!(participant instanceof XmlConfigurable xml))
                throw invalidParticipant ("participant ref '" + QFactory.getAttributeValue (ref, "ref") + "' in "
                  + ("group".equals (group.getName ()) ?
                      "group '" + QFactory.getAttributeValue (group, "name") + "'" : "the default group")
                  + " has XML content, but " + participant.getClass ().getName () + " is not XmlConfigurable");
            xml.setConfiguration (ref.clone ());    // a copy, as with the definition
        }
        return participant;
    }

    private ConfigurationException invalidParticipant (String detail) {
        return new ConfigurationException (getName () + ": " + detail);
    }
    /**
     * Instantiates a participant from a {@code <participant>} element,
     * configures it, registers per-participant timers, and tracks any
     * {@link Destroyable} for cleanup at shutdown.
     *
     * @param e participant element
     * @return the configured participant
     * @throws ConfigurationException if instantiation, configuration, or
     *                                timer registration fails
     */
    public TransactionParticipant createParticipant (Element e)
        throws ConfigurationException
    {
        QFactory factory = getFactory();
        TransactionParticipant participant = factory.newInstance (QFactory.getAttributeValue (e, "class"));
        factory.setLogger (participant, e);
        QFactory.invoke (participant, "setTransactionManager", this, TransactionManager.class);
        factory.setConfiguration (participant, e);
        String realm = QFactory.getAttributeValue(e, "realm");

        try {
            String participantShortName = participantName(participant, realm);
            params.put(participant, new ParticipantParams(
                participantShortName,
                getLong (e, "timeout", 0L),
                getLong (e, "max-time", globalMaxTime),
                getSet(e.getChild("requires"), participant.getClass().getClassLoader()),
                getSet(e.getChild("provides"), participant.getClass().getClassLoader()),
                getSet(e.getChild("optional"), participant.getClass().getClassLoader()),
                getOrCreateTimers(participant)
              )
            );
        } catch (Exception ex) {
            throw new ConfigurationException (ex);
        }
        if (participant instanceof Destroyable) {
            destroyables.add((Destroyable) participant);
        }
        return participant;
    }

    @Override
    public int getOutstandingTransactions() {
        if (iisp instanceof LocalSpace)
            return ((LocalSpace) iisp).size(queue);
        return -1;
    }
    /**
     * Builds a persistent-space key by combining the manager name, a prefix,
     * and the transaction id.
     *
     * @param prefix key namespace (e.g. {@link #CONTEXT}, {@link #STATE})
     * @param id     transaction identifier
     * @return the assembled space key
     */
    protected String getKey (String prefix, long id) {
        StringBuilder sb = new StringBuilder (getName());
        sb.append ('.');
        sb.append (prefix);
        sb.append (id);
        return sb.toString ();
    }
    /**
     * Disables auto-commit on a {@link JDBMSpace}; no-op for other space types.
     *
     * @param sp the space whose auto-commit should be turned off
     */
    protected void commitOff (Space sp) {
        if (sp instanceof JDBMSpace jsp) {
            jsp.setAutoCommit(false);
        }
    }
    /**
     * Re-enables auto-commit on a {@link JDBMSpace}, flushing any pending
     * writes; no-op for other space types.
     *
     * @param sp the space whose auto-commit should be turned back on
     */
    protected void commitOn (Space sp) {
        if (sp instanceof JDBMSpace jsp) {
            jsp.commit ();
            jsp.setAutoCommit(true);
        }
    }
    /**
     * Advances the {@code tail} pointer past any contiguous finished transactions.
     * With recovery enabled the tail is stored in the persistent space once it is
     * {@link #ID_BLOCK} ahead of the stored one; a restart that begins at an older
     * tail only finds that the transactions in between left no record.
     */
    protected void checkTail () {
        tailLock.lock();
        try {
            if (tailDone())
                tail.set (unfinished.isEmpty() ? head.get() : unfinished.first());
            if (doRecover && tail.get() - storedTail >= ID_BLOCK)
                storeTail ();
        } finally {
            tailLock.unlock();
        }
    }
    /**
     * Allocates the next transaction id. When recovery is enabled the id is covered
     * by the head stored in the persistent space before it is returned, so that a
     * restarted manager knows it may be in flight and does not hand it out again.
     * Ids are reserved {@link #ID_BLOCK} at a time.
     *
     * @return the id of a new transaction
     */
    private long nextId () {
        long id;
        tailLock.lock();
        try {
            // taken together, so that the tail never gets past an id that is in use
            id = head.getAndIncrement ();
            unfinished.add (id);
        } finally {
            tailLock.unlock();
        }
        if (doRecover && id >= reservedHead) {
            synchronized (head) {
                if (id >= reservedHead) {
                    long reserved = id + ID_BLOCK;
                    storeCounter (HEAD, reserved);
                    reservedHead = reserved;
                }
            }
        }
        return id;
    }
    /**
     * Takes note that a transaction has finished and lets the tail advance.
     *
     * @param id transaction identifier
     */
    private void finished (long id) {
        tailLock.lock();
        try {
            unfinished.remove (id);
        } finally {
            tailLock.unlock();
        }
        checkTail ();
    }
    /**
     * Number of transactions in progress whose trace id is being kept.
     *
     * @return trace ids kept
     */
    int traceIdCount () {
        return traceIds.size();
    }

    /**
     * Returns the number of transactions that got an id and have not finished.
     *
     * @return ids being tracked
     */
    int unfinishedCount () {
        tailLock.lock();
        try {
            return unfinished.size();
        } finally {
            tailLock.unlock();
        }
    }
    /** Stores the current tail; callers hold {@code tailLock} or run before the manager admits work. */
    private void storeTail () {
        storedTail = tail.get();
        storeCounter (TAIL, storedTail);
    }
    /**
     * Reads a recovery counter from the persistent space.
     *
     * @param name counter name ({@link #HEAD} or {@link #TAIL})
     * @return the counter value, or {@code null} if it is not there
     */
    private Long readCounter (String name) {
        return psp.rdp (getName() + "." + name) instanceof Long l ? l : null;
    }
    /**
     * Sets head and tail for a manager with recovery enabled.
     * <p>
     * The bounds stored by the previous run tell which transactions may be in flight
     * and keep their ids from being handed out again. They are trusted only if the
     * {@link #BOUNDS} marker is there too. Otherwise the store is new, or was written by
     * a version that did not keep bounds, or by one that could store bounds that did not
     * cover the records already there. In that case the records of this manager found in
     * the persistent space are used to work out bounds that cover them all, and those
     * and the marker are stored before anything else happens.
     * </p>
     *
     * @throws ConfigurationException if the bounds cannot be trusted and the persistent
     *         space cannot list its keys; nothing is written in that case
     */
    private void initBounds () throws ConfigurationException {
        Long tailInStore = readCounter (TAIL);
        Long headInStore = readCounter (HEAD);
        long t = tailInStore != null ? tailInStore : tail.get();
        long h = headInStore != null ? headInStore : t;
        boolean checked = BOUNDS_VERSION.equals (psp.rdp (getName() + "." + BOUNDS));
        if (!checked || tailInStore == null || headInStore == null) {
            long[] range = recordRange ();
            if (range != null) {
                t = tailInStore != null ? Math.min (t, range[0]) : range[0];
                h = Math.max (h, range[1] + 1);
                getLog().info (
                  "recovery bounds rebuilt from the records in the persistent space - tail=" + t + ", head=" + Math.max (h, t)
                );
            }
            h = Math.max (h, t);
            storeCounter (TAIL, t);
            storeCounter (HEAD, h);
            // from now on the stored bounds cover every record of this manager
            synchronized (psp) {
                commitOff (psp);
                psp.put (getName() + "." + BOUNDS, BOUNDS_VERSION);
                commitOn (psp);
            }
        }
        tail.set (t);
        head.set (Math.max (h, t));
        storedTail = t;
        reservedHead = head.get();
    }
    /**
     * Finds the lowest and highest transaction id for which this manager has a state,
     * context or groups record in the persistent space.
     *
     * @return {@code {lowest, highest}}, or {@code null} if there are no records
     * @throws ConfigurationException if the persistent space cannot list its keys
     */
    private long[] recordRange () throws ConfigurationException {
        Pattern record = Pattern.compile (
          Pattern.quote (getName() + ".") + "\\$(?:STATE|CONTEXT|GROUPS)\\.(\\d+)"
        );
        long[] range = null;
        Collection<?> keys;
        if (psp instanceof LocalSpace<?,?> ls) {
            keys = ls.getKeySet();
        } else if (psp instanceof JDBMSpace<?,?> js) {
            keys = js.getKeySet();
        } else {
            throw new ConfigurationException (
              "persistent-space '" + cfg.get ("persistent-space") + "' has no verified recovery bounds for '" + getName()
              + "' and cannot list its keys, so it is not possible to tell whether it holds unfinished"
              + " transactions written by a previous version. Before starting with recover=true, store in it "
              + getName() + "." + TAIL + " (the oldest transaction id that may be unfinished) and "
              + getName() + "." + HEAD + " (an id above every one already used) as Long values, and "
              + getName() + "." + BOUNDS + " as the Integer " + BOUNDS_VERSION
              + "; or use a persistent space that can list its keys (jdbm, je)."
            );
        }
        for (Object key : keys) {
            // the whole key has to be one of this manager's records
            Matcher m = record.matcher (String.valueOf (key));
            if (m.matches())
                range = widen (range, m.group (1));
        }
        return range;
    }
    private static long[] widen (long[] range, String id) {
        try {
            long l = Long.parseLong (id);
            return range == null ? new long[] { l, l } :
              new long[] { Math.min (range[0], l), Math.max (range[1], l) };
        } catch (NumberFormatException e) {
            return range; // not one of ours
        }
    }
    private void storeCounter (String name, long value) {
        synchronized (psp) {
            commitOff (psp);
            psp.put (getName() + "." + name, value);
            commitOn (psp);
        }
    }
    /**
     * Returns whether the transaction at {@code tail} has finished.
     *
     * @return {@code true} when the tail transaction has reached terminal state
     */
    protected boolean tailDone () {
        tailLock.lock();
        try {
            return tail.get() < head.get() && !unfinished.contains (tail.get());
        } finally {
            tailLock.unlock();
        }
    }
    /**
     * Snapshots the context for transaction {@code id} without changing its state.
     *
     * @param id      transaction identifier
     * @param context serialised transaction context, or {@code null} to clear it
     */
    protected void snapshot (long id, Serializable context) {
        snapshot (id, context, null);
    }
    /**
     * Snapshots the context and optionally updates the persisted state for
     * transaction {@code id}. Skipped when recovery is disabled and the
     * status is not {@link #DONE}.
     *
     * @param id      transaction identifier
     * @param context serialised transaction context, or {@code null} to clear it
     * @param status  new persisted state, or {@code null} to leave it unchanged
     */
    protected void snapshot (long id, Serializable context, Integer status) {
        if (!doRecover && status != DONE)
            return; // nothing to do

        var jfr = new TMEvent.Snapshot(getName()+":"+status, id);
        jfr.begin();

        String contextKey = getKey (CONTEXT, id);
        if (doRecover && status != null) {
            psp.exec(tx -> {
                if (context != null)
                    tx.put(contextKey, context);
                else
                    tx.wipe(contextKey);
                tx.put(getKey(STATE, id), status);
                return null;
            });
        } else {
            synchronized (psp) {
                commitOff (psp);
                if (context != null)
                    psp.put (contextKey, context);
                else
                    SpaceUtil.wipe(psp, contextKey);
                if (status != null)
                    psp.put (getKey(STATE, id), status);
                commitOn (psp);
            }
        }
        jfr.commit();
    }
    /**
     * Atomically replaces the persisted lifecycle state for {@code id}.
     *
     * @param id    transaction identifier
     * @param state new state, or {@code null} to clear it
     */
    protected void setState (long id, Integer state) {
        String stateKey  = getKey (STATE, id);
        synchronized (psp) {
            commitOff (psp);
            if (state != null)
                psp.put (stateKey, state);
            else
                SpaceUtil.wipe(psp, stateKey);
            commitOn (psp);
        }
    }
    /**
     * Pushes a group name onto the persistent execution stack for {@code id}.
     *
     * @param id        transaction identifier
     * @param groupName group to schedule, or {@code null} for a no-op
     */
    protected void addGroup (long id, String groupName) {
        if (groupName != null)
            psp.out (getKey (GROUPS, id), groupName);
    }
    /**
     * Removes persistent state associated with a transaction.
     *
     * @param id   transaction identifier
     * @param full when {@code true}, also removes the lifecycle state entry
     *             (otherwise only context and group entries are cleared)
     */
    protected void purge (long id, boolean full) {
        String stateKey   = getKey (STATE, id);
        String contextKey = getKey (CONTEXT, id);
        String groupsKey  = getKey (GROUPS, id);
        if (doRecover) {
            psp.exec(tx -> {
                if (full)
                    tx.wipe(stateKey);
                tx.wipe(contextKey);
                tx.wipe(groupsKey);
                return null;
            });
            return;
        }
        synchronized (psp) {
            commitOff (psp);
            if (full)
                SpaceUtil.wipe(psp, stateKey);
            SpaceUtil.wipe(psp, contextKey);
            SpaceUtil.wipe(psp, groupsKey);
            commitOn (psp);
        }
    }

    /**
     * Replays every in-flight transaction recorded in the persistent space,
     * advancing the tail pointer as each completes. No-op when recovery is disabled.
     */
    protected void recover () {
        if (doRecover) {
            if (tail.get() < head.get()) {
                getLog().info ("recover - tail=" +tail.get()+", head="+head.get());
            }
            while (tail.get() < head.get()) {
                recover (tail.getAndIncrement());
            }
            if (tail.get() != storedTail)
                storeTail ();
        }
    }
    /**
     * Replays a single transaction by inspecting its persisted state and
     * driving either the commit or abort path before purging its state.
     *
     * @param id transaction identifier
     */
    protected void recover (long id) {
        // An id in the stored range that left no record was either finished or never
        // got to its first checkpoint: there is nothing to replay and nothing to report.
        if (psp.rdp (getKey (STATE, id)) == null && psp.rdp (getKey (CONTEXT, id)) == null)
            return;
        LogEvent evt = getLog().createLogEvent ("recover");
        Profiler prof = new Profiler();
        evt.addMessage ("<id>" + id + "</id>");
        try {
            String stateKey   = getKey (STATE, id);
            String contextKey = getKey (CONTEXT, id);
            Integer state = (Integer) psp.rdp (stateKey);
            if (state == null) {
                evt.addMessage ("unknown stateKey " + stateKey);
                SpaceUtil.wipe (psp, contextKey);   // just in case ...
                return;
            }
            Serializable context = (Serializable) psp.rdp (contextKey);
            if (context != null)
                evt.addMessage (context);

            if (DONE.equals (state)) {
                evt.addMessage ("<done/>");
            } else if (COMMITTING.equals (state)) {
                commit (0, id, context, getParticipants (id), true, evt, prof);
            } else if (PREPARING.equals (state)) {
                abort (0, id, context, getParticipants (id), true, evt, prof);
            }
            purge (id, true);
        } finally {
            evt.addMessage (prof);
            Logger.log (evt);
        }
    }
    /**
     * Lazily starts the {@link RetryTask} that drains the retry queue back into
     * the input space.
     */
    protected synchronized void checkRetryTask () {
        if (retryTask == null) {
            retryTask = new RetryTask();
            Thread.ofVirtual().start(retryTask);
        }
    }

    /**
     * This method gives the opportunity to decorate a LogEvent right before
     * it gets logged. When overriding it, unless you know what you're doing,
     * you should return a FrozenLogEvent in order to prevent concurrency issues.
     *
     * @param context current Context
     * @param evt current LogEvent
     * @param prof profiler (may be null)
     * @return FrozenLogEvent
     */
    protected LogEvent freeze(Serializable context, LogEvent evt, Profiler prof) {
        return freezeLog ? new FrozenLogEvent(evt) : evt;
    }

    /**
     * Background task that periodically pushes any contexts written to the
     * {@link #RETRY_QUEUE} back onto the input queue.
     */
    public class RetryTask implements Runnable {
        /** Creates the retry task bound to the enclosing manager. */
        public RetryTask() {}
        @Override
        public void run() {
            Thread.currentThread().setName (getName()+"-retry-task");
            while (running()) {
                for (Serializable context; (context = (Serializable)psp.rdp (RETRY_QUEUE)) != null;) 
                {
                    iisp.out (queue, context, retryTimeout);
                    psp.inp (RETRY_QUEUE);
                }
                ISOUtil.sleep(retryInterval);
            }
        }
    }

    /**
     * Background task that throttles the input queue when active sessions
     * exceed the configured threshold.
     */
    public class InputQueueMonitor implements Runnable {
        /** Creates the input-queue monitor bound to the enclosing manager. */
        public InputQueueMonitor() {}
        @Override
        public void run() {
            Thread.currentThread().setName (getName()+"-input-queue-monitor");
            while (running()) {
                while (getOutstandingTransactions() > getActiveSessions() + threshold && running()) {
                    ISOUtil.sleep(100L);
                }
                if (!running())
                    break;
                try {
                    Object context = isp.in(queue, 1000L);
                    if (context != null) {
                        if (!running()) {
                            isp.out(queue, context); // place it back
                            break;
                        }
                        iisp.out(queue, context);
                    }
                } catch (SpaceError e) {
                    getLog().error(e);
                    ISOUtil.sleep(1000L); // relax on error
                }
            }
        }
    }

    /**
     * This method returns the number of sessions that can be started at this point in time
     * @return number of sessions
     */
    protected int getSessionsToStandUp() {
        int outstandingTransactions = getOutstandingTransactions();
        int activeSessions = getActiveSessions();
        int count = 0;
        if (activeSessions < maxSessions && outstandingTransactions > threshold) {
            count = Math.min(outstandingTransactions, maxSessions - activeSessions);
        }
        return Math.min(1000, count); // reasonable value for virtual thread creation within one second
    }
  
    /**
     * Hook used by subclasses to drain a session early. The default
     * implementation never asks a session to stand down.
     *
     * @return {@code true} if the current session should stop accepting new transactions
     */
    protected boolean isSessionToStandDown() {
        return false;
    }

    @Override
    public int getActiveSessions() {
        return activeSessions.intValue();
    }
    /**
     * @return the maximum number of sessions this manager may scale up to
     */
    public int getMaxSessions() {
        return maxSessions;
    }


    private void notifyStatusListeners
            (int session, TransactionStatusEvent.State state, long id, String info, Serializable context)
    {
        TransactionStatusEvent e = new TransactionStatusEvent(session, state, id, info, context);
        synchronized (statusListeners) {
            for (TransactionStatusListener l : statusListeners) {
                l.update (e);
            }
        }
    }
    private void setThreadName (long id, String method, TransactionParticipant p) {
        Thread.currentThread().setName(
            String.format("%s:%d %s %s %s", getName(), id, method, p.getClass().getName(),
                LocalDateTime.ofInstant(Instant.now(), ZoneId.systemDefault()))
        );
    }

    private String getName(TransactionParticipant p) {
        return Optional.ofNullable(params.get(p)).map(ParticipantParams::name).orElseGet(() -> defaultParticipantName(p));
    }

    private ParticipantParams getParams (TransactionParticipant p) {
        return Optional.ofNullable(params.get(p)).orElseGet(() ->
          new ParticipantParams(defaultParticipantName(p), 0L, 0L, Collections.emptySet(), Collections.emptySet(), Collections.emptySet(),
            getOrCreateTimers(p))
        );
    }

    private String participantName(TransactionParticipant p, String alias) {
        String resolvedAlias = alias != null ? alias.trim() : "";
        return !resolvedAlias.isEmpty() ? resolvedAlias : defaultParticipantName(p);
    }

    private String defaultParticipantName(TransactionParticipant p) {
        return Caller.shortClassName(p.getClass().getName());
    }

    private void logParticipantWarning(String detail, long id, Serializable context, TransactionParticipant participant, Throwable t) {
        // The trace id of the transaction, so that the warning can be matched with the
        // transaction's own event. A participant with a Context contract works on a copy
        // that may not carry the id, hence the lookup.
        String traceId = traceIds.get(id);
        if (traceId == null)
            traceId = getTraceId(id, context);
        Logger.log(getLog().createWarn(detail)
          .withTraceId(traceId)
          .withTag("participant", getName(participant))
          .add(t));
    }

    private String tmInfo() {
        return String.format ("in-transit=%d, head=%d, tail=%d, paused=%d, outstanding=%d, active-sessions=%d/%d%s",
          getInTransit(), head.get(), tail.get(), pausedSessions.get(), getOutstandingTransactions(),
          getActiveSessions(), maxSessions,
          (tps != null ? ", " + tps : "")
        );
    }

    private long getLong (Element e, String attributeName, long defValue) {
        String s = QFactory.getAttributeValue (e, attributeName);
        if (s != null) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException ignored) {}
        }
        return defValue;
    }

    private Instant getStart (Serializable context) {
        if (context instanceof Context) {
            Object o = ((Context) context).get(TIMESTAMP);
            if (o instanceof Instant)
                return (Instant) o;
        }
        return Instant.now();
    }

    private boolean heavyLoaded() {
        return getActiveSessions() >= maxSessions;
    }

    private int pauseAndWait(Serializable context, int action) {
        if (context instanceof Pausable pausable) try {
            pausedSessions.incrementAndGet();
            Future<Integer> paused = pausable.pause();
            long timeout = pausable.getTimeout();
            timeout = timeout > 0 ? Math.min (timeout, pauseTimeout) : pauseTimeout;
            try {
                action = paused.get(timeout, TimeUnit.MILLISECONDS);
            } catch (InterruptedException | ExecutionException e) {
                if (context instanceof Context ctx)
                    ctx.log(e);
            } catch (TimeoutException e) {
                action &= (PREPARED ^ 0xFFFF); // turn off 'PREPARED' - we need to abort
            } finally {
                pausable.reset();
            }
        } finally {
            pausedSessions.decrementAndGet();
        }
        return action;
    }

    /**
     * Per-participant configuration: short name, timeouts, dependency sets,
     * and the timer bundle used to record per-phase metrics.
     *
     * @param name     short name used in trace messages and timer tags
     * @param timeout  per-transaction soft timeout in milliseconds
     * @param maxTime  hard ceiling in milliseconds (overrides {@code timeout} when smaller)
     * @param requires keys this participant requires from a prior {@code provides}
     * @param provides keys this participant exports for downstream {@code requires}
     * @param optional keys this participant may consume but does not require
     * @param timers   per-phase Micrometer timers
     */
    private record ParticipantParams (
      String name,
      long timeout,
      long maxTime,
      Set<Object> requires,
      Set<Object> provides,
      Set<Object> optional,
      Timers timers
    )
    {
        public boolean isConstrained() {
            return !requires.isEmpty() || !optional.isEmpty() || !provides.isEmpty();
        }
    }
    private record Timers (
        io.micrometer.core.instrument.Timer prepareTimer,
        io.micrometer.core.instrument.Timer prepareForAbortTimer,
        io.micrometer.core.instrument.Timer commitTimer,
        io.micrometer.core.instrument.Timer abortTimer,
        io.micrometer.core.instrument.Timer snapshotTimer)
    { }
    /**
     * Single line of participant trace data accumulated on a {@link LogEvent}
     * during a transaction's lifecycle.
     *
     * @param phase   lifecycle phase tag (e.g. {@code prepare}, {@code commit})
     * @param message free-form message, typically the participant short name
     * @param info    optional trailing info, rendered after the message
     */
    public record Trace (String phase, String message, String info)
            implements org.jpos.log.AuditLogEventConvertible {
        @Override
        public org.jpos.log.AuditLogEvent toAuditEvent() {
            return new org.jpos.log.evt.TraceEvt(phase, message, info);
        }
        @Override
        public String toString() {
            return "%15s: %s%s".formatted(phase, message, info);
        }
        /**
         * Creates a trace line with no trailing info.
         *
         * @param phase   lifecycle phase tag
         * @param message free-form message
         * @return the assembled trace
         */
        public static Trace of (String phase, String message) {
            return new Trace (phase, message, "");
        }
        /**
         * Creates a trace line with trailing info.
         *
         * @param phase   lifecycle phase tag
         * @param message free-form message
         * @param info    trailing info
         * @return the assembled trace
         */
        public static Trace of (String phase, String message, String info) {
            return new Trace (phase, message, info);
        }
    }

    private Set<Object> getSet (Element e, ClassLoader loader) throws ClassNotFoundException {
        if (e == null) {
            return Collections.emptySet();
        }
        Set<Object> set = new HashSet<>();
        for (String s : ISOUtil.commaDecode(e.getTextTrim())) {
            set.add(parseContextKey(s, loader));
        }
        return set;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Object parseContextKey (String key, ClassLoader loader) throws ClassNotFoundException {
        String value = key.strip();
        if (!value.startsWith(ENUM_KEY_PREFIX)) {
            return value;
        }
        String enumName = value.substring(ENUM_KEY_PREFIX.length()).strip();
        int separator = enumName.lastIndexOf('.');
        if (separator <= 0 || separator == enumName.length() - 1) {
            throw new IllegalArgumentException("Invalid enum context key: " + value);
        }
        String className = enumName.substring(0, separator);
        String constantName = enumName.substring(separator + 1);
        Class<?> enumClass = Class.forName(className, true, loader);
        if (!Enum.class.isAssignableFrom(enumClass)) {
            throw new IllegalArgumentException("Context key class is not an enum: " + className);
        }
        return Enum.valueOf((Class<? extends Enum>) enumClass.asSubclass(Enum.class), constantName);
    }

    private int prepareOrAbort (TransactionParticipant p, long id, Serializable context, ParticipantParams pp, TriFunction<TransactionParticipant, Long, Serializable, Integer> preparationFunction) {
        int action;

        if (context instanceof Context ctx && pp.isConstrained()) {
            if (!ctx.hasKeys(pp.requires.toArray())) {
                ctx.log ("missing.requires: '%s'".formatted(ctx.keysNotPresent(pp.requires.toArray())));
                // The participant is not called, so it does not join the transaction either.
                action = ABORTED | NO_JOIN;
            } else {
                Context c = ctx.clone(pp.requires.toArray(), pp.optional.toArray());
                action = preparationFunction.apply(p, id, c);
                if (!pp.requires.contains(LOGEVT) && !pp.requires.contains(LOGEVT.toString())) {
                    // if we are not inheriting parent's log event and there's a log event
                    // in the childs context, copy it.
                    LogEvent evt = c.get(LOGEVT.toString());
                    if (evt != null) {
                        LogEvent parentLogEvent = ctx.getLogEvent();
                        synchronized (parentLogEvent) {
                            parentLogEvent.getPayLoad().addAll(evt.getPayLoad());
                        }
                        c.remove(LOGEVT.toString());
                    }
                }
                ctx.merge(c.clone(pp.provides.toArray()));
            }
        } else {
            action = preparationFunction.apply(p, id, context);
        }
        if ((action & PAUSE) == PAUSE) {
            var jfrp = new TMEvent.Pause(getName(), id);
            jfrp.begin();
            action = pauseAndWait(context, action);
            jfrp.commit();
        }
        return action;
    }

    private void commitOrAbort (TransactionParticipant p, long id, Serializable context, ParticipantParams pp, TriConsumer<TransactionParticipant, Long, Serializable> preparationFunction) {
        if (context instanceof Context ctx && pp.isConstrained()) {
            Context c = ctx.clone(pp.requires.toArray(), pp.optional.toArray());
            preparationFunction.accept(p, id, c);
            ctx.merge(c.clone(pp.provides.toArray()));
        } else {
            preparationFunction.accept(p, id, context);
        }
    }

    private Serializable recover (ContextRecovery p, long id, Serializable context, ParticipantParams pp, boolean commit) {
        var jfr = new TMEvent.Recover("%s:%s".formatted(getName(), p.getClass().getName()), id);
        jfr.begin();
        try {
            if (context instanceof Context ctx && pp.isConstrained()) {
                Context c = ctx.clone(pp.requires.toArray(), pp.optional.toArray());
                Serializable s = p.recover (id, c, commit);
                if (s instanceof Context rc) {
                    // Publish the declared outputs and carry the transaction's own
                    // Context forward, as the commit and abort callbacks do.
                    ctx.merge (rc.clone (pp.provides.toArray()));
                    return ctx;
                }
                return s;
            } else {
                return p.recover (id, context, commit);
            }
        } finally {
            jfr.commit();
        }
    }

    private Timers getOrCreateTimers(TransactionParticipant p) {
        return Optional.ofNullable(params.get(p)).map(ParticipantParams::timers).orElseGet(() -> {
            String participantShortName = Optional.ofNullable(params.get(p))
              .map(ParticipantParams::name)
              .orElseGet(() -> defaultParticipantName(p));
            var mr = getServer().getMeterRegistry();
            var tags = Tags.of("name", getName(), "participant", participantShortName);
            String realm = (p instanceof LogSource ls) ? ls.getRealm() : null;
            tags = tags.and("realm", (realm != null && !realm.isEmpty()) ? realm.trim() : "");

            return new Timers(
              addTimer(MeterFactory.timer(mr, MeterInfo.TM_OPERATION, tags.and("phase", "prepare"))),
              addTimer(MeterFactory.timer(mr, MeterInfo.TM_OPERATION, tags.and("phase", "prepare-for-abort"))),
              addTimer(MeterFactory.timer(mr, MeterInfo.TM_OPERATION, tags.and("phase", "commit"))),
              addTimer(MeterFactory.timer(mr, MeterInfo.TM_OPERATION, tags.and("phase", "abort"))),
              addTimer(MeterFactory.timer(mr, MeterInfo.TM_OPERATION, tags.and("phase", "snapshot")))
            );
        });
    }

    private Timer addTimer (Timer m) {
        meters.add (m);
        return m;
    }

    private String getTraceId (long transactionId, Serializable context) {
        if (context instanceof Context ctx) {
            Object t = ctx.get (ContextConstants.TRACE_ID.toString());
            if (t != null)
                return t.toString();
        }
        return getTraceId (transactionId).toString().replace ("-", "");
    }
    private UUID getTraceId (long transactionId) {
        return new UUID(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits() ^ transactionId);
    }
}
