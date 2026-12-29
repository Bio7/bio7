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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;

import ij.ImagePlus;
import ij.ImageStack;
import ij.WindowManager;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;

/**
 * Bands of satellite images: separate band files (e.g., Landsat Collection 2
 * or Sentinel-2) as one georeferenced stack on a common grid (with the band
 * names and the scale factors of Landsat), and band math (a formula of the
 * bands, e.g. NDVI) as a new image.
 */
final class GeoBands {

	private static final String TITLE_STACK = "Stack Bands", TITLE_MATH = "Band Math";

	private GeoBands() {
	}

	/* ------------------------------------------------------------ the bands */

	/* A band file: its name, the factors (value * scale + offset) and the order */
	record Band(Path file, String label, double scale, double offset, int order) {
	}

	/* Landsat: LC09_L2SP_..._SR_B4.TIF, LC08_L1TP_..._B4.TIF; Sentinel-2: T32UNA_..._B04_10m.jp2 or ..._B8A.jp2 */
	private static final Pattern LANDSAT = Pattern.compile("(?i)^(L[COTEM]0[1-9])_.*?_(?:(SR|ST)_)?B(\\d{1,2})\\.(tif|tiff)$");
	private static final Pattern SENTINEL = Pattern.compile("(?i)^.*_B(\\d{2}|8A)(?:_\\d+m)?\\.(jp2|tif|tiff)$");

	private static final String[] OLI = { "", "Coastal", "Blue", "Green", "Red", "NIR", "SWIR1", "SWIR2", "Pan", "Cirrus", "Thermal", "Thermal2" };
	private static final String[] TM = { "", "Blue", "Green", "Red", "NIR", "SWIR1", "Thermal", "SWIR2", "Pan" };
	private static final Map<String, String> S2 = Map.ofEntries(Map.entry("01", "Coastal"), Map.entry("02", "Blue"), Map.entry("03", "Green"), Map.entry("04", "Red"),
			Map.entry("05", "RedEdge1"), Map.entry("06", "RedEdge2"), Map.entry("07", "RedEdge3"), Map.entry("08", "NIR"), Map.entry("8A", "NIR2"), Map.entry("09", "WaterVapour"),
			Map.entry("10", "Cirrus"), Map.entry("11", "SWIR1"), Map.entry("12", "SWIR2"));

	/**
	 * The bands of the files: Landsat and Sentinel-2 with their names (sorted by
	 * band), Landsat with the scale factors of the MTL file (Collection 2: surface
	 * reflectance, surface temperature in Kelvin, top of atmosphere reflectance of
	 * Level 1) if scale is true; other files with the given factors.
	 */
	static List<Band> bands(List<Path> files, boolean scale, double otherScale, double otherOffset) {
		List<Band> out = new ArrayList<>();
		Map<Path, Map<String, String>> mtls = new HashMap<>();
		int i = 0;
		for (Path f : files) {
			String name = f.getFileName().toString();
			Matcher l = LANDSAT.matcher(name);
			Matcher s = SENTINEL.matcher(name);
			if (l.matches()) {
				String sensor = l.group(1).toUpperCase(Locale.ROOT), kind = l.group(2) == null ? "" : l.group(2).toUpperCase(Locale.ROOT);
				int n = Integer.parseInt(l.group(3));
				String[] names = sensor.startsWith("LC") || sensor.startsWith("LO") ? OLI : TM;
				String label = "B" + n + (n < names.length && !names[n].isEmpty() ? " " + names[n] : "");
				double sc = 1, off = 0;
				if (scale) {
					Map<String, String> mtl = mtls.computeIfAbsent(f.toAbsolutePath().getParent(), d -> mtl(d, name));
					if (kind.equals("SR")) {
						sc = number(mtl, "LEVEL2_SURFACE_REFLECTANCE_PARAMETERS/REFLECTANCE_MULT_BAND_" + n, 2.75e-5);
						off = number(mtl, "LEVEL2_SURFACE_REFLECTANCE_PARAMETERS/REFLECTANCE_ADD_BAND_" + n, -0.2);
					} else if (kind.equals("ST")) {
						sc = number(mtl, "LEVEL2_SURFACE_TEMPERATURE_PARAMETERS/TEMPERATURE_MULT_BAND_ST_B" + n, 0.00341802);
						off = number(mtl, "LEVEL2_SURFACE_TEMPERATURE_PARAMETERS/TEMPERATURE_ADD_BAND_ST_B" + n, 149.0);
						label += " (K)";
					} else if (mtl.containsKey("LEVEL1_RADIOMETRIC_RESCALING/REFLECTANCE_MULT_BAND_" + n)) {
						/* Level 1: top of atmosphere reflectance (without the correction of the sun angle) */
						sc = number(mtl, "LEVEL1_RADIOMETRIC_RESCALING/REFLECTANCE_MULT_BAND_" + n, 1);
						off = number(mtl, "LEVEL1_RADIOMETRIC_RESCALING/REFLECTANCE_ADD_BAND_" + n, 0);
						label += " (TOA)";
					}
				}
				out.add(new Band(f, label, sc, off, n * 10 + (kind.equals("ST") ? 5 : 0)));
			} else if (s.matches()) {
				String code = s.group(1).toUpperCase(Locale.ROOT);
				int order = code.equals("8A") ? 85 : Integer.parseInt(code) * 10;
				out.add(new Band(f, "B" + code + " " + S2.getOrDefault(code, ""), otherScale, otherOffset, order));
			} else {
				out.add(new Band(f, name.replaceFirst("\\.[^.]+$", ""), otherScale, otherOffset, 1000 + i));
			}
			i++;
		}
		out.sort(Comparator.comparingInt(Band::order));
		return out;
	}

