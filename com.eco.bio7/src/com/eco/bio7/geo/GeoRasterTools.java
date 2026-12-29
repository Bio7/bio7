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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.measure.ResultsTable;
import ij.process.ByteProcessor;
import ij.process.FloatPolygon;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;

/**
 * Raster tools of the geodata on the ImageJ canvas: the distance to features
 * (gdal_proximity), removing small areas of a classified raster (gdal_sieve),
 * filling gaps (gdal_fillnodata), the interpolation of points (gdal_grid) and
 * the values of rasters at points (a table).
 */
final class GeoRasterTools {

	private GeoRasterTools() {
	}

	/* ---------------------------------------------------------------- distance */

	private static final String[] TARGETS = { "ROIs (ROI Manager or selection)", "Pixels not 0 (a mask)", "Thresholded pixels (Image > Adjust > Threshold)",
			"Pixels with the values" };

	/** The distance of each pixel to the nearest feature (ROIs, a mask, thresholded pixels or values) in map units. */
	static void distance(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Distance");
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoReference g = GeoReference.of(imp);
		ImageProcessor ip = imp.getProcessor();
		boolean thresholded = ip.getMinThreshold() != ImageProcessor.NO_THRESHOLD;
		List<Roi> rois = GeoAnalysis.rois(imp);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Distance",
				"The distance of each pixel of " + imp.getTitle() + " to the nearest feature, in "
						+ (g.geographic ? "degrees (longitude/latitude: reproject for meters with Clip and Reproject)" : "map units" + unit(g)) + ".",
				"Compute");
		int target = d.choice("Features:", TARGETS, rois.isEmpty() ? 1 : 0, null);
		int values = d.text("Values:", "1", "The values of the features, separated by commas (e.g., the classes of water: 1,5)");
		int max = d.text("Maximum distance:", "0", "Pixels farther away get no value (0: no limit)");
		d.onChange(x -> {
			int t = indexOf(TARGETS, x.live(target));
			x.enable(values, t == 3);
			x.setStatus(t == 0 && rois.isEmpty() ? "No ROIs." : t == 2 && !thresholded ? "The image is not thresholded." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		int t = d.index(target);
		ByteProcessor mask = new ByteProcessor(ip.getWidth(), ip.getHeight());
		try {
			switch (t) {
			case 0 -> {
				if (rois.isEmpty()) {
					throw new IllegalArgumentException("Please add ROIs to the ROI Manager or draw a selection.");
				}
				burn(mask, rois);
			}
			case 1 -> select(ip, mask, v -> v != 0 && !Float.isNaN(v));
			case 2 -> {
				if (!thresholded) {
					throw new IllegalArgumentException("Please threshold the image (Image > Adjust > Threshold).");
				}
				double lo = ip.getMinThreshold(), hi = ip.getMaxThreshold();
				select(ip, mask, v -> v >= lo && v <= hi);
			}
			default -> {
				double[] list = numbers(d.get(values));
				select(ip, mask, v -> {
					for (double x : list) {
						if (v == x) {
							return true;
						}
					}
					return false;
				});
			}
			}
		} catch (IllegalArgumentException e) {
			GeoAnalysis.info(shell, "Distance", e.getMessage());
			return;
		}
		if (mask.getStatistics().max == 0) {
			GeoAnalysis.info(shell, "Distance", "No feature pixels: please check the features.");
			return;
		}
		double maxDistance = d.number(max, 0);
		ImagePlus src = GeoAnalysis.single(imp, mask);
		String name = GeoAnalysis.base(imp) + "_distance";
		GdalHandler.run("Distance on " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geodistance");
			try {
				Path in = dir.resolve("features.tif"), out = dir.resolve(name + ".tif");
				GdalImageJ.exportGeoTiff(src, in);
				try (GdalDataset s = Gdal.open(in.toString());
						GdalDataset o = Gdal.create(out.toString(), "GTiff", s.width(), s.height(), 1, GdalDataType.FLOAT32, "COMPRESS=DEFLATE")) {
					copyGeo(s, o);
					o.band(1).setNoData(Double.NaN);
					List<String> opts = new ArrayList<>(List.of("VALUES=1", "DISTUNITS=GEO"));
					if (maxDistance > 0) {
						opts.add("MAXDIST=" + maxDistance);
					}
					s.band(1).proximity(o.band(1), opts.toArray(String[]::new));
				}
				GeoAnalysis.show(GdalImageJ.open(out));
			} finally {
				GeoAnalysis.delete(dir);
			}
		});
	}

	/* ---------------------------------------------------------------- sieve */

	private static final String[] SIZE_UNITS = { "Pixels", "Hectares", "Square map units" };

	/** Removes the areas of a classified raster smaller than a size: they get the class of their largest neighbour. */
	static void sieve(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Remove Small Areas");
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, "Remove Small Areas", "Please use a classified raster (a single band with classes), not an RGB image.");
			return;
		}
		GeoReference g = GeoReference.of(imp);
		ImageProcessor ip = imp.getProcessor();
		double cellArea = Math.abs(g.gt[1] * g.gt[5]);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Remove Small Areas",
				"Areas of " + imp.getTitle() + " smaller than the size get the class of their largest neighbour (gdal_sieve, the current channel).", "Remove");
		int size = d.text("Minimum size:", "10", "Areas with fewer pixels (or a smaller area) are removed");
		int unit = d.choice("Unit of the size:", SIZE_UNITS, 0, null);
		int eight = d.choice("Neighbours:", new String[] { "8 (diagonal pixels connect)", "4 (only the sides)" }, 0, null);
		int keep = d.check("Keep 0 (background or no data)", true, "The pixels with 0 are not changed and don't grow into the areas");
		d.onChange(x -> {
			boolean ha = SIZE_UNITS[1].equals(x.live(unit));
			x.setStatus(ha && g.geographic ? "Longitude/latitude: please use pixels." : ha && !metric(g) ? "Hectares need a raster in meters." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		double s = d.number(size, 10);
		int u = d.index(unit);
		if (u == 1 && (g.geographic || !metric(g))) {
			GeoAnalysis.info(shell, "Remove Small Areas", "Hectares need a raster in meters: please use pixels.");
			return;
		}
		int threshold = (int) Math.ceil(u == 0 ? s : u == 1 ? s * 10000 / cellArea : s / cellArea);
		if (threshold < 2) {
			GeoAnalysis.info(shell, "Remove Small Areas", "The size is less than 2 pixels: nothing to remove.");
			return;
		}
		float[] px = (float[]) ip.convertToFloat().getPixels();
		for (float v : px) {
			if (!Float.isNaN(v) && v != Math.rint(v)) {
				GeoAnalysis.info(shell, "Remove Small Areas", "The image has values which are no classes (" + v + "): please use a classified raster.");
				return;
			}
		}
		boolean keepZero = d.bool(keep), connect8 = d.index(eight) == 0;
		ImagePlus src = GeoAnalysis.single(imp, ip);
		ImagePlus maskImp = keepZero ? GeoAnalysis.single(imp, notZero(ip)) : null;
		String name = GeoAnalysis.base(imp) + "_sieve" + threshold;
		GdalHandler.run("Remove small areas of " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geosieve");
			try {
				Path in = dir.resolve(name + ".tif"), m = dir.resolve("mask.tif");
				GdalImageJ.exportGeoTiff(src, in);
				if (maskImp != null) {
					GdalImageJ.exportGeoTiff(maskImp, m);
				}
				try (GdalDataset ds = Gdal.openForUpdate(in.toString()); GdalDataset mk = maskImp != null ? Gdal.open(m.toString()) : null) {
					ds.band(1).sieve(mk != null ? mk.band(1) : null, ds.band(1), threshold, connect8);
				}
				ImagePlus res = GdalImageJ.open(in);
				if (res.getBitDepth() == ip.getBitDepth() && res.getBitDepth() < 32) {
					res.getProcessor().setColorModel(ip.getColorModel());
				}
				res.getProcessor().setMinAndMax(ip.getMin(), ip.getMax());
				GeoAnalysis.show(res);
				System.out.println("Remove small areas of " + imp.getTitle() + ": areas of less than " + threshold + " pixels"
						+ (u > 0 ? " (" + GeoAnalysis.number(s) + " " + (u == 1 ? "ha" : unit(g).trim() + "²") + ")" : "") + " removed, "
						+ (connect8 ? 8 : 4) + " neighbours");
			} finally {
				GeoAnalysis.delete(dir);
			}
		});
	}

	/* ---------------------------------------------------------------- fill gaps */

	private static final String[] GAPS = { "NaN (no data)", "Pixels with the value", "Inside the ROIs (ROI Manager or selection)" };

	/** Fills the gaps of a raster (no data, a value, or the ROIs) by interpolation from the edges (gdal_fillnodata). */
	static void fillGaps(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Fill Gaps");
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, "Fill Gaps", "Please use a single band raster (e.g., an elevation model), not an RGB image.");
			return;
		}
		ImageProcessor ip = imp.getProcessor();
		List<Roi> rois = GeoAnalysis.rois(imp);
		Object nd = imp.getProperty(GdalImageJ.NODATA);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Fill Gaps", "Fills the gaps of " + imp.getTitle()
				+ " (the current channel) by interpolation from the pixels around them (gdal_fillnodata). The result is a "
				+ (ip instanceof ij.process.DoubleProcessor ? "64" : "32") + " bit image.", "Fill");
		int gaps = d.choice("Gaps:", GAPS, ip.getBitDepth() >= 32 ? 0 : 1, null);
		int value = d.text("Value of the gaps:", nd != null && !"nan".equalsIgnoreCase(String.valueOf(nd)) ? String.valueOf(nd) : "0", null);
		int dist = d.text("Search distance (pixels):", "100", "Gaps farther from data are not filled");
		int smooth = d.text("Smoothing passes:", "0", "3 x 3 smoothing of the filled pixels (0: none)");
		int method = d.choice("Interpolation:", new String[] { "Inverse distance", "Nearest pixel (GDAL 3.9+)" }, 0, null);
		d.onChange(x -> {
			int k = indexOf(GAPS, x.live(gaps));
			x.enable(value, k == 1);
			x.setStatus(k == 2 && rois.isEmpty() ? "No ROIs." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		int k = d.index(gaps);
		/* 64 bit: the values as doubles (else floats) */
		boolean wide = ip instanceof ij.process.DoubleProcessor;
		double[] px = new double[ip.getPixelCount()];
		for (int i = 0; i < px.length; i++) {
			px[i] = wide ? ((double[]) ip.getPixels())[i] : ip.getf(i);
		}
		if (k == 1) {
			double v = wide ? d.number(value, 0) : (float) d.number(value, 0);
			for (int i = 0; i < px.length; i++) {
				if (px[i] == v) {
					px[i] = Double.NaN;
				}
			}
		} else if (k == 2) {
			if (rois.isEmpty()) {
				GeoAnalysis.info(shell, "Fill Gaps", "Please add ROIs of the gaps to the ROI Manager or draw a selection.");
				return;
			}
			ByteProcessor m = new ByteProcessor(ip.getWidth(), ip.getHeight());
			burn(m, rois);
			byte[] mb = (byte[]) m.getPixels();
			for (int i = 0; i < px.length; i++) {
				if (mb[i] != 0) {
					px[i] = Double.NaN;
				}
			}
		}
		long n = 0, valid = 0;
		double mean = 0;
		for (double v : px) {
			if (Double.isNaN(v)) {
				n++;
			} else {
				mean += (v - mean) / ++valid;
			}
		}
		if (n == 0) {
			GeoAnalysis.info(shell, "Fill Gaps", "No gaps found.");
			return;
		}
		long gapPixels = n;
		double maxDistance = Math.max(1, d.number(dist, 100));
		int passes = (int) Math.max(0, d.number(smooth, 0));
		String[] opts = d.index(method) == 1 ? new String[] { "INTERPOLATION=NEAREST" } : new String[0];
		/*
		 * gdal_fillnodata interpolates in 32 bit: 64-bit values are filled as their
		 * differences to the mean (7 digits of the range instead of the values) and
		 * the mean is added again in 64 bit
		 */
		double shift = wide && valid > 0 ? mean : 0;
		float[] fpx = new float[px.length];
		for (int i = 0; i < px.length; i++) {
			fpx[i] = (float) (px[i] - shift);
		}
		ImagePlus src = GeoAnalysis.single(imp, new FloatProcessor(ip.getWidth(), ip.getHeight(), fpx));
		String name = GeoAnalysis.base(imp) + "_filled";
		GdalHandler.run("Fill gaps of " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geofill");
			try {
				Path in = dir.resolve(name + ".tif");
				GdalImageJ.exportGeoTiff(src, in);
				try (GdalDataset ds = Gdal.openForUpdate(in.toString())) {
					ds.band(1).fillNoData(null, maxDistance, passes, opts);
				}
				ImagePlus res = GdalImageJ.open(in);
				ImageProcessor rp = res.getProcessor();
				long left = 0;
				double[] out = new double[rp.getPixelCount()];
				for (int i = 0; i < out.length; i++) {
					/* The known values exactly as before, the filled ones with the mean added */
					out[i] = Double.isNaN(px[i]) ? rp.getf(i) + shift : px[i];
					if (Double.isNaN(out[i])) {
						left++;
					}
				}
				if (wide) {
					ImageProcessor dp = new ij.process.DoubleProcessor(rp.getWidth(), rp.getHeight(), out);
					dp.resetMinAndMax();
					res.setProcessor(dp);
				}
				GeoAnalysis.show(res);
				System.out.println("Fill gaps of " + imp.getTitle() + ": " + (gapPixels - left) + " of " + gapPixels + " pixels filled"
						+ (left > 0 ? " (" + left + " farther than " + GeoAnalysis.number(maxDistance) + " pixels from data)" : ""));
			} finally {
				GeoAnalysis.delete(dir);
			}
		});
	}

	/* ---------------------------------------------------------------- interpolation */

	private static final String[] ALGORITHMS = { "Inverse distance", "Inverse distance (nearest points in the radius)", "Nearest point",
			"Moving average", "Linear (triangulation)", "Kriging (R: gstat)" };
	/* The index of kriging in ALGORITHMS */
	private static final int KRIGING = 5;
	/* The variogram models of kriging (gstat: the first fits the best of the others) */
	/* The trend of kriging: none (ordinary kriging) or a polynomial of the coordinates (universal kriging) */
	private static final String[] TRENDS = { "None (ordinary kriging)", "Linear: x + y (universal kriging)", "Quadratic: x, y, x², y², xy (universal kriging)" };
	private static final String[] TREND_NAMES = { "", "linear", "quadratic" };
	private static final String[] VARIOGRAMS = { "Automatic (the best fit)", "Exponential", "Spherical", "Gaussian", "Matern" };
	private static final String[] VGM = { "c(\"Exp\", \"Sph\", \"Gau\", \"Mat\")", "\"Exp\"", "\"Sph\"", "\"Gau\"", "\"Mat\"" };

	/**
	 * A raster on the grid of the image interpolated from points (point ROIs or a
	 * vector file) with gdal_grid: inverse distance, nearest point, moving average
	 * or linear.
	 */
	static void interpolate(Shell shell) {
		interpolate(shell, false);
	}

	/**
	 * A raster on the grid of the image by kriging in R (gstat: the variogram
	 * fitted to the points, optionally with a trend; the prediction and the
	 * kriging variance).
	 */
	static void kriging(Shell shell) {
		interpolate(shell, true);
	}

	/* The interpolation of points with gdal_grid or (kriging) in R; each with its own dialog and remembered options */
	private static void interpolate(Shell shell, boolean kriging) {
		final String T = kriging ? "Kriging" : "Interpolate Points";
		ImagePlus imp = GeoAnalysis.image(shell, T);
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoReference g = GeoReference.of(imp);
		if (g.gt[2] != 0 || g.gt[4] != 0) {
			GeoAnalysis.info(shell, T, "The image is rotated: please use a north-up raster as grid.");
			return;
		}
		List<Roi> rois = GeoAnalysis.rois(imp);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, T, "A raster with the grid of " + imp.getTitle() + " (extent, pixel size, coordinate system) "
				+ (kriging ? "by kriging of points in R (packages terra and gstat): the variogram fitted to the points." : "interpolated from points (gdal_grid)."), kriging ? "Krige" : "Interpolate");
		/* Point ROIs on the image: they are used (else the vector file) */
		boolean pointRois = rois.stream().anyMatch(r -> r.getType() == Roi.POINT);
		int source = d.choice("Points:", new String[] { "Point ROIs (ROI Manager or selection)", "Vector file" }, pointRois ? 0 : 1, null);
		d.fix(source);
		int file = d.file("Vector file:", "Points of a vector file of GDAL (reprojected to the image)");
		int field = d.text("Value:", "value", "The attribute with the values (ROIs: an attribute of \"Vector as ROIs\", or \"name\" for the names of the ROIs)");
		int algorithm = kriging ? -1 : d.choice("Method:", java.util.Arrays.copyOf(ALGORITHMS, KRIGING), 0, null);
		int power = kriging ? -1 : d.text("Power:", "2", "The weight of the distance (inverse distance)");
		int radius = d.text("Search radius:", "0", "In map units" + unit(g) + (kriging ? " (0: all points)" : " (0: all points; linear: the nearest point within it outside the triangulation, 0: no value there)"));
		int maxPoints = d.text("Maximum points:", kriging ? "0" : "12", kriging ? "The nearest points used (0: all points)" : "The nearest points used (inverse distance with radius)");
		int minPoints = kriging ? -1 : d.text("Minimum points:", "1", "Fewer points in the radius: no value");
		int trend = !kriging ? -1 : d.choice("Trend:", TRENDS, 0, "Kriging: a trend of the coordinates fitted with the variogram of the residuals (universal kriging; with a search radius or maximum points: the trend of all points and the residuals kriged locally, regression kriging)");
		int variogram = !kriging ? -1 : d.choice("Variogram model:", VARIOGRAMS, 0, "Kriging: fitted to the sample variogram of the points (with a nugget; with a trend: of the residuals)");
		int variance = !kriging ? -1 : d.check("Kriging variance as second raster", true, "The uncertainty of the prediction (low near the points)");
		d.onChange(x -> {
			boolean f = x.live(source).startsWith("Vector file");
			x.enable(file, f);
			if (!kriging) {
				int a = indexOf(ALGORITHMS, x.live(algorithm));
				x.enable(power, a <= 1);
				x.enable(maxPoints, a == 1);
				x.enable(minPoints, a == 1 || a == 3);
			}
			x.setStatus(!f && rois.isEmpty() ? "No ROIs." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		boolean fromFile = d.index(source) == 1;
		String attr = d.get(field);
		int a = kriging ? KRIGING : d.index(algorithm);
		int w = imp.getWidth(), h = imp.getHeight();
		double[] gt = g.gt;
		double x0 = gt[0], x1 = gt[0] + w * gt[1], y0 = gt[3], y1 = gt[3] + h * gt[5];
		double r = d.number(radius, 0);
		if (a == KRIGING && !com.eco.bio7.rbridge.RUtil.isAlive()) {
			GeoAnalysis.info(shell, T, "Kriging is computed in R: please start R first (with the packages terra and gstat).");
			return;
		}
		if (r <= 0 && (a == 1 || a == 2 || a == 3)) {
			/* All points: the diagonal of the grid */
			r = Math.hypot(x1 - x0, y1 - y0);
		}
		double p = kriging ? 2 : d.number(power, 2);
		int maxN = (int) d.number(maxPoints, kriging ? 0 : 12), minN = kriging ? 1 : (int) Math.max(0, d.number(minPoints, 1));
		String alg = switch (a) {
		case 0 -> "invdist:power=" + p + (r > 0 ? ":radius1=" + r + ":radius2=" + r : "") + ":nodata=-3.4e38";
		case 1 -> "invdistnn:power=" + p + ":radius=" + r + ":max_points=" + maxN + ":min_points=" + minN + ":nodata=-3.4e38";
		case 2 -> "nearest:radius1=" + r + ":radius2=" + r + ":nodata=-3.4e38";
		case 3 -> "average:radius1=" + r + ":radius2=" + r + ":min_points=" + minN + ":nodata=-3.4e38";
		/* Outside the triangulation: the nearest point within the radius (0: no value, GDAL's default -1 extrapolates without limit) */
		default -> "linear:radius=" + (r > 0 ? r : 0) + ":nodata=-3.4e38";
		};
		/* The points of the ROIs in map coordinates with their value */
		List<String> geoms = new ArrayList<>();
		List<Double> vals = new ArrayList<>();
		Path vectorFile = null;
		if (fromFile) {
			vectorFile = Path.of(d.get(file));
			if (!Files.isRegularFile(vectorFile)) {
				GeoAnalysis.info(shell, T, "Please choose a vector file with points.");
				return;
			}
		} else {
			int skipped = 0;
			for (Roi roi : rois) {
				Double v = roiValue(roi, attr);
				if (v == null || roi.getType() != Roi.POINT) {
					skipped++;
					continue;
				}
				FloatPolygon fp = roi.getFloatPolygon();
				for (int i = 0; i < fp.npoints; i++) {
					double[] m = g.map(fp.xpoints[i], fp.ypoints[i]);
					geoms.add(String.format(Locale.ROOT, "POINT (%.10g %.10g)", m[0], m[1]));
					vals.add(v);
				}
			}
			if (geoms.size() < (a == 4 || a == KRIGING ? 3 : 1)) {
				GeoAnalysis.info(shell, T, geoms.size() + " points with a value (" + skipped + " ROIs without the value \"" + attr
						+ "\" or no points). Please use point ROIs with the attribute (e.g., of \"Vector as ROIs of the Image\") or numbers as names (Value: name).");
				return;
			}
		}
		Path vf = vectorFile;
		String zfield = fromFile ? attr : "value";
		String wkt = g.wkt;
		String name = GeoAnalysis.base(imp) + "_" + (fromFile ? attr.replaceAll("[^A-Za-z0-9_-]+", "_") : "interpolated");
		int points = geoms.size();
		if (a == KRIGING) {
			int nmax = maxN, model = d.index(variogram), tr = d.index(trend);
			boolean withVariance = d.bool(variance);
			double maxdist = r;
			String mapUnit = g.unit;
			GdalHandler.run("Kriging on " + imp.getTitle(), shell, () -> {
				Path dir = Files.createTempDirectory("geokrige");
				try {
					Path pts = dir.resolve(fromFile ? "points.gpkg" : "points.geojson"), pred = dir.resolve("prediction.tif"), var = dir.resolve("variance.tif"), info = dir.resolve("model.txt");
					List<String> o = new ArrayList<>(List.of("-f", "GPKG", "-nlt", "POINT", "-explodecollections"));
					if (fromFile) {
						if (wkt != null) {
							o.addAll(List.of("-t_srs", wkt));
						}
						Gdal.vectorTranslate(vf.toString(), pts.toString(), o.toArray(String[]::new));
					} else {
						GeoAnalysis.writeVectors(pts, wkt, geoms, vals);
					}
					com.eco.bio7.rbridge.RUtil.exec(krigingCode(pts, zfield, w, h, x0, x1, y1, y0, wkt, VGM[model], model == 4, tr, nmax, maxdist, pred, withVariance ? var : null, info));
					/* The model file: the fitted model (e.g., Sph), its structures, a note (optional) */
					List<String> lines = Files.exists(info) ? Files.readAllLines(info) : List.of();
					String fitted = lines.isEmpty() ? "" : lines.get(0).trim().toLowerCase(Locale.ROOT);
					List<String> structures = new ArrayList<>(), notes = new ArrayList<>();
					String trendText = "";
					for (String l : lines.subList(Math.min(1, lines.size()), lines.size())) {
						if (l.startsWith("Trend:")) {
							trendText = l.substring(6).trim();
						} else {
							(l.startsWith("Note:") ? notes : structures).add(l);
						}
					}
					String m = String.join("; ", structures);
					/* The trend (with a neighbourhood: regression kriging) and the model in the title (the same image with other models apart) */
					String base = name + "_kriging" + (tr > 0 ? "_" + TREND_NAMES[tr] + (nmax > 0 || maxdist > 0 ? "_regression" : "") : "") + (fitted.isEmpty() ? "" : "_" + fitted);
					ImagePlus res = GdalImageJ.open(pred);
					res.setTitle(base + ".tif");
					/* Without points in the search radius: no value (NaN) */
					int empty = 0;
					float[] px = (float[]) res.getProcessor().getPixels();
					for (int i = 0; i < px.length; i++) {
						if (Float.isNaN(px[i]) || px[i] < -1e38f) {
							px[i] = Float.NaN;
							empty++;
						}
					}
					int all = px.length;
					res.getProcessor().resetMinAndMax();
					GeoAnalysis.show(res);
					if (withVariance) {
						ImagePlus v = GdalImageJ.open(var);
						v.setTitle(base + "_variance.tif");
						v.getProcessor().resetMinAndMax();
						GeoAnalysis.show(v);
					}
					System.out.println("Kriging on " + imp.getTitle() + ": " + (fromFile ? vf.getFileName() + ", attribute " + attr : points + " points")
							+ (trendText.isEmpty() ? ", variogram " : ", trend " + trendText + ", variogram of the residuals ") + m + (withVariance ? "; the prediction and the kriging variance" : "")
							+ (empty > 0 ? "; " + empty + " of " + all + " pixels without a value (no point in the search radius)" : ""));
					for (String n : notes) {
						System.out.println(n + (mapUnit.isEmpty() ? "" : " Distances in " + mapUnit + "."));
					}
				} finally {
					GeoAnalysis.delete(dir);
				}
			});
			return;
		}
		GdalHandler.run("Interpolate points on " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geogrid");
			try {
				Path pts = dir.resolve("points." + (fromFile ? "gpkg" : "geojson")), out = dir.resolve(name + ".tif");
				if (fromFile) {
					List<String> o = new ArrayList<>(List.of("-f", "GPKG", "-nlt", "POINT", "-explodecollections"));
					if (wkt != null) {
						o.addAll(List.of("-t_srs", wkt));
					}
					Gdal.vectorTranslate(vf.toString(), pts.toString(), o.toArray(String[]::new));
				} else {
					GeoAnalysis.writeVectors(pts, wkt, geoms, vals);
				}
				Gdal.grid(pts.toString(), out.toString(), "-zfield", zfield, "-a", alg, "-txe", num(x0), num(x1), "-tye", num(y0), num(y1), "-outsize",
						String.valueOf(w), String.valueOf(h), "-ot", "Float32", "-of", "GTiff", "-co", "COMPRESS=DEFLATE");
				ImagePlus res = GdalImageJ.open(out);
				float[] px = (float[]) res.getProcessor().getPixels();
				int empty = 0;
				for (int i = 0; i < px.length; i++) {
					/* The nodata value (NaN if the reader set it already) */
					if (px[i] < -1e38f || Float.isNaN(px[i])) {
						px[i] = Float.NaN;
						empty++;
					}
				}
				res.getProcessor().resetMinAndMax();
				GeoAnalysis.show(res);
				System.out.println("Interpolate points on " + imp.getTitle() + ": " + (fromFile ? vf.getFileName() + ", attribute " + attr : points + " points")
						+ ", " + ALGORITHMS[a].toLowerCase(Locale.ROOT) + " (gdal_grid -a " + alg + ")"
						+ (empty > 0 ? "; " + empty + " of " + px.length + " pixels without a value" : ""));
			} finally {
				GeoAnalysis.delete(dir);
			}
		});
	}

	/*
	 * The R code of ordinary kriging (gstat) on the grid (terra): the variogram
	 * fitted to the points, the prediction (and the variance) as GeoTIFF, the
	 * model as text (one line for each structure).
	 */
	static String krigingCode(Path points, String field, int w, int h, double xmin, double xmax, double ymin, double ymax, String wkt, String models, boolean fitKappa, int trend, int nmax,
			double maxdist, Path pred, Path var, Path info) {
		StringBuilder s = new StringBuilder("local({\n");
		s.append("  for (p in c(\"terra\", \"gstat\")) if (!requireNamespace(p, quietly = TRUE)) stop(sprintf(\"Please install the R package %s: install.packages(\\\"%s\\\")\", p, p), call. = FALSE)\n");
		s.append("  v <- terra::vect(").append(GdalTransfer.rString(points)).append(")\n");
		s.append("  a <- terra::as.data.frame(v, geom = \"XY\")\n");
		s.append("  z <- suppressWarnings(as.numeric(a[[").append(GdalTransfer.rString(field)).append("]]))\n");
		s.append("  if (is.null(z) || length(z) == 0) stop(\"No values in the attribute ").append(field.replace("\"", "")).append("\", call. = FALSE)\n");
		s.append("  d <- data.frame(x = a$x, y = a$y, z = z)\n");
		s.append("  d <- d[is.finite(d$z), ]\n");
		/* The same place twice: the mean (else the kriging system is singular) */
		s.append("  d <- stats::aggregate(z ~ x + y, data = d, FUN = mean)\n");
		s.append("  if (nrow(d) < 3) stop(\"Kriging needs at least 3 points with a value\", call. = FALSE)\n");
		s.append("  g <- terra::rast(nrows = ").append(h).append(", ncols = ").append(w).append(", xmin = ").append(num(xmin)).append(", xmax = ").append(num(xmax))
				.append(", ymin = ").append(num(ymin)).append(", ymax = ").append(num(ymax)).append(", crs = ").append(GdalTransfer.rString(wkt == null ? "" : wkt)).append(")\n");
		/* The trend: the coordinates centred and scaled (numerically stable also with squares) */
		s.append("  u <- sprintf(\"((x - %.17g) / %.17g)\", mean(d$x), max(stats::sd(d$x), stats::sd(d$y)))\n");
		s.append("  w <- sprintf(\"((y - %.17g) / %.17g)\", mean(d$y), max(stats::sd(d$x), stats::sd(d$y)))\n");
		s.append("  terms <- c(\"1\", sprintf(\"I(%s) + I(%s)\", u, w), sprintf(\"I(%s) + I(%s) + I(%s^2) + I(%s^2) + I(%s * %s)\", u, w, u, w, u, w))[").append(trend + 1).append("]\n");
		s.append("  fo <- stats::as.formula(paste(\"z ~\", terms))\n");
		s.append("  np <- c(1, 3, 6)[").append(trend + 1).append("]\n");
		s.append("  if (nrow(d) < np + 3) stop(sprintf(\"The trend needs at least %d points with a value (%d)\", np + 3, nrow(d)), call. = FALSE)\n");
		s.append("  r2 <- if (np > 1) summary(stats::lm(fo, data = d))$r.squared else NA\n");
		s.append("  ev <- gstat::variogram(fo, ~x + y, data = d)\n");
		/* Matern: the smoothness (kappa) fitted too (with the default 0.5 it is the exponential model) */
		s.append("  m <- suppressWarnings(gstat::fit.variogram(ev, gstat::vgm(").append(models).append(")").append(fitKappa ? ", fit.kappa = TRUE" : "").append("))\n");
		/*
		 * A trend with a neighbourhood (search radius or maximum points): a trend fitted
		 * in each neighbourhood is unstable with few points (values far outside the data),
		 * so regression kriging: the trend fitted to all points, the residuals kriged in the
		 * neighbourhood (ordinary kriging) and the trend added again. The variance: the
		 * kriging variance of the residuals and the variance of the trend (its standard
		 * error squared). Without a neighbourhood: universal kriging.
		 */
		boolean regression = trend > 0 && (nmax > 0 || maxdist > 0);
		if (regression) {
			s.append("  lt <- stats::lm(fo, data = d)\n");
			s.append("  d$z <- stats::residuals(lt)\n");
		}
		s.append("  k <- gstat::gstat(formula = ").append(regression ? "z ~ 1" : "fo").append(", locations = ~x + y, data = d, model = m");
		if (nmax > 0) {
			s.append(", nmax = ").append(nmax);
		}
		if (maxdist > 0) {
			s.append(", maxdist = ").append(num(maxdist));
		}
		s.append(")\n");
		s.append("  r <- terra::interpolate(g, k, debug.level = 0, index = 1:2)\n");
		if (regression) {
			s.append("  xy <- terra::xyFromCell(g, seq_len(terra::ncell(g)))\n");
			s.append("  tp <- stats::predict(lt, newdata = data.frame(x = xy[, 1], y = xy[, 2]), se.fit = TRUE)\n");
			s.append("  r <- c(terra::setValues(g, terra::values(r[[1]])[, 1] + tp$fit), terra::setValues(g, terra::values(r[[2]])[, 1] + tp$se.fit^2))\n");
		}
		s.append("  terra::writeRaster(r[[1]], ").append(GdalTransfer.rString(pred)).append(", overwrite = TRUE, datatype = \"FLT4S\")\n");
		if (var != null) {
			s.append("  terra::writeRaster(r[[2]], ").append(GdalTransfer.rString(var)).append(", overwrite = TRUE, datatype = \"FLT4S\")\n");
		}
		/* The practical range (95 % of the sill) against the diagonal of the grid: far beyond it the variogram does not level off within the points */
		s.append("  diag <- sqrt((").append(num(xmax)).append(" - ").append(num(xmin)).append(")^2 + (").append(num(ymax)).append(" - ").append(num(ymin)).append(")^2)\n");
		s.append("  l <- gstat::variogramLine(m, maxdist = 20 * diag, n = 4000)\n");
		s.append("  pr <- l$dist[which(l$gamma >= 0.95 * sum(m$psill))[1]]\n");
		s.append("  mod <- as.character(m$model)\n");
		s.append("  st <- paste(mod, \"psill\", signif(m$psill, 4), \"range\", signif(m$range, 4), ifelse(mod == \"Mat\", paste(\"kappa\", signif(m$kappa, 3)), \"\"))\n");
		s.append("  note <- if (is.na(pr) || pr > 3 * diag) sprintf(\"Note: the fitted variogram reaches its sill only at %s (95 %%), far beyond the grid (diagonal %.0f): it does not level off within the points, the variance may be too low or too high (try the automatic model or Spherical).\", ifelse(is.na(pr), sprintf(\"more than %.0f\", 20 * diag), sprintf(\"%.0f\", pr)), diag) else character(0)\n");
		/* A singular fit (the parameters not determined by the sample variogram) */
		s.append("  if (isTRUE(attr(m, \"singular\"))) note <- c(note, \"Note: the variogram fit is singular (gstat): its parameters are not well determined by the points (try another model or fewer trend terms).\")\n");
		s.append("  tr <- if (np > 1) paste0(sprintf(\"Trend: %s (R\u00b2 %.3f)\", ").append(GdalTransfer.rString(TREND_NAMES[trend])).append(", r2), ")
				.append(GdalTransfer.rString(regression ? " fitted to all points, the residuals kriged in the neighbourhood (regression kriging)" : "")).append(") else character(0)\n");
		s.append("  writeLines(c(tail(mod, 1), tr, trimws(st), note), ").append(GdalTransfer.rString(info)).append(")\n");
		s.append("})\n");
		return s.toString();
	}

	/* The value of a ROI: an attribute (property), else the name as number */
	private static Double roiValue(Roi roi, String attr) {
		String s = attr.isEmpty() || attr.equalsIgnoreCase("name") ? roi.getName() : roi.getProperty(attr.replace(' ', '_'));
		if (s == null) {
			return null;
		}
		try {
			double v = Double.parseDouble(s.trim().replace(',', '.'));
			return Double.isFinite(v) ? v : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/* ---------------------------------------------------------------- values at points */

	/** The values of the rasters (all channels) at the points (point ROIs, else the centres of the ROIs) as table. */
	static void valuesAtPoints(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Values at Points");
		if (imp == null) {
			return;
		}
		List<Roi> rois = GeoAnalysis.rois(imp);
		if (rois.isEmpty()) {
			GeoAnalysis.info(shell, "Values at Points", "Please add point ROIs to the ROI Manager (e.g., the records of a species with \"Vector as ROIs of the Image\") or draw points.");
			return;
		}
		List<ImagePlus> others = new ArrayList<>();
		for (int id : WindowManager.getIDList() == null ? new int[0] : WindowManager.getIDList()) {
			ImagePlus o = WindowManager.getImage(id);
			if (o != null && o != imp && GeoReference.of(o) != null) {
				others.add(o);
			}
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Values at Points", rois.size() + " ROIs of " + imp.getTitle()
				+ ": the values of the rasters at the points (all channels; areas and lines: their centre).", "Table");
		int which = d.choice("Rasters:", new String[] { "This image", "All open georeferenced images (" + (others.size() + 1) + ")" }, others.isEmpty() ? 0 : 1, null);
		int bilinear = d.check("Bilinear interpolation (else the value of the pixel)", false, null);
		int attrs = d.check("Attributes of the ROIs (of \"Vector as ROIs\")", true, null);
		GeoFullRes full = GeoFullRes.of(imp);
		int fullRes = full == null ? -1
				: d.check("Full resolution of the raster of this image (read from the file: " + full.pyramid.width + " x " + full.pyramid.height + ")", true,
						"The image holds a lower resolution (a level of a large raster): the values of the full resolution, read from the file");
		if (d.open() != Window.OK) {
			return;
		}
		GeoFullRes fr = fullRes >= 0 && d.bool(fullRes) ? full : null;
		List<ImagePlus> rasters = new ArrayList<>(List.of(imp));
		if (d.index(which) == 1) {
			rasters.addAll(others);
		}
		boolean interp = d.bool(bilinear), withAttrs = d.bool(attrs);
		GeoReference g = GeoReference.of(imp);
		ResultsTable rt = new ResultsTable();
		/* Attributes and channels which a row doesn't have: empty (NaN), not 0 */
		rt.setNaNEmptyCells(true);
		/* Longitude and latitude to about 0.1 m */
		rt.setPrecision(6);
		List<String> notSame = new ArrayList<>();
		int n = 0;
		for (Roi roi : rois) {
			FloatPolygon pts = roi.getType() == Roi.POINT ? roi.getFloatPolygon() : centre(roi);
			for (int i = 0; i < pts.npoints; i++) {
				double px = pts.xpoints[i], py = pts.ypoints[i];
				double[] m = g.map(px, py);
				rt.incrementCounter();
				n++;
				String label = roi.getName() != null ? roi.getName() : "Point " + n;
				rt.addValue("Point", pts.npoints > 1 ? label + " " + (i + 1) : label);
				if (roi.getGroup() > 0) {
					rt.addValue("Group", roi.getGroup());
				}
				rt.addValue("X" + unit(g), m[0]);
				rt.addValue("Y" + unit(g), m[1]);
				double[] ll = g.hasLonLat() ? g.lonLat(m[0], m[1]) : null;
				if (ll != null) {
					rt.addValue("Longitude", ll[0]);
					rt.addValue("Latitude", ll[1]);
				}
				if (withAttrs && roi.getProperties() != null) {
					for (String line : roi.getProperties().split("\n")) {
						int eq = line.indexOf(':');
						if (eq > 0) {
							String key = line.substring(0, eq).trim(), val = line.substring(eq + 1).trim();
							if (RoiGrid.isGridKey(key)) {
								continue;
							}
							try {
								rt.addValue(key, Double.parseDouble(val));
							} catch (NumberFormatException e) {
								rt.addValue(key, val);
							}
						}
					}
				}
				for (ImagePlus r : rasters) {
					GeoReference rg = GeoReference.of(r);
					double[] q;
					if (r == imp) {
						q = new double[] { px, py };
					} else if (g.hasLonLat() && rg.hasLonLat() && ll != null) {
						double[] rm = rg.fromLonLat(ll[0], ll[1]);
						q = rm == null ? null : rg.pixel(rm[0], rm[1]);
					} else {
						/* Without coordinate systems: the same map coordinates */
						q = rg.pixel(m[0], m[1]);
						if (!notSame.contains(r.getTitle())) {
							notSame.add(r.getTitle());
						}
					}
					List<ImageProcessor> ips = GeoAnalysis.channels(r);
					List<String> names = GeoAnalysis.channelNames(r);
					for (int c = 0; c < ips.size(); c++) {
						String col = (rasters.size() > 1 ? r.getTitle() + (ips.size() > 1 ? " " + names.get(c) : "") : names.get(c));
						double v;
						if (q == null) {
							v = Double.NaN;
						} else if (r == imp && fr != null) {
							double[] q0 = fr.toLevel0(q[0], q[1]);
							v = fr.value(fr.band(c), q0[0], q0[1], interp);
						} else {
							v = value(ips.get(c), q[0], q[1], interp);
						}
						rt.addValue(col, v);
					}
				}
			}
		}
		if (fr != null) {
			fr.close();
		}
		GeoTable.show(rt, "Values at points of " + imp.getTitle() + (fr != null ? " (full resolution)" : ""));
		if (!notSame.isEmpty()) {
			System.out.println("Values at points: no coordinate system for " + String.join(", ", notSame) + " (the same map coordinates are assumed)");
		}
	}

	private static double value(ImageProcessor ip, double x, double y, boolean bilinear) {
		if (bilinear) {
			return GeoAnalysis.interpolate(ip, x, y);
		}
		int i = (int) Math.floor(x), j = (int) Math.floor(y);
		if (i < 0 || j < 0 || i >= ip.getWidth() || j >= ip.getHeight()) {
			return Double.NaN;
		}
		return ip.getNChannels() > 1 ? ip.getPixel(i, j) & 0xffffff : GeoFullRes.value(ip, i, j);
	}

	private static FloatPolygon centre(Roi roi) {
		double[] c = GeoAnalysis.centre(roi);
		FloatPolygon p = new FloatPolygon();
		p.addPoint(c[0], c[1]);
		return p;
	}

	/* ---------------------------------------------------------------- helpers */

	/* The ROIs into the mask (1): areas filled, lines and points drawn */
	static void burn(ByteProcessor mask, List<Roi> rois) {
		mask.setValue(1);
		for (Roi r : rois) {
			if (r.isArea()) {
				mask.fill(r);
			} else if (r.getType() == Roi.POINT) {
				FloatPolygon p = r.getFloatPolygon();
				for (int i = 0; i < p.npoints; i++) {
					int x = (int) Math.floor(p.xpoints[i]), y = (int) Math.floor(p.ypoints[i]);
					if (x >= 0 && y >= 0 && x < mask.getWidth() && y < mask.getHeight()) {
						mask.set(x, y, 1);
					}
				}
			} else {
				mask.setLineWidth(1);
				r.drawPixels(mask);
			}
		}
	}

	@FunctionalInterface
	private interface Test {
		boolean test(float v);
	}

	private static void select(ImageProcessor ip, ByteProcessor mask, Test t) {
		int w = ip.getWidth(), h = ip.getHeight();
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				if (t.test(ip.getPixelValue(x, y))) {
					mask.set(x, y, 1);
				}
			}
		}
	}

	private static ByteProcessor notZero(ImageProcessor ip) {
		ByteProcessor m = new ByteProcessor(ip.getWidth(), ip.getHeight());
		select(ip, m, v -> v != 0 && !Float.isNaN(v));
		return m;
	}

	private static double[] numbers(String s) {
		List<Double> l = new ArrayList<>();
		for (String p : s.split("[,;\\s]+")) {
			if (!p.isBlank()) {
				try {
					l.add(Double.parseDouble(p.trim()));
				} catch (NumberFormatException e) {
					throw new IllegalArgumentException("Not a number: " + p);
				}
			}
		}
		if (l.isEmpty()) {
			throw new IllegalArgumentException("Please enter the values of the features (e.g., 1 or 1,5).");
		}
		return l.stream().mapToDouble(Double::doubleValue).toArray();
	}

	private static void copyGeo(GdalDataset from, GdalDataset to) {
		double[] gt = from.geoTransform();
		if (gt != null) {
			to.setGeoTransform(gt);
		}
		String p = from.projection();
		if (p != null && !p.isBlank()) {
			to.setProjection(p);
		}
	}

	private static boolean metric(GeoReference g) {
		return !g.geographic && (g.unit.isEmpty() || g.unit.equals("m") || g.unit.startsWith("met"));
	}

	private static String unit(GeoReference g) {
		return g.unit.isEmpty() ? "" : " (" + g.unit + ")";
	}

	private static int indexOf(String[] items, String s) {
		for (int i = 0; i < items.length; i++) {
			if (items[i].equals(s)) {
				return i;
			}
		}
		return 0;
	}

	private static String num(double v) {
		return Double.toString(v);
	}
}
