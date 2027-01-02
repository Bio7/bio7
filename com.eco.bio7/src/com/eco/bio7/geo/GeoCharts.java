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

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.spatial.Plot3D;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Plot;
import ij.gui.Roi;
import ij.measure.ResultsTable;
import ij.process.ImageProcessor;

/**
 * 2D charts of rasters and ROIs (ImageJ plots): the histogram of the areas of
 * the values, a scatter plot of two rasters with the correlation and the
 * regression line, the spectral signature of ROIs (the bands of a stack), time
 * series of ROIs (the frames), the values per zone as box plots (ROIs or the
 * classes of a raster) and the areas of the classes as bars; shown as a plot
 * window, added to a map preview or to a new map.
 */
final class GeoCharts {

	static final String[] CHARTS = { "Histogram (areas of the values)", "Scatter plot of two rasters", "Spectral signature (bands at ROIs)",
			"Time series (frames at ROIs)", "Values per zone (box plots)", "Class areas (bars)" };
	static final String[] OUTPUTS = { "Plot window", "Plot window and add it to the map preview", "Plot window and a new map with the chart" };
	static final String ROI_ZONES = "ROIs of the ROI Manager";
	static final String NONE = "None";
	private static final String TITLE = "2D Charts";
	/* The most values of a computation (a regular sample of larger rasters) */
	private static final long MAX_VALUES = 4_000_000;
	/* The most points drawn in a scatter plot */
	private static final int MAX_POINTS = 20_000;

	private GeoCharts() {
	}

	/* A chart: the plot and optionally a table */
	record Chart(Plot plot, ResultsTable table, String tableTitle) {
	}

