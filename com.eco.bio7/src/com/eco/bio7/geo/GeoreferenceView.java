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

import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.part.ViewPart;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.geo.GcpFit.Gcp;
import com.eco.bio7.geo.GcpFit.Method;

import ij.ImageListener;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Overlay;
import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.TextRoi;
import ij.process.FloatPolygon;

/**
 * Georeferencing (and rectification) of an image with ground control points
 * (GCPs): a scanned map, an aerial or an oblique photo, a drawing. The points
 * are selected in the image with the point tool, their map coordinates are
 * entered or taken from a point of a georeferenced reference image. The
 * residuals of a fit show wrong points (which can be disabled). GDAL transforms
 * the image (polynomial, thin plate spline, projective) into a GeoTIFF which
 * is opened in ImageJ. Without a coordinate system the image is rectified in
 * local coordinates (e.g., a vegetation plot in m). The points can be saved and
 * loaded (the .points format of the QGIS georeferencer).
 */
public class GeoreferenceView extends ViewPart {

	/** The id of the view. */
	public static final String ID = "com.eco.bio7.geo.GeoreferenceView";

	private static final String GCP = "GCP ";
	private static final String LOCAL = "Local (no coordinate system, e.g., a plot)";
	private static final String[] CRS = { "EPSG:25832", "EPSG:25833", "EPSG:32632", "EPSG:32633", "EPSG:4326", "EPSG:3857", "EPSG:31467", "EPSG:2056", LOCAL };
	private static final String[] RESAMPLING = { "bilinear", "cubic", "lanczos", "near" };

	private final List<Gcp> points = new ArrayList<>();
	/* The coordinate systems taken from a reference image or a file: the entry of the combo and the WKT */
	private final Map<String, String> wkts = new LinkedHashMap<>();
	private final List<ImagePlus> references = new ArrayList<>();
	private int sourceId;
	private double[][] residuals;

	private ScrolledComposite scroll;
	private Composite content;
	private Label source, status;
	/* The image of the points and their count (the title shortened to one line), else null */
	private String sourceTitle, sourceSuffix;
	private Text mapX, mapY, unit, pixelSize;
	private Combo reference, crs, method, resampling;
	private Table table;
	private ImageListener imageListener;

