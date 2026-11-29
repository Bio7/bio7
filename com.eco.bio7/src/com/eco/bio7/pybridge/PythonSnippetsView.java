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
package com.eco.bio7.pybridge;

import org.eclipse.ui.PartInitException;

import com.eco.bio7.snippets.SnippetsView;

/**
 * The Python Snippets view: the Python recipes (python_recipes.tsv and the own
 * recipes) as a table with categories and a search; a recipe goes into the
 * Python-Shell (double click), the editor or runs in the Python-Shell; the
 * reference card of the recipes.
 */
public class PythonSnippetsView extends SnippetsView {

	public static final String ID = "com.eco.bio7.pybridge.PythonSnippetsView"; //$NON-NLS-1$

	@Override
	protected String language() {
		return "python";
	}

	@Override
	protected String languageName() {
		return "Python";
	}

	/* The Python-Shell (opened if necessary) */
	private PythonShellView shell() {
		try {
			return getSite().getPage().findView(PythonShellView.ID) instanceof PythonShellView v ? v
					: (PythonShellView) getSite().getPage().showView(PythonShellView.ID);
		} catch (PartInitException | ClassCastException e) {
			return null;
		}
	}

	@Override
	protected void toShell(String code) {
		PythonShellView shell = shell();
		if (shell != null) {
			shell.setCode(oneLine(code));
		}
	}

	@Override
	protected void runInShell(String code) {
		PythonShellView shell = shell();
		if (shell != null) {
			shell.evaluate(oneLine(code));
		}
	}

	/*
	 * A recipe of several lines (e.g., a loop) for the input of the Python-Shell
	 * (one line): executed from a temporary script in the namespace of the shell
	 */
	private static String oneLine(String code) {
		if (!code.contains("\n")) {
			return code;
		}
		String file = script(code, ".py");
		return file == null ? code : "exec(open(r\"" + file + "\", encoding=\"utf-8\").read())";
	}

	@Override
	protected void help(String function) {
		com.eco.bio7.pythonedit.analysis.PythonDocInformationControl.helpBrowser(function);
	}

	/* The help of Python: the module function (e.g., np.mean, stats.ttest_ind) with its module */
	@Override
	protected String helpName(String command) {
		/* The first call which is not a plain helper (e.g., print(x) shows the help of print only if alone) */
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("([A-Za-z_][\\w.]*)\\s*\\(").matcher(command);
		String first = null;
		while (m.find()) {
			String name = m.group(1);
			if (first == null) {
				first = name;
			}
			if (!java.util.List.of("print", "list", "len", "open", "range").contains(name)) {
				return expand(name);
			}
		}
		return first != null ? expand(first) : super.helpName(command);
	}

	/* The usual aliases of the recipes (np, pd, plt, st, sp) as their modules */
	private static String expand(String name) {
		return name.replaceFirst("^np\\.", "numpy.").replaceFirst("^pd\\.", "pandas.").replaceFirst("^plt\\.", "matplotlib.pyplot.")
				.replaceFirst("^st\\.", "statistics.").replaceFirst("^sp\\.", "sympy.").replaceFirst("^stats\\.", "scipy.stats.")
				.replaceFirst("^ndimage\\.", "scipy.ndimage.").replaceFirst("^integrate\\.", "scipy.integrate.")
				.replaceFirst("^optimize\\.", "scipy.optimize.").replaceFirst("^gpd\\.", "geopandas.").replaceFirst("^smf\\.", "statsmodels.formula.api.");
	}
}
