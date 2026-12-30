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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartSashContainerElement;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimmedWindow;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.events.ControlAdapter;
import org.eclipse.swt.events.ControlEvent;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IActionBars;
import org.eclipse.ui.IPerspectiveDescriptor;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartSite;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PerspectiveAdapter;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.ImageWindow;

/**
 * A view which displays a single image detached from the ImageJ-Canvas view.
 * The secondary id of the view is the ImageJ id of the image. Closing the view
 * closes the image. A floating (detached) view follows the active perspective.
 *
 * @author Bio7
 *
 */
public class CustomDetachedImageJView extends ViewPart {

	public static final String ID = "com.eco.bio7.image.detachedImage";

	public Composite customViewParent;

	public ImagePlus plus;

	public ImageWindow win;

	private boolean isDetached;

	private static boolean perspectiveListenerAdded;

	public boolean isDetached() {
		return isDetached;
	}

	/*
	 * The open views of all perspectives (the page finds only the views of the
	 * active perspective, e.g., not a view moved into the Custom perspective)
	 */
	private static final java.util.Set<CustomDetachedImageJView> OPEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

	public CustomDetachedImageJView() {
	}

	/* Implement to overwrite function to set name! */
	public void setPartName(String partName) {
		super.setPartName(partName);
	}

	public void createPartControl(Composite parent) {
		PlatformUI.getWorkbench().getHelpSystem().setHelp(parent, "com.eco.bio7.imagej");
		this.customViewParent = parent;
		OPEN.add(this);
		parent.setLayout(new FillLayout());
		parent.addControlListener(new ControlAdapter() {
			@Override
			public void controlResized(final ControlEvent e) {
				updateDetached();
				CanvasView.updatePlotDeviceSize(parent.getClientArea(), 0);
			}
		});
		updateDetached();
		addPerspectiveListener(getSite().getWorkbenchWindow());
	}

	/* Floating image views follow the active perspective (registered once)! */
	private static void addPerspectiveListener(IWorkbenchWindow workbenchWindow) {
		if (perspectiveListenerAdded || workbenchWindow == null) {
			return;
		}
		perspectiveListenerAdded = true;
		workbenchWindow.addPerspectiveListener(new PerspectiveAdapter() {
			@Override
			public void perspectiveActivated(IWorkbenchPage page, IPerspectiveDescriptor perspective) {
				/* After the perspective has been rendered! */
				Util.getDisplay().asyncExec(() -> moveFloatingViews(workbenchWindow));
			}
		});
	}

	/*
	 * Moves the floating image views of the other perspectives into floating
	 * windows of the active perspective (same location and size). The view is a
	 * shared part with one placeholder per perspective. The new placeholder is
	 * rendered before the old one is removed, so the view (and the image) is not
	 * disposed but moved (see ElementReferenceRenderer).
	 */
	private static void moveFloatingViews(IWorkbenchWindow workbenchWindow) {
		EModelService modelService = workbenchWindow.getService(EModelService.class);
		MWindow window = workbenchWindow.getService(MWindow.class);
		if (modelService == null || window == null) {
			return;
		}
		MPerspective active = modelService.getActivePerspective(window);
		if (active == null) {
			return;
		}
		for (MPerspective perspective : modelService.findElements(window, null, MPerspective.class)) {
			if (perspective == active) {
				continue;
			}
			for (MWindow floating : new ArrayList<>(perspective.getWindows())) {
				List<MPlaceholder> images = new ArrayList<>();
				for (MPlaceholder ph : modelService.findElements(floating, null, MPlaceholder.class)) {
					if (ph.isToBeRendered() && isImageView(ph) && !hasPlaceholder(modelService, active, ph.getRef())) {
						images.add(ph);
					}
				}
				if (!images.isEmpty()) {
					moveToPerspective(modelService, images, floating, active);
				}
			}
		}
	}

	/**
	 * Closes the view in all perspectives (e.g., after the image has been closed in
	 * ImageJ): the view is a shared part with one placeholder per perspective,
	 * hideView only removes the placeholder of the active perspective (a view moved
	 * into another perspective, e.g., the Custom perspective, would stay there
	 * without its image).
	 *
	 * @param view the view of an image
	 */
	/**
	 * Closes the views of all images in all perspectives (and the images).
	 */
	public static void closeAllViews() {
		for (CustomDetachedImageJView view : new ArrayList<>(OPEN)) {
			closeView(view);
		}
	}

