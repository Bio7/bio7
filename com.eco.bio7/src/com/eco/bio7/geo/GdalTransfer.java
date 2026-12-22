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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.pybridge.PythonConvert;
import com.eco.bio7.pybridge.PythonUtil;
import com.eco.bio7.pyffm.PyValue;
import com.eco.bio7.rbridge.RUtil;

import ij.ImagePlus;
import ij.gui.ImageRoi;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * A georeferenced ImageJ image with its ROIs (and the image overlays of the
 * ROIs) to R and Python, the ROIs as layers in map coordinates (a layer for each
 * ROI group, see {@link GdalExport}).
 * <ul>
 * <li>R (package terra; written with GDAL to a temporary folder):
 * <code>geo_image</code> (SpatRaster), <code>geo_rois</code> (a named list of
 * SpatVector), <code>geo_overlays</code> (a named list of RGBA
 * SpatRaster).</li>
 * <li>Python: <code>geo_image</code> (numpy array), <code>geo_transform</code>
 * (the geotransform of GDAL), <code>geo_crs</code> (WKT), <code>geo_rois</code>
 * (a dict of GeoDataFrames with geopandas, else of GeoJSON dicts),
 * <code>geo_overlays</code> (a dict: image, transform, opacity),
 * <code>geo_files</code> (the image as GeoTIFF and the ROIs as GeoPackage, e.g.
 * for rasterio).</li>
 * </ul>
 */
public final class GdalTransfer {

	private GdalTransfer() {
	}

	/** To R (package terra). @return a description of the variables */
	public static String toR(ImagePlus imp, Roi[] rois) throws Exception {
		String[] code = rCode(imp, rois, tempDir());
		RUtil.exec(code[0]);
		return code[1];
	}

	/* The R code (reads the files written to the folder) and the description */
	static String[] rCode(ImagePlus imp, Roi[] rois, Path dir) throws IOException {
		Path image = dir.resolve("image.tif");
		GdalImageJ.exportGeoTiff(imp, image);
		Path vectors = dir.resolve("rois.gpkg");
		GdalExport.Result r = GdalExport.export(imp, rois, vectors, GdalExport.Format.GEOPACKAGE, true, false, false);
		/* The overlays as GeoTIFF (RGBA) */
		GdalExport.Result o = GdalExport.export(imp, images(rois), dir.resolve("overlays"), GdalExport.Format.SHAPEFILE, true, false, true);
		StringBuilder s = new StringBuilder();
		s.append("if (!requireNamespace(\"terra\", quietly = TRUE)) stop(\"Please install the R package terra: install.packages(\\\"terra\\\")\")\n");
		s.append("geo_image <- terra::rast(").append(rString(image)).append(")\n");
		s.append("geo_rois <- list(");
		int i = 0;
		for (String l : r.vectorLayers().keySet()) {
			s.append(i++ > 0 ? ", " : "").append(rString(l)).append(" = terra::vect(").append(rString(vectors)).append(", layer = ").append(rString(l))
					.append(")");
		}
		s.append(")\ngeo_overlays <- list(");
		i = 0;
		for (Path f : o.files()) {
			s.append(i > 0 ? ", " : "").append(rString(o.rasterLayers().get(i))).append(" = terra::rast(").append(rString(f)).append(")");
			i++;
		}
		s.append(")\n");
		warn(r);
		return new String[] { s.toString(), "R: geo_image (SpatRaster), geo_rois (" + count(r.vectorLayers().size(), "SpatVector") + "), geo_overlays ("
				+ count(o.rasterLayers().size(), "SpatRaster") + ")" };
	}

	/** To Python (numpy; geopandas if installed). @return a description of the variables */
	public static String toPython(ImagePlus imp, Roi[] rois) throws Exception {
		PythonUtil.imageToPython("geo_image", imp);
		Roi[] overlays = images(rois);
		for (int i = 0; i < overlays.length; i++) {
			PythonUtil.imageToPython("_geo_overlay_" + i, new ImagePlus("overlay", ((ImageRoi) overlays[i]).getProcessor().convertToRGB()));
		}
		String[] code = pythonCode(imp, rois, tempDir());
		PythonUtil.exec(code[0]);
		return code[1];
	}

