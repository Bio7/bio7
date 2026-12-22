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

import java.util.Locale;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.gui.PolygonRoi;
import ij.gui.Roi;

/**
 * An area of the image defined by coordinates: west, east, south and north in
 * longitude/latitude (decimal degrees or degrees, minutes, seconds), in the map
 * coordinates of the image or in another coordinate system (e.g. EPSG:3857). The
 * area is a rectangle in its coordinate system; on the image it is a rectangle
 * or (reprojected) a polygon.
 */
final class GeoAreaDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userNodeForPackage(GeoAreaDialog.class).node("geo/area");
	private static final String[] SYSTEMS = { "Longitude/latitude (WGS84)", "Map coordinates of the image", "Other coordinate system" };
	private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)?");

	private final ImagePlus imp;
	private final GeoReference g;
	private Combo system;
	private Text other, west, east, south, north, name;
	private Label lWest, lEast, lSouth, lNorth;
	private Button manager;

	/* The result */
	Roi roi;
	boolean addToManager;

	GeoAreaDialog(Shell shell, ImagePlus imp, GeoReference g) {
		super(shell);
		this.imp = imp;
		this.g = g;
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Area from Coordinates");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(4, false));
		new Label(c, SWT.NONE).setText("Coordinates:");
		system = new Combo(c, SWT.READ_ONLY);
		for (int i = 0; i < SYSTEMS.length; i++) {
			if (i != 0 || g.hasLonLat()) {
				system.add(SYSTEMS[i]);
			}
		}
		system.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		new Label(c, SWT.NONE).setText("System:");
		other = new Text(c, SWT.BORDER);
		other.setMessage("e.g. EPSG:3857 (also WKT or PROJ)");
		other.setText(PREFS.get("other", ""));
		other.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));

		lWest = label(c);
		west = field(c);
		lEast = label(c);
		east = field(c);
		lSouth = label(c);
		south = field(c);
		lNorth = label(c);
		north = field(c);

		Label hint = new Label(c, SWT.WRAP);
		hint.setText("Degrees as decimal (7.5, -12.25) or as degrees, minutes, seconds (7°30'15\"E, 50 7 30 N).");
		GridData hd = new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1);
		hd.widthHint = 460;
		hint.setLayoutData(hd);

		Composite fill = new Composite(c, SWT.NONE);
		fill.setLayout(new GridLayout(2, true));
		fill.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));
		Button fromSel = new Button(fill, SWT.PUSH);
		fromSel.setText("From the Selection");
		fromSel.setEnabled(imp.getRoi() != null);
		fromSel.addListener(SWT.Selection, e -> fillFrom(imp.getRoi() != null ? imp.getRoi().getBounds() : null));
		Button fromImage = new Button(fill, SWT.PUSH);
		fromImage.setText("From the Image");
		fromImage.addListener(SWT.Selection, e -> fillFrom(new java.awt.Rectangle(0, 0, imp.getWidth(), imp.getHeight())));

		new Label(c, SWT.NONE).setText("Name:");
		name = new Text(c, SWT.BORDER);
		name.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		manager = new Button(c, SWT.CHECK);
		manager.setText("Add to the ROI Manager");
		manager.setSelection(PREFS.getBoolean("manager", true));
		manager.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));

		int sel = Math.max(0, Math.min(system.getItemCount() - 1, PREFS.getInt("system", 0)));
		system.select(sel);
		system.addListener(SWT.Selection, e -> updateLabels());
		updateLabels();
		if (imp.getRoi() != null) {
			fillFrom(imp.getRoi().getBounds());
		}
		return c;
	}

	private static Label label(Composite c) {
		Label l = new Label(c, SWT.NONE);
		l.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		return l;
	}

	private static Text field(Composite c) {
		Text t = new Text(c, SWT.BORDER);
		GridData gd = new GridData(SWT.FILL, SWT.CENTER, true, false);
		gd.widthHint = 150;
		t.setLayoutData(gd);
		return t;
	}

	/* 0 lon/lat, 1 map, 2 other */
	private int kind() {
		int i = system.getSelectionIndex();
		return g.hasLonLat() ? i : i + 1;
	}

	private void updateLabels() {
		boolean ll = kind() == 0;
		lWest.setText(ll ? "West:" : "Min. X:");
		lEast.setText(ll ? "East:" : "Max. X:");
		lSouth.setText(ll ? "South:" : "Min. Y:");
		lNorth.setText(ll ? "North:" : "Max. Y:");
		other.setEnabled(kind() == 2);
		lWest.getParent().layout(true, true);
	}

	/* The extent of a rectangle of pixels in the chosen coordinates */
	private void fillFrom(java.awt.Rectangle r) {
		if (r == null) {
			return;
		}
		int n = 16;
		double[] x = new double[4 * n], y = new double[4 * n];
		for (int i = 0; i < n; i++) {
			double t = (double) i / n;
			double[][] p = { { r.x + t * r.width, r.y }, { r.x + r.width, r.y + t * r.height }, { r.x + r.width - t * r.width, r.y + r.height },
					{ r.x, r.y + r.height - t * r.height } };
			for (int k = 0; k < 4; k++) {
				double[] m = g.map(p[k][0], p[k][1]);
				x[k * n + i] = m[0];
				y[k * n + i] = m[1];
			}
		}
		try {
			if (kind() == 0 && !g.lonLat(x, y)) {
				return;
			}
			if (kind() == 2) {
				try (CoordinateTransform ct = mapToOther()) {
					ct.transform(x, y);
				}
			}
		} catch (GdalException e) {
			MessageDialog.openError(getShell(), "Area from Coordinates", e.getMessage());
			return;
		}
		double x0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y0 = Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
		for (int i = 0; i < x.length; i++) {
			x0 = Math.min(x0, x[i]);
			x1 = Math.max(x1, x[i]);
			y0 = Math.min(y0, y[i]);
			y1 = Math.max(y1, y[i]);
		}
		boolean ll = kind() == 0;
		west.setText(format(x0, ll));
		east.setText(format(x1, ll));
		south.setText(format(y0, ll));
		north.setText(format(y1, ll));
	}

	private String format(double v, boolean degrees) {
		return degrees ? String.format(Locale.ROOT, "%.6f", v) : kind() == 1 ? GeoMeasure.map(v, g) : String.format(Locale.ROOT, "%.6f", v);
	}

	private CoordinateTransform mapToOther() {
		if (g.wkt == null) {
			throw new GdalException("The image has no coordinate system");
		}
		try (SpatialReference from = SpatialReference.fromWkt(g.wkt); SpatialReference to = SpatialReference.fromUserInput(other.getText().trim())) {
			return from.transformTo(to);
		}
	}

	private CoordinateTransform otherToMap() {
		if (g.wkt == null) {
			throw new GdalException("The image has no coordinate system");
		}
		try (SpatialReference from = SpatialReference.fromUserInput(other.getText().trim()); SpatialReference to = SpatialReference.fromWkt(g.wkt)) {
			return from.transformTo(to);
		}
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		createButton(parent, IDialogConstants.OK_ID, "Create Selection", true);
		createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
	}

	@Override
	protected void okPressed() {
		try {
			boolean ll = kind() == 0;
			double w = parse(west.getText(), ll, "W", "E"), e = parse(east.getText(), ll, "W", "E");
			double s = parse(south.getText(), ll, "S", "N"), n = parse(north.getText(), ll, "S", "N");
			if (w > e) {
				double t = w;
				w = e;
				e = t;
			}
			if (s > n) {
				double t = s;
				s = n;
				n = t;
			}
			if (w == e || s == n) {
				throw new IllegalArgumentException("The area is empty (west = east or south = north)");
			}
			roi = createRoi(w, e, s, n);
			java.awt.Rectangle b = roi.getBounds();
			if (!b.intersects(new java.awt.Rectangle(0, 0, imp.getWidth(), imp.getHeight()))) {
				throw new IllegalArgumentException("The area is outside of the image");
			}
			String nm = name.getText().trim();
			roi.setName(nm.isEmpty() ? "Area " + (ll ? GeoMeasure.deg(w) + " to " + GeoMeasure.deg(e) + ", " + GeoMeasure.deg(s) + " to " + GeoMeasure.deg(n)
					: west.getText().trim() + " to " + east.getText().trim() + ", " + south.getText().trim() + " to " + north.getText().trim()) : nm);
			addToManager = manager.getSelection();
			PREFS.putInt("system", system.getSelectionIndex());
			PREFS.put("other", other.getText().trim());
			PREFS.putBoolean("manager", addToManager);
		} catch (IllegalArgumentException | GdalException ex) {
			MessageDialog.openError(getShell(), "Area from Coordinates", ex.getMessage());
			return;
		}
		super.okPressed();
	}

	/* The rectangle in its coordinates (edges with points: curves on the image) as ROI */
	private Roi createRoi(double w, double e, double s, double n) {
		int kind = kind();
		if (kind == 1 && g.gt[2] == 0 && g.gt[4] == 0) {
			double[] a = g.pixel(w, n), b = g.pixel(e, s);
			double x = Math.min(a[0], b[0]), y = Math.min(a[1], b[1]);
			return new Roi(x, y, Math.abs(b[0] - a[0]), Math.abs(b[1] - a[1]));
		}
		int k = kind == 1 ? 1 : 32;
		double[] x = new double[4 * k], y = new double[4 * k];
		for (int i = 0; i < k; i++) {
			double t = (double) i / k;
			x[i] = w + t * (e - w);
			y[i] = n;
			x[k + i] = e;
			y[k + i] = n - t * (n - s);
			x[2 * k + i] = e - t * (e - w);
			y[2 * k + i] = s;
			x[3 * k + i] = w;
			y[3 * k + i] = s + t * (n - s);
		}
		if (kind == 0) {
			if (!g.fromLonLat(x, y)) {
				throw new GdalException("The coordinates could not be transformed into the coordinate system of the image");
			}
		} else if (kind == 2) {
			try (CoordinateTransform ct = otherToMap()) {
				ct.transform(x, y);
			}
		}
		float[] px = new float[x.length], py = new float[y.length];
		for (int i = 0; i < x.length; i++) {
			if (!Double.isFinite(x[i]) || !Double.isFinite(y[i])) {
				throw new GdalException("The area is outside of the coordinate system of the image");
			}
			double[] p = g.pixel(x[i], y[i]);
			px[i] = (float) p[0];
			py[i] = (float) p[1];
		}
		return new PolygonRoi(px, py, px.length, Roi.POLYGON);
	}

	/**
	 * A coordinate: a number, or degrees with minutes and seconds and a
	 * hemisphere (N, S, E, W; S and W negative).
	 */
	static double parse(String text, boolean degrees, String negative, String positive) {
		String t = text.trim().toUpperCase(Locale.ROOT);
		if (t.isEmpty()) {
			throw new IllegalArgumentException("Please enter all four coordinates");
		}
		if (!degrees || t.matches("[-+]?\\d+(?:[.,]\\d+)?(?:E[-+]?\\d+)?")) {
			try {
				return Double.parseDouble(t.replace(',', '.'));
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("Not a number: " + text);
			}
		}
		boolean neg = t.startsWith("-") || t.contains(negative);
		if (t.contains(positive) && t.contains(negative)) {
			throw new IllegalArgumentException("Not a coordinate: " + text);
		}
		Matcher m = NUMBER.matcher(t);
		double v = 0, f = 1;
		int parts = 0;
		while (m.find() && parts < 3) {
			v += Double.parseDouble(m.group().replace(',', '.')) * f;
			f /= 60;
			parts++;
		}
		if (parts == 0) {
			throw new IllegalArgumentException("Not a coordinate: " + text);
		}
		return neg ? -v : v;
	}
}
