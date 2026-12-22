/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * This Source Code may also be made available under the following Secondary
 * Licenses when the conditions for such availability set forth in the Eclipse
 * Public License, v. 2.0 are satisfied: GNU General Public License, version 2
 * or later, which is available at https://www.gnu.org/licenses/
 *
 * SPDX-License-Identifier: EPL-2.0 OR GPL-2.0-or-later
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.rffm;

/**
 * Thrown when an R value is read as a type it can't be read as, e.g.,
 * {@code doubles()} of a function or {@code firstString()} of an empty vector.
 */
public class RTypeException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public RTypeException(String message) {
		super(message);
	}
}
