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
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.measure.ResultsTable;

/**
 * Batch processing of the raster files of a folder (and its subfolders): drone
 * photos rectified with the position, view and lens of each photo, RPC
 * orthorectification, reprojection, format conversion, clipping to a vector
 * file, terrain products, band math and overviews. The results are written to
 * an output folder with the structure of the input folder (or next to the
 * files), in a job with progress and cancel, on several cores; a log sheet in
 * the Table view lists each file with its result.
 */
final class GeoBatch {

	static final String TITLE = "Batch Processing";

	static final int RECTIFY = 0, RPC = 1, REPROJECT = 2, CONVERT = 3, CLIP = 4, TERRAIN = 5, MATH = 6, OVERVIEWS = 7;
	static final String[] OPERATIONS = { "Rectify drone photos (position, view and lens of each photo)", "Orthorectify (RPC + DEM)",
			"Reproject (coordinate system, pixel size)", "Convert format (GeoTIFF, COG, GeoPackage, PNG, JPEG)", "Clip to a vector file (polygons)",
			"Terrain (hillshade, slope, aspect, ...)", "Band math (NDVI, formula of the bands)", "Build overviews (in place: the files are changed)" };
	private static final String[] PATTERNS = { "*.jpg;*.jpeg;*.tif;*.tiff", "*.tif;*.tiff;*.ntf;*.jp2", "*.tif;*.tiff;*.img;*.jp2;*.vrt;*.asc",
			"*.tif;*.tiff;*.img;*.jp2;*.vrt;*.asc", "*.tif;*.tiff;*.img;*.jp2;*.vrt", "*.tif;*.tiff;*.img;*.asc;*.vrt", "*.tif;*.tiff;*.img;*.jp2", "*.tif;*.tiff;*.img;*.vrt" };
	private static final String[] SUFFIXES = { "_ortho", "_ortho", "_reprojected", "", "_clip", "_hillshade", "_ndvi", "" };
	static final String UTM = "UTM (automatic zone)";
	static final String[] RESAMPLING = { "bilinear", "cubic", "lanczos", "near", "average", "mode" };
	static final String[] FORMATS = { "GeoTIFF (deflate, tiled)", "Cloud Optimized GeoTIFF (COG)", "GeoPackage", "PNG with world file", "JPEG with world file",
			"ERDAS Imagine (.img)" };
	private static final String[][] DRIVERS = { { "GTiff", ".tif" }, { "COG", ".tif" }, { "GPKG", ".gpkg" }, { "PNG", ".png" }, { "JPEG", ".jpg" }, { "HFA", ".img" } };
	static final String[] TERRAIN_PRODUCTS = { "Hillshade", "Hillshade (multidirectional)", "Slope (degrees)", "Slope (percent)", "Aspect (degrees from north)",
			"Terrain ruggedness (TRI)", "Topographic position (TPI)", "Roughness" };
	private static final String[] TERRAIN_SUFFIX = { "_hillshade", "_hillshade", "_slope", "_slope_percent", "_aspect", "_tri", "_tpi", "_roughness" };
	static final String[] OVERVIEW_RESAMPLING = { "average", "nearest" };
	static final String NDVI = "(nir - red) / (nir + red)";

	private GeoBatch() {
	}

	/** The options of a batch run (the values not used by the operation are ignored). */
	record Options(int operation, Path input, boolean subfolders, String patterns, Path output, String suffix, boolean skipExisting, int threads, String crs,
			double pixelSize, String resampling, String dem, double height, String calibration, int format, String cutline, int terrain, double zFactor, String formula,
			int overviewResampling) {
	}

	/** A file to process and its result: done, skipped, failed or cancelled; seconds; a message. */
	record Task(Path input, Path output, String status, double seconds, String message) {
	}

	/* ---------------------------------------------------------------- dialog */

