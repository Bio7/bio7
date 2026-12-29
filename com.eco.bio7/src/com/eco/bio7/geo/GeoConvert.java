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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.rbridge.RTable;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.measure.ResultsTable;
import ij.process.FloatPolygon;

/**
 * Converts to another coordinate system (an EPSG code, WKT, PROJ or the
 * automatic UTM zone): mainly the raster of the current georeferenced image
 * (reprojected as a new image with gdalwarp), and points between two systems:
 * typed or pasted points, the points of a selection or the selected cells of the
 * Table view; the result as text, in the clipboard or as a sheet of the Table
 * view. Degrees can be decimal or degrees, minutes, seconds.
 */
final class GeoConvert extends Dialog {

	static final String TITLE = "Reproject and Convert Coordinates";
	private static final String[] RESAMPLING = { "near", "bilinear", "cubic", "lanczos", "average", "mode" };
	private static final int REPROJECT = 5;
	private static final Preferences PREFS = Preferences.userNodeForPackage(GeoConvert.class).node("geo/convert");
	/* The automatic UTM zone (of the first point) */
	static final String UTM_AUTO = "UTM zone of the first point (WGS 84)";
	private static final String[] PRESETS = { "EPSG:4326  WGS 84 (longitude/latitude)", "EPSG:4258  ETRS89 (longitude/latitude)", UTM_AUTO,
			"EPSG:3857  WGS 84 / Pseudo-Mercator (web maps)", "EPSG:25832  ETRS89 / UTM zone 32N", "EPSG:25833  ETRS89 / UTM zone 33N",
			"EPSG:32632  WGS 84 / UTM zone 32N", "EPSG:31467  DHDN / 3-degree Gauss-Kruger zone 3", "EPSG:3035  ETRS89-extended / LAEA Europe" };
	private static final Pattern CODE = Pattern.compile("^((?:EPSG|ESRI|IGNF|OGC):[\\w.]+)(?:\\s.*)?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern NUMBER_ONLY = Pattern.compile("^\\d{4,6}$");
	private static final int MAX_POINTS = 100000;

	/* The named definitions of the combos (the image, a WKT) */
	private final Map<String, String> named = new LinkedHashMap<>();
	private final ImagePlus imp;
	private final String imageName, imageWkt, initialText;
	private Text pixelSize;
	private Combo resampling;
	private Label rasterInfo;
	private Combo from, to;
	private Label fromInfo, toInfo, status;
	private Text input, output;
	private Button latFirst, dmsOut;
	private Font mono;
	private Result last;

	/** A converted point (NaN and an error if it could not be converted). */
	record Row(String label, double x, double y, double ox, double oy, String error) {
	}

	/** The converted points, the text and the systems (geographic or not, a short name). */
	record Result(List<Row> rows, String text, boolean fromGeo, boolean toGeo, String fromShort, String toShort) {
	}

	private GeoConvert(Shell shell, ImagePlus imp, String imageName, String imageWkt, String initialText) {
		super(shell);
		this.imp = imp;
		this.imageName = imageName;
		this.imageWkt = imageWkt;
		this.initialText = initialText;
		/* Not modal: cells of the Table view can be selected while it is open */
		setShellStyle(getShellStyle() & ~(SWT.APPLICATION_MODAL | SWT.PRIMARY_MODAL | SWT.SYSTEM_MODAL) | SWT.MODELESS | SWT.RESIZE);
		setBlockOnOpen(false);
	}

	/** Opens the dialog with the system of the current image (if it is georeferenced). */
	static void open(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		GeoReference g = imp == null ? null : GeoReference.of(imp);
		open(shell, imp, g, null);
	}

	/**
	 * Opens the dialog: the system of the image (if any) as the source, the
	 * points of the selection (else the text) in its map coordinates.
	 */
	static void open(Shell shell, ImagePlus imp, GeoReference g, String text) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		String wkt = g == null ? null : g.wkt;
		String points = text;
		if (wkt != null && imp.getRoi() != null) {
			points = selectionText(imp.getRoi(), g);
		}
		new GeoConvert(shell, wkt == null ? null : imp, wkt == null ? null : "Image: " + imp.getTitle() + (g.crsName == null ? "" : "  " + g.crsName), wkt, points).open();
	}

