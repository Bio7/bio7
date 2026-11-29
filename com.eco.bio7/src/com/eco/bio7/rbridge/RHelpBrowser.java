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
package com.eco.bio7.rbridge;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Display;

import com.eco.bio7.collection.BrowserUtil;
import com.eco.bio7.rbridge.backend.RBackend;

/**
 * The help of an R function in the browser view (the HTML help of R with the CSS
 * of the theme) and on the web (rdocumentation.org), e.g., for the help actions
 * of the code completion of the R-Shell.
 */
public final class RHelpBrowser {

	private RHelpBrowser() {
	}

	/** The HTML help of R for a name (e.g., "mean") in the browser view. */
	public static void open(String name) {
		if (name == null || !name.matches("[A-Za-z._][A-Za-z0-9._]*")) {
			return;
		}
		Job job = new Job("R help " + name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				RBackend c = RBridge.getBackend();
				if (c == null || RState.isBusy()) {
					/* R not running or busy: the documentation on the web */
					openWeb(name);
					return Status.OK_STATUS;
				}
				RState.setBusy(true);
				String file = null;
				try {
					c.eval("try(.bio7TempHtmlHelpFile <- paste(tempfile(), \".html\", sep=\"\"))");
					String css = com.eco.bio7.util.HtmlTheme.getCssPath();
					String topic = "`" + name + "`";
					if (css != null) {
						c.assign(".pathcss", css);
						c.eval("try(tools::Rd2HTML(utils:::.getHelpFile(?" + topic
								+ "),.bio7TempHtmlHelpFile,package=\"tools\", stages=c(\"install\", \"render\"),stylesheet = .pathcss))");
					} else {
						c.eval("try(tools::Rd2HTML(utils:::.getHelpFile(?" + topic + "),.bio7TempHtmlHelpFile,package=\"tools\", stages=c(\"install\", \"render\")))");
					}
					file = c.eval("try(.bio7TempHtmlHelpFile)").firstString();
				} catch (Exception e) {
					file = null;
				} finally {
					RState.setBusy(false);
				}
				String url = file != null && new java.io.File(file).isFile() ? ("file:///" + file).replace("\\", "/") : webUrl(name);
				Display.getDefault().asyncExec(() -> BrowserUtil.setLocation(url));
				return Status.OK_STATUS;
			}
		};
		job.setSystem(true);
		job.schedule();
	}

	/** The documentation of a name on the web (the search of rdocumentation.org). */
	public static String webUrl(String name) {
		return "https://www.rdocumentation.org/search?q=" + URLEncoder.encode(name, StandardCharsets.UTF_8);
	}

	/** The documentation of a name on the web in the browser view. */
	public static void openWeb(String name) {
		Display.getDefault().asyncExec(() -> BrowserUtil.setLocation(webUrl(name)));
	}
}
