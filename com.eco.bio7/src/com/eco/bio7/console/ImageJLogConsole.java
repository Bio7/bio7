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
package com.eco.bio7.console;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITypedRegion;
import org.eclipse.jface.text.TypedRegion;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsole;
import org.eclipse.ui.console.IConsoleDocumentPartitioner;
import org.eclipse.ui.console.IConsoleManager;
import org.eclipse.ui.console.IConsoleView;
import org.eclipse.ui.console.TextConsole;
import org.eclipse.ui.console.TextConsolePage;
import org.eclipse.ui.console.TextConsoleViewer;
import org.eclipse.ui.part.IPageBookViewPage;

import ij.IJ;
import ij.text.TextPanel;
import ij.text.TextWindow;
import ij.text.TextWindowViewProvider;

/**
 * Displays the Log of ImageJ in the page "ImageJ Log" of the Console view
 * instead of in a window (option of the Bio7 ImageJ preferences). The Log
 * window stays hidden and keeps the text: the page shows its lines (also lines
 * replaced with "\\Update:"), Clear of the Console view clears the Log, and
 * closing the Log (e.g., print("\\Close")) removes the page. The exceptions of
 * ImageJ (otherwise displayed in an "Exception" window) are written to the Log
 * and to the error log of Bio7. Used by com.eco.bio7.collection.ImageJTextWindows.
 */
public final class ImageJLogConsole implements TextWindowViewProvider {

	private static final String TITLE = "ImageJ Log";

	private final Display display;
	/* The page of the Log (only in the user interface thread) */
	private LogPage page;
	private String[] shown = new String[0];
	private volatile TextWindow logWindow;
	private final AtomicBoolean updateScheduled = new AtomicBoolean();

	public ImageJLogConsole(Display display) {
		this.display = display;
	}

	/* ---------------------- TextWindowViewProvider ----------------------- */

	@Override
	public boolean accepts(TextWindow win) {
		return true;
	}

	@Override
	public void show(TextWindow win) {
		if (isException(win)) {
			/* After the Exception window is created: its text is moved into the Log */
			display.asyncExec(() -> moveException(win));
			return;
		}
		logWindow = win;
		inUiThread(() -> {
			update();
			if (page != null && !showBelowCanvas()) {
				ConsolePlugin.getDefault().getConsoleManager().showConsoleView(page);
			}
		});
	}

	/** The secondary id of the Console view of the Log below the ImageJ-Canvas (ImageJ Edit perspective). */
	public static final String LOG_VIEW_SECONDARY_ID = "imagej.log";
	private static final String EDIT_PERSPECTIVE = "com.eco.bio7.ijmacro.editor.perspectives.ImageJEditPerspective";

	/*
	 * In the ImageJ Edit perspective the Log opens in its own Console view (pinned
	 * to the Log) below the ImageJ-Canvas. False in other perspectives.
	 */
	private boolean showBelowCanvas() {
		org.eclipse.ui.IWorkbenchWindow window = org.eclipse.ui.PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		org.eclipse.ui.IWorkbenchPage workbenchPage = window == null ? null : window.getActivePage();
		if (workbenchPage == null || workbenchPage.getPerspective() == null || !EDIT_PERSPECTIVE.equals(workbenchPage.getPerspective().getId())) {
			return false;
		}
		try {
			org.eclipse.ui.IViewPart view = workbenchPage.showView(org.eclipse.ui.console.IConsoleConstants.ID_CONSOLE_VIEW, LOG_VIEW_SECONDARY_ID, org.eclipse.ui.IWorkbenchPage.VIEW_VISIBLE);
			if (view instanceof IConsoleView consoleView) {
				workbenchPage.bringToTop(view);
				/* A new Console view adds its pages later (asynchronous) */
				LogPage logPage = page;
				display.asyncExec(() -> {
					if (logPage != null && view.getSite().getPage().findViewReference(org.eclipse.ui.console.IConsoleConstants.ID_CONSOLE_VIEW, LOG_VIEW_SECONDARY_ID) != null) {
						consoleView.setPinned(false);
						consoleView.display(logPage);
						consoleView.setPinned(true);
					}
				});
				return true;
			}
		} catch (org.eclipse.ui.PartInitException e) {
			e.printStackTrace();
		}
		return false;
	}

	@Override
	public void changed(TextWindow win) {
		if (win != logWindow || display.isDisposed() || !updateScheduled.compareAndSet(false, true)) {
			return;
		}
		/* One update for many lines (e.g., a macro which prints in a loop) */
		display.asyncExec(() -> {
			updateScheduled.set(false);
			update();
		});
	}

	@Override
	public void selectionChanged(TextWindow win) {
	}

	@Override
	public void closed(TextWindow win) {
		if (win != logWindow) {
			return;
		}
		logWindow = null;
		inUiThread(this::removePage);
	}

	/* ------------------------------- Page -------------------------------- */

	private static boolean isException(TextWindow win) {
		return "Exception".equals(win.getTitle());
	}

	private void inUiThread(Runnable r) {
		if (display.isDisposed()) {
			return;
		}
		if (Display.getCurrent() == display) {
			r.run();
		} else {
			display.asyncExec(r);
		}
	}

	/* Writes the text of an Exception window to the Log and the error log, then closes the window */
	private void moveException(TextWindow win) {
		if (win.isClosed()) {
			return;
		}
		TextPanel tp = win.getTextPanel();
		String text = tp != null ? tp.getText() : "";
		win.close();
		if (text.isBlank()) {
			return;
		}
		IJ.log("\n" + text.stripTrailing());
		try {
			Platform.getLog(ImageJLogConsole.class).log(new Status(IStatus.ERROR, "com.eco.bio7", "ImageJ exception:\n" + text));
		} catch (RuntimeException e) {
			/* Without the error log the exception is in the Log only */
		}
	}

