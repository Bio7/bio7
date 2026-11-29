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
package com.eco.bio7.pythonedit.analysis;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ToolBarManager;
import org.eclipse.jface.text.DefaultInformationControl;
import org.eclipse.jface.text.IInformationControlCreator;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.pythonedit.PythonEditorPlugin;

/**
 * The information of a proposal of the code completion (as in the R editor): a
 * hover with the documentation; clicked (or Tab from the list) a window with a
 * tool bar: the documentation of pydoc in the browser view of Bio7 (made by the
 * running Python) and the documentation on the web. The first line of the
 * information is the full name of the proposal (e.g., numpy.mean).
 */
public class PythonDocInformationControl extends DefaultInformationControl {

	private static final String BROWSER_VIEW = "com.eco.bio7.browser.Browser";
	private static final Pattern NAME = Pattern.compile("[A-Za-z_][\\w.]*");

	/* The documentation sites with a search (else a web search) */
	private static final java.util.Map<String, String> SITES = java.util.Map.of(
			"numpy", "https://numpy.org/doc/stable/search.html?q=",
			"pandas", "https://pandas.pydata.org/docs/search.html?q=",
			"scipy", "https://docs.scipy.org/doc/scipy/search.html?q=",
			"matplotlib", "https://matplotlib.org/stable/search.html?q=",
			"sklearn", "https://scikit-learn.org/stable/search.html?q=",
			"seaborn", "https://seaborn.pydata.org/search.html?q=");
	/* Modules of the standard library (the documentation of Python) */
	private static final Set<String> STANDARD = Set.of("builtins", "os", "sys", "math", "re", "json", "csv", "time", "datetime", "random",
			"statistics", "itertools", "functools", "collections", "pathlib", "io", "glob", "shutil", "subprocess", "string", "typing",
			"dataclasses", "enum", "threading", "multiprocessing", "concurrent", "asyncio", "socket", "urllib", "http", "email", "logging",
			"unittest", "pickle", "copy", "decimal", "fractions", "operator", "contextlib", "tempfile", "zipfile", "tarfile", "sqlite3",
			"hashlib", "base64", "textwrap", "pprint", "argparse", "traceback", "inspect", "abc", "heapq", "bisect", "array", "struct",
			"codecs", "locale", "calendar", "uuid", "xml", "html", "webbrowser", "pydoc", "ast", "dis", "gc", "weakref", "types", "warnings");

	private String information = "";

	/** The hover (with the hint to click for the tool bar). */
	public PythonDocInformationControl(Shell parent) {
		super(parent, "Click or press 'Tab' for the help actions", null);
	}

	/* The window with the tool bar */
	private PythonDocInformationControl(Shell parent, ToolBarManager toolBar) {
		super(parent, toolBar, null);
	}

	/** The creator for the content assistant. */
	public static IInformationControlCreator creator() {
		return PythonDocInformationControl::new;
	}

	@Override
	public void setInformation(String content) {
		information = content == null ? "" : content;
		super.setInformation(content);
	}

	@Override
	public IInformationControlCreator getInformationPresenterControlCreator() {
		return parent -> {
			ToolBarManager toolBar = new ToolBarManager(SWT.FLAT);
			PythonDocInformationControl[] control = new PythonDocInformationControl[1];
			toolBar.add(new Action("Help Browser", PythonEditorPlugin.getImageDescriptor("/icons/help_contents.svg")) {
				{
					setToolTipText("The documentation (pydoc) in the browser view (the running Python)");
				}

				@Override
				public void run() {
					helpBrowser(name(control[0].information));
				}
			});
			toolBar.add(new Action("Web Help", PythonEditorPlugin.getImageDescriptor("/icons/help_search.svg")) {
				{
					setToolTipText("The documentation on the web");
				}

				@Override
				public void run() {
					openBrowser(webUrl(name(control[0].information)));
				}
			});
			control[0] = new PythonDocInformationControl(parent, toolBar);
			return control[0];
		};
	}

	/** The name of the information: its first line (or the name before the brackets of a signature). */
	static String name(String information) {
		String first = information.strip().lines().findFirst().orElse("").strip();
		int bracket = first.indexOf('(');
		if (bracket > 0) {
			first = first.substring(0, bracket).strip();
		}
		return NAME.matcher(first).matches() ? first : "";
	}

	/** The documentation of the running Python in the browser view, else the web documentation. */
	public static void helpBrowser(String name) {
		if (name.isEmpty()) {
			return;
		}
		Job job = new Job("Python help " + name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				Function<String, String> help = PythonEditorSupport.helpHtml;
				String file = null;
				try {
					file = help != null ? help.apply(name) : null;
				} catch (RuntimeException e) {
					/* Not available */
				}
				openBrowser(file != null && !file.isEmpty() ? new java.io.File(file).toURI().toString() : webUrl(name));
				return Status.OK_STATUS;
			}
		};
		job.setSystem(true);
		job.schedule();
	}

	/** The documentation on the web: the site of the package with its search, else a web search. */
	public static String webUrl(String name) {
		String query = URLEncoder.encode(name, StandardCharsets.UTF_8);
		String top = name.contains(".") ? name.substring(0, name.indexOf('.')) : "builtins";
		if (SITES.containsKey(top)) {
			return SITES.get(top) + query;
		}
		if (STANDARD.contains(top)) {
			return "https://docs.python.org/3/search.html?q=" + query;
		}
		return "https://duckduckgo.com/?q=" + URLEncoder.encode("python " + name, StandardCharsets.UTF_8);
	}

	/** Opens a URL in the browser view of Bio7. */
	public static void openBrowser(String url) {
		Display.getDefault().asyncExec(() -> {
			try {
				IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
				IWorkbenchPage page = window == null ? null : window.getActivePage();
				if (page == null) {
					return;
				}
				IViewPart view = page.showView(BROWSER_VIEW, null, IWorkbenchPage.VIEW_VISIBLE);
				page.bringToTop(view);
				view.getClass().getMethod("setLocation", String.class).invoke(view, url);
			} catch (Exception e) {
				System.err.println("The browser view could not be opened: " + e.getMessage());
			}
		});
	}
}
