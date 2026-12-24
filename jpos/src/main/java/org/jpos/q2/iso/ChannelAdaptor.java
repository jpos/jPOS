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

package org.jpos.q2.iso;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.BaseUnits;
import org.jdom2.Element;
import org.jpos.core.ConfigurationException;
import org.jpos.core.Environment;
import org.jpos.core.annotation.Config;
import org.jpos.core.handlers.exception.ExceptionHandlerAware;
import org.jpos.core.handlers.exception.ExceptionHandlerConfigAware;
import org.jpos.iso.*;
import org.jpos.metrics.MeterFactory;
import org.jpos.metrics.MeterInfo;
import org.jpos.metrics.iso.ISOMsgCounter;
import org.jpos.metrics.iso.ISOMsgMetrics;
import org.jpos.q2.QBeanSupport;
import org.jpos.q2.QFactory;
import org.jpos.space.Space;
import org.jpos.space.SpaceFactory;
import org.jpos.space.SpaceUtil;
import org.jpos.util.LogSource;
import org.jpos.util.Loggeable;
import org.jpos.util.NameRegistrar;
import org.jpos.util.Realm;

import java.io.EOFException;
import java.io.IOException;
import java.io.PrintStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * A Q2 adaptor that wraps an {@link org.jpos.iso.ISOChannel} for use within the Q2 container.
 * @author Alejandro Revilla
 */