	/*
	 * The Python code (geo_image and the overlays _geo_overlay_0, ... as arrays
	 * already assigned) and the description
	 */
	static String[] pythonCode(ImagePlus imp, Roi[] rois, Path dir) throws IOException {
		double[] gt = GdalExport.geoTransform(imp);
		/* The files (for rasterio, other tools), the layers as GeoJSON to read them also without geopandas */
		Path image = dir.resolve("image.tif");
		GdalImageJ.exportGeoTiff(imp, image);
		Path gpkg = dir.resolve("rois.gpkg");
		GdalExport.Result r = GdalExport.export(imp, rois, gpkg, GdalExport.Format.GEOPACKAGE, true, false, false);
		GdalExport.Result json = GdalExport.export(imp, rois, dir.resolve("rois.geojson"), GdalExport.Format.GEOJSON, true, false, false);

		List<ImageRoi> overlays = new ArrayList<ImageRoi>();
		for (Roi roi : images(rois)) {
			overlays.add((ImageRoi) roi);
		}
		StringBuilder s = new StringBuilder();
		s.append("import json as _json\n");
		s.append("try:\n    import geopandas as _gpd\nexcept ImportError:\n    _gpd = None\n");
		s.append("def _geo_read(p):\n    if _gpd is not None:\n        return _gpd.read_file(p)\n");
		s.append("    with open(p, encoding='utf-8') as f:\n        return _json.load(f)\n");
		s.append("geo_transform = ").append(tuple(gt)).append('\n');
		String wkt = GdalExport.projection(imp);
		s.append("geo_crs = ").append(wkt == null ? "None" : pyString(wkt)).append('\n');
		s.append("geo_rois = {");
		Iterator<Path> files = json.files().iterator();
		int i = 0;
		for (String l : json.vectorLayers().keySet()) {
			s.append(i++ > 0 ? ", " : "").append(pyString(l)).append(": _geo_read(").append(pyString(files.next())).append(")");
		}
		s.append("}\ngeo_overlays = {");
		java.util.Set<String> names = new java.util.LinkedHashSet<String>();
		for (i = 0; i < overlays.size(); i++) {
			ImageRoi ir = overlays.get(i);
			String name = GdalExport.layerName(ir.getName() != null ? ir.getName() : "overlay");
			for (int k = 2; !names.add(name); k++) {
				name = GdalExport.layerName(ir.getName() != null ? ir.getName() : "overlay") + "_" + k;
			}
			s.append(i > 0 ? ", " : "").append(pyString(name)).append(": {'image': _geo_overlay_").append(i).append(", 'transform': ")
					.append(tuple(GdalExport.overlayGeoTransform(ir, gt))).append(", 'opacity': ").append(ir.getOpacity()).append(", 'zero_transparent': ")
					.append(ir.getZeroTransparent() ? "True" : "False").append('}');
		}
		s.append("}\n");
		s.append("geo_files = {'image': ").append(pyString(image)).append(r.vectorLayers().isEmpty() ? "" : ", 'rois': " + pyString(gpkg)).append("}\n");
		for (i = 0; i < overlays.size(); i++) {
			s.append("del _geo_overlay_").append(i).append('\n');
		}
		s.append("del _json, _gpd, _geo_read\n");
		warn(r);
		return new String[] { s.toString(), "Python: geo_image (numpy), geo_transform, geo_crs, geo_rois (" + count(r.vectorLayers().size(), "layer") + "), geo_overlays ("
				+ overlays.size() + "), geo_files" };
	}

	/* ---------------- From R and Python ---------------- */

	/* The R function: the kind of an object ("raster", "vector" or "") */
	private static final String R_KIND = "function(x) if (inherits(x, c(\"SpatRaster\", \"stars\", \"RasterLayer\", \"RasterStack\", \"RasterBrick\"))) \"raster\""
			+ " else if (inherits(x, c(\"SpatVector\", \"sf\", \"sfc\"))) \"vector\""
			+ " else if (is.list(x) && !is.data.frame(x) && length(x) > 0 && !is.null(names(x)) && all(vapply(x, function(e) inherits(e, c(\"SpatVector\", \"sf\", \"sfc\")), TRUE))) \"vector\""
			+ " else \"\"";

	/**
	 * The objects of the R workspace: rasters (SpatRaster, stars, Raster*) or
	 * vectors (SpatVector, sf, sfc or a named list of them).
	 */
	public static String[] rObjects(boolean raster) throws Exception {
		String code = "local({ k <- " + R_KIND + "; n <- ls(globalenv()); as.character(n[vapply(n, function(v) k(get(v, envir = globalenv())) == "
				+ rString(raster ? "raster" : "vector") + ", TRUE)]) })";
		String[] n = RUtil.fromRStrings(code);
		return n == null ? new String[0] : n;
	}

