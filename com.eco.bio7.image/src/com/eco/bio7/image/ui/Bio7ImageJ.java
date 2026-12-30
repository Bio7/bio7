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
package com.eco.bio7.image.ui;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.Bundle;

import com.eco.bio7.ImageJPluginActions.ImageJWindowAction;
import com.eco.bio7.compile.JavaVersions;

import ij.IJ;
import ij.ImageJ;
import ij.ImageListener;
import ij.ImagePlus;
import ij.Menus;
import ij.Prefs;
import ij.gui.ImageWindow;
import ij.swt.CodeEditors;
import ij.swt.ImageJHost;

/**
 * Embeds SWTImageJ in Bio7. Image windows are created inside a holder composite
 * which is displayed in a tab of the ImageJ-Canvas view ({@link CanvasView}) or
 * in a detached view ({@link CustomDetachedImageJView}). The holder composite is
 * the editor parent of the image (see {@link ImagePlus#getEditorParent()}) and
 * is moved, not recreated, when an image is detached.
 *
 * @author M. Austenfeld
 */
public class Bio7ImageJ implements ImageJHost, ImageListener {

	private static Bio7ImageJ instance;

	/* See ij.plugin.Compiler! */
	private static final String COMPILER_TARGET_KEY = "javac.target";

	/* The targets of older Bio7 versions (replaced by the target of JavaVersions)! */
	private static final int[] OLD_DEFAULT_TARGETS = { 8, 25 };

	/*
	 * The status line is updated at most every 100 ms. Fast loops (e.g.,
	 * animations) update the image and the status for every frame!
	 */
	private static final int STATUS_INTERVAL = 100;
	private final AtomicReference<Supplier<String>> pendingStatus = new AtomicReference<>();
	private long lastStatusTime;

	private Bio7ImageJ() {
	}

	/**
	 * Installs ImageJ in Bio7 (host callbacks, plugins path, ImageJ instance). Can
	 * be called several times. Must be called in the SWT UI thread.
	 */
	public static synchronized void install() {
		if (instance != null) {
			return;
		}
		instance = new Bio7ImageJ();
		setPluginsDirectory();
		addBundlesToCompilerClassPath();
		IJ.setHost(instance);
		/* SWTImageJ tools (e.g., an assistant) can read and write the workbench editors! */
		CodeEditors.addProvider(new WorkbenchCodeEditors());
		ImagePlus.addImageListener(instance);
		/* F2 displays the current image in fullscreen mode (ESC closes it)! */
		Util.getDisplay().addFilter(SWT.KeyDown, Fullscreen.KEY_FILTER);
		if (IJ.getInstance() == null) {
			/* The ImageJ shell is never shown. Bio7 displays toolbar and menus! */
			new ImageJ(ImageJ.NO_SHOW);
		}
		/* The defaults of the image view in Bio7 (once: a choice of the options is kept) */
		applyViewDefaults();
		if (Util.isThemeBlack()) {
			/* Until the ImageJ-Toolbar view sets the colors of the theme! */
			setTextColors(new RGB(30, 30, 30), new RGB(220, 220, 220));
		}
		setCompilerTarget();
	}

	/*
	 * Smooth zoom and scrolling (trackpad, pinch) and the overview (navigator) for
	 * all zoomed-in images are on in Bio7, if they were never set in the ImageJ
	 * preferences (Edit > Options > Appearance, Image > Zoom > Navigator).
	 */
	private static void applyViewDefaults() {
		if (ij.Prefs.get(ij.gui.ImageCanvas.SMOOTH_ZOOM_KEY, null) == null) {
			ij.gui.ImageCanvas.smoothZoom = true;
			ij.Prefs.set(ij.gui.ImageCanvas.SMOOTH_ZOOM_KEY, true);
			ij.gui.ImageCanvas.installSmoothGestures();
		}
		if (ij.Prefs.get("canvas.navigator", null) == null) {
			ij.gui.ImageCanvas.setNavigatorMode(ij.gui.ImageCanvas.NAVIGATOR_ALL);
		}
	}