@SuppressWarnings("unchecked")
public class ChannelAdaptor
    extends QBeanSupport
    implements ChannelAdaptorMBean, Channel, Loggeable, ExceptionHandlerConfigAware
{
    /** The space used for inter-process message passing. */
    protected Space sp;
    private ISOChannel channel;
    String in, out, ready, reconnect;
    long delay;
    boolean keepAlive = false;
    boolean ignoreISOExceptions = false;
    boolean writeOnly = false;
    int rx, tx, connects;
    long lastTxn = 0L;
    long timeout = 0L;
    int maxQueueSize = 0;
    boolean waitForWorkersOnStop;
    private Thread receiver;
    private Thread sender;
    private final Object disconnectLock = Boolean.TRUE;

    private ExecutorService executor;
    private ScheduledExecutorService scheduledExecutor;

    private Gauge connectionsGauge;
    private Counter connectsCounter;
    private Counter disconnectsCounter;

    @Config("soft-stop") private long softStop;

    /** Default constructor. */
    public ChannelAdaptor () {
        super ();
        resetCounters();
    }

    @Override
    protected String defaultRealm() {
        return Realm.COMM_CHANNEL;
    }

    public void initService() throws ConfigurationException {
        if (softStop < 0)
            throw new ConfigurationException ("Invalid soft-stop %d".formatted(Long.valueOf(softStop)));
        initSpaceAndQueues();
        NameRegistrar.register (getName(), this);
        executor = QFactory.executorService(cfg.getBoolean("virtual-threads", false));
        scheduledExecutor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().factory()
        );
    }
    public void startService () {
        try {
            channel = initChannel ();
            executor.submit(new Sender());
            if (!writeOnly) { // fixes #426 && jPOS-20
                executor.submit (new Receiver());
            }
            initMeters();
        } catch (Exception e) {
            getLog().warn ("error starting service", e);
        }
    }
    public void stopService () {
        try {
            sp.out (in, Boolean.TRUE);
            if (channel != null) {
                if (softStop > 0L)
                    disconnectLater(softStop);
                else
                    disconnect();
            }
            if (waitForWorkersOnStop)
                executor.awaitTermination(Math.max(5000L, softStop), TimeUnit.MILLISECONDS);
            sender = null;
            receiver = null;
            removeMeters();
        } catch (Exception e) {
            getLog().warn ("error disconnecting from remote host", e);
        }
    }
    public void destroyService () {
        NameRegistrar.unregister (getName ());
        NameRegistrar.unregister ("channel." + getName ());
    }

    public synchronized void setReconnectDelay (long delay) {
        getPersist().getChild ("reconnect-delay")
            .setText (Long.toString (delay));
        this.delay = delay;
        setModified (true);
    }
    public long getReconnectDelay () {
        return delay;
    }
    public synchronized void setInQueue (String in) {
        String old = this.in;
        this.in = in;
        if (old != null)
            sp.out (old, Boolean.TRUE);

        getPersist().getChild("in").setText (in);
        setModified (true);
    }
    public String getInQueue () {
        return in;
    }
    public synchronized void setOutQueue (String out) {
        this.out = out;
        getPersist().getChild("out").setText (out);
        setModified (true);
    }

    /**
     * Queue a message to be transmitted by this adaptor
     * @param m message to send
     */
    public void send (ISOMsg m) {
        sp.out (in, m);
    }
    /**
     * Queue a message to be transmitted by this adaptor
     * @param m message to send
     * @param timeout timeout in millis
     */
    public void send (ISOMsg m, long timeout) {
        sp.out (in, m, timeout);
    }

    /**
     * Receive message
     */
    public ISOMsg receive () {
        return (ISOMsg) sp.in (out);
    }

    /**
     * Receive message
     * @param timeout time to wait for an incoming message
     */
    public ISOMsg receive (long timeout) {
        return (ISOMsg) sp.in (out, timeout);
    }
    /**
     * @return true if channel is connected
     */
    public boolean isConnected () {
        return sp != null && sp.rdp (ready) != null;
    }

    public String getOutQueue () {
        return out;
    }

    /**
     * Parses a {@code <channel>} element, returning an {@link ISOChannel}.
     * @param e the configuration element
     * @param f the QFactory
     * @return a configured ISOChannel
     * @throws ConfigurationException on configuration error
     */
    public ISOChannel newChannel (Element e, QFactory f) throws ConfigurationException {
        return newChannel(e, f, getRealm());
    }

    /**
     * Parses a {@code <channel>} element, using the provided fallback realm when none is configured.
     * @param e             the configuration element
     * @param f             the QFactory
     * @param fallbackRealm realm to use if none is configured
     * @return a configured ISOChannel
     * @throws ConfigurationException on configuration error
     */
    public ISOChannel newChannel (Element e, QFactory f, String fallbackRealm) throws ConfigurationException {
        String channelName  = QFactory.getAttributeValue (e, "class");
        String packagerName = QFactory.getAttributeValue (e, "packager");

        ISOChannel channel = f.newInstance(channelName);
        if (packagerName != null) {
            ISOPackager packager = f.newInstance(packagerName);
            channel.setPackager (packager);
            f.setConfiguration (packager, e);
        }
        QFactory.invoke (channel, "setHeader", QFactory.getAttributeValue (e, "header"));
        f.setLogger       (channel, e, fallbackRealm);
        f.setConfiguration (channel, e);

        if (channel instanceof FilteredChannel) {
            addFilters ((FilteredChannel) channel, e, f);
        }

        if (channel instanceof ExceptionHandlerAware) {
            addExceptionHandlers((ExceptionHandlerAware) channel, e, f);
        }

        if (channel instanceof ISOMsgMetrics.Source metricsChannel) {
            String type = "default";                                    // default alias, in case metrics not defined
            String clazz = null;

            Element met = e.getChild("metrics");
            if (met != null) {
                if (QFactory.isEnabled(met)) {
                    clazz = QFactory.getAttributeValue(met, "class");
                    String typeAttr = QFactory.getAttributeValue(met, "type");
                    type =  (clazz != null)     ? "class"  :            // class attribute has precedence over type
                            (typeAttr != null)  ? typeAttr :
                            type;
                } else {
                    type = "none";                                      // <metrics enabled="false" /> equivalent to type="none"
                }
            }

            ISOMsgMetrics m = switch (type) {
                case "none" -> null;

                case "default" -> {
                    var mc = new ISOMsgCounter();
                    if (met != null)
                        f.setLogger(mc, met);
                    else
                        mc.setLogger(this.getLog().getLogger(), this.getRealm());
                    yield mc;
                }

                case "counter" -> {
                    var mc = new ISOMsgCounter();
                    f.setLogger(mc, met);
                    f.setConfiguration(mc, met);
                    yield mc;
                }

                case "class" -> {
                    ISOMsgMetrics mc = f.newInstance(clazz);
                    f.setLogger(mc, met);
                    f.setConfiguration(mc, met);
                    yield mc;
                }

                default -> throw new ConfigurationException("Unknown metric type '"+type+"'");
            };

            metricsChannel.setISOMsgMetrics(m);
        } // metrics config

        if (getName () != null)
            channel.setName (getName ());

        return channel;
    }

    /**
     * Registers filters defined in the configuration element with the channel.
     * @param channel the channel to configure
     * @param e       the configuration element
     * @param fact    the QFactory
     * @throws ConfigurationException on error
     */
    protected void addFilters (FilteredChannel channel, Element e, QFactory fact)
        throws ConfigurationException
    {
        for (Element f : e.getChildren("filter")) {
            ISOFilter filter = fact.newInstance(f);
            if (filter == null) continue;
            String direction = QFactory.getAttributeValue(f, "direction");
            if (direction == null)
                channel.addFilter(filter);
            else if ("incoming".equalsIgnoreCase(direction))
                channel.addIncomingFilter(filter);
            else if ("outgoing".equalsIgnoreCase(direction))
                channel.addOutgoingFilter(filter);
            else if ("both".equalsIgnoreCase(direction)) {
                channel.addIncomingFilter(filter);
                channel.addOutgoingFilter(filter);
            }
        }
    }


    /**
     * Initialises and returns the ISOChannel from the current configuration.
     * @return the initialised channel
     * @throws ConfigurationException on error
     */
    protected ISOChannel initChannel () throws ConfigurationException {
        Element persist = getPersist ();
        Element e = persist.getChild ("channel");
        if (e == null)
            throw new ConfigurationException ("channel element missing");

        ISOChannel c = newChannel (e, getFactory());

        String socketFactoryString = getSocketFactory();
        if (socketFactoryString != null && c instanceof FactoryChannel) {
            ISOClientSocketFactory sFac = getFactory().newInstance(socketFactoryString);
            if (sFac instanceof LogSource) {
                ((LogSource) sFac).setLogger(log.getLogger(), getRealm());
            }
            getFactory().setConfiguration (sFac, e);
            ((FactoryChannel)c).setSocketFactory(sFac);
        }

        return c;
    }

    /**
     * Initialises the Space and in/out queues used by this adaptor.
     * @throws ConfigurationException on error
     */
    protected void initSpaceAndQueues () throws ConfigurationException {
        Element persist = getPersist ();
        sp = grabSpace (persist.getChild ("space"));
        in      = Environment.get(persist.getChildTextTrim ("in"));
        out     = Environment.get(persist.getChildTextTrim ("out"));
        writeOnly = "yes".equalsIgnoreCase (getPersist().getChildTextTrim ("write-only"));
        if (in == null || (out == null && !writeOnly)) {
            throw new ConfigurationException ("Misconfigured channel. Please verify in/out queues");
        }
        String s = Environment.get(persist.getChildTextTrim ("reconnect-delay"));
        delay    = s != null ? Long.parseLong (s) : 10000; // reasonable default
        keepAlive = "yes".equalsIgnoreCase (Environment.get(persist.getChildTextTrim ("keep-alive")));
        ignoreISOExceptions = "yes".equalsIgnoreCase (Environment.get(persist.getChildTextTrim ("ignore-iso-exceptions")));
        String t = Environment.get(persist.getChildTextTrim("timeout"));
        timeout = t != null && t.length() > 0 ? Long.parseLong(t) : 0L;
        String mqs = Environment.get(persist.getChildTextTrim("max-queue-size"));
        maxQueueSize = mqs != null && mqs.length() > 0 ? Integer.parseInt(mqs) : 0;
        ready   = getName() + ".ready";
        reconnect = getName() + ".reconnect";
        waitForWorkersOnStop = "yes".equalsIgnoreCase(Environment.get(persist.getChildTextTrim ("wait-for-workers-on-stop")));
    }

    /** Background thread that forwards outgoing messages to the channel. */
    @SuppressWarnings("unchecked")
    public class Sender implements Runnable {
        /** Default constructor. */
        public Sender () {
            super ();
        }
        public void run () {
            Thread.currentThread().setName ("channel-sender-" + in);

            while (running()){
                try {
                    checkConnection ();
                    if (!running())
                        break;
                    Object o = sp.in (in, delay);
                    if (o instanceof ISOMsg m) {
                        if (!channel.isConnected()) {
                            // push back the message so it can be handled by another channel adaptor
                            sp.push(in, o);
                            continue;
                        }
                        channel.send(m);
                        tx++;
                    } else if (o instanceof Integer) {
                        if ((int)o != hashCode()) {
                            // STOP indicator seems to be for another channel adaptor
                            // sharing the same queue push it back and allow the companion
                            // channel to get it
                            sp.push (in, o, 500L);
                            ISOUtil.sleep (1000L); // larger sleep so that the indicator has time to timeout
                        }
                    }
                    else if (keepAlive && channel.isConnected() && channel instanceof BaseChannel) {
                        ((BaseChannel)channel).sendKeepAlive();
                    }
                } catch (ISOFilter.VetoException e) {
                    // getLog().warn ("channel-sender-"+in, e.getMessage ());
                } catch (ISOException e) {
                    // getLog().warn ("channel-sender-"+in, e.getMessage ());
                    if (!ignoreISOExceptions) {
                        disconnect ();
                    }
                    ISOUtil.sleep (1000); // slow down on errors
                } catch (Throwable e) {
                    // getLog().warn ("channel-sender-"+in, e.getMessage ());
                    if (e instanceof Error)
                        getLog().error ("channel-sender-"+in, e);
                    disconnect ();
                    ISOUtil.sleep (1000);
                }
            }
        }
    }
    /** Background thread that reads incoming messages from the channel. */
    @SuppressWarnings("unchecked")
    public class Receiver implements Runnable {
        /** Default constructor. */
        public Receiver () {
            super ();
        }
        public void run () {
            Thread.currentThread().setName ("channel-receiver-"+out);
            boolean shuttingDown = false;
            Instant shutdownDeadline = null;
            final Duration gracePeriod = Duration.ofMillis(softStop);
            while (true) {
                if (!shuttingDown && !running()) {
                    if (gracePeriod.isZero())
                        break;
                    shuttingDown = true;
                    shutdownDeadline = Instant.now().plus(gracePeriod);
                    getLog().info("soft-stop (%s)".formatted(shutdownDeadline.atZone(ZoneId.systemDefault())));
                }
                final boolean shouldExit = shuttingDown
                  ? Instant.now().isAfter(shutdownDeadline)
                  : !running();

                if (shouldExit) {
                    getLog().info ("stop");
                    break;
                }
                try {
                    Object r = sp.rd (ready, 5000L);
                    if (r == null) {
                        continue;
                    }
                    ISOMsg m = channel.receive ();
                    rx++;
                    lastTxn = System.currentTimeMillis();
                    deliver (m);
                } catch (ISOFilter.VetoException e) {
                    // getLog().warn ("channel-receiver-"+out+"-veto-exception", e.getMessage());
                } catch (ISOException e) {
                    if (running()) {
                        // getLog().warn ("channel-receiver-"+out, e);
                        if (!ignoreISOExceptions) {
                            sp.out (reconnect, Boolean.TRUE, delay);
                            disconnect ();
                            sp.push (in, hashCode()); // wake-up Sender
                        }
                        ISOUtil.sleep(1000);
                    }
                } catch (SocketTimeoutException | EOFException e) {
                    if (running()) {
                        // getLog().warn ("channel-receiver-"+out, "Read timeout / EOF - reconnecting");
                        sp.out (reconnect, Boolean.TRUE, delay);
                        disconnect ();
                        sp.push (in, hashCode()); // wake-up Sender
                        ISOUtil.sleep(1000);
                    }
                } catch (Throwable e) {
                    if (e instanceof Error)
                        getLog().error ("channel-receiver-"+out, e);
                    if (running()) {
                        // getLog().warn ("channel-receiver-"+out, e);
                        sp.out (reconnect, Boolean.TRUE, delay);
                        disconnect ();
                        sp.push (in, hashCode()); // wake-up Sender
                        ISOUtil.sleep(1000);
                    }
                }
            }
            disconnect();
        }
    }
    /**
     * Places a received message in the {@code out} queue.
     * If {@code max-queue-size} is set and the queue is full, the calling receiver
     * waits (so it stops reading from its peer) for up to {@code timeout}, then drops the message.
     * @param m the received message
     */
    protected void deliver (ISOMsg m) {
        if (!SpaceUtil.awaitCapacity (sp, out, maxQueueSize, timeout, this::running)) {
            getLog().warn ("channel-receiver-"+out, "queue is full (max-queue-size=" + maxQueueSize + "), message dropped");
            return;
        }
        if (timeout > 0)
            sp.out (out, m, timeout);
        else
            sp.out (out, m);
    }
    /**
     * Waits until the reconnect token clears, then attempts to reconnect.
     */
    protected void checkConnection () {
        while (running() && sp.rdp (reconnect) != null) {
            ISOUtil.sleep(1000);
        }
        while (running() && !channel.isConnected ()) {
            SpaceUtil.wipe(sp, ready);
            try {
                channel.connect ();
            } catch (IOException ignored) {
                // channel.connect already logs - no need for more warnings
            }
            if (!channel.isConnected ()) {
                ISOUtil.sleep (delay);
            } else {
                connects++;
                if (connectsCounter != null)
                    connectsCounter.increment();
            }
        }
        if (running() && sp.rdp (ready) == null)
            sp.out (ready, new Date());
    }
    /**
     * Disconnects the channel and releases associated resources.
     */
    protected void disconnect () {
        // do not synchronize on this as both Sender and Receiver can deadlock against a thread calling stop()
        synchronized (disconnectLock) {
            try {
                SpaceUtil.wipe(sp, ready);
                channel.disconnect();
            } catch (Exception e) {
                getLog().warn("disconnect", e);
            } finally {
                if (disconnectsCounter != null && !channel.isConnected())
                    disconnectsCounter.increment();
            }
        }
    }
    private void disconnectLater(long delayInMillis) {
         SpaceUtil.wipe(sp, ready);
         scheduledExecutor.schedule(this::disconnect, delayInMillis, TimeUnit.MILLISECONDS);
    }
    public synchronized void setHost (String host) {
        setProperty (getProperties ("channel"), "host", host);
        setModified (true);
    }
    public String getHost () {
        return getProperty (getProperties ("channel"), "host");
    }
    public synchronized void setPort (int port) {
        setProperty (
            getProperties ("channel"), "port", Integer.toString (port)
        );
        setModified (true);
    }
    public int getPort () {
        int port = 0;
        try {
            port = Integer.parseInt (
                getProperty (getProperties ("channel"), "port")
            );
        } catch (NumberFormatException e) {
            getLog().error(e);
        }
        return port;
    }
    public synchronized void setSocketFactory (String sFac) {
        setProperty(getProperties("channel"), "socketFactory", sFac);
        setModified(true);
    }

    public void resetCounters () {
        rx = tx = connects = 0;
        lastTxn = 0L;
    }
    public String getCountersAsString () {
        StringBuilder sb = new StringBuilder();
        append (sb, "tx=", tx);
        append (sb, ", rx=", rx);
        append (sb, ", connects=", connects);
        sb.append (", last=");
        sb.append(lastTxn);
        if (lastTxn > 0) {
            sb.append (", idle=");
            sb.append(System.currentTimeMillis() - lastTxn);
            sb.append ("ms");
        }
        return sb.toString();
    }
    public int getTXCounter() {
        return tx;
    }
    public int getRXCounter() {
        return rx;
    }
    public int getConnectsCounter () {
        return connects;
    }
    public long getLastTxnTimestampInMillis() {
        return lastTxn;
    }
    public long getIdleTimeInMillis() {
        return lastTxn > 0L ? System.currentTimeMillis() - lastTxn : -1L;
    }
    public String getSocketFactory() {
        return getProperty(getProperties ("channel"), "socketFactory");
    }
    public void dump (PrintStream p, String indent) {
        p.println (indent + getCountersAsString());
    }
    /**
     * Returns the Space referenced by the given element, or the default space if null.
     * @param e the element whose text names the space
     * @return the resolved Space
     */
    protected Space grabSpace (Element e) {
        return SpaceFactory.getSpace (e != null ? e.getText() : "");
    }
    /**
     * Appends a name=value counter entry to the string builder.
     * @param sb    the builder to append to
     * @param name  the counter name
     * @param value the counter value
     */
    protected void append (StringBuilder sb, String name, int value) {
        sb.append (name);
        sb.append (value);
    }

    private void initMeters() {
        var tags = Tags.of("name", getName(),
                            "type", "client");
        var registry = getServer().getMeterRegistry();

        connectionsGauge =
          MeterFactory.gauge
            (registry, MeterInfo.ISOCHANNEL_CONNECTION_COUNT,
              tags,
              BaseUnits.SESSIONS,
              () -> isConnected() ? 1 : 0
            );
        connectsCounter = MeterFactory.counter(registry, MeterInfo.ISOCHANNEL_CONNECTS, tags);
        disconnectsCounter = MeterFactory.counter(registry, MeterInfo.ISOCHANNEL_DISCONNECTS, tags);

        if (channel instanceof ISOMsgMetrics.Source ms) {
            ISOMsgMetrics mtr = ms.getISOMsgMetrics();
            if (mtr != null) {
                mtr.addTags(tags);
                mtr.register(registry);
            }
        }
    }

    private void removeMeters() {
        var registry = getServer().getMeterRegistry();
        MeterFactory.remove(registry, connectionsGauge, connectsCounter, disconnectsCounter);

        if (channel instanceof ISOMsgMetrics.Source ms) {
            ISOMsgMetrics mtr = ms.getISOMsgMetrics();
            if (mtr != null)
                mtr.removeMeters();
        }
    }
}
