/*******************************************************************************
 * Copyright (c) 2007-2027 M. Austenfeld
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

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.spatial.Plot3D;
import com.eco.bio7.spatial.PlotLegend;

import ij.ImagePlus;
import ij.ImageStack;
import ij.WindowManager;
import ij.gui.Plot;
import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.plugin.frame.RoiManager;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;

/**
 * 3D plots of terrain and GIS data with the plot API of the 3D view (see
 * Plot3D): an elevation model as a surface (colored by height, with a draped
 * image or the values of a second raster), contour lines, ROIs on the terrain
 * (points, lines, profile walls), a stack as isosurfaces, planes or surfaces in
 * one plot (e.g., earth profiles, horizons), the distribution of the heights
 * (hypsometric curve) and the image of the 3D view (e.g., for a map layout).
 */
final class GeoPlot3D {

	/* The color maps of the plot API, then the lookup table of the image and the ones of ImageJ */
	static final String[] COLOR_MAPS = PlotLegend.rampNames();
	static final String IMAGE_LUT = "LUT of the image";
	private static final String IMAGEJ_LUT = "ImageJ: ";

	/* The items of the color maps of a dialog */
	static String[] colorMaps() {
		List<String> l = new ArrayList<>(Arrays.asList(COLOR_MAPS));
		l.add(IMAGE_LUT);
		try {
			for (String n : ij.IJ.getLuts()) {
				if (!n.equalsIgnoreCase("Grays")) {
					l.add(IMAGEJ_LUT + n);
				}
			}
		} catch (RuntimeException e) {
			/* Without the menu of ImageJ */
		}
		return l.toArray(new String[0]);
	}

	/* The colors of an item of colorMaps (the LUT of the image: of imp) */
	static int[] ramp(String item, ImagePlus imp) {
		int[] r = null;
		if (IMAGE_LUT.equals(item)) {
			r = imp != null ? PlotLegend.ramp(imp.getProcessor().getLut()) : null;
		} else if (item != null && item.startsWith(IMAGEJ_LUT)) {
			r = PlotLegend.ramp(item.substring(IMAGEJ_LUT.length()));
		} else {
			r = PlotLegend.ramp(item);
		}
		return r != null ? r : PlotLegend.TERRAIN;
	}

	/* The color maps by index (e.g., for tests) */
	static final int[][] RAMPS = Arrays.stream(COLOR_MAPS).map(PlotLegend::ramp).toArray(int[][]::new);
	static final String[] TERRAIN_STYLES = { "Surface", "Surface with grid lines", "Surface and contour lines on the floor",
			"Contour lines (3D)", "Wireframe" };
	static final String[] STACK_PLOTS = { "Isosurface", "Several isosurfaces", "Slices as planes (colored by value)",
			"Slices as surfaces (value = height, e.g., horizons)" };
	static final String[] ROI_SOURCES = { "All ROIs of the ROI Manager", "Selected ROIs of the ROI Manager", "The selection of the image" };
	private static final String[] LINE_STYLES = { "Lines on the surface", "Walls down to the floor (profiles)" };
	private static final String HEIGHT = "Height (color map)";

	private GeoPlot3D() {
	}

	/* ----------------------------- The grid of a raster ----------------------------- */

	/*
	 * The cells of a raster (block means of step x step pixels of the region r,
	 * NaN: no data or outside of the mask): x of the columns and y of the rows in
	 * map units (the centers), the values v[i][j] at x[i], y[j]
	 */
	record Grid(double[] x, double[] y, double[][] v, int step, Rectangle r) {

		/* The pixel of the center of a cell */
		double px(int i) {
			return r.x + Math.min(r.width, i * step + step / 2.0);
		}

		double py(int j) {
			return r.y + Math.min(r.height, j * step + step / 2.0);
		}

		double[] range() {
			double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
			for (double[] row : v) {
				for (double d : row) {
					if (Double.isFinite(d)) {
						min = Math.min(min, d);
						max = Math.max(max, d);
					}
				}
			}
			return min <= max ? new double[] { min, max } : null;
		}
	}

	/* The no data value of an image or NaN */
	static double noData(ImagePlus imp) {
		Object nd = imp.getProperty(GdalImageJ.NODATA);
		if (nd != null) {
			try {
				return Double.parseDouble(nd.toString().trim());
			} catch (NumberFormatException e) {
				/* No number */
			}
		}
		return Double.NaN;
	}

	/* The step of the cells for at most max cells on the longer side */
	static int step(Rectangle r, int max) {
		return Math.max(1, (int) Math.ceil(Math.max(r.width, r.height) / (double) Math.max(2, max)));
	}

	/*
	 * The grid of a processor (gt: the geotransform of the image or null for pixel
	 * units with the calibration cal {pixel width, pixel height})
	 */
	static Grid grid(ImageProcessor ip, double noData, Rectangle r, ImageProcessor mask, int step, double[] gt, double[] cal) {
		int nx = (int) Math.ceil(r.width / (double) step), ny = (int) Math.ceil(r.height / (double) step);
		double[] x = new double[nx], y = new double[ny];
		double[][] v = new double[nx][ny];
		Grid g = new Grid(x, y, v, step, r);
		for (int i = 0; i < nx; i++) {
			x[i] = gt != null ? gt[0] + g.px(i) * gt[1] : g.px(i) * cal[0];
		}
		for (int j = 0; j < ny; j++) {
			y[j] = gt != null ? gt[3] + g.py(j) * gt[5] : -g.py(j) * cal[1];
		}
		boolean ndSet = !Double.isNaN(noData);
		for (int i = 0; i < nx; i++) {
			int x0 = r.x + i * step, x1 = Math.min(r.x + r.width, x0 + step);
			for (int j = 0; j < ny; j++) {
				int y0 = r.y + j * step, y1 = Math.min(r.y + r.height, y0 + step);
				double sum = 0;
				int n = 0;
				for (int yy = y0; yy < y1; yy++) {
					for (int xx = x0; xx < x1; xx++) {
						if (mask != null && mask.get(xx - r.x, yy - r.y) == 0) {
							continue;
						}
						double val = ip.getPixelValue(xx, yy);
						if (Double.isNaN(val) || ndSet && val == noData) {
							continue;
						}
						sum += val;
						n++;
					}
				}
				v[i][j] = n > 0 ? sum / n : Double.NaN;
			}
		}
		return g;
	}

	/* The length of one map unit in m in x and y (longitude/latitude: at the center of the grid) */
	static double[] metres(GeoReference g, double[] x, double[] y) {
		if (g != null && g.geographic) {
			double lat = Math.toRadians((y[0] + y[y.length - 1]) / 2);
			return new double[] { 111320 * Math.cos(lat), 110574 };
		}
		double f = g != null ? unitFactor(g.unit) : 1;
		return new double[] { f, f };
	}