	/**
	 * Sets the background and text colors which SWTImageJ uses for the text
	 * windows (e.g., the Results table) and the progress bar, e.g., the colors of
	 * the Bio7 theme. Open text windows are painted again.
	 */
	public static void setTextColors(RGB background, RGB foreground) {
		/*
		 * A view without a text color of the theme has the system text color (e.g.,
		 * white in the dark mode of macOS with a light Bio7 theme)!
		 */
		if (Math.abs(luminance(background) - luminance(foreground)) < 100) {
			foreground = luminance(background) < 128 ? new RGB(230, 230, 230) : new RGB(0, 0, 0);
		}
		ij.swt.Color.backGround = new org.eclipse.swt.graphics.Color(background);
		ij.swt.Color.foreGround = new org.eclipse.swt.graphics.Color(foreground);
		for (Shell shell : Util.getDisplay().getShells()) {
			redrawTextPanels(shell);
		}
	}

	private static double luminance(RGB c) {
		return 0.299 * c.red + 0.587 * c.green + 0.114 * c.blue;
	}

	private static void redrawTextPanels(Composite parent) {
		for (Control child : parent.getChildren()) {
			/* The canvas of a text window (not public in SWTImageJ)! */
			if ("ij.text.TextCanvas".equals(child.getClass().getName())) {
				child.redraw();
			}
			if (child instanceof Composite) {
				redrawTextPanels((Composite) child);
			}
		}
	}

	/*
	 * SWTImageJ uses <plugins.dir>/plugins and <plugins.dir>/macros. The Bio7
	 * preferences store the plugins folder itself.
	 */
	private static void setPluginsDirectory() {
		if (System.getProperty("plugins.dir") != null) {
			return;
		}
		IPreferenceStore store = Activator.getDefault().getPreferenceStore();
		File plugins = new File(store.getString("PLUGINS_PATH"));
		if (plugins.isDirectory() && plugins.getParentFile() != null) {
			System.setProperty("plugins.dir", plugins.getParentFile().getAbsolutePath());
		} else {
			System.setProperty("plugins.dir", Util.getImageJPath());
		}
	}

	/*
	 * Plugins are compiled for the Java version of the bundled JDK by default
	 * (JavaVersions.IMAGEJ_COMPILER_TARGET, SWTImageJ uses Java 8). The
	 * preference must be set after ImageJ has loaded the preferences and before
	 * the compiler class is loaded. A target selected in "Compile and Run" options
	 * (other than an old default) is kept!
	 */
	private static void setCompilerTarget() {
		int target = (int) Prefs.get(COMPILER_TARGET_KEY, 0);
		boolean oldDefault = target == 0;
		for (int old : OLD_DEFAULT_TARGETS) {
			oldDefault |= target == old;
		}
		if (oldDefault) {
			Prefs.set(COMPILER_TARGET_KEY, JavaVersions.IMAGEJ_COMPILER_TARGET);
		}
	}

	/*
	 * The ImageJ compiler (Compile and Run, Script Explorer) uses the
	 * "java.class.path" property which only contains the OSGi launcher. Add the
	 * ImageJ, SWT and Bio7 image bundles so that plugins can be compiled!
	 */
	private static void addBundlesToCompilerClassPath() {
		Bundle self = Activator.getDefault().getBundle();
		for (Bundle bundle : self.getBundleContext().getBundles()) {
			String name = bundle.getSymbolicName();
			if (name == null || !(name.startsWith("org.eclipse.swt") || bundle == self)) {
				continue;
			}
			try {
				File file = FileLocator.getBundleFile(bundle);
				if (file.isDirectory()) {
					/* A bundle in the workspace (development) or an unpacked bundle! */
					boolean classes = false;
					for (String folder : new String[] { "bin", "target/classes" }) {
						File dir = new File(file, folder);
						if (dir.isDirectory()) {
							Menus.addExtraClassPathDirectory(dir.getAbsolutePath());
							classes = true;
						}
					}
					if (!classes) {
						Menus.addExtraClassPathDirectory(file.getAbsolutePath());
					}
				} else {
					Menus.addExtraClassPathDirectory(file.getAbsolutePath());
				}
			} catch (IOException e) {
				e.printStackTrace();
			}
		}
	}