	/* The points of a selection in the map coordinates of the image */
	private static String selectionText(Roi roi, GeoReference g) {
		FloatPolygon fp = roi.getFloatPolygon();
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < Math.min(fp.npoints, MAX_POINTS); i++) {
			double[] m = g.map(fp.xpoints[i], fp.ypoints[i]);
			s.append(format(m[0], g.geographic)).append(", ").append(format(m[1], g.geographic)).append('\n');
		}
		return s.toString();
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText(TITLE);
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		mono = new Font(c.getDisplay(), org.eclipse.jface.resource.JFaceResources.getTextFont().getFontData());
		c.addDisposeListener(e -> mono.dispose());

		if (imageWkt != null) {
			named.put(imageName, imageWkt);
		}
		from = system(c, "From:");
		fromInfo = info(c);
		Composite mid = new Composite(c, SWT.NONE);
		GridLayout ml = new GridLayout(3, false);
		ml.marginWidth = 0;
		ml.marginHeight = 0;
		mid.setLayout(ml);
		mid.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		Button swap = new Button(mid, SWT.PUSH);
		swap.setText("Swap");
		swap.setToolTipText("Swaps the two systems (and puts the result into the input)");
		swap.addListener(SWT.Selection, e -> swap());
		to = system(c, "To:");
		toInfo = info(c);

