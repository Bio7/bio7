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

import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IPerspectiveDescriptor;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PerspectiveAdapter;

/**
 * Hides the editor area of the ImageJ Edit perspective while no editor is open
 * (the ImageJ-Canvas below it gets the space) and shows it when an editor is
 * opened.
 */
public final class EditorAreaAutoHide {

	private static final String PERSPECTIVE = "com.eco.bio7.ijmacro.editor.perspectives.ImageJEditPerspective";

	private EditorAreaAutoHide() {
	}

	/** Installs the listeners on the window (in the UI thread, once). */
	public static void install(IWorkbenchWindow window) {
		if (window == null) {
			return;
		}
		window.addPerspectiveListener(new PerspectiveAdapter() {
			@Override
			public void perspectiveActivated(IWorkbenchPage page, IPerspectiveDescriptor perspective) {
				later(page);
			}

			@Override
			public void perspectiveChanged(IWorkbenchPage page, IPerspectiveDescriptor perspective, String changeId) {
				/* After a reset the area is visible again (layout of the perspective) */
				if (IWorkbenchPage.CHANGE_RESET_COMPLETE.equals(changeId)) {
					later(page);
				}
			}
		});
		IWorkbenchPage page = window.getActivePage();
		if (page != null) {
			page.addPartListener(new IPartListener2() {
				@Override
				public void partOpened(IWorkbenchPartReference ref) {
					if (ref instanceof IEditorReference) {
						later(page);
					}
				}

				@Override
				public void partClosed(IWorkbenchPartReference ref) {
					if (ref instanceof IEditorReference) {
						later(page);
					}
				}
			});
			later(page);
		}
	}

	/* After the change (a closed editor is still a reference while it is closed) */
	private static void later(IWorkbenchPage page) {
		if (page == null || page.getWorkbenchWindow() == null || page.getWorkbenchWindow().getShell() == null) {
			return;
		}
		page.getWorkbenchWindow().getShell().getDisplay().asyncExec(() -> update(page));
	}

	private static void update(IWorkbenchPage page) {
		if (page.getWorkbenchWindow().getShell() == null || page.getWorkbenchWindow().getShell().isDisposed()) {
			return;
		}
		IPerspectiveDescriptor perspective = page.getPerspective();
		if (perspective == null || !PERSPECTIVE.equals(perspective.getId())) {
			return;
		}
		boolean editors = page.getEditorReferences().length > 0;
		if (page.isEditorAreaVisible() != editors) {
			page.setEditorAreaVisible(editors);
		}
	}
}
