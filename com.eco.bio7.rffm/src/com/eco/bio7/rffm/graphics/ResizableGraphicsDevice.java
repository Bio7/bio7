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

package com.eco.bio7.rffm.graphics;

/**
 * A graphics device whose size can change (see RSession.resizeDevice, which also
 * draws the plot again in the new size).
 */
public interface ResizableGraphicsDevice extends RGraphicsDevice {

	/** Changes the size in pixels (called in the thread of R). */
	void resize(int width, int height);
}
