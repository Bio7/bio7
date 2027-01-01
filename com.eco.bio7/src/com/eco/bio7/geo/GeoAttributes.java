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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jface.window.Window;
import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.nebula.widgets.grid.GridColumn;
import org.eclipse.nebula.widgets.grid.GridItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.rbridge.Bio7Grid;
import com.eco.bio7.rbridge.GridHistory;
import com.eco.bio7.rbridge.RTable;
import com.eco.bio7.rbridge.Spread;

import ij.ImagePlus;
import ij.IJ;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;
import ij.process.ImageProcessor;
import ij.process.ImageStatistics;

/**
 * The attributes of the ROIs (their properties, e.g. of an imported vector
 * layer, of R or Python) as a sheet of the Table view: a row for each ROI of
 * the ROI Manager with the columns ROI (the number of the row's ROI), name,
 * group, type and a column for each property, optionally with measurements
 * (area, perimeter or length, mean, min, max of the image). Edits of the sheet
 * (cells, paste, undo, redo) are written back to the ROIs; a click on a row
 * selects its ROI and a ROI selected on the image marks its row. The export of
 * the ROIs (vector files, KML, R, Python) writes the properties as columns.
 */
final class GeoAttributes {

	private static final String TITLE_TO = "ROI Attributes to the Table";
	private static final String TITLE_FROM = "Table to ROI Attributes";
	/* The data key of a linked sheet */
	private static final String KEY = "com.eco.bio7.geo.attributes";
	/* A stable id of a ROI (the ROI Manager replaces ROIs by clones, which keep their properties) */
	static final String ID = "geo_id";
	private static final String ROI = "ROI", NAME = "name", GROUP = "group", TYPE = "type";
	/* The properties of the measurements (the order of the columns) */
	static final List<String> MEASURES = List.of("area_m2", "area", "perimeter_m", "perimeter", "length_m", "length", "mean", "min", "max");
	private static long nextId = System.currentTimeMillis();
	/* The id of the ROI marked last (follow) */
	private static String followed;

	/* A sheet linked to the ROIs: the image (title for the name), the ids of the ROIs by ROI number - 1 */
	private static final class Link {
		final String image;
		final List<String> ids = new ArrayList<>();
		/* All ROIs of the ROI Manager (new ROIs are added to the sheet), else a selection */
		final boolean all;

		Link(String image, boolean all) {
			this.image = image;
			this.all = all;
		}
	}

	private GeoAttributes() {
	}

	/** The stable id of a ROI (a property, created on demand; kept by the clones of the ROI Manager). */
	static synchronized String id(Roi r) {
		String id = r.getProperty(ID);
		if (id == null) {
			id = Long.toString(nextId++, 36);
			r.setProperty(ID, id);
		}
		return id;
	}

	/* ---------------------------------------------------------------- ROIs to the table */