	/* The MTL file of a Landsat scene in the folder ("GROUP/KEY" to the value), empty if none */
	private static Map<String, String> mtl(Path dir, String bandFile) {
		Map<String, String> m = new HashMap<>();
		if (dir == null) {
			return m;
		}
		/* The product id: the name up to _SR_, _ST_ or _B */
		String id = bandFile.replaceFirst("(?i)_(SR_|ST_)?B\\d{1,2}\\.tiff?$", "");
		Path file = dir.resolve(id + "_MTL.txt");
		if (!Files.isRegularFile(file)) {
			try (Stream<Path> s = Files.list(dir)) {
				file = s.filter(p -> p.getFileName().toString().toUpperCase(Locale.ROOT).endsWith("_MTL.TXT")).findFirst().orElse(null);
			} catch (IOException e) {
				file = null;
			}
		}
		if (file == null) {
			return m;
		}
		try {
			String group = "";
			for (String line : Files.readAllLines(file)) {
				int eq = line.indexOf('=');
				if (eq < 0) {
					continue;
				}
				String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim().replace("\"", "");
				if (k.equals("GROUP")) {
					group = v;
				} else if (!k.equals("END_GROUP")) {
					m.put(group + "/" + k, v);
				}
			}
		} catch (IOException e) {
			/* Without the factors (the defaults of Collection 2) */
		}
		return m;
	}

	private static double number(Map<String, String> m, String key, double def) {
		try {
			return m.containsKey(key) ? Double.parseDouble(m.get(key)) : def;
		} catch (NumberFormatException e) {
			return def;
		}
	}

	/* ------------------------------------------------------- stack bands */

	private static final String[] GRID = { "The bands (finest pixel size)", "The bands (coarsest pixel size)", "The current image (extent and pixel size)" };
	private static final String[] RESAMPLING = { "Auto (nearest, average when coarser)", "Nearest", "Bilinear", "Cubic", "Average" };

