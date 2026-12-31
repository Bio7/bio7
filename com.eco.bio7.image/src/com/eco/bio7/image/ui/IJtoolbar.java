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

package com.eco.bio7.image.ui;

import java.util.List;

import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartSashContainer;
import org.eclipse.e4.ui.model.application.ui.basic.MPartSashContainerElement;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.ControlAdapter;
import org.eclipse.swt.events.ControlEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.part.ViewPart;

import ij.IJ;
import ij.ImageJ;
import ij.gui.Toolbar;

/**
 * The ImageJ-Toolbar view. Displays the SWT toolbar, status line and progress
 * bar of the ImageJ instance. The composite is moved back to the (hidden)
 * ImageJ shell when the view is closed.
 */
public class IJtoolbar extends ViewPart {

	public static IJtoolbar instance;

	/* The folder of the (horizontal) toolbar above the canvas in the ImageJ Edit perspective */
	public static final String TOP_FOLDER = "com.eco.bio7.ijtoolbar.top";
	private static final String CANVAS = "com.eco.bio7.imagej";
	public static final String ID = "com.eco.bio7.ijtoolbar";

	private static boolean wasVertical;

	/**
	 * The toolbar switched to vertical is detached into a floating window, the view
	 * (folder or window) follows the size of the toolbar (orientation, added tools),
	 * the status text of the vertical toolbar goes to the status bar of the window.
	 * Install once (UI thread).
	 */
	public static void installPlacement(IWorkbenchWindow window) {
		if (window == null) {
			return;
		}
		/* Each perspective has its own orientation of the toolbar (default: horizontal) */
		window.addPerspectiveListener(new org.eclipse.ui.PerspectiveAdapter() {
			@Override
			public void perspectiveActivated(IWorkbenchPage page, org.eclipse.ui.IPerspectiveDescriptor perspective) {
				applyOrientation(page);
			}
		});
		Toolbar.addLayoutListener(() -> {
			boolean byUser = !applying;
			if (byUser) {
				rememberOrientation(window.getActivePage());
			}
			/* Switched to vertical by the user: detached; by the orientation of the perspective: only fitted */
			boolean turnedVertical = Toolbar.isVertical() && !wasVertical;
			wasVertical = Toolbar.isVertical();
			later(window.getActivePage(), byUser && turnedVertical);
		});
		/* The status text of the vertical toolbar in the status bar of the workbench window */
		ImageJ.setStatusHandler(text -> {
			org.eclipse.jface.action.IStatusLineManager manager = statusLine(window);
			if (manager != null) {
				manager.setMessage(text);
			}
		});
		applyOrientation(window.getActivePage());
		wasVertical = Toolbar.isVertical();
	}

	/* True while the orientation of the activated perspective is applied */
	private static boolean applying;

	private static String orientationKey(IWorkbenchPage page) {
		return "IMAGEJ_TOOLBAR_VERTICAL_" + page.getPerspective().getId();
	}

	/* The orientation chosen in a perspective (stored, default: horizontal) */
	private static void applyOrientation(IWorkbenchPage page) {
		if (page == null || page.getPerspective() == null || !Toolbar.isVerticalAvailable()) {
			return;
		}
		boolean vertical = Activator.getDefault().getPreferenceStore().getBoolean(orientationKey(page));
		applying = true;
		try {
			Toolbar.setVertical(vertical);
		} finally {
			applying = false;
		}
	}

	private static void rememberOrientation(IWorkbenchPage page) {
		if (page == null || page.getPerspective() == null) {
			return;
		}
		org.eclipse.jface.preference.IPreferenceStore store = Activator.getDefault().getPreferenceStore();
		if (Toolbar.isVertical()) {
			store.setValue(orientationKey(page), true);
		} else {
			store.setToDefault(orientationKey(page));
		}
	}

	private static org.eclipse.jface.action.IStatusLineManager statusLine(IWorkbenchWindow window) {
		if (window instanceof org.eclipse.ui.internal.WorkbenchWindow workbenchWindow && window.getShell() != null && !window.getShell().isDisposed()) {
			return workbenchWindow.getStatusLineManager();
		}
		return null;
	}

