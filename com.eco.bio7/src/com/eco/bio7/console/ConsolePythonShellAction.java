/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
 * 
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/

package com.eco.bio7.console;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.resource.ImageDescriptor;
import com.eco.bio7.Bio7Plugin;

public class ConsolePythonShellAction extends Action {

	public ConsolePythonShellAction() {
		super("Python");
		setToolTipText("Python Shell (the embedded Python or a Python process, see the Python preferences)");

		setId("Python");
		setText("Python");

		/* The descriptor itself: an image made from it would never be disposed */
		ImageDescriptor desc = Bio7Plugin.getImageDescriptor("/icons/views/pythonaction.svg");

		this.setImageDescriptor(desc);
	}

	public void run() {

		ConsoleInterpreterAction inst = ConsoleInterpreterAction.getInstance();
		/* The embedded Python or the Python of the preferences as process */
		inst.startPython();

	}

}