	public static void closeView(CustomDetachedImageJView view) {
		if (view == null || view.getSite() == null) {
			return;
		}
		IWorkbenchPage page = view.getSite().getPage();
		IWorkbenchWindow workbenchWindow = view.getSite().getWorkbenchWindow();
		EModelService modelService = workbenchWindow.getService(EModelService.class);
		MWindow window = workbenchWindow.getService(MWindow.class);
		MPart part = view.getSite().getService(MPart.class);
		if (modelService != null && window != null && part != null) {
			MPerspective active = modelService.getActivePerspective(window);
			for (MPlaceholder ph : modelService.findElements(window, null, MPlaceholder.class)) {
				if (ph.getRef() == part && ph.getParent() != null && modelService.getPerspectiveFor(ph) != active) {
					ph.setToBeRendered(false);
					ph.getParent().getChildren().remove(ph);
				}
			}
		}
		/* The placeholder of the active perspective (disposes the view and the holder of the image) */
		try {
			if (part == null || part.getObject() != null) {
				page.hideView(view);
			}
		} catch (RuntimeException e) {
			/* Already disposed with its last placeholder */
		}
	}

	private static boolean isImageView(MPlaceholder ph) {
		return ph.getRef() instanceof MPart part && part.getElementId() != null && part.getElementId().startsWith(ID);
	}

	private static boolean hasPlaceholder(EModelService modelService, MPerspective perspective, Object part) {
		for (MPlaceholder ph : modelService.findElements(perspective, null, MPlaceholder.class)) {
			if (ph.getRef() == part) {
				return true;
			}
		}
		return false;
	}

	private static void moveToPerspective(EModelService modelService, List<MPlaceholder> images, MWindow floating,
			MPerspective target) {
		MTrimmedWindow newWindow = modelService.createModelElement(MTrimmedWindow.class);
		newWindow.setX(floating.getX());
		newWindow.setY(floating.getY());
		newWindow.setWidth(floating.getWidth());
		newWindow.setHeight(floating.getHeight());
		MPartStack stack = modelService.createModelElement(MPartStack.class);
		MPlaceholder selected = null;
		for (MPlaceholder ph : images) {
			MPlaceholder copy = modelService.createModelElement(MPlaceholder.class);
			copy.setElementId(ph.getElementId());
			copy.setRef(ph.getRef());
			copy.setCloseable(ph.isCloseable());
			copy.getTags().addAll(ph.getTags());
			stack.getChildren().add(copy);
			if (ph.getParent() != null && ph.getParent().getSelectedElement() == ph) {
				selected = copy;
			}
		}
		stack.setSelectedElement(selected != null ? selected : stack.getChildren().get(0));
		newWindow.getChildren().add(stack);
		target.getWindows().add(newWindow);
		/*
		 * Only if the view is displayed in the new window, else it would be disposed!
		 * The old placeholder is unrendered first, else the renderer still knows it as
		 * a rendered placeholder of the view and closing the view would move the view
		 * to it instead of disposing it (and the image).
		 */
		for (int i = 0; i < images.size(); i++) {
			MPlaceholder ph = images.get(i);
			if (stack.getChildren().get(i).getWidget() != null && ph.getParent() != null) {
				ph.setToBeRendered(false);
				ph.getParent().getChildren().remove(ph);
			}
		}
		/* The old floating window is removed if no other views are displayed in it! */
		MPerspective source = modelService.getPerspectiveFor(floating);
		if (source != null && modelService.findElements(floating, null, MPlaceholder.class).isEmpty()
				&& modelService.findElements(floating, null, MPart.class).isEmpty()) {
			source.getWindows().remove(floating);
		}
	}

	private void updateDetached() {
		isDetached = customViewParent.getShell().getText().length() == 0;
	}

	public void setFocus() {
		if (plus != null) {
			win = plus.getWindow();
			if (win != null && !win.isClosed()) {
				WindowManager.setTempCurrentImage(plus);
				WindowManager.setCurrentWindow(win);
				StatusLineColor.show(getViewSite(), win.createSubtitle(), plus);
			}
		}
		customViewParent.setFocus();
	}

	/**
	 * Lays out the view and the image.
	 */
	public void layout() {
		if (customViewParent != null && !customViewParent.isDisposed()) {
			customViewParent.layout(true, true);
		}
	}

