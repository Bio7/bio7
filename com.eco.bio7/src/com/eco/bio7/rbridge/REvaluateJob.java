/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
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

import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;

import com.eco.bio7.rbridge.views.RShellView;
import com.eco.bio7.rcp.StartBio7Utils;
import com.eco.bio7.rffm.RException;
import com.eco.bio7.rffm.RTypeException;

public class REvaluateJob extends WorkspaceJob {

	private String toprint;

	/* Evaluates R expressions from the console of Bio7 ! */
	public REvaluateJob(String toprint) {
		super("Job");
		this.toprint = toprint;

	}

	public IStatus runInWorkspace(IProgressMonitor monitor) {
		monitor.beginTask("Evaluate Expression", IProgressMonitor.UNKNOWN);

		String out = null;
		try {
			out = RBridge.getBackend().eval(RTools.shellExpression(toprint)).firstString();

		} catch (RTypeException e) {

			e.printStackTrace();
		} catch (RException e) {
			System.out.println("Error : " + e.getMessage());
		}
		RTools.setRout(out);

		/* Avoid the printing of an empty object - 'NULL'! */
		if (out != null && out.equals("NULL") == false && !out.isEmpty()) {
			StartBio7Utils.getConsoleInstance().cons.println(out);
			/* Send also the output to the R console view! */
			if (RShellView.isConsoleExpanded()) {

				RShellView.setTextConsole(out);

			}
		}

		out = null;
		return Status.OK_STATUS;
	}

}