	/* Shows the lines of the Log in the page (only the lines from the first changed line are replaced) */
	private void update() {
		TextWindow win = logWindow;
		if (win == null || win.isClosed()) {
			return;
		}
		TextPanel tp = win.getTextPanel();
		if (tp == null) {
			return;
		}
		if (page == null) {
			page = new LogPage();
			ConsolePlugin.getDefault().getConsoleManager().addConsoles(new IConsole[] { page });
			shown = new String[0];
		}
		int n = tp.getLineCount();
		String[] lines = new String[n];
		for (int i = 0; i < n; i++) {
			try {
				lines[i] = tp.getLine(i);
			} catch (RuntimeException e) {
				/* Lines removed meanwhile (another thread): the next update shows them */
				lines = Arrays.copyOf(lines, i);
				n = i;
				break;
			}
		}
		int first = 0;
		int common = Math.min(n, shown.length);
		while (first < common && lines[first].equals(shown[first])) {
			first++;
		}
		if (first == n && n == shown.length) {
			return;
		}
		IDocument doc = page.getDocument();
		try {
			String tail = String.join("\n", Arrays.asList(lines).subList(first, n));
			int length = doc.getLength();
			if (first == 0) {
				doc.replace(0, length, tail);
			} else {
				/* From the end of the last unchanged line (its line break included) */
				int offset = first < shown.length ? doc.getLineOffset(first) - 1 : length;
				doc.replace(offset, length - offset, n > first ? "\n" + tail : "");
			}
			shown = lines;
		} catch (BadLocationException e) {
			/* The page does not match: all lines again */
			doc.set(String.join("\n", lines));
			shown = lines;
		}
		page.revealEnd();
	}

	private void removePage() {
		if (page != null) {
			IConsoleManager manager = ConsolePlugin.getDefault().getConsoleManager();
			manager.removeConsoles(new IConsole[] { page });
			page = null;
		}
		shown = new String[0];
	}

	/* The page of the Console view: read only, Clear clears the Log of ImageJ */
	private static final class LogPage extends TextConsole {

		private Partitioner partitioner;

		LogPage() {
			super(TITLE, "com.eco.bio7.imagej.log", null, true);
			getDocument().setDocumentPartitioner(getPartitioner());
			getPartitioner().connect(getDocument());
		}

		@Override
		protected IConsoleDocumentPartitioner getPartitioner() {
			if (partitioner == null) {
				partitioner = new Partitioner();
			}
			return partitioner;
		}

		@Override
		public void clearConsole() {
			IJ.log("\\Clear");
		}

		/* The viewers of the page (one for each Console view) and their views */
		private final Map<TextConsoleViewer, IConsoleView> viewers = new ConcurrentHashMap<TextConsoleViewer, IConsoleView>();

		@Override
		public IPageBookViewPage createPage(IConsoleView view) {
			return new TextConsolePage(this, view) {
				@Override
				protected TextConsoleViewer createViewer(Composite parent) {
					TextConsoleViewer viewer = super.createViewer(parent);
					viewers.put(viewer, view);
					viewer.getTextWidget().addDisposeListener(_ -> viewers.remove(viewer));
					/* A new viewer (created later by the Console view) shows the last line when it has its size */
					org.eclipse.swt.custom.StyledText text = viewer.getTextWidget();
					text.addListener(org.eclipse.swt.SWT.Resize, new org.eclipse.swt.widgets.Listener() {
						@Override
						public void handleEvent(org.eclipse.swt.widgets.Event event) {
							if (text.getClientArea().height > 0) {
								text.removeListener(org.eclipse.swt.SWT.Resize, this);
								text.getDisplay().asyncExec(LogPage.this::revealEnd);
							}
						}
					});
					return viewer;
				}
			};
		}

		/* The last line is shown (as in the Log window), not with the Scroll Lock of the Console view */
		void revealEnd() {
			int length = getDocument().getLength();
			viewers.forEach((viewer, view) -> {
				if (!view.getScrollLock() && viewer.getTextWidget() != null && !viewer.getTextWidget().isDisposed()) {
					viewer.revealRange(length, 0);
				}
			});
		}
	}

	/* One partition, read only, no styles */
	private static final class Partitioner implements IConsoleDocumentPartitioner {

		private IDocument document;

		@Override
		public boolean isReadOnly(int offset) {
			return true;
		}

		@Override
		public StyleRange[] getStyleRanges(int offset, int length) {
			return new StyleRange[0];
		}

		@Override
		public void connect(IDocument document) {
			this.document = document;
		}

		@Override
		public void disconnect() {
			document = null;
		}

		@Override
		public void documentAboutToBeChanged(DocumentEvent event) {
		}

		@Override
		public boolean documentChanged(DocumentEvent event) {
			return false;
		}

		@Override
		public String[] getLegalContentTypes() {
			return new String[] { IDocument.DEFAULT_CONTENT_TYPE };
		}

		@Override
		public String getContentType(int offset) {
			return IDocument.DEFAULT_CONTENT_TYPE;
		}

		@Override
		public ITypedRegion[] computePartitioning(int offset, int length) {
			return new ITypedRegion[] { new TypedRegion(offset, length, IDocument.DEFAULT_CONTENT_TYPE) };
		}

		@Override
		public ITypedRegion getPartition(int offset) {
			return new TypedRegion(0, document != null ? document.getLength() : 0, IDocument.DEFAULT_CONTENT_TYPE);
		}
	}
}