	private static double unitFactor(String unit) {
		String u = unit == null ? "" : unit.toLowerCase(Locale.ROOT);
		if (u.startsWith("foot") || u.startsWith("feet") || u.equals("ft")) {
			return u.contains("us") ? 1200.0 / 3937 : 0.3048;
		}
		if (u.equals("km")) {
			return 1000;
		}
		return 1;
	}

	/*
	 * The vertical exaggeration: the text (a number) or automatic (the height
	 * range about a tenth of the longer side of the box; 1, 2, 5, 10, ...
	 * rounded down)
	 */
	static double exaggeration(String text, double ground, double zRange) {
		try {
			double v = Double.parseDouble(text.trim().replace(',', '.'));
			if (v > 0) {
				return v;
			}
		} catch (NumberFormatException e) {
			/* auto */
		}
		if (!(zRange > 0) || !(ground > 0)) {
			return 1;
		}
		double need = ground * 0.1 / zRange;
		if (need <= 1) {
			return 1;
		}
		double p = Math.pow(10, Math.floor(Math.log10(need)));
		double f = p;
		for (double m : new double[] { 2, 5, 10 }) {
			if (m * p <= need) {
				f = m * p;
			}
		}
		return f;
	}

	/* The proportions of the box: the ground in m, the height range (in m) with the exaggeration */
	static boolean aspect(Plot3D plot, double groundX, double groundY, double zMin, double zMax, double ve, boolean up) {
		double ground = Math.max(groundX, groundY);
		double z = (zMax - zMin) * ve;
		/*
		 * A readable z axis: the box at least 30 % as high as its longer side; the z
		 * range longer than the data (above a terrain, below a depth profile), so the
		 * exaggeration stays
		 */
		double min = ground * 0.3;
		if (z < min && ve > 0 && ground > 0 && zMax > zMin) {
			double extra = (min - z) / ve;
			/* The colors of the heights over the data, not over the longer axis */
			plot.colorRange(zMin, zMax);
			if (up) {
				plot.zRange(zMin, zMax + extra);
			} else {
				plot.zRange(zMin - extra, zMax);
			}
			z = min;
			plot.aspect(Math.max(groundX, 1e-9), Math.max(groundY, 1e-9), Math.max(z, 1e-9));
			return true;
		}
		plot.aspect(Math.max(groundX, 1e-9), Math.max(groundY, 1e-9), Math.max(z, 1e-9));
		return false;
	}

	/*
	 * The box with the floor below the terrain, e.g., for the contour lines on the
	 * floor (not covered by the surface): distance in multiples of the height range
	 * of the data. Returns true (the z range is set).
	 */
	static boolean aspectWithFloor(Plot3D plot, double groundX, double groundY, double zMin, double zMax, double ve, double distance) {
		double ground = Math.max(groundX, groundY);
		if (!(zMax > zMin) || !(ve > 0) || !(ground > 0)) {
			return aspect(plot, groundX, groundY, zMin, zMax, ve, true);
		}
		double range = zMax - zMin;
		double below = Math.max(0, distance) * range;
		/* The box: the floor, the data and at least 30 % of the longer side (room above) */
		double box = Math.max((range + below) * ve, ground * 0.3);
		double above = box / ve - range - below;
		plot.colorRange(zMin, zMax);
		plot.zRange(zMin - below, zMax + Math.max(0, above));
		plot.aspect(Math.max(groundX, 1e-9), Math.max(groundY, 1e-9), box);
		return true;
	}

	/* The same z axis and colors in each frame of an animation (the range of all frames) */
	private static void fix(Plot3D plot, boolean extended, double[] fixed) {
		if (fixed != null && !extended && fixed[1] > fixed[0]) {
			plot.zRange(fixed[0], fixed[1]).colorRange(fixed[0], fixed[1]);
		}
	}

	/* A name as plain text of a plot (the characters of the math markup escaped: ^ and _) */
	static String plain(String s) {
		return s == null ? null : s.replace("\\", "\\\\").replace("^", "\\^").replace("_", "\\_");
	}

	static String format(double v) {
		if (v == Math.rint(v) && Math.abs(v) < 1e9) {
			return Long.toString((long) v);
		}
		return String.format(Locale.ROOT, "%.3g", v);
	}

