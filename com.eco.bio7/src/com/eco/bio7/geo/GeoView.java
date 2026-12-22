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
package com.eco.bio7.geo;

import java.util.prefs.Preferences;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;

import ij.ImageListener;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.gui.RoiListener;
import ij.plugin.frame.RoiManager;

/**
 * The Geo panel: the coordinates of the mouse on the current georeferenced
 * image (map coordinates, longitude/latitude, the value), the geographic
 * description of the selection (extent, area and perimeter or length on the
 * ellipsoid, copied as text or WKT), an area from coordinates and the map
 * display over the image (graticule or grid, scale bar, north arrow).
 */
public class GeoView extends ViewPart {

	public static final String ID = "com.eco.bio7.geo.GeoView";

	private static final Preferences PREFS = Preferences.userNodeForPackage(GeoView.class).node("geo");

	private Label image, crs, pixel, map, lonLat, dms, value;
	private StyledText selection;
	private Button copyText, copyWktMap, copyWktLonLat, area, copyPosition;
	private Combo grid;
	private Button scaleBar, northArrow, autoOpen, wheelZoom, zoomSelection, fullExtent, goTo;
	private Combo scale;
	private double shownScale = Double.NaN;

	/* The scales of the list (denominators) */
	private static final int[] SCALES = { 500, 1000, 2500, 5000, 10000, 25000, 50000, 100000, 250000, 500000, 1000000, 2500000, 5000000, 10000000, 25000000,
			50000000 };

	private ImagePlus current, active;
	private GeoMeasure.Result result;
	private String position;
	private boolean selectionPending;
	private Runnable tick;

	private final ImageListener imageListener = new ImageListener() {
		@Override
		public void imageOpened(ImagePlus imp) {
			async(() -> GeoCanvas.attach(imp));
		}

		@Override
		public void imageClosed(ImagePlus imp) {
			async(() -> {
				GeoReference.forget(imp);
				if (imp == current) {
					current = null;
					updateImage();
				}
			});
		}

		@Override
		public void imageUpdated(ImagePlus imp) {
			if (imp == current) {
				scheduleSelection();
			}
		}
	};

	private final RoiListener roiListener = (imp, id) -> {
		if (imp == null || imp == current) {
			scheduleSelection();
		}
	};

	/** Opens the panel (not activated) if the preference says so. */
	public static void showFor(ImagePlus imp) {
		if (!PREFS.getBoolean("autoOpen", true) || GdalExport.geoTransform(imp) == null) {
			return;
		}
		show(false);
	}

	/** Opens the panel. */
	public static void show(boolean activate) {
		Display.getDefault().asyncExec(() -> {
			IWorkbenchWindow w = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			IWorkbenchPage page = w == null ? null : w.getActivePage();
			if (page == null) {
				return;
			}
			try {
				page.showView(ID, null, activate ? IWorkbenchPage.VIEW_ACTIVATE : IWorkbenchPage.VIEW_VISIBLE);
			} catch (PartInitException e) {
				System.out.println("GDAL: the Geo panel could not be opened: " + e.getMessage());
			}
		});
	}