	/** The dialog of the charts. */
	static void open(Shell shell) {
		List<ImagePlus> images = GeoPlot3D.images();
		if (images.isEmpty()) {
			GeoAnalysis.info(shell, TITLE, "Please open a raster (e.g., with GDAL).");
			return;
		}
		String[] titles = images.stream().map(ImagePlus::getTitle).toArray(String[]::new);
		List<String> seconds = new ArrayList<>(List.of(NONE, ROI_ZONES));
		seconds.addAll(Arrays.asList(titles));
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, "2D charts of rasters and ROIs: histogram, scatter plot of two rasters, spectral signature, "
				+ "time series, values per zone and class areas. The chart is a plot window (save, copy, list the values) and can be added to a map "
				+ "preview or a new map.", "Chart");
		int chart = d.choice("Chart:", CHARTS, 0, null);
		int raster = d.choice("Raster:", titles, 0,
				"Histogram, scatter (x), zones: the values (current band); signature: a stack of bands; time series: a stack of frames; class areas: a classified raster");
		int second = d.choice("Second raster or zones:", seconds.toArray(new String[0]), 0,
				"Scatter: the raster of y; values per zone: the ROIs or a classified raster as zones; class areas: none (the classes of the raster), the ROIs by an attribute or another classified raster");
		int rois = d.choice("ROIs:", GeoPlot3D.ROI_SOURCES, 0, "Signature, time series and zones of ROIs");
		int names = d.text("Names or classes from:", "", "An attribute (property) of the ROIs (empty: the names of the ROIs)");
		int bins = d.text("Bins:", "50", null);
		int inside = d.check("Only inside the selection", false, "Histogram, scatter, zones of a raster and class areas: the pixels in the area selection");
		int output = d.choice("Result:", OUTPUTS, 0, "Add it to the map preview of the raster (or the current preview) or start a new map with the Map Layout dialog");
		int width = d.text("Width on the map (% of the page):", "40", null);
		d.onChange(x -> {
			int c = Arrays.asList(CHARTS).indexOf(x.live(chart));
			boolean roiZones = ROI_ZONES.equals(x.live(second));
			x.enable(second, c == 1 || c == 4 || c == 5);
			x.enable(rois, c == 2 || c == 3 || (c == 4 || c == 5) && roiZones);
			x.enable(names, c == 2 || c == 3 || (c == 4 || c == 5) && roiZones);
			x.enable(bins, c == 0);
			x.enable(inside, c == 0 || c == 1 || (c == 4 || c == 5) && !roiZones);
			x.enable(width, !OUTPUTS[0].equals(x.live(output)));
		});
		if (d.open() != Window.OK) {
			return;
		}
		int c = d.index(chart);
		ImagePlus imp = images.get(d.index(raster));
		int si = d.index(second);
		boolean roiZones = si == 1;
		ImagePlus other = si < 2 ? null : images.get(si - 2);
		List<Roi> roiList = GeoPlot3D.rois(imp, d.index(rois));
		String attribute = d.get(names).trim();
		int nBins = (int) Math.max(2, Math.min(1000, d.number(bins, 50)));
		Roi sel = imp.getRoi();
		Roi area = d.bool(inside) && sel != null && sel.isArea() ? sel : null;
		int out = d.index(output);
		double percent = Math.max(5, Math.min(100, d.number(width, 40)));
		String error = switch (c) {
		case 1 -> other == null ? "Please choose the second raster (y) of the scatter plot." : null;
		case 2, 3 -> roiList.isEmpty() ? "Please draw a selection or add ROIs to the ROI Manager." : imp.getStackSize() < 2 ? imp.getTitle() + " is not a stack." : null;
		case 4 -> si == 0 ? "Please choose the zones (the ROIs or a classified raster)." : roiZones && roiList.isEmpty() ? "There are no ROIs (zones)." : null;
		case 5 -> roiZones ? (roiList.isEmpty() ? "There are no ROIs." : null)
				: (other != null ? other : imp).getType() == ImagePlus.COLOR_RGB ? "Please use a classified raster (class numbers), not an RGB image." : null;
		default -> imp.getType() == ImagePlus.COLOR_RGB ? "Please use a raster of values, not an RGB image." : null;
		};
		if (error != null) {
			GeoAnalysis.info(shell, TITLE, error);
			return;
		}
		/* A job: the progress in the status bar and the Progress view */
		GeoPlot3D.job(shell, TITLE + ": " + CHARTS[c], monitor -> {
			monitor.beginTask(CHARTS[c], org.eclipse.core.runtime.IProgressMonitor.UNKNOWN);
			Chart result;
			try {
				result = switch (c) {
				case 0 -> histogram(imp, area, nBins);
				case 1 -> scatter(imp, other, area);
				case 2 -> profiles(imp, roiList, attribute, false);
				case 3 -> profiles(imp, roiList, attribute, true);
				case 4 -> zones(imp, roiZones ? null : other, roiList, attribute, area);
				default -> classAreas(other != null ? other : imp, roiZones ? roiList : null, attribute, other != null ? null : area);
				};
			} catch (RuntimeException e) {
				if (e instanceof IllegalStateException) {
					throw e;
				}
				return "The chart failed: " + (e.getMessage() != null ? e.getMessage() : e.toString());
			} finally {
				monitor.done();
			}
			if (!monitor.isCanceled()) {
				Display.getDefault().asyncExec(() -> show(shell, result, imp, out, percent));
			}
			return null;
		});
	}

	/* Shows the chart and adds it to a map preview or a new map */
	private static void show(Shell shell, Chart chart, ImagePlus imp, int output, double percent) {
		chart.plot().show();
		if (chart.table() != null) {
			chart.table().show(chart.tableTitle());
		}
		if (output == 0) {
			return;
		}
		java.awt.image.BufferedImage image = chart.plot().makeHighResolution(chart.plot().getTitle(), 2f, true, false).getBufferedImage();
		ImagePlus preview;
		if (output == 1) {
			preview = GeoMapLayout.previewOf(imp);
			if (preview == null) {
				GeoAnalysis.info(shell, TITLE, "There is no map preview. Choose \"" + OUTPUTS[2] + "\" or create one with Map Layout (Preview in ImageJ).");
				return;
			}
		} else {
			ImagePlus map = GeoReference.of(imp) != null ? imp : null;
			if (map == null) {
				for (ImagePlus i : GeoPlot3D.images()) {
					if (GeoReference.of(i) != null) {
						map = i;
						break;
					}
				}
			}
			if (map == null) {
				GeoAnalysis.info(shell, TITLE, "A new map needs a georeferenced raster.");
				return;
			}
			preview = GeoMapLayout.newPreview(shell, map);
			if (preview == null) {
				return;
			}
		}
		GeoMapLayout.addToPreview(shell, preview, image, chart.plot().getTitle(), percent);
	}

	/* ----------------------------- Helpers ----------------------------- */

	/* The area of a pixel of a row (m² for longitude/latitude and metric maps, else map units² or pixels²) */
	static double pixelArea(ImagePlus imp, GeoReference g, int y) {
		if (g == null) {
			ij.measure.Calibration cal = imp.getCalibration();
			return cal.pixelWidth * cal.pixelHeight;
		}
		double[] gt = g.gt;
		if (g.geographic) {
			return Math.abs(gt[1] * 111320 * Math.cos(Math.toRadians(gt[3] + (y + 0.5) * gt[5])) * gt[5] * 110574);
		}
		return Math.abs(gt[1] * gt[5] - gt[2] * gt[4]);
	}

	/* The unit and the factor of areas (m², ha, km²) for the largest value; others: the unit of the map */
	static Object[] areaUnit(ImagePlus imp, GeoReference g, double largest) {
		String lu = g == null || g.unit == null ? "" : g.unit.toLowerCase(Locale.ROOT).trim();
		boolean metres = g != null && (g.geographic || lu.isEmpty() || lu.equals("m") || lu.startsWith("met"));
		if (!metres) {
			String u = g != null ? g.unit : imp.getCalibration().getUnit();
			return new Object[] { u + "\u00b2", 1.0 };
		}
		if (largest >= 1e7) {
			return new Object[] { "km\u00b2", 1e-6 };
		}
		if (largest >= 1e4) {
			return new Object[] { "ha", 1e-4 };
		}
		return new Object[] { "m\u00b2", 1.0 };
	}

	/* The name of a ROI: an attribute, its name or the number */
	static String name(Roi roi, String attribute, int index) {
		String n = attribute.isEmpty() ? roi.getName() : roi.getProperty(attribute);
		n = n == null || n.isBlank() ? "ROI " + (index + 1) : n.trim();
		/* No commas (the categories of an axis are separated by commas) */
		return n.replace(',', ';');
	}

	/* The values of a processor in a ROI (the pixels inside, along a line or at the points; no data left out) */
	static double[] values(ImageProcessor ip, Roi roi, double noData) {
		Point[] pts = roi.getContainedPoints();
		double[] v = new double[pts.length];
		int n = 0;
		int step = (int) Math.max(1, Math.ceil(pts.length / (double) MAX_VALUES));
		for (int k = 0; k < pts.length; k += step) {
			Point p = pts[k];
			if (p.x < 0 || p.y < 0 || p.x >= ip.getWidth() || p.y >= ip.getHeight()) {
				continue;
			}
			double val = ip.getPixelValue(p.x, p.y);
			if (Double.isNaN(val) || !Double.isNaN(noData) && val == noData) {
				continue;
			}
			v[n++] = val;
		}
		return Arrays.copyOf(v, n);
	}

	/* The region of the pixels (the selection or the image) and its mask (null: all) */
	private static Rectangle region(ImagePlus imp, Roi area) {
		Rectangle all = new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		return area != null ? area.getBounds().intersection(all) : all;
	}

	private static boolean inside(Roi area, int x, int y) {
		return area == null || area.contains(x, y);
	}

	/* The step of a regular sample of the pixels (at most MAX_VALUES) */
	private static int sampleStep(Rectangle r) {
		return (int) Math.max(1, Math.ceil(Math.sqrt((double) r.width * r.height / MAX_VALUES)));
	}

	static String format(double v) {
		if (!Double.isFinite(v)) {
			return "NaN";
		}
		double a = Math.abs(v);
		if (a != 0 && (a < 0.01 || a >= 1e6)) {
			return String.format(Locale.ROOT, "%.3g", v);
		}
		return String.format(Locale.ROOT, a >= 100 ? "%.1f" : "%.3f", v).replaceAll("\\.?0+$", "");
	}

	/* The quantile (0-1) of sorted values (linear) */
	static double quantile(double[] sorted, double q) {
		if (sorted.length == 0) {
			return Double.NaN;
		}
		double pos = q * (sorted.length - 1);
		int i = (int) Math.floor(pos);
		return i + 1 < sorted.length ? sorted[i] + (pos - i) * (sorted[i + 1] - sorted[i]) : sorted[i];
	}

	private static Color color(int index) {
		return new Color(Plot3D.CATEGORY_COLORS[index % Plot3D.CATEGORY_COLORS.length]);
	}

	/* ----------------------------- Histogram ----------------------------- */

	/* The histogram of a raster (the current band): the area of each bin */
	static Chart histogram(ImagePlus imp, Roi area, int bins) {
		ImageProcessor ip = imp.getProcessor();
		GeoReference g = GeoReference.of(imp);
		double nd = GeoPlot3D.noData(imp);
		Rectangle r = region(imp, area);
		double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
		for (int y = r.y; y < r.y + r.height; y++) {
			for (int x = r.x; x < r.x + r.width; x++) {
				if (!inside(area, x, y)) {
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
		if (min > max) {
			throw new IllegalStateException("The raster has no values here.");
		}
		if (max == min) {
			max = min + 1;
		}
		double[] a = new double[bins];
		double total = 0, sum = 0, sum2 = 0;
		long n = 0;
		for (int y = r.y; y < r.y + r.height; y++) {
			double pa = pixelArea(imp, g, y);
			for (int x = r.x; x < r.x + r.width; x++) {
				if (!inside(area, x, y)) {
					continue;
				}
				double v = ip.getPixelValue(x, y);
				if (Double.isNaN(v) || !Double.isNaN(nd) && v == nd) {
					continue;
				}
				int b = Math.min(bins - 1, (int) ((v - min) / (max - min) * bins));
				a[b] += pa;
				total += pa;
				sum += v * pa;
				sum2 += v * v * pa;
				n++;
			}
		}
		double mean = sum / total, sd = Math.sqrt(Math.max(0, sum2 / total - mean * mean));
		double largest = Arrays.stream(a).max().orElse(0);
		Object[] au = areaUnit(imp, g, total);
		double f = (Double) au[1];
		double[] centers = new double[bins], areas = new double[bins];
		ResultsTable rt = new ResultsTable();
		for (int b = 0; b < bins; b++) {
			centers[b] = min + (max - min) * (b + 0.5) / bins;
			areas[b] = a[b] * f;
			rt.incrementCounter();
			rt.addValue("From", min + (max - min) * b / bins);
			rt.addValue("To", min + (max - min) * (b + 1) / bins);
			rt.addValue("Area [" + au[0] + "]", areas[b]);
			rt.addValue("Percent", total > 0 ? a[b] / total * 100 : 0);
		}
		String unit = GeoPlot3D.valueUnit(imp, "Value");
		Plot plot = new Plot("Histogram of " + imp.getTitle(), unit.equals("Value") ? "Value" : "Value [" + unit + "]", "Area [" + au[0] + "]");
		plot.setColor(color(0), color(0));
		plot.addPoints(centers, areas, Plot.BAR);
		plot.setLimits(min, max, 0, largest * f * 1.08);
		plot.setColor(Color.DARK_GRAY);
		plot.addLabel(0.02, 0.06, "Mean " + format(mean) + ", SD " + format(sd) + ", " + n + " pixels, area " + format(total * f) + " " + au[0]);
		return new Chart(plot, rt, "Histogram of " + imp.getTitle());
	}

	/* ----------------------------- Scatter plot ----------------------------- */

	/* The pixel of the second raster at a pixel of the first (the same grid or over the map coordinates) */
	private static double[] pixelOf(GeoReference gx, GeoReference gy, boolean sameGrid, double x, double y) {
		if (sameGrid || gx == null || gy == null) {
			return new double[] { x, y };
		}
		double[] m = gx.map(x, y);
		if (gx.wkt != null && gy.wkt != null && !gx.wkt.equals(gy.wkt) && gx.hasLonLat() && gy.hasLonLat()) {
			double[] ll = gx.lonLat(m[0], m[1]);
			m = ll == null ? null : gy.fromLonLat(ll[0], ll[1]);
			if (m == null) {
				return null;
			}
		}
		return gy.pixel(m[0], m[1]);
	}

	/* A scatter plot of two rasters: the correlation and the regression line (least squares) */
	static Chart scatter(ImagePlus ix, ImagePlus iy, Roi area) {
		ImageProcessor px = ix.getProcessor(), py = iy.getProcessor();
		GeoReference gx = GeoReference.of(ix), gy = GeoReference.of(iy);
		boolean sameGrid = gx == null || gy == null ? true
				: Arrays.equals(gx.gt, gy.gt) && ix.getWidth() == iy.getWidth() && ix.getHeight() == iy.getHeight() && java.util.Objects.equals(gx.wkt, gy.wkt);
		if ((gx == null || gy == null) && (ix.getWidth() != iy.getWidth() || ix.getHeight() != iy.getHeight())) {
			throw new IllegalStateException("The rasters need the same size (or georeferences).");
		}
		double ndx = GeoPlot3D.noData(ix), ndy = GeoPlot3D.noData(iy);
		Rectangle r = region(ix, area);
		int step = sampleStep(r);
		double sx = 0, sy = 0, sxx = 0, syy = 0, sxy = 0;
		long n = 0;
		List<double[]> pts = new ArrayList<>();
		for (int y = r.y; y < r.y + r.height; y += step) {
			for (int x = r.x; x < r.x + r.width; x += step) {
				if (!inside(area, x, y)) {
					continue;
				}
				double vx = px.getPixelValue(x, y);
				if (Double.isNaN(vx) || !Double.isNaN(ndx) && vx == ndx) {
					continue;
				}
				double[] p = pixelOf(gx, gy, sameGrid, x + 0.5, y + 0.5);
				if (p == null || p[0] < 0 || p[1] < 0 || p[0] >= py.getWidth() || p[1] >= py.getHeight()) {
					continue;
				}
				double vy = py.getPixelValue((int) p[0], (int) p[1]);
				if (Double.isNaN(vy) || !Double.isNaN(ndy) && vy == ndy) {
					continue;
				}
				sx += vx;
				sy += vy;
				sxx += vx * vx;
				syy += vy * vy;
				sxy += vx * vy;
				n++;
				pts.add(new double[] { vx, vy });
			}
		}
		if (n < 3) {
			throw new IllegalStateException("The rasters have less than 3 common values (do they overlap?).");
		}
		double mx = sx / n, my = sy / n;
		double cov = sxy / n - mx * my, vx = sxx / n - mx * mx, vy = syy / n - my * my;
		double rr = vx > 0 && vy > 0 ? cov / Math.sqrt(vx * vy) : Double.NaN;
		double slope = vx > 0 ? cov / vx : Double.NaN, intercept = my - slope * mx;
		/* The drawn points: a regular sample */
		int keep = (int) Math.max(1, Math.ceil(pts.size() / (double) MAX_POINTS));
		int m = (pts.size() + keep - 1) / keep;
		double[] xs = new double[m], ys = new double[m];
		double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		for (int k = 0, q = 0; k < pts.size(); k += keep, q++) {
			xs[q] = pts.get(k)[0];
			ys[q] = pts.get(k)[1];
		}
		for (double[] p : pts) {
			minX = Math.min(minX, p[0]);
			maxX = Math.max(maxX, p[0]);
			minY = Math.min(minY, p[1]);
			maxY = Math.max(maxY, p[1]);
		}
		String ux = GeoPlot3D.valueUnit(ix, ""), uy = GeoPlot3D.valueUnit(iy, "");
		Plot plot = new Plot("Scatter plot " + ix.getTitle() + " / " + iy.getTitle(), ix.getTitle() + (ux.isEmpty() ? "" : " [" + ux + "]"),
				iy.getTitle() + (uy.isEmpty() ? "" : " [" + uy + "]"));
		plot.setColor(new Color(0x1F77B4));
		plot.addPoints(xs, ys, m > 3000 ? Plot.DOT : Plot.CIRCLE);
		double padX = (maxX - minX) * 0.03 + 1e-12, padY = (maxY - minY) * 0.03 + 1e-12;
		plot.setLimits(minX - padX, maxX + padX, minY - padY, maxY + padY);
		if (Double.isFinite(slope)) {
			plot.setColor(new Color(0xD62728));
			plot.setLineWidth(2);
			plot.drawLine(minX, intercept + slope * minX, maxX, intercept + slope * maxX);
			plot.setLineWidth(1);
		}
		plot.setColor(Color.DARK_GRAY);
		plot.addLabel(0.02, 0.06, "r = " + format(rr) + ", R\u00b2 = " + format(rr * rr) + ", y = " + format(intercept) + (slope < 0 ? " \u2212 " : " + ")
				+ format(Math.abs(slope)) + " x, n = " + n + (step > 1 ? " (every " + step + ". pixel)" : "") + (m < pts.size() ? ", " + m + " points drawn" : ""));
		return new Chart(plot, null, null);
	}

	/* ----------------------------- Signature and time series ----------------------------- */

	/* The planes of a stack: bands (channels, else slices, else frames) or times (frames, else slices, else channels) */
	static List<Integer> planeIndexes(ImagePlus imp, boolean times, List<String> labels) {
		int[] dim = imp.getDimensions();
		int kind;
		if (times) {
			kind = dim[4] > 1 ? 2 : dim[3] > 1 ? 1 : 0;
		} else {
			kind = dim[2] > 1 ? 0 : dim[3] > 1 ? 1 : 2;
		}
		int n = kind == 0 ? dim[2] : kind == 1 ? dim[3] : dim[4];
		ImageStack st = imp.getStack();
		List<Integer> l = new ArrayList<>();
		for (int k = 1; k <= n; k++) {
			int index = kind == 0 ? imp.getStackIndex(k, imp.getZ(), imp.getT()) : kind == 1 ? imp.getStackIndex(imp.getC(), k, imp.getT())
					: imp.getStackIndex(imp.getC(), imp.getZ(), k);
			l.add(index);
			String s = st.getShortSliceLabel(index);
			labels.add(s == null || s.isBlank() ? (times ? "" : "Band ") + k : s.replace(',', ';'));
		}
		return l;
	}

	/* The numbers of labels (e.g., wavelengths, years) if all have one and they increase, else null */
	static double[] numbers(List<String> labels) {
		double[] v = new double[labels.size()];
		java.util.regex.Pattern p = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?");
		for (int k = 0; k < v.length; k++) {
			java.util.regex.Matcher m = p.matcher(labels.get(k));
			List<String> found = new ArrayList<>();
			while (m.find()) {
				found.add(m.group());
			}
			if (found.isEmpty()) {
				return null;
			}
			/* A wavelength (e.g., "B2 (490 nm)"): the number before nm, else the last number */
			java.util.regex.Matcher nm = java.util.regex.Pattern.compile("(\\d+(\\.\\d+)?)\\s*nm").matcher(labels.get(k));
			v[k] = Double.parseDouble(nm.find() ? nm.group(1) : found.get(found.size() - 1));
			if (k > 0 && v[k] <= v[k - 1]) {
				return null;
			}
		}
		return v;
	}

	/* The title of an axis of numbered labels: the text around the number (e.g., "Depth 5 m" -> "Depth [m]") */
	static String axisTitle(String label, String def) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?").matcher(label);
		String before = label, after = "";
		int last = -1, end = -1;
		while (m.find()) {
			last = m.start();
			end = m.end();
		}
		if (last >= 0) {
			before = label.substring(0, last).trim();
			after = label.substring(end).trim();
		}
		if (before.isEmpty()) {
			return after.isEmpty() ? def : def + " [" + after + "]";
		}
		return after.isEmpty() ? before : before + " [" + after + "]";
	}

	/* The mean (and SD) of each ROI in each plane: the spectral signature (bands) or the time series (frames) */
	static Chart profiles(ImagePlus imp, List<Roi> rois, String attribute, boolean times) {
		List<String> labels = new ArrayList<>();
		List<Integer> planes = planeIndexes(imp, times, labels);
		int n = planes.size();
		double nd = GeoPlot3D.noData(imp);
		double[] nums = numbers(labels);
		boolean categories = nums == null && n <= 40;
		double[] x = new double[n];
		for (int k = 0; k < n; k++) {
			x[k] = nums != null ? nums[k] : categories ? k : k + 1;
		}
		int count = Math.min(rois.size(), 20);
		ResultsTable rt = new ResultsTable();
		for (int k = 0; k < n; k++) {
			rt.incrementCounter();
			rt.addValue(times ? "Time" : "Band", labels.get(k));
		}
		String unit = GeoPlot3D.valueUnit(imp, "Value");
		String xLabel = categories ? "{" + String.join(",", labels) + "}"
				: nums != null ? (labels.get(0).contains("nm") ? "Wavelength [nm]" : axisTitle(labels.get(0), times ? "Time" : "Band")) : (times ? "Frame" : "Band");
		Plot plot = new Plot((times ? "Time series of " : "Spectral signature of ") + imp.getTitle(), xLabel, unit.equals("Value") ? "Mean value" : "Mean [" + unit + "]");
		double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
		StringBuilder legend = new StringBuilder();
		for (int i = 0; i < count; i++) {
			Roi roi = rois.get(i);
			String name = name(roi, attribute, i);
			double[] mean = new double[n], sd = new double[n];
			for (int k = 0; k < n; k++) {
				double[] v = values(imp.getStack().getProcessor(planes.get(k)), roi, nd);
				double s = 0, s2 = 0;
				for (double d : v) {
					s += d;
					s2 += d * d;
				}
				mean[k] = v.length > 0 ? s / v.length : Double.NaN;
				sd[k] = v.length > 1 ? Math.sqrt(Math.max(0, (s2 - s * s / v.length) / (v.length - 1))) : 0;
				if (Double.isFinite(mean[k])) {
					lo = Math.min(lo, mean[k] - sd[k] * (times ? 1 : 0));
					hi = Math.max(hi, mean[k] + sd[k] * (times ? 1 : 0));
				}
				rt.setValue(name, k, mean[k]);
				if (roi.isArea()) {
					rt.setValue(name + " SD", k, sd[k]);
				}
			}
			plot.setColor(color(i), color(i));
			plot.setLineWidth(2);
			if (times && roi.isArea()) {
				plot.addPoints(x, mean, sd, Plot.CONNECTED_CIRCLES);
			} else {
				plot.addPoints(x, mean, Plot.CONNECTED_CIRCLES);
			}
			legend.append(i > 0 ? "\n" : "").append(name);
		}
		plot.setLineWidth(1);
		if (lo > hi) {
			throw new IllegalStateException("The ROIs have no values in " + imp.getTitle() + ".");
		}
		double pad = (hi - lo) * 0.06 + 1e-12;
		plot.setLimits(categories ? -0.5 : x[0] - (x[n - 1] - x[0]) * 0.03, categories ? n - 0.5 : x[n - 1] + (x[n - 1] - x[0]) * 0.03, lo - pad, hi + pad);
		plot.setColor(Color.BLACK);
		plot.addLegend(legend.toString());
		if (rois.size() > count) {
			plot.addLabel(0.02, 0.06, "The first " + count + " of " + rois.size() + " ROIs");
		}
		return new Chart(plot, rt, (times ? "Time series of " : "Spectral signature of ") + imp.getTitle());
	}

	/* ----------------------------- Values per zone ----------------------------- */

	/* The values of a raster per zone: the ROIs or the classes of a classified raster (the same grid or over the map coordinates) */
	static Chart zones(ImagePlus imp, ImagePlus classes, List<Roi> rois, String attribute, Roi area) {
		ImageProcessor ip = imp.getProcessor();
		double nd = GeoPlot3D.noData(imp);
		Map<String, double[]> groups = new LinkedHashMap<>();
		if (classes == null) {
			for (int i = 0; i < rois.size() && groups.size() < 60; i++) {
				double[] v = values(ip, rois.get(i), nd);
				String name = name(rois.get(i), attribute, i);
				double[] old = groups.get(name);
				groups.put(name, old == null ? v : concat(old, v));
			}
		} else {
			ImageProcessor cp = classes.getProcessor();
			GeoReference gv = GeoReference.of(imp), gc = GeoReference.of(classes);
			boolean sameGrid = gv == null || gc == null ? true
					: Arrays.equals(gv.gt, gc.gt) && imp.getWidth() == classes.getWidth() && java.util.Objects.equals(gv.wkt, gc.wkt);
			double ndc = GeoPlot3D.noData(classes);
			Rectangle r = region(imp, area);
			int step = sampleStep(r);
			TreeMap<Integer, DoubleList> byClass = new TreeMap<>();
			for (int y = r.y; y < r.y + r.height; y += step) {
				for (int x = r.x; x < r.x + r.width; x += step) {
					if (!inside(area, x, y)) {
						continue;
					}
					double v = ip.getPixelValue(x, y);
					if (Double.isNaN(v) || !Double.isNaN(nd) && v == nd) {
						continue;
					}
					double[] p = pixelOf(gv, gc, sameGrid, x + 0.5, y + 0.5);
					if (p == null || p[0] < 0 || p[1] < 0 || p[0] >= cp.getWidth() || p[1] >= cp.getHeight()) {
						continue;
					}
					double c = cp.getPixelValue((int) p[0], (int) p[1]);
					if (Double.isNaN(c) || !Double.isNaN(ndc) && c == ndc) {
						continue;
					}
					DoubleList l = byClass.computeIfAbsent((int) Math.round(c), q -> new DoubleList());
					if (byClass.size() > 100) {
						throw new IllegalStateException(classes.getTitle() + " has more than 100 classes (is it a classified raster?).");
					}
					l.add(v);
				}
			}
			for (Map.Entry<Integer, DoubleList> e : byClass.entrySet()) {
				groups.put("Class " + e.getKey(), e.getValue().toArray());
			}
		}
		groups.values().removeIf(v -> v.length == 0);
		if (groups.isEmpty()) {
			throw new IllegalStateException("The zones have no values in " + imp.getTitle() + ".");
		}
		List<String> names = new ArrayList<>(groups.keySet());
		int n = names.size();
		ArrayList<float[]> boxes = new ArrayList<>();
		double[] xs = new double[n], means = new double[n];
		double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
		ResultsTable rt = new ResultsTable();
		for (int k = 0; k < n; k++) {
			double[] v = groups.get(names.get(k)).clone();
			Arrays.sort(v);
			double q1 = quantile(v, 0.25), med = quantile(v, 0.5), q3 = quantile(v, 0.75), iqr = q3 - q1;
			/* The whiskers: the most extreme values within 1.5 IQR (Tukey) */
			double wLo = v[0], wHi = v[v.length - 1];
			for (double d : v) {
				if (d >= q1 - 1.5 * iqr) {
					wLo = d;
					break;
				}
			}
			for (int i = v.length - 1; i >= 0; i--) {
				if (v[i] <= q3 + 1.5 * iqr) {
					wHi = v[i];
					break;
				}
			}
			double s = 0, s2 = 0;
			for (double d : v) {
				s += d;
				s2 += d * d;
			}
			double mean = s / v.length, sd = v.length > 1 ? Math.sqrt(Math.max(0, (s2 - s * s / v.length) / (v.length - 1))) : 0;
			boxes.add(new float[] { k, (float) wLo, (float) q1, (float) med, (float) q3, (float) wHi });
			xs[k] = k;
			means[k] = mean;
			lo = Math.min(lo, wLo);
			hi = Math.max(hi, wHi);
			rt.incrementCounter();
			rt.addValue("Zone", names.get(k));
			rt.addValue("n", v.length);
			rt.addValue("Mean", mean);
			rt.addValue("SD", sd);
			rt.addValue("Min", v[0]);
			rt.addValue("Q1", q1);
			rt.addValue("Median", med);
			rt.addValue("Q3", q3);
			rt.addValue("Max", v[v.length - 1]);
		}
		String unit = GeoPlot3D.valueUnit(imp, "Value");
		Plot plot = new Plot("Values of " + imp.getTitle() + " per zone", "{" + String.join(",", names) + "}", unit.equals("Value") ? imp.getTitle() : imp.getTitle() + " [" + unit + "]");
		double pad = (hi - lo) * 0.06 + 1e-12;
		plot.setLimits(-0.5, n - 0.5, lo - pad, hi + pad);
		plot.setColor(new Color(0x1F77B4), new Color(0xAEC7E8));
		plot.drawShapes("boxes width=" + Math.max(8, Math.min(40, 360 / n)), boxes);
		plot.setColor(new Color(0xD62728));
		plot.addPoints(xs, means, Plot.CROSS);
		plot.setColor(Color.DARK_GRAY);
		plot.addLabel(0.02, 0.06, "Boxes: quartiles and median, whiskers: 1.5 IQR, +: mean");
		return new Chart(plot, rt, "Values of " + imp.getTitle() + " per zone");
	}

	private static double[] concat(double[] a, double[] b) {
		double[] c = Arrays.copyOf(a, a.length + b.length);
		System.arraycopy(b, 0, c, a.length, b.length);
		return c;
	}

	/* A growing list of values */
	static final class DoubleList {
		private double[] data = new double[256];
		private int size;

		void add(double v) {
			if (size == data.length) {
				data = Arrays.copyOf(data, size * 2);
			}
			data[size++] = v;
		}

		double[] toArray() {
			return Arrays.copyOf(data, size);
		}
	}

	/* ----------------------------- Class areas ----------------------------- */

	/* The areas of the classes of a classified raster (the colors of its lookup table) or of the ROIs by an attribute */
	static Chart classAreas(ImagePlus imp, List<Roi> rois, String attribute, Roi area) {
		GeoReference g = GeoReference.of(imp);
		Map<String, Double> areas = new LinkedHashMap<>();
		Map<String, Integer> colors = new LinkedHashMap<>();
		String title;
		if (rois != null) {
			if (rois.isEmpty()) {
				throw new IllegalStateException("There are no ROIs.");
			}
			for (int i = 0; i < rois.size(); i++) {
				Roi roi = rois.get(i);
				if (!roi.isArea()) {
					continue;
				}
				double a;
				if (g != null) {
					GeoMeasure.Result res = GeoMeasure.measure(roi, g);
					a = res.area();
				} else {
					ij.measure.Calibration cal = imp.getCalibration();
					a = roi.getStatistics().pixelCount * cal.pixelWidth * cal.pixelHeight;
				}
				if (!Double.isFinite(a)) {
					continue;
				}
				String name = attribute.isEmpty() ? name(roi, "", i) : name(roi, attribute, i);
				areas.merge(name, a, Double::sum);
				if (areas.size() > 100) {
					throw new IllegalStateException("More than 100 classes (choose an attribute with categories).");
				}
			}
			title = "Areas of the ROIs" + (attribute.isEmpty() ? "" : " by " + attribute);
		} else {
			ImageProcessor ip = imp.getProcessor();
			double nd = GeoPlot3D.noData(imp);
			Rectangle r = region(imp, area);
			TreeMap<Integer, double[]> byClass = new TreeMap<>();
			for (int y = r.y; y < r.y + r.height; y++) {
				double pa = pixelArea(imp, g, y);
				for (int x = r.x; x < r.x + r.width; x++) {
					if (!inside(area, x, y)) {
						continue;
					}
					double v = ip.getPixelValue(x, y);
					if (Double.isNaN(v) || !Double.isNaN(nd) && v == nd) {
						continue;
					}
					int c = (int) Math.round(v);
					double[] e = byClass.get(c);
					if (e == null) {
						if (byClass.size() >= 100) {
							throw new IllegalStateException(imp.getTitle() + " has more than 100 classes (is it a classified raster?).");
						}
						e = new double[] { 0, x, y };
						byClass.put(c, e);
					}
					e[0] += pa;
				}
			}
			/*
			 * The colors of the lookup table if it has colors (e.g., a land cover palette)
			 * and they are different for the classes and not nearly black, else the
			 * colors of categories
			 */
			List<Integer> lut = new ArrayList<>();
			for (double[] e : byClass.values()) {
				lut.add(GeoPlot3D.displayed(ip, (int) e[1], (int) e[2], nd));
			}
			boolean palette = ip.isColorLut() && !(ip instanceof ij.process.ColorProcessor) && new java.util.HashSet<>(lut).size() == lut.size()
					&& lut.stream().allMatch(c -> c >= 0 && ((c >> 16) & 0xff) + ((c >> 8) & 0xff) + (c & 0xff) > 90);
			int k = 0;
			for (Map.Entry<Integer, double[]> e : byClass.entrySet()) {
				String name = "Class " + e.getKey();
				areas.put(name, e.getValue()[0]);
				colors.put(name, palette ? lut.get(k) : Plot3D.CATEGORY_COLORS[k % Plot3D.CATEGORY_COLORS.length]);
				k++;
			}
			title = "Class areas of " + imp.getTitle();
		}
		if (areas.isEmpty()) {
			throw new IllegalStateException("There are no areas.");
		}
		double total = areas.values().stream().mapToDouble(Double::doubleValue).sum();
		double largest = areas.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
		Object[] au = areaUnit(imp, g, total);
		double f = (Double) au[1];
		List<String> names = new ArrayList<>(areas.keySet());
		Plot plot = new Plot(title, "{" + String.join(",", names) + "}", "Area [" + au[0] + "]");
		plot.setLimits(-0.5, names.size() - 0.5, 0, largest * f * 1.1);
		ResultsTable rt = new ResultsTable();
		for (int k = 0; k < names.size(); k++) {
			String name = names.get(k);
			Integer rgb = colors.get(name);
			/* Light colors of a lookup table get a dark outline */
			Color fill = rgb != null && rgb >= 0 ? new Color(rgb) : color(0);
			double h = areas.get(name) * f;
			double[] bx = { k - 0.35, k - 0.35, k + 0.35, k + 0.35 }, by = { 0, h, h, 0 };
			plot.setColor(fill, fill);
			plot.addPoints(bx, by, Plot.FILLED);
			/* Light colors get a gray outline */
			plot.setColor(fill.getRed() + fill.getGreen() + fill.getBlue() > 600 ? Color.GRAY : fill.darker());
			plot.addPoints(bx, by, Plot.LINE);
			rt.incrementCounter();
			rt.addValue("Class", name);
			rt.addValue("Area [" + au[0] + "]", areas.get(name) * f);
			rt.addValue("Percent", areas.get(name) / total * 100);
		}
		plot.setColor(Color.DARK_GRAY);
		plot.addLabel(0.02, 0.06, "Total " + format(total * f) + " " + au[0]);
		return new Chart(plot, rt, title);
	}
}