	/**
	 * Returns the detached view which displays the image or null. Must be called
	 * in the SWT UI thread.
	 */
	public static CustomDetachedImageJView find(ImagePlus imp) {
		if (imp == null) {
			return null;
		}
		IWorkbenchPage page = Bio7ImageJ.getPage();
		if (page == null) {
			return null;
		}
		IViewPart view = findBySecondaryId(page, Integer.toString(imp.getID()));
		if (view instanceof CustomDetachedImageJView) {
			return (CustomDetachedImageJView) view;
		}
		/* A view of another perspective */
		for (CustomDetachedImageJView open : OPEN) {
			if (open.plus == imp) {
				return open;
			}
		}
		return null;
	}

	private static IViewPart findBySecondaryId(IWorkbenchPage page, String secId) {
		org.eclipse.ui.IViewReference ref = page.findViewReference(ID, secId);
		return ref != null ? ref.getView(false) : null;
	}

	/**
	 * Opens a new view for an image whose window is created next (e.g., a
	 * histogram): the window is created directly in the view (not first in a tab
	 * of the ImageJ-Canvas view, which would flash). Must be called in the SWT UI
	 * thread or waits for it.
	 *
	 * @param imp      the image of the new window.
	 * @param activate true to activate the view.
	 * @return the parent of the image window (see Bio7ImageJ.getImageParent) or
	 *         null if the view could not be opened.
	 */
	public static Composite open(ImagePlus imp, boolean activate) {
		Composite[] result = new Composite[1];
		Util.getDisplay().syncExec(() -> {
			IWorkbenchPage page = Bio7ImageJ.getPage();
			if (page == null) {
				return;
			}
			try {
				IViewPart part = page.showView(ID, Integer.toString(imp.getID()), activate ? IWorkbenchPage.VIEW_ACTIVATE : IWorkbenchPage.VIEW_VISIBLE);
				if (!(part instanceof CustomDetachedImageJView view) || view.customViewParent == null || view.customViewParent.isDisposed()) {
					return;
				}
				view.plus = imp;
				view.setPartName(imp.getTitle());
				Composite holder = Bio7ImageJ.createHolder(view.customViewParent, imp);
				view.customViewParent.layout(true, true);
				result[0] = holder;
			} catch (PartInitException e) {
				e.printStackTrace();
			}
		});
		return result[0];
	}

	/**
	 * Moves the image from its tab into a new view.
	 *
	 * @param imp the image displayed in a tab of the ImageJ-Canvas view.
	 * @param rec location and size of a floating (detached) view or null.
	 * @return the view or null.
	 */
	public static CustomDetachedImageJView detach(ImagePlus imp, Rectangle rec) {
		return detach(imp, rec, true);
	}

	/**
	 * Moves the image from its tab into a new view.
	 *
	 * @param imp      the image displayed in a tab of the ImageJ-Canvas view.
	 * @param rec      location and size of a floating (detached) view or null.
	 * @param activate true to activate the view (and to give it the focus), false
	 *                 for a view which is only displayed (e.g., several images
	 *                 opened together, the last one is activated).
	 * @return the view or null.
	 */
	public static CustomDetachedImageJView detach(ImagePlus imp, Rectangle rec, boolean activate) {
		CustomDetachedImageJView[] result = new CustomDetachedImageJView[1];
		Util.getDisplay().syncExec(() -> {
			CTabItem item = Bio7ImageJ.getTab(imp);
			Composite holder = Bio7ImageJ.getHolder(imp);
			IWorkbenchPage page = Bio7ImageJ.getPage();
			if (item == null || holder == null || page == null) {
				return;
			}
			try {
				IViewPart activated = page.showView(ID, Integer.toString(imp.getID()),
						activate ? IWorkbenchPage.VIEW_ACTIVATE : IWorkbenchPage.VIEW_VISIBLE);
				if (!(activated instanceof CustomDetachedImageJView)) {
					return;
				}
				CustomDetachedImageJView view = (CustomDetachedImageJView) activated;
				if (rec != null) {
					IWorkbenchPartSite site = activated.getSite();
					EModelService s = site.getService(EModelService.class);
					MPart part = site.getService(MPart.class);
					/* A floating window of the workbench window (not of the perspective) */
					if (!detachToWindow(s, site.getWorkbenchWindow(), part, rec)) {
						MPartSashContainerElement p = part.getCurSharedRef() != null ? part.getCurSharedRef() : part;
						s.detach(p, rec.x, rec.y, rec.width, rec.height);
					}
				}
				view.setImage(imp, item, holder, activate);
				result[0] = view;
			} catch (PartInitException e) {
				e.printStackTrace();
			}
		});
		return result[0];
	}