	@Override
	public void createPartControl(Composite parent) {
		scroll = new ScrolledComposite(parent, SWT.V_SCROLL | SWT.H_SCROLL);
		content = new Composite(scroll, SWT.NONE);
		content.setLayout(new GridLayout(1, false));
		scroll.setContent(content);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		scroll.addListener(SWT.Resize, e -> relayout());

		source = wrap(content, "Select a point in the image with the point tool of ImageJ, enter its map coordinates (or take them from a georeferenced image) and add it.");
		source.addListener(SWT.Resize, e -> fitSource());

		Group point = group(content, "Control Point", 4);
		new Label(point, SWT.NONE).setText("Map X:");
		mapX = text(point, "e.g., 500300 or 9.004");
		new Label(point, SWT.NONE).setText("Map Y:");
		mapY = text(point, "e.g., 5299750 or 47.85");
		Label refLabel = new Label(point, SWT.WRAP);
		refLabel.setText("From the point selection of a georeferenced image:");
		refLabel.setLayoutData(span(4));
		reference = new Combo(point, SWT.READ_ONLY);
		GridData rd = span(3);
		rd.widthHint = 100;
		reference.setLayoutData(rd);
		button(point, "Take", "The map coordinates (and the coordinate system) of the point selection of the reference image", this::takeFromReference);
		Composite edit = row(point, 4, 4);
		button(edit, "Add", "Adds the point selection of the image with the map coordinates", this::add);
		button(edit, "Replace", "Replaces the map coordinates (and the position if a point is selected in the image) of the selected point", this::replace);
		button(edit, "Remove", "Removes the selected point", this::remove);
		button(edit, "Clear", "Removes all points", this::clear);

		table = new Table(content, SWT.BORDER | SWT.FULL_SELECTION | SWT.CHECK);
		GridData td = new GridData(SWT.FILL, SWT.FILL, true, true);
		td.heightHint = 150;
		td.widthHint = 100;
		table.setLayoutData(td);
		table.setHeaderVisible(true);
		table.setLinesVisible(true);
		table.setToolTipText("Checked: used for the transformation; the residual of an unchecked point shows its distance to the fit of the others");
		String[] cols = { "#", "Pixel", "Line", "Map X", "Map Y", "Residual" };
		int[] widths = { 42, 55, 55, 88, 92, 62 };
		for (int i = 0; i < cols.length; i++) {
			TableColumn c = new TableColumn(table, i == 0 ? SWT.LEFT : SWT.RIGHT);
			c.setText(cols[i]);
			c.setWidth(widths[i]);
		}
		table.addListener(SWT.Selection, e -> {
			int i = table.indexOf((TableItem) e.item);
			if (i < 0 || i >= points.size()) {
				return;
			}
			if (e.detail == SWT.CHECK) {
				points.set(i, points.get(i).withEnabled(((TableItem) e.item).getChecked()));
				update();
			} else {
				Gcp g = points.get(i);
				mapX.setText(format(g.x()));
				mapY.setText(format(g.y()));
				overlay();
			}
		});
		Composite files = row(content, 2, 1);
		button(files, "Load...", "Loads control points (QGIS georeferencer .points)", this::load);
		button(files, "Save...", "Saves the control points (QGIS georeferencer .points)", this::save);

		Group transform = group(content, "Transformation", 2);
		new Label(transform, SWT.NONE).setText("Coordinate system:");
		crs = new Combo(transform, SWT.DROP_DOWN);
		crs.setItems(CRS);
		crs.select(0);
		crs.setLayoutData(fill());
		crs.setToolTipText("EPSG code, PROJ string or WKT of the map coordinates, or local coordinates without a coordinate system");
		crs.addListener(SWT.Modify, e -> unit.setEnabled(LOCAL.equals(crs.getText())));
		new Label(transform, SWT.NONE).setText("Method:");
		method = new Combo(transform, SWT.READ_ONLY);
		for (Method m : Method.values()) {
			method.add(m.label + ", " + m.minPoints + "+ points");
		}
		method.select(0);
		method.setLayoutData(fill());
		method.addListener(SWT.Selection, e -> update());
		new Label(transform, SWT.NONE).setText("Resampling:");
		resampling = new Combo(transform, SWT.READ_ONLY);
		resampling.setItems(RESAMPLING);
		resampling.select(0);
		resampling.setLayoutData(fill());
		new Label(transform, SWT.NONE).setText("Pixel size:");
		pixelSize = text(transform, "automatic (map units)");
		new Label(transform, SWT.NONE).setText("Unit (local):");
		unit = text(transform, "e.g., m or cm");
		unit.setText("m");
		unit.setEnabled(false);

		status = wrap(content, "");
		Button run = new Button(content, SWT.PUSH);
		run.setText("Georeference (GeoTIFF, open in ImageJ)...");
		run.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		run.addListener(SWT.Selection, e -> georeference());

		imageListener = new ImageListener() {
			@Override
			public void imageOpened(ImagePlus imp) {
				refreshLater();
			}

			@Override
			public void imageClosed(ImagePlus imp) {
				refreshLater();
			}

			@Override
			public void imageUpdated(ImagePlus imp) {
			}
		};
		ImagePlus.addImageListener(imageListener);
		refreshReferences();
		update();
	}

	@Override
	public void dispose() {
		ImagePlus.removeImageListener(imageListener);
		removeOverlay();
		super.dispose();
	}

	@Override
	public void setFocus() {
		refreshReferences();
		table.setFocus();
	}

	private void refreshLater() {
		Display.getDefault().asyncExec(() -> {
			if (!content.isDisposed()) {
				refreshReferences();
				updateSource();
			}
		});
	}

