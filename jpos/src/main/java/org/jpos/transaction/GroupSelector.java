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
 * GroupSelector can be implemented by a TransactionParticipant in
 * order to switch the transaction to a new group of participants.
 *
 * <p>{@link #select(long, Serializable)} is called after the participant's
 * prepare. It is also called when the transaction is already bound to abort,
 * unless {@code call-selector-on-abort} is {@code false}; a selector that needs
 * to tell the two situations apart implements {@link AbortGroupSelector}.
 * If {@code select} throws, the transaction aborts.</p>
 *
 * @author apr
 * @since 1.4.7
 * @see TransactionParticipant
 * @see AbortGroupSelector
 */
public interface GroupSelector extends TransactionParticipant {
    /**
     * Selects the transaction group to execute.
     * @param id transaction id
     * @param context transaction context 
     * @return group name or null for no-action
     */
    String select(long id, Serializable context);
}