	/* The tag of the floating windows of the image views (windows of the workbench window) */
	static final String IMAGE_WINDOW_TAG = "bio7.imageWindow";

	/*
	 * Moves the view into a new floating window of the workbench window. The
	 * window is not part of a perspective, so it stays visible if the perspective
	 * is switched (it is not moved and painted again). The new placeholder is
	 * rendered before the old one is removed (the view and the image are moved,
	 * not disposed). Returns false if the view cannot be moved (e.g., not a
	 * shared part).
	 */
	private static boolean detachToWindow(EModelService modelService, IWorkbenchWindow workbenchWindow, MPart part, Rectangle rec) {
		MWindow window = workbenchWindow != null ? workbenchWindow.getService(MWindow.class) : null;
		MPlaceholder old = part != null ? part.getCurSharedRef() : null;
		if (modelService == null || window == null || old == null || old.getParent() == null) {
			return false;
		}
		MTrimmedWindow floating = modelService.createModelElement(MTrimmedWindow.class);
		floating.getTags().add(IMAGE_WINDOW_TAG);
		floating.setX(rec.x);
		floating.setY(rec.y);
		floating.setWidth(rec.width);
		floating.setHeight(rec.height);
		MPartStack stack = modelService.createModelElement(MPartStack.class);
		MPlaceholder placeholder = modelService.createModelElement(MPlaceholder.class);
		placeholder.setElementId(old.getElementId());
		placeholder.setRef(part);
		placeholder.setCloseable(old.isCloseable());
		placeholder.getTags().addAll(old.getTags());
		stack.getChildren().add(placeholder);
		stack.setSelectedElement(placeholder);
		floating.getChildren().add(stack);
		window.getWindows().add(floating);
		if (placeholder.getWidget() == null) {
			/* Not rendered: the floating window is removed, the view stays where it is */
			window.getWindows().remove(floating);
			return false;
		}
		/* The old placeholder (in the perspective) is removed */
		old.setToBeRendered(false);
		old.getParent().getChildren().remove(old);
		part.setCurSharedRef(placeholder);
		return true;
	}

	/**
	 * Arranges the floating windows of the image views on the monitor of the
	 * workbench window: cascaded (the sizes are kept, the windows are offset) or
	 * tiled (a grid of the windows in the client area of the monitor). Must be
	 * called in the SWT UI thread.
	 *
	 * @param tile true to tile, false to cascade the windows.
	 */
	public static void arrangeFloatingViews(boolean tile) {
		arrangeFloatingViews(tile, null);
	}