	/** Sizes a detached toolbar window or the folder of the toolbar to the toolbar (e.g. after opening it detached). */
	public void fitToToolbar() {
		if (ijComposite != null && !ijComposite.isDisposed()) {
			Composite parent = ijComposite.getParent();
			parent.layout(true, true);
			parent.getDisplay().asyncExec(() -> ensureToolbarSize(parent, true));
		}
	}

	/* detach: switched to vertical, a detached (floating) window; the folder or window fitted to the toolbar */
	private static void later(IWorkbenchPage page, boolean detach) {
		if (page == null || page.getWorkbenchWindow().getShell() == null) {
			return;
		}
		page.getWorkbenchWindow().getShell().getDisplay().asyncExec(() -> {
			if (page.getWorkbenchWindow().getShell().isDisposed() || page.getPerspective() == null) {
				return;
			}
			boolean moved = detach && detach(page);
			IJtoolbar view = instance;
			if (view != null && view.ijComposite != null && !view.ijComposite.isDisposed()) {
				view.fitToToolbar();
				/* A new detached window is laid out later */
				if (moved) {
					view.ijComposite.getDisplay().timerExec(400, () -> {
						IJtoolbar v = instance;
						if (v != null) {
							v.fitToToolbar();
						}
					});
				}
			}
		});
	}

	/*
	 * Detaches the toolbar view (opened if necessary) into a floating window beside
	 * the left edge of the ImageJ-Canvas (or of the workbench window). False if it is
	 * already detached.
	 */
	private static boolean detach(IWorkbenchPage page) {
		try {
			if (page.findViewReference(ID) == null || page.findViewReference(ID).getPart(false) == null) {
				page.showView(ID, null, IWorkbenchPage.VIEW_VISIBLE);
			}
		} catch (PartInitException e) {
			e.printStackTrace();
			return false;
		}
		IWorkbenchPart toolbarPart = page.findViewReference(ID) == null ? null : page.findViewReference(ID).getPart(false);
		EModelService modelService = page.getWorkbenchWindow().getService(EModelService.class);
		MWindow window = page.getWorkbenchWindow().getService(MWindow.class);
		MPart part = toolbarPart == null ? null : toolbarPart.getSite().getService(MPart.class);
		if (modelService == null || window == null || part == null) {
			return false;
		}
		MUIElement element = part.getCurSharedRef() != null ? part.getCurSharedRef() : part;
		if (modelService.getTopLevelWindowFor(element) != window || !(element instanceof MPartSashContainerElement)) {
			return false;
		}
		org.eclipse.swt.graphics.Point size = new org.eclipse.swt.graphics.Point(120, 420);
		IJtoolbar view = instance;
		if (view != null && view.ijComposite != null && !view.ijComposite.isDisposed()) {
			org.eclipse.swt.graphics.Point need = view.ijComposite.computeSize(SWT.DEFAULT, SWT.DEFAULT);
			size = new org.eclipse.swt.graphics.Point(need.x + 2 * DETACHED_MARGIN + 20, need.y + 60);
		}
		org.eclipse.swt.widgets.Shell shell = page.getWorkbenchWindow().getShell();
		org.eclipse.swt.graphics.Point location = shell.toDisplay(20, 100);
		IViewReference canvasRef = page.findViewReference(CANVAS);
		IWorkbenchPart canvasPart = canvasRef == null ? null : canvasRef.getPart(false);
		MPart canvas = canvasPart == null ? null : canvasPart.getSite().getService(MPart.class);
		if (canvas != null && canvas.getWidget() instanceof Control control && control.isVisible()) {
			location = control.toDisplay(12, 12);
		}
		modelService.detach((MPartSashContainerElement) element, location.x, location.y, size.x, size.y);
		return true;
	}


	private Composite ijComposite;

	public IJtoolbar() {
		instance = this;
	}

