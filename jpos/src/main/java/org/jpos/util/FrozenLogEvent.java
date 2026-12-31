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

package org.jpos.util;

import java.io.PrintStream;
import java.io.Serializable;

/**
 * A serializable snapshot of a {@link LogEvent}, taken so that it can be written later or
 * by another thread.
 *
 * <p>A snapshot of an event carries that event's realm, tag, tags (the {@code trace-id}
 * among them), creation time and first-dump time, so a writer that renders it later
 * reports the timing and correlation of the original event, not of the snapshot.</p>
 *
 * <p>The text rendering is fixed when the snapshot is taken: {@link #dump} and
 * {@link #toString} keep returning it whatever happens to the original afterwards. The
 * payload list is a <em>shallow</em> copy, kept for structured writers such as
 * {@link JsonlLogWriter}: entries added to or removed from the original later do not show,
 * but the entries themselves are the same objects, so a structured writer renders a
 * mutable entry (a transaction {@code Context}, for example) as it is when it writes.</p>
 */
public class FrozenLogEvent extends LogEvent implements Serializable {
    /** The pre-rendered string representation of this frozen event. */
    private String frozen;

    /**
     * Creates a FrozenLogEvent from a pre-rendered string.
     * @param frozen the pre-rendered log event string
     */
    public FrozenLogEvent(String frozen) {
        this.frozen = frozen;
    }
    /**
     * Creates a snapshot of the given LogEvent: its current text dump, a shallow copy of
     * its payload entries, and its tags and timing.
     *
     * <p>If {@code evt} has not been dumped before, taking the snapshot is its first dump
     * and establishes the dump time of both events.</p>
     *
     * @param evt the LogEvent to freeze
     */
    public FrozenLogEvent (LogEvent evt) {
        super(evt.getSource(), evt.getTag());
        synchronized (evt.getPayLoad()) {
            getPayLoad().addAll(evt.getPayLoad());
            frozen = evt.toString();
            copyMetadata(evt);
        }
    }
    @Override
    public void dump (PrintStream ps, String indent) {
        ps.print (frozen);
    }

    @Override
    public String toString () {
        return frozen;
    }

    private static final long serialVersionUID = -8672445411081885024L;
}
