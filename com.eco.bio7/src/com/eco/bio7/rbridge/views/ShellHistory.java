/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.rbridge.views;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;

/**
 * The history of the R-Shell and the Python-Shell across the sessions of Bio7
 * (~/.bio7/history/&lt;language&gt;_history.txt, an entry per line, the line
 * breaks of an entry of several lines as \n) and the search in the history
 * (Ctrl+R).
 */
public final class ShellHistory {

	/** The number of entries which are kept. */
	public static final int MAX = 500;

	private ShellHistory() {
	}

	/* The file of the history of a language */
	private static File file(String language) {
		return new File(System.getProperty("user.home"), ".bio7" + File.separator + "history" + File.separator + language + "_history.txt");
	}

	/**
	 * The saved history of a language.
	 *
	 * @param language "r" or "python"
	 * @return the entries, the oldest first
	 */
	public static List<String> load(String language) {
		List<String> entries = new ArrayList<>();
		File f = file(language);
		if (!f.isFile()) {
			return entries;
		}
		try {
			for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
				if (!line.isEmpty()) {
					entries.add(unescape(line));
				}
			}
		} catch (IOException e) {
			/* No history */
		}
		return entries;
	}

	/**
	 * Saves the history of a language (the newest MAX entries).
	 *
	 * @param language "r" or "python"
	 * @param entries  the entries, the oldest first
	 */
	public static void save(String language, List<String> entries) {
		File f = file(language);
		List<String> lines = new ArrayList<>();
		for (int i = Math.max(0, entries.size() - MAX); i < entries.size(); i++) {
			String e = entries.get(i);
			if (e != null && !e.isBlank()) {
				lines.add(escape(e));
			}
		}
		try {
			f.getParentFile().mkdirs();
			Files.write(f.toPath(), lines, StandardCharsets.UTF_8);
		} catch (IOException e) {
			/* The history is not saved */
		}
	}

	/**
	 * A dialog to search the history (Ctrl+R): the entries which contain the typed
	 * text, the newest first.
	 *
	 * @param shell   the parent
	 * @param entries the entries, the oldest first
	 * @return the selected entry or null
	 */
	public static String search(Shell shell, List<String> entries) {
		List<String> newestFirst = new ArrayList<>();
		for (int i = entries.size() - 1; i >= 0; i--) {
			String e = entries.get(i);
			if (e != null && !e.isBlank() && !newestFirst.contains(e)) {
				newestFirst.add(e);
			}
		}
		ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider() {
			@Override
			public String getText(Object element) {
				/* An entry of several lines in one line */
				return ((String) element).replace("\n", "  ⏎ ");
			}
		});
		dialog.setTitle("Search the History");
		dialog.setMessage("Type a part of the code (* and ? as wildcards):");
		dialog.setElements(newestFirst.toArray());
		dialog.setMultipleSelection(false);
		dialog.setIgnoreCase(true);
		dialog.setMatchEmptyString(true);
		/* The typed text anywhere in the entry (not only at the start) */
		dialog.setFilter("*");
		if (dialog.open() == Window.OK && dialog.getFirstResult() instanceof String s) {
			return s;
		}
		return null;
	}

	private static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n");
	}

	private static String unescape(String s) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char next = s.charAt(++i);
				b.append(next == 'n' ? '\n' : next);
			} else {
				b.append(c);
			}
		}
		return b.toString();
	}
}
