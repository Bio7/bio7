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
import com.eco.bio7.image.ImageArrays;
import com.eco.bio7.pybridge.PythonConvert;
import com.eco.bio7.pybridge.PythonUtil;
import com.eco.bio7.pyffm.PyValue;
import com.eco.bio7.rbridge.RUtil;

import ij.ImagePlus;
import ij.plugin.HyperStackConverter;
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
 * A hyperstack (channels or frames) is sent with its planes as bands (channel
 * fastest, then slice, then frame) and with <code>geo_dims</code>: in R the
 * layers are named c1_z1_t1 (only the dimensions larger than one) and the
 * frames are the time of the layers (raw: 1, 2, ...); in Python also
 * <code>geo_xarray</code> (xarray with the dimensions time, z, band, y, x, if
 * xarray is installed). These rasters come back as hyperstacks.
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
		GdalExport.Result r = GdalExport.export(imp, rois, vectors, GdalExport.Format.GEOPACKAGE, true, false, false, true);
		exported(imp, rois);
		/* The overlays as GeoTIFF (RGBA) */
		GdalExport.Result o = GdalExport.export(imp, images(rois), dir.resolve("overlays"), GdalExport.Format.SHAPEFILE, true, false, true);
		StringBuilder s = new StringBuilder();
		s.append("if (!requireNamespace(\"terra\", quietly = TRUE)) stop(\"Please install the R package terra: install.packages(\\\"terra\\\")\")\n");
		s.append("geo_image <- terra::rast(").append(rString(image)).append(")\n");
		s.append(rHyperstack(imp));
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
		return new String[] { s.toString(), "R: geo_image (SpatRaster" + (hyperstack(imp) ? ", a hyperstack: layers c_z_t, time, geo_dims" : "") + "), geo_rois (" + count(r.vectorLayers().size(), "SpatVector") + "), geo_overlays ("
				+ count(o.rasterLayers().size(), "SpatRaster") + ")" };
	}

	/** To Python (numpy; geopandas if installed). @return a description of the variables */
	public static String toPython(ImagePlus imp, Roi[] rois) throws Exception {
		/* The planes as bands, as in the GeoTIFF (geo_files) and of rasterio */
		PythonUtil.imageToPython("geo_image", imp, false);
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
		GdalExport.Result r = GdalExport.export(imp, rois, gpkg, GdalExport.Format.GEOPACKAGE, true, false, false, true);
		GdalExport.Result json = GdalExport.export(imp, rois, dir.resolve("rois.geojson"), GdalExport.Format.GEOJSON, true, false, false, true);
		exported(imp, rois);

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
		s.append(pyHyperstack(imp, gt, wkt));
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
		return new String[] { s.toString(), "Python: geo_image (numpy" + (hyperstack(imp) ? ", the planes as bands; geo_dims, geo_xarray with xarray" : "") + "), geo_transform, geo_crs, geo_rois (" + count(r.vectorLayers().size(), "layer") + "), geo_overlays ("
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
	 * shown), written as GeoTIFF and opened with GDAL: Float64 (a 64-bit image)
	 * for a Float64 source and for values in memory which Float32 does not keep,
	 * else Float32 (the default of terra).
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
				/* Float64 for a Float64 source and for values in memory which Float32 does not keep (fractions, integers above 2^24) */
				+ "  dt <- terra::datatype(x)\n" //
				+ "  f8 <- any(dt == \"FLT8S\") || (any(dt == \"\") && { v <- terra::values(x, mat = FALSE); v <- v[is.finite(v)]; any(v != round(v)) || any(abs(v) > 2^24) })\n" //
				+ "  if (f8) terra::writeRaster(x, " + rString(file) + ", overwrite = TRUE, datatype = \"FLT8S\") else terra::writeRaster(x, " + rString(file) + ", overwrite = TRUE)\n" //
				+ "}\ninvisible(NULL) })");
		ImagePlus imp = GdalImageJ.open(file);
		imp.setTitle(name);
		/* A hyperstack (the layer names c1_z1_t1 or the time of the layers) */
		int[] d = RUtil.fromRInts("(" + R_CZT + ")(get(" + rString(name) + ", envir = globalenv()))");
		if (d != null && d.length == 3) {
			imp = hyperstack(imp, d[0], d[1], d[2]);
			imp.setTitle(name);
		}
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
			        if t == 'DataArray' and 'x' in v.dims and 'y' in v.dims and 2 <= v.ndim <= 5:
			            return 'raster'
			        try:
			            return 'raster' if v.rio.crs is not None or v.rio.transform() is not None else ''
			        except Exception:
			            return ''
			    if t == 'ndarray' and getattr(v, 'ndim', 0) in (2, 3, 4, 5) and globals().get('geo_transform') is not None:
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
			        if type(x).__name__ == 'DataArray':
			            return _bio7_geo_dataarray(x)
			        x.rio.to_raster(path)
			        return {'file': path}
			    if m.startswith('rasterio'):
			        if isinstance(getattr(x, 'name', None), str) and os.path.isfile(x.name):
			            return {'file': x.name}
			        return {'array': x.read(), 'gt': tuple(x.transform.to_gdal()), 'crs': _bio7_geo_wkt(x.crs), 'nodata': x.nodata}
			    import numpy as np
			    a = np.asarray(x)
			    r = {'array': a, 'gt': tuple(globals()['geo_transform']), 'crs': _bio7_geo_wkt(globals().get('geo_crs')), 'nodata': None}
			    d = globals().get('geo_dims')
			    if a.ndim == 3 and isinstance(d, dict):
			        czt = [int(d.get('channels', 1)), int(d.get('slices', 1)), int(d.get('frames', 1))]
			        if czt[0] * czt[1] * czt[2] == a.shape[0]:
			            r['czt'] = czt
			    return r

			def _bio7_geo_grid(x):
			    # The y and x dimensions, the geotransform, the coordinate system and no data
			    # (rioxarray, else the x and y coordinates and geo_crs)
			    try:
			        gt = tuple(x.rio.transform().to_gdal())
			        return x.rio.y_dim, x.rio.x_dim, gt, _bio7_geo_wkt(x.rio.crs) or _bio7_geo_wkt(globals().get('geo_crs')), x.rio.nodata
			    except Exception:
			        pass
			    xs, ys = x['x'].values, x['y'].values
			    dx = float(xs[1] - xs[0]) if len(xs) > 1 else 1.0
			    dy = float(ys[1] - ys[0]) if len(ys) > 1 else -1.0
			    gt = (float(xs[0]) - dx / 2, dx, 0.0, float(ys[0]) - dy / 2, 0.0, dy)
			    return 'y', 'x', gt, _bio7_geo_wkt(x.attrs.get('crs') or globals().get('geo_crs')), x.attrs.get('_FillValue')

			def _bio7_geo_dataarray(x):
			    # A DataArray: the planes as bands (band fastest, then z, then time) and,
			    # with a time or z dimension, the channels, slices and frames
			    yd, xd, gt, crs, nodata = _bio7_geo_grid(x)
			    roles = {}
			    for d in x.dims:
			        if d in (yd, xd):
			            continue
			        n = str(d).lower()
			        r = 't' if n in ('time', 't', 'frame', 'frames', 'date') else 'z' if n in ('z', 'slice', 'slices', 'depth', 'level', 'height') else 'c'
			        if r in roles:
			            raise ValueError('Two dimensions for %s: %s and %s' % ({'t': 'the frames', 'z': 'the slices', 'c': 'the channels'}[r], roles[r], d))
			        roles[r] = d
			    order = [roles[r] for r in ('t', 'z', 'c') if r in roles]
			    v = x.transpose(*order, yd, xd).values
			    if v.ndim > 2:
			        v = v.reshape((-1,) + v.shape[-2:])
			    res = {'array': v, 'gt': gt, 'crs': crs, 'nodata': nodata}
			    if 't' in roles or 'z' in roles:
			        res['czt'] = [int(x.sizes[roles[r]]) if r in roles else 1 for r in ('c', 'z', 't')]
			    return res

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
				/* A hyperstack (xarray with time or z, a numpy array with geo_dims) */
				String czt = pyText("' '.join(str(int(v)) for v in _bio7_geo.get('czt') or [])");
				if (!czt.isEmpty()) {
					String[] v = czt.split(" ");
					imp = hyperstack(imp, Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
				}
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
	 * the UI thread (the ROI Manager). The features with measurements (area_m2,
	 * mean, ...) are measured again on the image (the values of R and Python may
	 * belong to another geometry).
	 *
	 * @return the number of ROIs and of the ROIs measured again
	 */
	public static int[] addVectorRois(List<Path> files, ImagePlus imp, RoiManager manager) {
		int first = manager.getCount();
		int n = 0;
		List<String> layers = new ArrayList<String>();
		for (Path f : files) {
			n += GdalImageJ.addVectorRois(f, imp, manager, layers);
		}
		/* New ROIs: not the ids of the ROIs they came from */
		List<Roi> added = new ArrayList<Roi>();
		for (int i = first; i < manager.getCount(); i++) {
			manager.getRoi(i).setProperty(GdalExport.ROI_ID, null);
			added.add(manager.getRoi(i));
		}
		/* A row without group (e.g. new in R or Python, its group NA): the group of the other rows of its layer */
		if (layers.size() == added.size()) {
			java.util.Map<String, Integer> layerGroups = new java.util.HashMap<String, Integer>();
			for (int i = 0; i < added.size(); i++) {
				Roi r = added.get(i);
				if (r.getProperty("group") != null && r.getGroup() > 0) {
					layerGroups.putIfAbsent(layers.get(i), r.getGroup());
				}
			}
			for (int i = 0; i < added.size(); i++) {
				Roi r = added.get(i);
				Integer group = layerGroups.get(layers.get(i));
				if (r.getProperty("group") == null && group != null && r.getGroup() != group) {
					r.setGroup(group);
				}
			}
		}
		return new int[] { n, GeoAttributes.remeasure(added, layers.size() == added.size() ? layers : null, imp) };
	}

	/* The layer of each ROI id of the last transfers to R and Python (the ROIs a returned layer may remove) */
	private static final java.util.Map<String, String> EXPORTED = new java.util.HashMap<String, String>();

	/* Remembers the layers of the ids of a transfer */
	private static void exported(ImagePlus imp, Roi[] rois) {
		double[] gt = GdalExport.geoTransform(imp);
		synchronized (EXPORTED) {
			for (java.util.Map.Entry<String, List<GdalExport.Item>> e : GdalExport.layers(rois, gt, true).entrySet()) {
				for (GdalExport.Item i : e.getValue()) {
					EXPORTED.put(GeoAttributes.id(i.roi()), e.getKey());
				}
			}
		}
	}

	/** The result of {@link #updateVectorRois} (measured: the ROIs measured again). */
	public record Update(int updated, int added, int removed, int measured) {
	}

	/**
	 * The vector layers of R or Python update the ROIs they came from (by the
	 * field {@value GdalExport#ROI_ID}): a feature replaces the geometry, the name
	 * and the attributes of its ROI (the ROI keeps its place and group), a ROI of
	 * a returned layer without its feature is removed (a row deleted in R or
	 * Python), a feature without an id of the ROI Manager is added. The features
	 * with measurements (area_m2, mean, ...) are measured again on the image (the
	 * values of R and Python belong to the old geometry). To call in the UI
	 * thread (the ROI Manager).
	 */
	public static Update updateVectorRois(List<Path> files, ImagePlus imp, RoiManager manager) {
		RoiManager returned = new RoiManager(true);
		/* The layer of each returned feature */
		List<String> layerOf = new ArrayList<String>();
		for (Path f : files) {
			GdalImageJ.addVectorRois(f, imp, returned, layerOf);
		}
		Roi[] features = returned.getRoisAsArray();
		/* The measurements of the returned features, also the new rows of measured layers (before the ROI Manager clones them) */
		int measured = GeoAttributes.remeasure(java.util.List.of(features), layerOf.size() == features.length ? layerOf : null, imp);
		/* The group of each layer (of its updated ROIs): for its new features */
		java.util.Map<String, Integer> layerGroups = new java.util.HashMap<String, Integer>();
		List<String> addedLayers = new ArrayList<String>();
		java.util.Map<String, Integer> byId = GeoAttributes.ids(manager);
		java.util.Set<String> seen = new java.util.HashSet<String>(), layers = new java.util.HashSet<String>();
		List<Roi> added = new ArrayList<Roi>();
		int updated = 0;
		for (int f = 0; f < features.length; f++) {
			Roi roi = features[f];
			String layer = f < layerOf.size() ? layerOf.get(f) : null;
			String id = roi.getProperty(GdalExport.ROI_ID);
			roi.setProperty(GdalExport.ROI_ID, null);
			Integer index = id == null || seen.contains(id) ? null : byId.get(id);
			if (index == null) {
				/* A new feature (or a copy of a feature): a new ROI with its own id */
				roi.setProperty(GeoAttributes.ID, null);
				added.add(roi);
				addedLayers.add(layer);
				continue;
			}
			seen.add(id);
			Roi old = manager.getRoi(index);
			roi.setProperty(GeoAttributes.ID, id);
			if (old.getGroup() > 0) {
				roi.setGroup(old.getGroup());
				if (layer != null) {
					layerGroups.putIfAbsent(layer, old.getGroup());
				}
			}
			String name = roi.getName() != null ? roi.getName() : old.getName();
			manager.setRoi(roi, index);
			if (name != null) {
				manager.rename(index, name);
			}
			synchronized (EXPORTED) {
				String exported = EXPORTED.get(id);
				if (exported != null) {
					layers.add(exported);
				}
			}
			updated++;
		}
		/* The ROIs of the returned layers without feature (from the end: the indexes stay valid) */
		java.util.TreeSet<Integer> remove = new java.util.TreeSet<Integer>(java.util.Collections.reverseOrder());
		synchronized (EXPORTED) {
			for (java.util.Map.Entry<String, String> e : EXPORTED.entrySet()) {
				Integer index = byId.get(e.getKey());
				if (index != null && layers.contains(e.getValue()) && !seen.contains(e.getKey())) {
					remove.add(index);
				}
			}
			for (int index : remove) {
				EXPORTED.remove(GeoAttributes.id(manager.getRoi(index)));
			}
		}
		manager.deselect();
		for (int index : remove) {
			manager.delete(index);
		}
		for (int a = 0; a < added.size(); a++) {
			/* A new feature of an updated layer: the group of the layer */
			Integer group = addedLayers.get(a) == null ? null : layerGroups.get(addedLayers.get(a));
			if (group != null) {
				added.get(a).setGroup(group);
			}
			manager.addRoi(added.get(a));
		}
		return new Update(updated, added.size(), remove.size(), measured);
	}


	/* ---------------- Hyperstacks ---------------- */

	/* A hyperstack (channels or frames; not RGB) */
	private static boolean hyperstack(ImagePlus imp) {
		int[] d = ImageArrays.dimensions(imp);
		return imp.getType() != ImagePlus.COLOR_RGB && (d[0] > 1 || d[2] > 1);
	}

	/* The names of the planes: c1_z1_t1 (the dimensions larger than one) */
	private static List<String> planeNames(int[] d) {
		List<String> l = new ArrayList<String>();
		for (int t = 1; t <= d[2]; t++) {
			for (int z = 1; z <= d[1]; z++) {
				for (int c = 1; c <= d[0]; c++) {
					StringBuilder n = new StringBuilder();
					if (d[0] > 1) {
						n.append('c').append(c);
					}
					if (d[1] > 1) {
						n.append(n.length() > 0 ? "_" : "").append('z').append(z);
					}
					if (d[2] > 1) {
						n.append(n.length() > 0 ? "_" : "").append('t').append(t);
					}
					l.add(n.toString());
				}
			}
		}
		return l;
	}

	/* The R code for a hyperstack: the layer names, the time and geo_dims */
	private static String rHyperstack(ImagePlus imp) {
		if (!hyperstack(imp)) {
			return "";
		}
		int[] d = ImageArrays.dimensions(imp);
		StringBuilder s = new StringBuilder("names(geo_image) <- c(");
		List<String> names = planeNames(d);
		for (int i = 0; i < names.size(); i++) {
			s.append(i > 0 ? ", " : "").append(rString(names.get(i)));
		}
		s.append(")\n");
		if (d[2] > 1) {
			s.append("terra::time(geo_image, tstep = \"raw\") <- rep(seq_len(").append(d[2]).append("), each = ").append(d[0] * d[1]).append(")\n");
		}
		ij.measure.Calibration cal = imp.getCalibration();
		s.append("geo_dims <- list(channels = ").append(d[0]).append("L, slices = ").append(d[1]).append("L, frames = ").append(d[2]).append("L, frameInterval = ")
				.append(Double.toString(cal.frameInterval)).append(", timeUnit = ").append(rString(cal.getTimeUnit())).append(")\n");
		return s.toString();
	}

	/* The Python code for a hyperstack: geo_dims and geo_xarray (if xarray is installed) */
	private static String pyHyperstack(ImagePlus imp, double[] gt, String wkt) {
		if (!hyperstack(imp)) {
			return "";
		}
		int[] d = ImageArrays.dimensions(imp);
		ij.measure.Calibration cal = imp.getCalibration();
		StringBuilder s = new StringBuilder();
		s.append("geo_dims = {'channels': ").append(d[0]).append(", 'slices': ").append(d[1]).append(", 'frames': ").append(d[2]).append(", 'frame_interval': ")
				.append(Double.toString(cal.frameInterval)).append(", 'time_unit': ").append(pyString(cal.getTimeUnit())).append("}\n");
		s.append("try:\n");
		s.append("    import xarray as _xr, numpy as _np\n");
		s.append("    _g = geo_transform\n");
		s.append("    _h, _w = geo_image.shape[-2], geo_image.shape[-1]\n");
		s.append("    _dims = [n for n, k in (('time', ").append(d[2]).append("), ('z', ").append(d[1]).append("), ('band', ").append(d[0])
				.append(")) if k > 1 or n == 'band']\n");
		s.append("    _sizes = {'time': ").append(d[2]).append(", 'z': ").append(d[1]).append(", 'band': ").append(d[0]).append("}\n");
		s.append("    _coords = {n: _np.arange(1, _sizes[n] + 1) for n in _dims}\n");
		s.append("    _coords['x'] = _g[0] + (_np.arange(_w) + 0.5) * _g[1]\n");
		s.append("    _coords['y'] = _g[3] + (_np.arange(_h) + 0.5) * _g[5]\n");
		s.append("    geo_xarray = _xr.DataArray(geo_image.reshape([_sizes[n] for n in _dims] + [_h, _w]), dims=_dims + ['y', 'x'], coords=_coords, name=")
				.append(pyString(imp.getTitle())).append(")\n");
		s.append("    try:\n");
		s.append("        import rioxarray as _rio\n");
		s.append("        if geo_crs:\n");
		s.append("            geo_xarray = geo_xarray.rio.write_crs(geo_crs)\n");
		s.append("        del _rio\n");
		s.append("    except ImportError:\n");
		s.append("        pass\n");
		s.append("    del _xr, _np, _g, _h, _w, _dims, _sizes, _coords\n");
		s.append("except ImportError:\n");
		s.append("    pass\n");
		return s.toString();
	}

	/*
	 * The R function: the channels, slices and frames of a raster (the layer names
	 * c1_z1_t1 or the time of the layers, else a stack)
	 */
	private static final String R_CZT = """
			function(x) {
			  if (!inherits(x, "SpatRaster")) return(c(1L, 0L, 1L))
			  n <- terra::nlyr(x)
			  p <- strsplit(names(x), "_", fixed = TRUE)
			  tok <- function(l) vapply(p, function(e) { m <- grep(paste0("^", l, "[0-9]+$"), e, value = TRUE); if (length(m)) as.integer(substring(m[length(m)], 2)) else 1L }, 1L)
			  cc <- tok("c"); zz <- tok("z"); tt <- tok("t")
			  d <- c(max(cc), max(zz), max(tt))
			  if (n > 1 && prod(d) == n && max(d[c(1, 3)]) > 1 && all(((tt - 1) * d[2] + (zz - 1)) * d[1] + cc == seq_len(n))) return(as.integer(d))
			  tm <- tryCatch(as.numeric(terra::time(x)), error = function(e) NULL)
			  if (length(tm) == n && !anyNA(tm)) {
			    r <- rle(tm)
			    k <- length(r$lengths)
			    if (k > 1 && length(unique(r$values)) == k && all(r$lengths == r$lengths[1])) return(as.integer(c(r$lengths[1], 1L, k)))
			  }
			  c(1L, as.integer(n), 1L)
			}""";

	/*
	 * A georeferenced stack as hyperstack (the georeference and the other
	 * properties are kept)
	 */
	static ImagePlus hyperstack(ImagePlus imp, int c, int z, int t) {
		if (c < 1 || z < 1 || t < 1 || (c == 1 && t == 1) || c * z * t != imp.getStackSize() || imp.getType() == ImagePlus.COLOR_RGB) {
			return imp;
		}
		java.util.Properties p = imp.getProperties() == null ? null : (java.util.Properties) imp.getProperties().clone();
		ImagePlus h = HyperStackConverter.toHyperStack(imp, c, z, t, "xyczt", c > 1 ? "composite" : "color");
		if (h != imp && p != null) {
			for (String k : p.stringPropertyNames()) {
				if (h.getProperty(k) == null) {
					h.setProperty(k, p.get(k));
				}
			}
		}
		if (c > 1) {
			for (int i = 1; i <= c; i++) {
				h.setC(i);
				h.resetDisplayRange();
			}
			h.setC(1);
		}
		return h;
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
