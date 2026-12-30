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
package com.eco.bio7.collection;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.console.ImageJLogConsole;

import ij.text.TextWindow;
import ij.text.TextWindowViewProvider;

/**
 * Displays the text windows of ImageJ in the views of Bio7 instead of in
 * windows (options of the Bio7 ImageJ preferences): the tables (Results) in
 * sheets of the Table view, the Log and the exceptions in the "ImageJ Log" page
 * of the Console view and the other text windows (e.g., text files, Info) in
 * editors. The windows of ImageJ stay hidden and keep the text, so that macros,
 * plugins and the menu commands work as usual. Disabling an option displays the
 * open windows of this kind in their windows again.
 */
public final class ImageJTextWindows implements TextWindowViewProvider {

	/** The preferences (store of com.eco.bio7.image) which enable the views. */
	public static final String TABLES_PREFERENCE = "IMAGEJ_TABLES_AS_SHEETS";
	public static final String LOG_PREFERENCE = "IMAGEJ_LOG_IN_CONSOLE";
	public static final String TEXT_PREFERENCE = "IMAGEJ_TEXT_IN_EDITORS";

	private static ImageJTextWindows instance;

	private final IPreferenceStore store;
	private final ImageJTableSheets sheets;
	private final ImageJLogConsole log;
	private final ImageJTextEditors editors;
	/* The part which displays a window (accepted windows only) */
	private final Map<TextWindow, TextWindowViewProvider> parts = new ConcurrentHashMap<TextWindow, TextWindowViewProvider>();

	private ImageJTextWindows(Display display, IPreferenceStore store) {
		this.store = store;
		sheets = new ImageJTableSheets(display);
		log = new ImageJLogConsole(display);
		editors = new ImageJTextEditors(display);
	}

	/**
	 * Installs the views (in the UI thread, once): registered as the view provider
	 * of the ImageJ text windows if an option is enabled, updated when an option
	 * changes.
	 */
	public static void install(Display display) {
		if (instance != null) {
			return;
		}
		try {
			IPreferenceStore store = com.eco.bio7.image.ui.Activator.getDefault().getPreferenceStore();
			instance = new ImageJTextWindows(display, store);
			store.addPropertyChangeListener(event -> {
				String property = event.getProperty();
				if (TABLES_PREFERENCE.equals(property) || LOG_PREFERENCE.equals(property) || TEXT_PREFERENCE.equals(property)) {
					display.asyncExec(instance::apply);
				}
			});
			instance.apply();
		} catch (RuntimeException | LinkageError e) {
			/* Without the ImageJ plugin the text windows stay windows */
		}
	}

	private void apply() {
		boolean any = store.getBoolean(TABLES_PREFERENCE) || store.getBoolean(LOG_PREFERENCE) || store.getBoolean(TEXT_PREFERENCE);
		if (!any) {
			TextWindow.setViewProvider(null);
		} else if (TextWindow.getViewProvider() != this) {
			TextWindow.setViewProvider(this);
		} else {
			TextWindow.updateViewProvider(); // another option changed
		}
	}

	/* The part for this window (by the enabled options), or null */
	private TextWindowViewProvider partFor(TextWindow win) {
		String title = win.getTitle();
		if ("Log".equals(title) || "Exception".equals(title)) {
			return store.getBoolean(LOG_PREFERENCE) ? log : null;
		}
		boolean table = win.isTable() || win.getTextPanel() != null && !win.getTextPanel().getColumnHeadings().isEmpty();
		if (table) {
			return store.getBoolean(TABLES_PREFERENCE) ? sheets : null;
		}
		return store.getBoolean(TEXT_PREFERENCE) ? editors : null;
	}

	/* ---------------------- TextWindowViewProvider ----------------------- */

	@Override
	public boolean accepts(TextWindow win) {
		if (!PlatformUI.isWorkbenchRunning()) {
			return false;
		}
		TextWindowViewProvider part = partFor(win);
		TextWindowViewProvider old = parts.get(win);
		if (old != null && old != part) {
			/* Kept by the old part until closed is called (then removed) */
			return false;
		}
		if (part == null || !part.accepts(win)) {
			return false;
		}
		parts.put(win, part);
		return true;
	}

	@Override
	public void show(TextWindow win) {
		TextWindowViewProvider part = parts.get(win);
		if (part != null) {
			part.show(win);
		}
	}

	@Override
	public void changed(TextWindow win) {
		TextWindowViewProvider part = parts.get(win);
		if (part != null) {
			part.changed(win);
		}
	}

	@Override
	public void selectionChanged(TextWindow win) {
		TextWindowViewProvider part = parts.get(win);
		if (part != null) {
			part.selectionChanged(win);
		}
	}

	@Override
	public void closed(TextWindow win) {
		TextWindowViewProvider part = parts.remove(win);
		if (part != null) {
			part.closed(win);
		}
	}
}