	/** Asks for the options and shows the attributes of the ROIs as a sheet. */
	static void toTable(Shell shell) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || rm.getCount() == 0) {
			GeoAnalysis.info(shell, TITLE_TO, "There are no ROIs in the ROI Manager (e.g., use \"Vector as ROIs\" to import a vector layer with its attributes).");
			return;
		}
		ImagePlus imp = WindowManager.getCurrentImage();
		GeoReference g = imp == null ? null : GeoReference.of(imp);
		int[] sel = rm.getSelectedIndexes();
		boolean selection = sel.length > 0 && sel.length < rm.getCount();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE_TO,
				rm.getCount() + " ROIs in the ROI Manager" + (imp != null ? ", image " + imp.getTitle() : "")
						+ ". A row for each ROI; edits of the sheet are written to the ROIs (exported with them, e.g. to R and Python).",
				"Show");
		int only = d.check("Only the selected ROIs" + (selection ? " (" + sel.length + ")" : ""), false, null);
		int measure = d.check("Measurements: area, perimeter or length" + (g != null && g.hasLonLat() ? " (geodesic)" : "") + "; mean, min, max of the image", false,
				"Stored as properties of the ROIs (area_m2, perimeter_m, length_m, mean, min, max): exported with them; again to update them");
		d.onChange(x -> {
			x.enable(only, selection);
			x.enable(measure, imp != null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		List<Integer> indexes = new ArrayList<>();
		if (selection && d.bool(only)) {
			for (int i : sel) {
				indexes.add(i);
			}
		} else {
			for (int i = 0; i < rm.getCount(); i++) {
				indexes.add(i);
			}
		}
		List<Roi> rois = new ArrayList<>();
		for (int i : indexes) {
			rois.add(rm.getRoi(i));
		}
		int measured = 0;
		if (imp != null && d.bool(measure)) {
			measured = measure(rois, imp, g, true);
		}
		show(rois, imp != null ? imp.getTitle() : "ROI Manager", indexes.size() == rm.getCount());
		System.out.println("Geo: attributes of " + rois.size() + " ROIs in the table" + (measured > 0 ? " (" + measured + " measured on " + imp.getTitle() + ")" : ""));
	}

	/**
	 * Refreshes the open sheet of the image (e.g. after new ROIs from R or Python)
	 * with all ROIs of the ROI Manager; nothing if there is none. UI thread.
	 */
	static void refresh(ImagePlus imp) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || imp == null || find(imp.getTitle()) == null) {
			return;
		}
		List<Roi> rois = new ArrayList<>();
		for (int i = 0; i < rm.getCount(); i++) {
			rois.add(rm.getRoi(i));
		}
		show(rois, imp.getTitle(), true);
	}

	/** Shows (or refills) the sheet of the image with all ROIs of the ROI Manager. UI thread. */
	static void showAll(ImagePlus imp) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || imp == null) {
			return;
		}
		List<Roi> rois = new ArrayList<>();
		for (int i = 0; i < rm.getCount(); i++) {
			rois.add(rm.getRoi(i));
		}
		show(rois, imp.getTitle(), true);
	}

	/** Shows the attributes of some ROIs (e.g., of a layer of the Layers view) in the sheet of the image. UI thread. */
	static void showRois(List<Roi> rois, ImagePlus imp) {
		if (!rois.isEmpty()) {
			show(rois, imp != null ? imp.getTitle() : "ROI Manager", false);
		}
	}

	/* The sheet of the image (created or refilled) */
	private static void show(List<Roi> rois, String image, boolean all) {
		IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
		try {
			page.showView(RTable.ID, null, IWorkbenchPage.VIEW_VISIBLE);
		} catch (PartInitException e) {
			throw new IllegalStateException("The Table view can't be opened: " + e.getMessage());
		}
		CTabFolder folder = RTable.getTabFolder();
		/* The columns: the fixed ones, then the properties in the order of the ROIs */
		List<String> columns = new ArrayList<>(List.of(ROI, NAME, GROUP, TYPE));
		Set<String> keys = new LinkedHashSet<>();
		Link link = new Link(image, all);
		for (Roi r : rois) {
			link.ids.add(id(r));
			/* The declared fields of a vector layer (also without values) */
			keys.addAll(GeoVectorLayer.types(r).keySet());
			keys.addAll(GdalExport.attributes(r).keySet());
		}
		/* The order of an open sheet (e.g., a column added by the user), then the new properties, the measurements last */
		Grid grid = find(image);
		if (grid != null) {
			for (String h : header(grid)) {
				if (keys.contains(h) && !columns.contains(h)) {
					columns.add(h);
				}
			}
		}
		for (String k : keys) {
			if (!columns.contains(k) && !MEASURES.contains(k)) {
				columns.add(k);
			}
		}
		for (String k : MEASURES) {
			if (keys.contains(k) && !columns.contains(k)) {
				columns.add(k);
			}
		}
		CTabItem tab = null;
		if (grid == null) {
			grid = new Spread().spread(folder, columns.size(), rois.size(), "Attributes: " + image);
			install(grid);
		}
		for (CTabItem t : folder.getItems()) {
			if (t.getData() == grid) {
				tab = t;
			}
		}
		grid.setData(KEY, link);
		/* Deleted rows delete their ROIs */
		Grid sheet = grid;
		grid.setData(RTable.ROWS_DELETED, (java.util.function.Consumer<int[]>) rows -> deleteRows(sheet, rows));
		watch();
		grid.setRedraw(false);
		try {
			while (grid.getColumnCount() > columns.size()) {
				grid.getColumn(grid.getColumnCount() - 1).dispose();
			}
			while (grid.getColumnCount() < columns.size()) {
				new GridColumn(grid, SWT.NONE).setWidth(50);
			}
			grid.disposeAllItems();
			for (int i = 0; i < rois.size(); i++) {
				new GridItem(grid, SWT.NONE);
			}
			/* The declared types of the fields (vector layers): in the tooltips of the headers, the values checked */
			Map<String, String> declared = new LinkedHashMap<>();
			for (Roi r : rois) {
				GeoVectorLayer.types(r).forEach(declared::putIfAbsent);
			}
			for (int c = 0; c < columns.size(); c++) {
				grid.getColumn(c).setText(columns.get(c));
				String type = declared.get(columns.get(c));
				grid.getColumn(c).setHeaderTooltip(type != null ? columns.get(c) + ": " + GeoVectorLayer.formatHint(type) : null);
			}
			for (int i = 0; i < rois.size(); i++) {
				Roi r = rois.get(i);
				GridItem item = grid.getItem(i);
				Map<String, String> a = GdalExport.attributes(r);
				item.setText(0, String.valueOf(i + 1));
				item.setText(1, r.getName() != null ? r.getName() : "");
				item.setText(2, r.getGroup() > 0 ? String.valueOf(r.getGroup()) : "");
				item.setText(3, r.getTypeAsString());
				Map<String, String> types = GeoVectorLayer.types(r);
				for (int c = 4; c < columns.size(); c++) {
					String v = a.get(columns.get(c));
					item.setText(c, v != null ? v : "");
					check(item, c, types.get(columns.get(c)), v);
				}
			}
			/* The row header (the row numbers) is not sized again after the rows are replaced: else its numbers are drawn over the first column */
			org.eclipse.swt.graphics.GC gc = new org.eclipse.swt.graphics.GC(grid);
			try {
				gc.setFont(grid.getFont());
				grid.setItemHeaderWidth(Math.max(30, gc.textExtent(String.valueOf(Math.max(1, rois.size()))).x + 16));
			} finally {
				gc.dispose();
			}
		} finally {
			grid.setRedraw(true);
		}
		Bio7Grid.fitColumns(grid, true);
		GridHistory.clear(grid);
		RTable.setGrid(grid);
		if (tab != null) {
			folder.setSelection(tab);
		}
	}

	/* The listeners of a linked sheet: the edits to the ROIs, a click selects the ROI */
	private static void install(Grid grid) {
		grid.addListener(GridHistory.CELLS_CHANGED, e -> {
			@SuppressWarnings("unchecked")
			List<Point> cells = (List<Point>) e.data;
			/* A structural change (e.g., a column renamed or deleted): all columns, the properties without a column removed */
			write(grid, cells, cells == null);
		});
		grid.addListener(SWT.Selection, e -> select(grid));
		/* Today and now in the selected cells (e.g., the date of a field record) */
		org.eclipse.swt.widgets.Menu menu = grid.getMenu();
		if (menu != null) {
			new org.eclipse.swt.widgets.MenuItem(menu, SWT.SEPARATOR);
			org.eclipse.swt.widgets.MenuItem today = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
			today.setText("Insert Today");
			today.addListener(SWT.Selection, e -> insert(grid, "Insert Today", java.time.LocalDate.now().toString()));
			org.eclipse.swt.widgets.MenuItem now = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
			now.setText("Insert Now");
			now.addListener(SWT.Selection, e -> insert(grid, "Insert Now",
					java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))));
		}
	}

	/* A value in the selected cells of the attributes (not in the columns ROI, name, group and type); undoable */
	private static void insert(Grid grid, String label, String value) {
		List<Point> cells = new ArrayList<>();
		for (Point p : grid.getCellSelection()) {
			if (p.x >= 4 && p.y >= 0 && p.y < grid.getItemCount()) {
				cells.add(p);
			}
		}
		GridHistory history = GridHistory.of(grid);
		if (cells.isEmpty() || history == null) {
			return;
		}
		history.recordCells(label, cells, () -> {
			for (Point p : cells) {
				grid.getItem(p.y).setText(p.x, value);
			}
		});
		grid.redraw();
	}

	/* Invalid values of a declared type: a light red cell with the reason as tooltip */
	private static org.eclipse.swt.graphics.Color invalidLight, invalidDark;

	/*
	 * Checks a cell of a declared type: the value in its standard form (the value
	 * itself if it doesn't fit: the cell is marked)
	 */
	private static String check(GridItem item, int column, String type, String v) {
		String value = v == null ? "" : v.trim();
		if (type == null || type.equals("text")) {
			item.setBackground(column, null);
			item.setToolTipText(column, null);
			return value;
		}
		try {
			String n = GeoVectorLayer.normalized(GeoVectorLayer.fieldType(type), value);
			item.setBackground(column, null);
			item.setToolTipText(column, null);
			return n;
		} catch (IllegalArgumentException e) {
			if (invalidLight == null) {
				invalidLight = new org.eclipse.swt.graphics.Color(255, 205, 205);
				invalidDark = new org.eclipse.swt.graphics.Color(120, 45, 45);
			}
			org.eclipse.swt.graphics.RGB bg = item.getParent().getBackground().getRGB();
			boolean dark = bg.red * 0.3 + bg.green * 0.59 + bg.blue * 0.11 < 128;
			item.setBackground(column, dark ? invalidDark : invalidLight);
			item.setToolTipText(column, e.getMessage());
			return value;
		}
	}

	/* The linked sheet of an image (by the title), null if none is open */
	private static Grid find(String image) {
		CTabFolder folder = RTable.getTabFolder();
		if (folder == null || folder.isDisposed()) {
			return null;
		}
		for (CTabItem t : folder.getItems()) {
			if (t.getData() instanceof Grid grid && !grid.isDisposed() && grid.getData(KEY) instanceof Link l && l.image.equals(image)) {
				return grid;
			}
		}
		return null;
	}

	/* ---------------------------------------------------------------- measurements */

	/**
	 * Measures again the ROIs with measurements (e.g. the features of R or Python
	 * that update their ROIs: a changed geometry, or values copied with a row) on
	 * the image; the others stay unmeasured.
	 *
	 * @return the number of measured ROIs
	 */
	static int remeasure(List<Roi> rois, ImagePlus imp) {
		return remeasure(rois, null, imp);
	}

	/**
	 * Like {@link #remeasure(List, ImagePlus)}, layers: the layer of each ROI (the
	 * same order, null without): a ROI without measurements (e.g. a new row of R
	 * or Python, its values NA) is measured too if other ROIs of its layer have
	 * measurements.
	 */
	static int remeasure(List<Roi> rois, List<String> layers, ImagePlus imp) {
		java.util.Set<String> measuredLayers = new java.util.HashSet<>();
		for (int i = 0; i < rois.size(); i++) {
			if (layers != null && measured(rois.get(i))) {
				measuredLayers.add(layers.get(i));
			}
		}
		List<Roi> measure = new ArrayList<>();
		for (int i = 0; i < rois.size(); i++) {
			if (measured(rois.get(i)) || layers != null && measuredLayers.contains(layers.get(i))) {
				measure.add(rois.get(i));
			}
		}
		return measure.isEmpty() ? 0 : measure(measure, imp, GeoReference.of(imp), true);
	}

	/* A measurement as property */
	private static boolean measured(Roi r) {
		for (String k : MEASURES) {
			if (r.getProperty(k) != null) {
				return true;
			}
		}
		return false;
	}

	/*
	 * Area, perimeter or length (geodesic for longitude/latitude, else map units;
	 * pixels without georeference) and mean, min, max of the image (current slice)
	 * as properties of the ROIs
	 */
	/**
	 * The area, the perimeter or the length of the ROIs (geodesic for
	 * longitude/latitude, else map units) as properties (e.g., the features of a
	 * vector layer); the names of the measurements of each ROI.
	 */
	static void measureGeometry(List<Roi> rois, ImagePlus imp) {
		measure(rois, imp, GeoReference.of(imp), false);
	}

	/**
	 * Like {@link #measureGeometry(List, ImagePlus)}, also the mean, minimum and
	 * maximum of the image (current slice) in the areas or along the lines.
	 */
	static void measureWithValues(List<Roi> rois, ImagePlus imp) {
		measure(rois, imp, GeoReference.of(imp), true);
	}

	/** The names of the measurements (properties) of a ROI. */
	static List<String> measurements(Roi r) {
		List<String> m = new ArrayList<>();
		for (String k : MEASURES) {
			if (r.getProperty(k) != null) {
				m.add(k);
			}
		}
		return m;
	}

	private static int measure(List<Roi> rois, ImagePlus imp, GeoReference g, boolean values) {
		List<Roi> onImage = RoiGrid.onImage(rois, imp);
		ImageProcessor ip = imp.getProcessor();
		int n = 0;
		for (int i = 0; i < rois.size(); i++) {
			Roi r = rois.get(i), m = i < onImage.size() ? onImage.get(i) : r;
			for (String k : MEASURES) {
				r.setProperty(k, null);
			}
			if (g != null) {
				GeoMeasure.Result res = GeoMeasure.measure(m, g);
				String suffix = res.geodesic() ? "_m" : "";
				if (!Double.isNaN(res.area())) {
					r.setProperty("area" + (res.geodesic() ? "_m2" : ""), GeoAnalysis.number(res.area()));
				}
				if (!Double.isNaN(res.length())) {
					r.setProperty((m.isArea() ? "perimeter" : "length") + suffix, GeoAnalysis.number(res.length()));
				}
			} else if (m.isArea()) {
				r.setProperty("area", GeoAnalysis.number(m.getStatistics().pixelCount));
			}
			if (!values) {
				n++;
				continue;
			}
			ip.resetRoi();
			ImageStatistics s;
			if (m.isArea() || m.isLine()) {
				ip.setRoi(m.isArea() ? m : null);
				s = m.isArea() ? ImageStatistics.getStatistics(ip, ImageStatistics.MEAN | ImageStatistics.MIN_MAX, null) : null;
				if (m.isLine()) {
					/* The values along the line (every pixel, interpolated; only inside of the image) */
					ij.process.FloatPolygon p = m.getInterpolatedPolygon(1.0, false);
					double sum = 0, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
					int k = 0;
					for (int j = 0; j < p.npoints; j++) {
						if (p.xpoints[j] < 0 || p.ypoints[j] < 0 || p.xpoints[j] > ip.getWidth() - 1 || p.ypoints[j] > ip.getHeight() - 1) {
							continue;
						}
						double v = ip.getInterpolatedValue(p.xpoints[j], p.ypoints[j]);
						if (!Double.isNaN(v)) {
							sum += v;
							min = Math.min(min, v);
							max = Math.max(max, v);
							k++;
						}
					}
					if (k > 0) {
						r.setProperty("mean", GeoAnalysis.number(sum / k));
						r.setProperty("min", GeoAnalysis.number(min));
						r.setProperty("max", GeoAnalysis.number(max));
					}
				}
			} else {
				/* Points: the values at the points */
				java.awt.Polygon p = m.getPolygon();
				double sum = 0, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
				int k = 0;
				for (int j = 0; j < p.npoints; j++) {
					if (p.xpoints[j] >= 0 && p.ypoints[j] >= 0 && p.xpoints[j] < ip.getWidth() && p.ypoints[j] < ip.getHeight()) {
						double v = ip.getPixelValue(p.xpoints[j], p.ypoints[j]);
						if (!Double.isNaN(v)) {
							sum += v;
							min = Math.min(min, v);
							max = Math.max(max, v);
							k++;
						}
					}
				}
				if (k > 0) {
					r.setProperty("mean", GeoAnalysis.number(sum / k));
					r.setProperty("min", GeoAnalysis.number(min));
					r.setProperty("max", GeoAnalysis.number(max));
				}
				s = null;
			}
			if (s != null && s.pixelCount > 0) {
				r.setProperty("mean", GeoAnalysis.number(s.mean));
				r.setProperty("min", GeoAnalysis.number(s.min));
				r.setProperty("max", GeoAnalysis.number(s.max));
			}
			ip.resetRoi();
			n++;
		}
		return n;
	}

	/* ---------------------------------------------------------------- the table to the ROIs */

	/**
	 * Writes the current sheet to the ROIs: a linked sheet by the ROI numbers, else
	 * a sheet with a column "name" by the names of the ROIs (e.g. a result of R);
	 * properties without a column are removed (linked sheets).
	 */
	static void fromTable(Shell shell) {
		Grid grid = RTable.getGrid();
		RoiManager rm = RoiManager.getInstance2();
		if (grid == null || grid.isDisposed() || rm == null || rm.getCount() == 0) {
			GeoAnalysis.info(shell, TITLE_FROM, "Please open a sheet of ROI attributes (\"" + TITLE_TO + "\") or a table with a column \"name\", and the ROIs in the ROI Manager.");
			return;
		}
		int[] r;
		if (grid.getData(KEY) instanceof Link) {
			r = write(grid, null, true);
		} else {
			r = join(grid, rm);
			if (r == null) {
				GeoAnalysis.info(shell, TITLE_FROM, "The sheet has no column \"name\" (the names of the ROIs) and isn't a sheet of \"" + TITLE_TO + "\".");
				return;
			}
		}
		System.out.println("Geo: attributes of " + r[0] + " ROIs from the table" + (r[1] > 0 ? " (" + r[1] + " rows without ROI)" : ""));
		if (r[0] == 0) {
			GeoAnalysis.info(shell, TITLE_FROM, "No row of the sheet belongs to a ROI of the ROI Manager.");
		}
	}

	/*
	 * Writes cells (null: all) of a linked sheet to the ROIs; all: also removes
	 * properties without a column. Returns {ROIs written, rows without ROI}.
	 */
	private static int[] write(Grid grid, List<Point> cells, boolean all) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || grid.isDisposed() || !(grid.getData(KEY) instanceof Link link)) {
			return new int[2];
		}
		List<String> header = header(grid);
		int roiColumn = header.indexOf(ROI);
		if (roiColumn < 0) {
			return new int[2];
		}
		Map<String, Integer> byId = ids(rm);
		/* The columns of each row */
		Map<Integer, Set<Integer>> rows = new LinkedHashMap<>();
		if (cells == null) {
			Set<Integer> allColumns = new TreeSet<>();
			for (int c = 0; c < header.size(); c++) {
				allColumns.add(c);
			}
			for (int i = 0; i < grid.getItemCount(); i++) {
				rows.put(i, allColumns);
			}
		} else {
			for (Point p : cells) {
				rows.computeIfAbsent(p.y, k -> new TreeSet<>()).add(p.x);
			}
		}
		int written = 0, missing = 0;
		for (Map.Entry<Integer, Set<Integer>> e : rows.entrySet()) {
			if (e.getKey() >= grid.getItemCount()) {
				continue;
			}
			GridItem item = grid.getItem(e.getKey());
			int number;
			try {
				number = Integer.parseInt(item.getText(roiColumn).trim());
			} catch (NumberFormatException ex) {
				if (!rowEmpty(item, header.size())) {
					missing++;
				}
				continue;
			}
			Integer index = number >= 1 && number <= link.ids.size() ? byId.get(link.ids.get(number - 1)) : null;
			if (index == null) {
				missing++;
				continue;
			}
			apply(rm, index, item, header, e.getValue(), all);
			written++;
		}
		return new int[] { written, missing };
	}

	/* A sheet with a column "name": the rows by the names of the ROIs (the first ROI of a name) */
	private static int[] join(Grid grid, RoiManager rm) {
		List<String> header = header(grid);
		int nameColumn = header.indexOf(NAME);
		if (nameColumn < 0) {
			return null;
		}
		Map<String, Integer> byName = new HashMap<>();
		for (int i = rm.getCount() - 1; i >= 0; i--) {
			String n = rm.getRoi(i).getName();
			if (n != null) {
				byName.put(n, i);
			}
		}
		Set<Integer> columns = new TreeSet<>();
		for (int c = 0; c < header.size(); c++) {
			if (c != nameColumn) {
				columns.add(c);
			}
		}
		int written = 0, missing = 0;
		for (int i = 0; i < grid.getItemCount(); i++) {
			GridItem item = grid.getItem(i);
			String n = item.getText(nameColumn).trim();
			if (n.isEmpty()) {
				continue;
			}
			Integer index = byName.get(n);
			if (index == null) {
				missing++;
				continue;
			}
			apply(rm, index, item, header, columns, false);
			written++;
		}
		return new int[] { written, missing };
	}

	/* The cells of a row as properties of the ROI (name: renames the ROI; ROI, group, type: read only) */
	private static void apply(RoiManager rm, int index, GridItem item, List<String> header, Set<Integer> columns, boolean all) {
		Roi roi = rm.getRoi(index);
		Set<String> present = new LinkedHashSet<>();
		for (int c : columns) {
			if (c >= header.size()) {
				continue;
			}
			String h = header.get(c);
			String v = item.getText(c).trim();
			if (h.isEmpty() || h.equals(ROI) || h.equals(GROUP) || h.equals(TYPE) || h.startsWith("geo_")) {
				continue;
			}
			if (h.equals(NAME)) {
				if (!v.isEmpty() && !v.equals(roi.getName())) {
					rm.rename(index, v);
				}
				continue;
			}
			/* An unused column of the sheet (A, B, ...) */
			if (v.isEmpty() && h.equals(Bio7Grid.columnName(c))) {
				continue;
			}
			present.add(h);
			/* A value of a declared type in its standard form (e.g. 28.12.2026: 2026-12-28), else marked */
			String type = GeoVectorLayer.types(roi).get(h);
			String n = check(item, c, type, v);
			if (!n.equals(v)) {
				item.setText(c, n);
			}
			roi.setProperty(h, n.isEmpty() ? null : n);
		}
		if (all) {
			for (String k : GdalExport.attributes(roi).keySet()) {
				if (!present.contains(k)) {
					roi.setProperty(k, null);
				}
			}
		}
	}

	/* ---------------------------------------------------------------- deletions */

	/* Deleted rows of a linked sheet: their ROIs are deleted from the ROI Manager, the sheet is filled again */
	private static void deleteRows(Grid grid, int[] rows) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || grid.isDisposed() || !(grid.getData(KEY) instanceof Link link)) {
			return;
		}
		int roiColumn = header(grid).indexOf(ROI);
		Map<String, Integer> byId = ids(rm);
		Set<Integer> delete = new TreeSet<>(java.util.Collections.reverseOrder());
		for (int row : rows) {
			if (roiColumn < 0 || row < 0 || row >= grid.getItemCount()) {
				continue;
			}
			try {
				int number = Integer.parseInt(grid.getItem(row).getText(roiColumn).trim());
				Integer index = number >= 1 && number <= link.ids.size() ? byId.get(link.ids.get(number - 1)) : null;
				if (index != null) {
					delete.add(index);
				}
			} catch (NumberFormatException e) {
				/* A row without ROI */
			}
		}
		/* From the last index (the indices of the others stay valid) */
		for (int index : delete) {
			rm.delete(index);
		}
		ImagePlus imp = WindowManager.getImage(link.image);
		if (imp != null) {
			imp.deleteRoi();
			rm.runCommand(imp, "Show All");
		}
		update(grid, link, rm);
		IJ.showStatus(delete.size() + " ROI" + (delete.size() == 1 ? "" : "s") + " deleted");
	}

	/* The ROIs of a linked sheet again (deleted ROIs removed, new ROIs added if the sheet shows all) */
	private static void update(Grid grid, Link link, RoiManager rm) {
		Map<String, Integer> byId = ids(rm);
		List<Roi> rois = new ArrayList<>();
		if (link.all) {
			for (int i = 0; i < rm.getCount(); i++) {
				rois.add(rm.getRoi(i));
			}
		} else {
			for (String id : link.ids) {
				Integer i = byId.get(id);
				if (i != null) {
					rois.add(rm.getRoi(i));
				}
			}
		}
		show(rois, link.image, link.all);
	}

	/* Follows the ROI Manager (it has no listener): deleted (and for all, new) ROIs update the linked sheets */
	private static boolean watching;

	private static void watch() {
		if (watching) {
			return;
		}
		watching = true;
		org.eclipse.swt.widgets.Display.getDefault().timerExec(700, GeoAttributes::check);
	}

	private static void check() {
		CTabFolder folder = RTable.getTabFolder();
		List<Grid> linked = new ArrayList<>();
		if (folder != null && !folder.isDisposed()) {
			for (CTabItem t : folder.getItems()) {
				if (t.getData() instanceof Grid grid && !grid.isDisposed() && grid.getData(KEY) instanceof Link) {
					linked.add(grid);
				}
			}
		}
		if (linked.isEmpty()) {
			/* No linked sheet: started again by the next sheet */
			watching = false;
			return;
		}
		RoiManager rm = RoiManager.getInstance2();
		for (Grid grid : linked) {
			Link link = (Link) grid.getData(KEY);
			if (changed(link, rm)) {
				if (rm == null) {
					show(new ArrayList<>(), link.image, link.all);
				} else {
					update(grid, link, rm);
				}
			}
		}
		org.eclipse.swt.widgets.Display.getDefault().timerExec(700, GeoAttributes::check);
	}

	/* A ROI of the sheet deleted, or (all) a ROI added or the order changed */
	private static boolean changed(Link link, RoiManager rm) {
		if (rm == null) {
			return !link.ids.isEmpty();
		}
		int count = rm.getCount();
		if (link.all) {
			if (count != link.ids.size()) {
				return true;
			}
			for (int i = 0; i < count; i++) {
				if (!link.ids.get(i).equals(rm.getRoi(i).getProperty(ID))) {
					return true;
				}
			}
			return false;
		}
		Map<String, Integer> byId = ids(rm);
		for (String id : link.ids) {
			if (!byId.containsKey(id)) {
				return true;
			}
		}
		return false;
	}

	/* ---------------------------------------------------------------- selection */

	/* A click on a row selects its ROI */
	private static void select(Grid grid) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || !(grid.getData(KEY) instanceof Link link)) {
			return;
		}
		Point[] cells = grid.getCellSelection();
		int row = cells.length > 0 ? cells[0].y : grid.getSelectionIndex();
		if (row < 0 || row >= grid.getItemCount()) {
			return;
		}
		int roiColumn = Math.max(0, header(grid).indexOf(ROI));
		try {
			int number = Integer.parseInt(grid.getItem(row).getText(roiColumn).trim());
			Integer index = number >= 1 && number <= link.ids.size() ? ids(rm).get(link.ids.get(number - 1)) : null;
			if (index != null && rm.getSelectedIndex() != index) {
				followed = link.ids.get(number - 1);
				rm.select(index);
			}
		} catch (NumberFormatException e) {
			/* Not a row of a ROI */
		}
	}

	/**
	 * Marks the row of the selected ROI in the current linked sheet (called by the
	 * Geo panel when the selection of the image changes). UI thread.
	 */
	static void follow(Roi selected) {
		String id = selected == null ? null : selected.getProperty(ID);
		if (id == null || id.equals(followed)) {
			return;
		}
		followed = id;
		Grid grid = RTable.getGrid();
		if (grid == null || grid.isDisposed() || !(grid.getData(KEY) instanceof Link link)) {
			return;
		}
		int number = link.ids.indexOf(id) + 1;
		if (number <= 0) {
			return;
		}
		int roiColumn = Math.max(0, header(grid).indexOf(ROI));
		String n = String.valueOf(number);
		for (int i = 0; i < grid.getItemCount(); i++) {
			if (n.equals(grid.getItem(i).getText(roiColumn).trim())) {
				grid.deselectAll();
				grid.selectCell(new Point(roiColumn, i));
				grid.showItem(grid.getItem(i));
				return;
			}
		}
	}

	/* ---------------------------------------------------------------- helpers */

	private static List<String> header(Grid grid) {
		List<String> h = new ArrayList<>();
		for (int c = 0; c < grid.getColumnCount(); c++) {
			h.add(grid.getColumn(c).getText().trim());
		}
		return h;
	}

	/* The index in the ROI Manager by the id of the ROI */
	static Map<String, Integer> ids(RoiManager rm) {
		Map<String, Integer> m = new HashMap<>();
		for (int i = 0; i < rm.getCount(); i++) {
			String id = rm.getRoi(i).getProperty(ID);
			if (id != null) {
				m.putIfAbsent(id, i);
			}
		}
		return m;
	}

	private static boolean rowEmpty(GridItem item, int columns) {
		for (int c = 0; c < columns; c++) {
			if (!item.getText(c).trim().isEmpty()) {
				return false;
			}
		}
		return true;
	}
}
