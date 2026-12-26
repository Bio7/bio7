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

import java.io.File;
import java.util.EnumSet;
import java.util.Locale;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.loader3d.LasReader;
import com.eco.bio7.spatial.PointCloudExternal;

/**
 * The settings of the raster of a LAS/LAZ file (see {@link LasRaster}): the cell
 * size, the products (channels), the points and the filling of empty cells; for
 * LAZ files the program which decompresses the file (R or Python).
 */
public class LasRasterDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/lasRaster");

	private final File file;
	private final LasReader.Header header;
	private final LasReader.Crs crs;
	private Text cell;
	private Label gridLabel;
	private final Button[] productButtons = new Button[LasRaster.Product.values().length];
	private Combo filter, converter;
	private Button fill;
	private Spinner fillDistance;
	private Label converterStatus;

	/** The chosen settings. */
	LasRaster.Settings settings;
	/** For LAZ files: true for R, false for Python. */
	boolean useR;

	public LasRasterDialog(Shell shell, File file, LasReader.Header header, LasReader.Crs crs) {
		super(shell);
		this.file = file;
		this.header = header;
		this.crs = crs;
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Point Cloud as Raster");
	}

	@Override
	protected boolean isResizable() {
		return true;
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		Label info = new Label(c, SWT.WRAP);
		info.setText(String.format(Locale.ROOT, "%s: LAS %s%s, %,d points, %s x %s %s, coordinate system: %s",
				file.getName(), header.getVersion(), header.compressed ? " (LAZ)" : "", header.pointCount,
				LasRaster.formatNumber(round(header.maxX - header.minX)), LasRaster.formatNumber(round(header.maxY - header.minY)),
				LasRaster.unitOf(crs), crs == null ? "unknown"
						: crs.wkt() == null && crs.epsg() > 0
								? crs.describe() + " (for the Geo panel: activate GDAL in the preferences)"
								: crs.describe()));
		GridData id = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		id.widthHint = 460;
		info.setLayoutData(id);

		new Label(c, SWT.NONE).setText("Cell size (" + LasRaster.unitOf(crs) + "):");
		cell = new Text(c, SWT.BORDER);
		double suggested = LasRaster.suggestCellSize(header);
		String last = PREFS.get("cell", "");
		cell.setText(last.isEmpty() ? LasRaster.formatNumber(suggested) : last);
		GridData cd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
		cd.widthHint = 80;
		cell.setLayoutData(cd);
		Button suggest = new Button(c, SWT.PUSH);
		suggest.setText("Suggest (" + LasRaster.formatNumber(suggested) + ")");
		suggest.setToolTipText("A cell size with about 2 points per cell (the mean density of the file)");
		suggest.addListener(SWT.Selection, e -> cell.setText(LasRaster.formatNumber(suggested)));
		gridLabel = new Label(c, SWT.NONE);
		gridLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		cell.addListener(SWT.Modify, e -> updateGrid());

		Group products = new Group(c, SWT.NONE);
		products.setText("Channels of the image (32 bit, one per product)");
		products.setLayout(new GridLayout(1, false));
		products.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		String chosen = PREFS.get("products", LasRaster.Product.SURFACE.name());
		for (LasRaster.Product p : LasRaster.Product.values()) {
			Button b = new Button(products, SWT.CHECK);
			b.setText(p.label);
			b.setSelection(("," + chosen + ",").contains("," + p.name() + ","));
			b.addListener(SWT.Selection, e -> updateGrid());
			productButtons[p.ordinal()] = b;
		}

		new Label(c, SWT.NONE).setText("Points:");
		filter = new Combo(c, SWT.READ_ONLY);
		for (LasRaster.ClassFilter f : LasRaster.ClassFilter.values()) {
			filter.add(f.label);
		}
		filter.select(Math.max(0, indexOf(LasRaster.ClassFilter.class, PREFS.get("filter", ""))));
		filter.setToolTipText("The points of the products (the terrain uses the ground points, class 2)");
		filter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

		fill = new Button(c, SWT.CHECK);
		fill.setText("Fill empty cells from the neighbors, up to (cells, 0: all):");
		fill.setSelection(PREFS.getBoolean("fill", true));
		fill.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false, 2, 1));
		fillDistance = new Spinner(c, SWT.BORDER);
		fillDistance.setValues(PREFS.getInt("fillDistance", 0), 0, 10000, 0, 1, 10);
		fill.addListener(SWT.Selection, e -> fillDistance.setEnabled(fill.getSelection()));
		fillDistance.setEnabled(fill.getSelection());

		if (header.compressed) {
			new Label(c, SWT.NONE).setText("Decompress with:");
			converter = new Combo(c, SWT.READ_ONLY);
			converter.add("Python (laspy)");
			converter.add("R (rlas)");
			converter.select(PREFS.getBoolean("useR", false) ? 1 : 0);
			converter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
			converterStatus = new Label(c, SWT.WRAP);
			GridData sd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
			sd.widthHint = 460;
			converterStatus.setLayoutData(sd);
			converter.addListener(SWT.Selection, e -> checkConverter(false));
		}

		Label hint = new Label(c, SWT.WRAP);
		hint.setText("The image is georeferenced (Geo panel, GeoTIFF export). Empty cells without filling are NaN; the canopy height uses the terrain with all gaps filled.");
		GridData hd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		hd.widthHint = 460;
		hint.setLayoutData(hd);
		return c;
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		updateGrid();
		if (converter != null) {
			checkConverter(true);
		}
	}

	private static double round(double v) {
		return Math.round(v * 100) / 100.0;
	}

	private static <E extends Enum<E>> int indexOf(Class<E> type, String name) {
		for (E e : type.getEnumConstants()) {
			if (e.name().equals(name)) {
				return e.ordinal();
			}
		}
		return -1;
	}

	private double cellSize() {
		try {
			return Double.parseDouble(cell.getText().trim().replace(',', '.'));
		} catch (NumberFormatException e) {
			return Double.NaN;
		}
	}

	private int selectedProducts() {
		int n = 0;
		for (Button b : productButtons) {
			if (b.getSelection()) {
				n++;
			}
		}
		return n;
	}

	/* The size of the raster and the memory; OK only for a valid raster */
	private void updateGrid() {
		double size = cellSize();
		Button ok = getButton(IDialogConstants.OK_ID);
		String text;
		boolean valid = false;
		if (!(size > 0)) {
			text = "Enter a cell size larger than 0";
		} else {
			long[] g = LasRaster.gridSize(header, size);
			long cells = g[0] * g[1];
			int slices = Math.max(1, selectedProducts());
			double mb = cells * 4.0 * slices / (1 << 20);
			double perCell = header.pointCount / (double) cells;
			valid = cells <= LasRaster.MAX_CELLS;
			text = valid ? String.format(Locale.ROOT, "Raster: %,d x %,d cells, %.1f points per cell, image %.0f MB", g[0], g[1], perCell, mb)
					: String.format(Locale.ROOT, "Too many cells (%,d x %,d): use a larger cell size", g[0], g[1]);
		}
		if (selectedProducts() == 0) {
			valid = false;
			text = "Select at least one product";
		}
		gridLabel.setText(text);
		if (ok != null) {
			ok.setEnabled(valid && (converter == null || converterOk));
		}
	}

	private boolean converterOk = true;

	/*
	 * Checks in the background if the program of a LAZ file is available; first
	 * (the dialog opens): the other program if the stored one is not available
	 */
	private void checkConverter(boolean first) {
		boolean r = converter.getSelectionIndex() == 1;
		PointCloudExternal.Availability cached = r ? PointCloudExternal.checkRCached() : PointCloudExternal.checkPythonCached();
		PointCloudExternal.Availability other = r ? PointCloudExternal.checkPythonCached() : PointCloudExternal.checkRCached();
		if (cached != null && (!first || cached.available() || other != null && !other.available())) {
			showConverter(cached);
			return;
		}
		converterOk = false;
		converterStatus.setText("Checking " + (first ? "R and Python" : r ? "R" : "Python") + "...");
		updateGrid();
		Display display = converterStatus.getDisplay();
		Thread t = new Thread(() -> {
			PointCloudExternal.Availability a = cached != null ? cached : r ? PointCloudExternal.checkR() : PointCloudExternal.checkPython();
			PointCloudExternal.Availability b = first && !a.available()
					? (r ? PointCloudExternal.checkPython() : PointCloudExternal.checkR())
					: null;
			display.asyncExec(() -> {
				if (converterStatus.isDisposed() || (converter.getSelectionIndex() == 1) != r) {
					return;
				}
				if (b != null && b.available()) {
					converter.select(r ? 0 : 1);
					showConverter(b);
				} else {
					showConverter(a);
				}
			});
		}, "Point cloud check");
		t.setDaemon(true);
		t.start();
	}

	private void showConverter(PointCloudExternal.Availability a) {
		converterOk = a.available();
		converterStatus.setText(a.description());
		converterStatus.getParent().layout();
		updateGrid();
	}

	@Override
	protected void okPressed() {
		LasRaster.Settings s = new LasRaster.Settings();
		s.cellSize = cellSize();
		EnumSet<LasRaster.Product> set = EnumSet.noneOf(LasRaster.Product.class);
		StringBuilder names = new StringBuilder();
		for (LasRaster.Product p : LasRaster.Product.values()) {
			if (productButtons[p.ordinal()].getSelection()) {
				set.add(p);
				names.append(names.length() > 0 ? "," : "").append(p.name());
			}
		}
		s.products = set;
		s.filter = LasRaster.ClassFilter.values()[Math.max(0, filter.getSelectionIndex())];
		s.fill = fill.getSelection();
		s.fillDistance = fillDistance.getSelection();
		settings = s;
		useR = converter != null && converter.getSelectionIndex() == 1;
		PREFS.put("cell", cell.getText().trim());
		PREFS.put("products", names.toString());
		PREFS.put("filter", s.filter.name());
		PREFS.putBoolean("fill", s.fill);
		PREFS.putInt("fillDistance", s.fillDistance);
		if (converter != null) {
			PREFS.putBoolean("useR", useR);
		}
		super.okPressed();
	}
}