		/* The raster of the image: reprojected to the system "To" */
		org.eclipse.swt.widgets.Group raster = new org.eclipse.swt.widgets.Group(c, SWT.NONE);
		raster.setText("Raster");
		raster.setLayout(new GridLayout(4, false));
		raster.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		rasterInfo = new Label(raster, SWT.WRAP);
		GridData ri = new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1);
		ri.widthHint = 500;
		rasterInfo.setLayoutData(ri);
		new Label(raster, SWT.NONE).setText("Pixel size:");
		pixelSize = new Text(raster, SWT.BORDER);
		pixelSize.setMessage("automatic");
		pixelSize.setToolTipText("In the units of the target system (e.g., 10 for metres); empty: from the reprojection (about the same number of pixels)");
		pixelSize.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		new Label(raster, SWT.NONE).setText("Resampling:");
		resampling = new Combo(raster, SWT.READ_ONLY);
		resampling.setItems(RESAMPLING);
		resampling.setToolTipText("near or mode for classes (land cover), bilinear or cubic for continuous values (elevation, reflectance)");
		/* Classes (8-bit with a color table): near */
		boolean classes = imp != null && imp.getBitDepth() == 8 && !imp.isComposite() && imp.getProcessor().isColorLut();
		resampling.select(Math.max(0, java.util.Arrays.asList(RESAMPLING).indexOf(classes ? "near" : PREFS.get("resampling", "bilinear"))));
		if (imp == null) {
			rasterInfo.setText("No georeferenced image: only points are converted (open a georeferenced raster to reproject it).");
			pixelSize.setEnabled(false);
			resampling.setEnabled(false);
		}

		from.setText(imageWkt != null ? imageName : PREFS.get("from", PRESETS[0]));
		to.setText(PREFS.get("to", imageWkt != null ? PRESETS[0] : PRESETS[2]));
		if (imageWkt != null && (to.getText().equals(imageName) || definition(to.getText()).equals(sameAsImage()))) {
			to.setText(definitionOf(to.getText()).equals("EPSG:4326") ? UTM_AUTO : PRESETS[0]);
		}

		Label in = new Label(c, SWT.NONE);
		in.setText("Points (from the system \"From\" to \"To\"):");
		in.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false, 3, 1));
		input = area(c, SWT.NONE);
		input.setText(initialText != null ? initialText : PREFS.get("input", ""));
		Label hint = new Label(c, SWT.WRAP);
		hint.setText("One point per line: x, y (longitude, latitude for degrees, also as 8°45'30\"E, 50°35'N). Separated by a comma, semicolon, tab or space;"
				+ " a name before the coordinates is kept (Plot 1; 8.75; 50.59).");
		GridData hd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		hd.widthHint = 520;
		hint.setLayoutData(hd);

		Composite opts = new Composite(c, SWT.NONE);
		GridLayout ol = new GridLayout(2, false);
		ol.marginWidth = 0;
		opts.setLayout(ol);
		opts.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		latFirst = new Button(opts, SWT.CHECK);
		latFirst.setText("Latitude first for degrees (lat, lon)");
		latFirst.setToolTipText("The order of degrees in the input and the result, e.g. as in web maps (50.59, 8.75)");
		latFirst.setSelection(PREFS.getBoolean("latFirst", false));
		dmsOut = new Button(opts, SWT.CHECK);
		dmsOut.setText("Result in degrees, minutes, seconds");
		dmsOut.setSelection(PREFS.getBoolean("dms", false));

		Label out = new Label(c, SWT.NONE);
		out.setText("Result:");
		out.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false, 3, 1));
		output = area(c, SWT.READ_ONLY);
		status = new Label(c, SWT.WRAP);
		status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));

		input.addListener(SWT.Modify, e -> update());
		from.addListener(SWT.Modify, e -> update());
		to.addListener(SWT.Modify, e -> update());
		latFirst.addListener(SWT.Selection, e -> update());
		dmsOut.addListener(SWT.Selection, e -> update());
		update();
		return c;
	}

	/* The EPSG code of the image system (null without) */
	private String sameAsImage() {
		try (SpatialReference s = SpatialReference.fromWkt(imageWkt)) {
			return s.authority();
		} catch (GdalException e) {
			return null;
		}
	}

	private Combo system(Composite c, String title) {
		new Label(c, SWT.NONE).setText(title);
		Combo combo = new Combo(c, SWT.DROP_DOWN);
		for (String n : named.keySet()) {
			combo.add(n);
		}
		for (String p : PRESETS) {
			combo.add(p);
		}
		for (String r : PREFS.get("recent", "").split("\n")) {
			if (!r.isBlank() && combo.indexOf(r) < 0) {
				combo.add(r);
			}
		}
		combo.setToolTipText("An EPSG code (EPSG:25832 or 25832), WKT, a PROJ string or a .prj file (WKT...)");
		GridData gd = new GridData(SWT.FILL, SWT.CENTER, true, false);
		gd.widthHint = 380;
		combo.setLayoutData(gd);
		Button wkt = new Button(c, SWT.PUSH);
		wkt.setText("WKT...");
		wkt.setToolTipText("Shows or edits the definition as WKT, or loads it from a .prj or .wkt file");
		wkt.addListener(SWT.Selection, e -> editWkt(combo));
		return combo;
	}

	private static Label info(Composite c) {
		new Label(c, SWT.NONE);
		Label l = new Label(c, SWT.WRAP);
		l.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		return l;
	}

	private Text area(Composite c, int style) {
		Text t = new Text(c, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL | style);
		t.setFont(mono);
		GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1);
		gd.heightHint = 110;
		t.setLayoutData(gd);
		return t;
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		if (imp != null) {
			createButton(parent, REPROJECT, "Reproject Image", true).setToolTipText("The image as a new image in the system \"To\"");
		}
		createButton(parent, 2, "From Table", false).setToolTipText("The selected cells of the Table view (x and y, optionally a name before)");
		createButton(parent, 3, "To Table", false).setToolTipText("The points and the result as a sheet of the Table view");
		createButton(parent, 4, "Copy", false).setToolTipText("Copies the result");
		createButton(parent, IDialogConstants.CLOSE_ID, IDialogConstants.CLOSE_LABEL, imp == null);
	}

	@Override
	protected void buttonPressed(int id) {
		switch (id) {
		case 2 -> fromTable();
		case 3 -> toTable();
		case 4 -> copy();
		case REPROJECT -> reprojectImage();
		case IDialogConstants.CLOSE_ID -> close();
		default -> super.buttonPressed(id);
		}
	}

	@Override
	public boolean close() {
		if (input != null && !input.isDisposed()) {
			PREFS.put("from", keep(from.getText()));
			PREFS.put("to", keep(to.getText()));
			PREFS.putBoolean("latFirst", latFirst.getSelection());
			PREFS.putBoolean("dms", dmsOut.getSelection());
			if (imp != null) {
				PREFS.put("resampling", resampling.getText());
			}
			String in = input.getText();
			PREFS.put("input", in.length() > 4000 ? "" : in);
		}
		return super.close();
	}

	/* A system to remember (not the image or a pasted WKT, which may be long) */
	private String keep(String s) {
		return named.containsKey(s) || s.length() > 200 ? PRESETS[0] : s;
	}

	private void update() {
		String fd = definition(from.getText()), td = definition(to.getText());
		fromInfo.setText(describe(fd));
		toInfo.setText(UTM_AUTO.equals(td) ? "The zone of the first point (EPSG:326.. north, 327.. south)" : describe(td));
		try {
			last = convert(input.getText(), fd, td, latFirst.getSelection(), dmsOut.getSelection());
			output.setText(last.text);
			long bad = last.rows.stream().filter(r -> r.error != null).count();
			status.setText(last.rows.isEmpty() ? "" : last.rows.size() + " point(s)" + (bad == 0 ? "" : ", " + bad + " not converted") + (UTM_AUTO.equals(td) ? "  ·  to " + last.toShort : ""));
		} catch (RuntimeException e) {
			last = null;
			output.setText("");
			status.setText(e.getMessage() == null ? e.toString() : e.getMessage());
		}
		if (imp != null) {
			rasterInfo.setText("Reprojects " + imp.getTitle() + " (" + imp.getWidth() + " x " + imp.getHeight() + (imp.getStackSize() > 1 ? " x " + imp.getStackSize() : "")
					+ ") from its system to the system \"To\" as a new image (gdalwarp); the system \"From\" is for the points.");
		}
		status.getParent().layout(new Control[] { status, fromInfo, toInfo, rasterInfo });
	}

	/* The definition of a combo text: a named WKT, the code of a preset, else the text */
	private String definition(String text) {
		String t = text.trim();
		if (named.containsKey(t)) {
			return named.get(t);
		}
		return definitionOf(t);
	}

	static String definitionOf(String text) {
		String t = text.trim();
		if (t.equals(UTM_AUTO)) {
			return UTM_AUTO;
		}
		if (NUMBER_ONLY.matcher(t).matches()) {
			return "EPSG:" + t;
		}
		Matcher m = CODE.matcher(t);
		return m.matches() ? m.group(1) : t;
	}

	private static String describe(String def) {
		if (def.isBlank()) {
			return "Please choose or enter a coordinate system";
		}
		try (SpatialReference s = SpatialReference.fromUserInput(def)) {
			String auth = s.authority();
			return (s.name() == null ? "" : s.name()) + (auth == null || auth.isBlank() ? "" : "  (" + auth + ")") + "  ·  "
					+ (s.isGeographic() ? "degrees" : s.isProjected() ? "projected" : "other");
		} catch (GdalException | IllegalArgumentException e) {
			return "Not a coordinate system: " + (e.getMessage() == null ? "" : e.getMessage());
		}
	}

	/**
	 * Converts the points of a text (a point per line) from one system to another.
	 */
	static Result convert(String text, String fromDef, String toDef, boolean latFirst, boolean dms) {
		if (fromDef.isBlank() || toDef.isBlank()) {
			throw new IllegalArgumentException("Please choose both coordinate systems");
		}
		try (SpatialReference src = SpatialReference.fromUserInput(fromDef)) {
			boolean fromGeo = src.isGeographic();
			/* Parse */
			List<Row> rows = new ArrayList<>();
			String[] lines = text.split("\\R");
			String sep = ", ";
			boolean first = true;
			for (String line : lines) {
				if (line.isBlank()) {
					continue;
				}
				if (rows.size() >= MAX_POINTS) {
					break;
				}
				String[] f = fields(line);
				try {
					double[] p = parsePoint(f, fromGeo, latFirst);
					/* The separator of the result: of the first point */
					if (rows.stream().noneMatch(r -> r.error == null)) {
						sep = line.contains("\t") ? "\t" : line.contains(";") ? "; " : ", ";
					}
					String label = f.length > 2 ? String.join(" ", java.util.Arrays.copyOf(f, f.length - 2)).trim() : null;
					rows.add(new Row(label, p[0], p[1], Double.NaN, Double.NaN, null));
				} catch (IllegalArgumentException e) {
					/* A heading (e.g., name, x, y of a table) */
					if (!(first && f.length >= 2 && !f[f.length - 1].matches(".*\\d.*"))) {
						rows.add(new Row(line.trim(), Double.NaN, Double.NaN, Double.NaN, Double.NaN, e.getMessage()));
					}
				}
				first = false;
			}
			String target = toDef;
			if (UTM_AUTO.equals(toDef)) {
				target = utmOf(src, rows);
			}
			try (SpatialReference dst = SpatialReference.fromUserInput(target); CoordinateTransform ct = src.transformTo(dst)) {
				boolean toGeo = dst.isGeographic();
				List<Row> done = new ArrayList<>(rows.size());
				for (Row r : rows) {
					if (r.error != null) {
						done.add(r);
						continue;
					}
					try {
						double[] o = ct.transform(r.x, r.y);
						if (!Double.isFinite(o[0]) || !Double.isFinite(o[1])) {
							throw new GdalException("outside of the coordinate system");
						}
						done.add(new Row(r.label, r.x, r.y, o[0], o[1], null));
					} catch (GdalException e) {
						done.add(new Row(r.label, r.x, r.y, Double.NaN, Double.NaN, "outside of the coordinate system"));
					}
				}
				StringBuilder s = new StringBuilder();
				for (Row r : done) {
					if (r.label != null) {
						s.append(r.label).append(sep.equals(", ") ? "; " : sep);
					}
					if (r.error != null) {
						s.append("error: ").append(r.error).append('\n');
						continue;
					}
					String a = toGeo && dms ? dms(r.ox, "E", "W") : format(r.ox, toGeo);
					String b = toGeo && dms ? dms(r.oy, "N", "S") : format(r.oy, toGeo);
					String pairSep = r.label != null && sep.equals(", ") ? "; " : sep;
					if (toGeo && latFirst) {
						s.append(b).append(pairSep).append(a);
					} else {
						s.append(a).append(pairSep).append(b);
					}
					s.append('\n');
				}
				return new Result(done, s.toString(), fromGeo, toGeo, shortName(src, fromDef), shortName(dst, target));
			}
		} catch (GdalException e) {
			throw new IllegalArgumentException("Not a coordinate system: " + e.getMessage(), e);
		}
	}

	/* The fields of a line: separated by a tab, a semicolon, a comma or spaces */
	static String[] fields(String line) {
		String t = line.trim();
		String[] f;
		if (t.contains("\t")) {
			f = t.split("\\s*\\t\\s*");
		} else if (t.contains(";")) {
			f = t.split("\\s*;\\s*");
		} else if (t.contains(",")) {
			f = t.split("\\s*,\\s*");
		} else {
			f = t.split("\\s+");
		}
		return f;
	}

	/* The point of the last two fields (degrees: also DMS, N/S marks the latitude) */
	static double[] parsePoint(String[] f, boolean degrees, boolean latFirst) {
		if (f.length < 2) {
			throw new IllegalArgumentException("two coordinates are needed");
		}
		String a = f[f.length - 2], b = f[f.length - 1];
		if (!degrees) {
			return new double[] { GeoAreaDialog.parse(a, false, "", ""), GeoAreaDialog.parse(b, false, "", "") };
		}
		String au = a.toUpperCase(Locale.ROOT), bu = b.toUpperCase(Locale.ROOT);
		boolean swap = latFirst;
		if (au.contains("N") || au.contains("S") || bu.contains("E") || bu.contains("W")) {
			swap = true;
		} else if (au.contains("E") && !au.matches(".*\\dE[-+]?\\d.*") || au.contains("W") || bu.contains("N") || bu.contains("S")) {
			swap = false;
		}
		if (swap) {
			String t = a;
			a = b;
			b = t;
		}
		double lon = GeoAreaDialog.parse(a, true, "W", "E"), lat = GeoAreaDialog.parse(b, true, "S", "N");
		if (Math.abs(lat) > 90 || Math.abs(lon) > 360) {
			throw new IllegalArgumentException("the latitude must be within 90° and the longitude within 360°");
		}
		return new double[] { lon, lat };
	}

	/* The UTM system (WGS 84) of the zone of the first point */
	private static String utmOf(SpatialReference src, List<Row> rows) {
		Row first = rows.stream().filter(r -> r.error == null).findFirst().orElse(null);
		if (first == null) {
			return "EPSG:4326";
		}
		return utmAt(src, first.x, first.y);
	}

	/* The UTM system (WGS 84) of the zone of a point */
	static String utmAt(SpatialReference src, double x, double y) {
		double[] ll;
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform t = src.transformTo(wgs)) {
			ll = t.transform(x, y);
		}
		double lon = ((ll[0] + 180) % 360 + 360) % 360 - 180;
		int zone = Math.max(1, Math.min(60, (int) Math.floor((lon + 180) / 6) + 1));
		/* Norway and Svalbard */
		double lat = ll[1];
		if (lat >= 56 && lat < 64 && lon >= 3 && lon < 12) {
			zone = 32;
		} else if (lat >= 72 && lat < 84 && lon >= 0 && lon < 42) {
			zone = lon < 9 ? 31 : lon < 21 ? 33 : lon < 33 ? 35 : 37;
		}
		return "EPSG:" + ((lat >= 0 ? 32600 : 32700) + zone);
	}

	private static String shortName(SpatialReference s, String def) {
		String auth = s.authority();
		if (auth != null && !auth.isBlank()) {
			return auth;
		}
		Matcher m = CODE.matcher(def.trim());
		if (m.matches()) {
			return m.group(1).toUpperCase(Locale.ROOT);
		}
		String n = s.name();
		return n == null || n.isBlank() ? "custom" : n;
	}

	/* Degrees with 8 decimals (about 1 mm), else 3 (mm in metres) */
	static String format(double v, boolean degrees) {
		return String.format(Locale.ROOT, degrees ? "%.8f" : "%.3f", v);
	}

	/* Degrees, minutes and seconds with 4 decimals (about 3 mm) */
	static String dms(double v, String pos, String neg) {
		double a = Math.abs(v);
		long tenth = Math.round(a * 3600 * 10000);
		long d = tenth / (3600L * 10000), rest = tenth % (3600L * 10000);
		long m = rest / (60L * 10000);
		double s = (rest % (60L * 10000)) / 10000.0;
		return String.format(Locale.ROOT, "%d°%02d'%07.4f\"%s", d, m, s, v < 0 ? neg : pos);
	}

	/* The raster of the image reprojected to the system "To" (a new image) */
	private void reprojectImage() {
		if (imp == null || imp.getProcessor() == null) {
			MessageDialog.openInformation(getShell(), TITLE, "The image was closed.");
			return;
		}
		GeoReference g = GeoReference.of(imp);
		if (g == null || g.wkt == null) {
			MessageDialog.openInformation(getShell(), TITLE, imp.getTitle() + " has no coordinate system.");
			return;
		}
		String td = definition(to.getText());
		String wkt, code;
		try {
			if (UTM_AUTO.equals(td)) {
				double[] m = g.map(imp.getWidth() / 2.0, imp.getHeight() / 2.0);
				try (SpatialReference src = SpatialReference.fromWkt(g.wkt)) {
					td = utmAt(src, m[0], m[1]);
				}
			}
			try (SpatialReference s = SpatialReference.fromUserInput(td)) {
				wkt = s.toWkt();
				/* The name of the new image: with the code (e.g., e_EPSG32632) */
				code = s.authority() == null ? "reprojected" : s.authority().replace(":", "");
			}
		} catch (GdalException e) {
			MessageDialog.openError(getShell(), TITLE, "Not a coordinate system: " + e.getMessage());
			return;
		}
		double px = Double.NaN;
		String t = pixelSize.getText().trim().replace(',', '.');
		if (!t.isEmpty()) {
			try {
				px = Double.parseDouble(t);
			} catch (NumberFormatException e) {
				px = -1;
			}
			if (!(px > 0)) {
				MessageDialog.openError(getShell(), TITLE, "The pixel size must be a positive number (or empty: automatic).");
				return;
			}
		}
		remember();
		GeoAnalysis.reproject(getShell(), imp, wkt, px, resampling.getText(), "_" + code.replaceAll("[^A-Za-z0-9_-]", ""));
	}

	private void swap() {
		String f = from.getText(), t = to.getText();
		if (UTM_AUTO.equals(t) && last != null) {
			t = last.toShort;
		}
		String result = output.getText();
		boolean ok = last != null && last.rows.stream().allMatch(r -> r.error == null);
		from.setText(t);
		to.setText(f);
		if (ok && !result.isBlank() && !dmsOut.getSelection()) {
			input.setText(result);
		}
		update();
	}

	private void editWkt(Combo combo) {
		String def = definition(combo.getText());
		String wkt = "";
		if (!def.isBlank() && !UTM_AUTO.equals(def)) {
			try (SpatialReference s = SpatialReference.fromUserInput(def)) {
				wkt = s.toPrettyWkt();
			} catch (GdalException e) {
				wkt = def;
			}
		}
		WktDialog d = new WktDialog(getShell(), wkt, mono);
		if (d.open() != OK || d.wkt.isBlank()) {
			return;
		}
		String name;
		try (SpatialReference s = SpatialReference.fromUserInput(d.wkt)) {
			String auth = s.authority();
			name = "WKT: " + (s.name() == null ? "custom" : s.name()) + (auth == null || auth.isBlank() ? "" : "  (" + auth + ")");
		} catch (GdalException e) {
			MessageDialog.openError(getShell(), TITLE, "Not a coordinate system: " + e.getMessage());
			return;
		}
		named.put(name, d.wkt);
		for (Combo cb : new Combo[] { from, to }) {
			if (cb.indexOf(name) < 0) {
				cb.add(name, 0);
			}
		}
		combo.setText(name);
	}

	/* The selected cells of the Table view as lines (the columns separated by tabs) */
	private void fromTable() {
		Grid grid = RTable.getGrid();
		if (grid == null || grid.isDisposed()) {
			MessageDialog.openInformation(getShell(), TITLE, "Please open a sheet in the Table view and select the cells with the coordinates.");
			return;
		}
		TreeMap<Integer, TreeSet<Integer>> cells = new TreeMap<>();
		for (Point p : grid.getCellSelection()) {
			if (p.y >= 0 && p.y < grid.getItemCount() && p.x >= 0 && p.x < grid.getColumnCount()) {
				cells.computeIfAbsent(p.y, k -> new TreeSet<>()).add(p.x);
			}
		}
		if (cells.isEmpty()) {
			MessageDialog.openInformation(getShell(), TITLE, "Please select the cells with the coordinates in the Table view: x and y (or longitude and latitude), optionally a name before.");
			return;
		}
		/* One column selected (e.g., one cell): with the column right of it */
		if (cells.values().stream().allMatch(cols -> cols.size() == 1)) {
			for (TreeSet<Integer> cols : cells.values()) {
				if (cols.first() + 1 < grid.getColumnCount()) {
					cols.add(cols.first() + 1);
				}
			}
		}
		StringBuilder s = new StringBuilder();
		for (Map.Entry<Integer, TreeSet<Integer>> e : cells.entrySet()) {
			List<String> f = new ArrayList<>();
			for (int col : e.getValue()) {
				f.add(grid.getItem(e.getKey()).getText(col).trim());
			}
			if (f.stream().allMatch(String::isEmpty)) {
				continue;
			}
			s.append(String.join("\t", f)).append('\n');
		}
		input.setText(s.toString());
	}

	private void toTable() {
		if (last == null || last.rows.isEmpty()) {
			return;
		}
		ResultsTable rt = new ResultsTable();
		boolean names = last.rows.stream().anyMatch(r -> r.label != null);
		String xi = (last.fromGeo ? "Lon" : "X") + " (" + last.fromShort + ")", yi = (last.fromGeo ? "Lat" : "Y") + " (" + last.fromShort + ")";
		String xo = (last.toGeo ? "Lon" : "X") + " (" + last.toShort + ")", yo = (last.toGeo ? "Lat" : "Y") + " (" + last.toShort + ")";
		if (xi.equals(xo)) {
			xo += " out";
			yo += " out";
		}
		for (Row r : last.rows) {
			rt.incrementCounter();
			if (names) {
				rt.addValue("Name", r.label == null ? "" : r.label);
			}
			rt.addValue(xi, r.x);
			rt.addValue(yi, r.y);
			rt.addValue(xo, r.ox);
			rt.addValue(yo, r.oy);
			if (r.error != null) {
				rt.addValue("Error", r.error);
			}
		}
		rt.setDecimalPlaces(rt.getColumnIndex(xi), last.fromGeo ? 8 : 3);
		rt.setDecimalPlaces(rt.getColumnIndex(yi), last.fromGeo ? 8 : 3);
		rt.setDecimalPlaces(rt.getColumnIndex(xo), last.toGeo ? 8 : 3);
		rt.setDecimalPlaces(rt.getColumnIndex(yo), last.toGeo ? 8 : 3);
		GeoTable.show(rt, "Coordinates " + last.toShort);
		remember();
	}

	private void copy() {
		if (output.getText().isEmpty()) {
			return;
		}
		Clipboard cb = new Clipboard(getShell().getDisplay());
		try {
			cb.setContents(new Object[] { output.getText() }, new Transfer[] { TextTransfer.getInstance() });
		} finally {
			cb.dispose();
		}
		remember();
	}

	/* The systems used last (typed codes) in the lists */
	private void remember() {
		List<String> recent = new ArrayList<>();
		for (String s : new String[] { from.getText().trim(), to.getText().trim() }) {
			if (!s.isEmpty() && !named.containsKey(s) && s.length() <= 200 && !java.util.Arrays.asList(PRESETS).contains(s) && !recent.contains(s)) {
				recent.add(s);
			}
		}
		for (String r : PREFS.get("recent", "").split("\n")) {
			if (!r.isBlank() && !recent.contains(r) && recent.size() < 8) {
				recent.add(r);
			}
		}
		PREFS.put("recent", String.join("\n", recent));
	}

	/* Shows, edits or loads the WKT of a system */
	private static final class WktDialog extends Dialog {
		private String wkt;
		private final Font font;
		private Text text;

		WktDialog(Shell shell, String wkt, Font font) {
			super(shell);
			this.wkt = wkt;
			this.font = font;
			setShellStyle(getShellStyle() | SWT.RESIZE);
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText(TITLE + ": WKT");
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			Label l = new Label(c, SWT.WRAP);
			l.setText("The definition as WKT: edit it, paste a WKT (e.g., of a .prj file or epsg.io) or load a .prj or .wkt file.");
			text = new Text(c, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
			text.setFont(font);
			text.setText(wkt);
			GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true);
			gd.widthHint = 560;
			gd.heightHint = 300;
			text.setLayoutData(gd);
			Button load = new Button(c, SWT.PUSH);
			load.setText("Load File...");
			load.addListener(SWT.Selection, e -> {
				FileDialog fd = new FileDialog(getShell(), SWT.OPEN);
				fd.setFilterExtensions(new String[] { "*.prj;*.wkt;*.txt", "*.*" });
				String f = fd.open();
				if (f != null) {
					try {
						text.setText(Files.readString(Path.of(f), StandardCharsets.UTF_8).trim());
					} catch (IOException ex) {
						MessageDialog.openError(getShell(), TITLE, "The file could not be read: " + ex.getMessage());
					}
				}
			});
			return c;
		}

		@Override
		protected void okPressed() {
			wkt = text.getText().trim();
			super.okPressed();
		}
	}
}
