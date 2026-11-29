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

import org.eclipse.ui.PartInitException;

import com.eco.bio7.rbridge.RHelpBrowser;
import com.eco.bio7.snippets.SnippetsView;

/**
 * The R Snippets view: the R recipes (r_recipes.tsv and the own recipes) as a
 * table with categories and a search; a recipe goes into the R-Shell (double
 * click), the editor or runs in the R-Shell; the reference card of the recipes.
 */
public class RTemplatesView extends SnippetsView {

	public static final String ID = "com.eco.bio7.rbridge.views.RTemplatesView"; //$NON-NLS-1$

	@Override
	protected String language() {
		return "r";
	}

	@Override
	protected String languageName() {
		return "R";
	}

	/* The R-Shell (opened if necessary) */
	private RShellView shell() {
		RShellView shell = RShellView.getInstance();
		if (shell == null) {
			try {
				getSite().getPage().showView("com.eco.bio7.RShell");
			} catch (PartInitException e) {
				return null;
			}
			shell = RShellView.getInstance();
		}
		return shell;
	}

	@Override
	protected void toShell(String code) {
		RShellView shell = shell();
		if (shell != null) {
			shell.setCode(oneLine(code));
		}
	}

	@Override
	protected void runInShell(String code) {
		RShellView shell = shell();
		if (shell != null) {
			shell.evaluate(oneLine(code));
		}
	}

	/*
	 * A recipe of several lines (e.g., a loop) for the input of the R-Shell (one
	 * line, ';' separates the expressions): sourced from a temporary script with
	 * echo (the code is printed with its output)
	 */
	private static String oneLine(String code) {
		if (!code.contains("\n")) {
			return code;
		}
		String file = script(code, ".R");
		return file == null ? code.replace("\n", " ") : "source(\"" + file + "\", echo = TRUE, max.deparse.length = Inf)";
	}

	@Override
	protected void help(String function) {
		RHelpBrowser.open(function);
	}
}
