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

package com.eco.bio7.rbridge.plot;

import java.util.List;

import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

/**
 * Shows the view of an R plot device in the current perspective (as the screen
 * devices of R come to the front with a new plot). Views are shared by the
 * perspectives of a window: the same view (with the plot) is shown.
 */
public final class PlotViews {

	/* The ImageJ-Canvas view */
	private static final String CANVAS_VIEW = "com.eco.bio7.imagej";
	/* The table (its folder takes the plot views, e.g., in the R perspective) */
	private static final String TABLE_VIEW = "com.eco.bio7.rbridge.RTable";
	/* The console */
	private static final String CONSOLE_VIEW = "org.eclipse.ui.console.ConsoleView";
	/* The tag of the folder of the plot views beside the console */
	private static final String PLOT_STACK_TAG = "bio7PlotStack";

	private PlotViews() {
	}

	/**
	 * Docks a new plot view: right beside the console (a folder of the plot views,
	 * the console stays visible), else (no console in the perspective) in the
	 * folder of the ImageJ-Canvas view. UI thread.
	 */
	/**
	 * The buttons get the same width (the widest of them), e.g., Save..., Copy,
	 * ImageJ and Close of the plot views.
	 */
	public static void sameWidth(org.eclipse.swt.widgets.Button... buttons) {
		int width = 0;
		for (org.eclipse.swt.widgets.Button b : buttons) {
			width = Math.max(width, b.computeSize(org.eclipse.swt.SWT.DEFAULT, org.eclipse.swt.SWT.DEFAULT).x);
		}
		for (org.eclipse.swt.widgets.Button b : buttons) {
			if (b.getLayoutData() instanceof org.eclipse.swt.layout.GridData gd) {
				gd.widthHint = width;
			}
		}
	}

	public static void dock(String viewId, String secondaryId) {
		/* A tab in the folder of the table (e.g., the R and the Image Analysis perspective), else beside the console */
		if (!dockInto(viewId, secondaryId, TABLE_VIEW) && !dockBesideConsole(viewId, secondaryId)) {
			dockBesideImageJCanvas(viewId, secondaryId);
		}
	}

	/**
	 * Moves a view (just opened in the current perspective) right beside the
	 * console: into the folder of the plot views or into a new folder right of the
	 * console. Like a drag and drop of the tab: later the user can move it
	 * elsewhere. UI thread.
	 *
	 * @return true if the view was moved (or is already there)
	 */
	static boolean dockBesideConsole(String viewId, String secondaryId) {
		try {
			IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			if (window == null) {
				return false;
			}
			MWindow mwindow = window.getService(MWindow.class);
			EModelService models = window.getService(EModelService.class);
			if (mwindow == null || models == null) {
				return false;
			}
			MPerspective perspective = models.getActivePerspective(mwindow);
			if (perspective == null) {
				return false;
			}
			String plotId = secondaryId == null ? viewId : viewId + ":" + secondaryId;
			List<MPlaceholder> console = models.findElements(perspective, CONSOLE_VIEW, MPlaceholder.class, null);
			List<MPlaceholder> plot = models.findElements(perspective, plotId, MPlaceholder.class, null);
			if (console.isEmpty() || plot.isEmpty()) {
				return false;
			}
			MPlaceholder consoleHolder = console.get(0);
			MPlaceholder plotHolder = plot.get(0);
			Object consoleParent = consoleHolder.getParent();
			if (!(consoleParent instanceof MPartStack consoleStack) || !consoleHolder.isToBeRendered() || !consoleStack.isToBeRendered()) {
				return false;
			}
			/* The folder of the plot views (opened before, still beside the console) */
			MPartStack plotStack = null;
			for (MPartStack st : models.findElements(perspective, null, MPartStack.class, List.of(PLOT_STACK_TAG))) {
				if (st.isToBeRendered() && st != consoleStack) {
					plotStack = st;
					break;
				}
			}
			if (plotStack != null) {
				if ((Object) plotHolder.getParent() != plotStack) {
					@SuppressWarnings({ "unchecked", "rawtypes" })
					MElementContainer<MUIElement> target = (MElementContainer) plotStack;
					models.move(plotHolder, target);
				}
				plotStack.setSelectedElement(plotHolder);
				return true;
			}
			/* A new folder right of the console (half of its width) */
			MPartStack stack = models.createModelElement(MPartStack.class);
			stack.getTags().add(PLOT_STACK_TAG);
			@SuppressWarnings({ "unchecked", "rawtypes" })
			MElementContainer<MUIElement> target = (MElementContainer) stack;
			models.move(plotHolder, target);
			stack.setSelectedElement(plotHolder);
			models.insert(stack, consoleStack, EModelService.RIGHT_OF, 0.5f);
			return true;
		} catch (RuntimeException e) {
			/* The view stays where the workbench opened it */
			return false;
		}
	}