	/** The dialog, then the batch as a job. */
	static void open(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, "Processes the raster files of a folder (and its subfolders) one by one, on several cores, in a job with progress and cancel."
				+ " The results go to the output folder with the structure of the input folder (empty: next to each file); the log is a sheet of the Table view.", "Start");
		int op = d.choice("Operation:", OPERATIONS, 0, null);
		int input = d.text("Input folder:", "", "The folder with the files (e.g., the photos of a flight)");
		d.button(input, "Browse...", "Chooses the input folder", t -> folder(shell, t, "Input folder"));
		int sub = d.check("Include subfolders", true, "Also the files in the subfolders (the output has the same structure)");
		int files = d.text("Files:", PATTERNS[0], "Patterns of the file names, separated by ; (e.g. *.jpg;*.tif)");
		int output = d.text("Output folder:", "", "Empty: the results are written next to the input files");
		d.button(output, "Browse...", "Chooses the output folder", t -> folder(shell, t, "Output folder"));
		int suffix = d.text("Name suffix:", SUFFIXES[0], "Added to the file names (e.g., DJI_0001_ortho.tif)");
		int skip = d.check("Skip existing results", true, "Files whose result exists are not processed again (e.g., to continue a cancelled batch)");
		int threads = d.text("Parallel files:", Integer.toString(defaultThreads()), "The number of files processed at the same time (cores)");
		int crs = d.text("Coordinate system:", UTM, UTM + " (from the position of each file), or an EPSG code, WKT or PROJ");
		int px = d.text("Pixel size:", "", "In the units of the coordinate system (e.g., 0.05 for 5 cm); empty: automatic");
		int res = d.choice("Resampling:", RESAMPLING, 0, "near or mode for classes");
		int dem = d.file("Terrain model (DEM):", "Rectification: an elevation model in metres (the altitude of the photos above the same datum); empty: flat ground");
		int height = d.text("Height above ground:", "", "Drone photos without a DEM: used if a photo has no relative altitude (XMP); RPC: the terrain height without DEM");
		int cal = d.file("Lens calibration:", "Empty: the lens of each photo (DJI calibration, Lensfun, else the focal length without distortion); or an OpenCV calibration (YAML, JSON)");
		int format = d.choice("Format:", FORMATS, 0, null);
		int cut = d.file("Clip polygons:", "A vector file with polygons (GeoPackage, Shapefile, GeoJSON, ...): the rasters are clipped to them");
		int terrain = d.choice("Terrain product:", TERRAIN_PRODUCTS, 0, null);
		int z = d.text("Vertical exaggeration:", "1", "Hillshade: the z factor");
		int formula = d.text("Formula:", NDVI, "Bands as b1, b2, ... or by name (red, green, blue, nir, ... from the band descriptions; 3 or 4 bands: red, green, blue, nir)");
		int ovr = d.choice("Overview resampling:", OVERVIEW_RESAMPLING, 0, "nearest for classes");
		int[] last = { -1 };
		d.onChange(x -> {
			/* The values while the dialog is open */
			int o = Math.max(0, java.util.Arrays.asList(OPERATIONS).indexOf(x.live(op)));
			if (o != last[0]) {
				/* The defaults of the operation */
				if (last[0] >= 0) {
					x.set(files, PATTERNS[o]);
					x.set(suffix, o == TERRAIN ? TERRAIN_SUFFIX[Math.max(0, java.util.Arrays.asList(TERRAIN_PRODUCTS).indexOf(x.live(terrain)))] : SUFFIXES[o]);
				}
				last[0] = o;
			}
			x.enable(crs, o == RECTIFY || o == RPC || o == REPROJECT);
			x.enable(px, o == RECTIFY || o == RPC || o == REPROJECT);
			x.enable(res, o == RECTIFY || o == RPC || o == REPROJECT || o == CLIP);
			x.enable(dem, o == RECTIFY || o == RPC);
			x.enable(height, o == RECTIFY || o == RPC);
			x.enable(cal, o == RECTIFY);
			x.enable(format, o == CONVERT);
			x.enable(cut, o == CLIP);
			x.enable(terrain, o == TERRAIN);
			x.enable(z, o == TERRAIN);
			x.enable(formula, o == MATH);
			x.enable(ovr, o == OVERVIEWS);
			x.enable(output, o != OVERVIEWS);
			x.enable(suffix, o != OVERVIEWS);
			x.enable(skip, true);
			String in = x.live(input).trim();
			if (in.isEmpty()) {
				x.setStatus("Please choose the input folder.");
			} else if (!Files.isDirectory(Path.of(in))) {
				x.setStatus("The input folder does not exist.");
			} else {
				int n = list(Path.of(in), Boolean.parseBoolean(x.live(sub)), x.live(files), null, "").size();
				x.setStatus(n + " file(s) found" + (o == OVERVIEWS ? " (their overviews are built in the files)" : ""));
			}
		});
		if (d.open() != Window.OK) {
			return;
		}
		String in = d.get(input).trim(), out = d.get(output).trim();
		if (in.isEmpty() || !Files.isDirectory(Path.of(in))) {
			GeoAnalysis.info(shell, TITLE, "Please choose an existing input folder.");
			return;
		}
		Options o;
		try {
			int t = (int) d.number(threads, defaultThreads());
			o = new Options(d.index(op), Path.of(in), d.bool(sub), d.get(files), out.isEmpty() || d.index(op) == OVERVIEWS ? null : Path.of(out), d.get(suffix).trim(),
					d.bool(skip), Math.max(1, Math.min(64, t)), d.get(crs).trim(), d.number(px, Double.NaN), d.get(res), d.get(dem).trim(), d.number(height, Double.NaN),
					d.get(cal).trim(), d.index(format), d.get(cut).trim(), d.index(terrain), d.number(z, 1), d.get(formula).trim(), d.index(ovr));
			check(o);
		} catch (IllegalArgumentException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
			return;
		}
		start(shell, o);
	}

	private static String folder(Shell shell, String current, String title) {
		DirectoryDialog dd = new DirectoryDialog(shell, SWT.OPEN);
		dd.setText(title);
		if (!current.isBlank() && Files.isDirectory(Path.of(current.trim()))) {
			dd.setFilterPath(current.trim());
		}
		return dd.open();
	}

	static int defaultThreads() {
		return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
	}

	/** Checks the options before the batch (a message for the user). */
	static void check(Options o) {
		if (o.operation == CLIP && (o.cutline.isEmpty() || !Files.isRegularFile(Path.of(o.cutline)))) {
			throw new IllegalArgumentException("Please choose the vector file with the clip polygons.");
		}
		if ((o.operation == RECTIFY || o.operation == RPC) && !o.dem.isEmpty() && !Files.isRegularFile(Path.of(o.dem))) {
			throw new IllegalArgumentException("The terrain model does not exist: " + o.dem);
		}
		if (o.operation == RECTIFY && !o.calibration.isEmpty() && !Files.isRegularFile(Path.of(o.calibration))) {
			throw new IllegalArgumentException("The lens calibration does not exist: " + o.calibration);
		}
		if (o.operation == MATH) {
			GeoBands.Expr.parse(o.formula);
		}
		if ((o.operation == RECTIFY || o.operation == RPC || o.operation == REPROJECT) && !o.crs.isEmpty() && !UTM.equals(o.crs)) {
			try (SpatialReference s = SpatialReference.fromUserInput(o.crs)) {
				s.name();
			} catch (GdalException e) {
				throw new IllegalArgumentException("Unknown coordinate system: " + o.crs);
			}
		}
		if (o.operation != OVERVIEWS && o.output == null && o.suffix.isEmpty() && !(o.operation == CONVERT && !DRIVERS[o.format][1].equals(".tif"))) {
			throw new IllegalArgumentException("Without an output folder the results need a name suffix (they would replace the input files).");
		}
		if (o.output != null && o.output.toAbsolutePath().normalize().equals(o.input.toAbsolutePath().normalize()) && o.suffix.isEmpty()) {
			throw new IllegalArgumentException("The output folder is the input folder: please add a name suffix.");
		}
	}

	/* ---------------------------------------------------------------- files */

	/**
	 * The files of the folder matching the patterns (sorted; not in the output
	 * folder and not results of an earlier run, i.e. names ending with the suffix).
	 */
	static List<Path> list(Path dir, boolean subfolders, String patterns, Path output, String suffix) {
		List<PathMatcher> ms = new ArrayList<>();
		for (String p : patterns.split("[;,]")) {
			if (!p.isBlank()) {
				ms.add(FileSystems.getDefault().getPathMatcher("glob:" + p.trim().toLowerCase(Locale.ROOT)));
			}
		}
		Path out = output == null ? null : output.toAbsolutePath().normalize();
		List<Path> l = new ArrayList<>();
		try (Stream<Path> s = subfolders ? Files.walk(dir) : Files.list(dir)) {
			s.filter(Files::isRegularFile).forEach(f -> {
				Path name = Path.of(f.getFileName().toString().toLowerCase(Locale.ROOT));
				if (f.getFileName().toString().startsWith(".") || ms.stream().noneMatch(m -> m.matches(name))) {
					return;
				}
				if (out != null && f.toAbsolutePath().normalize().startsWith(out)) {
					return;
				}
				if (!suffix.isEmpty() && stem(f).endsWith(suffix)) {
					return;
				}
				l.add(f);
			});
		} catch (IOException | java.io.UncheckedIOException e) {
			return l;
		}
		Collections.sort(l);
		return l;
	}

	static String stem(Path f) {
		return f.getFileName().toString().replaceFirst("\\.[^.]+$", "");
	}

	/** The result file of an input: in the output folder (same subfolder) or next to it. */
	static Path outputOf(Options o, Path in) {
		if (o.operation == OVERVIEWS) {
			return in;
		}
		Path dir = in.getParent();
		if (o.output != null) {
			Path rel = o.input.toAbsolutePath().normalize().relativize(in.toAbsolutePath().normalize().getParent());
			dir = o.output.resolve(rel.toString());
		}
		String ext = o.operation == CONVERT ? DRIVERS[o.format][1] : ".tif";
		return dir.resolve(stem(in) + o.suffix + ext);
	}

	/* ---------------------------------------------------------------- run */

	private static void start(Shell shell, Options o) {
		List<Path> files = list(o.input, o.subfolders, o.patterns, o.output, o.suffix);
		if (files.isEmpty()) {
			GeoAnalysis.info(shell, TITLE, "No files matching " + o.patterns + " in " + o.input + (o.subfolders ? " and its subfolders" : "") + ".");
			return;
		}
		String name = OPERATIONS[o.operation].replaceFirst(" \\(.*", "");
		Job job = new Job(TITLE + ": " + name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask(name + " (" + files.size() + " files)", files.size());
				long t0 = System.nanoTime();
				List<Task> tasks = runAll(o, files, monitor::isCanceled, done -> {
					monitor.worked(1);
					monitor.subTask(done + " of " + files.size() + " files");
				});
				monitor.done();
				double s = (System.nanoTime() - t0) / 1e9;
				Display.getDefault().asyncExec(() -> report(o, name, tasks, s));
				return monitor.isCanceled() ? Status.CANCEL_STATUS : Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/**
	 * Processes the files on o.threads threads; cancelled() stops the remaining
	 * files, progress gets the number of finished files.
	 */
	static List<Task> runAll(Options o, List<Path> files, BooleanSupplier cancelled, IntConsumer progress) {
		Task[] result = new Task[files.size()];
		AtomicInteger done = new AtomicInteger();
		AtomicBoolean stop = new AtomicBoolean();
		ExecutorService ex = Executors.newFixedThreadPool(Math.max(1, Math.min(o.threads, files.size())));
		try {
			List<Future<?>> fs = new ArrayList<>();
			for (int i = 0; i < files.size(); i++) {
				int idx = i;
				fs.add(ex.submit(() -> {
					Path in = files.get(idx), out = outputOf(o, in);
					if (stop.get() || cancelled.getAsBoolean()) {
						stop.set(true);
						result[idx] = new Task(in, out, "cancelled", 0, "");
						return;
					}
					long t = System.nanoTime();
					try {
						if (o.skipExisting && exists(o, in, out)) {
							result[idx] = new Task(in, out, "skipped", 0, "the result exists");
						} else {
							String msg = process(o, in, out);
							result[idx] = new Task(in, out, "done", (System.nanoTime() - t) / 1e9, msg);
						}
					} catch (Exception | LinkageError e) {
						String msg = e.getMessage() == null ? e.toString() : e.getMessage();
						/* GDAL repeats the path of the result */
						msg = msg.replace(out.toString() + ": ", "").replace(out.toString(), out.getFileName().toString());
						result[idx] = new Task(in, out, "failed", (System.nanoTime() - t) / 1e9, msg);
					}
					progress.accept(done.incrementAndGet());
				}));
			}
			for (Future<?> f : fs) {
				try {
					f.get();
				} catch (Exception e) {
					/* Reported in the task */
				}
			}
		} finally {
			ex.shutdownNow();
		}
		List<Task> l = new ArrayList<>();
		for (int i = 0; i < result.length; i++) {
			l.add(result[i] != null ? result[i] : new Task(files.get(i), outputOf(o, files.get(i)), "cancelled", 0, ""));
		}
		return l;
	}

	private static boolean exists(Options o, Path in, Path out) {
		if (o.operation != OVERVIEWS) {
			return Files.isRegularFile(out);
		}
		try (GdalDataset ds = Gdal.open(in.toString())) {
			return ds.bandCount() > 0 && ds.band(1).overviewCount() > 0;
		}
	}

	/** Processes one file; returns a short message for the log. */
	static String process(Options o, Path in, Path out) throws IOException {
		if (out != in) {
			Files.createDirectories(out.getParent());
			Files.deleteIfExists(out);
		}
		return switch (o.operation) {
		case RECTIFY -> rectify(o, in, out);
		case RPC -> rpc(o, in, out);
		case REPROJECT -> reproject(o, in, out);
		case CONVERT -> convert(o, in, out);
		case CLIP -> clip(o, in, out);
		case TERRAIN -> terrain(o, in, out);
		case MATH -> math(o, in, out);
		case OVERVIEWS -> overviews(o, in);
		default -> throw new IllegalArgumentException("Unknown operation");
		};
	}

	/* A drone photo: position, view (gimbal) and lens of its metadata */
	private static String rectify(Options o, Path in, Path out) throws IOException {
		Map<String, String> m = CameraModel.readMetadata(in);
		int w = Integer.parseInt(m.get("width")), h = Integer.parseInt(m.get("height"));
		if (!m.containsKey("lat") || !m.containsKey("lon")) {
			throw new GdalException("no GPS position in the photo");
		}
		double lon = Double.parseDouble(m.get("lon")), lat = Double.parseDouble(m.get("lat"));
		if (!m.containsKey("yaw")) {
			throw new GdalException("no view direction (yaw) in the photo (XMP of the drone)");
		}
		double yaw = Double.parseDouble(m.get("yaw")), pitch = Double.parseDouble(m.getOrDefault("pitch", "-90")), roll = Double.parseDouble(m.getOrDefault("roll", "0"));
		if (pitch > -15) {
			throw new GdalException("the camera looks nearly horizontally (pitch " + pitch + "°)");
		}
		double z;
		if (!o.dem.isEmpty()) {
			String a = m.containsKey("absoluteAltitude") ? m.get("absoluteAltitude") : m.get("gpsAltitude");
			if (a == null) {
				throw new GdalException("no altitude in the photo for the terrain model");
			}
			z = Double.parseDouble(a);
		} else if (m.containsKey("relativeAltitude")) {
			z = Double.parseDouble(m.get("relativeAltitude"));
		} else if (!Double.isNaN(o.height)) {
			z = o.height;
		} else {
			throw new GdalException("no height above ground (no relative altitude in the photo: enter the height)");
		}
		String lensNote;
		CameraModel.Lens lens;
		boolean dewarped = "1".equals(m.get("dewarped"));
		if (!o.calibration.isEmpty()) {
			lens = CameraModel.readCalibration(Path.of(o.calibration), w, h).lens();
			lensNote = "calibration file";
		} else if (m.containsKey("fx") && !dewarped) {
			lens = new CameraModel.Lens(d(m, "fx"), d(m, "fy"), d(m, "cx"), d(m, "cy"), d(m, "k1"), d(m, "k2"), d(m, "k3"), d(m, "p1"), d(m, "p2"));
			lensNote = "lens calibration of the photo";
		} else if (!dewarped && LensfunDialog.automatic(m) instanceof Object[] auto) {
			lens = (CameraModel.Lens) auto[0];
			lensNote = "Lensfun " + auto[1];
		} else if (m.containsKey("focal35")) {
			double f = Double.parseDouble(m.get("focal35")) * Math.hypot(w, h) / 43.267;
			lens = new CameraModel.Lens(f, f, w / 2.0, h / 2.0, 0, 0, 0, 0, 0);
			lensNote = "focal length" + (dewarped ? " (photo without distortion)" : ", no distortion");
		} else {
			throw new GdalException("no focal length in the photo (choose a lens calibration)");
		}
		String srs = o.crs.isEmpty() || UTM.equals(o.crs) ? OrthoDialog.utm(lon, lat) : o.crs;
		Path dir = Files.createTempDirectory("batchrect");
		try {
			CameraDialog.Result r = CameraDialog.rectify(in.toString(), w, h, lens, lon, lat, z, yaw, pitch, roll, o.dem, srs, o.pixelSize, o.resampling, out, dir);
			return String.format(Locale.ROOT, "%s, %.3g m, %s, %s", shortCrs(srs), r.pixelSize(), lensNote, o.dem.isEmpty() ? "flat ground " + num(z) + " m below" : "DEM");
		} finally {
			delete(dir);
		}
	}

	private static double d(Map<String, String> m, String k) {
		return Double.parseDouble(m.getOrDefault(k, "0"));
	}

	private static String rpc(Options o, Path in, Path out) {
		String srs = o.crs;
		Map<String, String> rpc;
		try (GdalDataset ds = Gdal.open(in.toString())) {
			rpc = ds.metadata("RPC");
		}
		if (rpc == null || rpc.isEmpty()) {
			throw new GdalException("no RPC in the file (or a .RPB / _RPC.TXT next to it)");
		}
		if (srs.isEmpty() || UTM.equals(srs)) {
			srs = OrthoDialog.utm(Double.parseDouble(rpc.get("LONG_OFF").trim()), Double.parseDouble(rpc.get("LAT_OFF").trim()));
		}
		List<String> opts = new ArrayList<>(List.of("-overwrite", "-rpc", "-t_srs", srs, "-r", o.resampling, "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
		if (!o.dem.isEmpty()) {
			opts.addAll(List.of("-to", "RPC_DEM=" + o.dem, "-to", "RPC_DEMINTERPOLATION=BILINEAR"));
		} else if (!Double.isNaN(o.height)) {
			opts.addAll(List.of("-to", "RPC_HEIGHT=" + o.height));
		}
		size(opts, o.pixelSize);
		Gdal.warp(in.toString(), out.toString(), opts.toArray(String[]::new));
		return shortCrs(srs) + (o.dem.isEmpty() ? "" : ", DEM");
	}

	private static String reproject(Options o, Path in, Path out) {
		String srs = o.crs;
		List<String> opts = new ArrayList<>(List.of("-overwrite", "-r", o.resampling, "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
		try (GdalDataset ds = Gdal.open(in.toString())) {
			if (ds.projection().isBlank()) {
				throw new GdalException("the file has no coordinate system");
			}
			if (srs.isEmpty() || UTM.equals(srs)) {
				double[] c = ds.pixelToWorld(ds.width() / 2.0, ds.height() / 2.0);
				try (SpatialReference s = ds.spatialReference()) {
					srs = GeoConvert.utmAt(s, c[0], c[1]);
				}
			}
			noData(ds, opts);
		}
		opts.addAll(List.of("-t_srs", srs));
		size(opts, o.pixelSize);
		Gdal.warp(in.toString(), out.toString(), opts.toArray(String[]::new));
		return shortCrs(srs);
	}

	/* Floating point rasters without no data: NaN outside (else the source no data is kept) */
	private static void noData(GdalDataset ds, List<String> opts) {
		if (ds.bandCount() == 0) {
			return;
		}
		GdalBand b = ds.band(1);
		if (b.noData() == null && (b.dataType() == GdalDataType.FLOAT32 || b.dataType() == GdalDataType.FLOAT64)) {
			opts.addAll(List.of("-dstnodata", "nan"));
		}
	}

	private static String convert(Options o, Path in, Path out) {
		String driver = DRIVERS[o.format][0];
		List<String> opts = new ArrayList<>(List.of("-of", driver));
		switch (driver) {
		case "GTiff" -> opts.addAll(List.of("-co", "COMPRESS=DEFLATE", "-co", "TILED=YES", "-co", "BIGTIFF=IF_SAFER"));
		case "COG" -> opts.addAll(List.of("-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
		case "PNG" -> opts.addAll(List.of("-co", "WORLDFILE=YES"));
		case "JPEG" -> opts.addAll(List.of("-co", "WORLDFILE=YES", "-co", "QUALITY=90"));
		default -> {
		}
		}
		String note = DRIVERS[o.format][0];
		if (driver.equals("PNG") || driver.equals("JPEG")) {
			try (GdalDataset ds = Gdal.open(in.toString())) {
				GdalDataType t = ds.bandCount() > 0 ? ds.band(1).dataType() : GdalDataType.BYTE;
				if (t != GdalDataType.BYTE && !(driver.equals("PNG") && t == GdalDataType.UINT16)) {
					/* 8-bit: the range of the values scaled to 0-255 */
					opts.addAll(List.of("-ot", "Byte", "-scale"));
					note += ", scaled to 8-bit";
				}
				if (driver.equals("JPEG") && ds.bandCount() == 2 || ds.bandCount() > 4 && driver.equals("PNG") || ds.bandCount() > 3 && driver.equals("JPEG")) {
					opts.addAll(List.of("-b", "1"));
					if (ds.bandCount() >= 3) {
						opts.addAll(List.of("-b", "2", "-b", "3"));
					}
					note += ", bands 1-" + (ds.bandCount() >= 3 ? 3 : 1);
				}
			}
		}
		Gdal.translate(in.toString(), out.toString(), opts.toArray(String[]::new));
		return note;
	}

	private static String clip(Options o, Path in, Path out) {
		List<String> opts = new ArrayList<>(List.of("-overwrite", "-cutline", o.cutline, "-crop_to_cutline", "-r", o.resampling, "-co", "COMPRESS=DEFLATE", "-co",
				"BIGTIFF=IF_SAFER"));
		try (GdalDataset ds = Gdal.open(in.toString())) {
			if (!overlaps(ds, o.cutline)) {
				throw new GdalException("the raster is outside of the clip polygons");
			}
			noData(ds, opts);
			if (!opts.contains("-dstnodata") && ds.bandCount() > 0 && ds.band(1).noData() == null) {
				/* Integer rasters without no data: 0 outside of the polygons */
				opts.addAll(List.of("-dstnodata", "0"));
			}
		}
		Gdal.warp(in.toString(), out.toString(), opts.toArray(String[]::new));
		return "clipped to " + Path.of(o.cutline).getFileName();
	}

	/* True if the extent of the raster and of the polygons intersect (true if unknown) */
	static boolean overlaps(GdalDataset ds, String vector) {
		double[] b = ds.bounds();
		if (b == null || ds.projection().isBlank()) {
			return true;
		}
		try (GdalDataset v = Gdal.open(vector); SpatialReference rs = ds.spatialReference()) {
			for (int i = 0; i < v.layerCount(); i++) {
				var layer = v.layer(i);
				double[] e = layer.extent();
				if (e == null) {
					return true;
				}
				try (SpatialReference vs = layer.spatialReference()) {
					if (vs == null) {
						return true;
					}
					/* The corners and edge midpoints of the raster in the system of the polygons */
					double[] xs = { b[0], b[2], b[0], b[2], (b[0] + b[2]) / 2, (b[0] + b[2]) / 2, b[0], b[2] };
					double[] ys = { b[1], b[1], b[3], b[3], b[1], b[3], (b[1] + b[3]) / 2, (b[1] + b[3]) / 2 };
					try (com.eco.bio7.gdal.CoordinateTransform t = rs.transformTo(vs)) {
						t.transform(xs, ys);
					}
					double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
					for (int k = 0; k < xs.length; k++) {
						if (Double.isFinite(xs[k]) && Double.isFinite(ys[k])) {
							minX = Math.min(minX, xs[k]);
							maxX = Math.max(maxX, xs[k]);
							minY = Math.min(minY, ys[k]);
							maxY = Math.max(maxY, ys[k]);
						}
					}
					if (minX <= e[2] && maxX >= e[0] && minY <= e[3] && maxY >= e[1]) {
						return true;
					}
				}
			}
			return false;
		} catch (GdalException e) {
			return true;
		}
	}

	private static String terrain(Options o, Path in, Path out) {
		String processing = switch (o.terrain) {
		case 0, 1 -> "hillshade";
		case 2, 3 -> "slope";
		case 4 -> "aspect";
		case 5 -> "TRI";
		case 6 -> "TPI";
		default -> "roughness";
		};
		List<String> opts = new ArrayList<>(List.of("-compute_edges", "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
		if (o.terrain == 1) {
			opts.add("-multidirectional");
		}
		if (o.terrain == 3) {
			opts.add("-p");
		}
		if (o.terrain <= 1 && o.zFactor != 1) {
			opts.addAll(List.of("-z", Double.toString(o.zFactor)));
		}
		boolean geographic = false;
		try (GdalDataset ds = Gdal.open(in.toString()); SpatialReference s = ds.spatialReference()) {
			geographic = s != null && s.isGeographic();
		}
		if (geographic && o.terrain <= 3) {
			/* Degrees with heights in metres */
			opts.addAll(List.of("-s", "111120"));
		}
		Gdal.dem(in.toString(), out.toString(), processing, opts.toArray(String[]::new));
		return TERRAIN_PRODUCTS[o.terrain] + (geographic ? ", degrees scaled to metres" : "");
	}

	private static String math(Options o, Path in, Path out) throws IOException {
		GeoBands.Expr e = GeoBands.Expr.parse(o.formula);
		Map<String, Integer> vars = variables(in);
		String missing = e.missing(vars);
		if (missing != null) {
			throw new GdalException("the band " + missing + " is not in the file (bands: " + String.join(", ", vars.keySet()) + ")");
		}
		GeoBands.computeFile(in, e, vars, out, o.formula, false, p -> true);
		return o.formula;
	}

	/** The bands of a file as variables: b1, b2, ... and names (descriptions, else red, green, blue, nir of 3 or 4 bands). */
	static Map<String, Integer> variables(Path file) {
		Map<String, Integer> v = new LinkedHashMap<>();
		String[] names = { "coastal", "blue", "green", "red", "nir", "nir2", "swir1", "swir2", "thermal", "rededge1", "rededge2", "rededge3", "pan", "rededge" };
		try (GdalDataset ds = Gdal.open(file.toString())) {
			int n = ds.bandCount();
			for (int i = 1; i <= n; i++) {
				v.put("b" + i, i);
			}
			for (int i = 1; i <= n; i++) {
				String desc = ds.band(i).description();
				String ci = ds.band(i).colorInterpretation();
				String l = ((desc == null ? "" : desc) + " " + (ci == null ? "" : ci)).toLowerCase(Locale.ROOT).replace("near-infrared", "nir").replace("near infrared", "nir");
				for (String nm : names) {
					if (!v.containsKey(nm) && Pattern.compile("(^|[^a-z0-9])" + nm + "([^a-z0-9]|$)").matcher(l).find()) {
						v.put(nm, i);
					}
				}
				/* Sentinel-2 band names (B02 blue, B04 red, B08 nir, ...) */
				java.util.regex.Matcher s2 = Pattern.compile("(?i)(?:^|[^a-z0-9])b(0?[1-9]|1[0-2]|8a)(?:[^a-z0-9]|$)").matcher(desc == null ? "" : desc);
				if (s2.find()) {
					String b = s2.group(1).toUpperCase(Locale.ROOT);
					String nm = switch (b.length() == 1 ? "0" + b : b) {
					case "01" -> "coastal";
					case "02" -> "blue";
					case "03" -> "green";
					case "04" -> "red";
					case "05" -> "rededge1";
					case "06" -> "rededge2";
					case "07" -> "rededge3";
					case "08" -> "nir";
					case "8A" -> "nir2";
					case "11" -> "swir1";
					case "12" -> "swir2";
					default -> null;
					};
					if (nm != null) {
						v.putIfAbsent(nm, i);
					}
				}
			}
			if ((n == 3 || n == 4) && !v.containsKey("red")) {
				v.put("red", 1);
				v.put("green", 2);
				v.put("blue", 3);
			}
			if (n == 4 && !v.containsKey("nir")) {
				v.put("nir", 4);
			}
		}
		return v;
	}

	private static String overviews(Options o, Path in) {
		try (GdalDataset ds = Gdal.openForUpdate(in.toString())) {
			int[] f = GeoOverviews.factors(ds.width(), ds.height());
			ds.buildOverviews(OVERVIEW_RESAMPLING[o.overviewResampling].equals("nearest") ? "NEAREST" : "AVERAGE", f, p -> true);
			return f.length + " levels";
		}
	}

	private static void size(List<String> opts, double px) {
		if (!Double.isNaN(px) && px > 0) {
			opts.addAll(List.of("-tr", Double.toString(px), Double.toString(px)));
		}
	}

	private static String shortCrs(String srs) {
		if (srs.startsWith("EPSG:")) {
			return srs;
		}
		try (SpatialReference s = SpatialReference.fromUserInput(srs)) {
			return s.authority() != null ? s.authority() : s.name();
		} catch (GdalException e) {
			return "custom";
		}
	}

	private static String num(double v) {
		return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.1f", v);
	}

	private static void delete(Path dir) {
		try (Stream<Path> s = Files.list(dir)) {
			for (Path p : s.toList()) {
				Files.deleteIfExists(p);
			}
			Files.deleteIfExists(dir);
		} catch (IOException e) {
			/* A temporary folder */
		}
	}

	/* ---------------------------------------------------------------- log */

	/** The log as a sheet of the Table view and a summary line (UI thread). */
	private static void report(Options o, String name, List<Task> tasks, double seconds) {
		ResultsTable rt = new ResultsTable();
		Path base = o.input.toAbsolutePath().normalize();
		for (Task t : tasks) {
			rt.incrementCounter();
			rt.addValue("File", base.relativize(t.input.toAbsolutePath().normalize()).toString());
			/* Relative to the output folder (or the input folder): the columns stay readable */
			Path ob = o.output != null ? o.output.toAbsolutePath().normalize() : base;
			Path op = t.output.toAbsolutePath().normalize();
			rt.addValue("Result", op.startsWith(ob) ? ob.relativize(op).toString() : op.toString());
			rt.addValue("Status", t.status);
			rt.addValue("Seconds", String.format(Locale.ROOT, "%.2f", t.seconds));
			rt.addValue("Message", t.message == null ? "" : t.message);
		}
		GeoTable.show(rt, "Batch: " + name);
		long ok = tasks.stream().filter(t -> t.status.equals("done")).count(), failed = tasks.stream().filter(t -> t.status.equals("failed")).count(),
				skipped = tasks.stream().filter(t -> t.status.equals("skipped")).count(), cancelled = tasks.stream().filter(t -> t.status.equals("cancelled")).count();
		System.out.println(String.format(Locale.ROOT, "%s %s: %d done, %d failed, %d skipped%s (%.1f s) in %s", TITLE, name, ok, failed, skipped,
				cancelled > 0 ? ", " + cancelled + " cancelled" : "", seconds, o.output != null ? o.output : o.input));
	}
}
