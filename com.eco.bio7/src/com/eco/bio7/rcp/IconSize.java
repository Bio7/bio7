/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/

package com.eco.bio7.rcp;

import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.e4.core.services.events.IEventBroker;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.MUILabel;
import org.eclipse.e4.ui.model.application.ui.advanced.MPerspective;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.UIEvents;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageDataProvider;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.swt.widgets.Widget;
import org.eclipse.ui.IPerspectiveDescriptor;
import org.eclipse.ui.IPerspectiveListener;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.util.IconColors;
import com.eco.bio7.util.IconSources;

/**
 * The icons of the main toolbar (with the perspective switcher), of the view
 * toolbars and tabs and of the buttons of the views in a larger size (the
 * preferences of the icons, applied at once); the ImageJ toolbar is drawn in
 * the scale of the main toolbar. The images are replaced by enlarged copies
 * which are rendered from the source of the image in the pixels of the larger
 * size (the *.svg icons sharp), other icons are scaled smoothly. The originals
 * are kept (the default size restores them).
 */
public final class IconSize {

	/** The size of the icons of Eclipse in points. */
	public static final int DEFAULT = 16;
	/** The sizes of the preferences (label and value). */
	public static final String[][] SIZES = { { "16 (default)", "16" }, { "20", "20" }, { "24", "24" }, { "28", "28" }, { "32", "32" } };
	/** The sizes of the main toolbar (default 20). */
	public static final String[][] MAIN_SIZES = { { "16", "16" }, { "20 (default)", "20" }, { "24", "24" }, { "28", "28" }, { "32", "32" } };

	/* The areas with an own size */
	private enum Area {
		MAIN(IconColors.TOOLBAR_ICON_SIZE), VIEW(IconColors.VIEW_ICON_SIZE), BUTTON(IconColors.BUTTON_ICON_SIZE);

		final String key;
		int size = DEFAULT;

		Area(String key) {
			this.key = key;
		}
	}

	private static final String MAIN_TOOLBAR = "org.eclipse.ui.main.toolbar";
	private static final String HOOKED = "bio7.iconsize.hooked";
	private static final String AREA = "bio7.iconsize.area";
	/* The model element of a tab (AbstractPartRenderer.OWNING_ME) */
	private static final String OWNING_ME = "modelElement";
	/* The image of the perspective switcher set by IconColorModel (see there) */
	private static final String SWITCHER_IMAGE = "bio7.iconcolor.image";

	private static boolean installed;
	private static boolean pending;
	/* True if an icon was enlarged (then the default size restores the originals) */
	private static boolean touched;

	private IconSize() {
	}

	/** The size of the preferences for a key (16 to 48 points). */
	public static int getPreferenceSize(String key) {
		int s = IconColors.getPreferenceStore().getInt(key);
		return s < DEFAULT ? DEFAULT : Math.min(48, s);
	}

	private static boolean active() {
		for (Area a : Area.values()) {
			if (a.size != DEFAULT) {
				return true;
			}
		}
		return touched;
	}

