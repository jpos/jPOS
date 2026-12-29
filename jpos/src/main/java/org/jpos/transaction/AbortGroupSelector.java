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

import java.io.Serializable;

/**
 * A {@link GroupSelector} that is asked separately for the groups to run once the
 * transaction is bound to abort.
 *
 * <p>The TransactionManager makes at most one selection call each time it visits the
 * participant. While the transaction is preparing normally it calls
 * {@link #select(long, Serializable)}. Once the transaction is bound to abort, whether
 * because of this participant's own vote or an earlier participant's, it calls
 * {@link #selectForAbort(long, Serializable)} instead, unless
 * {@code call-selector-on-abort} is {@code false}, in which case no selection is made.</p>
 *
 * <p>Selecting groups for abort is independent of {@link AbortParticipant}: an
 * implementation may route to cleanup groups without taking part in the abort
 * itself, and the value it returns from {@code prepare} or {@code prepareForAbort}
 * does not change which method is called.</p>
 *
 * @since 3.0.3
 * @see GroupSelector
 * @see AbortParticipant
 */
public interface AbortGroupSelector extends GroupSelector {
    /**
     * Selects the groups to execute in a transaction that is bound to abort.
     * The selected groups are traversed in abort mode: only their
     * {@link AbortParticipant}s receive {@code prepareForAbort}. A group selector
     * nested in one of them can still receive its selection callback.
     *
     * @param id transaction id
     * @param context transaction context
     * @return group names separated by spaces or commas, or null for no-action
     */
    String selectForAbort(long id, Serializable context);
}