	/* The open georeferenced images (except the image of the points) */
	private void refreshReferences() {
		String selected = reference.getText();
		references.clear();
		reference.removeAll();
		int[] ids = WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus imp = WindowManager.getImage(id);
				if (imp != null && id != sourceId && GdalExport.geoTransform(imp) != null) {
					references.add(imp);
					reference.add(imp.getTitle());
				}
			}
		}
		int i = reference.indexOf(selected);
		reference.select(i >= 0 ? i : 0);
		reference.setEnabled(!references.isEmpty());
		if (references.isEmpty()) {
			reference.setText("");
		}
	}

	/* The image of the points: the first image with a point added (the current image before) */
	private ImagePlus source() {
		if (sourceId != 0) {
			return WindowManager.getImage(sourceId);
		}
		ImagePlus imp = WindowManager.getCurrentImage();
		return imp != null && !references.contains(imp) ? imp : null;
	}

	private void updateSource() {
		ImagePlus imp = source();
		if (sourceId != 0 && imp == null) {
			setSource("The image of the points was closed: clear the points or load them for another image.");
		} else if (imp != null && sourceId != 0) {
			sourceTitle = imp.getTitle();
			sourceSuffix = " (" + points.size() + " points)";
			setSourceTip("Image: " + sourceTitle + sourceSuffix);
			fitSource();
		}
		relayout();
	}

	/* A text (wraps) instead of the image line */
	private void setSource(String text) {
		sourceTitle = null;
		setSourceTip(null);
		source.setText(text);
	}

	/* The tooltip set only when it changes (the source is updated with each image event, and a new tooltip restarts its delay) */
	private void setSourceTip(String tip) {
		if (!Objects.equals(tip, source.getToolTipText())) {
			source.setToolTipText(tip);
		}
	}

	/* The image line in one line: a long title shortened in the middle (the full line is the tooltip) */
	private void fitSource() {
		if (source.isDisposed() || sourceTitle == null) {
			return;
		}
		String prefix = "Image: ";
		/* The width less a margin (the label draws its text with an inset) */
		int w = source.getSize().x - 8;
		String text;
		if (w <= 0) {
			text = prefix + sourceTitle + sourceSuffix;
		} else {
			GC gc = new GC(source);
			try {
				text = prefix + GdalView.shorten(gc, sourceTitle, w - gc.textExtent(prefix + sourceSuffix).x) + sourceSuffix;
			} finally {
				gc.dispose();
			}
		}
		if (!text.equals(source.getText())) {
			source.setText(text);
			relayout();
		}
	}

	private static double[] pointOf(ImagePlus imp) {
		Roi roi = imp == null ? null : imp.getRoi();
		if (!(roi instanceof PointRoi)) {
			return null;
		}
		FloatPolygon p = roi.getFloatPolygon();
		int k = p.npoints - 1;
		/* ImageJ: the point of a pixel at its upper left corner; GDAL: the center is + 0.5 */
		double offset = roi.subPixelResolution() ? 0 : 0.5;
		return new double[] { p.xpoints[k] + offset, p.ypoints[k] + offset };
	}

	private void takeFromReference() {
		int i = reference.getSelectionIndex();
		if (i < 0 || i >= references.size()) {
			setStatus("Please open a georeferenced image as reference.");
			return;
		}
		ImagePlus ref = references.get(i);
		double[] p = pointOf(ref);
		if (p == null) {
			setStatus("Please select a point with the point tool in the reference image " + ref.getTitle() + ".");
			return;
		}
		double[] g = GdalExport.geoTransform(ref);
		double x = g[0] + p[0] * g[1] + p[1] * g[2], y = g[3] + p[0] * g[4] + p[1] * g[5];
		mapX.setText(format(x));
		mapY.setText(format(y));
		String wkt = GdalExport.projection(ref);
		if (wkt != null) {
			selectWkt("From " + ref.getTitle(), wkt);
		}
		ref.deleteRoi();
		setStatus("Map coordinates of " + ref.getTitle() + ": select the point in the image and add it.");
	}

	private void selectWkt(String name, String wkt) {
		if (!wkts.containsKey(name)) {
			wkts.put(name, wkt);
			crs.add(name, 0);
		}
		crs.setText(name);
	}

	private double[] map() {
		try {
			return new double[] { Double.parseDouble(mapX.getText().trim().replace(',', '.')), Double.parseDouble(mapY.getText().trim().replace(',', '.')) };
		} catch (NumberFormatException e) {
			setStatus("Please enter the map coordinates X and Y of the point.");
			return null;
		}
	}

	private void add() {
		ImagePlus imp = source();
		if (imp == null) {
			setStatus(sourceId != 0 ? "The image of the points was closed." : "Please open the image to georeference in ImageJ.");
			return;
		}
		double[] p = pointOf(imp);
		if (p == null) {
			setStatus("Please select the point with the point tool in " + imp.getTitle() + ".");
			return;
		}
		double[] m = map();
		if (m == null) {
			return;
		}
		sourceId = imp.getID();
		points.add(new Gcp(p[0], p[1], m[0], m[1], true));
		imp.deleteRoi();
		mapX.setText("");
		mapY.setText("");
		refreshReferences();
		update();
	}

	private void replace() {
		int i = table.getSelectionIndex();
		if (i < 0) {
			setStatus("Please select a point in the table.");
			return;
		}
		double[] m = map();
		if (m == null) {
			return;
		}
		Gcp g = points.get(i);
		ImagePlus imp = source();
		double[] p = pointOf(imp);
		if (p != null) {
			imp.deleteRoi();
		}
		points.set(i, new Gcp(p != null ? p[0] : g.pixel(), p != null ? p[1] : g.line(), m[0], m[1], g.enabled()));
		update();
		table.select(i);
	}

	private void remove() {
		int i = table.getSelectionIndex();
		if (i >= 0) {
			points.remove(i);
			update();
		}
	}

	private void clear() {
		removeOverlay();
		points.clear();
		sourceId = 0;
		setSource("Select a point in the image with the point tool of ImageJ, enter its map coordinates (or take them from a georeferenced image) and add it.");
		refreshReferences();
		update();
	}

	private Method selectedMethod() {
		return Method.values()[Math.max(0, method.getSelectionIndex())];
	}

	private void update() {
		Method m = selectedMethod();
		residuals = GcpFit.residuals(points, m);
		int selected = table.getSelectionIndex();
		table.removeAll();
		for (int i = 0; i < points.size(); i++) {
			Gcp g = points.get(i);
			TableItem item = new TableItem(table, SWT.NONE);
			String r = residuals == null ? "" : m == Method.TPS ? (g.enabled() ? "0" : "-") : residual(Math.hypot(residuals[i][0], residuals[i][1]));
			item.setText(new String[] { String.valueOf(i + 1), fmt(g.pixel(), 1), fmt(g.line(), 1), format(g.x()), format(g.y()), r });
			item.setChecked(g.enabled());
		}
		if (selected >= 0 && selected < points.size()) {
			table.select(selected);
		}
		long used = points.stream().filter(Gcp::enabled).count();
		if (points.isEmpty()) {
			setStatus("");
		} else if (residuals == null) {
			setStatus(used + " points used: " + (used < m.minPoints ? "at least " + m.minPoints + " for this method" : "the points are on a line or degenerate"));
		} else if (m == Method.TPS) {
			setStatus(used + " points used: the thin plate spline is exact at the points (no residuals; check the points with polynomial 1 first)");
		} else {
			setStatus(String.format(Locale.ROOT, "%d points used, RMS error: %s map units (the largest residuals first to check)", used, residual(GcpFit.rms(points, residuals))));
		}
		updateSource();
		overlay();
	}

	/* The points (numbered) as overlay of the image: unchecked gray, selected red */
	private void overlay() {
		ImagePlus imp = source();
		if (imp == null) {
			return;
		}
		Overlay ov = imp.getOverlay();
		if (ov == null) {
			ov = new Overlay();
		}
		removeGcps(ov);
		int selected = table.getSelectionIndex();
		int size = (int) Math.max(12, Math.max(imp.getWidth(), imp.getHeight()) / 60.0);
		Font font = new Font("SansSerif", Font.BOLD, size);
		for (int i = 0; i < points.size(); i++) {
			Gcp g = points.get(i);
			Color c = i == selected ? Color.RED : g.enabled() ? Color.YELLOW : Color.GRAY;
			PointRoi p = new PointRoi(g.pixel() - 0.5, g.line() - 0.5);
			p.setPointType(PointRoi.CROSSHAIR);
			p.setSize(3);
			p.setStrokeColor(c);
			p.setName(GCP + (i + 1));
			ov.add(p);
			TextRoi t = new TextRoi(g.pixel() + size * 0.3, g.line() - size * 1.3, String.valueOf(i + 1), font);
			t.setStrokeColor(c);
			t.setName(GCP + (i + 1) + " label");
			ov.add(t);
		}
		imp.setOverlay(ov.size() == 0 ? null : ov);
	}

	private void removeOverlay() {
		ImagePlus imp = sourceId != 0 ? WindowManager.getImage(sourceId) : null;
		if (imp != null && imp.getOverlay() != null) {
			Overlay ov = imp.getOverlay();
			removeGcps(ov);
			imp.setOverlay(ov.size() == 0 ? null : ov);
		}
	}

	private static void removeGcps(Overlay ov) {
		for (int i = ov.size() - 1; i >= 0; i--) {
			String n = ov.get(i).getName();
			if (n != null && n.startsWith(GCP)) {
				ov.remove(i);
			}
		}
	}

	/* The coordinate system: null for local coordinates, a WKT, an EPSG code or another definition of GDAL */
	private String crsDefinition() {
		String t = crs.getText().trim();
		if (t.isEmpty() || LOCAL.equals(t)) {
			return null;
		}
		return wkts.getOrDefault(t, t);
	}

	private void georeference() {
		ImagePlus imp = source();
		if (imp == null || sourceId == 0) {
			setStatus("Please add control points of an image first.");
			return;
		}
		Method m = selectedMethod();
		List<Gcp> used = points.stream().filter(Gcp::enabled).toList();
		if (used.size() < m.minPoints) {
			setStatus("At least " + m.minPoints + " control points are needed for this method.");
			return;
		}
		if (residuals == null) {
			setStatus("The points are on a line or degenerate: add points spread over the image.");
			return;
		}
		if (!GdalActivation.ensureLoaded(content.getShell())) {
			return;
		}
		if (m == Method.PROJECTIVE && !atLeast(Gdal.version(), 3, 10)) {
			setStatus("The projective transformation needs GDAL 3.10 or newer (loaded: " + Gdal.version() + ").");
			return;
		}
		String srs = crsDefinition();
		if (srs != null) {
			try (SpatialReference s = SpatialReference.fromUserInput(srs)) {
				srs = s.toWkt();
			} catch (GdalException e) {
				setStatus("Unknown coordinate system: " + crs.getText());
				return;
			}
		}
		Double size = null;
		if (!pixelSize.getText().isBlank()) {
			try {
				size = Double.parseDouble(pixelSize.getText().trim().replace(',', '.'));
			} catch (NumberFormatException e) {
				setStatus("Please enter a number as pixel size (or nothing).");
				return;
			}
		}
		FileDialog fd = new FileDialog(content.getShell(), SWT.SAVE);
		fd.setText("Save the georeferenced image (GeoTIFF)");
		fd.setFilterExtensions(new String[] { "*.tif" });
		fd.setFileName(imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "").replaceAll("[^A-Za-z0-9_-]+", "_") + "_georeferenced.tif");
		if (imp.getOriginalFileInfo() != null && imp.getOriginalFileInfo().directory != null && !imp.getOriginalFileInfo().directory.isEmpty()) {
			fd.setFilterPath(imp.getOriginalFileInfo().directory);
		}
		fd.setOverwrite(true);
		String f = fd.open();
		if (f == null) {
			return;
		}
		Path out = Path.of(f);
		String wkt = srs, localUnit = srs == null ? unit.getText().trim() : null;
		List<String> warp = new ArrayList<>(List.of("-overwrite", "-r", resampling.getText(), "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER", "-dstnodata",
				imp.getBitDepth() == 32 ? "nan" : "0"));
		warp.addAll(m.warpOptions());
		if (size != null) {
			warp.addAll(List.of("-tr", Double.toString(size), Double.toString(size)));
		}
		String rms = m == Method.TPS ? "exact (thin plate spline)" : residual(GcpFit.rms(points, residuals)) + " map units";
		GdalHandler.run("Georeference " + imp.getTitle(), content.getShell(), () -> {
			Path dir = Files.createTempDirectory("georeference");
			Path plain = dir.resolve("source.tif"), vrt = dir.resolve("gcps.vrt");
			try {
				GdalImageJ.exportGeoTiff(imp, plain);
				List<String> opts = new ArrayList<>(List.of("-of", "VRT"));
				if (wkt != null) {
					opts.addAll(List.of("-a_srs", wkt));
				}
				for (Gcp g : used) {
					opts.addAll(List.of("-gcp", fmt(g.pixel(), 4), fmt(g.line(), 4), fmt(g.x(), 6), fmt(g.y(), 6)));
				}
				Gdal.translate(plain.toString(), vrt.toString(), opts.toArray(String[]::new));
				Files.deleteIfExists(out);
				Gdal.warp(vrt.toString(), out.toString(), warp.toArray(String[]::new));
			} finally {
				Files.deleteIfExists(vrt);
				Files.deleteIfExists(plain);
				Files.deleteIfExists(dir);
			}
			String summary;
			try (GdalDataset ds = Gdal.open(out.toString())) {
				double[] gt = ds.geoTransform();
				summary = String.format(Locale.ROOT, "%d x %d pixels of %s", ds.width(), ds.height(), format(Math.abs(gt[1])));
			}
			ImagePlus result = GdalImageJ.open(out);
			if (localUnit != null && !localUnit.isEmpty()) {
				result.getCalibration().setUnit(localUnit);
			}
			Display.getDefault().syncExec(result::show);
			GeoView.showFor(result);
			System.out.println("Georeferenced: " + out + " (" + summary + ", " + used.size() + " points, " + m.label + ", RMS " + rms + ")");
		});
	}

	static boolean atLeast(String version, int major, int minor) {
		String[] p = version == null ? new String[0] : version.split("\\D+");
		try {
			int a = Integer.parseInt(p[0]), b = p.length > 1 ? Integer.parseInt(p[1]) : 0;
			return a > major || a == major && b >= minor;
		} catch (RuntimeException e) {
			return true;
		}
	}

	/* The .points format of the QGIS georeferencer: mapX,mapY,sourceX,sourceY (negative),enable,dX,dY,residual */
	private void save() {
		if (points.isEmpty()) {
			setStatus("No control points to save.");
			return;
		}
		FileDialog fd = new FileDialog(content.getShell(), SWT.SAVE);
		fd.setText("Save the control points");
		fd.setFilterExtensions(new String[] { "*.points" });
		ImagePlus imp = source();
		fd.setFileName((imp != null ? imp.getTitle() : "image") + ".points");
		fd.setOverwrite(true);
		String f = fd.open();
		if (f == null) {
			return;
		}
		StringBuilder s = new StringBuilder();
		String def = crsDefinition();
		if (def != null) {
			String wkt = def;
			if (Gdal.isLoaded()) {
				try (SpatialReference sr = SpatialReference.fromUserInput(def)) {
					wkt = sr.toWkt();
				} catch (GdalException e) {
					/* As entered */
				}
			}
			s.append("#CRS: ").append(wkt.replace('\n', ' ')).append('\n');
		}
		s.append("mapX,mapY,sourceX,sourceY,enable,dX,dY,residual\n");
		for (int i = 0; i < points.size(); i++) {
			Gcp g = points.get(i);
			double dx = residuals == null ? 0 : residuals[i][0], dy = residuals == null ? 0 : residuals[i][1];
			s.append(fmt(g.x(), 8)).append(',').append(fmt(g.y(), 8)).append(',').append(fmt(g.pixel(), 4)).append(',').append(fmt(-g.line(), 4)).append(',')
					.append(g.enabled() ? 1 : 0).append(',').append(fmt(dx, 6)).append(',').append(fmt(dy, 6)).append(',').append(fmt(Math.hypot(dx, dy), 6)).append('\n');
		}
		try {
			Files.writeString(Path.of(f), s, StandardCharsets.UTF_8);
			setStatus("Saved: " + f);
		} catch (IOException e) {
			MessageDialog.openError(content.getShell(), "Georeference", "Could not save the points: " + e.getMessage());
		}
	}

	private void load() {
		ImagePlus imp = source();
		if (imp == null) {
			setStatus("Please open (and select) the image of the points in ImageJ first.");
			return;
		}
		FileDialog fd = new FileDialog(content.getShell(), SWT.OPEN);
		fd.setText("Load control points for " + imp.getTitle());
		fd.setFilterExtensions(new String[] { "*.points", "*.*" });
		String f = fd.open();
		if (f == null) {
			return;
		}
		List<Gcp> loaded = new ArrayList<>();
		String wkt = null;
		try {
			for (String line : Files.readAllLines(Path.of(f), StandardCharsets.UTF_8)) {
				String t = line.trim();
				if (t.startsWith("#CRS:")) {
					wkt = t.substring(5).trim();
					continue;
				}
				if (t.isEmpty() || t.startsWith("#") || t.startsWith("mapX")) {
					continue;
				}
				String[] v = t.split("[,;\\t]");
				if (v.length < 4) {
					continue;
				}
				boolean enabled = v.length < 5 || !"0".equals(v[4].trim());
				loaded.add(new Gcp(Double.parseDouble(v[2].trim()), -Double.parseDouble(v[3].trim()), Double.parseDouble(v[0].trim()), Double.parseDouble(v[1].trim()), enabled));
			}
		} catch (IOException | NumberFormatException e) {
			MessageDialog.openError(content.getShell(), "Georeference", "Could not read the points: " + e.getMessage());
			return;
		}
		removeOverlay();
		points.clear();
		points.addAll(loaded);
		sourceId = imp.getID();
		if (wkt != null && !wkt.isEmpty()) {
			selectWkt("From " + Path.of(f).getFileName(), wkt);
		}
		refreshReferences();
		update();
	}

	private void setStatus(String s) {
		if (!status.isDisposed()) {
			status.setText(s);
			relayout();
		}
	}

	private void relayout() {
		if (scroll.isDisposed()) {
			return;
		}
		int width = Math.max(200, scroll.getClientArea().width);
		content.layout(true, true);
		scroll.setMinSize(content.computeSize(width, SWT.DEFAULT));
	}

	/* Map coordinates: small values (degrees) with 6 decimals, else (meters) 3 */
	private static String format(double v) {
		if (Double.isNaN(v)) {
			return "";
		}
		return fmt(v, Math.abs(v) < 400 ? 6 : 3);
	}

	/* A residual: 3 decimals (meters), small values (degrees) with 6 */
	private static String residual(double v) {
		return Double.isNaN(v) ? "" : fmt(v, v != 0 && v < 0.01 ? 6 : 3);
	}

	private static String fmt(double v, int decimals) {
		return String.format(Locale.ROOT, "%." + decimals + "f", v);
	}

	private static Label wrap(Composite c, String text) {
		Label l = new Label(c, SWT.WRAP);
		l.setText(text);
		GridData d = new GridData(SWT.FILL, SWT.TOP, true, false);
		d.widthHint = 100;
		l.setLayoutData(d);
		return l;
	}

	private static Group group(Composite c, String title, int columns) {
		Group g = new Group(c, SWT.NONE);
		g.setText(title);
		g.setLayout(new GridLayout(columns, false));
		g.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		return g;
	}

	private static Composite row(Composite c, int columns, int span) {
		Composite r = new Composite(c, SWT.NONE);
		GridLayout l = new GridLayout(columns, true);
		l.marginWidth = 0;
		l.marginHeight = 0;
		r.setLayout(l);
		GridData d = new GridData(SWT.FILL, SWT.TOP, true, false, span, 1);
		r.setLayoutData(d);
		return r;
	}

	private static Text text(Composite c, String message) {
		Text t = new Text(c, SWT.BORDER);
		t.setMessage(message);
		GridData d = fill();
		d.widthHint = 60;
		t.setLayoutData(d);
		return t;
	}

	private static Button button(Composite c, String text, String tip, Runnable action) {
		Button b = new Button(c, SWT.PUSH);
		b.setText(text);
		b.setToolTipText(tip);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		b.addListener(SWT.Selection, e -> action.run());
		return b;
	}

	private static GridData fill() {
		return new GridData(SWT.FILL, SWT.CENTER, true, false);
	}

	private static GridData span(int n) {
		return new GridData(SWT.FILL, SWT.CENTER, true, false, n, 1);
	}
}