	public void createPartControl(Composite parent) {
		Bio7ImageJ.install();
		/* The tools in the icon style, the buttons in the button style */
		IJToolbarStyle.install();
		parent.setLayout(new FillLayout());
		ImageJ ij = IJ.getInstance();
		if (ij == null || ij.getComposite() == null || ij.getComposite().isDisposed()) {
			return;
		}
		ijComposite = ij.getComposite();
		ijComposite.setParent(parent);
		parent.layout(true, true);
		/* The CSS theme is applied to the view after creation! */
		parent.getDisplay().asyncExec(() -> applyThemeColors(parent));
		/* Enlarge the view once if the toolbar, status line and progress bar don't fit! */
		parent.addControlListener(new ControlAdapter() {
			@Override
			public void controlResized(ControlEvent e) {
				if (parent.getClientArea().height <= 0) {
					return;
				}
				parent.removeControlListener(this);
				parent.getDisplay().asyncExec(() -> ensureToolbarSize(parent, false));
			}
		});
		/* The dispose event is sent before the children are disposed! */
		parent.addDisposeListener(e -> {
			if (ijComposite != null && !ijComposite.isDisposed() && ij.getShell() != null && !ij.getShell().isDisposed()) {
				ijComposite.setParent(ij.getShell());
			}
		});
	}

	public void setFocus() {
		if (ijComposite != null && !ijComposite.isDisposed()) {
			applyThemeColors(ijComposite.getParent());
			ijComposite.setFocus();
		}
	}

	/*
	 * The ImageJ toolbar uses the colors of its control. Apply the colors of the
	 * (themed) view, e.g., for the Bio7 dark theme!
	 */
	private void applyThemeColors(Composite parent) {
		if (parent.isDisposed() || ijComposite == null || ijComposite.isDisposed()) {
			return;
		}
		Color background = parent.getBackground();
		Color foreground = parent.getForeground();
		RGB b = background.getRGB();
		boolean darkBackground = (0.299 * b.red + 0.587 * b.green + 0.114 * b.blue) < 128;
		if (Util.isThemeBlack() && !darkBackground) {
			/* The view is not styled (yet). Use dark default colors! */
			background = new Color(30, 30, 30);
			foreground = new Color(220, 220, 220);
		}
		setColors(ijComposite, background, foreground);
		ijComposite.redraw();
		ijComposite.update();
		Bio7ImageJ.setTextColors(background.getRGB(), foreground.getRGB());
	}



	/*
	 * Increases the weight of the part stack of this view in its sash container so
	 * that the complete ImageJ toolbar is visible: the height in a vertical sash
	 * container, the width of the vertical toolbar in a horizontal one.
	 */
	private void ensureToolbarSize(Composite parent, boolean fit) {
		if (parent.isDisposed() || ijComposite == null || ijComposite.isDisposed()) {
			return;
		}
		MPart part = getSite().getService(MPart.class);
		if (part == null) {
			return;
		}
		MUIElement element = part.getCurSharedRef() != null ? part.getCurSharedRef() : part;
		/* The part is in a part stack which is a child of a sash container! */
		MUIElement stack = element.getParent();
		Object container = stack != null ? stack.getParent() : null;
		if (container instanceof MWindow && parent.getShell() != getSite().getWorkbenchWindow().getShell()) {
			/* A floating window with only the toolbar always follows the toolbar (also a restored or old window size) */
			fitDetached(parent, fit || visibleChildren(stack) <= 1);
			return;
		}
		if (!(container instanceof MPartSashContainer)) {
			return;
		}
		MPartSashContainer sash = (MPartSashContainer) container;
		if (!(stack.getWidget() instanceof Control)) {
			return;
		}
		boolean horizontal = sash.isHorizontal();
		if (horizontal && !Toolbar.isVertical()) {
			return;
		}
		int width = parent.getClientArea().width;
		int height = parent.getClientArea().height;
		int missing;
		if (horizontal) {
			missing = ijComposite.computeSize(SWT.DEFAULT, height > 0 ? height : SWT.DEFAULT).x - width;
		} else {
			missing = ijComposite.computeSize(width > 0 ? width : SWT.DEFAULT, SWT.DEFAULT).y - height;
		}
		/*
		 * The folder of the vertical toolbar beside other views also gets smaller (in
		 * the width of the toolbar): only on request (fit) and if the toolbar is alone in
		 * its folder (never squeeze other views)
		 */
		if (missing == 0 || (missing < 0 && (!fit || !horizontal || missing > -4 || visibleChildren(stack) > 1))) {
			return;
		}
		List<MPartSashContainerElement> children = sash.getChildren();
		int sashHeight = 0;
		double otherWeights = 0;
		for (MUIElement child : children) {
			if (!child.isToBeRendered() || !child.isVisible()) {
				continue;
			}
			/* A nested sash container (e.g. the editor area and the canvas) has no control of its own */
			Rectangle bounds = bounds(child);
			if (bounds == null) {
				continue;
			}
			sashHeight += horizontal ? bounds.width : bounds.height;
			if (child != stack) {
				otherWeights += weight(child);
			}
		}
		int stackHeight = horizontal ? ((Control) stack.getWidget()).getSize().x : ((Control) stack.getWidget()).getSize().y;
		if (sashHeight <= 0 || otherWeights <= 0) {
			return;
		}
		double fraction = (double) (stackHeight + missing) / sashHeight;
		if (fraction >= 0.9) {
			/* The window is too small. Don't hide the other views! */
			return;
		}
		double newWeight = fraction * otherWeights / (1 - fraction);
		stack.setContainerData(Integer.toString((int) Math.ceil(newWeight)));
	}