	/**
	 * A raster of R (SpatRaster, stars, Raster*) as georeferenced ImageJ image (not
	 * shown), written as GeoTIFF and opened with GDAL.
	 */
	public static ImagePlus rasterFromR(String name) throws Exception {
		Path file = tempDir().resolve(GdalExport.layerName(name) + ".tif");
		RUtil.exec("local({ x <- get(" + rString(name) + ", envir = globalenv())\n" //
				+ "if (inherits(x, \"stars\")) {\n" //
				+ "  if (!requireNamespace(\"stars\", quietly = TRUE)) stop(\"Please install the R package stars\")\n" //
				+ "  stars::write_stars(x, " + rString(file) + ")\n" //
				+ "} else {\n" //
				+ "  if (!requireNamespace(\"terra\", quietly = TRUE)) stop(\"Please install the R package terra: install.packages(\\\"terra\\\")\")\n" //
				+ "  if (!inherits(x, \"SpatRaster\")) x <- terra::rast(x)\n" //
				+ "  terra::writeRaster(x, " + rString(file) + ", overwrite = TRUE)\n" //
				+ "}\ninvisible(NULL) })");
		ImagePlus imp = GdalImageJ.open(file);
		imp.setTitle(name);
		return imp;
	}

	/**
	 * The files (GeoPackage, a layer each) of a vector object of R: a SpatVector,
	 * sf or sfc (a layer with the name of the object) or a named list of them (a
	 * layer for each element).
	 */
	public static List<Path> vectorFilesFromR(String name) throws Exception {
		Path dir = tempDir();
		String[] files = RUtil.fromRStrings("local({ x <- get(" + rString(name) + ", envir = globalenv()); d <- " + rString(dir) + "\n" //
				+ "l <- if (inherits(x, c(\"SpatVector\", \"sf\", \"sfc\"))) setNames(list(x), " + rString(name) + ") else x\n" //
				+ "f <- character(0)\n" //
				+ "for (i in seq_along(l)) {\n" //
				+ "  n <- names(l)[i]; if (is.null(n) || !nzchar(n)) n <- paste0(" + rString(name) + ", \"_\", i)\n" //
				+ "  e <- l[[i]]; p <- file.path(d, sprintf(\"%03d.gpkg\", i))\n" //
				+ "  if (inherits(e, \"SpatVector\")) terra::writeVector(e, p, layer = n, overwrite = TRUE)\n" //
				+ "  else if (inherits(e, c(\"sf\", \"sfc\"))) sf::st_write(sf::st_as_sf(e), p, layer = n, quiet = TRUE, delete_dsn = TRUE)\n" //
				+ "  else next\n" //
				+ "  f <- c(f, p)\n" //
				+ "}\nas.character(f) })");
		List<Path> l = new ArrayList<Path>();
		if (files != null) {
			for (String f : files) {
				l.add(Path.of(f));
			}
		}
		return l;
	}