	/**
	 * Moves a view (just opened in the current perspective) into the folder of the
	 * ImageJ-Canvas view, as another tab, if the perspective shows that view (e.g.,
	 * "Image Analysis"). Like a drag and drop of the tab: later the user can
	 * move it elsewhere. UI thread.
	 */
	static void dockBesideImageJCanvas(String viewId, String secondaryId) {
		dockInto(viewId, secondaryId, CANVAS_VIEW);
	}

	/**
	 * Moves a view into the folder of another view (a tab after it), if the
	 * perspective shows that view. UI thread.
	 *
	 * @return true if the view is in the folder of the other view
	 */
	static boolean dockInto(String viewId, String secondaryId, String targetViewId) {
		try {
			IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			if (window == null) {
				return false;
			}
			MWindow mwindow = window.getService(MWindow.class);
			EModelService models = window.getService(EModelService.class);
			if (mwindow == null || models == null) {
				return false;
			}
			MPerspective perspective = models.getActivePerspective(mwindow);
			if (perspective == null) {
				return false;
			}
			String plotId = secondaryId == null ? viewId : viewId + ":" + secondaryId;
			List<MPlaceholder> canvas = models.findElements(perspective, targetViewId, MPlaceholder.class, null);
			List<MPlaceholder> plot = models.findElements(perspective, plotId, MPlaceholder.class, null);
			if (canvas.isEmpty() || plot.isEmpty()) {
				return false;
			}
			MPlaceholder canvasHolder = canvas.get(0);
			MPlaceholder plotHolder = plot.get(0);
			Object container = canvasHolder.getParent();
			if (!(container instanceof MPartStack stack) || !canvasHolder.isToBeRendered() || !stack.isToBeRendered()) {
				return false;
			}
			if (plotHolder.getParent() == container) {
				stack.setSelectedElement(plotHolder);
				return true;
			}
			int index = stack.getChildren().indexOf(canvasHolder) + 1;
			@SuppressWarnings({ "unchecked", "rawtypes" })
			MElementContainer<MUIElement> target = (MElementContainer) stack;
			models.move(plotHolder, target, index);
			stack.setSelectedElement(plotHolder);
			return true;
		} catch (RuntimeException e) {
			/* The view stays where the workbench opened it */
			return false;
		}
	}

	/**
	 * Shows the view in the current perspective if it is not visible there (without
	 * the focus). UI thread.
	 *
	 * @return true if the view is visible
	 */
	public static boolean showInPerspective(String viewId, String secondaryId) {
		if (!PlatformUI.isWorkbenchRunning()) {
			return false;
		}
		IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (window == null) {
			IWorkbenchWindow[] windows = PlatformUI.getWorkbench().getWorkbenchWindows();
			window = windows.length > 0 ? windows[0] : null;
		}
		IWorkbenchPage page = window != null ? window.getActivePage() : null;
		if (page == null) {
			return false;
		}
		IViewReference ref = page.findViewReference(viewId, secondaryId);
		IViewPart view = ref != null ? ref.getView(false) : null;
		if (view != null && page.isPartVisible(view)) {
			return true;
		}
		try {
			page.showView(viewId, secondaryId, IWorkbenchPage.VIEW_VISIBLE);
			/* New in this perspective: the plot views go beside the console (or to the ImageJ-Canvas view) */
			if (ref == null && !CANVAS_VIEW.equals(viewId)) {
				dock(viewId, secondaryId);
			}
			return true;
		} catch (PartInitException | RuntimeException e) {
			return false;
		}
	}
}