	/* The open images (the current first) */
	static List<ImagePlus> images() {
		List<ImagePlus> l = new ArrayList<>();
		ImagePlus cur = WindowManager.getCurrentImage();
		if (cur != null) {
			l.add(cur);
		}
		int[] ids = WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus i = WindowManager.getImage(id);
				if (i != null && i != cur) {
					l.add(i);
				}
			}
		}
		return l;
	}

	static String[] axisTitles(GeoReference g, String zTitle) {
		if (g == null) {
			return new String[] { "X", "Y", zTitle };
		}
		if (g.geographic) {
			return new String[] { "Longitude [\u00b0]", "Latitude [\u00b0]", zTitle };
		}
		String u = g.unit == null || g.unit.isBlank() ? "" : " [" + (g.unit.startsWith("met") ? "m" : g.unit) + "]";
		return new String[] { "Easting" + u, "Northing" + u, zTitle };
	}

	static String valueUnit(ImagePlus imp, String def) {
		String u = imp.getCalibration().getValueUnit();
		return u == null || u.isBlank() || u.equalsIgnoreCase("Gray Value") ? def : u;
	}

	/* ----------------------------- Colors of a draped image ----------------------------- */

	/* The displayed color of a pixel (-1: no data) */
	static int displayed(ImageProcessor ip, int x, int y, double noData) {
		if (x < 0 || y < 0 || x >= ip.getWidth() || y >= ip.getHeight()) {
			return -1;
		}
		if (ip instanceof ColorProcessor) {
			return ip.getPixel(x, y) & 0xffffff;
		}
		ColorModel cm = ip.getColorModel();
		if (ip instanceof ByteProcessor) {
			int v = ip.getPixel(x, y);
			return !Double.isNaN(noData) && v == noData ? -1 : cm.getRGB(v) & 0xffffff;
		}
		double v = ip.getPixelValue(x, y);
		if (Double.isNaN(v) || !Double.isNaN(noData) && v == noData) {
			return -1;
		}
		double min = ip.getMin(), max = ip.getMax();
		int k = max > min ? (int) Math.round((v - min) / (max - min) * 255) : 0;
		return cm.getRGB(Math.max(0, Math.min(255, k))) & 0xffffff;
	}

	/*
	 * The map coordinates of the elevation model -> the pixels of a draped image
	 * (the same coordinate system or over longitude/latitude)
	 */
	private static double[] pixelOf(GeoReference dem, GeoReference img, double mx, double my) {
		if (dem != null && img != null && dem.wkt != null && img.wkt != null && !dem.wkt.equals(img.wkt) && dem.hasLonLat() && img.hasLonLat()) {
			double[] ll = dem.lonLat(mx, my);
			double[] m = ll == null ? null : img.fromLonLat(ll[0], ll[1]);
			return m == null ? null : img.pixel(m[0], m[1]);
		}
		return img.pixel(mx, my);
	}

	/* The colors of an image at the grid (the mean of 3 x 3 samples in each cell; gray without data) */
	static int[][] drapeColors(Grid g, GeoReference dem, ImagePlus image) {
		ImagePlus src = image.isComposite() ? image.flatten() : image;
		ImageProcessor ip = src.getProcessor();
		GeoReference ig = GeoReference.of(image);
		double nd = noData(image);
		int nx = g.x().length, ny = g.y().length;
		double dx = nx > 1 ? (g.x()[nx - 1] - g.x()[0]) / (nx - 1) : 0, dy = ny > 1 ? (g.y()[ny - 1] - g.y()[0]) / (ny - 1) : 0;
		int[][] c = new int[nx][ny];
		for (int i = 0; i < nx; i++) {
			for (int j = 0; j < ny; j++) {
				int r = 0, gg = 0, b = 0, n = 0;
				for (int a = -1; a <= 1; a++) {
					for (int e = -1; e <= 1; e++) {
						double[] p = pixelOf(dem, ig, g.x()[i] + a * dx / 3, g.y()[j] + e * dy / 3);
						if (p == null) {
							continue;
						}
						int rgb = displayed(ip, (int) Math.floor(p[0]), (int) Math.floor(p[1]), nd);
						if (rgb < 0) {
							continue;
						}
						r += (rgb >> 16) & 0xff;
						gg += (rgb >> 8) & 0xff;
						b += rgb & 0xff;
						n++;
					}
				}
				c[i][j] = n == 0 ? 0xB0B0B0 : (r / n) << 16 | (gg / n) << 8 | (b / n);
			}
		}
		return c;
	}

	/* The values of a second raster at the grid (NaN without) */
	static double[][] drapeValues(Grid g, GeoReference dem, ImagePlus image) {
		ImageProcessor ip = image.getProcessor();
		GeoReference ig = GeoReference.of(image);
		double nd = noData(image);
		int nx = g.x().length, ny = g.y().length;
		double[][] v = new double[nx][ny];
		for (int i = 0; i < nx; i++) {
			for (int j = 0; j < ny; j++) {
				double[] p = pixelOf(dem, ig, g.x()[i], g.y()[j]);
				double val = Double.NaN;
				if (p != null && p[0] >= 0 && p[1] >= 0 && p[0] < ip.getWidth() && p[1] < ip.getHeight()) {
					val = ip.getPixelValue((int) p[0], (int) p[1]);
					if (!Double.isNaN(nd) && val == nd) {
						val = Double.NaN;
					}
				}
				v[i][j] = val;
			}
		}
		return v;
	}

	/* ----------------------------- Terrain ----------------------------- */

	/**
	 * An elevation model as a 3D plot: surface, grid lines, contour lines or a
	 * wireframe, colored by height, with a draped image or the values of a second
	 * raster; rois: with the ROIs on the terrain (points, lines, profile walls).
	 */
	static void terrain(Shell shell, boolean rois) {
		String title = rois ? "3D Terrain with ROIs" : "3D Terrain";
		List<ImagePlus> all = images();
		List<ImagePlus> dems = new ArrayList<>();
		for (ImagePlus i : all) {
			if (i.getType() != ImagePlus.COLOR_RGB && GeoReference.of(i) != null) {
				dems.add(i);
			}
		}
		if (dems.isEmpty()) {
			GeoAnalysis.info(shell, title, "Please open a georeferenced elevation model (a single band raster, e.g., a DEM, DSM or canopy height model).");
			return;
		}
		String[] demItems = dems.stream().map(ImagePlus::getTitle).toArray(String[]::new);
		/* The colors: by height, an image as displayed, the values of a raster */
		List<String> colorItems = new ArrayList<>(List.of(HEIGHT));
		List<Object[]> colorSources = new ArrayList<>();
		colorSources.add(null);
		for (ImagePlus i : all) {
			if (GeoReference.of(i) == null) {
				continue;
			}
			colorItems.add("Image as displayed: " + i.getTitle());
			colorSources.add(new Object[] { i, Boolean.TRUE });
			if (i.getType() != ImagePlus.COLOR_RGB && !i.isComposite()) {
				colorItems.add("Values with the color map: " + i.getTitle());
				colorSources.add(new Object[] { i, Boolean.FALSE });
			}
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title, rois
				? "The elevation model as a 3D plot with the ROIs on the terrain: points as spheres, lines and outlines on the surface or as walls (profiles). "
						+ "The plot is shown in the 3D view (rotate with the mouse, export as HTML, glTF or image)."
				: "The elevation model as a 3D plot in the 3D view: a surface colored by height, with a draped image (e.g., an orthophoto) "
						+ "or the values of another raster (e.g., canopy height, slope), contour lines or a wireframe. Rotate it with the mouse, "
						+ "export it as HTML, glTF or an image (e.g., for a map layout). The vertical exaggeration draws the relief steeper "
						+ "(a large area would look flat); the height axis shows the real heights.",
				"Plot");
		int dem = d.choice("Elevation model:", demItems, 0, "A single band raster with heights (nodata is left out)");
		int style = d.choice("Plot:", TERRAIN_STYLES, 0, null);
		int color = d.choice("Colors:", colorItems.toArray(new String[0]), 0,
				"By height, an image draped over the terrain (e.g., an orthophoto, land cover) or the values of another raster with a color bar");
		int map = d.choice("Color map:", colorMaps(), 0, "The colors of the heights or values (the LUT of the image: the lookup table of the elevation model)");
		int ve = d.text("Vertical exaggeration:", "auto", "Only the drawing: the heights are drawn this many times steeper than they are, the numbers of the height axis stay the real heights. 1: true proportions (a large area looks flat). auto: the height range drawn about a tenth as long as the longer side (e.g., 10 for a 1\u00b0 tile of an elevation model)");
		int res = d.text("Resolution (cells):", "300", "The cells on the longer side (block means of the pixels; more cells: more detail, slower)");
		int interval = d.text("Contour interval:", "auto", "The height difference of the contour lines (auto: 10 levels)");
		int floorField = d.text("Contour lines below the terrain:", format(FLOOR_DISTANCE),
				"Contour lines on the floor: the distance below the lowest point in multiples of the height range of the terrain (0: directly below)");
		int inside = d.check("Only inside the selection", false, "An area selection of the image: the terrain inside of it");
		int roiSource = -1, lines = -1, attr = -1;
		if (rois) {
			roiSource = d.choice("ROIs:", ROI_SOURCES, 0, null);
			lines = d.choice("Lines and outlines:", LINE_STYLES, 0, "Walls: a curtain from the line on the terrain down to the floor (a profile)");
			attr = d.text("Color points by:", "", "An attribute (property) of the point ROIs (numbers with the color map, else a color for each value)");
		}
		d.onChange(x -> {
			int s = Arrays.asList(TERRAIN_STYLES).indexOf(x.live(style));
			x.enable(interval, s == 2 || s == 3);
			x.enable(floorField, s == 2);
		});
		if (d.open() != Window.OK) {
			return;
		}
		ImagePlus imp = dems.get(d.index(dem));
		Object[] cs = colorSources.get(d.index(color));
		int styleIndex = d.index(style);
		int[] ramp = ramp(d.get(map), imp);
		String veText = d.get(ve);
		int cells = (int) Math.max(10, Math.min(2000, d.number(res, 300)));
		double contourStep = d.number(interval, 0);
		double floorDistance = Math.max(0, Math.min(100, d.number(floorField, FLOOR_DISTANCE)));
		Roi sel = imp.getRoi();
		Roi area = d.bool(inside) && sel != null && sel.isArea() ? sel : null;
		List<Roi> roiList = rois ? rois(imp, d.index(roiSource)) : List.of();
		boolean walls = rois && d.index(lines) == 1;
		String attribute = rois ? d.get(attr).trim() : "";
		if (rois && roiList.isEmpty()) {
			GeoAnalysis.info(shell, title, "There are no ROIs (draw points or lines or add ROIs to the ROI Manager).");
			return;
		}
		ImageProcessor ip = imp.getProcessor();
		Rectangle r = area != null ? area.getBounds().intersection(new Rectangle(0, 0, imp.getWidth(), imp.getHeight()))
				: new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		ImageProcessor mask = area != null ? area.getMask() : null;
		Rectangle rb = area != null ? area.getBounds() : null;
		if (mask != null && (rb.x != r.x || rb.y != r.y || rb.width != r.width || rb.height != r.height)) {
			/* The mask of the part inside of the image */
			mask = mask.duplicate();
			mask.setRoi(r.x - rb.x, r.y - rb.y, r.width, r.height);
			mask = mask.crop();
		}
		ImageProcessor fm = mask;
		job(shell, title, monitor -> {
			monitor.beginTask("The plot of " + imp.getTitle(), org.eclipse.core.runtime.IProgressMonitor.UNKNOWN);
			/* With the export action in the toolbar of the 3D view (HTML, Blender) */
			terrainPlot(imp, ip, r, fm, cells, veText, styleIndex, cs, ramp, contourStep, roiList, walls, attribute, null, floorDistance).exportAction(true)
					.show();
			return null;
		});
	}

	/* The plot of an elevation model (see terrain; IllegalStateException: a message) */
	static Plot3D terrainPlot(ImagePlus imp, ImageProcessor ip, Rectangle r, ImageProcessor fm, int cells, String veText, int styleIndex, Object[] cs,
			int[] ramp, double contourStep, List<Roi> roiList, boolean walls, String attribute) {
		return terrainPlot(imp, ip, r, fm, cells, veText, styleIndex, cs, ramp, contourStep, roiList, walls, attribute, null, FLOOR_DISTANCE);
	}

	/* The default distance of the contour lines on the floor below the terrain (multiples of its height range) */
	static final double FLOOR_DISTANCE = 4;

	/* fixed: the value range of all frames of an animation (else null: the range of the raster) */
	static Plot3D terrainPlot(ImagePlus imp, ImageProcessor ip, Rectangle r, ImageProcessor fm, int cells, String veText, int styleIndex, Object[] cs,
			int[] ramp, double contourStep, List<Roi> roiList, boolean walls, String attribute, double[] fixed, double floorDistance) {
		GeoReference g = GeoReference.of(imp);
		Grid grid = grid(ip, noData(imp), r, fm, step(r, cells), g.gt, null);
		double[] zr = grid.range();
		if (zr == null || grid.x().length < 2 || grid.y().length < 2) {
			throw new IllegalStateException("The elevation model has no values in this area.");
		}
		if (fixed != null) {
			zr = fixed.clone();
			/* Contour lines at the same values in each frame */
			if (contourStep <= 0) {
				contourStep = niceStep((zr[1] - zr[0]) / 10);
			}
		}
		double[] m = metres(g, grid.x(), grid.y());
		double groundX = Math.abs(grid.x()[grid.x().length - 1] - grid.x()[0]) * m[0];
		double groundY = Math.abs(grid.y()[grid.y().length - 1] - grid.y()[0]) * m[1];
		double factor = exaggeration(veText, Math.max(groundX, groundY), zr[1] - zr[0]);
		String unit = valueUnit(imp, "m");
		Plot3D plot = new Plot3D().title(plain(imp.getTitle()));
		String[] at = axisTitles(g, "Height [" + unit + "]");
		plot.axisTitles(at[0], at[1], at[2]);
		/* The contour lines on the floor below the terrain (not covered by the surface) */
		boolean floorContours = styleIndex == 2;
		fix(plot, floorContours ? aspectWithFloor(plot, groundX, groundY, zr[0], zr[1], factor, floorDistance) : aspect(plot, groundX, groundY, zr[0], zr[1], factor, true),
				fixed);
		addTerrain(plot, grid, g, styleIndex, cs, ramp, contourStep, zr);
		if (cs != null && !(Boolean) cs[1]) {
			/* A short title (a long file name makes the legend wider than the plot) */
			ImagePlus values = (ImagePlus) cs[0];
			String vu = valueUnit(values, "");
			plot.colorBarTitle(values == imp ? "Height [" + unit + "]" : !vu.isEmpty() ? plain(shortName(values.getTitle(), 16)) + " [" + plain(vu) + "]"
					: plain(shortName(values.getTitle(), 24)));
		} else if (cs == null) {
			plot.colorBarTitle("Height [" + unit + "]");
		}
		if (!roiList.isEmpty()) {
			addRois(plot, imp, ip, g, roiList, walls, attribute, zr, grid.step());
		}
		return plot;
	}

	/* The terrain layers of a style (see TERRAIN_STYLES) */
	static void addTerrain(Plot3D plot, Grid grid, GeoReference g, int style, Object[] colors, int[] ramp, double contourStep, double[] zr) {
		double[] x = grid.x(), y = grid.y();
		double[][] z = grid.v();
		if (style <= 2) {
			Plot3D.Surface s = Plot3D.surface(x, y, z).mesh(style == 1).colorMap(ramp);
			if (colors != null) {
				ImagePlus image = (ImagePlus) colors[0];
				if ((Boolean) colors[1]) {
					s.colors(drapeColors(grid, g, image)).label(plain(image.getTitle()));
				} else {
					s.values(drapeValues(grid, g, image));
				}
			}
			plot.add(s);
		}
		if (style == 2 || style == 3) {
			/* The colors of the color map (also on the floor) */
			Plot3D.Contour c = Plot3D.contour(x, y, z).onFloor(style == 2).colorMap(ramp);
			if (contourStep > 0) {
				List<Double> lv = new ArrayList<>();
				for (double l = Math.ceil(zr[0] / contourStep) * contourStep; l <= zr[1] && lv.size() < 500; l += contourStep) {
					lv.add(l);
				}
				c.levels(lv.stream().mapToDouble(Double::doubleValue).toArray());
			} else {
				c.levels(10);
			}
			plot.add(c);
		}
		if (style == 4) {
			plot.add(Plot3D.wireframe(x, y, z).step(Math.max(1, Math.max(x.length, y.length) / 100)).colorMap(ramp));
		}
	}

	/* The ROIs of a source (see ROI_SOURCES) */
	static List<Roi> rois(ImagePlus imp, int source) {
		List<Roi> l = new ArrayList<>();
		RoiManager rm = RoiManager.getInstance();
		if (source == 2 || rm == null) {
			if (imp.getRoi() != null) {
				l.add(imp.getRoi());
			}
			return l;
		}
		Roi[] rs = source == 1 && rm.getSelectedIndexes().length > 0 ? rm.getSelectedRoisAsArray() : rm.getRoisAsArray();
		l.addAll(Arrays.asList(rs));
		return l;
	}

	/* The height of the terrain at a pixel (NaN without data) */
	private static double height(ImageProcessor ip, double noData, double x, double y) {
		int nx = (int) Math.floor(x), ny = (int) Math.floor(y);
		if (nx < 0 || ny < 0 || nx >= ip.getWidth() || ny >= ip.getHeight()) {
			return Double.NaN;
		}
		double v = ip.getPixelValue(nx, ny);
		if (Double.isNaN(v) || !Double.isNaN(noData) && v == noData) {
			return Double.NaN;
		}
		double b = GeoAnalysis.interpolate(ip, x, y);
		return Double.isNaN(b) ? v : b;
	}

	/* Adds the points of a path (in pixels, densified by step pixels) to the lists, then a gap (NaN) */
	private static void path(List<double[]> out, FloatPolygon p, boolean close, double step, ImageProcessor ip, double nd, GeoReference g, double lift) {
		int n = p.npoints;
		int segments = close ? n : n - 1;
		for (int k = 0; k < segments; k++) {
			double ax = p.xpoints[k], ay = p.ypoints[k], bx = p.xpoints[(k + 1) % n], by = p.ypoints[(k + 1) % n];
			int parts = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, by - ay) / step));
			for (int q = 0; q <= parts; q++) {
				if (q == parts && k < segments - 1) {
					continue;
				}
				double px = ax + (bx - ax) * q / parts, py = ay + (by - ay) * q / parts;
				double[] m = g.map(px, py);
				double h = height(ip, nd, px, py);
				out.add(new double[] { m[0], m[1], Double.isNaN(h) ? Double.NaN : h + lift });
			}
		}
		out.add(new double[] { Double.NaN, Double.NaN, Double.NaN });
	}

	/* The ROIs on the terrain: points as spheres (colored by an attribute), lines and outlines on the surface or as walls */
	static void addRois(Plot3D plot, ImagePlus imp, ImageProcessor ip, GeoReference g, List<Roi> rois, boolean walls, String attribute, double[] zr,
			int step) {
		double nd = noData(imp);
		double lift = (zr[1] - zr[0]) * 0.004;
		List<double[]> path = new ArrayList<>();
		List<double[]> points = new ArrayList<>();
		List<String> keys = new ArrayList<>();
		for (Roi roi : rois) {
			if (roi instanceof PointRoi pr) {
				FloatPolygon p = pr.getFloatPolygon();
				for (int k = 0; k < p.npoints; k++) {
					double h = height(ip, nd, p.xpoints[k], p.ypoints[k]);
					if (Double.isNaN(h)) {
						continue;
					}
					double[] m = g.map(p.xpoints[k], p.ypoints[k]);
					points.add(new double[] { m[0], m[1], h + lift * 2 });
					keys.add(attribute.isEmpty() ? null : roi.getProperty(attribute));
				}
			} else if (roi.isLine()) {
				path(path, roi.getFloatPolygon(), false, Math.max(1, step / 2.0), ip, nd, g, lift);
			} else if (roi.isArea()) {
				if (roi instanceof ShapeRoi s) {
					for (Roi part : s.getRois()) {
						path(path, part.getFloatPolygon(), true, Math.max(1, step / 2.0), ip, nd, g, lift);
					}
				} else {
					path(path, roi.getFloatPolygon(), true, Math.max(1, step / 2.0), ip, nd, g, lift);
				}
			}
		}
		if (!path.isEmpty()) {
			double[] x = path.stream().mapToDouble(a -> a[0]).toArray(), y = path.stream().mapToDouble(a -> a[1]).toArray(),
					z = path.stream().mapToDouble(a -> a[2]).toArray();
			if (walls) {
				plot.add(Plot3D.filledLine(x, y, z).color(0x1F77B4).alpha(0.65).label("Profiles"));
			} else {
				plot.add(Plot3D.line(x, y, z).color(0xD62728).label("Lines"));
			}
		}
		if (!points.isEmpty()) {
			double[] x = points.stream().mapToDouble(a -> a[0]).toArray(), y = points.stream().mapToDouble(a -> a[1]).toArray(),
					z = points.stream().mapToDouble(a -> a[2]).toArray();
			Plot3D.Scatter s = Plot3D.scatter(x, y, z).size(0.1).color(0xD62728).label("Points");
			if (!attribute.isEmpty()) {
				double[] values = new double[keys.size()];
				boolean numbers = true;
				for (int k = 0; k < keys.size() && numbers; k++) {
					try {
						values[k] = keys.get(k) == null ? Double.NaN : Double.parseDouble(keys.get(k).trim());
					} catch (NumberFormatException e) {
						numbers = false;
					}
				}
				if (numbers) {
					s.values(values).colorMap(PlotLegend.VIRIDIS);
				} else {
					Map<String, Integer> categories = new LinkedHashMap<>();
					int[] colors = new int[keys.size()];
					for (int k = 0; k < keys.size(); k++) {
						String key = keys.get(k) == null ? "" : keys.get(k);
						int c = categories.computeIfAbsent(key, q -> categories.size());
						colors[k] = Plot3D.CATEGORY_COLORS[c % Plot3D.CATEGORY_COLORS.length];
					}
					s.colors(colors);
				}
			}
			plot.add(s);
		}
	}

	/* ----------------------------- Stack ----------------------------- */

	/**
	 * A stack (slices, or the channels or frames of an image without slices) as a
	 * 3D plot: isosurfaces of the volume, the slices as planes colored by value or
	 * as surfaces with the values as heights (e.g., horizons, layers of an earth
	 * profile), all in one plot.
	 */
	static void stack(Shell shell) {
		String title = "3D Stack";
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || imp.getStackSize() < 2) {
			GeoAnalysis.info(shell, title, "Please open a stack (slices, bands or frames), e.g., a voxel model of the subsurface, soil layers, "
					+ "horizons as bands or a time series.");
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, title, "Please use a stack of values (not RGB).");
			return;
		}
		int[] dims = imp.getDimensions();
		/* The planes: slices, else channels, else frames */
		int kind = dims[3] > 1 ? 0 : dims[2] > 1 ? 1 : 2;
		int planes = kind == 0 ? dims[3] : kind == 1 ? dims[2] : dims[4];
		ij.measure.Calibration cal = imp.getCalibration();
		String zUnit = cal.getZUnit() == null || cal.getZUnit().isBlank() || cal.getZUnit().equals("pixel") ? "" : cal.getZUnit();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title, "The " + planes + " " + (kind == 0 ? "slices" : kind == 1 ? "channels (bands)" : "frames")
				+ " of " + imp.getTitle() + " in one 3D plot: isosurfaces of the volume (e.g., a voxel model of the subsurface, a concentration), "
				+ "the slices as planes colored by value (e.g., layers of an earth profile) or as surfaces with the values as heights "
				+ "(e.g., horizons or groundwater levels as bands).", "Plot");
		int plotKind = d.choice("Plot:", STACK_PLOTS, 0, null);
		int levels = d.text("Iso values:", "auto", "One or more values (e.g., 100, 250); auto: the median, or the quartiles for several isosurfaces");
		int every = d.text("Every n-th slice:", "auto", "Planes and surfaces: every n-th slice (auto: at most 12)");
		int spacing = d.text("Slice distance" + (zUnit.isEmpty() ? "" : " (" + zUnit + ")") + ":", format(cal.pixelDepth),
				"The distance of the slices (the voxel depth of the calibration)");
		int top = d.text("Height of the first slice:", "0", "z of the first slice (e.g., the surface height)");
		int down = d.check("Slices downwards (depth)", true, "The first slice on top, the next ones below (e.g., soil or earth profiles, boreholes)");
		int ve = d.text("Vertical exaggeration:", "auto", "Only the drawing: the heights are drawn this many times steeper than they are, the numbers of the height axis stay the real heights. 1: true proportions (a large area looks flat). auto: the height range drawn about a tenth as long as the longer side (e.g., 10 for a 1\u00b0 tile of an elevation model)");
		int res = d.text("Resolution (cells):", "150", "The cells on the longer side (block means)");
		int map = d.choice("Color map:", colorMaps(), 1, "The colors of the values (the LUT of the image: the lookup table of the stack)");
		int opacity = d.text("Opacity (0-1):", "0.75", "Transparent layers show the ones behind them");
		d.onChange(x -> {
			int p = Arrays.asList(STACK_PLOTS).indexOf(x.live(plotKind));
			x.enable(levels, p <= 1);
			x.enable(every, p >= 2);
			x.enable(spacing, p <= 2);
			x.enable(top, p <= 2);
			x.enable(down, p <= 2);
		});
		if (d.open() != Window.OK) {
			return;
		}
		int pk = d.index(plotKind);
		String levelText = d.get(levels).trim(), everyText = d.get(every).trim();
		double dz = d.number(spacing, cal.pixelDepth), z0 = d.number(top, 0);
		boolean downwards = d.bool(down);
		String veText = d.get(ve);
		int cells = (int) Math.max(5, Math.min(1000, d.number(res, 150)));
		int[] ramp = ramp(d.get(map), imp);
		double alpha = Math.max(0.05, Math.min(1, d.number(opacity, 0.75)));
		Roi sel = imp.getRoi();
		Rectangle r = sel != null && sel.isArea() ? sel.getBounds().intersection(new Rectangle(0, 0, imp.getWidth(), imp.getHeight()))
				: new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		ImageStack st = imp.getStack();
		int c = imp.getC(), zc = imp.getZ(), t = imp.getT();
		List<ImageProcessor> ips = new ArrayList<>();
		List<String> labels = new ArrayList<>();
		for (int k = 1; k <= planes; k++) {
			int index = kind == 0 ? imp.getStackIndex(c, k, t) : kind == 1 ? imp.getStackIndex(k, zc, t) : imp.getStackIndex(c, zc, k);
			ips.add(st.getProcessor(index));
			String l = st.getShortSliceLabel(index);
			labels.add(l == null || l.isBlank() ? (kind == 1 ? "Band " : "Slice ") + k : l);
		}
		job(shell, title, monitor -> {
			monitor.beginTask("The plot of " + imp.getTitle(), org.eclipse.core.runtime.IProgressMonitor.UNKNOWN);
			stackPlot(imp, ips, labels, r, cal, pk, levelText, everyText, dz, z0, downwards, veText, cells, ramp, alpha, zUnit).exportAction(true).show();
			return null;
		});
	}

	/* The plot of the planes of a stack (see stack; IllegalStateException: a message) */
	static Plot3D stackPlot(ImagePlus imp, List<ImageProcessor> ips, List<String> labels, Rectangle r, ij.measure.Calibration cal, int pk,
			String levelText, String everyText, double dz, double z0, boolean downwards, String veText, int cells, int[] ramp, double alpha, String zUnit) {
		return stackPlot(imp, ips, labels, r, cal, pk, levelText, everyText, dz, z0, downwards, veText, cells, ramp, alpha, zUnit, null);
	}

	/* fixed: the value range of all frames of an animation (else null: the range of the stack) */
	static Plot3D stackPlot(ImagePlus imp, List<ImageProcessor> ips, List<String> labels, Rectangle r, ij.measure.Calibration cal, int pk,
			String levelText, String everyText, double dz, double z0, boolean downwards, String veText, int cells, int[] ramp, double alpha, String zUnit,
			double[] fixed) {
		int planes = ips.size();
		GeoReference g = GeoReference.of(imp);
		double[] calXY = { cal.pixelWidth, cal.pixelHeight };
		int step = step(r, cells);
		double nd = noData(imp);
		List<Grid> grids = new ArrayList<>();
		for (ImageProcessor ip : ips) {
			grids.add(grid(ip, nd, r, null, step, g != null ? g.gt : null, calXY));
		}
		Grid first = grids.get(0);
		double[] x = first.x(), y = first.y();
		if (x.length < 2 || y.length < 2) {
			throw new IllegalStateException("The area is too small.");
		}
		double[] m = g != null ? metres(g, x, y) : new double[] { 1, 1 };
		double groundX = Math.abs(x[x.length - 1] - x[0]) * m[0], groundY = Math.abs(y[y.length - 1] - y[0]) * m[1];
		double vmin = Double.MAX_VALUE, vmax = -Double.MAX_VALUE;
		for (Grid gr : grids) {
			double[] rr = gr.range();
			if (rr != null) {
				vmin = Math.min(vmin, rr[0]);
				vmax = Math.max(vmax, rr[1]);
			}
		}
		if (vmin > vmax && fixed == null) {
			throw new IllegalStateException("The stack has no values.");
		}
		if (fixed != null) {
			vmin = fixed[0];
			vmax = fixed[1];
		}
		String vUnit = valueUnit(imp, "value");
		String zTitle = "Height" + (zUnit.isEmpty() ? "" : " [" + zUnit + "]");
		double[] zs = new double[planes];
		for (int k = 0; k < planes; k++) {
			zs[k] = downwards ? z0 - k * dz : z0 + k * dz;
		}
		Plot3D plot = new Plot3D();
		double factor;
		if (pk == 3) {
			/* Surfaces: the values are the heights */
			factor = exaggeration(veText, Math.max(groundX, groundY), vmax - vmin);
			String[] at = axisTitles(g, (vUnit.equals("value") ? "Height" : "Height [" + plain(vUnit) + "]"));
			plot.axisTitles(at[0], at[1], at[2]);
			fix(plot, aspect(plot, groundX, groundY, vmin, vmax, factor, true), fixed);
			int n = 0;
			for (int k : planes(planes, everyText)) {
				plot.add(Plot3D.surface(x, y, grids.get(k).v()).mesh(false).color(Plot3D.CATEGORY_COLORS[n++ % Plot3D.CATEGORY_COLORS.length])
						.alpha(alpha).label(plain(labels.get(k))));
			}
		} else {
			double zRange = Math.abs(zs[planes - 1] - zs[0]);
			factor = exaggeration(veText, Math.max(groundX, groundY), zRange);
			String[] at = axisTitles(g, zTitle);
			plot.axisTitles(at[0], at[1], at[2]);
			aspect(plot, groundX, groundY, Math.min(zs[0], zs[planes - 1]), Math.max(zs[0], zs[planes - 1]), factor, !downwards);
			plot.colorBarTitle(plain(vUnit.equals("value") ? shortName(imp.getTitle(), 24) : vUnit));
			if (pk == 2) {
				for (int k : planes(planes, everyText)) {
					double[][] flat = new double[x.length][y.length];
					for (double[] row : flat) {
						Arrays.fill(row, zs[k]);
					}
					plot.add(Plot3D.surface(x, y, flat).values(grids.get(k).v()).valueRange(vmin, vmax).colorMap(ramp).mesh(false).alpha(alpha));
				}
			} else {
				/* The volume (z ascending for the mesh) */
				double[] zAsc = new double[planes];
				float[] vol = volume(grids, zs, zAsc);
				double[] lv = isoLevels(levelText, vol, pk == 1 ? 3 : 1);
				if (lv.length == 0) {
					throw new IllegalStateException("No iso value.");
				}
				for (int q = 0; q < lv.length; q++) {
					Plot3D.Isosurface iso = Plot3D.isosurface(x, y, zAsc, vol, lv[q]).label("\u2265 " + format(lv[q]));
					if (lv.length == 1) {
						iso.colorMap(ramp).alpha(Math.max(alpha, 0.9));
					} else {
						double f = lv.length == 1 ? 0.5 : q / (double) (lv.length - 1);
						iso.color(PlotLegend.rampColor(ramp, 0, 1, f)).alpha(q == lv.length - 1 ? Math.max(alpha, 0.9) : alpha * 0.6);
					}
					plot.add(iso);
				}
				if (lv.length == 1) {
					plot.colorBarTitle(zTitle);
				}
			}
		}
		plot.title(plain(imp.getTitle()));
		return plot;
	}

	/* The volume of the grids of the planes (z ascending for the mesh, see IsoSurface), zAsc: the heights */
	static float[] volume(List<Grid> grids, double[] zs, double[] zAsc) {
		int planes = grids.size();
		int w = grids.get(0).x().length, h = grids.get(0).y().length;
		boolean reverse = zs[planes - 1] < zs[0];
		float[] vol = new float[w * h * planes];
		for (int k = 0; k < planes; k++) {
			int src = reverse ? planes - 1 - k : k;
			zAsc[k] = zs[src];
			double[][] v = grids.get(src).v();
			for (int j = 0; j < h; j++) {
				for (int i = 0; i < w; i++) {
					vol[(k * h + j) * w + i] = (float) v[i][j];
				}
			}
		}
		return vol;
	}

	/* A title without the file extension, shortened to max characters (with an ellipsis) */
	static String shortName(String title, int max) {
		String t = title == null ? "" : title.replaceAll("(?i)\\.(tiff?|vrt|img|asc|nc|jp2|png|jpe?g|hgt|dem|zarr)$", "");
		return t.length() <= max ? t : t.substring(0, Math.max(1, max - 1)) + "\u2026";
	}

	/* A round step (1, 2 or 5 times a power of ten) */
	static double niceStep(double raw) {
		if (!(raw > 0) || Double.isInfinite(raw)) {
			return 1;
		}
		double p = Math.pow(10, Math.floor(Math.log10(raw)));
		double f = raw / p;
		return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * p;
	}

	/* The indexes of the planes: every n-th (auto: at most 12), the last one included */
	static int[] planes(int n, String every) {
		int s;
		try {
			s = Math.max(1, Integer.parseInt(every.trim()));
		} catch (NumberFormatException e) {
			s = Math.max(1, (int) Math.ceil(n / 12.0));
		}
		List<Integer> l = new ArrayList<>();
		for (int k = 0; k < n; k += s) {
			l.add(k);
		}
		if (l.get(l.size() - 1) != n - 1 && s > 1 && l.size() < 13) {
			l.add(n - 1);
		}
		return l.stream().mapToInt(Integer::intValue).toArray();
	}

	/* The iso values of the text or the median (one) or the quartiles (several) of the values */
	static double[] isoLevels(String text, float[] vol, int auto) {
		List<Double> l = new ArrayList<>();
		for (String s : text.split("[;,\\s]+")) {
			try {
				l.add(Double.parseDouble(s.trim()));
			} catch (NumberFormatException e) {
				/* auto */
			}
		}
		if (!l.isEmpty()) {
			return l.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		}
		float[] v = new float[vol.length];
		int n = 0;
		for (float f : vol) {
			if (!Float.isNaN(f)) {
				v[n++] = f;
			}
		}
		if (n == 0) {
			return new double[0];
		}
		Arrays.sort(v, 0, n);
		if (auto == 1) {
			return new double[] { v[n / 2] };
		}
		return new double[] { v[n / 4], v[n / 2], v[3 * n / 4] };
	}

	/* ----------------------------- Distribution of the heights ----------------------------- */

	/**
	 * The hypsometric curve (the share of the area above each height) with the
	 * hypsometric integral and a histogram of the areas of the heights.
	 */
	static void distribution(Shell shell) {
		String title = "Elevation Distribution";
		ImagePlus imp = GeoAnalysis.image(shell, title);
		if (imp == null) {
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, title, "Please use an elevation model (a single band raster), not an RGB image.");
			return;
		}
		Roi sel = imp.getRoi();
		ImageProcessor ip = imp.getProcessor();
		GeoReference g = GeoReference.of(imp);
		double nd = noData(imp);
		Rectangle r = sel != null && sel.isArea() ? sel.getBounds().intersection(new Rectangle(0, 0, imp.getWidth(), imp.getHeight()))
				: new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		ImageProcessor mask = sel != null && sel.isArea() ? sel.getMask() : null;
		Rectangle mb = sel != null ? sel.getBounds() : r;
		run(shell, title, () -> {
			int bins = 50;
			double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
			for (int y = r.y; y < r.y + r.height; y++) {
				for (int x = r.x; x < r.x + r.width; x++) {
					if (mask != null && mask.get(x - mb.x, y - mb.y) == 0) {
						continue;
					}
					double v = ip.getPixelValue(x, y);
					if (Double.isNaN(v) || !Double.isNaN(nd) && v == nd) {
						continue;
					}
					min = Math.min(min, v);
					max = Math.max(max, v);
				}
			}
			if (!(max > min)) {
				return "The elevation model has no range of heights here.";
			}
			double[] area = new double[bins];
			double total = 0, sum = 0;
			boolean geo = g.geographic;
			double[] gt = g.gt;
			double f = unitFactor(g.unit);
			for (int y = r.y; y < r.y + r.height; y++) {
				double pa = geo ? Math.abs(gt[1] * 111320 * Math.cos(Math.toRadians(gt[3] + (y + 0.5) * gt[5])) * gt[5] * 110574)
						: Math.abs(gt[1] * gt[5] - gt[2] * gt[4]) * f * f;
				for (int x = r.x; x < r.x + r.width; x++) {
					if (mask != null && mask.get(x - mb.x, y - mb.y) == 0) {
						continue;
					}
					double v = ip.getPixelValue(x, y);
					if (Double.isNaN(v) || !Double.isNaN(nd) && v == nd) {
						continue;
					}
					int b = Math.min(bins - 1, (int) ((v - min) / (max - min) * bins));
					area[b] += pa;
					total += pa;
					sum += v * pa;
				}
			}
			double mean = sum / total;
			double hi = (mean - min) / (max - min);
			String unit = valueUnit(imp, "m");
			boolean km = total > 1e6;
			double scale = km ? 1e-6 : 1;
			String areaUnit = km ? "km\u00b2" : "m\u00b2";
			double[] h = new double[bins + 1], above = new double[bins + 1];
			double acc = total;
			for (int b = 0; b <= bins; b++) {
				h[b] = min + (max - min) * b / bins;
				above[b] = acc / total * 100;
				if (b < bins) {
					acc -= area[b];
				}
			}
			double[] centers = new double[bins], areas = new double[bins];
			for (int b = 0; b < bins; b++) {
				centers[b] = min + (max - min) * (b + 0.5) / bins;
				areas[b] = area[b] * scale;
			}
			String hiText = String.format(Locale.ROOT, "Hypsometric integral %.3f, mean %s %s, area %s %s", hi, format(Math.round(mean * 10) / 10.0), unit,
					format(Math.round(total * scale * 100) / 100.0), areaUnit);
			Display.getDefault().asyncExec(() -> {
				Plot curve = new Plot("Hypsometric curve of " + imp.getTitle(), "Area above the height [%]", "Height [" + unit + "]");
				curve.setLimits(0, 100, h[0], h[h.length - 1]);
				curve.setColor(java.awt.Color.decode("#1F77B4"));
				curve.setLineWidth(2);
				curve.addPoints(above, h, Plot.LINE);
				curve.setColor(java.awt.Color.DARK_GRAY);
				curve.addLabel(0.02, 0.05, hiText);
				curve.show();
				Plot hist = new Plot("Elevation histogram of " + imp.getTitle(), "Height [" + unit + "]", "Area [" + areaUnit + "]");
				hist.setColor(java.awt.Color.decode("#2CA02C"), java.awt.Color.decode("#2CA02C"));
				hist.addPoints(centers, areas, Plot.BAR);
				hist.setLimitsToFit(true);
				hist.show();
			});
			return null;
		});
	}

	/* ----------------------------- Image of the 3D view ----------------------------- */

	/**
	 * The image of the 3D view as displayed (e.g., a 3D plot) in ImageJ: for a map
	 * layout (Add a Plot or Image to the Map Preview), a report or to save it.
	 */
	static void viewImage(Shell shell) {
		BufferedImage bi;
		try {
			bi = Plot3D.viewImage(5000);
		} catch (IllegalStateException e) {
			GeoAnalysis.info(shell, "3D View as Image", e.getMessage());
			return;
		}
		new ImagePlus("3D view", bi).show();
	}

	/* ----------------------------- Running ----------------------------- */

	/* A computation in a background thread (the result: an error text or null) */
	private static void run(Shell shell, String title, java.util.concurrent.Callable<String> work) {
		job(shell, title, monitor -> work.call());
	}

	/** A work of a job with the progress monitor (returns a message or null). */
	interface Work {
		String call(org.eclipse.core.runtime.IProgressMonitor monitor) throws Exception;
	}

	/*
	 * Runs the work as a job (the progress in the status bar and the Progress
	 * view, canceled with the monitor); a message is shown in a dialog
	 */
	static void job(Shell shell, String title, Work work) {
		ij.IJ.showStatus(title + "...");
		org.eclipse.core.runtime.jobs.Job job = new org.eclipse.core.runtime.jobs.Job(title) {
			@Override
			protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor) {
				String error;
				try {
					error = work.call(monitor);
				} catch (IllegalStateException e) {
					error = e.getMessage();
				} catch (Exception | OutOfMemoryError e) {
					error = "The plot failed: " + (e.getMessage() != null ? e.getMessage() : e.toString());
				}
				ij.IJ.showStatus("");
				if (monitor.isCanceled()) {
					return org.eclipse.core.runtime.Status.CANCEL_STATUS;
				}
				if (error != null) {
					GeoAnalysis.info(shell, title, error);
				}
				return org.eclipse.core.runtime.Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}
}