	/*
	 * The Python helpers: the kind of an object, a raster as file or array with
	 * geotransform, a vector object as files (GeoPackage with geopandas, else
	 * GeoJSON)
	 */
	private static final String PY_HELPERS = """
			def _bio7_geo_kind(v):
			    t = type(v).__name__
			    m = type(v).__module__ or ''
			    if t in ('GeoDataFrame', 'GeoSeries'):
			        return 'vector'
			    if isinstance(v, dict):
			        if v.get('type') in ('FeatureCollection', 'Feature', 'Point', 'MultiPoint', 'LineString', 'MultiLineString', 'Polygon', 'MultiPolygon', 'GeometryCollection'):
			            return 'vector'
			        if v and all(isinstance(k, str) for k in v) and all(_bio7_geo_kind(e) == 'vector' for e in v.values()):
			            return 'vector'
			        return ''
			    if m.startswith('rasterio') and hasattr(v, 'read') and hasattr(v, 'transform'):
			        return 'raster'
			    if m.startswith('xarray') and t in ('DataArray', 'Dataset'):
			        try:
			            return 'raster' if v.rio.crs is not None or v.rio.transform() is not None else ''
			        except Exception:
			            return ''
			    if t == 'ndarray' and getattr(v, 'ndim', 0) in (2, 3) and globals().get('geo_transform') is not None:
			        return 'raster'
			    return ''

			def _bio7_geo_wkt(c):
			    if c is None:
			        return ''
			    return c.to_wkt() if hasattr(c, 'to_wkt') else str(c)

			def _bio7_geo_raster(x, path):
			    import os
			    m = type(x).__module__ or ''
			    if m.startswith('xarray'):
			        x.rio.to_raster(path)
			        return {'file': path}
			    if m.startswith('rasterio'):
			        if isinstance(getattr(x, 'name', None), str) and os.path.isfile(x.name):
			            return {'file': x.name}
			        return {'array': x.read(), 'gt': tuple(x.transform.to_gdal()), 'crs': _bio7_geo_wkt(x.crs), 'nodata': x.nodata}
			    import numpy as np
			    return {'array': np.asarray(x), 'gt': tuple(globals()['geo_transform']), 'crs': _bio7_geo_wkt(globals().get('geo_crs')), 'nodata': None}

			def _bio7_geo_vectors(x, name, d, image_crs):
			    import json, os
			    layers = x if _bio7_geo_kind(x) == 'vector' and isinstance(x, dict) and 'type' not in x else {name: x}
			    files = []
			    for i, (n, e) in enumerate(layers.items()):
			        n = str(n)
			        p = os.path.join(d, '%03d' % i)
			        t = type(e).__name__
			        if t in ('GeoDataFrame', 'GeoSeries'):
			            if t == 'GeoSeries':
			                e = e.to_frame('geometry')
			            if e.crs is None and image_crs:
			                e = e.set_crs(image_crs)
			            try:
			                e.to_file(p + '.gpkg', layer=n, driver='GPKG')
			                files.append(p + '.gpkg')
			                continue
			            except Exception:
			                pass
			            g = json.loads(e.to_crs(4326).to_json() if e.crs is not None else e.to_json())
			        elif isinstance(e, dict):
			            g = dict(e)
			        else:
			            continue
			        if g.get('type') != 'FeatureCollection':
			            if g.get('type') != 'Feature':
			                g = {'type': 'Feature', 'properties': {}, 'geometry': g}
			            g = {'type': 'FeatureCollection', 'features': [g]}
			        g['name'] = n
			        with open(p + '.geojson', 'w', encoding='utf-8') as f:
			            json.dump(g, f)
			        files.append(p + '.geojson')
			    return '\\n'.join(files)
			""";

	/**
	 * The objects of the Python workspace: rasters (rioxarray, rasterio, a numpy
	 * array with geo_transform and geo_crs) or vectors (GeoDataFrame, GeoSeries,
	 * GeoJSON dicts or a dict of them).
	 */
	public static String[] pythonObjects(boolean raster) throws Exception {
		PythonUtil.exec(PY_HELPERS);
		String n = pyText("'\\n'.join(sorted(k for k, v in list(globals().items()) if not k.startswith('_') and _bio7_geo_kind(v) == "
				+ pyString(raster ? "raster" : "vector") + "))");
		return n.isEmpty() ? new String[0] : n.split("\n");
	}

	/**
	 * A raster of Python as georeferenced ImageJ image (not shown): a rioxarray
	 * object (written as GeoTIFF), a rasterio dataset (its file, else its bands) or
	 * a numpy array with the variables geo_transform (GDAL order) and geo_crs.
	 */
	public static ImagePlus rasterFromPython(String name) throws Exception {
		PythonUtil.exec(PY_HELPERS);
		Path file = tempDir().resolve(GdalExport.layerName(name) + ".tif");
		PythonUtil.exec("_bio7_geo = _bio7_geo_raster(globals()[" + pyString(name) + "], " + pyString(file) + ")");
		try {
			String f = pyText("_bio7_geo.get('file') or ''");
			ImagePlus imp;
			if (!f.isEmpty()) {
				imp = GdalImageJ.open(Path.of(f));
			} else {
				imp = PythonConvert.toImage(PythonUtil.fromPython("_bio7_geo['array']"), name);
				double[] gt = PythonUtil.fromPythonDoubles("_bio7_geo['gt']");
				String crs = pyText("_bio7_geo['crs'] or ''");
				if (!crs.isEmpty() && !crs.trim().matches("(?s)^[A-Z_]+\\[.*")) {
					/* E.g. EPSG:32632 as WKT */
					try (SpatialReference sr = SpatialReference.fromUserInput(crs)) {
						crs = sr.toWkt();
					}
				}
				Double nd = null;
				if (pyText("'' if _bio7_geo['nodata'] is None else repr(float(_bio7_geo['nodata']))").length() > 0) {
					nd = PythonUtil.fromPythonDoubles("float(_bio7_geo['nodata'])")[0];
				}
				GdalImageJ.georeference(imp, gt, crs, nd);
			}
			imp.setTitle(name);
			return imp;
		} finally {
			PythonUtil.exec("del _bio7_geo");
		}
	}