	@Override
	public void createPartControl(Composite parent) {
		ScrolledComposite sc = new ScrolledComposite(parent, SWT.V_SCROLL | SWT.H_SCROLL);
		Composite c = new Composite(sc, SWT.NONE);
		c.setLayout(new GridLayout(1, false));

		image = new Label(c, SWT.NONE);
		image.setLayoutData(fill());
		crs = new Label(c, SWT.WRAP);
		GridData cd = fill();
		cd.widthHint = 300;
		crs.setLayoutData(cd);

		Group cur = group(c, "Cursor", 2);
		pixel = row(cur, "Pixel:");
		map = row(cur, "Map:");
		lonLat = row(cur, "Lon/Lat:");
		dms = row(cur, "");
		value = row(cur, "Value:");
		copyPosition = button(cur, "Copy Position", () -> copy(position));
		copyPosition.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));

		Group sel = group(c, "Selection", 1);
		sel.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		selection = new StyledText(sel, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
		com.eco.bio7.util.Util.setReadableTextColors(selection);
		GridData sd = new GridData(SWT.FILL, SWT.FILL, true, true);
		sd.heightHint = 200;
		sd.widthHint = 300;
		selection.setLayoutData(sd);
		Composite buttons = new Composite(sel, SWT.NONE);
		buttons.setLayout(new GridLayout(3, false));
		copyText = button(buttons, "Copy", () -> copy(result == null ? null : result.text()));
		copyText.setToolTipText("Copies the description of the selection");
		copyWktMap = button(buttons, "WKT (Map)", () -> copy(result == null ? null : result.wktMap()));
		copyWktMap.setToolTipText("Copies the selection as WKT in the map coordinates of the image");
		copyWktLonLat = button(buttons, "WKT (Lon/Lat)", () -> copy(result == null ? null : result.wktLonLat()));
		copyWktLonLat.setToolTipText("Copies the selection as WKT in longitude/latitude (WGS84)");
		area = button(sel, "Area from Coordinates...", this::areaFromCoordinates);
		area.setToolTipText("Creates a selection from west, east, south and north (longitude/latitude or other coordinates)");

		Group disp = group(c, "Map Display", 2);
		new Label(disp, SWT.NONE).setText("Grid:");
		grid = new Combo(disp, SWT.READ_ONLY);
		for (GeoCanvas.Grid gr : GeoCanvas.Grid.values()) {
			grid.add(gr.label);
		}
		GeoCanvas.grid = GeoCanvas.Grid.values()[Math.max(0, Math.min(2, PREFS.getInt("grid", 0)))];
		grid.select(GeoCanvas.grid.ordinal());
		grid.addListener(SWT.Selection, e -> {
			GeoCanvas.grid = GeoCanvas.Grid.values()[grid.getSelectionIndex()];
			PREFS.putInt("grid", grid.getSelectionIndex());
			GeoCanvas.repaintAll();
		});
		GeoCanvas.scaleBar = PREFS.getBoolean("scaleBar", false);
		GeoCanvas.northArrow = PREFS.getBoolean("northArrow", false);
		scaleBar = check(disp, "Scale bar", GeoCanvas.scaleBar, b -> {
			GeoCanvas.scaleBar = b;
			PREFS.putBoolean("scaleBar", b);
		});
		northArrow = check(disp, "North arrow", GeoCanvas.northArrow, b -> {
			GeoCanvas.northArrow = b;
			PREFS.putBoolean("northArrow", b);
		});
		Group view = group(c, "Map View", 3);
		new Label(view, SWT.NONE).setText("Scale  1 :");
		scale = new Combo(view, SWT.DROP_DOWN);
		for (int sc2 : SCALES) {
			scale.add(scaleText(sc2));
		}
		scale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		scale.setToolTipText("The map scale in the center of the view (a screen pixel of 0.28 mm as in WMS); enter or choose a scale to zoom");
		scale.addListener(SWT.DefaultSelection, e -> applyScale());
		scale.addListener(SWT.Selection, e -> applyScale());
		zoomSelection = button(view, "Zoom to Selection", () -> canvas(GeoZoom::zoomToSelection));
		fullExtent = button(view, "Full Extent", () -> canvas(GeoZoom::fullExtent));
		goTo = button(view, "Go to...", this::goTo);
		GeoZoom.wheelZoom = PREFS.getBoolean("wheelZoom", false);
		wheelZoom = check(view, "Zoom with the mouse wheel around the cursor", GeoZoom.wheelZoom, b -> {
			GeoZoom.wheelZoom = b;
			PREFS.putBoolean("wheelZoom", b);
		});
		GeoZoom.installWheel(parent.getDisplay(), true);
		autoOpen = check(c, "Open this panel when a raster is opened with GDAL", PREFS.getBoolean("autoOpen", true), b -> PREFS.putBoolean("autoOpen", b));

		sc.setContent(c);
		sc.setExpandHorizontal(true);
		sc.setExpandVertical(true);
		sc.addListener(SWT.Resize, e -> sc.setMinSize(c.computeSize(SWT.DEFAULT, SWT.DEFAULT)));

		/* The canvas of SWTImageJ */
		GeoCanvas.active = true;
		GeoCanvas.cursor = this::cursorMoved;
		GeoCanvas.attachAll();
		ImagePlus.addImageListener(imageListener);
		Roi.addRoiListener(roiListener);
		GeoCanvas.repaintAll();

		/* The current image (the image windows of Bio7 and SWTImageJ) */
		Display d = parent.getDisplay();
		tick = () -> {
			if (image.isDisposed()) {
				return;
			}
			ImagePlus imp = WindowManager.getCurrentImage();
			if (imp != null) {
				GeoCanvas.attach(imp);
			}
			updateScale();
			/* A new active image (the mouse can show another image meanwhile) */
			if (imp != active) {
				active = imp;
				if (imp != current) {
					current = imp;
					updateImage();
				}
			}
			d.timerExec(400, tick);
		};
		current = active = WindowManager.getCurrentImage();
		updateImage();
		d.timerExec(400, tick);
	}

	@Override
	public void dispose() {
		GeoCanvas.active = false;
		GeoCanvas.cursor = null;
		GeoZoom.installWheel(getSite().getShell().getDisplay(), false);
		ImagePlus.removeImageListener(imageListener);
		Roi.removeRoiListener(roiListener);
		GeoCanvas.repaintAll();
		super.dispose();
	}

	@Override
	public void setFocus() {
		selection.setFocus();
	}

	/* ---------------------------------------------------------------- updates */

	private void updateImage() {
		if (image.isDisposed()) {
			return;
		}
		GeoReference g = GeoReference.of(current);
		if (current == null) {
			image.setText("No image");
			crs.setText("Open a georeferenced raster with File > GDAL > Open Raster in ImageJ.");
		} else {
			image.setText(current.getTitle());
			if (g == null) {
				crs.setText("Not georeferenced (open the raster with GDAL or calibrate the image in map units).");
			} else {
				String size = GeoMeasure.map(Math.hypot(g.gt[1], g.gt[4]), g) + " x " + GeoMeasure.map(Math.hypot(g.gt[2], g.gt[5]), g)
						+ (g.unit.isEmpty() ? "" : " " + g.unit);
				crs.setText((g.crsName != null ? g.crsName : "No coordinate system (map units of the calibration)") + "\nPixel size: " + size
						+ (g.gt[2] != 0 || g.gt[4] != 0 ? " (rotated)" : ""));
			}
		}
		pixel.setText("");
		map.setText("");
		lonLat.setText("");
		dms.setText("");
		value.setText("");
		position = null;
		area.setEnabled(g != null);
		copyPosition.setEnabled(false);
		updateSelection();
		image.getParent().layout(true, true);
	}

	private void scheduleSelection() {
		if (selectionPending) {
			return;
		}
		selectionPending = true;
		async(() -> {
			selectionPending = false;
			updateSelection();
		});
	}

	private void updateSelection() {
		if (selection.isDisposed()) {
			return;
		}
		GeoReference g = GeoReference.of(current);
		Roi roi = current == null ? null : current.getRoi();
		result = null;
		if (g == null) {
			selection.setText("");
		} else if (roi == null) {
			selection.setText("No selection. Draw a selection on the image or use \"Area from Coordinates...\".");
		} else {
			try {
				result = GeoMeasure.measure(roi, g);
				selection.setText(result.text());
			} catch (RuntimeException e) {
				selection.setText("The selection could not be measured: " + e.getMessage());
			}
		}
		copyText.setEnabled(result != null);
		copyWktMap.setEnabled(result != null && result.wktMap() != null);
		copyWktLonLat.setEnabled(result != null && result.wktLonLat() != null);
	}

	private void cursorMoved(ImagePlus imp, double x, double y) {
		if (pixel.isDisposed()) {
			return;
		}
		if (imp != current) {
			current = imp;
			updateImage();
		}
		GeoReference g = GeoReference.of(imp);
		if (g == null) {
			return;
		}
		pixel.setText(String.format(java.util.Locale.ROOT, "%.1f, %.1f", x, y));
		double[] m = g.map(x, y);
		map.setText(GeoMeasure.map(m[0], g) + ", " + GeoMeasure.map(m[1], g) + (g.unit.isEmpty() ? "" : " " + g.unit));
		double[] l = g.lonLat(m[0], m[1]);
		lonLat.setText(l == null ? (g.hasLonLat() ? "outside of the coordinate system" : "no coordinate system") : GeoMeasure.deg(l[0]) + ", " + GeoMeasure.deg(l[1]));
		dms.setText(l == null ? "" : GeoMeasure.dms(l[0], "E", "W") + ", " + GeoMeasure.dms(l[1], "N", "S"));
		value.setText(value(imp, x, y));
		position = "Pixel: " + pixel.getText() + "\nMap: " + map.getText() + (l == null ? "" : "\nLon/Lat: " + lonLat.getText() + "\n" + dms.getText());
		copyPosition.setEnabled(true);
	}

	private static String value(ImagePlus imp, double x, double y) {
		int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
		if (ix < 0 || iy < 0 || ix >= imp.getWidth() || iy >= imp.getHeight()) {
			return "outside of the image";
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			int[] v = imp.getPixel(ix, iy);
			return "RGB " + v[0] + ", " + v[1] + ", " + v[2];
		}
		float v = imp.getProcessor().getPixelValue(ix, iy);
		if (Float.isNaN(v)) {
			return "no data";
		}
		return v == Math.rint(v) && Math.abs(v) < 1e9 ? String.valueOf((long) v) : String.format(java.util.Locale.ROOT, "%.6g", v);
	}

	/* ---------------------------------------------------------------- actions */

	private void areaFromCoordinates() {
		ImagePlus imp = current;
		GeoReference g = GeoReference.of(imp);
		if (g == null) {
			return;
		}
		GeoAreaDialog d = new GeoAreaDialog(getSite().getShell(), imp, g);
		if (d.open() != Window.OK || d.roi == null) {
			return;
		}
		imp.setRoi(d.roi);
		if (d.addToManager) {
			RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
			rm.addRoi(d.roi);
		}
		updateSelection();
	}

	private void copy(String text) {
		if (text == null || text.isEmpty()) {
			return;
		}
		Clipboard cb = new Clipboard(Display.getDefault());
		try {
			cb.setContents(new Object[] { text }, new Transfer[] { TextTransfer.getInstance() });
		} finally {
			cb.dispose();
		}
	}

	/* ---------------------------------------------------------------- widgets */

	private static GridData fill() {
		return new GridData(SWT.FILL, SWT.CENTER, true, false);
	}

	/* ---------------------------------------------------------------- map view */

	private static String scaleText(double denominator) {
		return String.format(java.util.Locale.ROOT, "%,d", Math.round(denominator)).replace(',', ' ');
	}

	/* The scale of the current image (not while it is edited) */
	private void updateScale() {
		if (scale.isDisposed()) {
			return;
		}
		double sc2 = GeoZoom.scale(current);
		boolean ok = sc2 > 0;
		GeoReference g = GeoReference.of(current);
		scale.setEnabled(ok);
		zoomSelection.setEnabled(g != null);
		fullExtent.setEnabled(g != null);
		goTo.setEnabled(g != null);
		if (scale.isFocusControl()) {
			return;
		}
		if (!ok) {
			if (!Double.isNaN(shownScale) || !scale.getText().isEmpty()) {
				scale.setText("");
				shownScale = Double.NaN;
			}
			return;
		}
		/* Rounded to 3 digits (as in a GIS) */
		double digits = Math.pow(10, Math.max(0, Math.floor(Math.log10(sc2)) - 2));
		double r = Math.round(sc2 / digits) * digits;
		if (r != shownScale) {
			shownScale = r;
			scale.setText(scaleText(r));
		}
	}

	private void applyScale() {
		String t = scale.getText();
		int colon = t.lastIndexOf(':');
		String digits = (colon >= 0 ? t.substring(colon + 1) : t).replaceAll("[^0-9]", "");
		if (digits.isEmpty() || current == null) {
			return;
		}
		double d = Double.parseDouble(digits);
		GeoZoom.setScale(current, d);
		shownScale = Double.NaN;
		/* The new scale is shown (also while the field has the focus) */
		scale.getDisplay().asyncExec(() -> {
			if (!scale.isDisposed()) {
				double sc2 = GeoZoom.scale(current);
				if (sc2 > 0) {
					double dg = Math.pow(10, Math.max(0, Math.floor(Math.log10(sc2)) - 2));
					shownScale = Math.round(sc2 / dg) * dg;
					scale.setText(scaleText(shownScale));
				}
			}
		});
	}

	private void canvas(java.util.function.Consumer<ij.gui.ImageCanvas> action) {
		ij.gui.ImageCanvas ic = current == null ? null : current.getCanvas();
		if (ic != null && !ic.isDisposed()) {
			action.accept(ic);
		}
	}

	/* Centers the view on a position (lon/lat, else map coordinates) */
	private void goTo() {
		ImagePlus imp = current;
		GeoReference g = GeoReference.of(imp);
		if (g == null || imp.getCanvas() == null) {
			return;
		}
		boolean ll = g.hasLonLat();
		String last = PREFS.get(ll ? "goTo" : "goToMap", "");
		org.eclipse.jface.dialogs.InputDialog d = new org.eclipse.jface.dialogs.InputDialog(getSite().getShell(), "Go to",
				ll ? "Longitude, latitude (decimal degrees or DMS, e.g. 8.75, 50.59 or 8°45'E, 50°35'N):" : "x, y in map coordinates:", last, t -> {
					try {
						position(t, ll);
						return null;
					} catch (IllegalArgumentException e) {
						return e.getMessage();
					}
				});
		if (d.open() != Window.OK) {
			return;
		}
		double[] p = position(d.getValue(), ll);
		PREFS.put(ll ? "goTo" : "goToMap", d.getValue().trim());
		double[] m = ll ? g.fromLonLat(p[0], p[1]) : p;
		double[] px = m == null ? null : g.pixel(m[0], m[1]);
		if (px == null) {
			return;
		}
		if (px[0] < 0 || px[1] < 0 || px[0] > imp.getWidth() || px[1] > imp.getHeight()) {
			org.eclipse.jface.dialogs.MessageDialog.openInformation(getSite().getShell(), "Go to", "The position is outside of " + imp.getTitle() + ".");
			return;
		}
		GeoZoom.center(imp.getCanvas(), px[0], px[1]);
		imp.setRoi(new ij.gui.PointRoi(px[0], px[1]));
	}

	/* Two coordinates (separated by a comma or semicolon); N/S marks the latitude */
	static double[] position(String text, boolean degrees) {
		String[] p = text.trim().split("\\s*[;,]\\s*");
		if (p.length != 2 || p[0].isEmpty() || p[1].isEmpty()) {
			throw new IllegalArgumentException("Please enter two coordinates separated by a comma");
		}
		if (!degrees) {
			return new double[] { GeoAreaDialog.parse(p[0], false, "", ""), GeoAreaDialog.parse(p[1], false, "", "") };
		}
		String a = p[0].toUpperCase(java.util.Locale.ROOT);
		if (a.contains("N") || a.contains("S")) {
			p = new String[] { p[1], p[0] };
		}
		double lon = GeoAreaDialog.parse(p[0], true, "W", "E"), lat = GeoAreaDialog.parse(p[1], true, "S", "N");
		if (Math.abs(lat) > 90 || Math.abs(lon) > 360) {
			throw new IllegalArgumentException("The latitude must be within 90° and the longitude within 360°");
		}
		return new double[] { lon, lat };
	}

	private static Group group(Composite c, String text, int columns) {
		Group g = new Group(c, SWT.NONE);
		g.setText(text);
		g.setLayout(new GridLayout(columns, false));
		g.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, false));
		return g;
	}

	private static Label row(Composite c, String title) {
		new Label(c, SWT.NONE).setText(title);
		Label l = new Label(c, SWT.NONE);
		l.setLayoutData(fill());
		return l;
	}

	private static Button button(Composite c, String text, Runnable action) {
		Button b = new Button(c, SWT.PUSH);
		b.setText(text);
		b.addListener(SWT.Selection, e -> action.run());
		return b;
	}

	private static Button check(Composite c, String text, boolean value, java.util.function.Consumer<Boolean> change) {
		Button b = new Button(c, SWT.CHECK);
		b.setText(text);
		b.setSelection(value);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, ((GridLayout) c.getLayout()).numColumns, 1));
		b.addListener(SWT.Selection, e -> {
			change.accept(b.getSelection());
			GeoCanvas.repaintAll();
		});
		return b;
	}

	private static void async(Runnable r) {
		Display d = Display.getDefault();
		if (!d.isDisposed()) {
			d.asyncExec(r);
		}
	}
}
