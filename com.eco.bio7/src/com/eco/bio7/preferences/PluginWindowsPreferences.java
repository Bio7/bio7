/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.preferences;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.eco.bio7.collection.PluginDocking;

/**
 * Preferences ImageJ > Plugin Windows: whether the window of an SWTImageJ plugin
 * (e.g. the LLM Assistant, the Thumbnail Viewer) is shown in a Bio7 view or as a
 * separate window. A plugin is listed after its window has been opened once.
 */
public class PluginWindowsPreferences extends PreferencePage implements IWorkbenchPreferencePage {

	private final Map<String, Button[]> choices = new LinkedHashMap<String, Button[]>();

	public PluginWindowsPreferences() {
		setDescription("The windows of SWTImageJ plugins which can be shown in a view of Bio7.\n"
				+ "A plugin is listed here after its window has been opened once.\n"
				+ "The choice is used the next time the window is opened.");
	}

	@Override
	public void init(IWorkbench workbench) {
	}

	@Override
	protected Control createContents(Composite parent) {
		Composite c = new Composite(parent, SWT.NONE);
		c.setLayout(new GridLayout(1, false));
		c.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		for (String name : PluginDocking.knownPlugins()) {
			Group g = new Group(c, SWT.NONE);
			g.setText(name);
			g.setLayout(new GridLayout(2, false));
			g.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			Button view = new Button(g, SWT.RADIO);
			view.setText("In a view");
			Button window = new Button(g, SWT.RADIO);
			window.setText("As a window");
			boolean inView = PluginDocking.isShownInView(name);
			view.setSelection(inView);
			window.setSelection(!inView);
			choices.put(name, new Button[] { view, window });
		}
		return c;
	}

	@Override
	protected void performDefaults() {
		for (Button[] b : choices.values()) {
			b[0].setSelection(true);
			b[1].setSelection(false);
		}
		super.performDefaults();
	}

	@Override
	public boolean performOk() {
		for (Map.Entry<String, Button[]> e : choices.entrySet()) {
			PluginDocking.setShownInView(e.getKey(), e.getValue()[0].getSelection());
		}
		return true;
	}
}