	/**
	 * The files (a layer each) of a vector object of Python: a GeoDataFrame or
	 * GeoSeries (a GeoPackage, GeoJSON without pyogrio or fiona; without
	 * coordinate system in that of the image), a GeoJSON dict (WGS84 without
	 * "crs") or a dict of them (a layer for each key).
	 *
	 * @param imageWkt the coordinate system of the image (may be null)
	 */
	public static List<Path> vectorFilesFromPython(String name, String imageWkt) throws Exception {
		PythonUtil.exec(PY_HELPERS);
		String f = pyText("_bio7_geo_vectors(globals()[" + pyString(name) + "], " + pyString(name) + ", " + pyString(tempDir()) + ", " + (imageWkt == null ? "None" : pyString(imageWkt))
				+ ")");
		List<Path> l = new ArrayList<Path>();
		for (String s : f.split("\n")) {
			if (!s.isBlank()) {
				l.add(Path.of(s));
			}
		}
		return l;
	}

	/**
	 * Adds the vector layers of R or Python as ROIs of a georeferenced image (a
	 * ROI group for each layer, see {@link GdalImageJ#addVectorRois}); to call in
	 * the UI thread (the ROI Manager).
	 *
	 * @return the number of ROIs
	 */
	public static int addVectorRois(List<Path> files, ImagePlus imp, RoiManager manager) {
		int n = 0;
		for (Path f : files) {
			n += GdalImageJ.addVectorRois(f, imp, manager);
		}
		return n;
	}

	/* The string value of a Python expression */
	private static String pyText(String expression) throws Exception {
		PyValue v = PythonUtil.eval(expression);
		if (v instanceof PyValue.Str s && s.values().length > 0) {
			return s.values()[0] == null ? "" : s.values()[0];
		}
		return "";
	}

	/* The folders of the transfers, deleted when Bio7 ends */
	private static final List<File> TEMP = new ArrayList<File>();

	private static Path tempDir() throws IOException {
		Path dir = Files.createTempDirectory("geo-transfer-");
		synchronized (TEMP) {
			if (TEMP.isEmpty()) {
				Runtime.getRuntime().addShutdownHook(new Thread(() -> {
					synchronized (TEMP) {
						TEMP.forEach(GdalTransfer::delete);
					}
				}));
			}
			TEMP.add(dir.toFile());
		}
		return dir;
	}

	private static void delete(File f) {
		File[] children = f.listFiles();
		if (children != null) {
			for (File c : children) {
				delete(c);
			}
		}
		f.delete();
	}

	private static Roi[] images(Roi[] rois) {
		List<Roi> l = new ArrayList<Roi>();
		for (Roi r : rois) {
			if (r instanceof ImageRoi) {
				l.add(r);
			}
		}
		return l.toArray(new Roi[0]);
	}

	private static void warn(GdalExport.Result r) {
		for (String w : r.warnings()) {
			System.out.println("GDAL: " + w);
		}
	}

	private static String count(int n, String what) {
		return n + " " + what + (n == 1 ? "" : "s");
	}

	private static String tuple(double[] v) {
		StringBuilder s = new StringBuilder("(");
		for (int i = 0; i < v.length; i++) {
			s.append(i > 0 ? ", " : "").append(Double.toString(v[i]));
		}
		return s.append(')').toString();
	}

	static String rString(Object o) {
		String v = o instanceof Path p ? p.toAbsolutePath().toString().replace('\\', '/') : String.valueOf(o);
		return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
	}

	static String pyString(Object o) {
		String v = o instanceof Path p ? p.toAbsolutePath().toString().replace('\\', '/') : String.valueOf(o);
		return "'" + v.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "") + "'";
	}
}