	/**
	 * Returns the holder composite of an image displayed in Bio7 or null.
	 */
	public static Composite getHolder(ImagePlus imp) {
		if (imp == null) {
			return null;
		}
		Composite holder = imp.getEditorParent();
		if (holder == null || holder.isDisposed()) {
			return null;
		}
		return holder;
	}

	/**
	 * Returns the tab of the ImageJ-Canvas view which displays the image or null
	 * (e.g., if the image is displayed in a detached view). Must be called in the
	 * SWT UI thread.
	 */
	public static CTabItem getTab(ImagePlus imp) {
		Composite holder = getHolder(imp);
		if (holder == null || CanvasView.tabFolder == null || CanvasView.tabFolder.isDisposed()) {
			return null;
		}
		for (CTabItem item : CanvasView.tabFolder.getItems()) {
			if (item.getControl() == holder) {
				return item;
			}
		}
		return null;
	}

	/**
	 * Creates a new holder composite for an image in the given parent.
	 */
	static Composite createHolder(Composite parent, ImagePlus imp) {
		Composite holder = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, true);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		layout.horizontalSpacing = 0;
		layout.verticalSpacing = 0;
		holder.setLayout(layout);
		/* Close the image if the holder is disposed (tab or view closed)! */
		holder.addDisposeListener(e -> {
			ImageWindow win = imp.getWindow();
			if (win != null && !win.isClosed() && imp.getEditorParent() == holder) {
				win.close();
			}
		});
		return holder;
	}

	@Override
	public Composite getImageParent(ImagePlus imp) {
		/* A histogram in its own view beside the image (option of the preferences), not in a tab over it */
		if (isHistogram(imp) && Activator.getDefault().getPreferenceStore().getBoolean("HISTOGRAM_AS_VIEW")) {
			Composite holder = CustomDetachedImageJView.open(imp, true);
			if (holder != null) {
				return holder;
			}
		}
		CanvasView view = CanvasView.getCanvas_view();
		if (view == null || CanvasView.tabFolder == null || CanvasView.tabFolder.isDisposed()) {
			showView(CanvasView.ID);
			view = CanvasView.getCanvas_view();
		}
		if (view == null || CanvasView.tabFolder == null || CanvasView.tabFolder.isDisposed()) {
			/* Fallback: ImageJ opens a separate shell! */
			return null;
		}
		return view.createImageTab(imp);
	}

	/* The image of a histogram window (Analyze > Histogram, also of the older HistogramWindow constructors) */
	private static boolean isHistogram(ImagePlus imp) {
		return imp instanceof ij.gui.HistogramPlot || (imp.getTitle() != null && imp.getTitle().startsWith("Histogram of "));
	}

	@Override
	public void titleChanged(ImageWindow win, String title) {
		ImagePlus imp = win.getImagePlus();
		CTabItem item = getTab(imp);
		if (item != null) {
			item.setText(title);
			return;
		}
		CustomDetachedImageJView detached = CustomDetachedImageJView.find(imp);
		if (detached != null) {
			detached.setPartName(title);
		}
	}

	@Override
	public void toFront(ImageWindow win) {
		ImagePlus imp = win.getImagePlus();
		CTabItem item = getTab(imp);
		IWorkbenchPage page = getPage();
		if (item != null) {
			CanvasView.tabFolder.setSelection(item);
			CanvasView.getCanvas_view().tabSelected(item);
			if (page != null) {
				page.bringToTop(CanvasView.getCanvas_view());
			}
			return;
		}
		CustomDetachedImageJView detached = CustomDetachedImageJView.find(imp);
		if (detached != null && page != null) {
			page.bringToTop(detached);
		}
	}

	@Override
	public void showStatus(String message) {
		postStatus(() -> message);
		progressStatus = message;
	}

	/*
	 * The progress of long ImageJ tasks in the Progress view of Bio7 (option of
	 * the Bio7 ImageJ preferences): a job is displayed if a task runs longer than
	 * PROGRESS_DELAY ms. Canceling the job aborts the task as the Escape key.
	 */
	private static final int PROGRESS_DELAY = 500;
	/* A task without progress for this time is regarded as finished (a later progress shows it again) */
	private static final int PROGRESS_TIMEOUT = 30000;
	private final Object progressLock = new Object();
	private volatile double progress = 1.0;
	private volatile long progressTime;
	private volatile String progressStatus = "";
	private Job progressJob;

	@Override
	public void showProgress(double value) {
		if (value >= 1.0 || value < 0) {
			progress = 1.0;
			synchronized (progressLock) {
				/* Finished before the job was displayed */
				if (progressJob != null && progressJob.getState() == Job.SLEEPING && progressJob.cancel()) {
					progressJob = null;
				}
			}
			return;
		}
		progress = value;
		progressTime = System.currentTimeMillis();
		synchronized (progressLock) {
			if (progressJob != null || !Activator.getDefault().getPreferenceStore().getBoolean("IMAGEJ_PROGRESS_IN_ECLIPSE")) {
				return;
			}
			String command = ij.Executer.getCommand();
			Job job = new Job(command != null && !command.isEmpty() ? "ImageJ: " + command : "ImageJ") {
				@Override
				protected IStatus run(IProgressMonitor monitor) {
					return runProgress(this, monitor);
				}
			};
			job.setPriority(Job.SHORT);
			progressJob = job;
			job.schedule(PROGRESS_DELAY);
		}
	}

	/* Displays the progress until the task has finished (in the thread of the job) */
	private IStatus runProgress(Job job, IProgressMonitor monitor) {
		monitor.beginTask(job.getName(), 1000);
		int worked = 0;
		String shownStatus = null;
		try {
			while (true) {
				if (monitor.isCanceled()) {
					IJ.abortTask();
					progress = 1.0;
					return Status.CANCEL_STATUS;
				}
				double p = progress;
				if (p >= 1.0 || System.currentTimeMillis() - progressTime > PROGRESS_TIMEOUT) {
					return Status.OK_STATUS;
				}
				int target = (int) (p * 1000);
				if (target > worked) {
					monitor.worked(target - worked);
					worked = target;
				}
				String status = progressStatus;
				if (status != null && !status.equals(shownStatus)) {
					monitor.subTask(status);
					shownStatus = status;
				}
				try {
					Thread.sleep(100);
				} catch (InterruptedException e) {
					return Status.OK_STATUS;
				}
			}
		} finally {
			monitor.done();
			synchronized (progressLock) {
				if (progressJob == job) {
					progressJob = null;
				}
			}
		}
	}

	/*
	 * Only one update is pending (the latest message is displayed) and the status
	 * line is not updated more often than every STATUS_INTERVAL ms!
	 */
	private void postStatus(Supplier<String> message) {
		if (pendingStatus.getAndSet(message) != null) {
			return; // An update is already scheduled
		}
		Display display = Util.getDisplay();
		display.asyncExec(() -> {
			long wait = lastStatusTime + STATUS_INTERVAL - System.currentTimeMillis();
			if (wait > 0) {
				display.timerExec((int) wait, this::applyStatus);
			} else {
				applyStatus();
			}
		});
	}

	/* Called in the UI thread! */
	private void applyStatus() {
		Supplier<String> message = pendingStatus.getAndSet(null);
		lastStatusTime = System.currentTimeMillis();
		if (message == null) {
			return;
		}
		String text = message.get();
		CanvasView view = CanvasView.getCanvas_view();
		if (text != null && view != null) {
			/* For a composite image in the color of the selected channel */
			StatusLineColor.show(view.getViewSite(), text, ij.WindowManager.getCurrentImage());
		}
	}

	/* The images which are moved into views (opened in a burst, e.g., Stack to Images) */
	private static final java.util.List<ImagePlus> pendingViews = new java.util.ArrayList<>();

	@Override
	public void imageOpened(ImagePlus imp) {
		if (!ImageJWindowAction.isOpenImagesAsViews()) {
			return;
		}
		/*
		 * Opened in a tab of the ImageJ-Canvas view. Moved into a view (see the Window
		 * menu). The images opened in a burst are moved together (faster, only the
		 * last view is activated)!
		 */
		synchronized (pendingViews) {
			pendingViews.add(imp);
		}
		/*
		 * The views are opened when no image was opened for a short time (the timer
		 * is started again for each image, e.g., Stack to Images opens the images one
		 * after the other in the UI thread)!
		 */
		Display display = Util.getDisplay();
		display.asyncExec(() -> display.timerExec(OPEN_VIEWS_DELAY, OPEN_PENDING_VIEWS));
	}

	/* The time without a new image before the pending images are moved into views (ms) */
	private static final int OPEN_VIEWS_DELAY = 40;
	private static final Runnable OPEN_PENDING_VIEWS = Bio7ImageJ::openPendingViews;

	/* Moves the pending images into views (in the UI thread) */
	private static void openPendingViews() {
		java.util.List<ImagePlus> images;
		synchronized (pendingViews) {
			images = new java.util.ArrayList<>(pendingViews);
			pendingViews.clear();
		}
		images.removeIf(imp -> getTab(imp) == null || imp.getWindow() == null || imp.getWindow().isClosed());
		if (!images.isEmpty()) {
			ImageJWindowAction.openAsViews(images);
		}
	}

	@Override
	public void imageClosed(ImagePlus imp) {
		/* Remove the tab or detached view of a closed image! */
		Util.getDisplay().asyncExec(() -> {
			Composite holder = getHolder(imp);
			if (holder == null) {
				return;
			}
			ImageWindow win = imp.getWindow();
			/* ImageJ also calls this if a window has been replaced (e.g., RGB to stack)! */
			if (win != null && !win.isClosed()) {
				return;
			}
			if (Fullscreen.isFullscreen(holder)) {
				Fullscreen.exit(holder);
			}
			CTabItem item = getTab(imp);
			CustomDetachedImageJView detached = CustomDetachedImageJView.find(imp);
			if (item != null) {
				item.dispose();
			}
			if (detached != null) {
				/* In all perspectives (e.g., a view moved into the Custom perspective) */
				CustomDetachedImageJView.closeView(detached);
			}
			if (!holder.isDisposed()) {
				holder.dispose();
			}
		});
	}

	@Override
	public void imageUpdated(ImagePlus imp) {
		/* Display the image information (size, type, etc.) in the status line! */
		postStatus(() -> {
			ImageWindow win = imp.getWindow();
			if (win != null && !win.isClosed() && ij.WindowManager.getCurrentImage() == imp) {
				return win.createSubtitle();
			}
			return null;
		});
	}

	static IWorkbenchPage getPage() {
		IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (window == null) {
			IWorkbenchWindow[] windows = PlatformUI.getWorkbench().getWorkbenchWindows();
			if (windows.length == 0) {
				return null;
			}
			window = windows[0];
		}
		return window.getActivePage();
	}

	private static IViewPart showView(String id) {
		IWorkbenchPage page = getPage();
		if (page == null) {
			return null;
		}
		try {
			return page.showView(id, null, IWorkbenchPage.VIEW_VISIBLE);
		} catch (PartInitException e) {
			e.printStackTrace();
		}
		return null;
	}
}