	/* The margin left and right of the vertical toolbar in a detached window */
	private static final int DETACHED_MARGIN = 8;

	/*
	 * A detached (floating) toolbar window in the size of the toolbar: the vertical
	 * toolbar centered with a margin left and right. Made smaller only on request
	 * (fit), larger if the toolbar does not fit.
	 */
	private void fitDetached(Composite parent, boolean fit) {
		org.eclipse.swt.widgets.Shell shell = parent.getShell();
		Rectangle client = parent.getClientArea();
		if (client.width <= 0 || client.height <= 0) {
			return;
		}
		org.eclipse.swt.graphics.Point need = ijComposite.computeSize(SWT.DEFAULT, SWT.DEFAULT);
		int margin = Toolbar.isVertical() ? 2 * DETACHED_MARGIN : 0;
		int dx = need.x + margin - client.width;
		int dy = need.y - client.height;
		if (!fit) {
			dx = Math.max(0, dx);
			dy = Math.max(0, dy);
		}
		if (dx == 0 && dy == 0) {
			return;
		}
		org.eclipse.swt.graphics.Point size = shell.getSize();
		shell.setSize(size.x + dx, size.y + dy);
	}

	private static int visibleChildren(MUIElement stack) {
		int n = 0;
		if (stack instanceof MElementContainer<?> container) {
			for (Object child : container.getChildren()) {
				if (child instanceof MUIElement e && e.isToBeRendered() && e.isVisible()) {
					n++;
				}
			}
		}
		return n;
	}

	/*
	 * The bounds of an element of a sash container: of its control or the union of
	 * the controls of its children (in the same parent composite of the sash layout).
	 */
	private static Rectangle bounds(MUIElement element) {
		if (element.getWidget() instanceof Control control) {
			return control.isDisposed() || !control.isVisible() ? null : control.getBounds();
		}
		if (!(element instanceof MElementContainer<?> container)) {
			return null;
		}
		Rectangle union = null;
		for (Object child : container.getChildren()) {
			if (child instanceof MUIElement e && e.isToBeRendered() && e.isVisible()) {
				Rectangle b = bounds(e);
				if (b != null) {
					union = union == null ? b : union.union(b);
				}
			}
		}
		return union;
	}

	private static double weight(MUIElement element) {
		try {
			return Double.parseDouble(element.getContainerData());
		} catch (NumberFormatException | NullPointerException e) {
			return 0;
		}
	}

	private static void setColors(Control control, Color background, Color foreground) {
		control.setBackground(background);
		control.setForeground(foreground);
		control.redraw();
		if (control instanceof Composite) {
			for (Control child : ((Composite) control).getChildren()) {
				setColors(child, background, foreground);
			}
		}
	}

	public void dispose() {
		if (instance == this) {
			instance = null;
		}
		super.dispose();
	}
}
