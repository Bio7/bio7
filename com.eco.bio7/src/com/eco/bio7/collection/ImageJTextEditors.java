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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IEncodedStorage;
import org.eclipse.core.resources.IStorage;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.IStorageEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

import ij.text.TextPanel;
import ij.text.TextWindow;
import ij.text.TextWindowViewProvider;

/**
 * Displays the text windows of ImageJ which are neither tables nor the Log
 * (e.g., text files, Info, the windows of print("[title]", ...)) in read only
 * text editors instead of in windows (option of the Bio7 ImageJ preferences).
 * The windows of ImageJ stay hidden and keep the text: the editor shows it
 * (updated when ImageJ changes it), closing the editor closes the window and
 * closing the window closes the editor. Used by {@link ImageJTextWindows}.
 */
final class ImageJTextEditors implements TextWindowViewProvider {

	private static final String EDITOR_ID = "org.eclipse.ui.DefaultTextEditor";

	private final Display display;
	/* The editors of the windows (only in the user interface thread) */
	private final Map<TextWindow, IEditorPart> editors = new HashMap<TextWindow, IEditorPart>();
	private final Set<IWorkbenchPage> listenedPages = new HashSet<IWorkbenchPage>();
	/* The windows with changes not shown yet (any thread) */
	private final Set<TextWindow> changed = ConcurrentHashMap.newKeySet();
	private final AtomicBoolean updateScheduled = new AtomicBoolean();
	/* An editor closed by ImageJ (the window is closed already) */
	private boolean closingFromImageJ;

	ImageJTextEditors(Display display) {
		this.display = display;
	}

	/* ---------------------- TextWindowViewProvider ----------------------- */

	@Override
	public boolean accepts(TextWindow win) {
		return true;
	}

	@Override
	public void show(TextWindow win) {
		inUiThread(() -> {
			IEditorPart editor = editors.get(win);
			IWorkbenchPage page = page();
			if (page == null || win.isClosed()) {
				return;
			}
			if (editor != null && page.findEditor(editor.getEditorInput()) == editor) {
				page.activate(editor);
				return;
			}
			try {
				listen(page);
				editor = page.openEditor(new TextInput(win), EDITOR_ID, true);
				editors.put(win, editor);
			} catch (PartInitException e) {
				e.printStackTrace();
			}
		});
	}

	@Override
	public void changed(TextWindow win) {
		changed.add(win);
		if (display.isDisposed() || !updateScheduled.compareAndSet(false, true)) {
			return;
		}
		/* One update for many changes (e.g., a macro which prints in a loop) */
		display.asyncExec(() -> {
			updateScheduled.set(false);
			List<TextWindow> windows = new ArrayList<TextWindow>(changed);
			changed.removeAll(windows);
			for (TextWindow w : windows) {
				if (editors.get(w) instanceof ITextEditor editor) {
					try {
						/* The text again from the window (see TextInput) */
						editor.getDocumentProvider().resetDocument(editor.getEditorInput());
					} catch (CoreException | RuntimeException e) {
						e.printStackTrace();
					}
				}
			}
		});
	}

	@Override
	public void selectionChanged(TextWindow win) {
	}

	@Override
	public void closed(TextWindow win) {
		changed.remove(win);
		inUiThread(() -> {
			IEditorPart editor = editors.remove(win);
			if (editor == null) {
				return;
			}
			IWorkbenchPage page = editor.getSite().getPage();
			closingFromImageJ = true;
			try {
				page.closeEditor(editor, false);
			} finally {
				closingFromImageJ = false;
			}
		});
	}

	/* ------------------------------ Editors ------------------------------ */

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

	private static IWorkbenchPage page() {
		IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0) {
			window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
		}
		return window != null ? window.getActivePage() : null;
	}

	/* A closed editor closes its window */
	private void listen(IWorkbenchPage page) {
		if (!listenedPages.add(page)) {
			return;
		}
		page.addPartListener(new IPartListener2() {
			@Override
			public void partClosed(IWorkbenchPartReference ref) {
				if (closingFromImageJ) {
					return;
				}
				Object part = ref.getPart(false);
				for (Map.Entry<TextWindow, IEditorPart> e : new ArrayList<Map.Entry<TextWindow, IEditorPart>>(editors.entrySet())) {
					if (e.getValue() == part) {
						TextWindow win = e.getKey();
						editors.remove(win);
						display.asyncExec(() -> {
							if (!win.isClosed()) {
								win.close();
							}
						});
						return;
					}
				}
			}
		});
	}

	/* The text of a window as the input of an editor (read only, not saved) */
	private static final class TextInput implements IStorageEditorInput {

		private final TextWindow win;

		TextInput(TextWindow win) {
			this.win = win;
		}

		@Override
		public IStorage getStorage() {
			return new IEncodedStorage() {
				@Override
				public InputStream getContents() {
					TextPanel tp = win.getTextPanel();
					String text = tp != null ? tp.getText() : "";
					return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
				}

				@Override
				public String getCharset() {
					return StandardCharsets.UTF_8.name();
				}

				@Override
				public IPath getFullPath() {
					return null;
				}

				@Override
				public String getName() {
					return win.getTitle();
				}

				@Override
				public boolean isReadOnly() {
					return true;
				}

				@Override
				public <T> T getAdapter(Class<T> adapter) {
					return null;
				}
			};
		}

		@Override
		public boolean exists() {
			return false; // not in the list of recent editors
		}

		@Override
		public ImageDescriptor getImageDescriptor() {
			return null;
		}

		@Override
		public String getName() {
			return win.getTitle();
		}

		@Override
		public IPersistableElement getPersistable() {
			return null;
		}

		@Override
		public String getToolTipText() {
			return "ImageJ: " + win.getTitle();
		}

		@Override
		public <T> T getAdapter(Class<T> adapter) {
			return null;
		}
	}
}
