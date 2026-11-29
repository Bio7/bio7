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
package com.eco.bio7.util;

import java.io.File;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.jface.text.AbstractInformationControl;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IInformationControlCreator;
import org.eclipse.jface.text.IInformationControlExtension2;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;

/**
 * The hover of a path in a string of an editor (see PathHover): the path, the
 * resolved file and whether it exists, and the actions: a file dialog and a
 * directory dialog (the chosen path replaces the string, with / as separator for
 * R and Python on all systems) and opening the file (an editor of Bio7) or the
 * directory (the file manager of the system).
 */
public class PathInformationControl extends AbstractInformationControl implements IInformationControlExtension2 {

	private Composite content;
	private PathHover.PathString input;

	/** The hover (the links work after moving the mouse into it, or F2). */
	public PathInformationControl(Shell parent) {
		super(parent, "Move the mouse here or press F2 for the actions");
		create();
	}

	private PathInformationControl(Shell parent, boolean sticky) {
		super(parent, sticky);
		create();
	}

	@Override
	protected void createContent(Composite parent) {
		content = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 8;
		layout.marginHeight = 6;
		content.setLayout(layout);
		content.setForeground(parent.getForeground());
		content.setBackground(parent.getBackground());
	}

	@Override
	public void setInput(Object value) {
		input = value instanceof PathHover.PathString p ? p : null;
		for (Control c : content.getChildren()) {
			c.dispose();
		}
		if (input != null) {
			render(content, input, this::dispose);
		}
	}

	/**
	 * The display of a path in a composite with a grid layout of 2 columns (also
	 * used by other hovers): the icon, the path with its status and the links of
	 * the actions.
	 *
	 * @param content the composite (its foreground and background are used)
	 * @param p       the path
	 * @param close   closes the hover before an action
	 */
	public static void render(Composite content, PathHover.PathString p, Runnable close) {
		File f = p.file();
		boolean dir = f != null && f.isDirectory(), exists = f != null && f.exists();
		Label icon = new Label(content, SWT.NONE);
		icon.setImage(PlatformUI.getWorkbench().getSharedImages().getImage(dir ? ISharedImages.IMG_OBJ_FOLDER : ISharedImages.IMG_OBJ_FILE));
		Label text = new Label(content, SWT.NONE);
		String status;
		if (!exists) {
			status = "not found";
		} else if (dir) {
			String[] entries = f.list();
			status = "directory, " + (entries == null ? 0 : entries.length) + " entries";
		} else {
			status = "file, " + size(f.length());
		}
		text.setText(p.text() + (f != null && !f.getPath().equals(p.text()) ? "\n" + f.getPath() : "") + "\n" + status);
		Composite links = new Composite(content, SWT.NONE);
		RowLayout row = new RowLayout();
		row.spacing = 14;
		row.marginLeft = row.marginRight = row.marginTop = 0;
		links.setLayout(row);
		links.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
		link(links, "Choose a File...", "A file dialog: the chosen file replaces the path", close, () -> chooseFile(p));
		link(links, "Choose a Directory...", "A directory dialog: the chosen directory replaces the path", close, () -> chooseDirectory(p));
		if (exists) {
			link(links, "Open", dir ? "Open the directory in the file manager" : "Open the file in Bio7", close, () -> open(f));
		}
		for (Composite c : new Composite[] { content, links }) {
			for (Control child : c.getChildren()) {
				child.setForeground(content.getForeground());
				child.setBackground(content.getBackground());
			}
		}
		content.layout(true, true);
	}

	private static void link(Composite parent, String label, String tooltip, Runnable close, Runnable action) {
		Link link = new Link(parent, SWT.NONE);
		link.setText("<a>" + label + "</a>");
		link.setToolTipText(tooltip);
		link.addListener(SWT.Selection, _ -> {
			org.eclipse.swt.widgets.Display display = link.getDisplay();
			close.run();
			runActivated(display, action);
		});
	}

	/**
	 * Runs an action of a hover (e.g., opens a dialog) after the click and with the
	 * workbench window active: a dialog opened from the closing hover would not be
	 * the active window (macOS: its first click would only activate it).
	 *
	 * @param display the display
	 * @param action  the action
	 */
	public static void runActivated(org.eclipse.swt.widgets.Display display, Runnable action) {
		display.asyncExec(() -> {
			org.eclipse.ui.IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			if (window != null && !window.getShell().isDisposed()) {
				window.getShell().forceActive();
			}
			action.run();
		});
	}

	private static String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " bytes";
		}
		if (bytes < 1024 * 1024) {
			return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
		}
		return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
	}

	/* The folder for the dialogs: the path, its existing parent or the home folder */
	private static String folder(File f) {
		File d = f;
		while (d != null && !d.isDirectory()) {
			d = d.getParentFile();
		}
		return d != null ? d.getPath() : System.getProperty("user.home");
	}

	private static Shell shell() {
		return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
	}

	private static void chooseFile(PathHover.PathString p) {
		FileDialog dialog = new FileDialog(shell(), SWT.OPEN);
		dialog.setText("Choose a File");
		dialog.setFilterPath(folder(p.file()));
		if (p.file() != null && p.file().isFile()) {
			dialog.setFileName(p.file().getName());
		}
		String chosen = dialog.open();
		if (chosen != null) {
			replace(p, chosen);
		}
	}

	private static void chooseDirectory(PathHover.PathString p) {
		DirectoryDialog dialog = new DirectoryDialog(shell(), SWT.OPEN);
		dialog.setText("Choose a Directory");
		dialog.setFilterPath(folder(p.file()));
		String chosen = dialog.open();
		if (chosen != null) {
			replace(p, chosen);
		}
	}

	/* The chosen path (with / for R and Python) replaces the path if it is still in the document */
	private static void replace(PathHover.PathString p, String chosen) {
		String value = chosen.replace('\\', '/');
		try {
			if (p.document().get(p.offset(), p.length()).equals(p.text())) {
				p.document().replace(p.offset(), p.length(), value);
			}
		} catch (BadLocationException e) {
			/* The document has changed */
		}
	}

	private static void open(File f) {
		if (f.isDirectory()) {
			Program.launch(f.getPath());
			return;
		}
		try {
			IDE.openEditorOnFileStore(PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage(), EFS.getLocalFileSystem().getStore(f.toURI()));
		} catch (Exception e) {
			Program.launch(f.getPath());
		}
	}

	@Override
	public IInformationControlCreator getInformationPresenterControlCreator() {
		return parent -> new PathInformationControl(parent, true);
	}

	@Override
	public void setInformation(String information) {
		/* Only the input of the path */
	}

	@Override
	public boolean hasContents() {
		return input != null;
	}

	@Override
	public Point computeSizeHint() {
		Point size = getShell().computeSize(SWT.DEFAULT, SWT.DEFAULT, true);
		return new Point(Math.min(size.x, 720), size.y);
	}
}