	/**
	 * Arranges the floating windows of the image views on a monitor (see
	 * arrangeFloatingViews(boolean)).
	 *
	 * @param tile    true to tile, false to cascade the windows.
	 * @param monitor the monitor (null = the monitor of the workbench window).
	 */
	public static void arrangeFloatingViews(boolean tile, org.eclipse.swt.widgets.Monitor monitor) {
		IWorkbenchWindow workbenchWindow = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (workbenchWindow == null) {
			return;
		}
		MWindow window = workbenchWindow.getService(MWindow.class);
		EModelService modelService = workbenchWindow.getService(EModelService.class);
		if (window == null || modelService == null) {
			return;
		}
		/* The floating windows with image views: of the workbench window and of the active perspective */
		List<MWindow> windows = new ArrayList<>();
		List<MWindow> candidates = new ArrayList<>(window.getWindows());
		MPerspective active = modelService.getActivePerspective(window);
		if (active != null) {
			candidates.addAll(active.getWindows());
		}
		for (MWindow floating : candidates) {
			if (!floating.isToBeRendered() || !(floating.getWidget() instanceof org.eclipse.swt.widgets.Shell shell) || shell.isDisposed()) {
				continue;
			}
			for (MPlaceholder ph : modelService.findElements(floating, null, MPlaceholder.class)) {
				if (ph.isToBeRendered() && isImageView(ph)) {
					windows.add(floating);
					break;
				}
			}
		}
		if (windows.isEmpty()) {
			return;
		}
		org.eclipse.swt.widgets.Shell main = workbenchWindow.getShell();
		Rectangle area = (monitor != null ? monitor : main.getMonitor()).getClientArea();
		int n = windows.size();
		if (tile) {
			/* The columns and rows of the grid (the cells about as wide as high) */
			int columns = Math.max(1, (int) Math.ceil(Math.sqrt(n * (double) area.width / Math.max(1, area.height))));
			columns = Math.min(columns, n);
			int rows = (int) Math.ceil(n / (double) columns);
			int width = area.width / columns, height = area.height / rows;
			for (int i = 0; i < n; i++) {
				int column = i % columns, row = i / columns;
				setBounds(windows.get(i), area.x + column * width, area.y + row * height, width, height);
			}
		} else {
			int offset = 30, x = area.x + offset, y = area.y + offset;
			for (int i = 0; i < n; i++) {
				MWindow w = windows.get(i);
				int width = Math.min(w.getWidth(), area.width - 2 * offset), height = Math.min(w.getHeight(), area.height - 2 * offset);
				/* At the right or the bottom of the monitor: again from the top left */
				if (x + width > area.x + area.width || y + height > area.y + area.height) {
					x = area.x + offset;
					y = area.y + offset;
				}
				setBounds(w, x, y, width, height);
				x += offset;
				y += offset;
			}
		}
		/* The order of the arrangement (the last window in front) */
		for (MWindow w : windows) {
			if (w.getWidget() instanceof org.eclipse.swt.widgets.Shell shell && !shell.isDisposed()) {
				shell.moveAbove(null);
			}
		}
	}

	private static void setBounds(MWindow w, int x, int y, int width, int height) {
		w.setX(x);
		w.setY(y);
		w.setWidth(width);
		w.setHeight(height);
		/* The shell at once (the model is applied by the renderer, too) */
		if (w.getWidget() instanceof org.eclipse.swt.widgets.Shell shell && !shell.isDisposed()) {
			shell.setBounds(x, y, width, height);
		}
	}

	/* Removes the floating image windows without a view (after a view has been closed) */
	private static void removeEmptyImageWindows(IWorkbenchWindow workbenchWindow) {
		MWindow window = workbenchWindow != null ? workbenchWindow.getService(MWindow.class) : null;
		EModelService modelService = workbenchWindow != null ? workbenchWindow.getService(EModelService.class) : null;
		if (window == null || modelService == null) {
			return;
		}
		for (MWindow floating : new ArrayList<>(window.getWindows())) {
			if (!floating.getTags().contains(IMAGE_WINDOW_TAG)) {
				continue;
			}
			boolean used = false;
			for (MPlaceholder ph : modelService.findElements(floating, null, MPlaceholder.class)) {
				used |= ph.isToBeRendered() && ph.getRef() != null && ph.getRef().isToBeRendered();
			}
			if (!used) {
				floating.setToBeRendered(false);
				window.getWindows().remove(floating);
			}
		}
	}

	/* Moves the holder (with the ImageJ window) from the tab into this view! */
	private void setImage(ImagePlus imp, CTabItem item, Composite holder, boolean focus) {
		this.plus = imp;
		this.win = imp.getWindow();
		setPartName(imp.getTitle());
		item.setControl(null);
		holder.setParent(customViewParent);
		item.dispose();
		holder.setVisible(true);
		customViewParent.layout(true, true);
		if (focus) {
			setFocus();
		}
	}

	public void dispose() {
		OPEN.remove(this);
		/* The empty floating window of the view is removed (after the view has been removed) */
		IWorkbenchWindow workbenchWindow = getSite() != null ? getSite().getWorkbenchWindow() : null;
		if (workbenchWindow != null) {
			Util.getDisplay().asyncExec(() -> removeEmptyImageWindows(workbenchWindow));
		}
		/* Disposing the holder closes the image (see Bio7ImageJ)! */
		if (customViewParent != null && !customViewParent.isDisposed()) {
			for (Control child : customViewParent.getChildren()) {
				child.dispose();
			}
		}
		super.dispose();
	}

	public void setstatusline(String message) {
		IActionBars bars = getViewSite().getActionBars();
		bars.getStatusLineManager().setMessage(message);
	}
}