	public static void install(IWorkbench workbench) {
		if (installed) {
			return;
		}
		installed = true;
		IPreferenceStore store = IconColors.getPreferenceStore();
		for (Area a : Area.values()) {
			a.size = getPreferenceSize(a.key);
		}
		store.addPropertyChangeListener(e -> {
			if (IconColors.IMAGEJ_TOOLBAR_ICON_SIZE.equals(e.getProperty())) {
				imageJScale();
			}
			for (Area a : Area.values()) {
				if (a.key.equals(e.getProperty())) {
					a.size = getPreferenceSize(a.key);
					later();
				}
			}
		});
		imageJScale();
		IEventBroker broker = workbench.getService(IEventBroker.class);
		if (broker != null) {
			/* A new toolbar, part or stack (e.g., a view which is opened) */
			broker.subscribe(UIEvents.UIElement.TOPIC_WIDGET, e -> {
				if (active()) {
					later();
				}
			});
		}
		workbench.addWindowListener(new IWindowListener() {
			@Override
			public void windowOpened(IWorkbenchWindow window) {
				installWindow(window);
			}

			@Override
			public void windowActivated(IWorkbenchWindow window) {
			}

			@Override
			public void windowDeactivated(IWorkbenchWindow window) {
			}

			@Override
			public void windowClosed(IWorkbenchWindow window) {
			}
		});
		for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
			installWindow(window);
		}
		later();
	}

	/*
	 * The ImageJ toolbar (drawn as vectors) in the scale of its own size. Called
	 * by reflection: an ImageJ without Toolbar.setScale keeps its toolbar size (the
	 * other icon sizes are not affected).
	 */
	private static void imageJScale() {
		double scale = getPreferenceSize(IconColors.IMAGEJ_TOOLBAR_ICON_SIZE) / (double) DEFAULT;
		Display display = Display.getDefault();
		if (display == null || display.isDisposed()) {
			return;
		}
		display.asyncExec(() -> {
			try {
				Class.forName("ij.gui.Toolbar").getMethod("setScale", double.class).invoke(null, scale);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				/* An ImageJ without the scale of the toolbar */
			}
		});
	}

	private static void installWindow(IWorkbenchWindow window) {
		window.addPerspectiveListener(new IPerspectiveListener() {
			@Override
			public void perspectiveActivated(IWorkbenchPage page, IPerspectiveDescriptor perspective) {
				later();
			}

			@Override
			public void perspectiveChanged(IWorkbenchPage page, IPerspectiveDescriptor perspective, String changeId) {
				later();
			}
		});
		later();
	}

	/* One update of all windows for the events of a moment */
	private static void later() {
		if (pending || !active()) {
			return;
		}
		Display display = Display.getDefault();
		if (display == null || display.isDisposed()) {
			return;
		}
		pending = true;
		display.asyncExec(() -> {
			pending = false;
			if (!PlatformUI.isWorkbenchRunning()) {
				return;
			}
			for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
				apply(window);
			}
		});
	}

	private static void apply(IWorkbenchWindow window) {
		if (window.getShell() == null || window.getShell().isDisposed()) {
			return;
		}
		MWindow model = window.getService(MWindow.class);
		EModelService service = window.getService(EModelService.class);
		if (model == null || service == null) {
			return;
		}
		Object trim = service.find(MAIN_TOOLBAR, model);
		if (trim instanceof MUIElement element && element.getWidget() instanceof Control control) {
			walkTrim(control);
		}
		/* The tabs of the views and editors */
		for (MPartStack stack : service.findElements(model, null, MPartStack.class, null, EModelService.ANYWHERE)) {
			if (stack.getWidget() instanceof CTabFolder folder) {
				tabs(folder);
			}
		}
		/* The toolbars and buttons of the views */
		for (MPart part : service.findElements(model, null, MPart.class, null, EModelService.ANYWHERE)) {
			if (part.getToolbar() != null && part.getToolbar().getWidget() instanceof ToolBar bar) {
				bar(bar, Area.VIEW);
			}
			if (part.getWidget() instanceof Control control) {
				walkPart(control);
			}
		}
	}

	private static void walkTrim(Control control) {
		if (control.isDisposed()) {
			return;
		}
		if (control instanceof ToolBar bar) {
			bar(bar, Area.MAIN);
		} else if (control instanceof Composite composite) {
			for (Control child : composite.getChildren()) {
				walkTrim(child);
			}
		}
	}

	private static void walkPart(Control control) {
		if (control.isDisposed()) {
			return;
		}
		if (control instanceof ToolBar bar) {
			bar(bar, Area.VIEW);
		} else if (control instanceof Button button) {
			if (button.getImage() != null || button.getData(HOOKED) != null) {
				button(button);
			}
		} else if (control instanceof Composite composite) {
			for (Control child : composite.getChildren()) {
				walkPart(child);
			}
		}
	}

	/* Checked again when painted (items which are added or get other images later) */
	private static void hook(Control control, Runnable check) {
		if (control.getData(HOOKED) != null) {
			return;
		}
		control.setData(HOOKED, Boolean.TRUE);
		control.addListener(SWT.Paint, com.eco.bio7.util.SafeEvents.guard("IconSize painting", e -> check.run()));
	}

	private static void bar(ToolBar bar, Area area) {
		if (bar.getData(AREA) == null) {
			bar.setData(AREA, area);
		}
		hook(bar, () -> {
			if (needsUpdate(bar)) {
				bar.getDisplay().asyncExec(() -> update(bar));
			}
		});
		update(bar);
	}

	private static Area area(Widget w) {
		return w.getData(AREA) instanceof Area a ? a : Area.VIEW;
	}

	private static boolean needsUpdate(ToolBar bar) {
		Area area = area(bar);
		for (ToolItem item : bar.getItems()) {
			if (slot(item, false, area).needsUpdate() || slot(item, true, area).needsUpdate()) {
				return true;
			}
		}
		return false;
	}

	private static void update(ToolBar bar) {
		if (bar.isDisposed()) {
			return;
		}
		Area area = area(bar);
		boolean changed = false;
		for (ToolItem item : bar.getItems()) {
			changed |= slot(item, false, area).update();
			changed |= slot(item, true, area).update();
		}
		if (changed) {
			resize(bar);
		}
	}

	private static void tabs(CTabFolder folder) {
		hook(folder, () -> {
			for (CTabItem item : folder.getItems()) {
				if (tabSlot(item).needsUpdate()) {
					folder.getDisplay().asyncExec(() -> updateTabs(folder));
					return;
				}
			}
		});
		updateTabs(folder);
	}

	private static void updateTabs(CTabFolder folder) {
		if (folder.isDisposed()) {
			return;
		}
		for (CTabItem item : folder.getItems()) {
			tabSlot(item).update();
		}
	}

	private static void button(Button button) {
		hook(button, () -> {
			if (buttonSlot(button).needsUpdate()) {
				button.getDisplay().asyncExec(() -> updateButton(button));
			}
		});
		updateButton(button);
	}

	private static void updateButton(Button button) {
		if (!button.isDisposed() && buttonSlot(button).update()) {
			button.requestLayout();
		}
	}

	/*
	 * The toolbar in its new size: the frame of the trim (ImageBasedFrame, without
	 * a layout) takes the size of its control when the control is resized, so the
	 * toolbar (and the composite of the perspective switcher around it) is packed,
	 * then the trim is laid out again. A toolbar of a view is laid out again.
	 */
	private static void resize(ToolBar bar) {
		Composite parent = bar.getParent();
		boolean framed = parent != null && (isFrame(parent) || parent.getParent() != null && isFrame(parent.getParent()));
		if (!framed) {
			bar.requestLayout();
			return;
		}
		bar.pack(true);
		Control control = bar;
		if (!isFrame(parent)) {
			parent.pack(true);
			control = parent;
		}
		control.requestLayout();
		if (control.getParent() != null) {
			control.getParent().requestLayout();
		}
	}

	private static boolean isFrame(Composite c) {
		return c.getClass().getSimpleName().equals("ImageBasedFrame");
	}

	private static Slot slot(ToolItem item, boolean disabled, Area area) {
		return disabled ? new Slot(item, "bio7.iconsize.disabled.", item::getDisabledImage, item::setDisabledImage, area, true)
				: new Slot(item, "bio7.iconsize.", item::getImage, item::setImage, area, false);
	}

	private static Slot tabSlot(CTabItem item) {
		return new Slot(item, "bio7.iconsize.", item::getImage, item::setImage, Area.VIEW, false);
	}

	private static Slot buttonSlot(Button button) {
		return new Slot(button, "bio7.iconsize.", button::getImage, button::setImage, Area.BUTTON, false);
	}

	/**
	 * The image (or the disabled image) of a tool item, tab or button: the
	 * original (of the renderer or view) and the enlarged copy are stored in the
	 * widget.
	 */
	private record Slot(Widget item, String prefix, Supplier<Image> get, Consumer<Image> set, Area area, boolean disabled) {

		/*
		 * The items of the perspective switcher own their images (the switcher disposes
		 * the image of an item): the original is then disposed by us when it is
		 * replaced. The other images belong to the renderers and views.
		 */
		boolean owner() {
			return item instanceof ToolItem ti && !ti.isDisposed() && ti.getData() instanceof MPerspective;
		}

		Image original() {
			return (Image) item.getData(prefix + "original");
		}

		Image scaled() {
			return (Image) item.getData(prefix + "scaled");
		}

		boolean needsUpdate() {
			if (item.isDisposed()) {
				return false;
			}
			int size = area.size;
			Image current = get.get();
			Image scaled = scaled();
			if (size == DEFAULT) {
				return scaled != null;
			}
			return current != null && !current.isDisposed() && (current != scaled || !Integer.valueOf(size).equals(item.getData(prefix + "size")));
		}

		/* True if the image of the widget was changed */
		boolean update() {
			if (item.isDisposed() || !needsUpdate()) {
				return false;
			}
			int size = area.size;
			Image current = get.get();
			Image original = original();
			Image scaled = scaled();
			boolean owner = owner();
			if (current != null && current != scaled && current != original) {
				/* A new image of the renderer: our copies of the former image are not needed */
				if (owner && original != null && !original.isDisposed()) {
					original.dispose();
				}
				dispose(scaled);
				original = current;
				scaled = null;
				item.setData(prefix + "original", original);
				item.setData(prefix + "scaled", null);
				hookDispose();
			}
			if (original == null || original.isDisposed()) {
				return false;
			}
			if (size == DEFAULT) {
				/* The original again */
				if (current == scaled) {
					set.accept(original);
					switcherImage(scaled, original);
				}
				dispose(scaled);
				item.setData(prefix + "scaled", null);
				item.setData(prefix + "size", null);
				if (owner) {
					/* The switcher owns the item image again */
					item.setData(prefix + "original", null);
				}
				return current == scaled;
			}
			if (scaled == null || scaled.isDisposed() || !Integer.valueOf(size).equals(item.getData(prefix + "size"))) {
				Image larger = enlarged(item, original, disabled, size);
				if (larger == null) {
					return false;
				}
				if (current == scaled && scaled != null) {
					set.accept(larger);
					switcherImage(scaled, larger);
				}
				dispose(scaled);
				scaled = larger;
				item.setData(prefix + "scaled", scaled);
				item.setData(prefix + "size", size);
				touched = true;
			}
			if (get.get() != scaled) {
				set.accept(scaled);
				switcherImage(original, scaled);
			}
			return true;
		}

		/* IconColorModel checks the image of a switcher item (its recolored image replaced by our copy) */
		void switcherImage(Image old, Image replacement) {
			if (old != null && item.getData(SWITCHER_IMAGE) == old) {
				item.setData(SWITCHER_IMAGE, replacement);
			}
		}

		void hookDispose() {
			String key = prefix + "hooked";
			if (item.getData(key) != null) {
				return;
			}
			item.setData(key, Boolean.TRUE);
			boolean owner = owner();
			item.addListener(SWT.Dispose, e -> {
				Image scaled = scaled();
				Image original = original();
				Image current = get.get();
				/* The switcher disposes the image of the item (our copy) itself */
				if (!owner || current != scaled) {
					if (scaled != null && !scaled.isDisposed()) {
						scaled.dispose();
					}
				}
				if (owner && original != null && current != original && !original.isDisposed()) {
					original.dispose();
				}
			});
		}

		/* Not the image of a switcher item: it belongs to the switcher then */
		void dispose(Image image) {
			if (image != null && !image.isDisposed() && !(owner() && image == safeCurrent())) {
				image.dispose();
			}
		}

		Image safeCurrent() {
			return item.isDisposed() ? null : get.get();
		}
	}

	/*
	 * The image enlarged from 16 points to the size, rendered from its source (the
	 * *.svg icon of the command, action or perspective in the pixels of the larger
	 * size: sharp). Not from the image of the item: on macOS the pixels of an image
	 * for another zoom are only its bitmap enlarged (blurry), and the image would
	 * lose its own pixels. Without a source the image is scaled smoothly.
	 */
	private static Image enlarged(Widget widget, Image original, boolean disabled, int size) {
		double factor = size / (double) DEFAULT;
		ImageDescriptor source = source(widget, original);
		try {
			if (source != null) {
				ImageData base = source.getImageData(100);
				if (base != null) {
					int width = (int) Math.round(base.width * factor), height = (int) Math.round(base.height * factor);
					ImageDescriptor larger = ImageDescriptor.createFromImageDataProvider(zoom -> pixels(source, zoom, factor, width, height));
					Image image = (disabled ? ImageDescriptor.createWithFlags(larger, SWT.IMAGE_DISABLE) : larger).createImage(false);
					if (image != null) {
						return image;
					}
				}
			}
			/* The pixels of the image of the item (of the zoom which it has, its pixels are kept) */
			ImageData d100 = original.getImageData(100);
			int width = (int) Math.round(d100.width * factor), height = (int) Math.round(d100.height * factor);
			ImageData d200 = original.getImageData(200);
			return new Image(original.getDevice(), (ImageDataProvider) zoom -> scaled(zoom >= 150 && d200 != null ? d200 : d100, width * zoom / 100, height * zoom / 100));
		} catch (RuntimeException e) {
			return null;
		}
	}

	/* The pixels of the source for a zoom of the larger image (rendered at the larger zoom, else scaled) */
	private static ImageData pixels(ImageDescriptor source, int zoom, double factor, int width, int height) {
		int w = width * zoom / 100, h = height * zoom / 100;
		ImageData d = source.getImageData((int) Math.round(zoom * factor));
		if (d != null && d.width == w && d.height == h) {
			return d;
		}
		/* E.g., a *.png icon: from its largest pixels (200 %) */
		ImageData best = source.getImageData(200);
		if (best == null) {
			best = source.getImageData(100);
		}
		return best == null ? null : scaled(best, w, h);
	}

	/* Bilinear scaling with the transparency (ImageData.scaledTo takes the nearest pixel) */
	private static ImageData scaled(ImageData src, int w, int h) {
		if (src.width == w && src.height == h) {
			return src;
		}
		int n = src.width * src.height;
		int[] rgb = new int[n];
		int[] alpha = new int[n];
		ImageData mask = src.getTransparencyType() == SWT.TRANSPARENCY_MASK || src.getTransparencyType() == SWT.TRANSPARENCY_PIXEL ? src.getTransparencyMask() : null;
		for (int y = 0; y < src.height; y++) {
			for (int x = 0; x < src.width; x++) {
				int i = y * src.width + x;
				org.eclipse.swt.graphics.RGB c = src.palette.getRGB(src.getPixel(x, y));
				rgb[i] = (c.red << 16) | (c.green << 8) | c.blue;
				alpha[i] = mask != null ? (mask.getPixel(x, y) == 0 ? 0 : 255) : src.alphaData != null || src.alpha != -1 ? src.getAlpha(x, y) : 255;
			}
		}
		ImageData out = new ImageData(w, h, 24, new org.eclipse.swt.graphics.PaletteData(0xFF0000, 0xFF00, 0xFF));
		out.alphaData = new byte[w * h];
		for (int y = 0; y < h; y++) {
			double sy = Math.max(0, Math.min(src.height - 1, (y + 0.5) * src.height / h - 0.5));
			int y0 = (int) sy, y1 = Math.min(src.height - 1, y0 + 1);
			double fy = sy - y0;
			for (int x = 0; x < w; x++) {
				double sx = Math.max(0, Math.min(src.width - 1, (x + 0.5) * src.width / w - 0.5));
				int x0 = (int) sx, x1 = Math.min(src.width - 1, x0 + 1);
				double fx = sx - x0;
				int[] idx = { y0 * src.width + x0, y0 * src.width + x1, y1 * src.width + x0, y1 * src.width + x1 };
				double[] wt = { (1 - fx) * (1 - fy), fx * (1 - fy), (1 - fx) * fy, fx * fy };
				double a = 0, r = 0, g = 0, b = 0;
				for (int k = 0; k < 4; k++) {
					/* Weighted by the transparency (no dark fringes) */
					double wa = wt[k] * alpha[idx[k]];
					a += wa;
					r += wa * ((rgb[idx[k]] >> 16) & 255);
					g += wa * ((rgb[idx[k]] >> 8) & 255);
					b += wa * (rgb[idx[k]] & 255);
				}
				int pr = a > 0 ? (int) Math.round(r / a) : 0, pg = a > 0 ? (int) Math.round(g / a) : 0, pb = a > 0 ? (int) Math.round(b / a) : 0;
				out.setPixel(x, y, (pr << 16) | (pg << 8) | pb);
				out.alphaData[y * w + x] = (byte) Math.round(a);
			}
		}
		return out;
	}

	/*
	 * The source of an image: registered by Bio7 (IconSources), the icon of the
	 * command or action of a tool item, of a perspective or of the part of a tab
	 * (the recolored icons)
	 */
	private static ImageDescriptor source(Widget widget, Image original) {
		ImageDescriptor registered = IconSources.of(original);
		if (registered != null) {
			return registered;
		}
		if (widget instanceof CTabItem tab) {
			return tabSource(tab);
		}
		if (!(widget instanceof ToolItem item)) {
			return null;
		}
		Object data = item.getData();
		try {
			if (data instanceof MPerspective perspective) {
				java.net.URL url = IconColorModel.switcherIcon(item);
				if (url != null) {
					return ImageDescriptor.createFromURL(url);
				}
				return uri(perspective.getIconURI());
			}
			if (data == null && switcher(item.getParent())) {
				/* The button Open Perspective of the switcher (Bio7 icon, see IconColorModel) */
				String path = "icons/eclipse/open_perspective.svg";
				java.net.URL url = IconColors.recolored("com.eco.bio7", path);
				return url != null ? ImageDescriptor.createFromURL(url) : uri("platform:/plugin/com.eco.bio7/" + path);
			}
			if (data instanceof ActionContributionItem contribution) {
				return contribution.getAction().getImageDescriptor();
			}
			if (data != null) {
				/* The contribution items of the toolbars of the model (commands) */
				java.lang.reflect.Method model = data.getClass().getMethod("getModel");
				if (model.invoke(data) instanceof MUILabel label) {
					return uri(label.getIconURI());
				}
			}
		} catch (ReflectiveOperationException | java.net.MalformedURLException | RuntimeException e) {
			return null;
		}
		return null;
	}

	private static boolean switcher(ToolBar bar) {
		for (ToolItem i : bar.getItems()) {
			if (i.getData() instanceof MPerspective) {
				return true;
			}
		}
		return false;
	}

	private static ImageDescriptor uri(String uri) throws java.net.MalformedURLException {
		return uri == null || uri.isEmpty() ? null : ImageDescriptor.createFromURL(new java.net.URL(uri));
	}
	/* The icon of the part of a tab (not of a view which sets its own tab icon) */
	private static ImageDescriptor tabSource(CTabItem tab) {
		Object element = tab.getData(OWNING_ME);
		if (!(element instanceof MPart part)) {
			return null;
		}
		try {
			Object object = part.getObject();
			if (object != null) {
				java.lang.reflect.Method m = object.getClass().getMethod("getPart");
				if (m.invoke(object) instanceof IconColorModel.OwnTabIcon) {
					return null;
				}
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			/* Not a part of the compatibility layer */
		}
		try {
			return uri(part.getIconURI());
		} catch (java.net.MalformedURLException | RuntimeException e) {
			return null;
		}
	}
}
