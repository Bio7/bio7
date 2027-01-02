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

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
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
	/* The unit of the ImageJ measurements (m, cm, mm, km; ft, in, yd, mi) */
	private Combo unit;
	private StyledText selection;
	private Button copyText, copyWktMap, copyWktLonLat, area, roisToImage, copyPosition;
	private Combo grid;
	private Button scaleBar, northArrow, autoOpen, wheelZoom, zoomSelection, fullExtent, goTo;
	private Combo scale;
	private double shownScale = Double.NaN;
	/* The user types a scale (the field keeps the focus after a choice, buttons take no focus on macOS) */
	private boolean scaleTyped;

	/* The scales of the list (denominators) */
	private static final int[] SCALES = { 500, 1000, 2500, 5000, 10000, 25000, 50000, 100000, 250000, 500000, 1000000, 2500000, 5000000, 10000000, 25000000,
			50000000 };

	private ImagePlus current, active;
	/* The georeference of an image changed (e.g., passed to a new image): show it again */
	private static volatile boolean changed;
	/* The ROIs of the ROI Manager seen (new ROIs without a grid get the grid of the active image) */
	private final java.util.Set<Roi> seenRois = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
	private RoiManager seenManager;
	private int seenCount = -1;
	private boolean roisStarted;
	/* The last cursor position (the value follows slice changes and edits) */
	private ImagePlus cursorImp;
	private double cursorX, cursorY;
	private Font bold;
	private Runnable relayout = () -> {
	};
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

	/** The georeference of an image changed: the panel shows it again. */
	static void georeferenceChanged() {
		changed = true;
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
		ScrolledComposite sc = new ScrolledComposite(parent, SWT.V_SCROLL);
		Composite c = new Composite(sc, SWT.NONE);
		GridLayout cl = new GridLayout(1, false);
		cl.marginWidth = 6;
		cl.marginHeight = 6;
		cl.verticalSpacing = 6;
		c.setLayout(cl);

		image = new Label(c, SWT.WRAP);
		FontData[] fd = image.getFont().getFontData();
		for (FontData f : fd) {
			f.setStyle(SWT.BOLD);
		}
		bold = new Font(image.getDisplay(), fd);
		image.setFont(bold);
		image.setLayoutData(wrap());
		crs = new Label(c, SWT.WRAP);
		crs.setLayoutData(wrap());
		Composite unitRow = new Composite(c, SWT.NONE);
		GridLayout ul = new GridLayout(2, false);
		ul.marginWidth = 0;
		ul.marginHeight = 0;
		unitRow.setLayout(ul);
		unitRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		new Label(unitRow, SWT.NONE).setText("Measurement unit:");
		unit = new Combo(unitRow, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(unit);
		unit.setToolTipText("The unit of the ImageJ measurements of this image (Measure, Analyze Particles, scale bar, profiles), e.g. mm for an "
				+ "orthophoto with millimetre pixels. The position on the map stays; map coordinates stay in the unit of the coordinate system. "
				+ "Only for projected coordinate systems (metres or feet).");
		unit.addListener(SWT.Selection, e -> setUnit());

		Group cur = group(c, "Cursor", 2);
		pixel = row(cur, "Pixel:");
		map = row(cur, "Map:");
		lonLat = row(cur, "Lon/Lat:");
		dms = row(cur, "");
		value = row(cur, "Value:");
		Composite posButtons = equalRow(cur, 2);
		((GridData) posButtons.getLayoutData()).horizontalSpan = 2;
		copyPosition = button(posButtons, "Copy Position", () -> copy(position));
		Button convert = button(posButtons, "Convert...", this::convert);
		convert.setToolTipText("Reprojects the image to another coordinate system (EPSG code, WKT, UTM zone) and converts the position or the points of the selection");

		Group sel = group(c, "Selection", 1);
		sel.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		selection = new StyledText(sel, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
		com.eco.bio7.util.Util.setReadableTextColors(selection);
		GridData sd = new GridData(SWT.FILL, SWT.FILL, true, true);
		sd.heightHint = 110;
		sd.widthHint = 80;
		selection.setLayoutData(sd);
		Composite buttons = equalRow(sel, 3);
		copyText = button(buttons, "Copy", () -> copy(result == null ? null : result.text()));
		copyText.setToolTipText("Copies the description of the selection");
		copyWktMap = button(buttons, "WKT (Map)", () -> copy(result == null ? null : result.wktMap()));
		copyWktMap.setToolTipText("Copies the selection as WKT in the map coordinates of the image");
		copyWktLonLat = button(buttons, "WKT (Lon/Lat)", () -> copy(result == null ? null : result.wktLonLat()));
		copyWktLonLat.setToolTipText("Copies the selection as WKT in longitude/latitude (WGS84)");
		area = button(sel, "Area from Coordinates...", this::areaFromCoordinates);
		area.setLayoutData(fill());
		area.setToolTipText("Creates a selection from west, east, south and north (longitude/latitude or other coordinates)");
		roisToImage = button(sel, "ROIs to This Image", this::roisToImage);
		roisToImage.setLayoutData(fill());
		roisToImage.setToolTipText("Moves the ROIs of the ROI Manager (the selected, else all) loaded or made on another georeferenced image to the grid of this image (\"Show All\" shows them in place)");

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
		Composite checks = equalRow(disp, 2);
		((GridData) checks.getLayoutData()).horizontalSpan = 2;
		scaleBar = check(checks, "Scale bar", GeoCanvas.scaleBar, b -> {
			GeoCanvas.scaleBar = b;
			PREFS.putBoolean("scaleBar", b);
		});
		scaleBar.setLayoutData(fill());
		northArrow = check(checks, "North arrow", GeoCanvas.northArrow, b -> {
			GeoCanvas.northArrow = b;
			PREFS.putBoolean("northArrow", b);
		});
		northArrow.setLayoutData(fill());
		grid.setLayoutData(fill());
		Group view = group(c, "Map View", 2);
		new Label(view, SWT.NONE).setText("Scale  1 :");
		scale = new Combo(view, SWT.DROP_DOWN);
		for (int sc2 : SCALES) {
			scale.add(scaleText(sc2));
		}
		GridData scd = fill();
		scd.widthHint = 60;
		scale.setLayoutData(scd);
		scale.setToolTipText("The map scale in the center of the view (a screen pixel of 0.28 mm as in WMS); enter or choose a scale to zoom");
		scale.addListener(SWT.DefaultSelection, e -> applyScale());
		scale.addListener(SWT.Selection, e -> applyScale());
		scale.addListener(SWT.KeyDown, e -> scaleTyped = true);
		scale.addListener(SWT.FocusOut, e -> scaleTyped = false);
		Composite zoom = equalRow(view, 3);
		((GridData) zoom.getLayoutData()).horizontalSpan = 2;
		zoomSelection = button(zoom, "Selection", () -> canvas(GeoZoom::zoomToSelection));
		zoomSelection.setToolTipText("Zooms to the selection");
		fullExtent = button(zoom, "Full Extent", () -> canvas(GeoZoom::fullExtent));
		fullExtent.setToolTipText("Shows the whole image");
		goTo = button(zoom, "Go to...", this::goTo);
		goTo.setToolTipText("Centers the view on a position (longitude/latitude or map coordinates)");
		GeoZoom.wheelZoom = PREFS.getBoolean("wheelZoom", false);
		wheelZoom = check(view, "Zoom with the mouse wheel at the cursor", GeoZoom.wheelZoom, b -> {
			GeoZoom.wheelZoom = b;
			PREFS.putBoolean("wheelZoom", b);
		});
		GeoZoom.installWheel(parent.getDisplay(), true);
		autoOpen = check(c, "Open this panel when a georeferenced raster is opened", PREFS.getBoolean("autoOpen", true), b -> PREFS.putBoolean("autoOpen", b));
		Button pass = check(c, "Georeference new images made with ImageJ", GeoTransfer.isAutomatic(),
				GeoTransfer::setAutomatic);
		pass.setToolTipText("Duplicate, crop, scale, filter, calculator, mask: a new image (not opened from a file) of the size of a georeferenced image, of its selection (crop) or of its extent (scaled) gets its georeference");

		sc.setContent(c);
		sc.setExpandHorizontal(true);
		sc.setExpandVertical(true);
		/* As wide as the view: the texts wrap (no horizontal scrolling) */
		relayout = () -> {
			if (!sc.isDisposed()) {
				c.layout(true, true);
				sc.setMinSize(c.computeSize(Math.max(160, sc.getClientArea().width), SWT.DEFAULT));
			}
		};
		sc.addListener(SWT.Resize, e -> relayout.run());

		/* The canvas of SWTImageJ */
		GeoCanvas.active = true;
		GeoCanvas.cursor = this::cursorMoved;
		GeoCanvas.attachAll();
		ImagePlus.addImageListener(imageListener);
		GeoTransfer.install();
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
			tagNewRois(imp);
			/* Without the layers hidden in the Layers view */
			GeoLayersView.enforce(imp);
			refreshValue();
			/* The row of the selected ROI in a sheet of the attributes */
			GeoAttributes.follow(imp != null ? imp.getRoi() : null);
			if (changed) {
				changed = false;
				updateImage();
			}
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
		if (bold != null) {
			bold.dispose();
		}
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
			crs.setText("Open a georeferenced raster in the GDAL view (Open > Raster in ImageJ...) or a point cloud as raster.");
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
		updateUnit();
		pixel.setText("");
		map.setText("");
		lonLat.setText("");
		dms.setText("");
		value.setText("");
		position = null;
		area.setEnabled(g != null);
		roisToImage.setEnabled(g != null);
		copyPosition.setEnabled(false);
		updateSelection();
		relayout.run();
	}

	/* The units of the current image (the calibration unit selected) */
	private void updateUnit() {
		if (unit == null || unit.isDisposed()) {
			return;
		}
		String[] units = current != null ? GdalImageJ.measurementUnits(current) : null;
		if (units == null) {
			String u = current != null ? current.getCalibration().getUnit() : "";
			unit.setItems(u == null || u.isBlank() ? new String[] { "-" } : new String[] { u });
			unit.select(0);
			unit.setEnabled(false);
			return;
		}
		unit.setItems(units);
		int i = java.util.Arrays.asList(units).indexOf(current.getCalibration().getUnit());
		unit.select(Math.max(0, i));
		unit.setEnabled(true);
	}

	/* Sets the measurement unit of the current image */
	private void setUnit() {
		if (current == null || !unit.isEnabled() || unit.getSelectionIndex() < 0) {
			return;
		}
		try {
			GdalImageJ.setMeasurementUnit(current, unit.getItem(unit.getSelectionIndex()));
			current.updateAndDraw();
		} catch (IllegalArgumentException e) {
			GeoAnalysis.info(unit.getShell(), "Measurement Unit", e.getMessage());
		}
		updateImage();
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
		cursorImp = imp;
		cursorX = x;
		cursorY = y;
		position = "Pixel: " + pixel.getText() + "\nMap: " + map.getText() + (l == null ? "" : "\nLon/Lat: " + lonLat.getText() + "\n" + dms.getText());
		copyPosition.setEnabled(true);
	}

	/* The value at the last cursor position: another slice (or edited pixels) */
	private void refreshValue() {
		ImagePlus imp = cursorImp;
		if (imp == null || value.isDisposed()) {
			return;
		}
		if (imp != current || imp.getWindow() == null && imp.getCanvas() == null) {
			cursorImp = null;
			return;
		}
		String v = value(imp, cursorX, cursorY);
		if (!v.equals(value.getText())) {
			value.setText(v);
		}
	}

	private static String value(ImagePlus imp, double x, double y) {
		int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
		if (ix < 0 || iy < 0 || ix >= imp.getWidth() || iy >= imp.getHeight()) {
			return "outside of the image";
		}
		double v = imp.getType() == ImagePlus.COLOR_RGB ? 0
				: imp.getProcessor() instanceof ij.process.DoubleProcessor dp ? dp.getd(ix, iy) : imp.getProcessor().getPixelValue(ix, iy);
		/* 64 bit: more digits */
		String fmt = imp.getBitDepth() == 64 ? "%.15g" : "%.6g";
		/* Of which slice (stacks) */
		String slice = imp.getStackSize() > 1 ? " (slice " + imp.getCurrentSlice() + " of " + imp.getStackSize() + ")" : "";
		/* A pyramid view: the value of the finest pixels it has loaded (the full resolution when zoomed in) */
		ij.gui.ViewportProvider provider = imp.getViewportProvider();
		if (provider != null) {
			int[] pos = imp.convertIndexToPosition(imp.getCurrentSlice());
			double[] pv = provider.getPixelValue(pos[0] - 1, pos[1] - 1, pos[2] - 1, x, y);
			if (pv != null) {
				String detail = pv[3] >= provider.getMaxDetail() - 1e-6 ? " (full resolution)" : " (" + (pv[3] == Math.rint(pv[3]) ? String.valueOf((long) pv[3]) : String.format(java.util.Locale.ROOT, "%.2g", pv[3])) + " x the image)";
				if (imp.getType() == ImagePlus.COLOR_RGB) {
					int c = (int) pv[0];
					return "RGB " + ((c >> 16) & 255) + ", " + ((c >> 8) & 255) + ", " + (c & 255) + detail;
				}
				if (Double.isNaN(pv[0])) {
					return "no data" + slice + detail;
				}
				return (pv[0] == Math.rint(pv[0]) && Math.abs(pv[0]) < 1e15 ? String.valueOf((long) pv[0]) : digits(fmt, pv[0])) + slice + detail;
			}
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			int[] rgb = imp.getPixel(ix, iy);
			return "RGB " + rgb[0] + ", " + rgb[1] + ", " + rgb[2];
		}
		if (Double.isNaN(v)) {
			return "no data" + slice;
		}
		return (v == Math.rint(v) && Math.abs(v) < 1e15 ? String.valueOf((long) v) : digits(fmt, v)) + slice;
	}

	/* A value with the significant digits of the format, without trailing zeros (64 bit: 15 digits) */
	private static String digits(String fmt, double v) {
		String t = String.format(java.util.Locale.ROOT, fmt, v);
		if (t.contains(".") && !t.contains("e")) {
			t = t.replaceFirst("0+$", "").replaceFirst("\\.$", "");
		}
		return t;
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

	/* A wrapping label (the width of the view) */
	private static GridData wrap() {
		GridData d = fill();
		d.widthHint = 80;
		return d;
	}

	/* A row of controls with equal widths */
	private static Composite equalRow(Composite parent, int columns) {
		Composite r = new Composite(parent, SWT.NONE);
		GridLayout l = new GridLayout(columns, true);
		l.marginWidth = 0;
		l.marginHeight = 0;
		r.setLayout(l);
		r.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		return r;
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
		if (scaleTyped && scale.isFocusControl()) {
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
		scaleTyped = false;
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

	/* The coordinate converter with the system of the image and the cursor position (or the selection) */
	private void convert() {
		ImagePlus imp = current;
		GeoReference g = imp == null ? null : GeoReference.of(imp);
		String text = null;
		if (g != null && cursorImp == imp) {
			double[] m = g.map(cursorX, cursorY);
			text = GeoConvert.format(m[0], g.geographic) + ", " + GeoConvert.format(m[1], g.geographic) + "\n";
		}
		GeoConvert.open(getSite().getShell(), imp, g, text);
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
		Label l = new Label(c, SWT.WRAP);
		l.setLayoutData(wrap());
		return l;
	}

	/*
	 * ROIs added to the ROI Manager without a grid (drawn by hand): the grid of the
	 * active georeferenced image. ROIs which were there when the panel was opened
	 * are not tagged.
	 */
	private void tagNewRois(ImagePlus imp) {
		RoiManager rm = RoiManager.getInstance();
		if (!roisStarted) {
			/* The ROIs when the panel is opened: as they are */
			roisStarted = true;
			seenManager = rm;
			if (rm != null) {
				RoiGrid.tagNew(rm, null, seenRois);
				seenCount = rm.getCount();
			}
			return;
		}
		if (rm == null) {
			seenManager = null;
			seenRois.clear();
			seenCount = -1;
			return;
		}
		int count = rm.getCount();
		if (rm != seenManager) {
			/* A new ROI Manager (e.g., opened by adding a ROI): all its ROIs are new */
			seenManager = rm;
			seenRois.clear();
			seenCount = -1;
		}
		if (count == seenCount) {
			return;
		}
		seenCount = count;
		ImagePlus target = imp != null && imp.getProperty(ij.gui.Plot.PROPERTY_KEY) == null && GdalExport.geoTransform(imp) != null ? imp : null;
		try {
			RoiGrid.tagNew(rm, target, seenRois);
		} catch (RuntimeException e) {
			/* The ROI Manager changed meanwhile: again at the next tick */
			seenCount = -1;
		}
	}

	/* The ROIs of the ROI Manager on the grid of the current image */
	private void roisToImage() {
		ImagePlus imp = current;
		RoiManager rm = RoiManager.getInstance();
		Shell shell = getSite().getShell();
		if (imp == null || GeoReference.of(imp) == null) {
			MessageDialog.openInformation(shell, "ROIs to This Image", "Please select a georeferenced image.");
			return;
		}
		if (rm == null || rm.getCount() == 0) {
			MessageDialog.openInformation(shell, "ROIs to This Image", "The ROI Manager has no ROIs.");
			return;
		}
		int[] n = RoiGrid.moveToImage(rm, imp);
		String text = n[0] + (n[0] == 1 ? " ROI" : " ROIs") + " moved to the grid of " + imp.getTitle()
				+ (n[2] > 0 ? ", " + n[2] + " already on it" : "")
				+ (n[1] > 0 ? ", " + n[1] + " without a georeference (made by hand or loaded before; not moved)" : "");
		System.out.println("Geo: " + text);
		if (n[0] == 0) {
			MessageDialog.openInformation(shell, "ROIs to This Image", text + ".");
		}
		imp.updateAndDraw();
	}

	private static Button button(Composite c, String text, Runnable action) {
		Button b = new Button(c, SWT.PUSH);
		b.setText(text);
		b.setLayoutData(fill());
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