	/** The dialog: band files as one georeferenced stack. */
	static void stack(Shell shell) {
		FileDialog fd = new FileDialog(shell, SWT.OPEN | SWT.MULTI);
		fd.setText(TITLE_STACK + ": the band files (e.g. the SR_B*.TIF of a Landsat scene)");
		fd.setFilterExtensions(new String[] { "*.tif;*.TIF;*.tiff;*.TIFF;*.jp2;*.JP2", "*.*" });
		fd.setFilterNames(new String[] { "Band files (GeoTIFF, JPEG 2000)", "All files" });
		if (fd.open() == null) {
			return;
		}
		List<Path> files = new ArrayList<>();
		for (String n : fd.getFileNames()) {
			files.add(Paths.get(fd.getFilterPath(), n));
		}
		if (files.size() < 1) {
			return;
		}
		boolean landsat = files.stream().anyMatch(f -> LANDSAT.matcher(f.getFileName().toString()).matches());
		ImagePlus current = WindowManager.getCurrentImage();
		boolean currentGeo = current != null && GdalExport.projection(current) != null && GdalExport.geoTransform(current) != null;
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE_STACK, files.size() + " band files as one stack on a common grid (the coordinate system of the first band). "
				+ "Landsat and Sentinel-2 bands are sorted and named (e.g. B4 Red); a band of another pixel size is resampled. Band Math computes indices of the stack (e.g. NDVI).", "Stack");
		int grid = d.choice("Grid:", currentGeo ? GRID : java.util.Arrays.copyOf(GRID, 2), 0,
				"The pixel size of the stack (finest: e.g. 15 m with the Landsat panchromatic band; coarsest: e.g. 20 m for Sentinel-2) or the grid of the current image (e.g. a clipped area)");
		int resampling = d.choice("Resampling:", RESAMPLING, 0, "Auto: nearest at the same pixel size, average for a coarser grid, bilinear for a finer one");
		int scale = d.check("Landsat: apply the scale factors (reflectance, temperature in K)", landsat,
				"Collection 2 Level 2: surface reflectance (DN * 0.0000275 - 0.2) and surface temperature (Kelvin) from the MTL file (else its defaults); Level 1: top of atmosphere reflectance");
		int otherScale = d.text("Other bands: scale:", "1", "value * scale + offset, e.g. 0.0001 for Sentinel-2 L2A (and offset -0.1 since the processing baseline 04.00, 2022)");
		int otherOffset = d.text("Other bands: offset:", "0", "value * scale + offset");
		boolean wideIn = wide(bands(files, false, 1, 0));
		int precision = d.choice("Precision:", PRECISION, wideIn ? 1 : 0, "64-bit if a band file has 64-bit values (Float64): 32-bit is enough for reflectances and needs half the memory");
		int result = d.choice("Result:", RESULTS, 0, "Auto: an image in memory if the stack fits (else a large raster file). The large raster file is written next to the first band ("
				+ "<scene>_stack.tif, a tiled GeoTIFF with overviews) and opened with the pyramid view: the full grid whatever the memory");
		if (d.open() != Window.OK) {
			return;
		}
		List<Band> bands = bands(files, d.bool(scale), d.number(otherScale, 1), d.number(otherOffset, 0));
		int g = d.index(grid), r = d.index(resampling), res = d.index(result);
		boolean wide = d.index(precision) == 1;
		ImagePlus on = g == 2 ? current : null;
		Grid full;
		try {
			full = grid(bands, g, on, false);
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, TITLE_STACK, e.getMessage());
			return;
		}
		boolean file = on == null && (res == 2 || res == 0 && large(full, bands.size(), wide ? 8 : 4));
		if (!file) {
			GdalHandler.run(TITLE_STACK, shell, () -> {
				ImagePlus imp = stack(bands, g, r, on, wide);
				GeoAnalysis.show(imp);
				System.out.println("GDAL: " + imp.getTitle() + ": " + imp.getStackSize() + " bands, " + imp.getWidth() + " x " + imp.getHeight() + " pixels"
						+ (imp.getWidth() < full.w() ? " (reduced from " + full.w() + " x " + full.h() + " to fit the memory: choose a large raster file for the full grid)" : ""));
			});
			return;
		}
		String id = commonPrefix(bands);
		Path out = unique(bands.get(0).file().toAbsolutePath().getParent(), (id.isEmpty() ? "bands" : id) + "_stack");
		long t0 = System.nanoTime();
		job(TITLE_STACK + ": " + out.getFileName(), shell, progress -> stackFile(bands, full, r, out, wide, progress), () -> {
			System.out.println(String.format(Locale.ROOT, "GDAL: %s: %d bands, %d x %d pixels (large raster file with overviews, %.1f s)", out, bands.size(), full.w(), full.h(),
					(System.nanoTime() - t0) / 1e9));
			GeoLargeRaster.open(shell, out);
		});
	}

	private static final String[] PRECISION = { "32-bit (float)", "64-bit (double)" };
	private static final String[] RESULTS = { "Auto (a large raster file if the stack does not fit)", "Image in memory (reduced if needed)",
			"Large raster file (pyramid view)" };

	/**
	 * The bands on a common grid as float stack: grid 0 the finest, 1 the coarsest
	 * pixel size of the bands (the extent of the first band), 2 the grid of the
	 * image; resampling 0 auto, 1 nearest, 2 bilinear, 3 cubic, 4 average.
	 */
	static ImagePlus stack(List<Band> bands, int grid, int resampling, ImagePlus on, boolean wide) throws IOException {
		Grid gr = grid(bands, grid, on, true);
		String wkt = gr.wkt();
		double[] gt = gr.gt(), sizes = gr.sizes();
		int w = gr.w(), h = gr.h();
		double bandSize = Math.abs(gt[1]);
		ImageStack stack = new ImageStack(w, h);
		StringBuilder info = new StringBuilder("Bands (value * scale + offset):\n");
		Path dir = Files.createTempDirectory("geobands");
		try {
			for (int i = 0; i < bands.size(); i++) {
				Band b = bands.get(i);
				String method = method(resampling, sizes[i], bandSize);
				Path out = dir.resolve("band" + i + ".tif");
				Gdal.warp(b.file().toString(), out.toString(), "-overwrite", "-t_srs", wkt, "-te", Double.toString(gt[0]), Double.toString(gt[3] + h * gt[5]),
						Double.toString(gt[0] + w * gt[1]), Double.toString(gt[3]), "-ts", Integer.toString(w), Integer.toString(h), "-r", method, "-ot", wide ? "Float64" : "Float32",
						"-dstnodata", "nan");
				double[] px;
				try (GdalDataset ds = Gdal.open(out.toString())) {
					px = ds.band(1).readDoubles();
				}
				scale(px, b);
				ImageProcessor fp = wide ? new DoubleProcessor(w, h, px) : new FloatProcessor(w, h, floats(px));
				fp.resetMinAndMax();
				stack.addSlice(b.label(), fp);
				info.append(b.label()).append(": ").append(b.file()).append(" (").append(method).append(b.scale() != 1 || b.offset() != 0 ? ", * " + b.scale() + " + " + b.offset() : "")
						.append(")\n");
				Files.deleteIfExists(out);
			}
		} finally {
			GeoAnalysis.delete(dir);
		}
		String id = commonPrefix(bands);
		ImagePlus imp = new ImagePlus((id.isEmpty() ? "bands" : id) + ".tif", stack);
		GdalImageJ.georeference(imp, gt, wkt, null);
		imp.setProperty("Info", info.toString());
		imp.getProcessor().resetMinAndMax();
		return imp;
	}

	/* The common grid of the bands: coordinate system, geotransform, size and the pixel sizes of the bands */
	record Grid(String wkt, double[] gt, int w, int h, double[] sizes) {

		long pixels() {
			return (long) w * h;
		}
	}

	/**
	 * The grid of the stack: grid 0 the finest, 1 the coarsest pixel size of the
	 * bands (the extent of the first band), 2 the grid of the image; reduced to fit
	 * an image of ImageJ (and the memory) if reduce is true.
	 */
	static Grid grid(List<Band> bands, int grid, ImagePlus on, boolean reduce) {
		if (bands.isEmpty()) {
			throw new GdalException("No band files");
		}
		String wkt;
		double[] gt;
		int w, h;
		double[] sizes = new double[bands.size()];
		double[] first;
		int fw, fh;
		try (GdalDataset ds = Gdal.open(bands.get(0).file().toString())) {
			first = ds.geoTransform();
			fw = ds.width();
			fh = ds.height();
			wkt = ds.projection();
		}
		for (int i = 0; i < bands.size(); i++) {
			try (GdalDataset ds = Gdal.open(bands.get(i).file().toString())) {
				sizes[i] = Math.abs(ds.geoTransform()[1]);
			}
		}
		if (on != null) {
			gt = GdalExport.geoTransform(on);
			wkt = GdalExport.projection(on);
			w = on.getWidth();
			h = on.getHeight();
		} else {
			if (first == null || first[2] != 0 || first[4] != 0) {
				throw new GdalException("The first band is not north-up (no or a rotated geotransform): use the grid of a north-up image");
			}
			double size = grid == 1 ? java.util.Arrays.stream(sizes).max().getAsDouble() : java.util.Arrays.stream(sizes).min().getAsDouble();
			double x0 = first[0], y0 = first[3], x1 = first[0] + fw * first[1], y1 = first[3] + fh * first[5];
			w = (int) Math.max(1, Math.round(Math.abs(x1 - x0) / size));
			h = (int) Math.max(1, Math.round(Math.abs(y1 - y0) / size));
			if (reduce) {
				/* Not larger than an image of ImageJ (and the memory) */
				double factor = Math.max(1, Math.sqrt((double) w * h / GdalImageJ.MAX_PIXELS));
				factor = Math.max(factor, Math.sqrt((double) w * h * 4 * bands.size() / Math.max(1, free() * 0.5)));
				if (factor > 1) {
					w = (int) Math.max(1, Math.floor(w / factor));
					h = (int) Math.max(1, Math.floor(h / factor));
				}
			}
			double px = Math.abs(x1 - x0) / w, py = Math.abs(y1 - y0) / h;
			gt = new double[] { Math.min(x0, x1), px, 0, Math.max(y0, y1), 0, -py };
		}
		if (wkt == null || wkt.isBlank()) {
			throw new GdalException("The band " + bands.get(0).file().getFileName() + " has no coordinate system");
		}
		return new Grid(wkt, gt, w, h, sizes);
	}

	private static long free() {
		Runtime r = Runtime.getRuntime();
		return r.maxMemory() - (r.totalMemory() - r.freeMemory());
	}

	/* The resampling of a band onto the grid (0 auto: nearest at the same pixel size, average when coarser, bilinear when finer) */
	private static String method(int resampling, double bandSize, double gridSize) {
		return switch (resampling) {
		case 1 -> "near";
		case 2 -> "bilinear";
		case 3 -> "cubic";
		case 4 -> "average";
		default -> Math.abs(bandSize - gridSize) < 1e-6 * gridSize ? "near" : bandSize < gridSize ? "average" : "bilinear";
		};
	}

	/** True if the stack does not fit into an image of ImageJ (or half the free memory) at the full grid. */
	static boolean large(Grid g, int bands) {
		return large(g, bands, 4);
	}

	/** As {@link #large(Grid, int)} with the bytes of a pixel (4 or 8). */
	static boolean large(Grid g, int bands, int bytes) {
		return g.pixels() > GdalImageJ.MAX_PIXELS || g.pixels() * bytes * bands > free() * 0.5;
	}

	/**
	 * The bands on the full grid as a large raster file: a tiled, compressed
	 * Float32 GeoTIFF (BigTIFF if needed) written in strips (the scale factors
	 * applied, the band names as descriptions, no data NaN) with overviews, for
	 * the pyramid view. progress gets 0..1 and returns false to cancel.
	 */
	static void stackFile(List<Band> bands, Grid g, int resampling, Path out, boolean wide, java.util.function.DoublePredicate progress) throws IOException {
		int w = g.w(), h = g.h(), n = bands.size();
		double[] gt = g.gt();
		Path dir = Files.createTempDirectory("geobands");
		boolean ok = false;
		try (GdalDataset dst = Gdal.create(out.toString(), "GTiff", w, h, n, wide ? GdalDataType.FLOAT64 : GdalDataType.FLOAT32, "TILED=YES", "BLOCKXSIZE=512", "BLOCKYSIZE=512", "COMPRESS=DEFLATE",
				"PREDICTOR=3", "BIGTIFF=IF_SAFER", "NUM_THREADS=ALL_CPUS")) {
			dst.setGeoTransform(gt);
			dst.setProjection(g.wkt());
			StringBuilder info = new StringBuilder();
			for (int i = 0; i < n; i++) {
				Band b = bands.get(i);
				String m = method(resampling, g.sizes()[i], Math.abs(gt[1]));
				/* The band on the grid as warped VRT: read lazily in strips */
				Path vrt = dir.resolve("band" + i + ".vrt");
				Gdal.warp(b.file().toString(), vrt.toString(), "-overwrite", "-of", "VRT", "-t_srs", g.wkt(), "-te", Double.toString(gt[0]), Double.toString(gt[3] + h * gt[5]),
						Double.toString(gt[0] + w * gt[1]), Double.toString(gt[3]), "-ts", Integer.toString(w), Integer.toString(h), "-r", m, "-ot", wide ? "Float64" : "Float32", "-dstnodata", "nan");
				GdalBand target = dst.band(i + 1);
				target.setNoData(Double.NaN);
				target.setDescription(b.label());
				boolean scaled = b.scale() != 1 || b.offset() != 0;
				int rows = (int) Math.max(1, Math.min(h, 512L * Math.max(1, 16_000_000L / (512L * w))));
				rows = Math.max(512, rows / 512 * 512);
				try (GdalDataset src = Gdal.open(vrt.toString())) {
					GdalBand sb = src.band(1);
					for (int y = 0; y < h; y += rows) {
						int rh = Math.min(rows, h - y);
						double[] px = sb.readDoubles(0, y, w, rh);
						scale(px, b);
						if (wide) {
							target.write(0, y, w, rh, px);
						} else {
							target.write(0, y, w, rh, floats(px));
						}
						if (!progress.test(0.8 * (i + (y + rh) / (double) h) / n)) {
							throw new GdalException("Cancelled");
						}
					}
				}
				info.append(b.label()).append(": ").append(b.file().getFileName()).append(" (").append(m).append(scaled ? ", * " + b.scale() + " + " + b.offset() : "").append(")\n");
			}
			dst.setMetadataItem("TIFFTAG_IMAGEDESCRIPTION", "Stack Bands:\n" + info, null);
			ok = true;
		} finally {
			GeoAnalysis.delete(dir);
			if (!ok) {
				Files.deleteIfExists(out);
			}
		}
		overviews(out, f -> progress.test(0.8 + 0.2 * f));
	}

	/* value * scale + offset of the band (in double precision) */
	private static void scale(double[] px, Band b) {
		double sc = b.scale(), off = b.offset();
		if (sc != 1 || off != 0) {
			for (int k = 0; k < px.length; k++) {
				px[k] = px[k] * sc + off;
			}
		}
	}

	/** True if one of the band files has 64 bit values (Float64 or wide integers). */
	static boolean wide(List<Band> bands) {
		for (Band b : bands) {
			try (GdalDataset ds = Gdal.open(b.file().toString())) {
				if (GdalImageJ.wide(ds.band(1))) {
					return true;
				}
			} catch (RuntimeException e) {
				/* Not readable: reported when stacked */
			}
		}
		return false;
	}

	/* The overviews (average) inside the GeoTIFF: zooming out in the pyramid view */
	static void overviews(Path file, java.util.function.DoublePredicate progress) {
		int[] factors;
		try (GdalDataset ds = Gdal.open(file.toString())) {
			factors = GeoOverviews.factors(ds.width(), ds.height());
		}
		if (factors.length == 0) {
			return;
		}
		try (GdalDataset ds = Gdal.openForUpdate(file.toString())) {
			Gdal.setConfigOption("COMPRESS_OVERVIEW", "DEFLATE");
			Gdal.setConfigOption("GDAL_NUM_THREADS", "ALL_CPUS");
			ds.buildOverviews("AVERAGE", factors, progress);
		} finally {
			Gdal.setConfigOption("COMPRESS_OVERVIEW", null);
			Gdal.setConfigOption("GDAL_NUM_THREADS", null);
		}
	}

	/* A file name not used yet in the folder: name.tif, name_2.tif, ... */
	static Path unique(Path dir, String name) {
		Path p = dir.resolve(name + ".tif");
		for (int i = 2; Files.exists(p); i++) {
			p = dir.resolve(name + "_" + i + ".tif");
		}
		return p;
	}

	/* A job with progress (0..1, 1000 steps) which can be cancelled */
	interface Steps {
		void run(java.util.function.DoublePredicate progress) throws Exception;
	}

	static void job(String name, Shell shell, Steps work, Runnable then) {
		org.eclipse.core.runtime.jobs.Job job = new org.eclipse.core.runtime.jobs.Job("GDAL: " + name) {
			@Override
			protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor) {
				monitor.beginTask(name, 1000);
				int[] done = { 0 };
				try {
					work.run(f -> {
						int v = (int) Math.round(Math.max(0, Math.min(1, f)) * 1000);
						if (v > done[0]) {
							monitor.worked(v - done[0]);
							done[0] = v;
						}
						return !monitor.isCanceled();
					});
					if (then != null && !monitor.isCanceled()) {
						org.eclipse.swt.widgets.Display.getDefault().asyncExec(then);
					}
				} catch (Exception | LinkageError e) {
					if (!monitor.isCanceled()) {
						String msg = e.getMessage() == null ? e.toString() : e.getMessage();
						org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> org.eclipse.jface.dialogs.MessageDialog.openError(shell, name, msg));
					}
				} finally {
					monitor.done();
				}
				return monitor.isCanceled() ? org.eclipse.core.runtime.Status.CANCEL_STATUS : org.eclipse.core.runtime.Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* The common start of the file names (e.g. the Landsat product id) */
	private static String commonPrefix(List<Band> bands) {
		String p = bands.get(0).file().getFileName().toString().replaceFirst("\\.[^.]+$", "");
		for (Band b : bands) {
			String n = b.file().getFileName().toString();
			int k = 0;
			while (k < p.length() && k < n.length() && p.charAt(k) == n.charAt(k)) {
				k++;
			}
			p = p.substring(0, k);
		}
		p = bands.size() > 1 ? p.replaceAll("[_\\-. ]*(SR|ST)?[_\\-. ]*B?$", "") : p;
		/* Bands of different products (e.g. a Level 1 panchromatic band): the scene of the first band */
		String id = bands.get(0).file().getFileName().toString().replaceFirst("(?i)_((SR|ST)_)?B(\\d{1,2}|8A)(_\\d+m)?\\.[a-z0-9]+$", "");
		return p.length() < Math.min(12, id.length()) ? id : p;
	}

	/* ---------------------------------------------------------- band math */

	/* The presets: name, formula, kind of color (1 vegetation, 2 water, 0 none) */
	private static final String[][] PRESETS = { { "Custom", "", "0" }, { "NDVI (vegetation)", "(nir - red) / (nir + red)", "1" },
			{ "EVI (vegetation, enhanced)", "2.5 * (nir - red) / (nir + 6 * red - 7.5 * blue + 1)", "1" }, { "SAVI (vegetation, soil adjusted)", "1.5 * (nir - red) / (nir + red + 0.5)", "1" },
			{ "NDWI (water, McFeeters)", "(green - nir) / (green + nir)", "2" }, { "MNDWI (water, modified)", "(green - swir1) / (green + swir1)", "2" },
			{ "NBR (burn ratio)", "(nir - swir2) / (nir + swir2)", "1" }, { "NDBI (built-up)", "(swir1 - nir) / (swir1 + nir)", "0" },
			{ "NDSI (snow)", "(green - swir1) / (green + swir1)", "2" } };

	/** The bands of the image as variables: b1, b2, ... and the names of the bands (red, nir, ...). */
	static Map<String, Integer> variables(ImagePlus imp) {
		Map<String, Integer> v = new LinkedHashMap<>();
		if (imp.getBitDepth() == 24 && imp.getStackSize() == 1) {
			v.put("b1", 1);
			v.put("b2", 2);
			v.put("b3", 3);
			v.put("red", 1);
			v.put("green", 2);
			v.put("blue", 3);
			return v;
		}
		ImageStack s = imp.getStack();
		for (int i = 1; i <= s.getSize(); i++) {
			v.put("b" + i, i);
		}
		String[] names = { "coastal", "blue", "green", "red", "nir", "nir2", "swir1", "swir2", "thermal", "rededge1", "rededge2", "rededge3", "pan" };
		for (int i = 1; i <= s.getSize(); i++) {
			String label = s.getSliceLabel(i);
			if (label == null) {
				continue;
			}
			String l = label.toLowerCase(Locale.ROOT);
			for (String n : names) {
				if (!v.containsKey(n) && Pattern.compile("(^|[^a-z0-9])" + n + "([^a-z0-9]|$)").matcher(l).find()) {
					v.put(n, i);
				}
			}
		}
		return v;
	}

	/** The dialog: a formula of the bands of the current image as a new image. */
	static void math(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null) {
			GeoAnalysis.info(shell, TITLE_MATH, "Open an image with bands first (e.g. a stack of Stack Bands or a multiband GeoTIFF).");
			return;
		}
		Map<String, Integer> vars = variables(imp);
		StringBuilder names = new StringBuilder();
		for (Map.Entry<String, Integer> e : vars.entrySet()) {
			if (!e.getKey().matches("b\\d+")) {
				names.append(names.length() == 0 ? "" : ", ").append(e.getKey()).append(" = b").append(e.getValue());
			}
		}
		int n = imp.getBitDepth() == 24 && imp.getStackSize() == 1 ? 3 : imp.getStackSize();
		String[] presetNames = new String[PRESETS.length];
		for (int i = 0; i < PRESETS.length; i++) {
			presetNames[i] = PRESETS[i][0];
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE_MATH, "A formula of the bands of " + imp.getTitle() + " as a new 32 or 64-bit image (with its georeference). Bands: b1"
				+ (n > 1 ? " ... b" + n : "") + (names.length() > 0 ? "; " + names : "") + ". Operators + - * / ^, comparisons < > <= >= (1 or 0), functions sqrt, abs, log, exp, min, max.",
				"Compute");
		int preset = d.choice("Preset:", presetNames, 1, "Common indices (they need the named bands, e.g. red and nir: bands named by Stack Bands or by the file)");
		int formula = d.text("Formula:", PRESETS[1][1], "E.g. (nir - red) / (nir + red), or with band numbers (b5 - b4) / (b5 + b4)");
		/* An image of a level of a large raster (the pyramid view): the full resolution from the file */
		Path source = null;
		String level0 = null;
		try (GeoFullRes fr = GeoFullRes.of(imp)) {
			if (fr != null) {
				source = Paths.get(fr.pyramid.path);
				level0 = fr.pyramid.width + " x " + fr.pyramid.height;
			}
		} catch (RuntimeException | LinkageError ex) {
			source = null;
		}
		int precision = d.choice("Precision:", PRECISION, wide(imp) ? 1 : 0, "64-bit for a 64-bit image (the default) or where 7 digits are not enough; 32-bit needs half the memory");
		int mode = source == null ? -1
				: d.choice("Result:", new String[] { "Full resolution " + level0 + " (large raster file, pyramid view)", "The image in memory (" + imp.getWidth() + " x " + imp.getHeight() + ")" }, 0,
						"Full resolution: computed in strips from " + source.getFileName() + " into a tiled GeoTIFF with overviews next to it, opened with the pyramid view");
		d.onChange(x -> {
			String p = x.live(preset);
			if (!p.equals(x.getShell().getData("lastPreset"))) {
				x.getShell().setData("lastPreset", p);
				for (String[] pr : PRESETS) {
					if (pr[0].equals(p) && !pr[1].isEmpty()) {
						x.set(formula, pr[1]);
					}
				}
			}
			try {
				Expr e = Expr.parse(x.live(formula));
				String missing = e.missing(vars);
				x.setStatus(missing == null ? "" : "Unknown band: " + missing + " (the bands of the image are listed above)");
			} catch (IllegalArgumentException ex) {
				x.setStatus(x.live(formula).isBlank() ? "" : ex.getMessage());
			}
		});
		if (d.open() != Window.OK) {
			return;
		}
		String f = d.get(formula);
		int pi = d.index(preset);
		Expr e;
		try {
			e = Expr.parse(f);
		} catch (IllegalArgumentException ex) {
			GeoAnalysis.info(shell, TITLE_MATH, ex.getMessage());
			return;
		}
		String missing = e.missing(vars);
		if (missing != null) {
			GeoAnalysis.info(shell, TITLE_MATH, "The band " + missing + " is not known. Bands of " + imp.getTitle() + ": b1" + (n > 1 ? " ... b" + n : "")
					+ (names.length() > 0 ? "; " + names : "") + ".");
			return;
		}
		/* A preset changed by hand: not its name (a custom formula) */
		boolean asPreset = pi > 0 && f.replace(" ", "").equalsIgnoreCase(PRESETS[pi][1].replace(" ", ""));
		String name = asPreset ? PRESETS[pi][0].replaceFirst(" .*", "") : "Band math";
		int kind = asPreset ? Integer.parseInt(PRESETS[pi][2]) : 0;
		boolean wide = d.index(precision) == 1;
		if (mode >= 0 && d.index(mode) == 0) {
			Path src = source;
			Path out = unique(src.toAbsolutePath().getParent(), src.getFileName().toString().replaceFirst("\\.[^.]+$", "") + "_" + name.toLowerCase(Locale.ROOT).replace(' ', '_'));
			long t0 = System.nanoTime();
			job(TITLE_MATH + ": " + out.getFileName(), shell, progress -> computeFile(src, e, vars, out, name + " = " + f, wide, progress), () -> {
				System.out.println(String.format(Locale.ROOT, "GDAL: %s = %s (full resolution of %s, %.1f s)", out, f, src.getFileName(), (System.nanoTime() - t0) / 1e9));
				GeoLargeRaster.open(shell, out);
			});
			return;
		}
		GdalHandler.run(TITLE_MATH + ": " + name, shell, () -> {
			ImagePlus result = compute(imp, e, vars, wide);
			result.setTitle(name + " of " + imp.getTitle().replaceFirst("\\.[^.]+$", "") + ".tif");
			if (kind > 0) {
				result.getProcessor().setLut(kind == 1 ? ramp(new int[][] { { 140, 81, 10 }, { 246, 232, 195 }, { 90, 174, 97 }, { 0, 104, 55 } })
						: ramp(new int[][] { { 140, 81, 10 }, { 246, 232, 195 }, { 116, 173, 209 }, { 49, 54, 149 } }));
				result.getProcessor().setMinAndMax(-1, 1);
			}
			result.setProperty("Info", name + " = " + f + "\nof " + imp.getTitle() + "\n");
			GeoAnalysis.show(result);
			System.out.println("GDAL: " + result.getTitle() + " = " + f);
		});
	}

	/**
	 * The formula at the full resolution of a raster file: computed in strips of
	 * rows (the bands read from the file, no data as NaN) into a tiled Float32
	 * GeoTIFF with overviews (also rasters larger than the memory). The bands of
	 * vars are the bands of the file. progress gets 0..1 and returns false to
	 * cancel.
	 */
	static void computeFile(Path src, Expr e, Map<String, Integer> vars, Path out, String description, boolean wide, java.util.function.DoublePredicate progress) throws IOException {
		boolean ok = false;
		try (GdalDataset in = Gdal.open(src.toString())) {
			int w = in.width(), h = in.height(), n = in.bandCount();
			for (Integer b : vars.values()) {
				if (b > n) {
					throw new GdalException("The band b" + b + " is not in " + src.getFileName() + " (" + n + " bands)");
				}
			}
			Double[] noData = new Double[n + 1];
			for (int b = 1; b <= n; b++) {
				noData[b] = in.band(b).noData();
			}
			try (GdalDataset dst = Gdal.create(out.toString(), "GTiff", w, h, 1, wide ? GdalDataType.FLOAT64 : GdalDataType.FLOAT32, "TILED=YES", "BLOCKXSIZE=512",
					"BLOCKYSIZE=512", "COMPRESS=DEFLATE", "PREDICTOR=3", "BIGTIFF=IF_SAFER", "NUM_THREADS=ALL_CPUS")) {
				if (in.geoTransform() != null) {
					dst.setGeoTransform(in.geoTransform());
				}
				String wkt = in.projection();
				if (wkt != null && !wkt.isBlank()) {
					dst.setProjection(wkt);
				}
				GdalBand target = dst.band(1);
				target.setNoData(Double.NaN);
				target.setDescription(description);
				/* Strips of about 64 MB of the bands used (multiples of the 512 rows of a tile) */
				long used = Math.max(1, new java.util.HashSet<>(vars.values()).size()) + 2;
				int rows = (int) Math.min(h, Math.max(512, 64_000_000L / (8L * w * used) / 512 * 512));
				for (int y = 0; y < h; y += rows) {
					int rh = Math.min(rows, h - y), y0 = y;
					Map<Integer, double[]> strip = new HashMap<>();
					double[] px = finite(e.eval(var -> strip.computeIfAbsent(vars.get(var), b -> {
						double[] v = in.band(b).readDoubles(0, y0, w, rh);
						Double nd = noData[b];
						if (nd != null && !nd.isNaN()) {
							double f = nd;
							for (int k = 0; k < v.length; k++) {
								if (v[k] == f) {
									v[k] = Double.NaN;
								}
							}
						}
						return v;
					}), w * rh));
					if (wide) {
						target.write(0, y, w, rh, px);
					} else {
						target.write(0, y, w, rh, floats(px));
					}
					if (!progress.test(0.8 * (y + rh) / h)) {
						throw new GdalException("Cancelled");
					}
				}
			}
			ok = true;
		} finally {
			if (!ok) {
				Files.deleteIfExists(out);
			}
		}
		overviews(out, f -> progress.test(0.8 + 0.2 * f));
	}

	/** The formula for each pixel of the bands (NaN where it isn't defined) as a georeferenced 32-bit image. */
	static ImagePlus compute(ImagePlus imp, Expr e, Map<String, Integer> vars, boolean wide) {
		int w = imp.getWidth(), h = imp.getHeight();
		Map<Integer, double[]> cache = new HashMap<>();
		java.util.function.IntFunction<double[]> band = i -> cache.computeIfAbsent(i, k -> pixels(imp, k));
		double[] out = finite(e.eval(name -> band.apply(vars.get(name)), w * h));
		ImageProcessor fp = wide ? new DoubleProcessor(w, h, out) : new FloatProcessor(w, h, floats(out));
		fp.resetMinAndMax();
		ImagePlus one = GeoAnalysis.single(imp, fp);
		one.setProperty(GdalImageJ.NODATA, null);
		/* Not the calibration of the values of the source (only the map units) */
		one.getCalibration().disableDensityCalibration();
		return one;
	}

	/* Not finite values (e.g. a division by zero) as NaN */
	private static double[] finite(double[] v) {
		for (int i = 0; i < v.length; i++) {
			if (!Double.isFinite(v[i])) {
				v[i] = Double.NaN;
			}
		}
		return v;
	}

	private static float[] floats(double[] v) {
		float[] f = new float[v.length];
		for (int i = 0; i < v.length; i++) {
			f[i] = (float) v[i];
		}
		return f;
	}

	/** True if the image has 64 bit (the result then also has 64 bit by default). */
	static boolean wide(ImagePlus imp) {
		return imp != null && imp.getBitDepth() == 64;
	}

	/* The values of a band as doubles (an RGB image: its channel; 64 bit images without loss) */
	private static double[] pixels(ImagePlus imp, int band) {
		if (imp.getBitDepth() == 24 && imp.getStackSize() == 1) {
			int[] rgb = (int[]) imp.getProcessor().getPixels();
			double[] f = new double[rgb.length];
			int shift = band == 1 ? 16 : band == 2 ? 8 : 0;
			for (int i = 0; i < rgb.length; i++) {
				f[i] = (rgb[i] >> shift) & 255;
			}
			return f;
		}
		ImageProcessor ip = imp.getStack().getProcessor(band);
		if (ip instanceof DoubleProcessor) {
			return ((double[]) ip.getPixels()).clone();
		}
		if (ip instanceof ColorProcessor) {
			ip = ip.convertToFloat();
		}
		double[] f = new double[ip.getPixelCount()];
		for (int i = 0; i < f.length; i++) {
			f[i] = ip.getf(i);
		}
		return f;
	}

	/* A LUT of 256 colors through the stops */
	private static LUT ramp(int[][] stops) {
		byte[] r = new byte[256], g = new byte[256], b = new byte[256];
		for (int i = 0; i < 256; i++) {
			double t = i / 255.0 * (stops.length - 1);
			int k = Math.min(stops.length - 2, (int) t);
			double f = t - k;
			r[i] = (byte) Math.round(stops[k][0] + (stops[k + 1][0] - stops[k][0]) * f);
			g[i] = (byte) Math.round(stops[k][1] + (stops[k + 1][1] - stops[k][1]) * f);
			b[i] = (byte) Math.round(stops[k][2] + (stops[k + 1][2] - stops[k][2]) * f);
		}
		return new LUT(r, g, b);
	}

	/* ------------------------------------------------------------ formulas */

	/** A formula of the bands, evaluated for all pixels at once (arrays). */
	interface Expr {

		double[] eval(java.util.function.Function<String, double[]> bands, int n);

		/** The first variable which is not a band, null if all are known. */
		String missing(Map<String, Integer> vars);

		/** Parses a formula: + - * / ^, comparisons, parentheses, numbers, bands, functions. */
		static Expr parse(String text) {
			Parser p = new Parser(text == null ? "" : text);
			Expr e = p.comparison();
			p.skip();
			if (p.pos < p.s.length()) {
				throw new IllegalArgumentException("Unexpected \"" + p.s.substring(p.pos) + "\" in the formula");
			}
			return e;
		}
	}

	private static final class Parser {
		final String s;
		int pos;

		Parser(String s) {
			this.s = s;
		}

		void skip() {
			while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
				pos++;
			}
		}

		boolean eat(String t) {
			skip();
			if (s.startsWith(t, pos)) {
				pos += t.length();
				return true;
			}
			return false;
		}

		Expr comparison() {
			Expr a = sum();
			for (String op : new String[] { "<=", ">=", "<", ">" }) {
				if (eat(op)) {
					Expr b = sum();
					return binary(a, b, op);
				}
			}
			return a;
		}

		Expr sum() {
			Expr a = product();
			while (true) {
				if (eat("+")) {
					a = binary(a, product(), "+");
				} else if (eat("-")) {
					a = binary(a, product(), "-");
				} else {
					return a;
				}
			}
		}

		Expr product() {
			Expr a = power();
			while (true) {
				if (eat("*")) {
					a = binary(a, power(), "*");
				} else if (eat("/")) {
					a = binary(a, power(), "/");
				} else {
					return a;
				}
			}
		}

		Expr power() {
			Expr a = unary();
			if (eat("^")) {
				return binary(a, power(), "^");
			}
			return a;
		}

		Expr unary() {
			if (eat("-")) {
				Expr a = unary();
				return binary(constant(0), a, "-");
			}
			if (eat("+")) {
				return unary();
			}
			return atom();
		}

		Expr atom() {
			skip();
			if (eat("(")) {
				Expr e = comparison();
				if (!eat(")")) {
					throw new IllegalArgumentException("A closing parenthesis is missing in the formula");
				}
				return e;
			}
			int start = pos;
			if (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
				while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
					pos++;
				}
				if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
					int save = pos++;
					if (pos < s.length() && (s.charAt(pos) == '-' || s.charAt(pos) == '+')) {
						pos++;
					}
					if (pos < s.length() && Character.isDigit(s.charAt(pos))) {
						while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
							pos++;
						}
					} else {
						pos = save;
					}
				}
				try {
					return constant(Double.parseDouble(s.substring(start, pos)));
				} catch (NumberFormatException ex) {
					throw new IllegalArgumentException("Not a number: " + s.substring(start, pos));
				}
			}
			if (pos < s.length() && Character.isLetter(s.charAt(pos))) {
				while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) {
					pos++;
				}
				String name = s.substring(start, pos).toLowerCase(Locale.ROOT);
				if (eat("(")) {
					List<Expr> args = new ArrayList<>();
					if (!eat(")")) {
						do {
							args.add(comparison());
						} while (eat(","));
						if (!eat(")")) {
							throw new IllegalArgumentException("A closing parenthesis is missing after " + name);
						}
					}
					return function(name, args);
				}
				return variable(name);
			}
			throw new IllegalArgumentException(pos < s.length() ? "Unexpected \"" + s.charAt(pos) + "\" in the formula" : "The formula is incomplete");
		}
	}

	private static Expr constant(double c) {
		return new Expr() {
			public double[] eval(java.util.function.Function<String, double[]> bands, int n) {
				double[] a = new double[n];
				java.util.Arrays.fill(a, c);
				return a;
			}

			public String missing(Map<String, Integer> vars) {
				return null;
			}
		};
	}

	private static Expr variable(String name) {
		return new Expr() {
			public double[] eval(java.util.function.Function<String, double[]> bands, int n) {
				return bands.apply(name).clone();
			}

			public String missing(Map<String, Integer> vars) {
				return vars.containsKey(name) ? null : name;
			}
		};
	}

	private static Expr binary(Expr a, Expr b, String op) {
		return new Expr() {
			public double[] eval(java.util.function.Function<String, double[]> bands, int n) {
				double[] x = a.eval(bands, n), y = b.eval(bands, n);
				for (int i = 0; i < n; i++) {
					double p = x[i], q = y[i];
					x[i] = switch (op) {
					case "+" -> p + q;
					case "-" -> p - q;
					case "*" -> p * q;
					case "/" -> q == 0 ? Double.NaN : p / q;
					case "^" -> Math.pow(p, q);
					case "<" -> Double.isNaN(p) || Double.isNaN(q) ? Double.NaN : p < q ? 1 : 0;
					case ">" -> Double.isNaN(p) || Double.isNaN(q) ? Double.NaN : p > q ? 1 : 0;
					case "<=" -> Double.isNaN(p) || Double.isNaN(q) ? Double.NaN : p <= q ? 1 : 0;
					default -> Double.isNaN(p) || Double.isNaN(q) ? Double.NaN : p >= q ? 1 : 0;
					};
				}
				return x;
			}

			public String missing(Map<String, Integer> vars) {
				String m = a.missing(vars);
				return m != null ? m : b.missing(vars);
			}
		};
	}

	private static Expr function(String name, List<Expr> args) {
		int need = name.equals("min") || name.equals("max") ? 2 : 1;
		if (!List.of("sqrt", "abs", "log", "exp", "min", "max").contains(name)) {
			throw new IllegalArgumentException("The function " + name + " is not known (sqrt, abs, log, exp, min, max)");
		}
		if (args.size() != need) {
			throw new IllegalArgumentException("The function " + name + " needs " + need + (need == 1 ? " argument" : " arguments"));
		}
		return new Expr() {
			public double[] eval(java.util.function.Function<String, double[]> bands, int n) {
				double[] x = args.get(0).eval(bands, n);
				double[] y = need == 2 ? args.get(1).eval(bands, n) : null;
				for (int i = 0; i < n; i++) {
					x[i] = switch (name) {
					case "sqrt" -> Math.sqrt(x[i]);
					case "abs" -> Math.abs(x[i]);
					case "log" -> Math.log(x[i]);
					case "exp" -> Math.exp(x[i]);
					case "min" -> Math.min(x[i], y[i]);
					default -> Math.max(x[i], y[i]);
					};
				}
				return x;
			}

			public String missing(Map<String, Integer> vars) {
				for (Expr a : args) {
					String m = a.missing(vars);
					if (m != null) {
						return m;
					}
				}
				return null;
			}
		};
	}
}
